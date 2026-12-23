package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.PortsAnswer
import io.github.yhzion.velo.ui.RexAction
import io.github.yhzion.velo.ui.RexAudioRuns
import io.github.yhzion.velo.ui.RexPanel
import io.github.yhzion.velo.ui.rexFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking

/**
 * A Rex block's start that gets no thread (#1241). [HostConnection.runRexBlock] reserves its
 * block (`VeloCore.blockScope`) and counts a forward worker before it starts the thread, so a
 * start that throws there — a phone out of threads answers OutOfMemoryError — leaks both: the
 * count a [HostConnection.destroy] waits on before it frees the core, and a token that no worker
 * ever ran. The start is answered once, by the 0 its caller (RexAction.start) completes on — a
 * worker that never ran must not complete it too — and the next start still gets its thread and
 * runs its block. The thread is started by [HostConnection.startWorker], open for this test
 * alone ([WorkerStarts.failStarts]), so the failure is staged without a real thread shortage; the
 * core is [ShadowVeloCore], whose `blockScope` answers a scope and a token.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexWorkerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val conns = mutableListOf<HostConnection>()

    @After
    fun clear() {
        ShadowVeloCore.resetRex()
        conns.forEach { it.destroy() }
    }

    /** The connection of each test, connected to its session, with no worker of its own left running. */
    private fun connected(): WorkerStarts {
        val conn = WorkerStarts(context).also { conns += it }
        conn.publish(UiState(status = "connected", session = "s", sessions = listOf(SessionInfo("s", "Project"))))
        // The first state's forward sweep runs as a worker: it is let to start, run and end, so
        // that only a start a test makes fail holds a count after this.
        idle()
        conn.awaitWorkers()
        idle()
        return conn
    }

    @Test
    fun aStartThatGetsNoThreadGivesBackItsReservationAndItsCountAndIsCompletedOnce() {
        val conn = connected()
        val core = ShadowVeloCore.starts.last()
        conn.failStarts = 1
        var completions = 0
        val token = conn.runRexBlock("s", conn.rexScope("s"), "{}", null, -1) { completions++ }
        // As RexAction.start: a 0 is completed by its caller itself, once.
        if (token == 0L) completions++
        // What a failed start owes: it answers 0, as a start without scope does, so that its caller completes
        // it itself and never takes it for a running block, and nothing of the block ran.
        assertEquals(0L, token)
        assertEquals(1, completions)
        assertTrue(ShadowVeloCore.rexRuns.isEmpty())
        // The reservation it took before its thread was due is given back. The fake's tokens follow one another,
        // so the next reservation names the one the failed start took; the next is the test's own, and is stopped.
        val next = ShadowVeloCore.blockScope(core, "s", conn.rexScope("s"))
        assertTrue(next != 0L)
        val reserved = next - 1
        ShadowVeloCore.stopBlock(core, next)
        // The failed start's is no worker of this connection: where the core answers a status, none is read through it…
        ShadowVeloCore.rexStatus = { _ -> """{"ready":false}""" }
        assertEquals("""{"ready":false}""", ShadowVeloCore.blockStatus(core, reserved))
        assertNull(conn.rexStatus(reserved))
        // …and it was stopped at the core, so a worker that reaches the core with it runs nothing that waits.
        ShadowVeloCore.rexHold = { _, _ -> true }
        val returned = CountDownLatch(1)
        thread {
            ShadowVeloCore.runBlock(core, reserved, "s", "{}", null, -1)
            returned.countDown()
        }
        assertTrue(
            "the reservation the failed start took was not given back to the core",
            returned.await(5, TimeUnit.SECONDS)
        )
        // The count the start took went back: destroy frees the core, not waits on it forever.
        conn.destroy()
        await { core in ShadowVeloCore.destroyedCores }
        assertEquals(1, completions)
    }

    @Test
    fun aStartThatGetsNoThreadIsNotToldOfAChangedConnection() {
        val conn = connected()
        conn.failStarts = 1
        val action = RexAction(RexPanel(conn, "s", "Laptop") { true })
        action.start("catalog")
        // The connection is the same: only the start failed, and the message says that.
        assertEquals(rexFailure(null), action.message)
        assertFalse(action.running)
    }

    /**
     * An audio stream that ended on this phone says so first, as the device that ended it does. The
     * worker that ended the stream answers after it: when it names another client as holding the
     * block, or the remote's device that is not there, that is the reason shown. Any other answer
     * leaves what was said, and a person's own Stop its own.
     */
    @Test
    fun anotherClientHoldingTheBlockIsNamedAfterTheStreamEndedHere() {
        val conn = connected()
        ShadowVeloCore.rexHold = { _, request -> "\"action\":\"speaker\"" in request }
        for ((code, reason, shown) in listOf(
            Triple("NotOwner", "Speaker stream ended.", rexFailure("NotOwner")),
            Triple("Busy", "Speaker stream ended.", rexFailure("Busy")),
            Triple("NoDevice", "Speaker stream ended.", rexFailure("NoDevice")),
            Triple("EventsLost", "Speaker stream ended.", "Speaker stream ended."),
            Triple(null, "Speaker stream ended.", "Speaker stream ended."),
            Triple("Canceled", "Stopped.", "Stopped.")
        )) {
            ShadowVeloCore.rexHeldReply = code?.let { """{"status":"error","code":"$it"}""" }
            val action = RexAction(RexPanel(conn, "s", "Laptop") { true })
            action.start("speaker")
            await { ShadowVeloCore.rexRunning.size == 1 }
            // The device on this phone saw its stream end, and said so, before the worker answered.
            action.stop(reason)
            assertEquals(reason, action.message)
            await { !action.running }
            assertEquals(shown, action.message)
            ShadowVeloCore.rexRunning.clear()
        }
    }

    /** The page says that its scope went from the watch's own look on, not first when the core has answered the stop (#1261). */
    @Test
    fun theWatchOfARunSaysThatItsScopeWentBeforeTheCoreAnswers() {
        val conn = connected()
        ShadowVeloCore.rexHold = { _, _ -> true }
        ShadowVeloCore.rexScopeEndsHeld = false
        val panel = RexPanel(conn, "s", "Laptop") { true }
        val action = RexAction(panel)
        action.start("listen")
        await { ShadowVeloCore.rexRunning.size == 1 }
        ShadowVeloCore.rexScope = 20L
        assertFalse(panel.replaced.value)
        runBlocking { action.observe() }
        assertTrue("the answer is still to come", action.running)
        assertTrue(panel.replaced.value)
    }

    /** An audio stream has no watch of the dialog's: a start that finds the scope gone is what tells its page (#1261). */
    @Test
    fun aSpeakerStartedOnAPageWhoseScopeWentTellsThePage() {
        val conn = connected()
        val panel = RexPanel(conn, "s", "Laptop") { true }
        val speaker = RexAudioRuns(conn, context).speaker
        ShadowVeloCore.rexScope = 20L
        speaker.start(panel)
        assertFalse(speaker.running)
        assertEquals(rexFailure("TargetChanged"), speaker.message)
        assertTrue(panel.replaced.value)
    }

    @Test
    fun aWorkerStillStartsAfterOneThatCouldNot() {
        val conn = connected()
        val asks = CopyOnWriteArrayList<String>()
        ShadowVeloCore.rexReply = { session, request -> asks += "$session:$request"; null }
        conn.failStarts = 1
        assertEquals(0L, conn.runRexBlock("s", conn.rexScope("s"), "{}", null, -1) {})
        // The start that failed ran nothing of its block.
        assertTrue(asks.isEmpty())
        val answers = mutableListOf<String?>()
        val token = conn.runRexBlock("s", conn.rexScope("s"), "{}", null, -1) { answers += it }
        assertTrue("the next start reserved a worker", token != 0L)
        await { answers.size == 1 }
        assertEquals(listOf("s:{}"), asks)
    }

    /**
     * A forward of before the blocks, the ports question (#799): a start that gets no thread is
     * answered once, on main, with the failure its worker would have brought, and holds no count.
     */
    @Test
    fun aPortsQuestionWhoseWorkerCouldNotStartIsAnsweredOnceWithItsFailure() {
        val conn = connected()
        val core = ShadowVeloCore.starts.last()
        conn.failStarts = 1
        val answers = mutableListOf<PortsAnswer>()
        conn.panePorts("b") { answers += it }
        idle()
        assertEquals(1, answers.size)
        assertEquals("unreadable", answers.single().code)
        conn.destroy()
        await { core in ShadowVeloCore.destroyedCores }
        assertEquals(1, answers.size)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * A [HostConnection] over [ShadowVeloCore] whose [startWorker] a test holds: the next
     * [failStarts] of them throw, as a phone out of threads does, and each that runs is counted
     * out again ([ended]), so the workers of a state a test published are waited for before a
     * start is made to fail.
     */
    private class WorkerStarts(context: Context) : HostConnection(
        "https://rex-worker.example.ts.net",
        CoreEnv(
            emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets),
            Settings(context.getSharedPreferences("rex-worker", Context.MODE_PRIVATE)),
            HostStore(context.getSharedPreferences("rex-worker", Context.MODE_PRIVATE)),
        ),
        initiallyParked = false, onConnectivityChanged = {},
    ) {
        var failStarts = 0
        val started = mutableListOf<String>()
        private val ended = mutableListOf<String>()

        override fun startWorker(name: String, body: () -> Unit) {
            started += name
            if (failStarts > 0) {
                failStarts--
                throw OutOfMemoryError("no thread for $name")
            }
            super.startWorker(name) {
                try {
                    body()
                } finally {
                    synchronized(ended) { ended += name }
                }
            }
        }

        /** Waits until every worker that started has run, its completion one main turn away. */
        fun awaitWorkers() = await { synchronized(ended) { ended.size } == started.size }
    }
}

/** The main turn is taken until [until] holds, within 10s: a worker's post may land after its thread ran. */
private fun await(until: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (!until()) {
        check(System.nanoTime() < end) { "not within 10s" }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }
}
