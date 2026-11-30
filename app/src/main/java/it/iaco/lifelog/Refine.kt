package it.iaco.lifelog

import android.content.Context
import android.os.Process
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import it.iaco.lifelog.data.Assistant
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Seconda passata con Whisper (più preciso, circa 5 volte più lento).
 * Di giorno Parakeet scrive subito il testo; l'audio di ogni blocco resta sul telefono
 * finché, in carica e a trascrizione finita, Whisper lo riascolta e sostituisce il testo.
 * Poi l'audio si cancella. Nessun audio esce mai dal telefono; dopo [KEEP_DAYS] giorni si cancella comunque.
 */
object Refine {
    private const val KEEP_DAYS = 3
    /** Tetto di spazio: oltre, i blocchi nuovi restano con il testo di Parakeet. */
    private const val MAX_BYTES = 2_000_000_000L
    const val NAME = "refine"

    fun dir(ctx: Context) = File(ctx.filesDir, "refine").apply { mkdirs() }

    /** File "inizioMs_idSegmento.pcm". */
    private fun parse(f: File): Pair<Long, Long>? {
        val p = f.nameWithoutExtension.split('_')
        if (p.size != 2) return null
        val start = p[0].toLongOrNull() ?: return null
        val id = p[1].toLongOrNull() ?: return null
        return start to id
    }

    fun save(ctx: Context, head: Segment, audio: FloatArray) {
        val d = dir(ctx)
        if (d.listFiles().orEmpty().sumOf { it.length() } > MAX_BYTES) return
        File(d, "${head.startMs}_${head.id}.pcm").writeBytes(Pcm.toBytes(audio))
    }

    /** Dal blocco più recente: il giorno appena finito è quello che Claude analizza stanotte. */
    fun queue(ctx: Context): List<File> =
        dir(ctx).listFiles().orEmpty().filter { parse(it) != null }.sortedByDescending { parse(it)!!.first }

    fun pendingOfDay(ctx: Context, day: String): Int =
        dir(ctx).listFiles().orEmpty().count { f -> parse(f)?.let { Db.dayOf(it.first) == day } == true }

    fun cleanup(ctx: Context) {
        val limit = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        dir(ctx).listFiles().orEmpty().forEach { f -> val p = parse(f); if (p == null || p.first < limit) f.delete() }
    }

    /** Frasi che Whisper inventa sul rumore (sottotitoli dei video con cui è stato addestrato). */
    private val HALLUCINATION = Regex(
        "sottotitoli|amara\\.org|qtss|iscriviti al canale|grazie per (la visione|l'attenzione|aver guardato)|^\\W*$",
        RegexOption.IGNORE_CASE
    )

    fun accept(whisper: String): Boolean = whisper.isNotBlank() && !HALLUCINATION.containsMatchIn(whisper) && !Hallucination.isFake(whisper)

    /** Parte da sola in carica (o subito, se Iaco l'ha forzata); se la trascrizione è ancora in corso, aspetta. */
    fun schedule(ctx: Context, delayMinutes: Long = 0, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val req = OneTimeWorkRequestBuilder<RefineWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(!Prefs(ctx).forceTranscribe && !Mac.recent(ctx)).build())
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, req)
    }

    /** Whisper serve alla seconda passata: si scarica da solo una volta (Iaco ha dati illimitati). */
    fun ensureWhisper(ctx: Context) {
        if (Models.whisperReady(ctx)) return
        Thread {
            runCatching {
                val running = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(ModelSetupWorker.NAME_WHISPER).get()
                    .any { !it.state.isFinished }
                if (!running) ModelSetupWorker.startWhisper(ctx, wifiOnly = false)
            }
        }.start()
    }
}

class RefineWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val prefs = Prefs(ctx)
        runCatching { Refine.cleanup(ctx) }
        Inflight.recover(ctx, "whisper")
        val forced = prefs.forceTranscribe
        if (Refine.queue(ctx).isEmpty()) { Force.finished(ctx); return Result.success() }
        val db = Db.get(ctx)
        // Mac a portata: rifinisce lui, senza carica e senza il Whisper del telefono.
        val macBase = if (db.pendingCount() == 0) Mac.find(ctx) else null
        if (macBase == null && !Models.whisperReady(ctx)) {
            if (forced) prefs.transcribeStatus = "Aspetto che Whisper finisca di scaricarsi"
            Refine.ensureWhisper(ctx); Refine.schedule(ctx, if (forced) 10 else 60, ExistingWorkPolicy.APPEND_OR_REPLACE); return Result.success()
        }
        // Prima la trascrizione di Parakeet, poi la rifinitura: mai due modelli grandi insieme.
        val block = Throttle.blockReason(ctx, manual = false)
        if (db.pendingCount() > 0 || block != null) {
            if (forced && block != null) prefs.transcribeStatus = block
            Refine.schedule(ctx, if (forced) 5 else 15, ExistingWorkPolicy.APPEND_OR_REPLACE)
            return Result.success()
        }
        if (forced) runCatching { setForeground(Force.foreground(ctx, "Rifinisco con Whisper…")) }
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "lifelog-refine")
        }
        val more = try {
            withContext(executor.asCoroutineDispatcher()) { run(ctx, db, prefs, macBase) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is java.io.IOException && macBase != null) {
                Mac.lost(ctx)
                prefs.transcribeStatus = "Il Mac non risponde più: rifinisco sul telefono quando è in carica"
                Refine.schedule(ctx, 15, ExistingWorkPolicy.APPEND_OR_REPLACE)
                return Result.success()
            }
            Log.e("Refine", "errore", e)
            prefs.transcribeStatus = "Rifinitura con Whisper in pausa: ${e.message}"
            Refine.schedule(ctx, 30, ExistingWorkPolicy.APPEND_OR_REPLACE)
            return Result.success()
        } finally {
            executor.shutdown()
        }
        if (more) {
            val block = Throttle.blockReason(ctx, false)
            if (prefs.forceTranscribe && block != null) prefs.transcribeStatus = block
            Refine.schedule(ctx, if (block == null && db.pendingCount() == 0) 0 else if (prefs.forceTranscribe) 5 else 15, ExistingWorkPolicy.APPEND_OR_REPLACE)
        } else {
            Force.finished(ctx)
            prefs.transcribeStatus = "Tutto trascritto e rifinito con Whisper"
            runCatching { Assistant.uploadSoon(ctx) }
        }
        return Result.success()
    }

    /** true = resta altro da fare. */
    private suspend fun run(ctx: Context, db: Db, prefs: Prefs, macBase: String?): Boolean {
        val deadline = System.currentTimeMillis() + 8 * 60_000
        val asr = if (macBase != null) MacAsr(ctx, macBase) else AsrFactory.create(ctx, Engine.WHISPER, 4)
        var changed = 0
        try {
            for (f in Refine.queue(ctx)) {
                if (isStopped || System.currentTimeMillis() > deadline) return true
                if (db.pendingCount() > 0 || Throttle.blockReason(ctx, false) != null) return true
                val id = f.nameWithoutExtension.substringAfter('_').toLongOrNull()
                val key = "refine:${f.name}"
                // Ha fatto cadere Whisper due volte: resta il testo di Parakeet.
                if (Inflight.shouldSkip(ctx, key)) Inflight.skipped(ctx, key)
                else if (id != null && f.exists()) {
                    val text = try { Inflight.guard(ctx, "whisper", key) { asr.transcribe(Pcm.read(f)).trim() } }
                    catch (e: java.io.IOException) { throw e }
                    catch (e: Exception) { Log.w("Refine", "blocco ${f.name}", e); continue }
                    if (text.isNotBlank()) Inflight.progress(ctx)
                    if (Refine.accept(text) && db.replaceText(id, text)) changed++
                }
                f.delete()
                prefs.transcribeStatus = "Rifinisco con Whisper… ${Refine.queue(ctx).size} blocchi rimasti"
                if (prefs.forceTranscribe) runCatching { setForeground(Force.foreground(ctx, prefs.transcribeStatus)) }
            }
        } finally {
            asr.release()
            if (changed > 0) runCatching { Assistant.uploadSoon(ctx) }
        }
        return Refine.queue(ctx).isNotEmpty()
    }
}
