package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val bastion = Remote("remote:b", "bastion", "ssh://ops@edge.example")
private val lab = Remote("remote:l", "lab", "ssh://me@lab.example:2222")
private val web = Remote("remote:w", "web", "https://web.example")
/** A login no remote here is saved as, so that every saved ssh remote is offered. */
private const val other = "ssh://someone@other.example"

/** The rules of the Advanced rows of an ssh login (#886): a hop and a proxy are kept once the locator rules take them. */
class SshRouteTest {
    private val saved = listOf(bastion, lab, web)
    @Test fun aHopIsReadAsTheLoginItStandsForAndRefusedAsAnAddressIs() {
        assertEquals("ssh://me@edge", checkJump("me@edge").url)
        // The canonical form of a login: the host in lower case, the user as typed.
        assertEquals("ssh://me@edge.example:2222", checkJump(" me@Edge.Example:2222 ").url)
        assertEquals("ssh://me@edge", checkJump("ssh://me@edge").url)
        assertEquals(LocatorProblem.Empty, checkJump("  ").problem)
        assertEquals(LocatorProblem.Empty, checkJump("ssh://").problem)
        // No user or host that starts with `-` (it would read as an ssh option), no password in the address, a user, a port from 1 to 65535.
        assertEquals(LocatorProblem.Malformed, checkJump("-oProxyCommand=x@edge").problem)
        assertEquals(LocatorProblem.Malformed, checkJump("me@-edge").problem)
        assertEquals(LocatorProblem.Password, checkJump("me:pw@edge").problem)
        assertEquals(LocatorProblem.NoUser, checkJump("edge").problem)
        assertEquals(LocatorProblem.NoHost, checkJump("me@").problem)
        assertEquals(LocatorProblem.Malformed, checkJump("me@edge:99999").problem)
        assertEquals(LocatorProblem.Malformed, checkJump("me@edge:0").problem)
        assertEquals(LocatorProblem.Malformed, checkJump("me@edge/path").problem)
        assertEquals(LocatorProblem.Whitespace, checkJump("me@ed ge").problem)
    }

    @Test fun aHopTypedWithTheSchemeIsKeptAsUserAtHost() {
        assertEquals("me@edge:2222", jumpText(" ssh://me@edge:2222 "))
        assertEquals("me@edge", jumpText("me@edge"))
        assertEquals("", jumpText("  "))
    }

    @Test fun aRefusedHopSaysWhyInItsOwnWordsNeverQuotingALoginNobodyTyped() {
        fun sentence(raw: String) = jumpSentence(checkJump(raw))
        assertNull(sentence(""))
        assertNull(sentence("me@edge"))
        assertEquals("Remove the password from the jump host.", sentence("me:pw@edge"))
        assertEquals("Check the format of the jump host: user@host, or user@host:2222 with its port.", sentence("-oProxyCommand=x@edge"))
        assertEquals("Enter the hostname or IP address of the jump host.", sentence("me@"))
        // While the user is being typed, nothing says a username is missing or shows `ssh://al`.
        assertEquals("Enter the jump host as user@host.", sentence("al"))
        assertEquals("Enter the jump host as user@host.", sentence("edge"))
        assertEquals("A jump host has no spaces in it.", sentence("me@ed ge"))
    }

    @Test fun aHopThatIsAlreadyAJumpHostOrTheLoginItselfCannotBeAdded() {
        assertNull(hopTaken("me@gate", listOf("me@hop"), lab.url))
        // However either is spelled; another port or user is another login.
        assertEquals("me@gate is already a jump host.", hopTaken("me@gate", listOf("ssh://ops@edge.example", "me@Gate:22"), lab.url))
        assertNull(hopTaken("me@gate", listOf("me@gate:2222"), lab.url))
        assertNull(hopTaken("me@gate", listOf("ME@gate"), lab.url))
        assertEquals("me@lab.example:2222 is this remote's own address, so it cannot be its own jump host.", hopTaken("me@LAB.example:2222", emptyList(), lab.url))
        // Before there is a login being edited, only the hops already there count.
        assertNull(hopTaken("me@lab.example", emptyList(), null))
        assertEquals("me@lab.example is already a jump host.", hopTaken("me@lab.example", listOf("me@lab.example"), null))
        // A hop that is no login has nothing to be taken for.
        assertNull(hopTaken("-oProxyCommand=x@edge", emptyList(), lab.url))
        // A hop added first, then the address becomes its login: said on the hop's row, not under the one being typed, which is sound.
        assertNull(ownHopSentence("me@gate", lab.url))
        assertNull(ownHopSentence("me@lab.example", null))
        assertEquals("me@lab.example:2222 is this remote's own address, so it cannot be its own jump host.", ownHopSentence("me@Lab.Example:2222", lab.url))
        assertNull(ownHopProblem(listOf("me@gate"), lab.url))
        assertEquals("me@lab.example:2222 is this remote's own address, so it cannot be its own jump host.", ownHopProblem(listOf("me@gate", "me@Lab.Example:2222"), lab.url))
        assertNull(SshRouteDraft(jumps = listOf("me@Lab.Example:2222")).problem(lab.url))
        assertNull(SshRouteDraft(jumps = listOf("me@gate", "me@lab.example:2222"), typed = "me@hop").problem(lab.url))
    }

