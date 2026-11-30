package it.iaco.lifelog

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Trascrizione sul Mac di Iaco, quando è acceso e sulla stessa rete Wi-Fi.
 * Il Mac si annuncia sulla rete locale (Bonjour, servizio "_lifelog._tcp") e trascrive con Whisper large-v3-turbo.
 * L'audio va solo al Mac di Iaco: la connessione è cifrata (HTTPS) e il telefono accetta
 * soltanto il certificato del suo Mac, la cui impronta arriva da lifelog-dati (mac.json).
 * Niente cloud, niente internet: se il Mac non c'è, si trascrive sul telefono come prima.
 */
object Mac {
    const val SERVICE = "_lifelog._tcp."
    /** Dopo un contatto riuscito, per tanto si considera il Mac a portata (e non si aspetta la carica). */
    private const val FRESH_MS = 20 * 60_000L

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("lifelog_mac", Context.MODE_PRIVATE)

    /** mac.json di lifelog-dati: {"impronta": "<sha256 del certificato>", "porta": 8765}. */
    fun saveConfig(ctx: Context, json: String) {
        val o = JSONObject(json)
        val fp = normalize(o.optString("impronta"))
        if (fp.length != 64) return
        val nuova = sp(ctx).getString("impronta", null) != fp
        sp(ctx).edit().putString("impronta", fp).putInt("porta", o.optInt("porta", 8765)).commit()
        // Prima volta (o Mac nuovo): si cerca subito, senza aspettare il giro dei 15 minuti.
        if (nuova) runCatching { checkNow(ctx) }
    }

    fun configured(ctx: Context) = sp(ctx).getString("impronta", null) != null

    /** Il Mac ha risposto da poco: la coda può andare avanti anche senza carica. */
    fun recent(ctx: Context) = configured(ctx) && System.currentTimeMillis() - sp(ctx).getLong("visto", 0L) < FRESH_MS

    /** Il Mac non risponde più: si torna alle regole del telefono (carica). */
    fun lost(ctx: Context) { sp(ctx).edit().remove("visto").apply() }

    fun lastSeen(ctx: Context) = sp(ctx).getLong("visto", 0L)

    private fun normalize(s: String) = s.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }

    /** Cerca il Mac (prima all'ultimo indirizzo noto, poi con Bonjour) e controlla che risponda. null = non c'è. */
    suspend fun find(ctx: Context): String? = withContext(Dispatchers.IO) {
        if (!configured(ctx)) return@withContext null
        val s = sp(ctx)
        val last = s.getString("indirizzo", null)
        val base = last?.takeIf { ping(ctx, it) } ?: discover(ctx)?.takeIf { ping(ctx, it) }
        if (base != null) s.edit().putString("indirizzo", base).putLong("visto", System.currentTimeMillis()).apply()
        else lost(ctx)
        base
    }

    private fun discover(ctx: Context): String? {
        val nsd = ctx.getSystemService(NsdManager::class.java) ?: return null
        val found = CountDownLatch(1)
        var result: String? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { found.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = info.host?.hostAddress ?: return
                        val h = if (host.contains(':')) "[${host.substringBefore('%')}]" else host
                        if (result == null) { result = "https://$h:${info.port}"; found.countDown() }
                    }
                })
            }
        }
        return try {
            nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
            found.await(6, TimeUnit.SECONDS)
            result
        } catch (e: Exception) {
            Log.w("Mac", "ricerca", e); null
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    private fun ping(ctx: Context, base: String): Boolean = runCatching {
        val c = open(ctx, "$base/stato", 4_000)
        try { c.responseCode == 200 } finally { c.disconnect() }
    }.getOrDefault(false)

    /** Connessione che accetta solo il certificato del Mac di Iaco (impronta SHA-256). */
    private fun open(ctx: Context, url: String, timeoutMs: Int): HttpsURLConnection {
        val expected = sp(ctx).getString("impronta", null) ?: throw IOException("Mac non configurato")
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw java.security.cert.CertificateException()
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw java.security.cert.CertificateException("nessun certificato")
                val fp = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02x".format(it) }
                if (fp != expected) throw java.security.cert.CertificateException("non è il Mac di Iaco")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        return (URL(url).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = ssl.socketFactory
            // L'identità la garantisce l'impronta del certificato, non il nome (sulla rete di casa è un indirizzo IP).
            hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
        }
    }

    /** Manda un blocco di audio (PCM 16 bit, 16 kHz) e riceve il testo. IOException = il Mac non c'è più. */
    fun transcribe(ctx: Context, base: String, samples: FloatArray): String {
        val c = open(ctx, "$base/trascrivi", 180_000)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            val body = Pcm.toBytes(samples)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("Mac: risposta ${c.responseCode}")
            val text = c.inputStream.bufferedReader().readText()
            sp(ctx).edit().putLong("visto", System.currentTimeMillis()).apply()
            return JSONObject(text).optString("testo").trim()
        } finally {
            c.disconnect()
        }
    }

    fun checkNow(ctx: Context) {
        val req = androidx.work.OneTimeWorkRequestBuilder<MacWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(MacWorker.NAME_NOW, ExistingWorkPolicy.REPLACE, req)
    }

    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<MacWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(MacWorker.NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }
}

/** Il Mac come motore: stessa interfaccia degli altri, qualità di Whisper large-v3-turbo. */
class MacAsr(private val ctx: Context, private val base: String) : Asr {
    override suspend fun transcribe(samples: FloatArray): String =
        withContext(Dispatchers.IO) { Loops.clean(Mac.transcribe(ctx, base, samples)) }
    override fun release() {}
}

/**
 * Ogni 15 minuti sul Wi-Fi: se c'è da trascrivere o da rifinire e il Mac risponde,
 * fa partire subito la coda senza aspettare la carica (il lavoro pesante lo fa il Mac).
 */
class MacWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!Mac.configured(ctx)) return Result.success()
        val db = Db.get(ctx)
        val pending = db.pendingCount()
        val rough = runCatching { Refine.queue(ctx).size }.getOrDefault(0)
        if (pending == 0 && rough == 0) return Result.success()
        Mac.find(ctx) ?: return Result.success()
        val wm = WorkManager.getInstance(ctx)
        fun running(name: String) = runCatching {
            wm.getWorkInfosForUniqueWork(name).get().any { it.state == WorkInfo.State.RUNNING }
        }.getOrDefault(false)
        // Sostituisce le attese "in carica": ora il Mac è a portata.
        if (pending > 0 && !running(TranscribeWorker.NAME)) TranscribeWorker.schedule(ctx, 0, ExistingWorkPolicy.REPLACE)
        else if (pending == 0 && !running(Refine.NAME)) Refine.schedule(ctx, 0, ExistingWorkPolicy.REPLACE)
        return Result.success()
    }

    companion object { const val NAME = "mac"; const val NAME_NOW = "mac_now" }
}
