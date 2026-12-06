package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

/**
 * The app keeps what a remote's server says of itself as its connection publishes it (#620), and when its link
 * went down, and forgets it with
 * the remote: a remote removed and added again starts with nothing kept, and nothing of it stays on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexServersAppTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun aServersVersionIsKeptAsItsConnectionSaysItAndGoesWithTheRemote() {
        val (app, remote) = appWithOneRemote(context)
        try {
            val conn = checkNotNull(app.connectionOf(remote))
            conn.publish(UiState(status = "connected", server = "studio", serverVersion = "1.0.0-snapshot.2913",
                serverCommit = "a5d5ccb", serverApiRevision = 31, serverPlatform = "linux_amd64"))
            shadowOf(Looper.getMainLooper()).idle()
            val kept = checkNotNull(app.rexServers.kept(remote.id))
            assertEquals(ServerSeen("1.0.0-snapshot.2913", "a5d5ccb", 31L, "linux_amd64", kept.seenAt), kept)

            // The link goes down later: that is when the server was last seen (the wall clock runs in this test).
            Thread.sleep(5)
            val wentDown = System.currentTimeMillis()
            conn.publish(UiState(status = "reconnecting", server = "studio"))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(checkNotNull(app.rexServers.kept(remote.id)).seenAt >= wentDown)

            app.removeRemote(remote.id)
            assertNull(app.rexServers.kept(remote.id))
            val prefs = context.getSharedPreferences("rex_servers", Context.MODE_PRIVATE)
            assertFalse(prefs.all.keys.any { remote.id in it })
        } finally {
            app.destroy()
        }
    }
}
