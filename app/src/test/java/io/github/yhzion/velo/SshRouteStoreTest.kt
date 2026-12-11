package io.github.yhzion.velo

import io.github.yhzion.velo.core.ProxyScheme
import io.github.yhzion.velo.core.SshProxy
import io.github.yhzion.velo.core.SshRoute
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val lab = "ssh://me@lab.example"

/** What the Advanced rows keep for an ssh login (#886): its jump hosts and its proxy, kept on the phone by the login. */
class SshRouteStoreTest {

    /** Every value the preferences hold, as one text. */
    private fun text(prefs: FakePrefs) = prefs.all.entries.joinToString("\n") { (k, v) -> "$k=$v" }

    @Test fun aRouteIsKeptByItsLoginWithItsJumpsInOrderAndItsProxyAndReadBackAtTheNextLaunch() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        assertTrue(store.saveSshRoute(lab, SshRouteDraft(jumps = listOf("ssh://ops@edge.example", "me@gate", "me@hop:2222"),
            scheme = ProxyScheme.Socks5, host = "proxy.example", port = "1080", username = "alice")))

        val route = HostStore(prefs).sshRoute(lab)!!
        assertEquals(listOf("ssh://ops@edge.example", "me@gate", "me@hop:2222"), route.jumps)
        assertEquals(SshProxy(ProxyScheme.Socks5, "proxy.example", 1080, "alice"), route.proxy)
        // Kept by the login in its canonical form, as the pool's own records name it.
        assertTrue(text(prefs), prefs.contains("sshRoute:$lab"))
        assertTrue(text(prefs), text(prefs).contains("\"scheme\":\"socks5\""))

