package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A connection and the forwards the person chose to restore (#1421), across the end of the app's process: each
 * [connection] here starts as a new process does, with what the last one stored. The core is [ShadowVeloCore].
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionRestoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = context.getSharedPreferences("restore", Context.MODE_PRIVATE)
    private val url = "https://studio.tailnet.example"
    private val open = mutableListOf<HostConnection>()

    private fun store() = HostStore(prefs)

    private fun connection(): HostConnection {
        val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), store())
        return HostConnection(url, env, initiallyParked = false, onConnectivityChanged = {}).also(open::add)
    }

    private fun state(vararg forwards: ForwardInfo) = UiState(status = "connected", server = "studio", forwards = forwards.toList())

    private val restored get() = ShadowVeloCore.forwardsRestored.toList()

    /** Lets the workers' answers arrive until [done], or for a moment when nothing is expected. */
    private fun settle(done: () -> Boolean = { false }) {
        val until = System.currentTimeMillis() + if (done()) 0 else 3_000
        while (!done() && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun quiet() {
        repeat(40) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
    }

    @Before fun start() {
        prefs.edit().clear().apply()
        store().saveRemote("Studio", url)
        ShadowVeloCore.forwardsRestored.clear()
        ShadowVeloCore.forwardsClosed.clear()
        ShadowVeloCore.restoreAnswer = { """{"status":"ok","port":$it,"block":"block:again"}""" }
    }

    @After fun stop() {
        open.forEach { it.destroy() }
        ShadowVeloCore.restoreAnswer = null
    }

    @Test fun onlyTheForwardThePersonChoseComesBackInTheNextProcess() {
        val first = connection()
        first.publish(state(ForwardInfo("block:1", "localhost", 5173, 41000), ForwardInfo("block:2", "localhost", 3000, 3000)))
        quiet()
        first.saveForward(SavedForward("localhost", 5173, 41000), on = true)
        quiet()
        assertEquals("it runs", 0, restored.size)
        first.destroy()

        val second = connection()
        quiet()
        assertEquals("not before the remote is connected", 0, restored.size)
        second.publish(state())
        settle { restored.isNotEmpty() }
        quiet()
        assertEquals(listOf(Triple("", "localhost:5173", 41000)), restored)
    }

    @Test fun aForwardWhoseTunnelIsGoneIsMadeAgainOnItsMachine() {
        store().savedForwards.set(url, SavedForward("localhost", 5173, 5173, rexHost = "host:b"), true)
        val conn = connection()
        val forward = ForwardInfo("block:1", "localhost", 5173, 5173, rexHost = "host:b")
        conn.publish(state(forward))
        quiet()
        assertEquals(0, restored.size)
        conn.publish(state(forward.copy(gone = true)))
        settle { restored.isNotEmpty() }
        assertEquals(listOf(Triple("host:b", "localhost:5173", 5173)), restored)
    }

    @Test fun oneThatWasStoppedNeverComesBackWhateverStoppedIt() {
        val conn = connection()
        conn.publish(state(ForwardInfo("block:1", "localhost", 5173, 5173)))
        quiet()
        conn.saveForward(SavedForward("localhost", 5173, 5173), on = true)
        // The palette, Rex Blocks and Settings all end a forward with this.
        conn.closeForward("block:1")
        settle { ShadowVeloCore.forwardsClosed.isNotEmpty() }
        conn.publish(state())
        quiet()
        assertEquals(0, restored.size)
        assertTrue(store().savedForwards.of(url).isEmpty())
        conn.destroy()
        connection().publish(state())
        quiet()
        assertEquals(0, restored.size)
    }

    @Test fun aSignInsTemporaryForwardIsNotOneToRestore() {
        store().savedForwards.set(url, SavedForward("localhost", 9000, 9000), true)
        val conn = connection()
        conn.publish(state(ForwardInfo("block:1", "localhost", 9000, 9000, callbackHost = "127.0.0.1")))
        settle { restored.isNotEmpty() }
        assertEquals("the saved one is another forward", 1, restored.size)
        conn.closeForward("block:1")
        assertEquals("a sign-in that ends forgets nothing", 1, store().savedForwards.of(url).size)
    }
}
