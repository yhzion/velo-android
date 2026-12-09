package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetConnection
import io.github.yhzion.velo.TailnetRelay
import io.github.yhzion.velo.TailnetStep
import io.github.yhzion.velo.TailnetUdp
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** What tailscale.com v1.104.1 writes when the network is down (health/warnings.go, `NetworkStatusWarnable`). */
private const val NetworkDown = "Tailscale cannot connect because the network is down. Check your Internet connection."

/**
 * What [Tailnet] makes of its node's connection (#788), from the node's status through the real worker and poll to
 * the main thread: each read shows the step and the rows, and "Can't connect" comes once the node has waited its 15
 * seconds, which count again from a start and from the network's return, and not for a connected or an off node.
 * The node is [RecordingNode]. The clock is the one [Tailnet] reads ([Tailnet.clock]), which each test moves, and the
 * main looper's time with it: where the tick that asks for "Can't connect" waits.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [RecordingNode::class, ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TailnetConnectionWiringTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var now = 1_700_000_000_000L
    private val dir get() = context.filesDir.resolve("tailscale-connection")

    @Before fun aFreshNodeOnAMovedClock() {
        RecordingNode.reset()
        Tailnet.clock = { now }
    }

    @After fun theWallClockAgain() {
        compose.runOnIdle { Tailnet.stop() }
        shadowOf(Looper.getMainLooper()).idle()
        Tailnet.clock = System::currentTimeMillis
    }

    private val stalled = """{"status":{"BackendState":"Starting","AuthURL":"","Health":["$NetworkDown"],"Self":null,"Peer":null}}"""
    private val onTheTailnet = """{"status":{"BackendState":"Running","AuthURL":"","Health":[],
        "Self":{"HostName":"velo-phone","Online":true,"Relay":"fra","CurAddr":"","Addrs":["192.168.1.23:41641","198.51.100.23:41641"]},
        "Peer":{"nodekey:aaaa":{"HostName":"studio-mac","DNSName":"studio-mac.tailnet-example.ts.net.","Online":true,"CurAddr":"","Relay":"fra"}}}}"""

    // Status polls run on a real worker and post to Robolectric's paused main looper.
    private fun awaitNode(timeoutMs: Long = 8_000, done: () -> Boolean) {
        compose.waitUntil(timeoutMs) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            done()
        }
    }

    private fun start() = compose.runOnIdle { Tailnet.start(dir, "velo-phone", "") }

    /** [ms] pass on the moved clock and on the main looper, where the tick that asks for "Can't connect" waits. */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idle()
        now += ms
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    @Test fun eachReadShowsTheStepAndTheRowsOfTheStatus() {
        RecordingNode.statusOverride = onTheTailnet
        start()
        awaitNode { Tailnet.connection != null }
        assertEquals(TailnetConnection(TailnetStep.Connected, TailnetRelay.Region("fra"), visible = 1, udp = TailnetUdp.Works, warnings = emptyList()), Tailnet.connection)
        assertNull(Tailnet.connection?.cantConnect)
    }

    @Test fun theNodeSaysItCanTConnectFifteenSecondsAfterItsStart() {
        RecordingNode.statusOverride = stalled
        start()
        awaitNode { Tailnet.connection != null }
        assertEquals(TailnetStep.Contacting, Tailnet.connection?.step)
        pass(14_999)
        assertNull(Tailnet.connection?.cantConnect)
        pass(1)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
        // It stays until the node changes.
        pass(30_000)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
    }

    @Test fun aStartCountsTheFifteenSecondsAgain() {
        RecordingNode.statusOverride = stalled
        start()
        awaitNode { Tailnet.connection != null }
        pass(15_000)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
        start()
        // What the node before it showed is gone, and its reason with it.
        assertNull(Tailnet.connection)
        awaitNode { Tailnet.connection != null }
        assertNull(Tailnet.connection?.cantConnect)
        pass(14_999)
        assertNull(Tailnet.connection?.cantConnect)
        pass(1)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
    }

    @Test fun theNetworkSReturnCountsTheFifteenSecondsAgain() {
        RecordingNode.statusOverride = stalled
        start()
        awaitNode { Tailnet.connection != null }
        pass(10_000)
        compose.runOnIdle { Tailnet.networkReturned() }
        // Fifteen seconds since the start have passed at 5 s from here: the count began again at the return.
        pass(14_999)
        assertNull(Tailnet.connection?.cantConnect)
        pass(1)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
    }

    @Test fun aConnectedNodeAndAnOffOneSayTheyCanTConnectNoMore() {
        RecordingNode.statusOverride = stalled
        start()
        awaitNode { Tailnet.connection != null }
        pass(15_000)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
        RecordingNode.statusOverride = onTheTailnet
        awaitNode { Tailnet.connection?.step == TailnetStep.Connected }
        assertNull(Tailnet.connection?.cantConnect)
        compose.runOnIdle { Tailnet.stop() }
        assertNull(Tailnet.connection)
        // Started again from off, the node has its 15 seconds.
        RecordingNode.statusOverride = stalled
        start()
        awaitNode { Tailnet.connection != null }
        assertNull(Tailnet.connection?.cantConnect)
        pass(15_000)
        assertEquals(NetworkDown, Tailnet.connection?.cantConnect)
    }
}
