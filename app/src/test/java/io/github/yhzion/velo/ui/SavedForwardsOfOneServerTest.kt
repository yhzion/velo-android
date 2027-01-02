package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.BackgroundConnectionService
import io.github.yhzion.velo.appWithOneRemote
import io.github.yhzion.velo.awaitFirstDial
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
    private val host by lazy { AppSettingsHost(app, context) }
    private val web = ForwardInfo("block:1", "localhost", 5173, 5173)
    private val kept = SavedForward("localhost", 5173, 5173)

    @Before fun start() { app = appWithOneRemote(context).first }

    @After fun stop() {
        app.destroy()
        ShadowVeloCore.restoreAnswer = null
    }

    private fun connect(remote: Remote, server: String?, state: UiState = UiState(forwards = listOf(web))) {
        val conn = checkNotNull(app.connectionOf(remote))
        awaitFirstDial(conn)
        conn.publish(state.copy(status = "connected", server = "studio", serverHostId = server))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Waits for what a worker's answer brings to the main thread. */
    private fun await(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(what())
    }

    private fun lists() = app.saved.map(host::savedForwards)

    @Test fun aForwardKeptInTheRowOfEitherAddressIsKeptInBoth() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        val (one, two) = app.saved
        assertSame("one connection for both addresses", app.connectionOf(one), app.connectionOf(two))

        for (row in listOf(one, two)) {
            host.saveForward(row, kept, on = true)
            assertEquals(listOf(listOf(kept), listOf(kept)), lists())
            host.saveForward(row, kept, on = false)
            assertEquals(listOf(emptyList<SavedForward>(), emptyList()), lists())
        }
    }

    /** Which of the two addresses is connected can change with the next start: the list stays, and a stop leaves none behind. */
    @Test fun theListIsTheServersWhicheverAddressIsConnected() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        val (one, two) = app.saved
        val connected = checkNotNull(app.connectionOf(one)).url
        host.saveForward(one, kept, on = true)
        // The connected address goes, so the other one is connected.
        val (gone, left) = if (one.url == connected) one to two else two to one
        host.removeRemote(gone.id)
        connect(app.saved.single(), "host-1")
        assertEquals(left.url, checkNotNull(app.connectionOf(left)).url)
        assertEquals(listOf(listOf(kept)), lists())

        host.stopForward(app.saved.single(), web)
        assertEquals(listOf(emptyList<SavedForward>()), lists())
        assertNull(app.store.savedForwardsText("host-1"))
    }

    /** An address the person disconnected still shows the server's list, and what is given up there is given up for all (#1421). */
    @Test fun theRowOfADisconnectedAddressChangesTheSameList() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        host.saveForward(app.saved.first(), kept, on = true)
        host.disconnectRemote(app.saved.last().id)
        assertNull(app.connectionOf(app.saved.last()))
        assertEquals(listOf(listOf(kept), listOf(kept)), lists())
        host.saveForward(app.saved.last(), kept, on = false)
        assertEquals(listOf(emptyList<SavedForward>(), emptyList()), lists())
    }

    /** What the connection knows reaches the row and the background line, and the row's button reaches the connection (#1421). */
    @Test fun aRowSaysWhyItsForwardIsNotOpenAndTriesItAgain() {
        val row = app.saved.single()
        ShadowVeloCore.restoreAnswer = { """{"status":"error","code":"port_taken"}""" }
        connect(row, "host-1", UiState(sessions = listOf(SessionInfo("session:a"))))
        host.saveForward(row, kept, on = true)
        await { host.restoreFailure(row, kept)?.code == "port_taken" }
        val lines = generateSequence { shadowOf(context).nextStartedService }.map { it.getStringExtra(BackgroundConnectionService.EXTRA_TEXT) }
        assertEquals("Opening a forwarded port again", lines.last())
        ShadowVeloCore.forwardsRestored.clear()
        host.retryForward(row, kept)
        await { ShadowVeloCore.forwardsRestored.size == 1 }
    }

    @Test fun aConnectedServerThatHasNotSaidWhatItIsOffersNone() {
        connect(app.saved.single(), "host-1")
        host.saveForward(app.saved.single(), kept, on = true)
        // Its address is reached again, and who answers is not known yet.
        connect(app.saved.single(), null)
        assertEquals(listOf(null), lists())
    }
}
