package io.github.yhzion.velo

import io.github.yhzion.velo.core.Remote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `tailnet-status.json`: a hand-authored `tailscale status --json` example,
 * wrapped as [TailnetNative.statusJson] returns it. The workstation is online;
 * the build agent is active but offline.
 */
private fun fixture(): String =
    TailnetDiscoveryTest::class.java.classLoader!!.getResource("tailnet-status.json")!!.readText()

class TailnetDiscoveryTest {
    @Test fun onlyTheOnlinePeerIsDiscovered() {
        val peers = parsePeers(fixture())
        assertEquals(listOf(TailnetPeer("workstation", "workstation.tailnet.example", listOf("198.51.100.10"))), peers)
    }

    @Test fun theFixtureIsRunning() = assertEquals(
        TailnetState.Running("velo.tailnet.example", listOf("192.0.2.40", "2001:db8:1::1")),
        parseTailnetStatus(fixture()),
    )

    @Test fun peersWithoutADnsNameOrOfflineAreSkippedAndSorted() {
        val text = """{"status":{"Peer":{
            "a":{"HostName":"Zeta","DNSName":"zeta.discovery.example.","Online":true},
            "b":{"HostName":"alpha","DNSName":"alpha.discovery.example.","Online":true},
            "c":{"HostName":"gone","DNSName":"gone.discovery.example.","Online":false},
            "d":{"HostName":"nodns","DNSName":"","Online":true},
            "e":{"DNSName":"bare.discovery.example.","Online":true}}}}"""
        assertEquals(
            listOf(TailnetPeer("alpha", "alpha.discovery.example"), TailnetPeer("bare", "bare.discovery.example"), TailnetPeer("Zeta", "zeta.discovery.example")),
            parsePeers(text),
        )
    }

    @Test fun noPeersInAStoppedOrUnreadableStatus() {
        assertEquals(emptyList<TailnetPeer>(), parsePeers("{}"))
        assertEquals(emptyList<TailnetPeer>(), parsePeers("not json"))
    }

    @Test fun llmsTxtNamingRexIsARexServer() {
        assertTrue(isRexLlmsTxt("# Rex\n\nRex is a terminal multiplexer…"))
        assertFalse(isRexLlmsTxt("<html>Welcome to nginx</html>"))
    }

    @Test fun theFirstPortThatAnswersWithRexIsTheServerAnd7297IsAskedOnlyAfter443DidNot() {
        val peer = TailnetPeer("workstation", "workstation.discovery.example")
        val server = "https://workstation.discovery.example"
        val on443 = "$server/llms.txt"
        val on7297 = "$server:7297/llms.txt"
        val rex = "# Rex\n\nRex is a terminal multiplexer…"
        val notRex = "<html>Welcome to nginx</html>"
        val budget = 4_000
        // What each url answers, what was asked with which time, and the clock: an ask takes as long as `silent` says.
        var now = 0L
        var silent: Map<String, Long> = emptyMap()
        val asked = mutableListOf<Pair<String, Int>>()
        fun sweep(bodies: Map<String, String?>): DiscoveredServer? =
            rexOn(peer, listOf(443, 7297), budget, elapsed = { now }) { url, timeout ->
                asked += url to timeout
                now += silent[url] ?: 0L
                bodies[url]
            }

        // 443 answers with Rex's protocol reference: the server is found there, and 7297 is not asked.
        assertEquals(DiscoveredServer("workstation", server), sweep(mapOf(on443 to rex)))
        assertEquals(listOf(on443 to 2_000), asked)

        // 443 answers nothing, or a page that is not Rex's: 7297 is asked, once, and is the server when it is Rex's.
        for (first in listOf<String?>(null, notRex)) {
            asked.clear()
            assertEquals(DiscoveredServer("workstation", "$server:7297"), sweep(mapOf(on443 to first, on7297 to rex)))
            assertEquals(listOf(on443 to 2_000, on7297 to 4_000), asked)
        }

        // Neither answers with Rex's: no server, and each was asked once.
        for (second in listOf<String?>(null, notRex)) {
            asked.clear()
            assertNull(sweep(mapOf(on443 to notRex, on7297 to second)))
            assertEquals(listOf(on443 to 2_000, on7297 to 4_000), asked)
        }

        // A peer that says nothing on both ports: 443 is given half the budget and 7297 the rest, so the sweep of
        // this peer takes one budget, not one per port.
        now = 0
        asked.clear()
        silent = mapOf(on443 to 2_000L, on7297 to 2_000L)
        assertNull(sweep(emptyMap()))
        assertEquals(listOf(on443 to 2_000, on7297 to 2_000), asked)
        assertEquals(4_000L, now)
    }