    @Test fun theRowsCanBeConfirmedOnceNothingIsRefusedAndWhatTheyWouldKeepCanBeSaved() {
        assertTrue(SshRouteDraft().readyToConfirm())
        assertTrue(SshRouteDraft(typed = "me@gate").readyToConfirm(lab.url))
        // A hop being typed that is refused, already there or the login itself, a hop added that is the login itself, and a refused proxy field.
        for (draft in listOf(
            SshRouteDraft(typed = "me:pw@gate"),
            SshRouteDraft(jumps = listOf("me@gate"), typed = "me@gate"),
            SshRouteDraft(typed = "me@lab.example:2222"),
            SshRouteDraft(scheme = ProxyScheme.Socks5, host = "-proxy", port = "1080"),
            SshRouteDraft(scheme = ProxyScheme.Socks5, host = "proxy", port = "1080", username = "-alice"),
            SshRouteDraft(jumps = listOf("me@lab.example:2222"), typed = "me@hop"),
        )) assertFalse(draft.toString(), draft.readyToConfirm(lab.url))
        // A proxy chosen with nothing typed yet says nothing, and cannot be confirmed: its host and port are still to come.
        val blank = SshRouteDraft(scheme = ProxyScheme.Socks5)
        assertNull(blank.problem())
        assertFalse(blank.readyToConfirm(lab.url))
        assertTrue(blank.copy(host = "proxy", port = "1080").readyToConfirm(lab.url))
    }

    @Test fun theSavedFormIsTheAddedHopsAndTheProxyWithoutItsPasswordNeverTheHopBeingTyped() {
        val draft = SshRouteDraft(jumps = listOf("ssh://ops@edge.example", "me@gate"), typed = "me@lab",
            scheme = ProxyScheme.Http, host = " Proxy.Example ", port = " 3128 ", username = " alice ", password = "s3cret")
        assertEquals(
            SshRoute(listOf("ssh://ops@edge.example", "me@gate"), SshProxy(ProxyScheme.Http, "Proxy.Example", 3128, "alice")),
            draft.route(),
        )
        assertNull(draft.problem())
        // Nothing added and no proxy chosen is the empty route: the login by its own address.
        assertEquals(SshRoute(), SshRouteDraft().route())
        assertEquals(SshRoute(jumps = listOf("me@gate")), SshRouteDraft(jumps = listOf("me@gate"), typed = "me@hop").route())
        assertEquals(SshRoute(jumps = listOf("ssh://ops@edge.example", "me@gate")), draft.copy(scheme = null).route())
    }

    @Test fun theHopBeingTypedIsAddedAsTheLastJumpHostAsItWasTyped() {
        assertEquals(
            SshRouteDraft(jumps = listOf("me@gate", "Me@Lab.Example:2222")),
            SshRouteDraft(jumps = listOf("me@gate"), typed = " ssh://Me@Lab.Example:2222 ").withTypedHopAdded(),
        )
        val none = SshRouteDraft(jumps = listOf("me@gate"), typed = "  ")
        assertEquals(none, none.withTypedHopAdded())
    }

    @Test fun aHopBeingTypedThatIsRefusedIsJudgedAndHoldsBackNothingThatIsAdded() {
        for (refused in listOf("-oProxyCommand=x@edge", "me:pw@edge", "edge")) {
            val draft = SshRouteDraft(jumps = listOf("me@gate"), typed = refused, scheme = ProxyScheme.Http, host = "proxy", port = "8080")
            assertEquals(refused, SshRouteProblem(jump = jumpSentence(checkJump(refused))), draft.problem())
            // The hop being typed is no part of what is saved, so what is added is saved.
            assertEquals(refused, SshRoute(listOf("me@gate"), SshProxy(ProxyScheme.Http, "proxy", 8080)), draft.route())
        }
        // A hop that cannot be added is refused like one that is no login.
        assertEquals(SshRouteProblem(jump = "me@gate is already a jump host."), SshRouteDraft(jumps = listOf("me@gate"), typed = "me@GATE").problem())
        assertEquals(
            SshRouteProblem(jump = "me@lab.example:2222 is this remote's own address, so it cannot be its own jump host."),
            SshRouteDraft(typed = "me@lab.example:2222").problem(lab.url),
        )
    }

