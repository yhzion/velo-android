package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The end of a first dial's wait (#569). The row reads "connecting" while the dial waits for the node or the SSH pool,
 * and the core reads "connecting" once it dials, so no new status tells of the end; yet the SSH question poll leaves a
 * waiting remote out ([questionPollMs]), so an unknown host key went unasked for 120 s on a cold start. The status
 * listener hears the wait end however it ends: the node runs ([HostConnection.redial]), it will not run or the pool is
 * ready ([HostConnection.dialIfWaiting]), the wait runs out, or the user reconnects. The listener here keeps what
 * [AppController]'s gives the poll: a dialing ssh login that no longer waits, which the core's rule reads every 300 ms
 * (`native/src/rex/SshQuestionPoll.zig`, "the queue is read every 300 ms while an SSH login dials for the first time").
 * [SshQuestionPollPathTest] takes [AppController]'s own way. The core is [ShadowVeloCore].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionWaitTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val conns = mutableListOf<HostConnection>()
    /** What the question poll would be given, each time the status listener heard the connection. */
    private val heard = mutableListOf<SshDialState>()

    @After fun clear() = conns.forEach { it.destroy() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** An ssh login whose first dial waits for the node, as on a cold start with the app's node on. */
    private fun waiting(): HostConnection {
        val prefs = context.getSharedPreferences("wait", Context.MODE_PRIVATE)
        val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs))
        return HostConnection(
            TARGET, env, initiallyParked = false, waitForNode = true, onConnectivityChanged = {},
            onStatusChanged = { c ->
                heard += SshDialState(c.url, c.state.status, c.stoppedOn, c.waitingToDial)
            },
        ).also { conn ->
            conns += conn
            // The core's first state, before it dials: the row reads it as connecting.
            conn.publish(UiState(status = "idle"))
            idle()
        }
    }

    /** The core dialed: it reads "connecting", the status the row had while it waited. */
    private fun HostConnection.coreDials() {
        publish(UiState(status = "connecting"))
        idle()
    }

    @Test fun theNodeThatRunsEndsTheWaitAndTheQuestionPollHearsIt() {
        val conn = waiting()
        assertEquals(0L, conn.dials)
        assertEquals("connecting", conn.state.status)
        assertEquals(emptyList<SshDialState>(), heard)

        conn.redial()
        conn.coreDials()

        assertEquals(1L, conn.dials)
        assertEquals(listOf(dialing), heard)
    }

    @Test fun aNodeThatWillNotRunEndsTheWaitToo() {
        val conn = waiting()
        conn.dialIfWaiting()
        conn.coreDials()
        assertEquals(1L, conn.dials)
        assertEquals(listOf(dialing), heard)
    }

    @Test fun aWaitThatRunsOutEndsToo() {
        val conn = waiting()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(HostConnection.NODE_WAIT_MS))
        conn.coreDials()
        assertEquals(1L, conn.dials)
        assertEquals(listOf(dialing), heard)
    }

    @Test fun aReconnectDuringTheWaitEndsItToo() {
        val conn = waiting()
        conn.reconnect()
        conn.coreDials()
        assertEquals(1L, conn.dials)
        assertEquals(listOf(dialing), heard)
    }

    @Test fun aDialOnceTheWaitEndedTellsNothingMore() {
        val conn = waiting()
        conn.redial()
        conn.coreDials()
        // Another network: the core dials again, and its status says the rest.
        conn.redial()
        conn.dialIfWaiting()
        idle()
        assertEquals(2L, conn.dials)
        assertEquals(1, heard.size)
    }

    private companion object {
        const val TARGET = "ssh://t569@127.0.0.1:18569"
        /** The ssh login dials and no longer waits: the poll reads it every 300 ms. */
        val dialing = SshDialState(TARGET, "connecting", stoppedOn = null, waiting = false)
    }
}
