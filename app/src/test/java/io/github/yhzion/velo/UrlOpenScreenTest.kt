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
 * Each core hears whether Velo is on the phone's screen (`setting{onScreen}`, #559): the core opens no link for a
 * request that came while Velo was behind another app, and that rule is the core's (`UrlOpen.Gate` in
 * `rex/UrlOpen.zig`, tested there and in `rex/test_core.zig`). Here: the app says so when the screen state
 * changes, once for each change, and a core made later hears the state of that moment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class UrlOpenScreenTest {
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

    private fun said() = ShadowVeloCore.commands.filter { "\"onScreen\"" in it }
    private fun onScreen(value: Boolean) = """{"op":"setting","key":"onScreen","value":$value}"""

    @Test fun aCoreMadeBeforeVeloIsOnScreenHearsThatItIsNot() {
        assertEquals(listOf(onScreen(false)), said())
    }

    @Test fun eachCoreHearsOnceWhenVeloComesToTheScreenAndOnceWhenItLeaves() {
        ShadowVeloCore.commands.clear()
        app.resumedActivities++
        assertEquals(listOf(onScreen(true)), said())
        // A second window of Velo, as beside the first in split screen: Velo was on screen already.
        app.resumedActivities++
        app.resumedActivities--
        assertEquals(listOf(onScreen(true)), said())
        app.resumedActivities--
        assertEquals(listOf(onScreen(true), onScreen(false)), said())
    }

    @Test fun aCoreMadeWhileVeloIsOnScreenHearsSoWithItsSettings() {
        app.resumedActivities++
        ShadowVeloCore.commands.clear()
        app.addRemote("Garage", "https://garage.example.com")
        assertEquals(listOf(onScreen(true)), said())
        app.resumedActivities--
    }
}