    @Test fun onASelfHostedControlServerPlainHttpOn7297IsAskedLastWithinTheSameBudget() {
        val peer = TailnetPeer("workstation", "workstation.discovery.example")
        val server = "https://workstation.discovery.example"
        val plainServer = "http://workstation.discovery.example:7297"
        val on443 = "$server/llms.txt"
        val on7297 = "$server:7297/llms.txt"
        val plain = "$plainServer/llms.txt"
        val rex = "# Rex\n\nRex is a terminal multiplexer…"
        val notRex = "<html>Welcome to nginx</html>"
        val budget = 4_000
        var now = 0L
        var silent: Map<String, Long> = emptyMap()
        val asked = mutableListOf<Pair<String, Int>>()
        fun sweep(bodies: Map<String, String?>): DiscoveredServer? =
            rexOn(peer, listOf(443, 7297), budget, controlUrl = "https://hs.example:9443", elapsed = { now }) { url, timeout ->
                asked += url to timeout
                now += silent[url] ?: 0L
                bodies[url]
            }

        // Rex over HTTPS wins, on either port: the plain address is not asked.
        assertEquals(DiscoveredServer("workstation", server), sweep(mapOf(on443 to rex, plain to rex)))
        assertEquals(listOf(on443 to 2_000), asked)
        asked.clear()
        assertEquals(DiscoveredServer("workstation", "$server:7297"), sweep(mapOf(on7297 to rex, plain to rex)))
        assertEquals(listOf(on443 to 2_000, on7297 to 2_000), asked)

        // Neither HTTPS address answers with Rex's: the plain one is asked, once, and is the server at the address
        // Add Remote saves.
        for (first in listOf<String?>(null, notRex)) for (second in listOf<String?>(null, notRex)) {
            asked.clear()
            assertEquals(DiscoveredServer("workstation", plainServer), sweep(mapOf(on443 to first, on7297 to second, plain to rex)))
            assertEquals(listOf(on443 to 2_000, on7297 to 2_000, plain to 4_000), asked)
        }

        // Nothing answers with Rex's anywhere: no server, and each was asked once.
        asked.clear()
        assertNull(sweep(mapOf(on443 to notRex, on7297 to notRex, plain to notRex)))
        assertEquals(listOf(on443 to 2_000, on7297 to 2_000, plain to 4_000), asked)

        // As on Headscale, where 443 refuses the connection at once and 7297 answers no TLS: the plain address gets
        // what is left of the budget.
        now = 0
        asked.clear()
        silent = mapOf(on443 to 5L, on7297 to 5L)
        assertEquals(DiscoveredServer("workstation", plainServer), sweep(mapOf(plain to rex)))
        assertEquals(listOf(on443 to 2_000, on7297 to 2_000, plain to 3_990), asked)

        // A peer that says nothing on all three addresses takes one budget, not one per address: the first two are
        // given half each, which leaves none for the last.
        now = 0
        asked.clear()
        silent = mapOf(on443 to 2_000L, on7297 to 2_000L, plain to 2_000L)
        assertNull(sweep(emptyMap()))
        assertEquals(listOf(on443 to 2_000, on7297 to 2_000), asked)
        assertEquals(4_000L, now)
    }

    @Test fun aServerFoundAtTheTailnetListenerIsNotOfferedOnceSavedAtThatAddress() {
        val found = DiscoveredServer("workstation", "http://workstation.discovery.example:7297")
        // The address listed is the one Add Remote saves.
        assertEquals(emptyList<DiscoveredServer>(), notYetRows(listOf(found), listOf(Remote("remote:w", "workstation", found.url))))
    }

