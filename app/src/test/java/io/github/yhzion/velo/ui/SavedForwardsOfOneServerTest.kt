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
import org.junit.Assert.assertFalse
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
    private val web = ForwardInfo("block:1", "localhost", 5173, 5173, server = "host-1")
    private val kept = SavedForward("localhost", 5173, 5173)

    private var ended = false

    @Before fun start() { app = appWithOneRemote(context).first }

    @After fun stop() {
        if (!ended) app.destroy()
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

    private fun lists() = app.saved.map { row -> host.forwardsServer(row)?.let(host::savedForwards) }

    /** The switch in the row of [remote]. */
    private fun keep(remote: Remote, on: Boolean) = host.saveForward(checkNotNull(host.forwardsServer(remote)), kept, on)

    @Test fun aForwardKeptInTheRowOfEitherAddressIsKeptInBoth() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        val (one, two) = app.saved
        assertSame("one connection for both addresses", app.connectionOf(one), app.connectionOf(two))

        for (row in listOf(one, two)) {
            keep(row, on = true)
            assertEquals(listOf(listOf(kept), listOf(kept)), lists())
            keep(row, on = false)
            assertEquals(listOf(emptyList<SavedForward>(), emptyList()), lists())
        }
    }

    /** Which of the two addresses is connected can change with the next start: the list stays, and a stop leaves none behind. */
    @Test fun theListIsTheServersWhicheverAddressIsConnected() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        val (one, two) = app.saved
        val connected = checkNotNull(app.connectionOf(one)).url
        keep(one, on = true)
        // The connected address goes, so the other one is connected.
        val (gone, left) = if (one.url == connected) one to two else two to one
        host.removeRemote(gone.id)
        connect(app.saved.single(), "host-1")
        assertEquals(left.url, checkNotNull(app.connectionOf(left)).url)
        assertEquals(listOf(listOf(kept)), lists())

        host.stopForward(web)
        assertEquals(listOf(emptyList<SavedForward>()), lists())
        assertNull(app.store.savedForwardsText("host-1"))
    }

    /** An address the person disconnected still shows the server's list, and what is given up there is given up for all (#1421). */
    @Test fun theRowOfADisconnectedAddressChangesTheSameList() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        keep(app.saved.first(), on = true)
        host.disconnectRemote(app.saved.last().id)
        assertNull(app.connectionOf(app.saved.last()))
        assertEquals(listOf(listOf(kept), listOf(kept)), lists())
        keep(app.saved.last(), on = false)
        assertEquals(listOf(emptyList<SavedForward>(), emptyList()), lists())
    }

    /** The address whose row asked is disconnected before the answer: the port still ends on the connection that has it (#1421). */
    @Test fun aStopEndsTheForwardOnTheConnectionThatHasIt() {
        app.addRemote("Garage", "https://garage.example.com")
        app.saved.forEach { connect(it, "host-1") }
        keep(app.saved.last(), on = true)
        host.disconnectRemote(app.saved.last().id)
        assertNull(app.connectionOf(app.saved.last()))
        ShadowVeloCore.forwardsClosed.clear()
        assertEquals(web, host.forwardNow(web))
        host.stopForward(web)
        assertEquals(listOf(emptyList<SavedForward>(), emptyList()), lists())
        await { ShadowVeloCore.forwardsClosed.toList() == listOf("block:1") }
        assertNull("nor is one of another server meant", host.forwardNow(web.copy(block = "block:2", server = "host-2")))
    }

    /** With no connection left that could hear it, the answer still counts for the next one (#1421). */
    @Test fun aStopWithoutAConnectionGivesTheForwardUp() {
        connect(app.saved.single(), "host-1")
        keep(app.saved.single(), on = true)
        host.disconnectRemote(app.saved.single().id)
        assertNull(app.connectionOf(app.saved.single()))
        assertEquals("it is restored, and not open", web, host.forwardNow(web))
        host.stopForward(web)
        assertNull(host.forwardNow(web))
        assertNull(app.store.savedForwardsText("host-1"))
    }

    /** The usual forward, which nobody chose to restore, and a sign-in's (#1421). */
    @Test fun aForwardThatIsNotRestoredCanBeStopped() {
        val signIn = web.copy(block = "block:2", port = 9000, localPort = 9000, callbackHost = "127.0.0.1")
        connect(app.saved.single(), "host-1", UiState(forwards = listOf(web, signIn)))
        ShadowVeloCore.forwardsClosed.clear()
        for (forward in listOf(web, signIn)) {
            assertEquals(forward, host.forwardNow(forward))
            host.stopForward(forward)
        }
        await { ShadowVeloCore.forwardsClosed.sorted() == listOf("block:1", "block:2") }
    }

    /** The server said which one it is between the question and its answer (#1421): what was kept for it goes, and the port stays closed. */
    @Test fun aStopAskedBeforeTheServerSaidWhichOneItIsCountsForThatOne() {
        val row = app.saved.single()
        connect(row, "host-1")
        keep(row, on = true)
        val asked = web.copy(server = null)
        connect(row, null, UiState(forwards = listOf(asked)))
        assertEquals(asked, host.forwardNow(asked))
        connect(row, "host-1")
        assertEquals(web, host.forwardNow(asked))
        ShadowVeloCore.forwardsClosed.clear()
        host.stopForward(asked)
        assertNull(app.store.savedForwardsText("host-1"))
        await { ShadowVeloCore.forwardsClosed.toList() == listOf("block:1") }
    }

    /** The address reaches another server while a forward of the last one is listed (#1421): nothing can be kept for that one any more. */
    @Test fun aForwardOfTheLastServerOffersNoRestoreOnceTheAddressLeftIt() {
        val row = app.saved.single()
        connect(row, "host-1")
        keep(row, on = true)
        connect(row, "host-2")
        val listed = forwardRows(host.forwards(row), host.forwardsServer(row), host::savedForwards) { null }.single()
        assertEquals(web, listed.running)
        assertNull(listed.saved)
        assertFalse(listed.restores)
        host.saveForward("host-1", kept, on = true)
        assertNull(app.store.savedForwardsText("host-1"))
    }

    /** The connections of an app that ends go one by one (#1421): a port that one of them still waits to open keeps no service. */
    @Test fun anAppThatEndsKeepsNoServiceForWhatItsConnectionsWaitFor() {
        app.settings.saveStayConnected(false)
        app.addRemote("Garage", "https://garage.example.com")
        ShadowVeloCore.restoreAnswer = { """{"status":"error","code":"port_taken"}""" }
        val (open, waiting) = app.saved
        connect(waiting, "host-2", UiState(sessions = listOf(SessionInfo("session:a"))))
        host.saveForward("host-2", kept, on = true)
        await { host.restoreFailure(waiting, kept)?.code == "port_taken" }
        connect(open, "host-1")
        assertTrue(BackgroundConnectionService.wanted)
        ended = true
        app.destroy()
        assertFalse(BackgroundConnectionService.wanted)
    }

    /** What the connection knows reaches the row and the app's background line, and the row's button reaches the connection (#1421). */
    @Test fun aRowSaysWhyItsForwardIsNotOpenAndTriesItAgain() {
        val row = app.saved.single()
        app.settings.saveStayConnected(false)
        ShadowVeloCore.restoreAnswer = { """{"status":"error","code":"port_taken"}""" }
        connect(row, "host-1", UiState(sessions = listOf(SessionInfo("session:a"))))
        generateSequence { shadowOf(context).nextStartedService }.toList()
        keep(row, on = true)
        await { host.restoreFailure(row, kept)?.code == "port_taken" }
        // The app is kept for it, though no port is open and the person wants no connection in the background.
        assertTrue(BackgroundConnectionService.wanted)
        val lines = generateSequence { shadowOf(context).nextStartedService }.map { it.getStringExtra(BackgroundConnectionService.EXTRA_TEXT) }.toList()
        assertEquals(listOf("Opening a forwarded port again"), lines)
        ShadowVeloCore.forwardsRestored.clear()
        host.retryForward(row, "host-1", kept)
        await { ShadowVeloCore.forwardsRestored.size == 1 }
        keep(row, on = false)
        assertFalse(BackgroundConnectionService.wanted)
    }

    @Test fun aConnectedServerThatHasNotSaidWhatItIsOffersNone() {
        connect(app.saved.single(), "host-1")
        keep(app.saved.single(), on = true)
        // Its address is reached again, and who answers is not known yet.
        connect(app.saved.single(), null)
        assertEquals(listOf(null), lists())
    }

    /** The address reached a server that never says which it is: its port is not the last known server's to keep, also once the link is down (#1421). */
    @Test fun aForwardOfAnUnknownServerIsKeptForNone() {
        val row = app.saved.single()
        connect(row, "host-1")
        val unknown = UiState(forwards = listOf(web.copy(server = null)))
        connect(row, null, unknown)
        checkNotNull(app.connectionOf(row)).publish(unknown.copy(status = "reconnecting"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("host-1", host.forwardsServer(app.saved.single()))
        assertNull(forwardRows(host.forwards(row), "host-1", host::savedForwards) { null }.single().saved)
    }
}
