package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.SshRulesStandIn
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * A cold start's SSH login on [AppController]'s own way to the question poll (#569, #580): the app's node starts, so
 * the login's first dial waits; the SSH pool gets ready meanwhile and the node still holds the dial; then the wait ends
 * and the status listener (`sshStatusChanged`) asks the poll again (`pollSshQuestions`), which reads the pool. Before
 * #569's fix nothing asked again, and an unknown host key went unasked for 120 s. [HostConnectionWaitTest] checks
 * every way the wait ends on a bare connection; this one, two of them through the app.
 *
 * The node ([ShadowTailnetNative]), the pool ([ShadowSshNative]) and the core ([ShadowVeloCore]) are stand-ins. The
 * node's start and its status reads run on its real worker, and the pool's setup and reads on their real threads, so
 * the test waits for them. The core's rules answer from [io.github.yhzion.velo.fidelity.SshRulesTable], whose rows
 * `zig build test` checks against the real rules; [ColdStartRules] keeps what the path asked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = Application::class,
    shadows = [ShadowVeloCore::class, ShadowSshNative::class, ShadowTailnetNative::class],
    instrumentedPackages = [CorePackage],
)
class SshQuestionPollPathTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val rules = ColdStartRules()
    private lateinit var app: AppController

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main thread's work until [done], for the other threads' too, or fails after 5 s. */
    private fun await(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (true) {
            idle()
            if (done()) return
            if (System.currentTimeMillis() > until) fail("$what did not happen in 5 s")
            Thread.sleep(10)
        }
    }

    private val login get() = app.connectionOf(app.saved.single())!!

    /**
     * The app's question reader has no read running or waiting: its own flag ([SshQuestionReader], under its lock),
     * set on the main thread when a read is asked for and cleared on the reader's thread once the reads are done.
     */
    private fun readerIdle(): Boolean {
        fun field(of: Any, name: String): Any = of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)
        val reader = field(app, "sshQuestionReader")
        return synchronized(field(reader, "lock")) { !(field(reader, "reading") as Boolean) }
    }

    @Before fun coldStart() {
        // The app's node is on and has run before, and the ssh login is saved: the app starts as after a reboot.
        val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("tailnet", true).putBoolean("tailnetRan", true).commit()
        HostStore(prefs).saveRemote("T580", TARGET)
        ShadowTailnetNative.status = ShadowTailnetNative.STARTING
        ShadowSshNative.reads.set(0)
        ShadowVeloCore.sshRules = rules
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())

        assertEquals(TailnetState.Starting, Tailnet.state)
        await("the SSH pool's setup") { app.sshPoolReady }
        // The pool runs, and the node still holds the dial: it waits, and nothing is read.
        assertTrue(login.waitingToDial)
        assertEquals(0L, login.dials)
        await("the reader's rest") { readerIdle() }
        assertEquals(0, ShadowSshNative.reads.get())
        assertEquals(listOf(WAITS_IN_ROW), rules.polls.distinct())
    }

    @After fun end() {
        app.destroy()
        Tailnet.stop()
        idle()
        ShadowVeloCore.sshRules = SshRulesStandIn.None
        ShadowTailnetNative.status = ShadowTailnetNative.STARTING
    }

    @Test fun theNodeThatRunsEndsTheWaitAndThePoolIsRead() {
        ShadowTailnetNative.status = ShadowTailnetNative.RUNNING
        await("the node's run") { Tailnet.state is TailnetState.Running }
        assertFalse(login.waitingToDial)
        await("a read of the pool's questions") { ShadowSshNative.reads.get() > 0 }
        assertTrue(rules.polls.last(), rules.polls.last() in DIALS)
    }

    @Test fun aWaitThatRunsOutEndsTooAndThePoolIsRead() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(HostConnection.NODE_WAIT_MS))
        assertEquals(TailnetState.Starting, Tailnet.state)
        assertFalse(login.waitingToDial)
        await("a read of the pool's questions") { ShadowSshNative.reads.get() > 0 }
        assertTrue(rules.polls.last(), rules.polls.last() in DIALS)
    }

    @Test fun aLoginThatConnectedStopsTheReads() {
        ShadowTailnetNative.status = ShadowTailnetNative.RUNNING
        await("a read of the pool's questions") { ShadowSshNative.reads.get() > 0 }
        // The reads go on every 300 ms while it dials.
        val before = ShadowSshNative.reads.get()
        await("the next reads") {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            ShadowSshNative.reads.get() > before
        }
        login.publish(UiState(status = "connected"))
        idle()
        assertEquals(CONNECTED, rules.polls.last())
        // One read after the last reason to poll ends, then none: a minute on, nothing more was read.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        await("the last read") { readerIdle() }
        val settled = ShadowSshNative.reads.get()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        // A read asked for in that minute marks the reader busy at once, on the main thread: wait for it to be done.
        await("the reads of that minute") { readerIdle() }
        assertEquals(settled, ShadowSshNative.reads.get())
    }

    /**
     * The core's rules for this test's one ssh login: each answer is a row of [io.github.yhzion.velo.fidelity.SshRulesTable]
     * (checked against the real rules by `zig build test`), and an input no row has fails. Each poll asked is kept, and
     * the dial rules are asked only as a cold start asks them: an ssh login while the node starts.
     */
    private class ColdStartRules : SshRulesStandIn {
        /**
         * Each poll asked, as its remotes' bits and times and whether the user was asking. The poller adds to it
         * while the test reads it, so an iteration runs on a copy (#850).
         */
        val polls: MutableList<String> = CopyOnWriteArrayList()

        override fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long {
            polls += "${remotes.toList()} ${reconnectingSince.toList()} $asking"
            return super.questionPollMs(remotes, reconnectingSince, asking, now)
        }

        override fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean {
            if (!(sshLogin && nodeStarting && !sshReady)) throw AssertionError("a cold start asked firstDialWaits($sshLogin, $nodeStarting, $sshReady)")
            return super.firstDialWaits(sshLogin, nodeStarting, sshReady)
        }

        override fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean {
            if (!(sshLogin && nodeStarting)) throw AssertionError("a cold start asked dialsWhenSshReady($sshLogin, $nodeStarting)")
            return super.dialsWhenSshReady(sshLogin, nodeStarting)
        }
    }

    private companion object {
        const val TARGET = "ssh://t580@127.0.0.1:18580"

        // The bits of the one ssh login (SshPollWire): status idle 1, connecting 2 or connected 3, ssh 8, waiting 32.
        /** It waits while the row reads connecting. */
        const val WAITS_IN_ROW = "[42] [-1] false"
        /** It dials: idle or connecting. */
        val DIALS = setOf("[9] [-1] false", "[10] [-1] false")
        /** It connected. */
        const val CONNECTED = "[11] [-1] false"
    }
}