    @Test fun onlyServersThatAreNotSavedAreFound() {
        val saved = listOf(Remote("remote:w", "workstation", "https://workstation.tailnet.example"))
        val found = listOf(
            DiscoveredServer("workstation", "https://workstation.tailnet.example"),
            DiscoveredServer("lab-laptop", "https://lab-laptop.tailnet.example"),
            DiscoveredServer("studio", "https://studio.tailnet.example"),
        )
        // The workstation is saved; the laptop and studio are not.
        assertEquals(listOf(found[1], found[2]), notYetRows(found, saved))
        // With nothing saved (the start screen) every running server is offered.
        assertEquals(found, notYetRows(found, emptyList()))
    }

    @Test fun aSavedRemoteMatchesHoweverEitherUrlIsSpelled() {
        val workstation = DiscoveredServer("workstation", "https://workstation.tailnet.example")
        for (spelling in listOf("https://WORKSTATION.tailnet.example:443/", "workstation.tailnet.example", "https://workstation.tailnet.example/llms.txt")) {
            assertEquals(spelling, emptyList<DiscoveredServer>(), notYetRows(listOf(workstation), listOf(Remote("remote:w", "w", spelling))))
        }
        val shouting = DiscoveredServer("WORKSTATION", "https://WORKSTATION.tailnet.example:443")
        assertEquals(emptyList<DiscoveredServer>(), notYetRows(listOf(shouting), listOf(Remote("remote:w", "w", "https://workstation.tailnet.example"))))
        // Another machine whose name only starts alike is still found.
        val other = DiscoveredServer("workstation2", "https://workstation2.tailnet.example")
        assertEquals(listOf(other), notYetRows(listOf(other), listOf(Remote("remote:w", "w", "https://workstation.tailnet.example"))))
    }
}

class SweepDueTest {
    @Test fun dueOnARunningNodeAfterTheGap() = assertTrue(sweepDue(running = true, paused = false, lastSweepMs = 0, nowMs = 60_000, gapMs = 60_000))
    @Test fun notBeforeTheGap() = assertFalse(sweepDue(running = true, paused = false, lastSweepMs = 10_000, nowMs = 69_999, gapMs = 60_000))
    @Test fun notWhileAndroidWithholdsTheNetwork() = assertFalse(sweepDue(running = true, paused = true, lastSweepMs = 0, nowMs = 600_000, gapMs = 5_000))
    @Test fun notOnANodeThatIsNotRunning() = assertFalse(sweepDue(running = false, paused = false, lastSweepMs = 0, nowMs = 600_000, gapMs = 5_000))
}

class SweepGapTest {
    @Test fun theMinuteAsARule() {
        // A node that is not Running (0), one more than thirty seconds old, and a young one that found a server.
        assertEquals(60_000L, sweepGapMs(nowMs = 10_000, runningSinceMs = 0, serverFound = false))
        assertEquals(60_000L, sweepGapMs(nowMs = 31_000, runningSinceMs = 1_000, serverFound = false))
        assertEquals(60_000L, sweepGapMs(nowMs = 4_000, runningSinceMs = 1_000, serverFound = true))
        assertEquals(60_000L, sweepGapMs(nowMs = 600_000, runningSinceMs = 599_000, serverFound = true))
    }

    @Test fun fiveSecondsWhileAYoungNodeHasFoundNoServer() {
        assertEquals(5_000L, sweepGapMs(nowMs = 1, runningSinceMs = 1, serverFound = false))
        assertEquals(5_000L, sweepGapMs(nowMs = 30_999, runningSinceMs = 1_000, serverFound = false))
        // The first sweep begins as soon as the node reports Running and finds nothing on a slow handshake: the
        // next one is due five seconds after it began, where the minute would have kept the servers away for a minute.
        val firstBegan = 4_000L
        assertFalse(sweepDue(running = true, paused = false, lastSweepMs = firstBegan, nowMs = 8_999, gapMs = sweepGapMs(8_999, 1, false)))
        assertTrue(sweepDue(running = true, paused = false, lastSweepMs = firstBegan, nowMs = 9_000, gapMs = sweepGapMs(9_000, 1, false)))
    }

    @Test fun theMinuteAgainThirtySecondsAfterTheNodeBeganToRun() {
        assertEquals(5_000L, sweepGapMs(nowMs = 31_999, runningSinceMs = 2_000, serverFound = false))
        assertEquals(60_000L, sweepGapMs(nowMs = 32_000, runningSinceMs = 2_000, serverFound = false))
    }
}
