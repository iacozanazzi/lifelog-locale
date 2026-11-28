package it.iaco.lifelog.data

import it.iaco.lifelog.data.Terzi.Chi
import it.iaco.lifelog.data.Terzi.Riga
import org.junit.Assert.assertEquals
import org.junit.Test

class TerziTest {
    private val m = 60_000L
    /** Righe da 20 s ogni 25 s per [min] minuti, a partire da [da] minuti. */
    private fun parlato(da: Long, min: Long, chi: (Int) -> Chi, luogo: String? = null) =
        (0 until (min * m / 25_000).toInt()).map { k -> Riga(da * m + k * 25_000L, da * m + k * 25_000L + 20_000, chi(k), false, luogo) }

    @Test fun conversazioneDiAltriLungaSiToglie() {
        val r = parlato(0, 8, { Chi.ALTRO })
        val b = Terzi.daTogliere(r, emptyList())
        assertEquals(1, b.size)
        assertEquals(0, b[0].da); assertEquals(r.size - 1, b[0].a); assertEquals(8L, b[0].minuti)
    }

    @Test fun seIacoDiceUnaFraseResta() {
        val r = parlato(0, 8, { if (it == 5) Chi.IACO else Chi.ALTRO })
        assertEquals(0, Terzi.daTogliere(r, emptyList()).size)
    }

    @Test fun troppeVociIncerteResta() {
        val r = parlato(0, 8, { if (it % 3 == 0) Chi.INCERTO else Chi.ALTRO })
        assertEquals(0, Terzi.daTogliere(r, emptyList()).size)
    }

    @Test fun conversazioneCortaResta() =
        assertEquals(0, Terzi.daTogliere(parlato(0, 3, { Chi.ALTRO }), emptyList()).size)

    @Test fun momentoSegnatoResta() =
        assertEquals(0, Terzi.daTogliere(parlato(0, 8, { Chi.ALTRO }), listOf(4 * m)).size)

    @Test fun silenzioSeparaLeConversazioni() {
        // Iaco parla, 10 minuti di silenzio, poi altri parlano tra loro: si toglie solo la seconda.
        val r = parlato(0, 6, { Chi.IACO }) + parlato(16, 7, { Chi.ALTRO })
        val b = Terzi.daTogliere(r, emptyList())
        assertEquals(1, b.size)
        assertEquals(parlato(0, 6, { Chi.IACO }).size, b[0].da)
    }

    @Test fun cambioDiLuogoSeparaLeConversazioni() {
        val r = parlato(0, 6, { Chi.IACO }, "Casa") + parlato(6, 7, { Chi.ALTRO }, "Bar")
        assertEquals(1, Terzi.daTogliere(r, emptyList()).size)
    }
}