    @Test fun anAddedHopThatIsNoLoginIsNotSaved() {
        for (refused in listOf("-oProxyCommand=x@edge", "me:pw@edge", "edge", "me@edge/path", "")) {
            assertNull(refused, SshRouteDraft(jumps = listOf("me@gate", refused)).route())
        }
    }

    @Test fun aProxySaysNothingWhileItsHostAndPortAreBlankAndEachFieldThenSaysWhatIsWrongWithIt() {
        // None chosen: the fields are not judged.
        assertNull(SshRouteDraft(host = "not judged", port = "x", username = "-not judged").problem())
        val chosen = SshRouteDraft(scheme = ProxyScheme.Socks5)
        // Blank, both say nothing, as a blank address does; the proxy still cannot be saved.
        assertNull(chosen.problem())
        assertNull(chosen.route())
        // The one left blank says so once the other has something.
        assertEquals(SshRouteProblem(port = PROXY_PORT_MISSING), chosen.copy(host = "proxy.example").problem())
        assertEquals(SshRouteProblem(host = PROXY_HOST_MISSING), chosen.copy(port = "1080").problem())
        assertNull(chosen.copy(host = " proxy.example ", port = " 1080 ").problem())
        assertEquals(SshRoute(proxy = SshProxy(ProxyScheme.Socks5, "proxy.example", 1080)), chosen.copy(host = "proxy.example", port = "1080").route())
        // A host or a port the locator rules refuse for an address is refused here, each under its own sentence.
        assertEquals(SshRouteProblem(host = PROXY_HOST_ERROR), chosen.copy(host = "-proxy", port = "1080").problem())
        assertEquals(SshRouteProblem(port = PROXY_PORT_ERROR), chosen.copy(host = "proxy", port = "99999").problem())
        assertEquals(SshRouteProblem(host = PROXY_HOST_ERROR, port = PROXY_PORT_ERROR), chosen.copy(host = "user:pw@proxy", port = "x").problem())
        for ((host, port) in listOf("-proxy" to "1080", "user:pw@proxy" to "1080", "proxy/path" to "1080", "" to "1080", "proxy" to "0",
            "proxy" to "65536", "proxy" to "x")) {
            assertNull("$host:$port", chosen.copy(host = host, port = port).route())
        }
        assertNull(chosen.copy(host = "127.0.0.1", port = "1").problem())
        // Each field is judged alone.
        assertEquals(
            SshRouteProblem(host = PROXY_HOST_ERROR, port = PROXY_PORT_MISSING, username = PROXY_USERNAME_ERROR),
            chosen.copy(host = "-proxy", username = "-alice").problem(),
        )
        assertEquals(SshRouteProblem(username = PROXY_USERNAME_ERROR), chosen.copy(host = "proxy", port = "1080", username = "-alice").problem())
        assertEquals(SshRouteProblem(username = PROXY_USERNAME_ERROR), chosen.copy(host = "proxy", port = "1080", username = "alice:pw").problem())
        assertNull(chosen.copy(host = "proxy", port = "1080", username = "alice.b-1_2").problem())
        assertNull(chosen.copy(host = "proxy", port = "1080", username = " ").problem())
    }

    @Test fun anIpv6ProxyHostIsTakenWithOrWithoutItsBracketsAndKeptWithoutThem() {
        val chosen = SshRouteDraft(scheme = ProxyScheme.Http, port = "8080")
        for (host in listOf("::1", "fe80::1", "[::1]", "[2001:db8::1]", " 2001:db8::1 ")) assertNull(host, chosen.copy(host = host).problem())
        assertEquals(SshProxy(ProxyScheme.Http, "::1", 8080), chosen.copy(host = "[::1]").route()!!.proxy)
        assertEquals(SshProxy(ProxyScheme.Http, "2001:db8::1", 8080), chosen.copy(host = "2001:db8::1").route()!!.proxy)
        assertEquals(SshProxy(ProxyScheme.Http, "proxy.example", 8080), chosen.copy(host = "proxy.example").route()!!.proxy)
        for (bad in listOf("::gg", "[::1", "::1%eth0", "[::1]]")) assertEquals(bad, SshRouteProblem(host = PROXY_HOST_ERROR), chosen.copy(host = bad).problem())
        // A host with one colon is an address with its port, which is no host: refused, and not kept with the port doubled.
        for (bad in listOf("10.0.0.1:3128", "cafe:8080", "2001:db8")) {
            assertEquals(bad, SshRouteProblem(host = PROXY_HOST_ERROR), chosen.copy(host = bad).problem())
            assertNull(bad, chosen.copy(host = bad, port = "3128").route())
        }
    }

