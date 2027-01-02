package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.RestoreAsked
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A connection and the forwards the person chose to restore (#1421), across the end of the app's process: each
 * [Process] here starts as a new one does, with what the last one stored. The core is [ShadowVeloCore], and a blocking
 * call to it runs when the test lets its worker run ([Process.run]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionRestoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = context.getSharedPreferences("restore", Context.MODE_PRIVATE)
    private val url = "https://studio.tailnet.example"
    private val studio = "host-studio"
    private val open = mutableListOf<Process>()
    private val web = SavedForward("localhost", 5173, 41000)
    private val running = ForwardInfo("block:1", "localhost", 5173, 41000)

    private fun store() = HostStore(prefs)
    private val kept get() = store().savedForwards.of(studio)

    private fun env() = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), store())

    private inner class Process(val held: MutableList<Int> = mutableListOf()) {
        private val workers = mutableListOf<Pair<String, () -> Unit>>()
        val conn: HostConnection = object : HostConnection(url, env(), initiallyParked = false, onConnectivityChanged = {}, onForwardsChanged = { held += heldNow() }) {
            override fun startWorker(name: String, body: () -> Unit) { workers += name to body }
        }

        init { open += this; awaitFirstDial(conn) }

        private fun heldNow() = conn.forwardsHeld

        fun show(state: UiState) {
            conn.publish(state)
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** Runs the oldest worker, which must be [name], and hands its answer to the main thread. */
        fun run(name: String) {
            answerLater(name)()
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** The oldest worker, which must be [name], taken to run when the returned block is called; its answer then waits for the main thread. */
        fun answerLater(name: String): () -> Unit {
            assertEquals(name, workers.firstOrNull()?.first)
            return workers.removeAt(0).second
        }

        val waiting get() = workers.map { it.first }

        fun finish() {
            conn.destroy()
            while (workers.isNotEmpty()) workers.removeAt(0).second()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun state(vararg forwards: ForwardInfo, server: String? = studio, sessions: List<SessionInfo> = listOf(SessionInfo("session:a"))) =
        UiState(status = "connected", server = "studio", serverHostId = server, sessions = sessions, forwards = forwards.toList())

    private val down = UiState(status = "reconnecting")
    private val asked get() = ShadowVeloCore.forwardsRestored.toList()
    private val ask = RestoreAsked(studio, "", "localhost:5173", 41000)

    @Before fun start() {
        prefs.edit().clear().commit()
        store().apply {
            saveRemote("Studio", url)
            setRemoteHostId(findRemote(url)!!.id, studio)
        }
        ShadowVeloCore.forwardsRestored.clear()
        ShadowVeloCore.forwardsRestorable.clear()
        ShadowVeloCore.forwardsClosed.clear()
        ShadowVeloCore.restoreAnswer = { """{"status":"ok","port":$it,"block":"block:again"}""" }
    }

    @After fun stop() {
        open.forEach { it.finish() }
        ShadowVeloCore.restoreAnswer = null
    }

    @Test fun onlyTheForwardThePersonChoseComesBackInTheNextProcessAfterItsSweep() {
        store().savedForwards.set(studio, web, true)
        val first = Process()
        first.show(state(running, ForwardInfo("block:2", "localhost", 3000, 3000)))
        first.run("forward-sweep")
        assertEquals("it runs", emptyList<String>(), first.waiting)
        first.finish()

        val second = Process()
        second.show(state())
        assertEquals("the sweep could close one made now", listOf("forward-sweep"), second.waiting)
        second.run("forward-sweep")
        assertEquals(listOf("forward-restore"), second.waiting)
        assertEquals("the core is told first that it may", listOf(41000 to true), ShadowVeloCore.forwardsRestorable.toList())
        second.run("forward-restore")
        assertEquals(listOf(ask), asked)
    }

    @Test fun theSweepOfALinkThatEndedDoesNotLetTheNextOneRestore() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        val late = app.answerLater("forward-sweep")
        app.show(down)
        app.show(state())
        late()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("this link's own sweep was not answered", listOf("forward-sweep"), app.waiting)
        app.run("forward-sweep")
        assertEquals(listOf("forward-restore"), app.waiting)
    }

    /** Another server can answer at the address: the person chose no port of it (#1421). */
    @Test fun anotherServerAtTheSameAddressGetsNoForwardOfThisOne() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state(server = null))
        app.run("forward-sweep")
        assertEquals("it did not say yet which it is", emptyList<String>(), app.waiting)
        app.show(state(server = "host-other"))
        assertEquals(emptyList<String>(), app.waiting)
        app.show(down)
        app.show(state())
        app.run("forward-sweep")
        assertEquals(listOf("forward-restore"), app.waiting)
    }

    /** Which server the last link reached says nothing of who answers on this one. */
    @Test fun aNewLinkWaitsUntilItsServerSaysWhichItIs() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state(running))
        app.run("forward-sweep")
        app.show(down)
        app.show(state(server = null))
        app.run("forward-sweep")
        assertEquals(emptyList<String>(), app.waiting)
        app.show(state())
        assertEquals(listOf("forward-restore"), app.waiting)
    }

    @Test fun oneWaitsForTheFirstSessionItsTunnelCanBeIn() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state(sessions = emptyList()))
        app.run("forward-sweep")
        assertEquals(emptyList<String>(), app.waiting)
        app.show(state())
        assertEquals(listOf("forward-restore"), app.waiting)
    }

    @Test fun aForwardWhoseTunnelIsGoneIsMadeAgainOnItsMachineAndKeepsTheAppMeanwhile() {
        store().savedForwards.set(studio, web.copy(rexHost = "host:b"), true)
        val app = Process()
        val there = running.copy(rexHost = "host:b")
        app.show(state(there))
        app.run("forward-sweep")
        assertEquals(listOf(1), app.held)
        app.show(state(there.copy(gone = true)))
        // The core gives the old one up before it makes the new one.
        app.show(state())
        app.run("forward-restore")
        assertEquals(listOf(ask.copy(rexHost = "host:b")), asked)
        app.show(state(there.copy(block = "block:again")))
        assertEquals("never none between the two", listOf(1), app.held)
        app.show(state())
        app.conn.stopForward(there.copy(block = "block:again"))
        assertEquals(listOf(1, 0), app.held)
    }

    @Test fun oneThatWasStoppedNeverComesBack() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state(running))
        app.run("forward-sweep")
        // The palette, Rex Blocks and Settings all stop a forward with this.
        app.conn.stopForward(running)
        assertEquals(emptyList<SavedForward>(), kept)
        app.run("forward-close")
        assertEquals(listOf("block:1"), ShadowVeloCore.forwardsClosed.toList())
        app.show(state())
        assertEquals(emptyList<String>(), app.waiting)
        app.finish()
        val next = Process()
        next.show(state())
        next.run("forward-sweep")
        assertEquals(emptyList<String>(), next.waiting)
    }

    /** The row a person taps can still name the tunnel that a restore is replacing (#1421). */
    @Test fun oneStoppedByTheTunnelItLostIsNotRestoredEither() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state(running))
        app.run("forward-sweep")
        app.show(state(running.copy(gone = true)))
        app.show(state())
        val late = app.answerLater("forward-restore")
        app.conn.stopForward(running)
        assertEquals(emptyList<SavedForward>(), kept)
        assertEquals("the core hears it at once", 41000 to false, ShadowVeloCore.forwardsRestorable.last())
        app.run("forward-close")
        // The core had made it just before it heard.
        late()
        shadowOf(Looper.getMainLooper()).idle()
        app.run("forward-close")
        assertEquals(listOf("block:1", "block:again"), ShadowVeloCore.forwardsClosed.toList())
        app.show(state())
        assertEquals(emptyList<String>(), app.waiting)
    }

    @Test fun aRemoteRemovedWhileItsForwardIsMadeTakesThatBack() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        assertEquals(listOf("forward-restore"), app.waiting)
        app.conn.destroy()
        assertEquals(listOf(41000 to true, 41000 to false), ShadowVeloCore.forwardsRestorable.toList())
    }

    @Test fun aSignInsTemporaryForwardIsNotOneToRestore() {
        store().savedForwards.set(studio, SavedForward("localhost", 9000, 9000), true)
        val app = Process()
        val signIn = ForwardInfo("block:1", "localhost", 9000, 9000, callbackHost = "127.0.0.1")
        app.show(state(signIn))
        app.run("forward-sweep")
        assertEquals("the saved one is another forward", listOf("forward-restore"), app.waiting)
        app.conn.stopForward(signIn)
        assertEquals("a sign-in that ends forgets nothing", 1, kept.size)
    }
}
