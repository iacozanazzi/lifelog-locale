package it.iaco.lifelog

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.iaco.lifelog.people.Speakers
import it.iaco.lifelog.people.Turns
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Regole per non scaldare il telefono e non consumare batteria. */
object Throttle {
    data class Battery(val tempC: Float, val percent: Int, val plugged: Boolean)

    fun battery(ctx: Context): Battery {
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        return Battery(temp, pct, plugged)
    }

    /** Limiti che valgono anche quando Iaco forza la trascrizione: proteggono la batteria. */
    const val HARD_TEMP_C = 42f
    private const val HARD_MIN_PERCENT = 15
    private const val MAC_MIN_PERCENT = 25

    /** null = si può lavorare; altrimenti il motivo per aspettare. */
    fun blockReason(ctx: Context, manual: Boolean): String? {
        val p = Prefs(ctx)
        val b = battery(ctx)
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (manual || p.forceTranscribe) {
            if (b.tempC >= HARD_TEMP_C) {
                return "Pausa di sicurezza: batteria a %.1f°C, riprendo sotto i %.0f°C".format(b.tempC, HARD_TEMP_C)
            }
            if (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return "Pausa di sicurezza: il telefono è molto caldo"
            if (!b.plugged && b.percent < HARD_MIN_PERCENT) return "Batteria al ${b.percent}%: metti in carica per continuare"
            return null
        }
        if (b.tempC >= p.maxBatteryTemp) {
            return "Pausa: batteria a %.1f°C (limite %.1f°C)".format(b.tempC, p.maxBatteryTemp)
        }
        if (pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
            return "Pausa: il telefono è caldo"
        }
        if (pm.isPowerSaveMode && !b.plugged) return "Pausa: risparmio energetico attivo"
        // Il Mac è a portata: il lavoro pesante lo fa lui, non serve la carica.
        if (Mac.recent(ctx)) {
            return if (!b.plugged && b.percent < MAC_MIN_PERCENT) "Mac trovato, ma batteria al ${b.percent}%: metti in carica" else null
        }
        if (p.onlyWhileCharging && !b.plugged) return "In attesa: trascrivo quando metti in carica"
        if (p.onlyWhileCharging && p.minChargePercent > 0 && b.percent < p.minChargePercent) {
            return "In attesa: carica al ${b.percent}%, comincio dal ${p.minChargePercent}%"
        }
        return null
    }
}

/**
 * Trascrive i pezzi di parlato in attesa con il motore scelto, tutto sul telefono.
 * Usa solo 2 thread a bassa priorità e si ferma se la batteria si scalda.
 * Lavora a blocchi di ~8 minuti (limite di Android per i lavori in sottofondo)
 * e poi si rimette in coda da solo.
 */
class TranscribeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val prefs = Prefs(ctx)
        val manual = prefs.forceTranscribe
        // Il giro prima è morto a metà di un pezzo (crash di un modello)? Una caduta in più per quel pezzo.
        Inflight.recover(ctx, SLOT)
        // Se il motore scelto non è ancora pronto (es. Whisper in download) uso Parakeet.
        val engine = listOf(prefs.engine, Engine.PARAKEET).firstOrNull { AsrFactory.ready(ctx, it) } ?: run {
            prefs.transcribeStatus = "Il modello di trascrizione non è ancora scaricato"
            return Result.success()
        }
        val db = Db.get(ctx)
        // Mac acceso sulla stessa rete: trascrive lui, con Whisper grande (niente seconda passata).
        val macBase = if (db.pendingCount() > 0) Mac.find(ctx) else null
        if (db.pendingCount() == 0) {
            prefs.transcribeStatus = "Tutto trascritto"
            // Forzata: passa subito alla rifinitura con Whisper, anche senza carica.
            if (prefs.forceTranscribe) runCatching { Refine.schedule(ctx, 0, ExistingWorkPolicy.REPLACE) }
            return Result.success()
        }
        Throttle.blockReason(ctx, manual)?.let {
            prefs.transcribeStatus = it
            schedule(ctx, delayMinutes = if (manual) 5 else 15, policy = ExistingWorkPolicy.APPEND_OR_REPLACE)
            return Result.success()
        }
        // Forzata: notifica fissa con "Ferma", così Android non la sospende a schermo spento.
        val label = if (macBase != null) "il Mac" else engine.label
        if (prefs.forceTranscribe) runCatching { setForeground(Force.foreground(ctx, "Trascrivo con $label…")) }

