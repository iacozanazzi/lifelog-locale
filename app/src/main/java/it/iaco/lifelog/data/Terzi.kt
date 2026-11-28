package it.iaco.lifelog.data

/**
 * Riservatezza di chi non c'entra: una conversazione lunga in cui Iaco non parla mai (coinquilini in cucina,
 * il tavolo accanto) non va su GitHub. Al suo posto una riga sola: "conversazione senza Iaco, N min".
 * Il testo resta sul telefono, nel diario.
 *
 * Prudenza: si nasconde solo quando la voce di Iaco è stata insegnata e quasi tutto il parlato è di voci
 * riconosciute come altre persone. Se tante righe sono "?" potrebbe esserci Iaco non riconosciuto: si invia.
 * Le righe [tv?] non contano né da una parte né dall'altra. Un momento segnato con ★ non si nasconde mai.
 */
object Terzi {
    /** Silenzio che separa due conversazioni. */
    const val PAUSA_MS = 2 * 60_000L
    /** Durata minima di parlato di altri perché una conversazione venga tolta. */
    const val MIN_MS = 5 * 60_000L
    /** Quota massima di parlato "?" (sul parlato non TV). */
    const val MAX_INCERTO = 0.2

    enum class Chi { IACO, INCERTO, ALTRO }

    data class Riga(val startMs: Long, val endMs: Long, val chi: Chi, val tv: Boolean, val luogo: String?)

    /** Un blocco da togliere: righe [da]..[a] (indici compresi) e minuti da scrivere. */
    data class Blocco(val da: Int, val a: Int, val minuti: Long)

    fun daTogliere(righe: List<Riga>, segni: List<Long>): List<Blocco> {
        val out = mutableListOf<Blocco>()
        var i = 0
        while (i < righe.size) {
            var j = i
            while (j + 1 < righe.size && righe[j + 1].luogo == righe[i].luogo &&
                righe[j + 1].startMs - righe[j].endMs <= PAUSA_MS) j++
            val b = righe.subList(i, j + 1)
            var iaco = 0L; var incerto = 0L; var altri = 0L
            for (r in b) if (!r.tv) when (r.chi) {
                Chi.IACO -> iaco += r.endMs - r.startMs
                Chi.INCERTO -> incerto += r.endMs - r.startMs
                Chi.ALTRO -> altri += r.endMs - r.startMs
            }
            val inizio = b.first().startMs; val fine = b.last().endMs
            val segnato = segni.any { it in inizio..fine }
            if (iaco == 0L && altri >= MIN_MS && incerto <= MAX_INCERTO * (altri + incerto) && !segnato) {
                out += Blocco(i, j, (fine - inizio + 30_000) / 60_000)
            }
            i = j + 1
        }
        return out
    }
}
