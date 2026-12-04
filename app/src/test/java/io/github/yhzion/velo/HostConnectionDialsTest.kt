package io.github.yhzion.velo

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
