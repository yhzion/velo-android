package io.github.yhzion.velo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.BoldBright
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Each core hears which themes draw bold text in their bright colors (`setting{boldBright}`, #908): with its settings
 * as it is made, and again whenever the choice changes. The remap itself is the core's (`native/src/term/Renderer.zig`,
 * tested there and in `rex/test_core.zig`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class BoldBrightCoresTest {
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

    private fun said() = ShadowVeloCore.commands.filter { "\"boldBright\"" in it }
    private fun boldBright(value: String) = """{"op":"setting","key":"boldBright","value":"$value"}"""

    @Test fun aCoreHearsOffAsItIsMade() {
        assertEquals(listOf(boldBright("off")), said())
    }

    @Test fun everyCoreHearsTheChoiceEachTimeItChanges() {
        app.addRemote("Garage", "https://garage.example.com")
        ShadowVeloCore.commands.clear()
        app.setting("boldBright", BoldBright.Dark.saved)
        assertEquals(listOf(boldBright("dark"), boldBright("dark")), said())
        app.setting("boldBright", BoldBright.Light.saved)
        assertEquals(listOf(boldBright("dark"), boldBright("dark"), boldBright("light"), boldBright("light")), said())
    }

    @Test fun aCoreMadeWhileTheChoiceIsDarkHearsThatItIsDark() {
        app.settings.saveBoldBright(BoldBright.Dark)
        app.setting("boldBright", BoldBright.Dark.saved)
        ShadowVeloCore.commands.clear()
        app.addRemote("Garage", "https://garage.example.com")
        assertEquals(listOf(boldBright("dark")), said())
    }
}
