package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What a connection tells the remote list of the server it reached (#855): the `host_id` of the core's state once the
 * link is up, and a call when it changes, so that two addresses of one server come to one connection. The core is
 * [ShadowVeloCore]; states are published to the connection as the core's would be.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionServerIdTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun aConnectionSaysWhichMachineItsServerRunsOnOnceTheServerDidAndTellsTheListWhenItChanges() {
        val prefs = context.getSharedPreferences("fake-core", Context.MODE_PRIVATE)
        val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs))
        var changes = 0
        val conn = HostConnection("https://studio.tailnet.example", env, initiallyParked = false, onConnectivityChanged = { changes++ })
        try {
            conn.publish(UiState(status = "connected", server = "studio"))
            idle()
            val onConnect = changes
            assertNull(conn.serverId)

            // The server's `server.status` answer arrives after the connection is up.
            conn.publish(UiState(status = "connected", server = "studio", serverHostId = "host-1"))
            idle()
            assertEquals("host-1", conn.serverId)
            assertEquals("the list is told once", onConnect + 1, changes)

            conn.publish(UiState(status = "connected", server = "studio", serverHostId = "host-1"))
            idle()
            assertEquals("said again, nothing changed", onConnect + 1, changes)

            conn.publish(UiState(status = "reconnecting", server = "studio"))
            idle()
            assertNull(conn.serverId)
        } finally {
            conn.destroy()
        }
    }

    @Test fun aParkedConnectionTellsTheListWhenTheServerIdentityChanges() {
        val prefs = context.getSharedPreferences("fake-core-parked", Context.MODE_PRIVATE)
        val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs))
        var changes = 0
        val conn = HostConnection("https://studio.tailnet.example", env, initiallyParked = true, onConnectivityChanged = { changes++ })
        try {
            conn.publish(UiState(status = "connected", server = "studio"))
            idle()
            val onConnect = changes

            conn.publish(UiState(status = "connected", server = "studio", serverHostId = "host-1"))
            idle()
            assertEquals("host-1", conn.serverId)
            assertEquals(onConnect + 1, changes)

            conn.publish(UiState(status = "connected", server = "studio", serverHostId = "host-1"))
            idle()
            assertEquals(onConnect + 1, changes)

            conn.publish(UiState(status = "connected", server = "studio", serverHostId = "host-2"))
            idle()
            assertEquals("host-2", conn.serverId)
            assertEquals(onConnect + 2, changes)

            conn.publish(UiState(status = "connected", server = "studio", serverHostId = null))
            idle()
            assertNull(conn.serverId)
            assertEquals(onConnect + 3, changes)
        } finally {
            conn.destroy()
        }
    }
}
