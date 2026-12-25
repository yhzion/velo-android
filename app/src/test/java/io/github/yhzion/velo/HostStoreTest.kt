package io.github.yhzion.velo

import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.usableUrl
import io.github.yhzion.velo.ui.FailureNotice
import io.github.yhzion.velo.ui.failureNotice
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val workstation = "https://workstation.tailnet.example"
private const val mac = "https://lab-laptop.tailnet.example"

class HostStoreTest {

    /** Legacy preferences: a home, its host list and two per-host tokens. */
    private fun homePrefs() = FakePrefs().apply {
        edit().putString("home", workstation)
            .putString("token:$workstation", "example-workstation-token")
            .putString("session:$workstation", "session:00000000-0000-7000-8000-000000000001")
            .putString("token:$mac", "example-laptop-token")
            .putString("hosts", "[]")
            .putString("hostsHash", "4f53cda1")
            .putString("active", workstation)
            .apply()
    }

    @Test
    fun theHomeBecomesTheFirstRemoteWithItsToken() {
        val prefs = homePrefs()
        val store = HostStore(prefs)

        store.migrate()

        val remotes = store.remotes()
        assertEquals(1, remotes.size)
        assertEquals(workstation, remotes[0].url)
        assertEquals("workstation", remotes[0].label)
        assertEquals("example-workstation-token", store.token(workstation))
        assertEquals("session:00000000-0000-7000-8000-000000000001", store.lastSession(workstation))
        assertEquals(workstation, store.activeUrl)
        for (k in listOf("home", "hosts", "hostsHash")) assertFalse(k, prefs.contains(k))
        val after = prefs.all

        store.migrate()

        assertEquals(after, prefs.all)
    }

    @Test
    fun theFirstPairingOfOlderVersionsBecomesTheFirstRemote() {
        val prefs = FakePrefs()
        prefs.edit().putString("url", "https://WORKSTATION.tailnet.example:443/").putString("token", "T").apply()
        val store = HostStore(prefs)

        store.migrate()

        assertEquals(listOf(workstation), store.remotes().map { it.url })
        assertEquals("T", store.token(workstation))
        assertFalse(prefs.contains("url"))
        assertFalse(prefs.contains("token"))
        val after = prefs.all

        store.migrate()

        assertEquals(after, prefs.all)
    }

