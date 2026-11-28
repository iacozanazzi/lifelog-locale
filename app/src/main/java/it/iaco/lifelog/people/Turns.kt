package it.iaco.lifelog.people

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import it.iaco.lifelog.Models
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Botta e risposta: dentro un pezzo di parlato (il microfono lo taglia solo alle pause di 0,6 s) possono
 * parlare due o tre persone. Il modello di segmentazione pyannote 3.0 (6 MB, MIT) trova dove cambia chi parla;
 * il pezzo si divide lì e ogni intervento prende la sua voce e viene trascritto a parte.
 *
 * Provato il 28/11 su un dialogo sintetico di due voci con risposte di mezzo secondo ("Ok.", "Davvero?"):
 * tutti i cambi trovati al decimo di secondo; un monologo di 12 s resta intero.
 * Il raggruppamento del modello a volte divide una persona in due: non importa, la voce vera la decide VoiceBank.
 */
object Turns {
    private const val DIR = "sherpa-onnx-pyannote-segmentation-3-0"
    const val URL_TAR = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/$DIR.tar.bz2"
    const val TAR_SHA256 = "24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488"

    /** Pezzi più corti di così non si dividono: quasi sempre una persona sola. */
    const val MIN_SPLIT_MS = 3_000L
    /** Interventi più corti di così si uniscono al vicino (respiri, rumori). */
    const val MIN_TURN_S = 0.4f
    /** Basso apposta: meglio un gruppo di troppo (la voce la sceglie VoiceBank) che due persone insieme. */
    const val CLUSTER_THRESHOLD = 0.2f

    fun modelFile(ctx: Context) = File(File(Models.dir(ctx), DIR), "model.onnx")
    private fun okMarker(ctx: Context) = File(File(Models.dir(ctx), DIR), "ok")
    fun ready(ctx: Context) = okMarker(ctx).exists() && modelFile(ctx).length() > 1_000_000

    fun autoDownload(ctx: Context) {
        if (ready(ctx)) return
        val req = OneTimeWorkRequestBuilder<DownloadTurns>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(DownloadTurns.NAME, ExistingWorkPolicy.KEEP, req)
    }

    /** Un intervento: da [start] a [end] secondi, gruppo [spk] del modello. */
    data class Turn(val start: Float, val end: Float, val spk: Int)

    /**
     * Dai segmenti del modello (possono sovrapporsi e lasciare buchi) a interventi che coprono tutto il pezzo
     * senza sovrapporsi: i più corti vincono nelle sovrapposizioni (sono le risposte brevi), i buchi si dividono
     * a metà, gli interventi troppo corti si uniscono al vicino, quelli consecutivi dello stesso gruppo si uniscono.
     */
    fun plan(raw: List<Turn>, total: Float): List<Turn> {
        val segs = raw.filter { it.end > it.start }.map { Turn(it.start.coerceIn(0f, total), it.end.coerceIn(0f, total), it.spk) }
            .filter { it.end - it.start > 0.05f }
        if (segs.isEmpty()) return listOf(Turn(0f, total, 0))
        // Pittura a passi di 50 ms: prima i lunghi, poi i corti sopra.
        val step = 0.05f
        val n = kotlin.math.ceil(total / step).toInt().coerceAtLeast(1)
        val owner = IntArray(n) { -1 }
        for (s in segs.sortedByDescending { it.end - it.start }) {
            // Il margine evita che 2,0 / 0,05 = 39,99999 cada nella fascia prima.
            val a = (s.start / step + 1e-3f).toInt().coerceIn(0, n - 1)
            val b = kotlin.math.ceil(s.end / step - 1e-3f).toInt().coerceIn(a + 1, n)
            for (i in a until b) owner[i] = s.spk
        }
        // Buchi: metà al precedente, metà al successivo.
        var i = 0
        while (i < n) {
            if (owner[i] != -1) { i++; continue }
            var j = i
            while (j < n && owner[j] == -1) j++
            val left = if (i > 0) owner[i - 1] else -1
            val right = if (j < n) owner[j] else -1
            val mid = (i + j) / 2
            for (k in i until j) owner[k] = when {
                left == -1 -> right
                right == -1 -> left
                k < mid -> left
                else -> right
            }
            i = j
        }
        // Fasce consecutive.
        val turns = mutableListOf<Turn>()
        var startIdx = 0
        for (k in 1..n) {
            if (k == n || owner[k] != owner[startIdx]) {
                turns += Turn(startIdx * step, if (k == n) total else k * step, owner[startIdx])
                startIdx = k
            }
        }
        // Troppo corti: al vicino più lungo, poi si riuniscono gli uguali.
        var changed = true
        while (changed && turns.size > 1) {
            changed = false
            val idx = turns.indices.filter { turns[it].end - turns[it].start < MIN_TURN_S }.minByOrNull { turns[it].end - turns[it].start } ?: break
            val t = turns[idx]
            val prev = turns.getOrNull(idx - 1); val next = turns.getOrNull(idx + 1)
            val into = when {
                prev == null -> idx + 1
                next == null -> idx - 1
                prev.end - prev.start >= next.end - next.start -> idx - 1
                else -> idx + 1
            }
            val o = turns[into]
            turns[into] = Turn(minOf(o.start, t.start), maxOf(o.end, t.end), o.spk)
            turns.removeAt(idx)
            changed = true
        }
        val merged = mutableListOf<Turn>()
        for (t in turns) {
            val last = merged.lastOrNull()
            if (last != null && last.spk == t.spk) merged[merged.size - 1] = Turn(last.start, t.end, t.spk) else merged += t
        }
        return merged
    }

