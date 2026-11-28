package it.iaco.lifelog.people

import it.iaco.lifelog.people.Turns.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {
    private fun bounds(t: List<Turn>) = t.drop(1).map { Math.round(it.start * 100) / 100f }

    /** Uscita vera del modello (28/11) sul dialogo sintetico: A e B si alternano, A diviso in due gruppi (1 e 2). */
    @Test fun dialogoADueVoci() {
        val raw = listOf(
            Turn(0.10f, 2.17f, 1), Turn(3.02f, 4.79f, 1), Turn(5.13f, 7.08f, 0), Turn(7.24f, 7.71f, 2),
            Turn(7.91f, 9.73f, 0), Turn(10.05f, 13.02f, 2), Turn(13.45f, 13.99f, 0), Turn(14.05f, 15.72f, 2),
            Turn(15.98f, 18.10f, 0),
        )
        val t = Turns.plan(raw, 18.12f)
        // Cambi veri: 4,96-5,14 · 6,99-7,22 · 7,84-8,06 · 9,81-10,08 · 13,19-13,49 · 13,98-14,12 · 15,84-15,96
        assertEquals(listOf(4.95f, 7.15f, 7.8f, 9.9f, 13.25f, 14.0f, 15.85f), bounds(t))
        assertEquals(0f, t.first().start, 0.001f); assertEquals(18.12f, t.last().end, 0.001f)
    }

    @Test fun sovrapposizioniVinceIlCorto() {
        // Il modello int8 dava un segmento lungo di B con dentro un "Davvero?" di A.
        val t = Turns.plan(listOf(Turn(0f, 5f, 0), Turn(2f, 2.6f, 1)), 5f)
        assertEquals(listOf(0, 1, 0), t.map { it.spk })
        assertEquals(listOf(2f, 2.6f), bounds(t))
    }

    @Test fun monologoRestaIntero() {
        val t = Turns.plan(listOf(Turn(0.03f, 11.76f, 0)), 11.74f)
        assertEquals(1, t.size)
    }

    @Test fun interventiCortissimiSiUnisconoAlVicino() {
        val t = Turns.plan(listOf(Turn(0f, 3f, 0), Turn(3f, 3.2f, 1), Turn(3.2f, 6f, 0)), 6f)
        assertEquals(1, t.size)
    }

    @Test fun niente() {
        val t = Turns.plan(emptyList(), 4f)
        assertEquals(1, t.size)
        assertTrue(t[0].end == 4f)
    }
}