    @Test
    fun aNewInstallMigratesToAnEmptyList() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)

        store.migrate()
        store.migrate()

        assertEquals(emptyList<Remote>(), store.remotes())
    }

    @Test
    fun migrationDoesNotComeBackAfterTheRemoteIsRemoved() {
        val store = HostStore(homePrefs())
        store.migrate()

        store.removeRemote(store.remotes().single().id)
        store.migrate()

        assertEquals(emptyList<Remote>(), store.remotes())
    }

    @Test
    fun theOneSwitchOfAnOlderVersionTurnsOnTheRemotesSavedThenAndIsGone() {
        // #546 had one switch for every saved remote; #557 keeps what it allowed, per remote.
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        prefs.edit().putBoolean("remoteControl", true).apply()

        store.migrate()

        assertTrue(store.openLinks(w.id))
        assertTrue(store.openLinks(m.id))
        assertFalse(prefs.contains("remoteControl"))
        // And it is what a restarted app reads.
        val again = HostStore(prefs)
        assertTrue(again.openLinks(w.id))
        assertTrue(again.openLinks(m.id))
        // A remote saved after the update is off, and the migration does not come back.
        val p = again.saveRemote("pc", "https://pc.tailnet.example")!!
        assertFalse(again.openLinks(p.id))
        again.migrate()
        assertFalse(prefs.contains("remoteControl"))
    }

    @Test
    fun theOneSwitchOfAnOlderVersionOffLeavesEveryRemoteOff() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        prefs.edit().putBoolean("remoteControl", false).apply()

        store.migrate()

        assertFalse(store.openLinks(w.id))
        assertFalse(prefs.contains("remoteControl"))
    }

    @Test
    fun anAllowedRemoteThatIsRemovedStaysGoneAndANewRemoteIsOff() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        prefs.edit().putBoolean("remoteControl", true).apply()
        store.migrate()
        store.saveOpenLinks(m.id, false)

        store.removeRemote(w.id)

        assertFalse(prefs.contains("openLinks:" + w.id))
        assertFalse(store.openLinks(m.id))
        // An unknown remote changes nothing.
        store.saveOpenLinks("remote:gone", true)
        assertFalse(store.openLinks("remote:gone"))
    }

    @Test
    fun saveRefusesAUrlAlreadySavedHoweverItIsSpelled() {
        val store = HostStore(FakePrefs())
        val first = store.saveRemote("workstation", workstation)

        assertNotNull(first)
        assertNull(store.saveRemote("again", "Workstation.Tailnet.Example/"))
        assertEquals(listOf(first), store.remotes())
    }

    @Test
    fun anAddressTypedWithItsPortIsSavedWithItAndReopenedAsItWasTyped() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)

        val typed = store.saveRemote("workstation", "https://WORKSTATION.tailnet.example:443/")!!

        // 443 typed stays written, so the core dials that port alone (#632): the address without a port is another remote.
        assertEquals("https://workstation.tailnet.example:443", typed.url)
        val reopened = HostStore(prefs).remotes()
        assertEquals(listOf("https://workstation.tailnet.example:443"), reopened.map { it.url })
        assertEquals(typed.url, usableUrl(reopened.single().url))
        assertNull(remoteWithUrl(reopened, workstation))
    }

    @Test
    fun tokensAreKeptByTheAddressThatIssuedThem() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val on7297 = "$workstation:7297"
        store.saveToken(workstation, workstation, "synthetic-443")
        store.saveToken(workstation, on7297, "synthetic-7297")

        assertEquals("synthetic-443", store.token(workstation))
        assertEquals("synthetic-7297", store.token(workstation, on7297))
        assertNull(store.token(workstation, "$workstation:8443"))
        // What the core is given at a dial: each token under the address that issued it, the same after a restart.
        val tokens = Json.parseToJsonElement(store.tokens(workstation)!!).jsonObject
        assertEquals(mapOf(workstation to JsonPrimitive("synthetic-443"), on7297 to JsonPrimitive("synthetic-7297")), tokens)
        assertEquals(tokens, Json.parseToJsonElement(HostStore(prefs).tokens(workstation)!!).jsonObject)
        assertNull(store.tokens(mac))
    }

    @Test
    fun aTokenOfAnEarlierVersionIsTheOneOfTheRemoteSAddressTheOnlyOneThen() {
        // Before #632 a remote kept one token, for the one address an https address without a port had: 443.
        val prefs = FakePrefs().apply { edit().putString("token:$workstation", "synthetic-earlier").apply() }
        val store = HostStore(prefs)

        assertEquals("synthetic-earlier", store.token(workstation))
        // The core is given it under that address alone, never under another port of the remote.
        assertEquals(
            mapOf(workstation to JsonPrimitive("synthetic-earlier")),
            Json.parseToJsonElement(store.tokens(workstation)!!).jsonObject,
        )
        // A token another address issues is filed beside it, and that address keeps its own.
        store.saveToken(workstation, "$workstation:7297", "synthetic-7297")
        assertEquals("synthetic-earlier", store.token(workstation))
        assertEquals("synthetic-7297", store.token(workstation, "$workstation:7297"))
    }

    @Test
    fun removingARemoteForgetsTheTokenOfEachOfItsAddresses() {
        val store = HostStore(FakePrefs())
        val w = store.saveRemote("workstation", workstation)!!
        store.saveToken(workstation, workstation, "synthetic-443")
        store.saveToken(workstation, "$workstation:7297", "synthetic-7297")

        store.removeRemote(w.id)

        assertNull(store.token(workstation))
        assertNull(store.token(workstation, "$workstation:7297"))
        assertNull(store.tokens(workstation))
    }

    @Test
    fun saveKeepsTheOrderAndTheUsableSpelling() {
        val store = HostStore(FakePrefs())
        store.saveRemote("workstation", workstation)
        val m = store.saveRemote("  ", "Lab-Laptop.tailnet.example")!!

        assertEquals(listOf(workstation, mac), store.remotes().map { it.url })
        assertEquals("lab-laptop", m.label)
    }

    @Test
    fun removeDeletesOnlyThatRemote() {
        val store = HostStore(FakePrefs())
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        store.saveToken(workstation, "W")
        store.saveToken(mac, "M")
        store.saveLastSession(mac, "session:m")

        store.removeRemote(m.id)

        assertEquals(listOf(w), store.remotes())
        assertEquals("W", store.token(workstation))
        assertNull(store.token(mac))
        assertNull(store.lastSession(mac))
        assertTrue(store.remotes().none { it.id == m.id })
    }

    @Test
    fun renamingChangesOnlyThatRemotesLabel() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        store.saveToken(mac, "M")
        store.saveLastSession(mac, "session:m")

        store.renameRemote(m.id, "  laptop ")

        // Its place, its id, its URL and what is stored by the URL all stay.
        assertEquals(listOf(w, m.copy(label = "laptop")), store.remotes())
        assertEquals("M", store.token(mac))
        assertEquals("session:m", store.lastSession(mac))
        // And it is what a restarted app reads.
        assertEquals("laptop", HostStore(prefs).remotes()[1].label)
    }

    @Test
    fun aBlankNameOrAnUnknownRemoteRenamesNothing() {
        val store = HostStore(FakePrefs())
        val w = store.saveRemote("workstation", workstation)!!

        store.renameRemote(w.id, "   ")
        store.renameRemote(w.id, "")
        store.renameRemote("remote:gone", "laptop")

        assertEquals(listOf(w), store.remotes())
    }

    @Test
    fun twoRemotesMayShareALabel() {
        // A label is the user's word for a machine; only the URL tells remotes apart.
        val store = HostStore(FakePrefs())
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!

        store.renameRemote(m.id, "workstation")

        assertEquals(listOf("workstation", "workstation"), store.remotes().map { it.label })
        assertEquals(listOf(w.url, m.url), store.remotes().map { it.url })
    }

    @Test
    fun savedSessionThatNoLongerExistsIsNotSelected() {
        val a = "session:a"
        val b = "session:b"

        assertNull(sessionToRestore(saved = "session:gone", sessions = listOf(a, b), current = a))
        assertEquals(b, sessionToRestore(saved = b, sessions = listOf(a, b), current = a))
        assertNull(sessionToRestore(saved = a, sessions = listOf(a, b), current = a))
    }

    @Test
    fun aConnectionFailureIsKeptUntilTheRemoteIsConnectedAgain() {
        val failed = "connect_failed: could not reach the server (ConnectionRefused)"
        // The core reports a failed connect before the state that says so: the status is still the attempt's.
        assertEquals(failed, keptFailure(kept = null, status = "connecting", reported = failed))
        // The states of a remote that stays down keep it, the core's next attempts too.
        for (status in listOf("error", "connecting", "reconnecting", "idle")) assertEquals(status, failed, keptFailure(failed, status))
        // A later failure takes its place.
        val refused = "connect_failed: the server refused the connection (HTTP 403)"
        assertEquals(refused, keptFailure(failed, "error", refused))
        // Connected again: there is no failure to tell.
        assertNull(keptFailure(failed, "connected"))
        // An error while connected is a command's, not the connection's: the notice alone says it.
        assertNull(keptFailure(null, "connected", "conflict: no tiled pane to dock beside"))
    }

    @Test
    fun aRefusedTailnetMemberIsToldWhatTheOwnerMustRun() {
        // A Rex server answers 403 to every request of a caller it does not let in (llms.txt "Endpoints"), and its
        // tailnet node lets in only its owner by default (#72). The core reports that 403 as below.
        val refused = "the server refused the connection (HTTP 403)"
        val text = "connect_failed: the server refused the connection (HTTP 403)\n" +
            "If the computer is someone else's, its owner must run `rex server tailscale on --allow-tailnet-members`, " +
            "or start the server with `--tailscale-allow-tailnet-members`."
        assertEquals(text, errorText("connect_failed", refused))
        // The empty pane area and the rail show the kept failure, so the hint is there too, with no command to copy:
        // the member cannot run it.
        val failure = connectionFailure("connect_failed", refused, "")
        assertEquals(FailureNotice(text, null), failureNotice(failure, needsAnswer = false, remote = "studio"))
        // Any other refusal or failure says only what the core said.
        assertEquals("connect_failed: the server refused the connection (HTTP 401)",
            errorText("connect_failed", "the server refused the connection (HTTP 401)"))
        assertEquals("connect_failed: could not reach the server (ConnectionRefused)",
            errorText("connect_failed", "could not reach the server (ConnectionRefused)"))
        // A server whose message begins with the code has it said once (#1388).
        assertEquals("conflict: action \"toggle_wrap\" does not apply now", errorText("conflict", "conflict: action \"toggle_wrap\" does not apply now"))
    }

    @Test
    fun aCommandRefusedWhileDownKeepsTheFailureThatSaysWhy() {
        val failed = "connect_failed: could not reach the server (ConnectionRefused)"
        val failure = connectionFailure("connect_failed", "could not reach the server (ConnectionRefused)", "")
        assertEquals(failed, failure?.text)
        // `not_connected` says that a command was refused, not why the remote is down.
        assertNull(connectionFailure("not_connected", "not connected to the server", ""))
        for (status in listOf("error", "connecting", "reconnecting", "idle")) {
            assertEquals(status, failure, keptFailure(failure, status, connectionFailure("not_connected", "not connected to the server", "")))
        }
        // Nothing kept yet: a refused command gives no reason either.
        assertNull(keptFailure(null, "reconnecting", connectionFailure("not_connected", "not connected to the server", "")))
    }

    @Test
    fun aFailureThatSaysHowFarTheConnectionGotIsShownAsItIsOnOneLine() {
        // #798: the core names the stage that did not finish, the port it did not finish at and the other port that
        // was tried. The app puts its code before that sentence and nothing else where the remote is down: no second
        // line, as the sentence names no HTTP status.
        val sentences = listOf(
            "nothing answered at rex.example.ts.net:7297 (ConnectionRefused); port 443 was tried too",
            "nothing answered at rex.example.com:8443 (ConnectionRefused)",
            "the TLS handshake with studio.example:443 did not finish (CertificateHostMismatch); port 7297 was tried too",
            "the server at 127.0.0.1:80 did not answer the upgrade (Timeout); port 17297 was tried too",
            "the server at 127.0.0.1:80 did not answer the greeting (Timeout); port 17297 was tried too",
        )
        for (sentence in sentences) {
            val shown = "connect_failed: $sentence"
            assertEquals(shown, errorText("connect_failed", sentence))
            // The empty pane area and the rail's popover say it too, with no command to copy.
            val failure = connectionFailure("connect_failed", sentence, "")
            assertEquals(FailureNotice(shown, null), failureNotice(failure, needsAnswer = false, remote = "studio"))
            assertFalse(shown.contains('\n'))
        }
    }

    @Test
    fun parkKeepsTheFourMostRecent() {
        assertEquals(setOf("u5", "u6"), rowsToPark(order = listOf("u1", "u2", "u3", "u4", "u5", "u6")))
        assertTrue(rowsToPark(order = listOf("u1", "u2", "u3", "u4")).isEmpty())
        assertTrue(rowsToPark(order = listOf("u1")).isEmpty())
    }
    @Test
    fun movingARemoteChangesOnlyTheOrderAndKeepsWhatIsStoredByItsUrl() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        val p = store.saveRemote("pc", "https://pc.tailnet.example")!!
        store.saveToken(mac, "M")
        store.saveLastSession(mac, "session:m")
        store.saveActivityReadReceipts(mac, "{\"read\":1}")
        store.saveActive(mac)

        store.moveRemote(m.id, before = w.id)

        assertEquals(listOf(m, w, p), store.remotes())
        // Its token, last session and the reports it has seen stay, stored by its URL; so does the active row.
        assertEquals("M", store.token(mac))
        assertEquals("session:m", store.lastSession(mac))
        assertEquals("{\"read\":1}", store.activityReadReceipts(mac))
        assertEquals(mac, store.activeUrl)
        // And it is what a restarted app reads.
        assertEquals(listOf(m, w, p), HostStore(prefs).remotes())

        store.moveRemote(m.id, before = null)

        assertEquals(listOf(w, p, m), store.remotes())
    }

    @Test
    fun anUnknownRemoteOrPlaceMovesNothing() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        val before = prefs.all

        store.moveRemote("remote:gone", before = w.id)
        store.moveRemote(m.id, before = "remote:gone")
        store.moveRemote(m.id, before = m.id)
        store.moveRemote(m.id, before = null)

        assertEquals(listOf(w, m), store.remotes())
        assertEquals(before, prefs.all)
    }

    @Test
    fun aDisconnectedRemoteIsReadAsDisconnectedAfterARestartAndKeepsItsToken() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        store.saveToken(workstation, "W")
        store.saveLastSession(workstation, "session:w")
        store.saveActive(workstation)

        store.setRemoteDisconnected(w.id, true)

        // Only the flag changed: its place, name, URL and what is stored by its URL stay.
        assertEquals(listOf(w.copy(disconnected = true), m), store.remotes())
        assertEquals("W", store.token(workstation))
        assertEquals("session:w", store.lastSession(workstation))
        assertEquals(workstation, store.activeUrl)
        // And it is what a restarted app reads: still disconnected, with its token.
        val again = HostStore(prefs)
        assertTrue(again.remotes()[0].disconnected)
        assertFalse(again.remotes()[1].disconnected)
        assertEquals("W", again.token(workstation))
    }

    @Test
    fun aRecordSavedBeforeDisconnectExistedReadsAsConnected() {
        val prefs = FakePrefs().apply {
            edit().putString("remotes", """[{"id":"remote:1","label":"workstation","url":"$workstation","icon":"server"}]""").apply()
        }

        val remote = HostStore(prefs).remotes().single()

        assertFalse(remote.disconnected)
        assertEquals("server", remote.icon)
    }

    @Test
    fun renameAndMoveLeaveADisconnectedRemoteDisconnectedAndConnectingClearsTheFlag() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        store.setRemoteDisconnected(w.id, true)

        store.renameRemote(w.id, "desk")
        store.moveRemote(m.id, before = w.id)

        assertEquals(listOf(m, w.copy(label = "desk", disconnected = true)), store.remotes())
        assertEquals(listOf(m, w.copy(label = "desk", disconnected = true)), HostStore(prefs).remotes())

        store.setRemoteDisconnected(w.id, false)

        assertEquals(listOf(m, w.copy(label = "desk")), store.remotes())
        // An unknown remote changes nothing.
        val before = prefs.all
        store.setRemoteDisconnected("remote:gone", true)
        assertEquals(before, prefs.all)
    }

    @Test
    fun mutedTabsPersistByUrlSurviveDisconnectAndLeaveWithARemovedRemote() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        val m = store.saveRemote("mac", mac)!!
        store.saveMutedTabsText("https://WORKSTATION.tailnet.example/", """["window:1"]""")
        store.saveMutedTabsText(mac, """["window:2"]""")

        store.setRemoteDisconnected(w.id, true)
        store.renameRemote(w.id, "desk")
        assertEquals("""["window:1"]""", HostStore(prefs).mutedTabsText(workstation))

        store.removeRemote(w.id)
        assertNull(HostStore(prefs).mutedTabsText(workstation))
        assertEquals("""["window:2"]""", HostStore(prefs).mutedTabsText(mac))
    }

    @Test
    fun aSavedRemoteIsFoundByItsIdOrByAnySpellingOfItsUrlOnlyWhileItIsSaved() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val w = store.saveRemote("workstation", workstation)!!
        assertEquals(w, store.findRemote(w.id))
        assertEquals(w, store.findRemote("https://WORKSTATION.tailnet.example/"))
        assertNull(store.findRemote("remote:none"))
        assertNull(store.findRemote(mac))

        // The same store reads the list again after each change.
        store.renameRemote(w.id, "desk")
        assertEquals("desk", store.findRemote(workstation)?.label)
        val m = store.saveRemote("mac", mac)!!
        assertEquals(m, store.findRemote(mac))
        store.removeRemote(w.id)
        assertNull(store.findRemote(w.id))
        assertNull(store.findRemote(workstation))
        assertEquals(m, store.findRemote(mac))
    }
}
