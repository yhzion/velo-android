package io.github.yhzion.velo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.UndoCloseLasts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Each core hears how long a close is held for Undo Close (`setting{undoCloseSecs}`, #793): with its settings as it is
 * made, and again whenever the pick in Appearance changes, with 0 for Off. What the core does with the seconds is the
 * core's rule (`native/src/rex/Core.zig`, tested there).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class UndoCloseSettingCoresTest {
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

    private fun said() = ShadowVeloCore.commands.filter { "\"undoCloseSecs\"" in it }
    private fun held(value: Int) = """{"op":"setting","key":"undoCloseSecs","value":$value}"""

    @Test fun aCoreHearsTheDefaultMinuteAsItIsMade() {
        assertEquals(listOf(held(60)), said())
    }

    @Test fun everyCoreHearsTheChosenTimeEachTimeItChanges() {
        app.addRemote("Garage", "https://garage.example.com")
        ShadowVeloCore.commands.clear()
        app.settings.saveUndoCloseLasts(UndoCloseLasts.Minutes5)
        app.setting("undoCloseSecs", UndoCloseLasts.Minutes5.secs)
        assertEquals(listOf(held(300), held(300)), said())
        app.settings.saveUndoCloseLasts(UndoCloseLasts.Off)
        app.setting("undoCloseSecs", UndoCloseLasts.Off.secs)
        assertEquals(listOf(held(300), held(300), held(0), held(0)), said())
    }

    @Test fun aCoreMadeWhileTheTimeIsOffHearsThatNoHoldIsAskedFor() {
        app.settings.saveUndoCloseLasts(UndoCloseLasts.Off)
        app.setting("undoCloseSecs", UndoCloseLasts.Off.secs)
        ShadowVeloCore.commands.clear()
        app.addRemote("Garage", "https://garage.example.com")
        assertEquals(listOf(held(0)), said())
    }
}
