package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    private val running = ForwardInfo("forward:1", "localhost", 5173, 41000, server = studio)

    private fun store() = HostStore(prefs)
    private val kept get() = store().savedForwards.of(studio)

    /** Whether the phone's network asks for a leave before a dial (#716). */
    private var waits = false

    private fun env(store: HostStore) = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), store,
        localNetwork = LocalNetworkGate { _, answer -> answer(waits) })

    private inner class Process {
        /** What this process keeps, as every row of its settings changes it. */
        val store = store()
        /** The open forwards and those on their way, each time the app was told that they changed. */
        val told = mutableListOf<Pair<Int, Int>>()
        private val workers = mutableListOf<Pair<String, () -> Unit>>()
        /** What the app does as it hears that a remote is connected, or that its server said which one it is. */
        var onConnectivity = {}
        /** The phone has no thread left. */
        var noThread = false
        val conn: HostConnection = object : HostConnection(url, env(store), initiallyParked = false, onConnectivityChanged = { connectivity() }, onForwardsChanged = { note() }) {
            override fun startWorker(name: String, body: () -> Unit) {
                if (noThread) throw OutOfMemoryError("no thread")
                workers += name to body
            }
        }

        init { open += this; awaitFirstDial(conn) }

        private fun connectivity() = onConnectivity()

        private fun note() { told += conn.state.forwards.size to conn.forwardsRestoring }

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
        ShadowVeloCore.forwardSweeps.set(0)
        ShadowVeloCore.restoreAnswer = { """{"status":"ok","port":$it,"id":"forward:again"}""" }
    }

    @After fun stop() {
        open.forEach { it.finish() }
        ShadowVeloCore.restoreAnswer = null
    }

    @Test fun onlyTheForwardThePersonChoseComesBackInTheNextProcessAfterItsSweep() {
        store().savedForwards.set(studio, web, true)
        val first = Process()
        first.show(state(running, ForwardInfo("forward:2", "localhost", 3000, 3000)))
        first.run("forward-sweep")
        assertEquals("it runs", emptyList<String>(), first.waiting)
        first.finish()

        val second = Process()
        second.show(state())
        assertEquals("the sweep could close one made now", listOf("forward-sweep"), second.waiting)
        assertEquals(1, ShadowVeloCore.forwardSweeps.get())
        second.run("forward-sweep")
        assertEquals("and it is the core's sweep", 2, ShadowVeloCore.forwardSweeps.get())
        assertEquals(listOf("forward-restore"), second.waiting)
        assertEquals("the core is told first that it may", listOf(1L to true), ShadowVeloCore.forwardsRestorable.toList())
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

    /** The answers can come in the other order: the old one takes back nothing that this link's own allowed. */
    @Test fun theLateSweepOfALinkThatEndedTakesNothingBack() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        val late = app.answerLater("forward-sweep")
        app.show(down)
        app.show(state())
        app.run("forward-sweep")
        late()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(1L to true), ShadowVeloCore.forwardsRestorable.toList())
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
        app.show(state(there.copy(gone = true)))
        assertEquals("the loss itself is the reason", listOf("forward-restore"), app.waiting)
        // The core gives the old one up before it makes the new one, and lists that one before it answers.
        app.show(state())
        val answer = app.answerLater("forward-restore")
        app.show(state(there.copy(id = "forward:again")))
        answer()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ask.copy(rexHost = "host:b")), asked)
        assertEquals("never none between the two", listOf(1 to 0, 0 to 1, 1 to 0), app.told)
        assertEquals(emptyList<String>(), app.waiting)
        app.conn.stopForward(there.copy(id = "forward:again"))
        app.show(state())
        assertEquals(0 to 0, app.told.last())
    }

    /** The app counts a forward on its way as an open one (#1421): the line of its service must not go on naming one that went. */
    @Test fun aConnectionThatGoesSaysThatItsForwardOnItsWayWentToo() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        assertEquals(listOf(0 to 1), app.told)
        app.conn.destroy()
        assertEquals(listOf(0 to 1, 0 to 0), app.told)
    }

    /** A forward the person just asked for can wait in the core (#1421): it must hear of the end before its worker is done, as it ends only then. */
    @Test fun theCoreHearsThatItsConnectionGoesWhileAWorkerStillHoldsIt() {
        val app = Process()
        app.show(state())
        val before = ShadowVeloCore.coresRetired.size
        app.conn.destroy()
        assertEquals("the sweep was not answered", listOf("forward-sweep"), app.waiting)
        assertEquals(before + 1, ShadowVeloCore.coresRetired.size)
    }

    /** An extra address of a server closes its connection as the server says which one it is (#855): it makes no forward by then. */
    @Test fun aConnectionClosedAsItsServerSaysWhichItIsRestoresNothing() {
        store().savedForwards.set(studio, web, true)
        for (parked in listOf(false, true)) {
            ShadowVeloCore.forwardsRestorable.clear()
            val app = Process()
            if (parked) app.conn.park()
            app.show(state(server = null))
            app.run("forward-sweep")
            app.onConnectivity = { app.conn.destroy() }
            app.show(state())
            assertEquals("parked: $parked", emptyList<Pair<Long, Boolean>>(), ShadowVeloCore.forwardsRestorable.toList())
            assertEquals("parked: $parked", emptyList<String>(), app.waiting)
        }
    }

    /** A remote whose panes are not shown is parked (#1421): its forwards come back as those of the shown one do. */
    @Test fun aParkedConnectionRestoresAForwardWhoseTunnelIsGone() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.conn.park()
        app.show(state(running))
        app.run("forward-sweep")
        assertEquals(emptyList<String>(), app.waiting)
        app.show(state(running.copy(gone = true)))
        app.run("forward-restore")
        assertEquals(listOf(ask), asked)
    }

    /** Its last session closes and the next one opens on the same connection (#1421): the tries go on where they were. */
    @Test fun theTriesGoOnWhereTheyWereWhenAServerHasASessionAgain() {
        store().savedForwards.set(studio, web, true)
        ShadowVeloCore.restoreAnswer = { """{"status":"error","code":"port_taken"}""" }
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        app.run("forward-restore")
        app.show(state(sessions = emptyList()))
        idleFor(2_100)
        assertEquals("there is no session its tunnel can be in", emptyList<String>(), app.waiting)
        app.show(state())
        app.run("forward-restore")
        idleFor(5_000)
        assertEquals("the second wait is the longer one", emptyList<String>(), app.waiting)
        idleFor(5_100)
        assertEquals(listOf("forward-restore"), app.waiting)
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
        assertEquals(listOf("forward:1"), ShadowVeloCore.forwardsClosed.toList())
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
        // The core makes it just before it hears of the stop: the answer is on its way.
        app.answerLater("forward-restore")()
        app.conn.stopForward(running)
        assertEquals(emptyList<SavedForward>(), kept)
        assertEquals("the core hears it at once", 1L to false, ShadowVeloCore.forwardsRestorable.last())
        app.run("forward-close")
        app.run("forward-close")
        assertEquals(listOf("forward:1", "forward:again"), ShadowVeloCore.forwardsClosed.toList())
        app.show(state())
        assertEquals(emptyList<String>(), app.waiting)
    }

    /** The question was asked about the tunnel that was lost; by its answer another one runs for the same forward (#1421). */
    @Test fun oneStoppedAfterItWasRestoredEndsTheTunnelItHasNow() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state(running))
        app.run("forward-sweep")
        app.show(state(running.copy(gone = true)))
        val answer = app.answerLater("forward-restore")
        app.show(state(running.copy(id = "forward:again")))
        answer()
        shadowOf(Looper.getMainLooper()).idle()
        app.conn.stopForward(running)
        app.run("forward-close")
        assertEquals(listOf("forward:again"), ShadowVeloCore.forwardsClosed.toList())
    }

    /** A row of another address of the server, which has no connection of its own, gives it up as well (#1421). */
    @Test fun oneGivenUpInAnyRowIsTakenBackAndNotTriedAgain() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        // The core makes it just before it hears that it is given up: the answer is on its way.
        app.answerLater("forward-restore")()
        app.store.savedForwards.set(studio, web, on = false)
        assertEquals(listOf(1L to true, 1L to false), ShadowVeloCore.forwardsRestorable.toList())
        shadowOf(Looper.getMainLooper()).idle()
        app.run("forward-close")
        assertEquals(listOf("forward:again"), ShadowVeloCore.forwardsClosed.toList())
        // Nor is one that waits for its next try.
        app.store.savedForwards.set(studio, web, on = true)
        ShadowVeloCore.restoreAnswer = { """{"status":"error","code":"port_taken"}""" }
        app.run("forward-restore")
        app.store.savedForwards.set(studio, web, on = false)
        idleFor(60_000)
        assertEquals(emptyList<String>(), app.waiting)
    }

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @Test fun oneThatCouldNotBeMadeIsTriedAgainByItself() {
        store().savedForwards.set(studio, web, true)
        ShadowVeloCore.restoreAnswer = { """{"status":"error","code":"port_taken"}""" }
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        // By the clock and not by what was waited: a frame that Robolectric draws meanwhile moves the clock as well.
        val before = SystemClock.uptimeMillis()
        app.run("forward-restore")
        val answered = SystemClock.uptimeMillis()
        idleFor(before + 1_999 - SystemClock.uptimeMillis())
        assertEquals(emptyList<String>(), app.waiting)
        idleFor(answered + 2_000 - SystemClock.uptimeMillis())
        assertEquals(listOf("forward-restore"), app.waiting)
        assertEquals(listOf(1L to true, 2L to true), ShadowVeloCore.forwardsRestorable.toList())
        // The phone turns to a network that asks for a leave first: nothing is opened on the link the core still has.
        app.run("forward-restore")
        waits = true
        app.conn.reconnect()
        idleFor(60_000)
        assertEquals(emptyList<String>(), app.waiting)
    }

    /** The person opened the port by hand as a retry was due: the retry must not open it again once that one is stopped (#1421). */
    @Test fun aTryThatDidNotBeginEndsWhenTheForwardRunsAnyway() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        val late = app.answerLater("forward-restore")
        app.show(state(running))
        assertEquals(listOf(1L to true, 1L to false), ShadowVeloCore.forwardsRestorable.toList())
        late()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the core refuses the ticket it was given back", null, app.conn.restoreFailure(web))
        app.conn.stopForward(running)
        app.run("forward-close")
        app.show(state())
        idleFor(60_000)
        assertEquals(emptyList<String>(), app.waiting)
    }

    /** Its own success, which a state listed first, closes nothing once only the switch is off, and asks for nothing (#1421). */
    @Test fun theLateAnswerOfAForwardAStateListedDoesNothing() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        val before = ShadowVeloCore.stateRequests.get()
        val late = app.answerLater("forward-restore")
        // The main thread gets the state, then the switch, and then the answer.
        app.conn.publish(state(running.copy(id = "forward:again")))
        Handler(Looper.getMainLooper()).post { app.store.savedForwards.set(studio, web, on = false) }
        late()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<SavedForward>(), kept)
        assertEquals(emptyList<String>(), app.waiting)
        assertEquals(before, ShadowVeloCore.stateRequests.get())
    }

    /** A phone out of threads: the try never reached the core, which would otherwise keep its ticket (#1421). */
    @Test fun aTryNoThreadCouldBeginGivesItsTicketBack() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.noThread = true
        app.run("forward-sweep")
        assertEquals(listOf(1L to true, 1L to false), ShadowVeloCore.forwardsRestorable.toList())
        app.noThread = false
        idleFor(2_000)
        assertEquals("it is tried again", listOf("forward-restore"), app.waiting)
    }

    /** The core lists a forward before it answers. One whose state was lost is asked for, and can be given up meanwhile (#1421). */
    @Test fun oneMadeThatNoStateListsIsAskedForAndClosesWhenItIsGivenUp() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        val before = ShadowVeloCore.stateRequests.get()
        app.run("forward-restore")
        assertEquals(before + 1, ShadowVeloCore.stateRequests.get())
        assertEquals("it is not made twice", emptyList<String>(), app.waiting)
        app.store.savedForwards.set(studio, web, on = false)
        app.run("forward-close")
        assertEquals(listOf("forward:again"), ShadowVeloCore.forwardsClosed.toList())
    }

    /** Another server answers at the address: what is kept for the last one is not given up by what ends there (#1421). */
    @Test fun aStopIsForTheServerTheForwardIsOf() {
        val app = Process()
        app.store.saveRemote("Lab", "https://lab.tailnet.example")
        app.store.setRemoteHostId(app.store.findRemote("https://lab.tailnet.example")!!.id, "host-other")
        for (server in listOf(studio, "host-other")) app.store.savedForwards.set(server, web, true)
        app.show(state(running.copy(id = "forward:2", server = "host-other"), server = "host-other"))
        app.run("forward-sweep")
        app.conn.stopForward(running)
        assertEquals(emptyList<SavedForward>(), kept)
        assertEquals(listOf(web), store().savedForwards.of("host-other"))
        app.run("forward-close")
        assertEquals("the other server's stays open", listOf("forward:1"), ShadowVeloCore.forwardsClosed.toList())
    }

    @Test fun aRemoteRemovedWhileItsForwardIsMadeTakesThatBack() {
        store().savedForwards.set(studio, web, true)
        val app = Process()
        app.show(state())
        app.run("forward-sweep")
        assertEquals(listOf("forward-restore"), app.waiting)
        app.conn.destroy()
        assertEquals(listOf(1L to true, 1L to false), ShadowVeloCore.forwardsRestorable.toList())
    }

    @Test fun aSignInsTemporaryForwardIsNotOneToRestore() {
        store().savedForwards.set(studio, SavedForward("localhost", 9000, 9000), true)
        val app = Process()
        val signIn = ForwardInfo("forward:1", "localhost", 9000, 9000, callbackHost = "127.0.0.1", server = studio)
        app.show(state(signIn))
        app.run("forward-sweep")
        assertEquals("the saved one is another forward", listOf("forward-restore"), app.waiting)
        app.conn.stopForward(signIn)
        assertEquals("a sign-in that ends forgets nothing", 1, kept.size)
    }
}
