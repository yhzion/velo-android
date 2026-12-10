package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val workstation = "https://workstation.tailnet.example"
private const val mac = "https://lab-laptop.tailnet.example"
private const val pc = "https://pc.tailnet.example"

private class FakeLink(
    val url: String,
    initiallyParked: Boolean,
    private val onConnectivityChanged: () -> Unit,
    initiallyConnected: Boolean = true,
    private val stream: (Boolean) -> Unit = {},
) : RemoteLink {
    override var connected = initiallyConnected
        private set
    var parked = initiallyParked
    var destroyed = false
    var composerInvalidations = 0
    /** The `host_id` the server at [url] reported in its `server.status`, once it did (#855). */
    override var serverId: String? = null
        private set
    init { stream(connected && !parked) }

    fun reportConnected(value: Boolean) {
        if (value == connected) return
        connected = value
        // Bootstrap can open the stream before main sees the connected snapshot.
        stream(connected && !parked)
        onConnectivityChanged()
    }

    /** The server answered `server.status` with the `host_id` [id]. */
    fun reportServer(id: String) {
        serverId = id
        onConnectivityChanged()
    }
    override fun invalidateComposer() { composerInvalidations++ }
    override fun park() { parked = true; stream(false) }
    override fun unpark() { check(connected); parked = false; stream(true) }
    override fun destroy() { destroyed = true; stream(false) }
}

private class Fixture(prefs: FakePrefs = FakePrefs(), initiallyOffline: Set<String> = emptySet()) {
    val store = HostStore(prefs).also { it.migrate() }
    val opened = mutableListOf<FakeLink>()
    private val streams = mutableSetOf<String>()
    var peakStreams = 0
        private set
    /** The reconnect token each link was opened with, as the app's connection dials with the one kept for its URL. */
    val tokens = mutableListOf<Pair<String, String?>>()
    /** The addresses whose connection was closed as the extra address of a server another remote connects (#855). */
    val closed = mutableListOf<String>()
    val remotes = RemoteConnections(store, extraClosed = { closed += it }) { url, parked, changed ->
        tokens += url to store.token(url)
        FakeLink(url, parked, changed, initiallyConnected = url !in initiallyOffline) { streaming ->
            if (streaming) streams.add(url) else streams.remove(url)
            peakStreams = maxOf(peakStreams, streams.size)
        }.also { opened += it }
    }
    fun link(url: String) = opened.last { it.url == url }
    fun streaming() = streams.toSet()
}

class RemoteConnectionsTest {