    class Splitter private constructor(private val sd: OfflineSpeakerDiarization) {
        /** Gli interventi di un pezzo (in secondi). Un solo elemento = una persona sola. */
        fun split(audio: FloatArray): List<Turn> {
            val total = audio.size.toFloat() / Models.SAMPLE_RATE
            val raw = sd.process(audio).map { Turn(it.start, it.end, it.speaker) }
            return plan(raw, total)
        }

        fun release() = runCatching { sd.release() }

        companion object {
            fun createOrNull(ctx: Context): Splitter? {
                if (!ready(ctx) || !Speakers.ready(ctx)) return null
                return runCatching {
                    val cfg = OfflineSpeakerDiarizationConfig(
                        segmentation = OfflineSpeakerSegmentationModelConfig(
                            pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(modelFile(ctx).absolutePath),
                            numThreads = 1,
                        ),
                        embedding = SpeakerEmbeddingExtractorConfig(model = Speakers.modelFile(ctx).absolutePath, numThreads = 1),
                        clustering = FastClusteringConfig(numClusters = -1, threshold = CLUSTER_THRESHOLD),
                        minDurationOn = 0.2f,
                        minDurationOff = 0.3f,
                    )
                    Splitter(OfflineSpeakerDiarization(null, cfg))
                }.onFailure { Log.w("Turns", "modello", it) }.getOrNull()
            }
        }
    }
}

class DownloadTurns(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val tar = File(ctx.cacheDir, "turni.tar.bz2")
        try {
            var url = URL(Turns.URL_TAR)
            var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = url.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000; conn.readTimeout = 60_000
                val code = conn.responseCode
                if (code in 300..399 && hops++ < 5) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
                if (code != 200) error("HTTP $code")
                break
            }
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { inp ->
                tar.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = inp.read(buf); if (r < 0) break
                        md.update(buf, 0, r); out.write(buf, 0, r)
                    }
                }
            }
            if (md.digest().joinToString("") { "%02x".format(it) } != Turns.TAR_SHA256) error("file diverso da quello atteso")
            val root = Models.dir(ctx).canonicalFile
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(tar.inputStream(), 1 shl 20))).use { t ->
                while (true) {
                    val e = t.nextEntry ?: break
                    if (e.isDirectory || e.name.substringAfterLast('/') != "model.onnx") continue
                    val out = File(root, e.name).canonicalFile
                    if (!out.path.startsWith(root.path + File.separator)) continue
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { t.copyTo(it, 1 shl 20) }
                }
            }
            File(Turns.modelFile(ctx).parentFile, "ok").writeText("ok")
            Result.success()
        } catch (e: Exception) {
            Log.w("Turns", "download", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            tar.delete()
        }
    }

    companion object { const val NAME = "turns_model_download" }
}
