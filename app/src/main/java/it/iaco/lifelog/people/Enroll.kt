package it.iaco.lifelog.people

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import it.iaco.lifelog.Db
import it.iaco.lifelog.Models
import it.iaco.lifelog.Pause
import it.iaco.lifelog.Prefs
import it.iaco.lifelog.data.Assistant
import kotlin.math.sqrt

/**
 * La voce di Iaco, insegnata una volta: 40 secondi di parlato libero, con il telefono dove sta di solito.
 * Prima "Sono io" sceglieva una voce già raccolta, ma il 26/11 quella voce mescolava Iaco, altre persone e il tram.
 * Qui l'impronta nasce pulita: tante finestre da 3 s della sola voce di Iaco, mediate.
 * Le frasi già trascritte non cambiano (il loro audio non c'è più): vale dalle prossime trascrizioni.
 */
object Enroll {
    const val SECONDS = 40
    private const val WIN_S = 3
    private const val MIN_WINDOWS = 6
    /** Coerenza minima (coseno medio delle finestre con la media): sotto, c'erano rumore o altre voci. */
    const val MIN_CONSISTENCY = 0.6f

    private fun sp(ctx: Context) = ctx.getSharedPreferences("lifelog", Context.MODE_PRIVATE)
    /** "me_enrolled_2": le impronte insegnate prima del 28/11 sera si erano mescolate con altre voci, vanno rifatte. */
    fun done(ctx: Context) = sp(ctx).getBoolean("me_enrolled_2", false)

    /** Registra [SECONDS] secondi (la registrazione di sottofondo va in pausa intanto) e crea l'impronta. */
    @SuppressLint("MissingPermission")
    fun recordAndEnroll(ctx: Context, onTick: (Int) -> Unit): String {
        if (!Speakers.ready(ctx)) return "Prima scarica il riconoscimento delle voci."
        val sr = Models.SAMPLE_RATE
        val paused = Prefs(ctx).recordingWanted && Pause.start(ctx, 2)
        if (paused) Thread.sleep(1_500) // il servizio libera il microfono entro un secondo
        val audio = FloatArray(sr * SECONDS)
        try {
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr * 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return "Il microfono non è disponibile: riprova tra poco." }
            val buf = ShortArray(1024)
            var got = 0
            var lastTick = -1
            rec.startRecording()
            try {
                while (got < audio.size) {
                    val n = rec.read(buf, 0, minOf(buf.size, audio.size - got))
                    if (n <= 0) break
                    for (i in 0 until n) audio[got + i] = buf[i] / 32768f
                    got += n
                    val left = SECONDS - got / sr
                    if (left != lastTick) { lastTick = left; onTick(left) }
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
            if (got < sr * 20) return "Registrazione interrotta: riprova."
            return enroll(ctx, audio.copyOf(got))
        } finally {
            if (paused) Pause.resume(ctx)
        }
    }

    fun enroll(ctx: Context, audio: FloatArray): String {
        val sr = Models.SAMPLE_RATE
        val cfg = SpeakerEmbeddingExtractorConfig(model = Speakers.modelFile(ctx).absolutePath, numThreads = 2, debug = false, provider = "cpu")
        val ex = SpeakerEmbeddingExtractor(config = cfg)
        try {
            val win = WIN_S * sr
            val hop = win / 2
            val embs = mutableListOf<FloatArray>()
            var i = 0
            while (i + win <= audio.size) {
                val w = audio.copyOfRange(i, i + win)
                if (rms(w) > 0.004f) embed(ex, w)?.let { embs += it }
                i += hop
            }
            if (embs.size < MIN_WINDOWS) return "Ho sentito troppo poco parlato: riprova parlando un po' più a lungo o più forte."
            val dim = embs.first().size
            val c = Vec.norm(FloatArray(dim) { d -> embs.sumOf { it[d].toDouble() }.toFloat() / embs.size })
            val consistency = embs.map { Vec.cos(it, c) }.average().toFloat()
            if (consistency < MIN_CONSISTENCY) {
                return "C'era troppo rumore o più di una voce (coerenza %.2f): riprova in un posto più tranquillo.".format(consistency)
            }
            val db = Db.get(ctx)
            val bank = VoiceBank(db.loadVoices())
            val old = bank.get(Voice.ME)
            val now = System.currentTimeMillis()
            val samples = embs.sortedByDescending { Vec.cos(it, c) }.take(8)
            bank.put(Voice(Voice.ME, 0, null, null, c, samples, (old?.seconds ?: 0.0) + audio.size.toDouble() / sr,
                old?.firstMs ?: now, now, now))
            bank.drainChanged().forEach { db.saveVoice(it) }
            sp(ctx).edit().putBoolean("me_enrolled", true).putBoolean("me_enrolled_2", true).putFloat("me_consistency", consistency).apply()
            Assistant.uploadSoon(ctx)
            return "Fatto: da ora le frasi con la tua voce avranno il tuo nome."
        } finally {
            runCatching { ex.release() }
        }
    }

    private fun rms(x: FloatArray): Float {
        var s = 0.0
        for (v in x) s += v * v
        return sqrt(s / x.size).toFloat()
    }

    private fun embed(ex: SpeakerEmbeddingExtractor, audio: FloatArray): FloatArray? {
        val st = ex.createStream()
        try {
            st.acceptWaveform(audio, Models.SAMPLE_RATE)
            st.inputFinished()
            if (!ex.isReady(st)) return null
            return Vec.norm(ex.compute(st))
        } finally {
            st.release()
        }
    }
}
