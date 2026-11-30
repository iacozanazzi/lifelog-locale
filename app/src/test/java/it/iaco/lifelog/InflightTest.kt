package it.iaco.lifelog

import android.app.Application
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InflightTest {
    private val ctx: Application get() = RuntimeEnvironment.getApplication()

    @Test fun unPezzoCheFaCadereLAppDueVolteSiSalta() {
        // Crash nativo: l'app muore con il pezzo "in corso", il giro dopo se ne accorge.
        Inflight.begin(ctx, "t", "group:7"); Inflight.recover(ctx, "t")
        assertFalse(Inflight.shouldSkip(ctx, "group:7"))
        Inflight.begin(ctx, "t", "group:7"); Inflight.recover(ctx, "t")
        assertTrue(Inflight.shouldSkip(ctx, "group:7"))
        Inflight.skipped(ctx, "group:7")
        assertFalse(Inflight.shouldSkip(ctx, "group:7"))
        assertEquals(1, Inflight.skippedTotal(ctx))
    }

    @Test fun unErroreContaComeUnaCadutaEUnSuccessoLaCancella() {
        runCatching { Inflight.guard(ctx, "t", "group:9") { error("rotto") } }
        Inflight.guard(ctx, "t", "group:9") { "ok" }
        assertFalse(Inflight.shouldSkip(ctx, "group:9"))
        repeat(2) { runCatching { Inflight.guard(ctx, "t", "group:9") { error("rotto") } } }
        assertTrue(Inflight.shouldSkip(ctx, "group:9"))
    }

    @Test fun seSiSaltanoTroppiPezziDiFilaIlGuastoÈNelModelloESiSmette() {
        repeat(5) { i -> repeat(2) { Inflight.strike(ctx, "g:$i") }; Inflight.skipped(ctx, "g:$i") }
        repeat(2) { Inflight.strike(ctx, "g:x") }
        assertFalse(Inflight.shouldSkip(ctx, "g:x"))
        Inflight.progress(ctx)
        assertTrue(Inflight.shouldSkip(ctx, "g:x"))
    }

    @Test fun ilLavoroFinitoBeneNonLasciaNienteInCorso() {
        Inflight.guard(ctx, "t", "group:1") { 1 }
        Inflight.recover(ctx, "t")
        assertFalse(Inflight.shouldSkip(ctx, "group:1"))
    }
}
