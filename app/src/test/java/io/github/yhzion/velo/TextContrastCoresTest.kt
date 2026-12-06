package io.github.yhzion.velo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Each core hears whether text too close to its background in contrast is drawn in a color that reads
 * (`setting{textContrast}`, #653): with its settings as it is made, and again whenever the switch changes. The rule
 * itself is the core's (`native/src/term/Contrast.zig`, tested there and in `rex/test_core.zig`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TextContrastCoresTest {
    private lateinit var app: AppController

    @Before fun start() {
        ShadowVeloCore.commands.clear()
        val (a, remote) = appWithOneRemote(ApplicationProvider.getApplicationContext<Application>())
        app = a
        awaitFirstDial(checkNotNull(app.connectionOf(remote)))
    }

    @After fun stop() {
        app.destroy()
        ShadowVeloCore.commands.clear()
    }

    private fun said() = ShadowVeloCore.commands.filter { "\"textContrast\"" in it }
    private fun textContrast(value: Boolean) = """{"op":"setting","key":"textContrast","value":$value}"""

    @Test fun aCoreHearsTheSwitchOnAsItIsMade() {
        assertEquals(listOf(textContrast(true)), said())
    }

    @Test fun everyCoreHearsTheSwitchEachTimeItChanges() {
        app.addRemote("Garage", "https://garage.example.com")
        ShadowVeloCore.commands.clear()
        app.setting("textContrast", false)
        assertEquals(listOf(textContrast(false), textContrast(false)), said())
        app.setting("textContrast", true)
        assertEquals(listOf(textContrast(false), textContrast(false), textContrast(true), textContrast(true)), said())
    }

    @Test fun aCoreMadeWhileTheSwitchIsOffHearsThatItIsOff() {
        app.settings.saveTextContrast(false)
        app.setting("textContrast", false)
        ShadowVeloCore.commands.clear()
        app.addRemote("Garage", "https://garage.example.com")
        assertEquals(listOf(textContrast(false)), said())
    }
}