    @Test fun aRefusedProxyFieldKeepsTheDraftFromBeingSavedAndASoundOneIsSavedTrimmed() {
        val chosen = SshRouteDraft(jumps = listOf("me@gate"), scheme = ProxyScheme.Http, host = "proxy", port = "8080")
        // A field refused as a number first and the blank ones last, so that a dropped rule fails an assertion and does not crash on a blank port.
        assertNull(chosen.copy(host = "-proxy").route())
        assertNull(chosen.copy(port = "99999").route())
        assertNull(chosen.copy(username = "-alice").route())
        assertNull(chosen.copy(port = "").route())
        assertNull(SshRouteDraft(jumps = listOf("me@gate"), scheme = ProxyScheme.Http).route())
        assertEquals(SshRoute(listOf("me@gate"), SshProxy(ProxyScheme.Http, "proxy", 8080, "")), chosen.copy(host = " proxy ", port = " 8080 ", username = " ").route())
        assertEquals(SshRoute(proxy = SshProxy(ProxyScheme.Socks5, "proxy", 1080)), SshRouteDraft(scheme = ProxyScheme.Socks5, host = "proxy", port = "1080").route())
        // A port typed with zeros in front is its number.
        assertEquals(80, SshRouteDraft(scheme = ProxyScheme.Socks5, host = "proxy", port = "0080").route()!!.proxy!!.port)
    }

    @Test fun aDraftSToStringNeverSaysThePassword() {
        val draft = SshRouteDraft(scheme = ProxyScheme.Socks5, host = "proxy", port = "1080", password = "s3cret")
        assertEquals("SshRouteDraft(jumps=[], typed=, scheme=Socks5, host=proxy, port=1080, username=)", draft.toString())
    }

    @Test fun theSavedFormOfARouteFillsTheRowsAgain() {
        val route = SshRoute(listOf("ssh://ops@edge.example", "me@gate"), SshProxy(ProxyScheme.Socks5, "proxy.example", 1080, "alice"))
        assertEquals(SshRouteDraft(route.jumps, "", ProxyScheme.Socks5, "proxy.example", "1080", "alice", ""), route.draft())
        assertEquals(route, route.draft().route())
        assertEquals(SshRouteDraft(), SshRoute().draft())
        assertTrue(SshRoute().isEmpty())
        assertFalse(route.isEmpty())
        assertFalse(SshRoute(jumps = listOf("me@gate")).isEmpty())
        assertFalse(SshRoute(proxy = SshProxy(ProxyScheme.Http, "proxy", 1)).isEmpty())
    }

    @Test fun aHopKeptAsASavedRemoteIsFoundAgainHoweverItIsSpelledAndOneTypedIsNot() {
        assertEquals(bastion, jumpRemote("ssh://ops@edge.example", saved))
        assertEquals(bastion, jumpRemote("ssh://ops@EDGE.example:22", saved))
        assertNull(jumpRemote("ops@edge.example", saved))
        assertNull(jumpRemote("ssh://ops@edge.example", saved - bastion))
    }

    @Test fun theSavedSshRemotesAreOfferedUntilAHopNamesThemHoweverTheHopIsSpelledAndNeverTheLoginItself() {
        assertEquals(listOf(bastion, lab), jumpPicks(saved, emptyList(), other))
        assertEquals(listOf(lab), jumpPicks(saved, listOf("ssh://ops@edge.example"), other))
        assertEquals(listOf(bastion), jumpPicks(saved, listOf("me@lab.example:2222"), other))
        assertEquals(emptyList<Remote>(), jumpPicks(saved, listOf("ssh://ops@edge.example:22", "me@LAB.example:2222", "me@gate"), other))
        // The login being edited is not offered as its own jump host.
        assertEquals(listOf(bastion), jumpPicks(saved, emptyList(), lab.url))
        assertEquals(listOf(bastion), jumpPicks(saved, emptyList(), "ssh://me@LAB.example:2222"))
        assertEquals(emptyList<Remote>(), jumpPicks(saved, listOf("ssh://ops@edge.example"), lab.url))
    }
}
