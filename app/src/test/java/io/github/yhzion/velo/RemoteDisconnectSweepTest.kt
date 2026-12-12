package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.remoteHost
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A sweep of the tailnet sends nothing to a saved remote the user disconnected (#630): its peer is left out as each
 * peer is about to be probed, so a sweep that was planned (and even under way) before the Disconnect leaves it out
 * too, and one after a restart, while every other peer is still probed. The node is a stand-in ([ProbingTailnet]) whose
 * probes are counted, and whose first one waits as a test holds it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class, ProbingTailnet::class], instrumentedPackages = [CorePackage])
class RemoteDisconnectSweepTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val nas = Remote("remote:nas", "home-nas", "https://nas.ts.net")
    private val lab = TailnetPeer("lab", "lab.ts.net")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main thread's work until [done], for the other threads' too, or fails after [limitMs]. */
    private fun await(what: String, limitMs: Long = 5_000, done: () -> Boolean) {
        val until = System.currentTimeMillis() + limitMs
        while (true) {
            idle()
            if (done()) return
            if (System.currentTimeMillis() > until) fail("$what did not happen in ${limitMs} ms: state=${Tailnet.state} searching=${Tailnet.searching} " +
                "finished=${Tailnet.sweepsFinished} paused=${Tailnet.paused} gets=${ProbingTailnet.gets} quiet=${Tailnet.quietMachines}")
            Thread.sleep(10)
        }
    }

    private fun serverFound(): Boolean =
        Tailnet::class.java.getDeclaredField("serverFound").apply { isAccessible = true }.getBoolean(Tailnet)

    private fun sweeping(): AtomicBoolean =
        Tailnet::class.java.getDeclaredField("sweeping").apply { isAccessible = true }.get(Tailnet) as AtomicBoolean

    @Before fun node() {
        // What @After cleans, a test that failed midway may have left behind: its quiet machines, and the sweep it
        // left under way (stop() ends what its generation still had scheduled: the reads and the sweep's posts).
        ProbingTailnet.hold = null
        ProbingTailnet.statusOverride = null
        Tailnet.quiet(emptyList())
        Tailnet.stop()
        idle()
        await("the last test's sweep is over") { !sweeping().get() }
        ProbingTailnet.gets.clear()
        ProbingTailnet.reads = 0
        // As at a start of the app: no sweep ran for long enough that the next one is due as the node runs.
        Tailnet::class.java.getDeclaredField("lastSweepMs").apply { isAccessible = true }.setLong(Tailnet, 0L)
        Tailnet::class.java.getDeclaredField("runningSinceMs").apply { isAccessible = true }.setLong(Tailnet, 0L)
    }

    @After fun end() {
        ProbingTailnet.hold = null
        ProbingTailnet.statusOverride = null
        Tailnet.quiet(emptyList())
        Tailnet.stop()
        idle()
    }

    @Test fun aSweepUnderWayWhenARemoteIsDisconnectedProbesThatRemoteNoMore() {
        val held = CountDownLatch(1)
        ProbingTailnet.hold = held
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the node's run") { Tailnet.state is TailnetState.Running }
        // The sweep is under way, held on its first peer, and its plan was made before the Disconnect.
        await("the first probe") { ProbingTailnet.gets.size == 1 }
        assertEquals("https://alpha.ts.net/llms.txt", ProbingTailnet.gets[0])

        Tailnet.quiet(listOf(nas.copy(disconnected = true)))
        held.countDown()
        await("the sweep's end") { Tailnet.sweepsFinished == 1 }

        // The remote's peer was not probed; the one after it, which the plan also held, still was, and is found.
        assertEquals(listOf("https://alpha.ts.net/llms.txt", "https://alpha.ts.net:7297/llms.txt", "https://lab.ts.net/llms.txt"), ProbingTailnet.gets.toList())
        assertEquals(listOf(DiscoveredServer("lab", "https://lab.ts.net")), Tailnet.discovered)
    }

    /** Sets when the last sweep began: [ageMs] before now. */
    private fun lastSweepBegan(ageMs: Long) {
        Tailnet::class.java.getDeclaredField("lastSweepMs").apply { isAccessible = true }.setLong(Tailnet, System.currentTimeMillis() - ageMs)
    }

    /** Sets when the node arrived at Running: [ageMs] before now. */
    private fun nodeBegan(ageMs: Long) {
        Tailnet::class.java.getDeclaredField("runningSinceMs").apply { isAccessible = true }.setLong(Tailnet, System.currentTimeMillis() - ageMs)
    }

    @Test fun aYoungNodeThatFoundNoServerSweepsAgainFiveSecondsLater() {
        // The only peer with Rex is a disconnected remote's: every sweep finds nothing (#743).
        Tailnet.quiet(listOf(nas.copy(label = "lab", url = "https://lab.ts.net", disconnected = true)))
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the first sweep's end") { Tailnet.sweepsFinished == 1 }
        assertEquals(emptyList<DiscoveredServer>(), Tailnet.discovered)
        val probes = ProbingTailnet.gets.size

        // Five seconds after the first sweep began the node is still young: the next read of the status (the
        // worker reads every three seconds) starts the second sweep. The limit is long enough that a loaded
        // machine cannot miss it, and far under the minute an always-minute gap would need to fail it.
        lastSweepBegan(5_100)
        await("the second sweep", 15_000) { Tailnet.sweepsFinished == 2 }
        // The peers were probed again from the first address: the second sweep began after the first ended.
        assertEquals(probes * 2, ProbingTailnet.gets.size)
        assertEquals("https://alpha.ts.net/llms.txt", ProbingTailnet.gets[probes])
    }

    @Test fun aNodeThatFoundAServerKeepsTheMinute() {
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the first sweep's end") { Tailnet.sweepsFinished == 1 }
        assertEquals(listOf(DiscoveredServer("lab", "https://lab.ts.net")), Tailnet.discovered)
        val probes = ProbingTailnet.gets.size

        // Two reads of the status after the clock is set (one every three seconds): the first is past the
        // five-second gap where a young node sweeps, and by the second its probes would show. Neither came.
        lastSweepBegan(5_100)
        val reads = ProbingTailnet.reads
        await("the two reads after the gap", 15_000) { ProbingTailnet.reads >= reads + 2 }
        assertEquals(1, Tailnet.sweepsFinished)
        assertEquals(probes, ProbingTailnet.gets.size)
        assertFalse(Tailnet.searching)
    }

    @Test fun thirtySecondsAfterTheNodeBeganToRunTheGapIsTheMinuteAgain() {
        Tailnet.quiet(listOf(nas.copy(label = "lab", url = "https://lab.ts.net", disconnected = true)))
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the first sweep's end") { Tailnet.sweepsFinished == 1 }
        val probes = ProbingTailnet.gets.size
        nodeBegan(31_000)

        // As above, two reads straddle when a sweep due at five seconds would have shown: the node is not young
        // any more, the gap is the minute again, and no second sweep runs.
        lastSweepBegan(5_100)
        val reads = ProbingTailnet.reads
        await("the two reads after the gap", 15_000) { ProbingTailnet.reads >= reads + 2 }
        assertEquals(1, Tailnet.sweepsFinished)
        assertEquals(probes, ProbingTailnet.gets.size)
        assertFalse(Tailnet.searching)
    }

    @Test fun aSweepAnsweredAfterTheNodeLeftRunningPublishesNothingAndAReturnToRunningLooksOftenAgain() {
        val held = CountDownLatch(1)
        ProbingTailnet.hold = held
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the first probe") { ProbingTailnet.gets.size == 1 }
        // The key expires while the first sweep is held on its probe: the node leaves Running without a new
        // generation, and forgetDiscovery clears what it has found so far (#743).
        ProbingTailnet.statusOverride = KeyExpiredStatus
        await("the node left Running", 10_000) { Tailnet.state is TailnetState.LoggedOut }
        held.countDown()
        await("the held sweep's probes are done") { ProbingTailnet.gets.size == 5 }
        // The answer is handled (or dropped) only when the sweep's posts have run, and `sweeping` clears in the
        // `finally` that queues the last of them: wait for the end while the node is still logged out, run the
        // main thread, and only then assert what was published.
        await("the held sweep's end") { !sweeping().get() }
        idle()

        // The sweep found the lab server, but it ended after the node left Running: it publishes nothing.
        assertEquals(emptyList<DiscoveredServer>(), Tailnet.discovered)
        assertFalse(serverFound())

        // Signed in again in the browser, without a new start: Running on the same generation looks often again.
        ProbingTailnet.statusOverride = null
        await("the sweep after the return to Running", 15_000) { Tailnet.sweepsFinished == 1 }
        assertEquals(listOf(DiscoveredServer("lab", "https://lab.ts.net")), Tailnet.discovered)
    }

    @Test fun aRestartWithinTheMinuteSweepsOnTheFirstPollThatReportsRunning() {
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the first sweep's end") { Tailnet.sweepsFinished == 1 }
        assertEquals(listOf(DiscoveredServer("lab", "https://lab.ts.net")), Tailnet.discovered)

        // Stopped and started again inside the young window: forgetDiscovery has cleared that a server was found,
        // and the first read of the new node reports Running and sweeps at once, before the next read, which is
        // three seconds away. This is also what brings the frequent sweeps back after a stop and a start.
        lastSweepBegan(5_100)
        Tailnet.stop()
        idle()
        val reads = ProbingTailnet.reads
        Tailnet.start(context.cacheDir.resolve("tailnet"), "velo", "")
        await("the restarted node's first sweep", 15_000) { Tailnet.sweepsFinished == 1 }
        assertEquals("the first poll swept", reads + 1, ProbingTailnet.reads)
        assertEquals(listOf(DiscoveredServer("lab", "https://lab.ts.net")), Tailnet.discovered)
    }

    @Test fun aStartAndEveryChangeKeepTheMachinesOfTheDisconnectedRemotesOutOfTheSweeps() {
        val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
        val setup = HostStore(prefs).also { it.migrate() }
        val saved = setup.saveRemote("home-nas", nas.url)!!
        val ssh = setup.saveRemote("studio", "ssh://alice@studio.ts.net:2222")!!
        setup.setRemoteDisconnected(ssh.id, true)
        Tailnet.quiet(emptyList())

        // A restart: the sweep leaves out what the store says is disconnected, before any sweep can run.
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        try {
            assertEquals(setOf("studio.ts.net"), Tailnet.quietMachines)
            app.disconnectRemote(saved.id)
            assertEquals(setOf("nas.ts.net", "studio.ts.net"), Tailnet.quietMachines)
            // Removed, or connected again: probed again, or gone.
            app.removeRemote(ssh.id)
            assertEquals(setOf("nas.ts.net"), Tailnet.quietMachines)
            app.connectRemote(saved.id)
            assertEquals(emptySet<String>(), Tailnet.quietMachines)
        } finally {
            app.destroy()
        }
    }

    @Test fun onlyThePeersOfDisconnectedRemotesAreLeftOut() {
        assertTrue(probed(lab, quietMachines = setOf("nas.ts.net")))
        assertTrue(probed(TailnetPeer("nas", "NAS.ts.net."), quietMachines = emptySet()))
        assertFalse(probed(TailnetPeer("nas", "nas.ts.net"), quietMachines = setOf("nas.ts.net")))
        // The machine of each kind of locator, as a sweep's peer names it; a socket path is on the phone.
        assertEquals("rex.example.ts.net", remoteHost("https://Rex.example.ts.net/"))
        assertEquals("192.0.2.29", remoteHost("http://192.0.2.29:7890"))
        assertEquals("studio.example", remoteHost("ssh://alice@Studio.example:2222"))
        assertEquals("[2001:db8::1]", remoteHost("https://[2001:db8::1]:8443"))
        assertEquals(null, remoteHost("/tmp/rex.sock"))
    }

    @Test fun duplicateHostNamesDoNotOverrideMagicDnsEvenWhenTheCanonicalPeerIsOffline() {
        for (online in listOf(true, false)) {
            val peers = parsePeers("""{"Peer":{
                "one":{"Online":$online,"HostName":"Studio","DNSName":"studio.tail.ts.net."},
                "two":{"Online":true,"HostName":"STUDIO","DNSName":"studio-1.tail.ts.net."}}}""")
            val probedNames = peers.filter { probed(it, setOf("studio")) }.map { it.dns }
            assertEquals(listOf("studio-1.tail.ts.net"), probedNames)
        }
    }

    @Test fun everyKnownAliasAndAddressExcludesOnlyItsPeer() {
        val peer = parsePeers("""{"Peer":{"k":{"Online":true,"HostName":"original","DNSName":"studio.tail.ts.net.",
            "TailscaleIPs":["100.64.0.9","fd7a:115c:a1e0::1"]}}}""").single()
        for (host in listOf("studio.tail.ts.net.", "STUDIO", "original", "100.64.0.9", "[FD7A:115C:A1E0:0:0:0:0:1]")) {
            Tailnet.quiet(listOf(nas.copy(url = "ssh://alice@$host:2222", disconnected = true)))
            assertFalse(host, probed(peer, Tailnet.quietMachines))
            assertTrue(host, probed(lab, Tailnet.quietMachines))
        }
        Tailnet.quiet(listOf(nas.copy(url = "https://studio.unrelated.example", disconnected = true)))
        assertTrue("a shared DNS label alone does not alias two full names", probed(peer, Tailnet.quietMachines))
    }
}