        // Another login keeps its own, and leaves this one as it is.
        assertTrue(store.saveSshRoute("ssh://me@lab.example:2222", SshRouteDraft(jumps = listOf("me@gate"))))
        assertEquals(SshRoute(jumps = listOf("me@gate")), HostStore(prefs).sshRoute("ssh://me@lab.example:2222"))
        assertEquals(route, HostStore(prefs).sshRoute(lab))
    }

    @Test fun theRecordIsReadAsThePoolTakesIt() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        assertNull(store.sshRouteJson(lab))
        store.saveSshRoute(lab, SshRouteDraft(jumps = listOf("ssh://ops@edge.example", "me@gate")))
        // The text it is kept in is the pool's own record (#887), and what [HostStore.sshRoute] reads.
        assertEquals(prefs.all["sshRoute:$lab"], store.sshRouteJson(lab))
        assertEquals("""{"jumps":["ssh://ops@edge.example","me@gate"]}""", store.sshRouteJson(lab))
        assertEquals(SshRoute(jumps = listOf("ssh://ops@edge.example", "me@gate")), store.sshRoute(lab))
        assertEquals(store.sshRouteJson(lab), HostStore(prefs).sshRouteJson(" SSH://me@LAB.example "))
        assertNull(store.sshRouteJson("https://lab.example"))
        // Gone with the route: nothing is kept for the pool either.
        store.saveSshRoute(lab, SshRouteDraft())
        assertNull(store.sshRouteJson(lab))
    }

    @Test fun aLoginNothingIsKeptForAndAnAddressThatIsNoSshLoginReadAsNone() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        assertNull(store.sshRoute(lab))
        assertNull(store.sshRoute("ssh://me@"))
        assertNull(store.sshRoute("https://lab.example"))
        assertNull(store.sshRoute("/tmp/rex.sock"))
        // Nothing is kept for any other address.
        assertFalse(store.saveSshRoute("https://lab.example", SshRouteDraft(jumps = listOf("me@gate"))))
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun clearingARouteForgetsItAndForgettingOneThatHasNoneChangesNothing() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        assertTrue(store.saveSshRoute(lab, SshRouteDraft()))
        assertTrue(prefs.all.isEmpty())
        store.saveSshRoute(lab, SshRouteDraft(jumps = listOf("me@gate"), scheme = ProxyScheme.Http, host = "proxy", port = "3128"))
        assertTrue(store.saveSshRoute(lab, SshRouteDraft()))
        assertNull(HostStore(prefs).sshRoute(lab))
        assertFalse(prefs.all.keys.any { it.startsWith("sshRoute:") })
        val before = prefs.all
        assertTrue(store.saveSshRoute(lab, SshRouteDraft()))
        assertEquals(before, prefs.all)
    }

    @Test fun twoSpellingsOfOneAddressAreOneRecord() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val typed = " SSH://Me@Lab.Example:22 "
        assertTrue(store.saveSshRoute(typed, SshRouteDraft(jumps = listOf("me@gate"))))
        assertEquals(SshRoute(jumps = listOf("me@gate")), store.sshRoute("ssh://Me@lab.example"))
        assertEquals(SshRoute(jumps = listOf("me@gate")), store.sshRoute("ssh://Me@LAB.example:22"))
        // Saving under another spelling is the same record, not a second one.
        assertTrue(store.saveSshRoute("ssh://Me@lab.example", SshRouteDraft(jumps = listOf("me@hop"))))
        assertEquals(SshRoute(jumps = listOf("me@hop")), store.sshRoute(typed))
        assertEquals(setOf("sshRoute:ssh://Me@lab.example"), prefs.all.keys)
        // Another user (users are case-sensitive) or port is another login.
        assertNull(store.sshRoute("ssh://root@lab.example"))
        assertNull(store.sshRoute("ssh://me@lab.example"))
        assertNull(store.sshRoute("ssh://Me@lab.example:2222"))
    }

    @Test fun aProxyPasswordIsNeverKeptInThePreferences() {
        val prefs = FakePrefs()
        assertTrue(HostStore(prefs).saveSshRoute(lab,
            SshRouteDraft(scheme = ProxyScheme.Http, host = "proxy.example", port = "3128", username = "alice", password = "hunter2")))
        val text = text(prefs)
        assertTrue(text, text.contains("\"username\":\"alice\""))
        assertFalse(text, text.contains("hunter2"))
        assertFalse(text, text.contains("password"))
        assertEquals(SshProxy(ProxyScheme.Http, "proxy.example", 3128, "alice"), HostStore(prefs).sshRoute(lab)!!.proxy)
    }

    @Test fun aHopOrAProxyFieldTheLocatorRulesRefuseIsNotKept() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val kept = SshRouteDraft(jumps = listOf("me@gate"))
        assertTrue(store.saveSshRoute(lab, kept))
        val before = prefs.all
        // Each proxy draft with its port as a number comes before the one without, so that a store which kept a refused proxy would
        // fail an assertion and not crash on reading a blank port.
        val refused = listOf(
            // A proxy host with one colon is an address with its port, which is no host: it is not kept with the port doubled.
            SshRouteDraft(scheme = ProxyScheme.Http, host = "10.0.0.1:3128", port = "3128"),
            SshRouteDraft(scheme = ProxyScheme.Http, host = "cafe:8080", port = "8080"),
            SshRouteDraft(jumps = listOf("-oProxyCommand=x@edge")),
            SshRouteDraft(jumps = listOf("me:pw@edge")),
            SshRouteDraft(scheme = ProxyScheme.Socks5, host = "-proxy", port = "1080"),
            SshRouteDraft(scheme = ProxyScheme.Http, host = "proxy", port = "99999", username = "alice"),
            SshRouteDraft(scheme = ProxyScheme.Http, host = "proxy", port = "1080", username = "-alice"),
            SshRouteDraft(scheme = ProxyScheme.Socks5),
        )
        for (draft in refused) {
            assertFalse(draft.toString(), store.saveSshRoute(lab, draft))
            assertEquals(draft.toString(), before, prefs.all)
        }
        assertEquals(kept.route(), HostStore(prefs).sshRoute(lab))
        // A hop that is the login itself is no route to it, however it is spelled.
        assertFalse(store.saveSshRoute("ssh://me@gate", SshRouteDraft(jumps = listOf("me@Gate:22"))))
        assertTrue(text(prefs), prefs.all.keys.none { it.startsWith("sshRoute:ssh://me@gate") })
    }

    @Test fun theRouteIsTheLoginsThroughARenameAndAJumpHostsRemovalAndGoesWithItsOwnRemotesRemoval() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val edge = store.saveRemote("edge", "ssh://ops@edge.example")!!
        val labRemote = store.saveRemote("lab", lab)!!
        val draft = SshRouteDraft(jumps = listOf(edge.url, "me@gate"), scheme = ProxyScheme.Socks5, host = "proxy.example", port = "1080")
        assertTrue(store.saveSshRoute(lab, draft))

        // The jump host's remote renamed: the hop is its login, not its name.
        store.renameRemote(edge.id, "the edge")
        assertEquals(draft.route(), store.sshRoute(lab))
        // The jump host's remote removed: the chain still names its login.
        store.removeRemote(edge.id)
        assertEquals(draft.route(), store.sshRoute(lab))
        // The remote the route was typed for renamed: the record is the login's, and is read by any spelling of it.
        store.renameRemote(labRemote.id, "the lab")
        assertEquals(draft.route(), store.sshRoute("ssh://me@lab.example:22"))

        // Removed, it goes with the remote, as the host key trusted for its login does: nothing of it is left on the phone.
        store.removeRemote(labRemote.id)
        assertNull(HostStore(prefs).sshRoute(lab))
        assertFalse(prefs.all.keys.any { it.startsWith("sshRoute:") })
        // The login saved again finds nothing stale, so the blank draft of an Add Remote… that touched no row clears nothing.
        assertNotNull(store.saveRemote("lab", lab))
        assertTrue(store.saveSshRoute(lab, SshRouteDraft()))
        assertNull(store.sshRoute(lab))
    }

    @Test fun removingARemoteThatIsNoSshLoginLeavesEveryRoute() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val web = store.saveRemote("web", "https://web.example")!!
        assertTrue(store.saveSshRoute(lab, SshRouteDraft(jumps = listOf("me@gate"))))
        val kept = prefs.all["sshRoute:$lab"]

        store.removeRemote(web.id)

        assertNull(store.sshRoute("https://web.example"))
        assertEquals(SshRoute(jumps = listOf("me@gate")), store.sshRoute(lab))
        assertEquals(kept, prefs.all["sshRoute:$lab"])
    }
}