/**
 * The SSH pool, absent from a JVM test: it is made at once ([init]), and each read of its questions finds none and is
 * counted ([reads]). The rest of SshNative answers as Robolectric's defaults do (0, null, false).
 */
@Implements(SshNative::class)
class ShadowSshNative {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        /** The reads of the pool's questions, on the app's reader thread; a test sets it back. */
        val reads = AtomicInteger()

        @JvmStatic @Implementation fun init(stateDir: String): Int = 0

        @JvmStatic @Implementation fun questions(): String? {
            reads.incrementAndGet()
            return "[]"
        }
    }
}

/**
 * The app's Tailscale node, absent from a JVM test: it starts at once, and each status read finds [status]. The rest of
 * TailnetNative answers as Robolectric's defaults do.
 */
@Implements(TailnetNative::class)
class ShadowTailnetNative {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        const val STARTING = """{"status":{"BackendState":"Starting"}}"""
        const val RUNNING = """{"status":{"BackendState":"Running","Self":{"DNSName":"phone.example.ts.net."},"TailscaleIPs":["100.64.0.80"]}}"""

        /** What the node's status reads find, on its worker; a test sets it back. */
        @Volatile var status = STARTING

        @JvmStatic @Implementation fun start(dir: String, hostname: String, controlUrl: String, logoutOnly: Boolean, sendLogs: Boolean): String? = null

        @JvmStatic @Implementation fun statusJson(): String = status

        @JvmStatic @Implementation fun lockStatusJson(): String? = null
    }
}