/** The status of a node whose key expired while it ran: logged in before, no login page open yet. */
private const val KeyExpiredStatus = """{"status":{"BackendState":"NeedsLogin"}}"""

/**
 * The app's Tailscale node, absent from a JVM test: it starts at once and runs, with three peers online. Each probe
 * is counted in [gets]; when [hold] is set, the next probe waits on it first. Each read of the status is counted in
 * [reads], so a test waits for the worker to have looked, and [statusOverride] makes it report another state, as a
 * key that expired does (#743).
 */
@Implements(TailnetNative::class)
class ProbingTailnet {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        @JvmStatic @Implementation fun start(dir: String, hostname: String, controlUrl: String, logoutOnly: Boolean, sendLogs: Boolean): String? = null

        private const val RUNNING_STATUS = """{"status":{"BackendState":"Running","Self":{"DNSName":"phone.example.ts.net."},
            "TailscaleIPs":["100.64.0.80"],"Peer":{
            "slow":{"HostName":"alpha","DNSName":"alpha.ts.net.","Online":true},
            "nas":{"HostName":"home-nas","DNSName":"nas.ts.net.","Online":true},
            "lab":{"HostName":"lab","DNSName":"lab.ts.net.","Online":true}}}}"""

        /** The status the node reports next while a test has it set: null is the running tailnet. */
        @Volatile var statusOverride: String? = null

        /** How many reads of the status the node has answered. */
        @Volatile var reads = 0

        @JvmStatic @Implementation fun statusJson(): String {
            reads += 1
            return statusOverride ?: RUNNING_STATUS
        }

        @JvmStatic @Implementation fun lockStatusJson(): String? = null

        /**
         * Each probe's address, in the order the sweep made it. The sweep adds to it while the test reads it, so an
         * iteration runs on a copy (#850).
         */
        val gets = CopyOnWriteArrayList<String>()

        /** When set, the next probe waits on it before it goes on, and clears it. */
        @Volatile var hold: CountDownLatch? = null

        @JvmStatic @Implementation fun candidatePorts(scheme: String): IntArray? = intArrayOf(443, 7297)

        @JvmStatic @Implementation fun get200(url: String, timeoutMs: Int): String? {
            gets += url
            hold?.let { hold = null; it.await() }
            return if (url.startsWith("https://lab.ts.net")) "# Rex\n\nRex is a terminal multiplexer" else null
        }
    }
}
