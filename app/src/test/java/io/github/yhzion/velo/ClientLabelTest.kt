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
import org.junit.Before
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
 * [ShadowVeloCore], which keeps what it is given. The device name is read where [AppController] asks for it, never
 * on the main thread, and each test stands in for the read. The app's node is [ShadowTailnetNative], started by one
 * test that has it come up while a dial waits.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class, ShadowTailnetNative::class],
    instrumentedPackages = [CorePackage])
class ClientLabelTest {
    private var app: AppController? = null

    /** What another test left of the names it handed its core would be read as this test's own. */
    @Before fun clear() {
        ShadowVeloCore.labels.clear()
    }

    @After fun destroy() {
        // What the test queued on [SystemCalls] ends before anything is taken apart, so that nothing of it lands later.
        finishSystemCalls()
        app?.destroy()
        Tailnet.stop()
        idle()
        ShadowTailnetNative.status = ShadowTailnetNative.STARTING
        ShadowVeloCore.onConnect = null
        ShadowVeloCore.labels.clear()
    }

    @Test fun aSavedRemoteIsToldTheDeviceNameReadOffTheMainThreadBeforeItsFirstDial() {
        val onMain = CopyOnWriteArrayList<Boolean>()
        // Held while the controller starts, so that its connection is made before the name was read.
        val reading = CountDownLatch(1)
        val toldWhenFirstDialed = CopyOnWriteArrayList<Triple<String?, String?, String?>>()
        ShadowVeloCore.onConnect = { toldWhenFirstDialed += ShadowVeloCore.labels.last() }
        app = controller(onMain) { reading.await(10, TimeUnit.SECONDS); "Fixture phone" }
        try {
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
        } finally {
            // Ends the read were the test to stop midway: it holds the one thread the system calls run on.
            reading.countDown()
        }
    }

    @Test fun aChangedDeviceNameIsToldToTheCoreOffTheMainThread() {
        var name = "First name"
        val onMain = CopyOnWriteArrayList<Boolean>()
        val dialed = CopyOnWriteArrayList<String>()
        ShadowVeloCore.onConnect = { dialed += it }
        app = controller(onMain) { name }
        await("the saved remote's first dial") { dialed.isNotEmpty() }
        assertEquals("First name", ShadowVeloCore.labels.last().second)

        // The phone is renamed: Android tells the app, which reads the name again and tells the core.
        name = "Renamed phone"
        await("the renamed phone to be told") {
            context().contentResolver.notifyChange(Global.getUriFor(Global.DEVICE_NAME), null)
            ShadowVeloCore.labels.last().second == name
        }
        assertEquals(Triple(null, "Renamed phone", Build.MODEL), ShadowVeloCore.labels.last())
        assertTrue(onMain.isNotEmpty())
        assertFalse(onMain.contains(true))
    }

    @Test fun aNodeThatCameUpWhileADialWaitedForItsGateIsNotUndoneByTheDial() {
        val onMain = CopyOnWriteArrayList<Boolean>()
        val began = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val toldWhenFirstDialed = CopyOnWriteArrayList<Triple<String?, String?, String?>>()
        ShadowVeloCore.onConnect = { toldWhenFirstDialed += ShadowVeloCore.labels.last() }
        // The app's node is on and never ran: a connection does not wait for it, and its dial waits for the gate.
        app = controller(onMain, tailnet = true) {
            began.countDown()
            reading.await(10, TimeUnit.SECONDS)
            "Fixture phone"
        }
        try {
            await("the read to begin") { began.count == 0L }

            // The node comes up meanwhile. Each core is told its name, and the redial that asks for ends at the
            // dial already waiting.
            ShadowTailnetNative.status = ShadowTailnetNative.RUNNING
            await("the node to run") { Tailnet.state is TailnetState.Running }
            assertEquals(Tailnet.state, Tailnet.nodeState)
            assertEquals("phone.example.ts.net", ShadowVeloCore.labels.last().first)

            // The gate opens and the dial goes out: it tells the core the names as they are then, not as they were
            // when it began to wait, so its hello names the phone by the node.
            reading.countDown()
            await("the saved remote's first dial") { toldWhenFirstDialed.isNotEmpty() }
            assertEquals(Triple("phone.example.ts.net", "Fixture phone", Build.MODEL), toldWhenFirstDialed.first())
            assertFalse(onMain.contains(true))
        } finally {
            reading.countDown()
        }
    }

    @Test fun aNameChangedWhileTheFirstReadRunsIsReadAfterIt() {
        var name = "First name"
        val onMain = CopyOnWriteArrayList<Boolean>()
        // The first read holds the name it began with, until let go.
        val held = CountDownLatch(1)
        val reading = CountDownLatch(1)
        app = controller(onMain) {
            val read = name
            if (held.count > 0) {
                held.countDown()
                reading.await(10, TimeUnit.SECONDS)
            }
            read
        }
        try {
            await("the first read to hold") { held.count == 0L }

            // The phone is renamed meanwhile. Reads run one at a time, in the order asked: this one waits for the
            // first and lands after it, so the later name is the one kept and told.
            name = "Renamed phone"
            context().contentResolver.notifyChange(Global.getUriFor(Global.DEVICE_NAME), null)
            idle()
            reading.countDown()
            await("the renamed phone to be told") { ShadowVeloCore.labels.last().second == "Renamed phone" }
            Thread.sleep(50)
            idle()
            assertEquals("Renamed phone", ShadowVeloCore.labels.last().second)
            assertFalse(onMain.contains(true))
        } finally {
            reading.countDown()
        }
    }

    /** A controller with one saved remote, which connects as it is made; [deviceName] stands in for the system's read. */
    private fun controller(onMain: MutableList<Boolean>, tailnet: Boolean = false, deviceName: () -> String?): AppController {
        val context = context()
        val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
        HostStore(prefs).saveRemote("Work", "https://velo.example.ts.net")
        prefs.edit().putBoolean("tailnet", tailnet).commit()
        return AppController(context, FakeRailRules(onLeft = false), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(),
            FakeGlobalTabRules(), deviceName = { onMain += (Looper.myLooper() == Looper.getMainLooper()); deviceName() }).also { app = it }
    }

    private fun context() = ApplicationProvider.getApplicationContext<Application>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun finishSystemCalls() {
        val ran = CountDownLatch(1)
        SystemCalls.submit { ran.countDown() }
        assertTrue(ran.await(5, TimeUnit.SECONDS))
    }

    /** Until [done]: what the node's status posts to the main thread runs meanwhile. */
    private fun await(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + SECONDS_15
        while (!done() && System.nanoTime() < until) {
            idle()
            Thread.sleep(20)
        }
        if (!done()) fail("timed out waiting for $what")
    }

    private companion object {
        val SECONDS_15 = 15_000_000_000L
    }
}