        val executor = Executors.newSingleThreadExecutor { r ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                r.run()
            }, "lifelog-asr")
        }
        val outcome = try {
            withContext(executor.asCoroutineDispatcher()) { runBatch(ctx, db, prefs, manual, engine, macBase) }
        } finally {
            executor.shutdown()
        }
        when (outcome) {
            Outcome.DONE -> {
                prefs.transcribeStatus = "Tutto trascritto"
                runCatching {
                    if (prefs.forceTranscribe) Refine.schedule(ctx, 0, ExistingWorkPolicy.REPLACE) else Refine.schedule(ctx)
                }
                runCatching { it.iaco.lifelog.data.Assistant.uploadSoon(ctx) } // testo nuovo: subito a Claude
            }
            Outcome.MORE -> {
                schedule(ctx, 0, ExistingWorkPolicy.APPEND_OR_REPLACE, manual)
            }
            Outcome.PAUSED -> schedule(ctx, if (manual) 5 else 15, ExistingWorkPolicy.APPEND_OR_REPLACE, manual)
            Outcome.STOPPED -> {}
        }
        return Result.success()
    }

    private enum class Outcome { DONE, MORE, PAUSED, STOPPED }

    private suspend fun runBatch(ctx: Context, db: Db, prefs: Prefs, manual: Boolean, engine: Engine, macBase: String?): Outcome {
        val deadline = System.currentTimeMillis() + 8 * 60_000
        val label = if (macBase != null) "il Mac" else engine.label
        prefs.transcribeStatus = "Carico $label…"
        val threads = if (engine != Engine.PARAKEET && Throttle.battery(ctx).plugged) 4 else 2
        val asr = if (macBase != null) MacAsr(ctx, macBase) else AsrFactory.create(ctx, engine, threads)
        val onMac = macBase != null
        // Persone: chi parla. Nessun effetto se il modello delle voci non è scaricato; ogni errore → voce sconosciuta.
        val speakers = try { Speakers.Labeler.createOrNull(ctx) } catch (_: Throwable) { null }
        // Sfondo: TV, radio e musica. Nessun effetto se il modello non è scaricato.
        val tagger = try { Sfondo.Tagger.createOrNull(ctx) } catch (_: Throwable) { null }
        // Botta e risposta: divide i pezzi dove cambia chi parla. Serve anche il modello delle voci.
        val splitter = if (speakers == null) null else try { Turns.Splitter.createOrNull(ctx) } catch (_: Throwable) { null }
        var done = 0
        try {
            while (true) {
                if (isStopped) return Outcome.STOPPED
                Throttle.blockReason(ctx, manual)?.let {
                    prefs.transcribeStatus = it
                    return Outcome.PAUSED
                }
                val all = db.pendingBatch(40)
                if (all.isEmpty()) return Outcome.DONE
                // Questo gruppo di 40 ha già fatto cadere l'app due volte durante TV/voci: lo si fa solo con Parakeet.
                val batchKey = "batch:${all.first().id}"
                val safe = Inflight.shouldSkip(ctx, batchKey)
                val tags = if (safe) db.sfondoOf(all.map { it.id }) else try {
                    Inflight.guard(ctx, SLOT, batchKey) { Sfondo.tagAll(tagger, db, all) }
                } catch (_: Throwable) { emptyMap() }
                // Solo musica: non si trascrive (Whisper inventerebbe frasi) e l'audio si butta subito.
                val music = all.filter { tags[it.id] == Sfondo.MUSICA }
                if (music.isNotEmpty()) {
                    music.forEach { m -> db.markGroup(listOf(m), ""); m.audioPath?.let { File(it).delete() } }
                    done += music.size
                    continue
                }
                val batch = all
                // Prima di tutto si dividono i pezzi con più persone; poi si rilegge la coda con gli interventi nuovi.
                if (!safe && splitter != null && speakers != null) {
                    val split = try { splitTurns(ctx, db, splitter, speakers, batch.filter { tags[it.id] != Sfondo.TV }, tags, deadline) }
                    catch (e: Throwable) { Log.w("TranscribeWorker", "turni", e); false }
                    if (split) continue
                }
                // Le voci della TV non devono insegnare niente al riconoscimento delle persone.
                if (!safe) try {
                    Inflight.guard(ctx, SLOT, batchKey) { speakers?.labelAll(batch.filter { tags[it.id] != Sfondo.TV }) }
                } catch (_: Throwable) {}
                // "tv" come voce finta: un blocco non mescola TV e persone vere.
                val voiceOf = (if (safe) emptyMap<Long, String?>() else speakers?.voices ?: emptyMap()) + batch.filter { tags[it.id] == Sfondo.TV }.associate { it.id to "__tv" }
                val group = Chunker.next(batch, voiceOf) ?: return Outcome.DONE
                // Un pezzo che ha fatto cadere il modello due volte si salta: meglio perdere 25 s che tutta la coda.
                val groupKey = "group:${group.first().id}"
                if (Inflight.shouldSkip(ctx, groupKey)) {
                    Log.w("TranscribeWorker", "salto il pezzo ${group.first().id}: ha fatto cadere il modello")
                    db.markGroup(group, "")
                    group.forEach { g -> g.audioPath?.let { File(it).delete() } }
                    Inflight.skipped(ctx, groupKey)
                    if (safe) Inflight.skipped(ctx, batchKey)
                    done += group.size
                    continue
                }
                val isTv = group.sumOf { if (tags[it.id] == Sfondo.TV) it.endMs - it.startMs else 0L } * 2 >
                    group.sumOf { it.endMs - it.startMs }
                runCatching { if (tags[group.first().id] != null || isTv) db.setSfondoTag(group.first().id, if (isTv) Sfondo.TV else Sfondo.NO) }
                val audio = Chunker.audioOf(group)
                val raw = if (audio.isEmpty()) "" else Inflight.guard(ctx, SLOT, groupKey) { asr.transcribe(audio) }
                val whisperNow = onMac || engine == Engine.WHISPER || (asr as? AutoAsr)?.lastWasWhisper == true
                // Whisper sul silenzio o sul rumore inventa frasi come "Grazie a tutti.": si buttano.
                // Solo punteggiatura ("...") non è una frase.
                val text = if ((whisperNow && Hallucination.isFake(raw)) || raw.none { it.isLetterOrDigit() }) "" else raw
                db.markGroup(group, text)
                if (!isTv && !safe) try { Inflight.guard(ctx, SLOT, groupKey) { speakers?.finishGroup(group) } } catch (_: Throwable) {}
                prefs.lastTranscribedAt = System.currentTimeMillis()
                if (raw.isNotBlank()) Inflight.progress(ctx, batchKey)
                if (audio.isNotEmpty()) Recent.save(ctx, group.first().startMs, audio)
                // Seconda passata con Whisper in carica: si tiene l'audio del blocco finché non è rifinito.
                val usedWhisper = onMac || engine == Engine.WHISPER || (asr as? AutoAsr)?.lastWasWhisper == true
                if (audio.isNotEmpty() && text.isNotBlank() && !usedWhisper && !isTv) {
                    try { Refine.save(ctx, group.first(), audio) } catch (_: Throwable) {}
                }
                group.forEach { g -> g.audioPath?.let { File(it).delete() } }
                done += group.size
                prefs.transcribeStatus = "Trascrivo con $label… ${db.pendingCount()} pezzi rimasti"
                if (manual && prefs.forceTranscribe) runCatching { setForeground(Force.foreground(ctx, prefs.transcribeStatus)) }
                setProgressAsync(workDataOf("done" to done))
                if (System.currentTimeMillis() > deadline) return Outcome.MORE
            }
        } catch (e: Exception) {
            if (onMac && e is java.io.IOException) {
                // Il Mac non risponde più (spento, fuori casa): si torna al telefono, in carica.
                Mac.lost(ctx)
                prefs.transcribeStatus = "Il Mac non risponde più: continuo sul telefono quando è in carica"
                return Outcome.PAUSED
            }
            Log.e("TranscribeWorker", "errore", e)
            prefs.transcribeStatus = "Errore di trascrizione (${engine.label}): ${e.message}"
            return Outcome.PAUSED
        } finally {
            asr.release()
            try { speakers?.release() } catch (_: Throwable) {}
            tagger?.release()
            splitter?.release()
        }
    }

    /**
     * Divide i pezzi in attesa in cui parlano più persone. Ogni gruppo di interventi prende la voce dall'audio
     * di tutti i suoi interventi insieme. true se almeno un pezzo è stato diviso (la coda è cambiata).
     */
    private fun splitTurns(
        ctx: Context, db: Db, splitter: Turns.Splitter, speakers: Speakers.Labeler,
        segs: List<Segment>, tags: Map<Long, String>, deadline: Long,
    ): Boolean {
        val checked = db.turniOf(segs.map { it.id })
        var any = false
        for (s in segs) {
            if (s.id in checked || isStopped) continue
            val f = s.audioPath?.let { File(it) }?.takeIf { it.exists() }
            val key = "split:${s.id}"
            // Ha già fatto cadere l'app due volte: non si divide, si trascrive intero.
            if (Inflight.shouldSkip(ctx, key)) { Inflight.skipped(ctx, key); db.setTurniChecked(s.id); continue }
            // Divisione e voci di ogni intervento (modelli nativi): se l'app cade qui, si sa su quale pezzo.
            val didSplit = Inflight.guard(ctx, SLOT, key) {
                if (f == null || s.endMs - s.startMs < Turns.MIN_SPLIT_MS) { db.setTurniChecked(s.id); return@guard false }
                val audio = Pcm.read(f)
                val turns = splitter.split(audio)
                if (turns.size <= 1 || audio.isEmpty()) { db.setTurniChecked(s.id); return@guard false }
                val sr = Models.SAMPLE_RATE
                fun idx(t: Float) = (t * sr).toInt().coerceIn(0, audio.size)
                fun cut(t: Turns.Turn) = audio.copyOfRange(idx(t.start), idx(t.end))
                val voiceOf = turns.groupBy { it.spk }.mapValues { (_, ts) ->
                    val pieces = ts.map { cut(it) }
                    val joined = FloatArray(pieces.sumOf { it.size })
                    var o = 0
                    for (p in pieces) { p.copyInto(joined, o); o += p.size }
                    runCatching { speakers.assignAudio(joined, s.startMs) }.getOrNull()
                }
                val dur = s.endMs - s.startMs
                val parts = turns.mapIndexed { i, t ->
                    val out = File(f.parentFile, "${f.nameWithoutExtension}_t$i.${f.extension}")
                    out.writeBytes(Pcm.toBytes(cut(t)))
                    val m = voiceOf[t.spk]
                    Db.Part(
                        s.startMs + dur * idx(t.start) / audio.size, s.startMs + dur * idx(t.end) / audio.size,
                        out.absolutePath, m?.voice, m?.score,
                    )
                }
                db.splitSegment(s, parts, tags[s.id])
                f.delete()
                true
            }
            if (!didSplit) continue
            any = true
            if (System.currentTimeMillis() > deadline) break
        }
        return any
    }

    companion object {
        const val NAME = "transcribe"
        private const val SLOT = "trascrizione"
        private const val KEY_MANUAL = "manual"

        fun schedule(
            ctx: Context,
            delayMinutes: Long = 0,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
            manual: Boolean = false,
        ) {
            val prefs = Prefs(ctx)
            val forced = manual || prefs.forceTranscribe
            val constraints = Constraints.Builder()
                .setRequiresCharging(prefs.onlyWhileCharging && !forced && !Mac.recent(ctx))
                .build()
            val req = OneTimeWorkRequestBuilder<TranscribeWorker>()
                .setConstraints(constraints)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_MANUAL to forced))
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, req)
        }

        /** Pulsante "Trascrivi adesso": vedi [Force]. */
        fun runNow(ctx: Context) = Force.start(ctx)
    }
}
