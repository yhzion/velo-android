package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Looper
import android.provider.Settings.Global
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What the app hands the core for the hello's client label (#640). Which of the three names the core takes is its
 * own rule (`native/src/rex/protocol.zig`, `clientLabel`, with its cases in `test_model.zig`); here the core is
 * [ShadowVeloCore], which keeps what it is given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ClientLabelTest {
    private var app: AppController? = null

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.onConnect = null
        ShadowVeloCore.labels.clear()
    }

    @Test fun aSavedRemoteIsToldTheDeviceNameReadOffTheMainThreadBeforeItsFirstDial() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).saveRemote("Work", "https://velo.example.ts.net")
        val onMain = CopyOnWriteArrayList<Boolean>()
        // Held while the controller starts, so that its connection is made before the name was read.
        val reading = CountDownLatch(1)
        val toldWhenFirstDialed = CopyOnWriteArrayList<Triple<String?, String?, String?>>()
        ShadowVeloCore.onConnect = { toldWhenFirstDialed += ShadowVeloCore.labels.last() }
        app = AppController(context, FakeRailRules(onLeft = false), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(),
            FakeGlobalTabRules(), deviceName = {
                onMain += (Looper.myLooper() == Looper.getMainLooper())
                reading.await(10, TimeUnit.SECONDS)
                "Fixture phone"
            })

        // The connection was made while the name was still being read: told without one, it does not dial yet.
        await("the read to begin") { onMain.isNotEmpty() }
        assertNull(ShadowVeloCore.labels.last().second)
        assertTrue(toldWhenFirstDialed.isEmpty())

        // The read ends and the dial goes out: the core was told the name first, so its hello names the phone by it.
        reading.countDown()
        await("the saved remote's first dial") { toldWhenFirstDialed.isNotEmpty() }
        val told = toldWhenFirstDialed.first()
        assertNull(told.first)
        assertEquals("Fixture phone", told.second)
        assertEquals(Build.MODEL, told.third)
        assertFalse(onMain.contains(true))
    }

    @Test fun aChangedDeviceNameIsToldToTheCoreOffTheMainThread() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).saveRemote("Work", "https://velo.example.ts.net")
        var name = "First name"
        val onMain = CopyOnWriteArrayList<Boolean>()
        val dialed = CopyOnWriteArrayList<String>()
        ShadowVeloCore.onConnect = { dialed += it }
        app = AppController(context, FakeRailRules(onLeft = false), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(),
            FakeGlobalTabRules(), deviceName = { onMain += (Looper.myLooper() == Looper.getMainLooper()); name })
        await("the saved remote's first dial") { dialed.isNotEmpty() }
        assertEquals("First name", ShadowVeloCore.labels.last().second)

        // The phone is renamed: Android tells the app, which reads the name again and tells the core.
        name = "Renamed phone"
        val until = System.nanoTime() + SECONDS_15
        while (ShadowVeloCore.labels.last().second != name && System.nanoTime() < until) {
            context.contentResolver.notifyChange(Global.getUriFor(Global.DEVICE_NAME), null)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(Triple(null, "Renamed phone", Build.MODEL), ShadowVeloCore.labels.last())
        assertTrue(onMain.isNotEmpty())
        assertFalse(onMain.contains(true))
    }

    private fun await(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + SECONDS_15
        while (!done() && System.nanoTime() < until) Thread.sleep(20)
        if (!done()) fail("timed out waiting for $what")
    }

    private companion object {
        val SECONDS_15 = 15_000_000_000L
    }
}
