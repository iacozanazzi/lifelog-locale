package it.iaco.lifelog

import android.content.Context

/**
 * Pezzo su cui un modello sta lavorando adesso, scritto subito su disco (commit, non apply).
 * Se un modello va in crash su un pezzo (errore nativo: l'app muore senza lasciare traccia),
 * al giro dopo si sa quale pezzo l'ha fatta cadere. Due cadute (o due errori) sullo stesso
 * pezzo → quel pezzo si salta, così un solo pezzo rotto non blocca più tutta la coda.
 * Successo il 29/11: la coda è rimasta ferma un giorno intero su 145 pezzi del 28.
 */
object Inflight {
    const val MAX_STRIKES = 2
    /** Oltre tanti pezzi saltati di fila il guasto non è nei pezzi ma nel modello: si smette di saltare (e si aspetta). */
    private const val MAX_IN_ROW = 5
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("lifelog_inflight", Context.MODE_PRIVATE)

    /** A inizio lavoro: se il giro prima di questo [slot] è morto a metà, una caduta in più per quel pezzo. */
    fun recover(ctx: Context, slot: String) {
        val s = sp(ctx)
        val key = s.getString("now:$slot", null) ?: return
        s.edit().remove("now:$slot").putInt("s:$key", s.getInt("s:$key", 0) + 1).commit()
    }

    fun shouldSkip(ctx: Context, key: String): Boolean =
        sp(ctx).let { it.getInt("s:$key", 0) >= MAX_STRIKES && it.getInt("fila", 0) < MAX_IN_ROW }

    /** Un pezzo saltato: si conta per la diagnosi e si dimenticano le sue cadute. */
    fun skipped(ctx: Context, key: String) {
        val s = sp(ctx)
        s.edit().remove("s:$key").putInt("saltati", s.getInt("saltati", 0) + 1).putInt("fila", s.getInt("fila", 0) + 1).commit()
    }

    /** Un pezzo trascritto bene: la fila di pezzi saltati ricomincia da zero. */
    fun progress(ctx: Context, vararg clear: String) {
        val e = sp(ctx).edit().remove("fila")
        clear.forEach { e.remove("s:$it") }
        e.apply()
    }

    fun skippedTotal(ctx: Context): Int = sp(ctx).getInt("saltati", 0)

    /** Esegue [block] segnando [key] come "in corso"; un errore conta come una caduta. */
    inline fun <T> guard(ctx: Context, slot: String, key: String, block: () -> T): T {
        begin(ctx, slot, key)
        var ok = false
        try {
            val r = block()
            ok = true
            return r
        } catch (e: Throwable) {
            // Rete (Mac spento o fuori casa) non è colpa del pezzo: non conta.
            if (e !is kotlinx.coroutines.CancellationException && e !is java.io.IOException) strike(ctx, key)
            throw e
        } finally {
            end(ctx, slot, key, ok)
        }
    }

    fun begin(ctx: Context, slot: String, key: String) {
        sp(ctx).edit().putString("now:$slot", key).commit()
    }

    fun end(ctx: Context, slot: String, key: String, ok: Boolean) {
        val e = sp(ctx).edit().remove("now:$slot")
        if (ok) e.remove("s:$key")
        e.commit()
    }

    fun strike(ctx: Context, key: String) {
        val s = sp(ctx)
        s.edit().putInt("s:$key", s.getInt("s:$key", 0) + 1).commit()
    }
}
