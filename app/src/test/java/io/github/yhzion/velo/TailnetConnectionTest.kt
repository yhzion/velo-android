package io.github.yhzion.velo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The connection Velo reads from its Tailscale node's status (`tailscale status --json`, tailscale.com v1.104.1): the
 * step, the rows and the reason of Settings › Tailscale (#788). The fixtures keep the shape the node writes, with
 * names and addresses replaced, and leave out what nothing reads.
 */
class TailnetConnectionTest {
    /** Two of health's texts, as tailscale.com v1.104.1 writes them (health/warnings.go). */
    private val NetworkDown = "Tailscale cannot connect because the network is down. Check your Internet connection."

    private fun peer(name: String, online: Boolean = true, rest: String = "") =
        """"nodekey:$name":{"HostName":"$name","DNSName":"$name.tailnet-example.ts.net.","TailscaleIPs":["100.64.0.1"],""" +
            """"Addrs":null,"CurAddr":"","Relay":"fra","Online":$online$rest}"""

    /** Three devices of the tailnet, two of them online; none has been written to yet, so none shows a direct path. */
    private val threePeers = listOf(peer("studio-mac"), peer("build-server"), peer("old-laptop", online = false)).joinToString(",")

    private val localOnly = """["192.168.1.23:41641","[fd7a:115c:a1e0::1]:41641"]"""

    /**
     * The `status` object of a node as the node writes it, with what a test changes: by default a phone on the tailnet,
     * whose public address a STUN server gave it. [addrs] and [health] are JSON, null for none.
     */
    private fun node(
        backend: String = "Running", authUrl: String = "", online: Boolean = true, relay: String = "fra", curAddr: String = "",
        addrs: String? = """["192.168.1.23:41641","198.51.100.23:41641"]""", health: String? = null, peers: String = threePeers,
    ) = """{"BackendState":"$backend","AuthURL":"$authUrl","TailscaleIPs":["100.64.0.9"],"Health":$health,
        "Self":{"HostName":"velo-phone","DNSName":"velo-phone.tailnet-example.ts.net.","TailscaleIPs":["100.64.0.9"],
                "Addrs":$addrs,"CurAddr":"$curAddr","Relay":"$relay","Online":$online},
        "Peer":{$peers}}"""

    private fun connection(status: String): TailnetConnection = parseTailnetConnection(Json.parseToJsonElement(status).jsonObject)

    private fun connection(step: TailnetStep, relay: TailnetRelay = TailnetRelay.None, visible: Int = 0, udp: TailnetUdp = TailnetUdp.Unknown) =
        TailnetConnection(step, relay, visible, udp, emptyList())

    // The steps.

    @Test fun aRunningNodeWithARelayAndPeersIsConnectedAndShowsItsRows() {
        assertEquals(connection(TailnetStep.Connected, TailnetRelay.Region("fra"), visible = 2, udp = TailnetUdp.Works), connection(node()))
    }

    @Test fun aNodeThatReachedTailscaleWithoutARelayIsFindingOne() {
        assertEquals(connection(TailnetStep.FindingRelay, TailnetRelay.None, visible = 2), connection(node(relay = "", addrs = null)))
    }

    @Test fun aNodeThatCannotReachItsRelayIsStillFindingOne() {
        // The region is chosen before the relay is reached (magicsock's setNearestDERP), so a home region alone is no
        // connection: only the health's word that it got through speaks for one (#788, the first round's review).
        val noRelay = "Tailscale could not connect to any relay server. Check your Internet connection."
        val blocked = connection(node(health = """["$noRelay"]"""))
        assertEquals(TailnetStep.FindingRelay, blocked.step)
        assertEquals(TailnetRelay.Region("fra"), blocked.relay)
        // The node reached its home region and has not heard from it for too long: the same.
        val stalled = connection(node(health = """["Tailscale hasn't heard from the 'fra' relay server in 4m0s. The server might be temporarily unavailable."]"""))
        assertEquals(TailnetStep.FindingRelay, stalled.step)
        assertEquals(TailnetStep.Connected, connection(node()).step)
    }

    @Test fun aSignedOutNodeWithALoginPageWaitsForTheSignIn() {
        val page = node(backend = "NeedsLogin", authUrl = "https://login.example/a/abc123", online = false, relay = "", addrs = null, peers = "")
        assertEquals(connection(TailnetStep.WaitingForSignIn), connection(page))
    }

    @Test fun aRunningNodeOutOfContactWithTailscaleIsContactingItAgain() {
        val read = connection(node(online = false))
        assertEquals(TailnetStep.Contacting, read.step)
        // The relay it had stays: the node can be back in a moment.
        assertEquals(TailnetRelay.Region("fra"), read.relay)
    }

    @Test fun everyOtherNodeIsContactingTailscale() {
        for (backend in listOf("Starting", "NoState", "Stopped", "NeedsMachineAuth"))
            assertEquals(backend, TailnetStep.Contacting, connection(node(backend = backend, online = false)).step)
        // NeedsLogin before the control server has given a login page.
        assertEquals(TailnetStep.Contacting, connection(node(backend = "NeedsLogin", online = false, relay = "")).step)
    }

    // The rows.

    @Test fun theRelayInUseIsTheNodesRegionAndItsOwnCurAddrIsNotRead() {
        // v1.104.1 never writes Self.CurAddr (magicsock's UpdateStatus gives only the addresses and the region), so a
        // status that carries one anyway is not read for the row: a direct connection has no row of its own (#788).
        assertEquals(TailnetRelay.Region("fra"), connection(node(curAddr = "198.51.100.23:41641")).relay)
        assertEquals(TailnetRelay.None, connection(node(relay = "", curAddr = "198.51.100.23:41641")).relay)
    }

    @Test fun theVisibleDevicesAreThePeersThatAreOnline() {
        assertEquals(2, connection(node()).visible)
        assertEquals(1, connection(node(peers = listOf(peer("studio-mac"), peer("old-laptop", online = false)).joinToString(","))).visible)
        assertEquals(0, connection(node(peers = "")).visible)
    }

    @Test fun aStatusWithNeitherSelfNorPeersIsRead() {
        val read = connection("""{"BackendState":"NeedsLogin","AuthURL":"https://login.example/a/abc123","Self":null,"Peer":null,"Health":null}""")
        assertEquals(connection(TailnetStep.WaitingForSignIn), read)
    }

    @Test fun udpWorksOnceTheNodeOrAPeerIsKnownToBeReachedOverUdp() {
        // A public IPv4 address of the node's own: a STUN server or a port mapping gave it, over UDP.
        assertEquals(TailnetUdp.Works, connection(node()).udp)
        // A peer's direct address, and a peer's relay: a path over UDP is in use.
        fun withPeer(rest: String) = connection(node(addrs = localOnly, peers = peer("studio-mac", rest = rest))).udp
        assertEquals(TailnetUdp.Works, withPeer(""","CurAddr":"203.0.113.5:41641""""))
        assertEquals(TailnetUdp.Works, withPeer(""","PeerRelay":"203.0.113.9:40000:1""""))
        // A peer relay over IPv6 counts too: the node reaches through it.
        assertEquals(TailnetUdp.Works, withPeer(""","PeerRelay":"[2001:db8:1::9]:40000:1""""))
    }

    @Test fun aGlobalIPv6AddressOfTheNodeSaysNothingOfUdp() {
        // Velo hands the node the phone's own IPv6 address as one of its interfaces (native/tailscale/android.go), and
        // the status puts it among the node's addresses whatever STUN answers: it cannot stand for an answer over UDP,
        // or a phone with IPv6 shows Works where a firewall blocks it (#788, the first round's review).
        assertEquals(TailnetUdp.DoesNotWork, connection(node(addrs = """["192.168.1.23:41641","[2001:db8:1::9]:41641"]""")).udp)
        assertEquals(TailnetUdp.Unknown, connection(node(online = false, addrs = """["[2001:db8:1::9]:41641"]""")).udp)
    }

    @Test fun aPhoneOnIPv6OnlyCellularSaysNothingOfUdpWithItsClatAddress() {
        // IPv6-only cellular gives the phone an IPv4 address through clatd, 192.0.0.4 for the CLAT (RFC 7335), and
        // Velo's outbound route hands it to the node as one of its interfaces. It is the phone's own, not a STUN
        // answer, so it cannot show Works where the carrier blocks UDP (#788, the second round's review).
        assertEquals(TailnetUdp.DoesNotWork, connection(node(addrs = """["192.0.0.4:41641","[2001:db8:1::9]:41641"]""")).udp)
        // A VPN app's benchmarking range is the same: the phone's own, no STUN answer.
        assertEquals(TailnetUdp.DoesNotWork, connection(node(addrs = """["198.18.0.9:41641"]""")).udp)
    }

    @Test fun udpDoesNotWorkWhenANodeOnTheTailnetHasHadNoAnswerOverIt() {
        assertEquals(TailnetUdp.DoesNotWork, connection(node(addrs = localOnly)).udp)
        assertEquals(TailnetUdp.DoesNotWork, connection(node(relay = "", addrs = localOnly)).udp)
        // The node says so itself, wherever it is.
        val deaf = node(backend = "Starting", online = false, relay = "", addrs = null, health = """["$NoUdpWarning"]""")
        assertEquals(TailnetUdp.DoesNotWork, connection(deaf).udp)
    }

    @Test fun udpIsNotKnownBeforeTheNodeReachedTailscale() {
        assertEquals(TailnetUdp.Unknown, connection(node(backend = "Starting", online = false, relay = "", addrs = localOnly)).udp)
        assertEquals(TailnetUdp.Unknown, connection(node(backend = "Starting", online = false, relay = "", addrs = null)).udp)
        assertEquals(TailnetUdp.Unknown, connection(node(online = false, addrs = localOnly)).udp)
    }

    @Test fun aPublicAddressIsAPublicIPv4OneAndIPv6AddressesNeverAre() {
        for (public in listOf("198.51.100.23:41641", "8.8.8.8:41641", "[::ffff:198.51.100.23]:41641"))
            assertTrue(public, isPublicAddress(public))
        for (notPublic in listOf(
            "10.0.2.15:41641", "172.16.4.1:41641", "192.168.1.23:41641", "100.64.0.9:41641", "169.254.1.2:41641", "127.0.0.1:41641", "0.0.0.0:41641",
            "[::ffff:192.168.1.23]:41641", "[fd7a:115c:a1e0::1]:41641", "[fe80::1%wlan0]:41641", "[::1]:41641",
            // IPv6 of the phone's own, whatever its scope: the status cannot tell it from a STUN answer.
            "[2001:db8:1::9]:41641", "[2400:cb00::1]:41641",
            // IPv4 of the phone's own without a STUN answer: the CLAT of IPv6-only cellular (RFC 7335) and a VPN
            // app's benchmarking range (#788, the second round's review).
            "192.0.0.4:41641", "198.18.0.9:41641", "198.19.255.1:41641",
        )) assertFalse(notPublic, isPublicAddress(notPublic))
        // The ranges around them are public: only 192.0.0.0/24 and 198.18.0.0/15 are local.
        for (public in listOf("192.0.2.10:41641", "192.0.1.4:41641", "198.20.0.9:41641", "198.17.0.9:41641"))
            assertTrue(public, isPublicAddress(public))
    }

    // The warnings and the reason.

    @Test fun theWarningsAreTheHealthStringsInAStableOrder() {
        val read = connection(node(health = """["Second warning.","First warning.",5,null," "]"""))
        // Sorted: the node collects the warnings from a Go map, so the order it writes changes between reads, and the
        // reason must not change with it (#788, the first round's review).
        assertEquals(listOf("First warning.", "Second warning."), read.warnings)
        assertEquals("First warning.", cantConnectReason(read, TailnetState.Running("velo-phone", emptyList())))
        assertEquals(read.warnings, connection(node(health = """["First warning.","Second warning."]""")).warnings)
    }

    @Test fun aNodeWithAWarningGivesItAsTheReason() {
        val read = connection(node(backend = "Starting", online = false, relay = "", addrs = null, health = """["$NetworkDown"]"""))
        assertEquals(TailnetStep.Contacting, read.step)
        assertEquals(listOf(NetworkDown), read.warnings)
        assertEquals(NetworkDown, cantConnectReason(read, TailnetState.Starting))
    }

    @Test fun theReasonIsWhatTheStateSaysWhenTheNodeGivesNoWarning() {
        val contacting = connection(TailnetStep.Contacting)
        assertEquals("Contacting Tailscale", cantConnectReason(contacting, TailnetState.Starting))
        assertEquals("Contacting Tailscale", cantConnectReason(contacting, TailnetState.LoggedOut))
        assertEquals("Waiting for the sign-in", cantConnectReason(contacting.copy(step = TailnetStep.WaitingForSignIn), TailnetState.NeedsLogin("https://login.example/a/abc123")))
        assertEquals("Finding a relay", cantConnectReason(contacting.copy(step = TailnetStep.FindingRelay), TailnetState.Running("velo-phone", emptyList())))
        assertEquals("waiting for the tailnet admin to approve this device",
            cantConnectReason(contacting, TailnetState.Error("waiting for the tailnet admin to approve this device")))
        assertEquals(NeedsLogsReason, cantConnectReason(contacting, TailnetState.NeedsLogs))
        assertEquals(TailnetLockedOutReason, cantConnectReason(contacting, TailnetState.LockedOut("nodekey:abc")))
    }

    @Test fun aWarningIsTheReasonWhateverTheStateSays() {
        val read = connection(TailnetStep.Contacting, warnings = listOf(NetworkDown))
        assertEquals(NetworkDown, cantConnectReason(read, TailnetState.Error("the node is stopped")))
    }

    @Test fun aTailnetThatNeedsLogsGivesVelosOwnSentenceRatherThanTailscales() {
        // Tailscale's warning there names a command line ("Remove --no-logs-no-support from tailscaled command
        // line"), which a phone cannot run: Velo's own sentence is the reason (#788, the first round's review).
        val localLog = "The local log is misconfigured: tailnet requires logging to be enabled. Remove --no-logs-no-support from tailscaled command line."
        val read = connection(TailnetStep.Contacting, warnings = listOf("Tailscale is stopped.", localLog))
        assertEquals(NeedsLogsReason, cantConnectReason(read, TailnetState.NeedsLogs))
        assertEquals(TailnetLockedOutReason, cantConnectReason(connection(TailnetStep.Contacting, warnings = listOf(TailnetLockedOutHealth)), TailnetState.LockedOut("nodekey:abc")))
    }

    private fun connection(step: TailnetStep, warnings: List<String>) = TailnetConnection(step, TailnetRelay.None, 0, TailnetUdp.Unknown, warnings)

    // One text, parsed once.

    @Test fun oneStatusTextGivesTheStateAndTheConnection() {
        val read = readTailnetStatus("""{"status":${node()}}""")
        assertEquals(TailnetState.Running("velo-phone.tailnet-example.ts.net", listOf("100.64.0.9")), read.state)
        assertEquals(connection(TailnetStep.Connected, TailnetRelay.Region("fra"), visible = 2, udp = TailnetUdp.Works), read.connection)
        assertNull(readTailnetStatus("{}").connection)
        assertNull(readTailnetStatus("""{"statusError":"unavailable","status":null}""").connection)
        assertNull(readTailnetStatus("not json").connection)
    }
}

/** The 15 seconds a node that is on gets before it says it can't connect, on a clock the test moves. */
class ConnectWaitTest {
    private var now = 1_700_000_000_000L
    private val wait = ConnectWait { now }
    private val contacting = TailnetConnection(TailnetStep.Contacting, TailnetRelay.None, 0, TailnetUdp.Unknown, emptyList())
    private val state = TailnetState.Starting

    private fun pass(ms: Long) { now += ms }

    @Test fun aNodeSaysWhyItCanTConnectOnceFifteenSecondsHavePassed() {
        wait.start()
        wait.follow(contacting.step)
        pass(14_999)
        assertNull(wait.cantConnect(contacting, state))
        assertEquals(1L, wait.leftMs())
        pass(1)
        assertEquals("Contacting Tailscale", wait.cantConnect(contacting, state))
        assertEquals(0L, wait.leftMs())
        pass(60_000)
        assertEquals("Contacting Tailscale", wait.cantConnect(contacting, state))
    }

    @Test fun theTimeCountsFromTheNodesLastStart() {
        wait.start()
        wait.follow(contacting.step)
        pass(10_000)
        wait.start()
        pass(14_999)
        assertNull(wait.cantConnect(contacting, state))
        pass(1)
        assertEquals("Contacting Tailscale", wait.cantConnect(contacting, state))
    }

    @Test fun theTimeCountsFromTheNetworkSReturn() {
        wait.start()
        wait.follow(contacting.step)
        pass(10_000)
        wait.networkReturned()
        pass(14_999)
        assertNull(wait.cantConnect(contacting, state))
        pass(1)
        assertEquals("Contacting Tailscale", wait.cantConnect(contacting, state))
    }

    @Test fun aConnectedNodeSaysNothingAndCountsAgainOnceItIsNot() {
        wait.start()
        wait.follow(TailnetStep.Connected)
        pass(60_000)
        val connected = contacting.copy(step = TailnetStep.Connected)
        assertNull(wait.cantConnect(connected, TailnetState.Running("velo-phone", emptyList())))
        assertEquals(-1L, wait.leftMs())
        // The control server is lost: the node is on its way again, and has its 15 seconds from here.
        wait.follow(TailnetStep.Contacting)
        pass(14_999)
        assertNull(wait.cantConnect(contacting, TailnetState.Running("velo-phone", emptyList())))
        pass(1)
        assertEquals("Contacting Tailscale", wait.cantConnect(contacting, TailnetState.Running("velo-phone", emptyList())))
    }

    @Test fun aNodeThatWaitsKeepsItsPlaceWhenItsStepChangesOrItGivesNoStatus() {
        wait.follow(TailnetStep.Contacting)
        pass(10_000)
        wait.follow(TailnetStep.WaitingForSignIn)
        wait.follow(null)
        pass(4_999)
        assertNull(wait.cantConnect(contacting.copy(step = TailnetStep.WaitingForSignIn), state))
        pass(1)
        assertEquals("Waiting for the sign-in", wait.cantConnect(contacting.copy(step = TailnetStep.WaitingForSignIn), TailnetState.NeedsLogin("https://login.example/a/abc123")))
    }

    @Test fun anOffNodeSaysNothing() {
        wait.start()
        wait.stop()
        pass(60_000)
        assertNull(wait.cantConnect(contacting, state))
        assertEquals(-1L, wait.leftMs())
        // Off, a returned network begins no wait: the next status does.
        wait.networkReturned()
        assertEquals(-1L, wait.leftMs())
        wait.follow(TailnetStep.Contacting)
        assertEquals(15_000L, wait.leftMs())
    }

    @Test fun aReasonNeedsTheTimeAndANodeThatIsNotConnected() {
        wait.start()
        pass(15_000)
        val connected = contacting.copy(step = TailnetStep.Connected, warnings = listOf("a warning"))
        assertNull(wait.cantConnect(connected, state))
        assertEquals("a warning", wait.cantConnect(contacting.copy(warnings = listOf("a warning")), state))
    }
}
