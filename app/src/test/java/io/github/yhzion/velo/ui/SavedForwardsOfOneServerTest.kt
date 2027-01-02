package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.appWithOneRemote
import io.github.yhzion.velo.awaitFirstDial
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Two saved addresses of one server share one connection (#855), so the forwards to restore are one list for both (#1421). */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SavedForwardsOfOneServerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var app: AppController

    @Before fun start() { app = appWithOneRemote(context).first }

    @After fun stop() { app.destroy() }

    @Test fun aForwardKeptInTheRowOfEitherAddressIsKeptInBoth() {
        app.addRemote("Garage", "https://garage.example.com")
        val web = ForwardInfo("block:1", "localhost", 5173, 5173)
        for (remote in app.saved) {
            val conn = checkNotNull(app.connectionOf(remote))
            awaitFirstDial(conn)
            conn.publish(UiState(status = "connected", server = "studio", serverHostId = "host-1", forwards = listOf(web)))
            shadowOf(Looper.getMainLooper()).idle()
        }
        val host = AppSettingsHost(app, context)
        val (one, two) = app.saved
        assertSame("one connection for both addresses", app.connectionOf(one), app.connectionOf(two))

        val kept = SavedForward("localhost", 5173, 5173)
        for (row in listOf(one, two)) {
            host.saveForward(row, kept, on = true)
            assertEquals(listOf(listOf(kept), listOf(kept)), listOf(one, two).map(host::savedForwards))
            host.saveForward(row, kept, on = false)
            assertEquals(listOf(emptyList<SavedForward>(), emptyList()), listOf(one, two).map(host::savedForwards))
        }
    }
}
