package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.publish
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A remote that waits for the leave to reach the phone's local network (#716). Android 17 would let its dial only
 * time out, so none goes out: the row says why, a Reconnect changes nothing, and the dial goes out once the leave is
 * given. The core is [ShadowVeloCore]; whether an address is local is [LocalNetworkGate]'s here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionLocalNetworkTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    /** Whether the gate lets the remote wait: the leave is not given, then it is. */
    private var waits = true
    private val conn: HostConnection

    init {
        val prefs = context.getSharedPreferences("local", Context.MODE_PRIVATE)
        val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs),
            localNetwork = LocalNetworkGate { waits })
        conn = HostConnection(TARGET, env, initiallyParked = false, onConnectivityChanged = {})
    }

    @After fun clear() = conn.destroy()

    @Test fun theRemoteSaysWhyItIsNotDialedUntilTheLeaveIsGiven() {
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("local_network", conn.state.status)
        assertEquals(0L, conn.dials)
        assertEquals(false, conn.connected)

        // A Reconnect, as the rail's popover offers nothing here: there is nothing to retry until the leave is given.
        conn.reconnect()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("local_network", conn.state.status)
        assertEquals(0L, conn.dials)

        waits = false
        conn.localNetworkAllowed()
        // The core dials, and its own status replaces the one of the wait.
        conn.publish(UiState(status = "connecting"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1L, conn.dials)
        assertEquals("connecting", conn.state.status)
    }

    private companion object {
        const val TARGET = "http://192.168.1.20:8080"
    }
}
