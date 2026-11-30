package it.iaco.lifelog

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MacTest {
    private val ctx: Application get() = RuntimeEnvironment.getApplication()

    @Test fun senzaImprontaValidaIlMacNonSiUsa() {
        Mac.saveConfig(ctx, """{"impronta": "abc", "porta": 8765}""")
        assertFalse(Mac.configured(ctx))
        assertFalse(Mac.recent(ctx))
    }

    @Test fun lImprontaSiAccettaAncheConDuePuntiEMaiuscole() {
        val fp = (1..32).joinToString(":") { "AB" }
        Mac.saveConfig(ctx, """{"impronta": "$fp"}""")
        assertTrue(Mac.configured(ctx))
        assertFalse(Mac.recent(ctx)) // configurato ma mai visto: si aspetta la carica come prima
    }
}