    @Test
    fun changingActiveRemoteInvalidatesTheComposerEvenWhenNeitherRemoteIsParked() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.activate(workstation)
        assertEquals(0, f.link(workstation).composerInvalidations)
        f.remotes.activate(mac)
        f.remotes.activate(workstation)
        assertEquals(1, f.link(workstation).composerInvalidations)
        assertEquals(1, f.link(mac).composerInvalidations)
        assertFalse(f.link(workstation).parked)
    }

    @Test
    fun anUpgradedInstallConnectsToItsPairedServerAsTheFirstRemote() {
        // Legacy preferences: a home with its token, no remote list.
        val prefs = FakePrefs().apply {
            edit().putString("home", workstation).putString("token:$workstation", "example-workstation-token")
                .putString("hosts", "[]").putString("hostsHash", "4f53cda1").putString("active", workstation).apply()
        }
        val f = Fixture(prefs)

        assertEquals(listOf(workstation), f.remotes.rows.map { it.url })
        assertEquals(listOf(workstation), f.opened.map { it.url })
        assertSame(f.link(workstation), f.remotes.active)
        // The connection is opened with the URL its token is stored by: no new pairing.
        assertEquals("example-workstation-token", f.store.token(f.link(workstation).url))
    }

    @Test
    fun aNewInstallHasNoRowAndNothingActive() {
        val f = Fixture()

        assertTrue(f.remotes.rows.isEmpty())
        assertNull(f.remotes.active)
        assertNull(f.remotes.activeRemote)
    }

    @Test
    fun rowsKeepTheSavedOrderWhicheverIsActive() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(pc)
        f.remotes.activate(mac)

        assertEquals(listOf("workstation", "mac", "pc"), f.remotes.rows.map { it.label })
        // And after a restart: the order saved, the row last worked in active.
        val again = RemoteConnections(f.store) { url, parked, changed -> FakeLink(url, parked, changed) }
        assertEquals(listOf(workstation, mac, pc), again.rows.map { it.url })
        assertEquals("mac", again.activeRemote?.label)
    }

    @Test
    fun addingSavesConnectsAndLeavesTheActiveRowAlone() {
        val f = Fixture()

        assertNull(f.remotes.add("workstation", workstation))
        assertSame("the first remote becomes active", f.link(workstation), f.remotes.active)
        assertNull(f.remotes.add("mac", mac))

        assertEquals(listOf(workstation, mac), f.opened.map { it.url })
        assertSame(f.link(workstation), f.remotes.active)
        assertEquals(listOf(workstation, mac), f.store.remotes().map { it.url })
    }

    @Test
    fun addingAUrlAlreadySavedReturnsItsLabelAndChangesNothing() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)

        assertEquals("workstation", f.remotes.add("again", "Workstation.Tailnet.Example/"))
        assertEquals("workstation", f.remotes.add("again", "https://Workstation.tailnet.example/llms.txt"))

        assertEquals(1, f.opened.size)
        assertEquals(listOf("workstation"), f.store.remotes().map { it.label })
    }

    @Test
    fun removingForgetsTheRemoteItsTokenAndItsSessionAndDestroysItsConnection() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.store.saveToken(workstation, "W")
        f.store.saveToken(mac, "M")
        f.store.saveLastSession(workstation, "session:w")
        f.store.saveLastSession(mac, "session:m")
        val macLink = f.link(mac)

        f.remotes.remove(f.remotes.saved.single { it.url == mac }.id)

        assertTrue(macLink.destroyed)
        assertFalse(f.link(workstation).destroyed)
        assertEquals(listOf(workstation), f.remotes.rows.map { it.url })
        assertEquals(listOf(workstation), f.store.remotes().map { it.url })
        assertNull(f.store.token(mac))
        assertNull(f.store.lastSession(mac))
        assertEquals("W", f.store.token(workstation))
        assertEquals("session:w", f.store.lastSession(workstation))
        assertNull("a remote that was not active leaves no row", f.remotes.removed)
        assertEquals(listOf(f.link(workstation)), f.remotes.all.toList())
    }

    @Test
    fun theRemovedActiveRemoteKeepsItsRowInPlaceUntilTheUserLeavesIt() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(mac)
        val gone = f.remotes.activeRemote!!
        val macLink = f.link(mac)

        f.remotes.remove(gone.id)

        // Gone from the phone and disconnected, but still the row the workspace draws.
        assertEquals(listOf(workstation, pc), f.store.remotes().map { it.url })
        assertTrue(macLink.destroyed)
        assertEquals(gone, f.remotes.removed)
        assertEquals(listOf("workstation", "mac", "pc"), f.remotes.rows.map { it.label })
        assertEquals(gone, f.remotes.activeRemote)
        assertSame(macLink, f.remotes.active)
        assertSame(macLink, f.remotes.connectionOf(gone))
        assertNull("a restart does not come back to it", f.store.activeUrl)
        // It cannot be selected again, and is not one of the live connections.
        f.remotes.activate(mac)
        assertEquals(gone, f.remotes.removed)
        assertFalse(macLink in f.remotes.all)

        f.remotes.activate(pc)

        assertNull(f.remotes.removed)
        assertEquals(listOf("workstation", "pc"), f.remotes.rows.map { it.label })
        assertSame(f.link(pc), f.remotes.active)
    }

    @Test
    fun removingTheOnlyRemoteLeavesNothingActive() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)

        f.remotes.remove(f.remotes.saved.single().id)

        // Nothing to leave to: no row is kept, and the start screen shows.
        assertNull(f.remotes.active)
        assertNull(f.remotes.removed)
        assertTrue(f.remotes.rows.isEmpty())
        assertTrue(f.opened.single().destroyed)
    }

    @Test
    fun removingTheRestAfterTheActiveOneLeavesNoRowAndNothingActive() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(mac)
        f.remotes.remove(f.remotes.activeRemote!!.id)
        assertEquals("the removed active row is kept while others are saved", "mac", f.remotes.removed?.label)

        f.remotes.remove(f.remotes.saved.single { it.url == workstation }.id)
        assertEquals(listOf("mac", "pc"), f.remotes.rows.map { it.label })
        f.remotes.remove(f.remotes.saved.single().id)

        // No remote is saved: the kept row goes too, so the start screen shows (active == null).
        assertTrue(f.remotes.saved.isEmpty())
        assertTrue(f.remotes.rows.isEmpty())
        assertNull(f.remotes.removed)
        assertNull(f.remotes.active)
        assertNull(f.remotes.activeRemote)
        assertTrue(f.opened.all { it.destroyed })
        // And a remote saved now is a normal first remote.
        assertNull(f.remotes.add("workstation", workstation))
        assertEquals(listOf("workstation"), f.remotes.rows.map { it.label })
        assertSame(f.link(workstation), f.remotes.active)
    }

    @Test
    fun theKeptRowStaysBetweenItsNeighboursWhenOneAboveItIsRemoved() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(mac)
        f.remotes.remove(f.remotes.activeRemote!!.id)
        assertEquals(listOf("workstation", "mac", "pc"), f.remotes.rows.map { it.label })

        f.remotes.remove(f.remotes.saved.single { it.url == workstation }.id)

        // Above the pc as before: a stored position would have put it below.
        assertEquals(listOf("mac", "pc"), f.remotes.rows.map { it.label })
        assertEquals("mac", f.remotes.removed?.label)
    }

    @Test
    fun savingTheRemovedActiveRemoteAgainConnectsAndShowsIt() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.activate(mac)
        val dead = f.link(mac)
        f.remotes.remove(f.remotes.activeRemote!!.id)

        assertNull("the removed row does not make its URL taken", f.remotes.add("mac again", mac))

        assertNull(f.remotes.removed)
        assertEquals(listOf("workstation", "mac again"), f.remotes.rows.map { it.label })
        val live = f.remotes.active
        assertNotNull(live)
        assertTrue(live !== dead && !live!!.destroyed)
        assertEquals(1, f.remotes.rows.count { it.url == mac })
    }

    @Test
    fun aRemovedRowNeverSharesAKeyWithAnother() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.remove(f.remotes.activeRemote!!.id)
        f.remotes.add("pc", pc)

        val ids = f.remotes.rows.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { it.isNotEmpty() })
    }

    @Test
    fun renamingARemoteKeepsItsConnectionAndItsPlace() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        val id = f.remotes.rows[0].id

        f.remotes.rename(id, "desk")

        assertEquals(listOf("desk", "mac"), f.remotes.rows.map { it.label })
        // The row the workspace draws is the renamed one, on the connection it had.
        assertEquals("desk", f.remotes.activeRemote?.label)
        assertSame(f.link(workstation), f.remotes.active)
        assertSame(f.link(workstation), f.remotes.connectionOf(f.remotes.rows[0]))
        assertEquals(2, f.opened.size)
        assertFalse(f.link(workstation).destroyed)
        // A URL already saved is reported under the new name.
        assertEquals("desk", f.remotes.add("again", workstation))
    }

    @Test
    fun changingARemotesIconKeepsItsConnectionAndItsPlace() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        val id = f.remotes.rows[0].id

        f.remotes.setIcon(id, "server")

        assertEquals(listOf("server", ""), f.remotes.rows.map { it.icon })
        assertEquals("server", f.remotes.activeRemote?.icon)
        assertSame(f.link(workstation), f.remotes.active)
        assertSame(f.link(workstation), f.remotes.connectionOf(f.remotes.rows[0]))
        assertEquals(2, f.opened.size)
        assertFalse(f.link(workstation).destroyed)
    }

    @Test
    fun theRemovedRemoteIsNotRenamed() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        val gone = f.remotes.activeRemote!!
        f.remotes.remove(gone.id)

        f.remotes.rename(gone.id, "desk")

        assertEquals("workstation", f.remotes.removed?.label)
        assertEquals(listOf("mac"), f.store.remotes().map { it.label })
    }

    @Test
    fun pastFourRemotesTheLeastRecentArePaused() {
        val f = Fixture()
        val urls = (1..6).map { "https://m$it.tailnet.example" }
        for (u in urls) f.remotes.add("", u)

        // m1 is active; m2..m4 follow in saved order; m5 and m6 are parked.
        assertEquals(setOf(urls[4], urls[5]), f.opened.filter { it.parked }.map { it.url }.toSet())
        assertEquals("adding a remote must not open even a transient fifth stream", 4, f.peakStreams)

        f.remotes.activate(urls[5])

        assertFalse(f.link(urls[5]).parked)
        assertEquals(setOf(urls[3], urls[4]), f.opened.filter { it.parked }.map { it.url }.toSet())
    }

    @Test
    fun disconnectAndReconnectReassignTheFourthSessionWithoutChangingTheActiveRow() {
        val f = Fixture()
        val (a, b, c, d, e) = (1..5).map { "https://m$it.tailnet.example" }
        for (url in listOf(a, b, c, d, e)) f.remotes.add("", url)
        f.remotes.activate(e)
        assertEquals(setOf(e, a, b, c), f.streaming())

        f.link(e).reportConnected(false)
        assertEquals(setOf(a, b, c, d), f.streaming())
        assertSame(f.link(e), f.remotes.active)

        f.link(e).reportConnected(true)
        assertEquals(setOf(e, a, b, c), f.streaming())
        assertTrue(f.link(d).parked)
        assertSame(f.link(e), f.remotes.active)
        assertEquals("the displaced row must detach before E resumes", 4, f.peakStreams)

        f.link(a).reportConnected(false)
        f.remotes.activate(d)
        f.link(a).reportConnected(true)
        assertEquals(setOf(d, e, a, b), f.streaming())
        assertTrue(f.link(c).parked)
        assertSame(f.link(d), f.remotes.active)
    }

    @Test
    fun restoredOfflineActiveRemoteLeavesFourSlotsForOtherConnectionsAsTheyArrive() {
        val urls = listOf(mac, workstation, pc, "https://four.example.net", "https://five.example.net")
        val prefs = FakePrefs()
        val original = Fixture(prefs)
        for (url in urls) original.remotes.add("", url)

        val f = Fixture(prefs, initiallyOffline = urls.toSet())
        for (url in urls.drop(1).reversed()) f.link(url).reportConnected(true)
        assertEquals(urls.drop(1).toSet(), f.streaming())
        assertSame(f.link(mac), f.remotes.active)

        f.remotes.activate(workstation)
        f.link(mac).reportConnected(true)
        assertEquals(urls.take(4).toSet(), f.streaming())
        assertSame(f.link(workstation), f.remotes.active)
        assertEquals("simultaneous dials share the same four slots", 4, f.peakStreams)
    }

    @Test
    fun selectingAParkedRemoteWhileItIsOfflineTakesEffectWhenItReconnects() {
        val f = Fixture()
        val urls = (1..5).map { "https://m$it.tailnet.example" }
        for (url in urls) f.remotes.add("", url)
        val fifth = f.link(urls.last())
        assertTrue(fifth.parked)

        fifth.reportConnected(false)
        f.remotes.activate(fifth.url)
        assertSame(fifth, f.remotes.active)
        assertEquals(urls.take(4).toSet(), f.streaming())

        fifth.reportConnected(true)
        assertEquals((urls.take(3) + fifth.url).toSet(), f.streaming())
        assertEquals(fifth.url, f.store.activeUrl)
        assertTrue(f.link(urls[3]).parked)
    }
    @Test
    fun movingARemoteKeepsItsConnectionAndTheActiveRow() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(mac)
        val links = f.opened.toList()

        f.remotes.move(f.remotes.rows[2].id, before = f.remotes.rows[0].id)

        assertEquals(listOf("pc", "workstation", "mac"), f.remotes.rows.map { it.label })
        assertEquals(listOf("pc", "workstation", "mac"), f.store.remotes().map { it.label })
        assertEquals(f.store.remotes(), f.remotes.saved)
        // No connection is made or lost, and the workspace draws the remote it drew.
        assertEquals(links, f.opened)
        assertTrue(links.none { it.destroyed })
        assertEquals("mac", f.remotes.activeRemote?.label)
        assertSame(f.link(mac), f.remotes.active)
    }

    @Test
    fun theRemovedRowStaysWhereItShowsAsTheOthersMove() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(mac)
        val gone = f.remotes.activeRemote!!
        f.remotes.remove(gone.id)
        val (w, p) = f.store.remotes()

        // pc goes above the removed row; workstation, then, below it.
        f.remotes.move(p.id, before = gone.id)
        assertEquals(listOf("workstation", "pc", "mac"), f.remotes.rows.map { it.label })
        assertEquals(listOf("workstation", "pc"), f.store.remotes().map { it.label })

        f.remotes.move(w.id, before = null)
        assertEquals(listOf("pc", "mac", "workstation"), f.remotes.rows.map { it.label })
        assertEquals(listOf("pc", "workstation"), f.store.remotes().map { it.label })

        // The removed row itself does not move.
        f.remotes.move(gone.id, before = null)
        assertEquals(listOf("pc", "mac", "workstation"), f.remotes.rows.map { it.label })
        assertEquals(gone, f.remotes.activeRemote)
    }
    @Test
    fun movingARemoteRanksItForStreamingAtOnce() {
        val f = Fixture()
        val urls = (1..6).map { "https://m$it.tailnet.example" }
        for (u in urls) f.remotes.add("", u)
        assertEquals(setOf(urls[4], urls[5]), f.opened.filter { it.parked }.map { it.url }.toSet())

        // m6 goes to the top: of the remotes never active, the saved order ranks which stream.
        f.remotes.move(f.remotes.rows[5].id, before = f.remotes.rows[0].id)

        assertEquals(setOf(urls[3], urls[4]), f.opened.filter { it.parked }.map { it.url }.toSet())
        assertEquals(4, f.streaming().size)
        // The active row stays first, and the next reconnect changes nothing more.
        assertEquals(urls[0], f.store.activeUrl)
        f.link(urls[1]).reportConnected(false)
        f.link(urls[1]).reportConnected(true)
        assertEquals(setOf(urls[3], urls[4]), f.opened.filter { it.parked }.map { it.url }.toSet())
    }

    @Test
    fun aDisconnectedRemoteGetsNoLinkAtStart() {
        val prefs = FakePrefs()
        val setup = HostStore(prefs).also { it.migrate() }
        val w = setup.saveRemote("workstation", workstation)!!
        val m = setup.saveRemote("mac", mac)!!
        setup.saveToken(mac, "M")
        setup.saveActive(mac)
        setup.setRemoteDisconnected(m.id, true)
        val f = Fixture(prefs)

        // The connected remote alone is opened, and is the one drawn; the other keeps its row and its token.
        assertEquals(listOf(workstation), f.opened.map { it.url })
        assertEquals(listOf(w, m.copy(disconnected = true)), f.remotes.rows)
        assertSame(f.link(workstation), f.remotes.active)
        assertEquals(workstation, f.store.activeUrl)
        assertNull(f.remotes.connectionOf(m.copy(disconnected = true)))
        assertEquals(listOf(f.link(workstation)), f.remotes.all.toList())
        assertEquals("M", f.store.token(mac))
    }

    @Test
    fun theOnlyRemoteDisconnectedLeavesNothingToOpenOrToDraw() {
        val prefs = FakePrefs()
        val setup = HostStore(prefs).also { it.migrate() }
        val m = setup.saveRemote("mac", mac)!!
        setup.setRemoteDisconnected(m.id, true)
        val f = Fixture(prefs)

        assertTrue(f.opened.isEmpty())
        assertEquals(listOf(m.copy(disconnected = true)), f.remotes.rows)
        assertNull(f.remotes.active)
        assertNull(f.remotes.activeRemote)
        // It cannot be selected either: there is nothing of it to draw.
        f.remotes.activate(mac)
        assertNull(f.remotes.active)
        // A remote saved now is a normal first remote.
        assertNull(f.remotes.add("workstation", workstation))
        assertEquals(1, f.opened.size)
        assertSame(f.link(workstation), f.remotes.active)
    }

    @Test
    fun disconnectClosesTheLinkAndKeepsTheRemoteItsTokenAndItsSession() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.activate(mac)
        f.store.saveToken(mac, "M")
        f.store.saveLastSession(mac, "session:m")
        val macLink = f.link(mac)

        f.remotes.disconnect(f.remotes.saved.single { it.url == mac }.id)

        assertTrue(macLink.destroyed)
        assertFalse(f.link(workstation).destroyed)
        // Its row stays where it was, flagged; its token and its session stay; nothing is opened for it.
        assertEquals(listOf("workstation", "mac"), f.remotes.rows.map { it.label })
        assertEquals(listOf(false, true), f.remotes.rows.map { it.disconnected })
        assertEquals("M", f.store.token(mac))
        assertEquals("session:m", f.store.lastSession(mac))
        assertEquals(2, f.opened.size)
        assertEquals(listOf(f.link(workstation)), f.remotes.all.toList())
        assertNull(f.remotes.connectionOf(f.remotes.rows[1]))
        // The remote worked in before it is the one drawn now.
        assertSame(f.link(workstation), f.remotes.active)
        assertEquals(workstation, f.store.activeUrl)
    }

    @Test
    fun disconnectingARemoteThatIsNotDrawnLeavesTheDrawnOneAlone() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.add("pc", pc)
        f.remotes.activate(pc)
        val macLink = f.link(mac)

        f.remotes.disconnect(f.remotes.saved.single { it.url == mac }.id)

        assertTrue(macLink.destroyed)
        assertSame(f.link(pc), f.remotes.active)
        assertEquals(pc, f.store.activeUrl)
        assertEquals(listOf("workstation", "mac", "pc"), f.remotes.rows.map { it.label })
        assertEquals(setOf(workstation, pc), f.remotes.all.map { it.url }.toSet())
    }

    @Test
    fun disconnectingTheOnlyRemoteLeavesNothingActiveAndARestartOpensNothing() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        val gone = f.remotes.saved.single()
        f.store.saveToken(workstation, "W")

        f.remotes.disconnect(gone.id)

        assertTrue(f.opened.single().destroyed)
        assertNull(f.remotes.active)
        assertNull(f.remotes.activeRemote)
        assertNull(f.store.activeUrl)
        assertEquals(listOf(gone.copy(disconnected = true)), f.remotes.rows)
        assertEquals("W", f.store.token(workstation))

        // A restart finds it still disconnected: nothing is opened for it.
        val again = RemoteConnections(f.store) { url, parked, changed -> FakeLink(url, parked, changed).also { f.opened += it } }
        assertEquals(listOf(gone.copy(disconnected = true)), again.rows)
        assertEquals("nothing was opened for it", 1, f.opened.size)
        assertNull(again.active)
    }

    @Test
    fun connectOpensItAgainWithTheTokenThatWasSaved() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.store.saveToken(mac, "M")
        val id = f.remotes.saved.single { it.url == mac }.id
        f.remotes.disconnect(id)
        val dead = f.link(mac)
        f.tokens.clear()

        f.remotes.connect(id)

        // Opened as a saved remote is: with the token kept for its URL.
        assertEquals(listOf(mac to "M"), f.tokens)
        assertEquals(3, f.opened.size)
        assertFalse(f.link(mac).destroyed)
        assertTrue(f.link(mac) !== dead)
        assertFalse(f.store.remotes().single { it.url == mac }.disconnected)
        assertEquals(listOf("workstation", "mac"), f.remotes.rows.map { it.label })
        assertSame(f.link(mac), f.remotes.connectionOf(f.remotes.rows[1]))
        assertEquals(setOf(workstation, mac), f.remotes.all.map { it.url }.toSet())
        // From its menu: the remote drawn stays the one it was.
        assertSame(f.link(workstation), f.remotes.active)
        assertEquals(workstation, f.store.activeUrl)
    }

    @Test
    fun connectFromItsRowMakesItTheRemoteDrawn() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        val id = f.remotes.saved.single { it.url == mac }.id
        f.remotes.disconnect(id)

        f.remotes.connect(id, makeActive = true)

        assertSame(f.link(mac), f.remotes.active)
        assertEquals("mac", f.remotes.activeRemote?.label)
        assertEquals(mac, f.store.activeUrl)
    }

    @Test
    fun connectDrawsItWhenNoOtherRemoteIs() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        val only = f.remotes.saved.single()
        f.remotes.disconnect(only.id)
        assertNull(f.remotes.active)

        f.remotes.connect(only.id)

        assertSame(f.link(workstation), f.remotes.active)
        assertEquals(workstation, f.store.activeUrl)
    }

    @Test
    fun anUnknownRemoteOrOneAlreadyConnectedOrDisconnectedChangesNothing() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        val macId = f.remotes.saved.single { it.url == mac }.id
        f.tokens.clear()

        f.remotes.connect(macId, makeActive = true)
        f.remotes.connect("remote:gone", makeActive = true)
        f.remotes.disconnect("remote:gone")

        assertTrue(f.tokens.isEmpty())
        assertEquals(2, f.opened.size)
        assertTrue(f.opened.none { it.destroyed })
        assertEquals(listOf(false, false), f.remotes.saved.map { it.disconnected })
        f.remotes.disconnect(macId)
        val again = f.link(mac)
        f.remotes.disconnect(macId)

        assertTrue(again.destroyed)
        assertEquals(2, f.opened.size)
        assertEquals(listOf(false, true), f.remotes.saved.map { it.disconnected })
    }

    @Test
    fun theStreamingSlotsGoToConnectedRemotesOnly() {
        val f = Fixture()
        val (a, b, c, d, e) = (1..5).map { "https://m$it.tailnet.example" }
        for (url in listOf(a, b, c, d, e)) f.remotes.add("", url)
        f.remotes.activate(e)
        assertEquals(setOf(e, a, b, c), f.streaming())
        assertTrue(f.link(d).parked)

        // b is disconnected: its stream is not held for it, and d, parked, takes its place.
        f.remotes.disconnect(f.remotes.saved.single { it.url == b }.id)
        assertEquals(setOf(e, a, c, d), f.streaming())
        assertFalse(f.link(d).parked)
        assertSame(f.link(e), f.remotes.active)

        // The remote drawn goes too: the one worked in before it is drawn, and neither is streamed to.
        f.remotes.disconnect(f.remotes.saved.single { it.url == e }.id)
        assertSame(f.link(a), f.remotes.active)
        assertEquals(setOf(a, c, d), f.streaming())
        assertEquals(setOf(a, c, d), f.remotes.all.map { it.url }.toSet())
        assertEquals(setOf(b, e), f.remotes.saved.filter { it.disconnected }.map { it.url }.toSet())
        // Connected again from its row, e is drawn at once: four remotes are connected, and all four stream.
        f.remotes.connect(f.remotes.saved.single { it.url == e }.id, makeActive = true)
        assertEquals(setOf(e, a, c, d), f.streaming())
        assertSame(f.link(e), f.remotes.active)
        assertEquals(listOf(false, true, false, false, false), f.remotes.saved.map { it.disconnected })
    }

    @Test
    fun removingTheDrawnRemoteThenDisconnectingTheLastOtherLeavesNothingToDraw() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.activate(workstation)
        f.remotes.remove(f.remotes.saved.single { it.url == workstation }.id)
        assertEquals("the removed row is kept while another remote is connected", "workstation", f.remotes.removed?.label)
        val macLink = f.link(mac)

        f.remotes.disconnect(f.remotes.saved.single().id)

        // No remote is connected: the removed row goes too, and the saved remote stays, offered disconnected.
        assertTrue(macLink.destroyed)
        assertNull(f.remotes.active)
        assertNull(f.remotes.activeRemote)
        assertNull(f.remotes.removed)
        assertNull(f.store.activeUrl)
        assertEquals(listOf(mac), f.remotes.rows.map { it.url })
        assertTrue(f.remotes.rows.single().disconnected)
    }

    @Test
    fun disconnectingARemoteThenRemovingTheDrawnOneLeavesNothingToDraw() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.activate(workstation)
        f.remotes.disconnect(f.remotes.saved.single { it.url == mac }.id)
        assertEquals("the drawn remote stays", "workstation", f.remotes.activeRemote?.label)

        f.remotes.remove(f.remotes.saved.single { it.url == workstation }.id)

        assertNull(f.remotes.active)
        assertNull(f.remotes.activeRemote)
        assertNull(f.remotes.removed)
        assertNull(f.store.activeUrl)
        assertEquals(listOf(mac), f.remotes.rows.map { it.url })
        assertTrue(f.remotes.rows.single().disconnected)
    }

    // Two saved addresses of one server (#855): the server says which machine it runs as, and Velo connects once.

    /** `workstation` then `mac` saved; `mac` spoke first, and both reached the server that says it is `host-1`. */
    private fun learned(prefs: FakePrefs = FakePrefs()): Fixture {
        val f = Fixture(prefs)
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.link(mac).reportServer("host-1")
        f.link(workstation).reportServer("host-1")
        assertEquals(listOf("host-1", "host-1"), f.store.remotes().map { it.hostId })
        return f
    }

    private fun saved(f: Fixture, url: String) = f.remotes.saved.single { it.url == url }

    @Test
    fun twoAddressesOfOneServerKeepOneConnectionAndTheExtraRemoteIsTheSameServerAsTheOther() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        val extra = f.link(mac)
        assertEquals(2, f.remotes.all.size)

        extra.reportServer("host-1")
        f.link(workstation).reportServer("host-1")

        // The first saved remote is the one connected, though the other spoke first.
        assertEquals(listOf(f.link(workstation)), f.remotes.all.toList())
        assertTrue(extra.destroyed)
        assertEquals("host-1", saved(f, workstation).hostId)
        assertEquals("host-1", saved(f, mac).hostId)
        assertEquals(saved(f, workstation), f.remotes.sameServerAs(saved(f, mac)))
        assertNull(f.remotes.sameServerAs(saved(f, workstation)))
        // The extra remote has no connection of its own; the one that reaches its server is the other remote's.
        assertNull(f.remotes.ownConnection(saved(f, mac)))
        assertSame(f.link(workstation), f.remotes.connectionOf(saved(f, mac)))
        assertEquals(listOf(mac), f.closed.toList())
        assertEquals(listOf("workstation", "mac"), f.remotes.rows.map { it.label })
    }

    @Test
    fun twoServersKeepTwoConnectionsAndNoRemoteIsTheSameServerAsAnother() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)

        f.link(mac).reportServer("host-1")
        f.link(workstation).reportServer("host-2")

        assertEquals(2, f.remotes.all.size)
        assertFalse(f.link(mac).destroyed)
        assertFalse(f.link(workstation).destroyed)
        assertNull(f.remotes.sameServerAs(saved(f, workstation)))
        assertNull(f.remotes.sameServerAs(saved(f, mac)))
        assertSame(f.link(mac), f.remotes.connectionOf(saved(f, mac)))
        assertEquals(emptyList<String>(), f.closed.toList())
    }

    @Test
    fun anAddressWhoseServerThePhoneRemembersIsNotDialedAtTheNextStart() {
        val prefs = FakePrefs()
        learned(prefs)
        val next = Fixture(prefs)

        assertEquals(listOf(workstation), next.opened.map { it.url })
        assertEquals(saved(next, workstation), next.remotes.sameServerAs(saved(next, mac)))
        assertSame(next.link(workstation), next.remotes.connectionOf(saved(next, mac)))
        assertEquals(saved(next, workstation), next.remotes.activeRemote)
    }

    @Test
    fun anAddressTypedWithItsPortIsOneLocatorAndTheServerOfThePortlessAddressOnceItSaysSo() {
        val f = Fixture()
        assertNull(f.remotes.add("", "https://WORKSTATION.tailnet.example:443/"))
        // However it is spelled, the same locator is the remote saved already (#632).
        assertEquals("workstation", f.remotes.add("", " HTTPS://Workstation.tailnet.example:443/llms.txt?x=1#y "))
        assertEquals(1, f.opened.size)
        // The address without its port is another locator: the core tries it on more than one.
        assertNull(f.remotes.add("", "https://workstation.tailnet.example"))
        assertEquals(2, f.opened.size)

        f.link("https://workstation.tailnet.example:443").reportServer("host-1")
        f.link("https://workstation.tailnet.example").reportServer("host-1")

        assertEquals(1, f.remotes.all.size)
        val typed = saved(f, "https://workstation.tailnet.example:443")
        assertEquals(typed, f.remotes.sameServerAs(saved(f, "https://workstation.tailnet.example")))
    }

    @Test
    fun disconnectingTheDrawnRemoteLetsTheOtherAddressOfItsServerTakeOver() {
        val f = learned()
        f.remotes.add("pc", pc)
        f.link(pc).reportServer("host-2")
        val kept = saved(f, workstation)
        val extra = saved(f, mac)
        f.remotes.activate(pc)
        f.remotes.activate(workstation)

        f.remotes.disconnect(kept.id)

        // The other address is connected now, and is the one drawn: not the remote worked in before this one.
        assertFalse(f.link(mac).destroyed)
        assertEquals(extra, f.remotes.activeRemote)
        assertSame(f.link(mac), f.remotes.active)
        assertNull(f.remotes.sameServerAs(extra))
        assertNull(f.remotes.connectionOf(kept))
        assertEquals(listOf(true, false, false), f.remotes.rows.map { it.disconnected })
    }

    @Test
    fun removingTheRemoteThatConnectsAServerConnectsItsOtherAddress() {
        val f = learned()
        val kept = saved(f, workstation)
        val extra = saved(f, mac)

        f.remotes.remove(kept.id)

        assertFalse(f.link(mac).destroyed)
        assertEquals(listOf(f.link(mac)), f.remotes.all.toList())
        assertNull(f.remotes.sameServerAs(extra))
        assertSame(f.link(mac), f.remotes.connectionOf(extra))
        // As for any remote removed while it is drawn: its row stays until the user leaves it.
        assertEquals(kept, f.remotes.removed)
        assertEquals(listOf(kept, extra), f.remotes.rows)
    }

    @Test
    fun disconnectingAnExtraAddressPointsSavedActiveAtTheRemoteThatConnectsItsServer() {
        val prefs = FakePrefs()
        val f = learned(prefs)
        val kept = saved(f, workstation)
        val extra = saved(f, mac)
        f.remotes.activate(extra.url)
        assertEquals(extra.url, f.store.activeUrl)

        f.remotes.disconnect(extra.id)

        assertEquals(kept.url, f.store.activeUrl)
        assertSame(f.link(kept.url), f.remotes.active)
    }

    @Test
    fun removingAnExtraAddressPointsSavedActiveAtTheRemoteThatConnectsItsServer() {
        val prefs = FakePrefs()
        val f = learned(prefs)
        val kept = saved(f, workstation)
        val extra = saved(f, mac)
        f.remotes.activate(extra.url)
        assertEquals(extra.url, f.store.activeUrl)

        f.remotes.remove(extra.id)

        assertEquals(kept.url, f.store.activeUrl)
        assertSame(f.link(kept.url), f.remotes.active)
    }

    @Test
    fun aDisconnectedRemoteHasNoConnectionThoughItReachedTheServerAnotherRemoteConnects() {
        val f = learned()
        val extra = saved(f, mac)

        f.remotes.disconnect(extra.id)

        assertNull(f.remotes.sameServerAs(extra))
        assertNull(f.remotes.connectionOf(extra))
        assertEquals(listOf(f.link(workstation)), f.remotes.all.toList())
        assertEquals(2, f.opened.size)
    }

    @Test
    fun connectingADisconnectedRemoteAsksItsAddressAgain() {
        val f = learned()
        val extra = saved(f, mac)
        f.remotes.disconnect(extra.id)

        f.remotes.connect(extra.id, makeActive = true)

        assertEquals(3, f.opened.size)
        assertEquals("", saved(f, mac).hostId)
        assertSame(f.link(mac), f.remotes.active)
        // Its address leads to the server the other remote connects: its connection gives way to that one's.
        f.link(mac).reportServer("host-1")
        assertTrue(f.link(mac).destroyed)
        assertEquals("host-1", saved(f, mac).hostId)
        assertEquals(saved(f, workstation), f.remotes.sameServerAs(saved(f, mac)))
        assertSame(f.link(workstation), f.remotes.active)
    }

    @Test
    fun anExtraAddressThatWasDrawnHandsTheWorkspaceToTheRemoteThatConnectsItsServer() {
        val f = Fixture()
        f.remotes.add("workstation", workstation)
        f.remotes.add("mac", mac)
        f.remotes.activate(mac)

        f.link(mac).reportServer("host-1")
        f.link(workstation).reportServer("host-1")

        assertTrue(f.link(mac).destroyed)
        assertSame(f.link(workstation), f.remotes.active)
        assertEquals(saved(f, workstation), f.remotes.activeRemote)
    }

    @Test
    fun anExtraSshAddressClosesTheLoginThePhoneKeepsForIt() {
        val f = Fixture()
        val login = "ssh://alice@studio.example:2222"
        f.remotes.add("workstation", workstation)
        f.remotes.add("studio", login)

        f.link(login).reportServer("host-1")
        f.link(workstation).reportServer("host-1")

        assertEquals(listOf(login), f.closed.toList())
        assertTrue(f.link(login).destroyed)
    }
}
