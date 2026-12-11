package io.github.yhzion.velo

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.FailureReason
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A connection's dials and the dial each failure answers (#545, recheck of PR #555): what a home-screen shortcut's
 * Try Again tells its own dial's failure by ([ShortcutProgress.nextAttempt], `Shortcut.zig`'s `failure_dial`). The
 * core is [ShadowVeloCore]; its `connect` hook stands for a core that reports a failure while it dials.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionDialsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val conns = mutableListOf<HostConnection>()

    @After fun clear() {
        ShadowVeloCore.onConnect = null
        conns.forEach { it.destroy() }
    }

    /** A connection that is down: it dialed once as it started (the CA export of a test has ended). */
    private fun down(): HostConnection =
        fakeConnection(context, UiState(server = "down", status = "connecting")).also { conns += it; idle() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun eachDialIsCountedAndTheFirstIsTheConnectionsOwn() {
        val conn = down()
        // Counted by init's dial, and not cleared after it by an initializer declared below init.
        assertEquals(1L, conn.dials)
        conn.reconnect()
        assertEquals(2L, conn.dials)
    }

    @Test fun aRefusalTheCoreReportsWhileItDialsCarriesThatDial() {
        // The count goes up before `connect`: a refusal the core reports from inside the call (a bad address) is the
        // new dial's, so a Try Again that counts from it shows it at once.
        val conn = down()
        ShadowVeloCore.onConnect = { conn.onError("connect_failed", "could not reach the server", "") }
        conn.reconnect()
        idle()
        assertNotNull(conn.failure)
        assertEquals(2L, conn.failureDial)
    }

    @Test fun aFailureMainLearnsOfLateCarriesTheDialItAnswers() {
        // The core hands over a failure of dial 1; before main runs it, the user dials again (dial 2). The failure
        // keeps dial 1, which a Try Again counting from dial 2 does not take for its own.
        val conn = down()
        conn.onError("connect_failed", "could not reach the server", "")
        conn.reconnect()
        idle()
        assertNotNull(conn.failure)
        assertEquals(1L, conn.failureDial)
    }

    @Test fun anInterruptedLinkCarriesItsDialToo() {
        val conn = down()
        conn.reconnect()
        conn.onError("link_interrupted", "ConnectionClosed", "")
        idle()
        assertEquals("link_interrupted", conn.failure?.code)
        assertEquals(2L, conn.failureDial)
    }

    @Test fun aChangedKeyAtAJumpHostIsTheOneTheRemoteDetailsActOn() {
        // The core names the hop the failure was at (#887): the remote's own key is not the one to forget then.
        val hop = "ssh://ops@bastion.example"
        val conn = down()
        ConnectionEnds.forget(conn.url)
        conn.onError("host_key_changed", "Jump host ops@bastion.example: Velo blocked the connection.", "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub", hop)
        idle()
        assertEquals(FailureReason.KeyChanged, ConnectionEnds.lastError(conn.url))
        assertEquals(hop, ConnectionEnds.changedKeyHost(conn.url))
        // A failure of the remote's own ends that, and so does a connection made. One of another kind at the hop is no key to forget.
        conn.onError("unreachable", "Velo couldn't reach the server.", "")
        idle()
        assertNull(ConnectionEnds.changedKeyHost(conn.url))
        conn.onError("unreachable", "Velo couldn't reach lab on port 22 through the jump host bastion.example.", "", hop)
        idle()
        assertNull("a hop's failure of another kind", ConnectionEnds.changedKeyHost(conn.url))
        conn.onError("host_key_changed", "Jump host ops@bastion.example: Velo blocked the connection.", "", hop)
        idle()
        assertEquals(hop, ConnectionEnds.changedKeyHost(conn.url))
        ConnectionEnds.reached(conn.url)
        assertNull(ConnectionEnds.changedKeyHost(conn.url))
        ConnectionEnds.forget(conn.url)
    }
}
