package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val bastion = Remote("remote:b", "bastion", "ssh://ops@edge.example")
private val lab = Remote("remote:l", "lab", "ssh://me@lab.example:2222")
private val web = Remote("remote:w", "web", "https://web.example")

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

    @Test fun aRefusedHopSaysWhyInItsOwnWords() {
        fun sentence(raw: String) = jumpSentence(checkJump(raw))
        assertNull(sentence(""))
        assertNull(sentence("me@edge"))
        assertEquals("Remove the password from the jump host.", sentence("me:pw@edge"))
        assertEquals("Check the format of the jump host: user@host, or user@host:2222 with its port.", sentence("-oProxyCommand=x@edge"))
        assertEquals("Enter the hostname or IP address of the jump host.", sentence("me@"))
        assertEquals("Missing SSH username in ssh://edge. For example: ssh://user@edge.", sentence("edge"))
        assertEquals("A jump host has no spaces in it.", sentence("me@ed ge"))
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
    }

    @Test fun anAddedHopThatIsNoLoginIsNotSaved() {
        for (refused in listOf("-oProxyCommand=x@edge", "me:pw@edge", "edge", "me@edge/path", "")) {
            assertNull(refused, SshRouteDraft(jumps = listOf("me@gate", refused)).route())
        }
    }

    @Test fun aProxyNeedsASoundHostAPortAndASoundUsernameOnceOneIsChosen() {
        // None chosen: the fields are not judged.
        assertNull(SshRouteDraft(host = "not judged", port = "x", username = "-not judged").problem())
        val chosen = SshRouteDraft(scheme = ProxyScheme.Socks5)
        assertEquals(SshRouteProblem(proxy = PROXY_ADDRESS_ERROR), chosen.problem())
        assertNull(chosen.copy(host = " proxy.example ", port = " 1080 ").problem())
        // A host or a port the locator rules refuse for an address is refused here.
        for ((host, port) in listOf("-proxy" to "1080", "user:pw@proxy" to "1080", "proxy/path" to "1080", "proxy" to "", "proxy" to "0",
            "proxy" to "65536", "proxy" to "x", "" to "1080", "::1" to "1080")) {
            assertEquals("$host:$port", SshRouteProblem(proxy = PROXY_ADDRESS_ERROR), chosen.copy(host = host, port = port).problem())
        }
        assertNull(chosen.copy(host = "[::1]", port = "1080").problem())
        assertNull(chosen.copy(host = "127.0.0.1", port = "1").problem())
        // Each field is judged alone.
        assertEquals(SshRouteProblem(proxy = PROXY_ADDRESS_ERROR, username = PROXY_USERNAME_ERROR), chosen.copy(host = "-proxy", port = "1080", username = "-alice").problem())
        assertEquals(SshRouteProblem(username = PROXY_USERNAME_ERROR), chosen.copy(host = "proxy", port = "1080", username = "-alice").problem())
        assertEquals(SshRouteProblem(username = PROXY_USERNAME_ERROR), chosen.copy(host = "proxy", port = "1080", username = "alice:pw").problem())
        assertNull(chosen.copy(host = "proxy", port = "1080", username = "alice.b-1_2").problem())
        assertNull(chosen.copy(host = "proxy", port = "1080", username = " ").problem())
    }

    @Test fun aRefusedProxyFieldKeepsTheDraftFromBeingSavedAndASoundOneIsSavedTrimmed() {
        val chosen = SshRouteDraft(jumps = listOf("me@gate"), scheme = ProxyScheme.Http)
        assertNull(chosen.route())
        assertNull(chosen.copy(host = "proxy", username = "-alice").route())
        assertEquals(SshRoute(listOf("me@gate"), SshProxy(ProxyScheme.Http, "proxy", 8080, "")), chosen.copy(host = " proxy ", port = " 8080 ", username = " ").route())
        assertEquals(SshRoute(proxy = SshProxy(ProxyScheme.Socks5, "proxy", 1080)), SshRouteDraft(scheme = ProxyScheme.Socks5, host = "proxy", port = "1080").route())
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

    @Test fun theSavedSshRemotesAreOfferedUntilAHopNamesThemHoweverTheHopIsSpelled() {
        assertEquals(listOf(bastion, lab), jumpPicks(saved, emptyList()))
        assertEquals(listOf(lab), jumpPicks(saved, listOf("ssh://ops@edge.example")))
        assertEquals(listOf(bastion), jumpPicks(saved, listOf("me@lab.example:2222")))
        assertEquals(emptyList<Remote>(), jumpPicks(saved, listOf("ssh://ops@edge.example:22", "me@LAB.example:2222", "me@gate")))
    }
}
