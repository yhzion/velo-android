package io.github.yhzion.velo.core

import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.PaneAlertStore
import io.github.yhzion.velo.PaneReport
import io.github.yhzion.velo.ui.ActivityPriority
import io.github.yhzion.velo.ui.ActivityReadState
import io.github.yhzion.velo.ui.TabIndicator
import io.github.yhzion.velo.ui.TabRow
import io.github.yhzion.velo.ui.activityPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MutedTabsTest {
    private val workstation = "https://workstation.tailnet.example"
    private val mac = "https://lab-laptop.tailnet.example"
    /** A window ID as a Rex server gives them: server-wide, whatever session lists the window. */
    private val window = "window:01a2b3c4-0d5e-7f60-9a1b-2c3d4e5f6a7b"

    @Test fun storePersistsAcrossRestartNormalizesUrlsAndResolvesRemoteIds() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val remote = store.saveRemote("workstation", workstation)!!
        store.saveRemote("mac", mac)!!

        val first = store.mutedTabs
        assertFalse(first.isMuted(workstation, window))
        assertTrue(first.shouldNotify(remote.id, window))

        // Mute using an alternate spelling of the remote URL.
        first.mute("https://WORKSTATION.tailnet.example:443/", window)

        // A new store over the same preferences reads the persisted choice by URL or saved remote ID.
        val restarted = HostStore(prefs).mutedTabs
        assertTrue(restarted.isMuted(workstation, window))
        assertTrue(restarted.isMuted(remote.id, window))
        assertFalse(restarted.shouldNotify(remote.id, window))
        // Other tabs and other remotes stay unmuted.
        assertFalse(restarted.isMuted(workstation, "window:other"))
        assertFalse(restarted.isMuted(mac, window))

        // Unmuting persists and removes the preference key once no tab remains muted for that remote.
        restarted.unmute(remote.id, window)
        val afterUnmute = HostStore(prefs).mutedTabs
        assertFalse(afterUnmute.isMuted(workstation, window))
        assertTrue(afterUnmute.shouldNotify(remote.id, window))
        assertNull(store.mutedTabsText(workstation))
    }

    @Test fun aMutedTabStaysMutedWhenItMovesToAnotherSession() {
        // 'Move to Session…' (session.transfer_window) lists the same window under another session: the window ID
        // stays and the session changes (native/src/rex/test_core.zig, "live transferWindow publishes the same tab
        // and block under the destination").
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val remote = store.saveRemote("workstation", workstation)!!
        val alerts = PaneAlertStore(prefs, store)
        val muted = store.mutedTabs
        val source = PaneAddress("session:source", window, "b1")
        val target = PaneAddress("session:target", window, "b1")
        fun done(pane: PaneAddress, id: String, at: String) = PaneReport(pane, id = id, state = "done", updatedAt = at)
        muted.mute(remote.url, window)
        assertTrue(alerts.receive(remote.id, done(source, "turn1", "2026-12-06T10:00:00Z"), "workstation · source · Build").isEmpty())

        // Under the session it moved to it is still muted: its work alerts nothing, and its mark is kept.
        assertTrue(alerts.receive(remote.id, done(target, "turn2", "2026-12-06T10:01:00Z"), "workstation · target · Build").isEmpty())
        assertEquals("done", alerts.records(remote.id, target)["turn2"]?.state)
        // One entry, not two: the window ID, whichever session lists it.
        assertEquals("""["$window"]""", store.mutedTabsText(workstation))
        // Muting it again from its new row, and a restart, still leave that one entry.
        muted.mute(remote.id, window)
        assertEquals("""["$window"]""", store.mutedTabsText(workstation))
        assertFalse(HostStore(prefs).mutedTabs.shouldNotify(remote.id, window))
        // Another tab of the session it moved to is not muted with it.
        val other = alerts.receive(remote.id, done(target.copy(window = "window:other"), "turn3", "2026-12-06T10:02:00Z"),
            "workstation · target · Other")
        assertEquals(listOf(PaneAlertKind.Done), other.map { it.kind })
        // Moved back, it is muted as before, still once; Unmute lets its next event notify and leaves nothing stored.
        assertTrue(alerts.receive(remote.id, done(source, "turn4", "2026-12-06T10:03:00Z"), "workstation · source · Build").isEmpty())
        assertEquals("""["$window"]""", store.mutedTabsText(workstation))
        muted.unmute(remote.id, window)
        assertNull(store.mutedTabsText(workstation))
        val next = alerts.receive(remote.id, done(target, "turn5", "2026-12-06T10:04:00Z"), "workstation · target · Build")
        assertEquals(listOf(PaneAlertKind.Done), next.map { it.kind })
    }

    @Test fun mutedTabSuppressesAlertsForExistingAndNewPanesWhileKeepingMarksAndPerPaneSwitches() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val remote = store.saveRemote("workstation", workstation)!!
        val alerts = PaneAlertStore(prefs, store)
        val muted = store.mutedTabs
        val readState = ActivityReadState()

        val pane1 = PaneAddress("s1", "tab1", "pane1")
        val pane2 = PaneAddress("s1", "tab1", "pane2")
        val otherTab = PaneAddress("s1", "tab2", "paneA")

        // Explicit per-pane switches are ON; muting the tab sits above them without erasing them.
        alerts.set(remote.id, pane1, "workstation · s1 · tab1", PaneAlertKind.Done, true)
        alerts.set(remote.id, pane1, "workstation · s1 · tab1", PaneAlertKind.Blocked, true)
        muted.mute(remote.url, "tab1")

        // Existing pane finishes work while muted: no alert (no notification, no sound), but Done mark stays.
        val mutedDone = alerts.receive(remote.id, PaneReport(pane1, id = "turn1", state = "done",
            updatedAt = "2026-12-06T10:00:00Z"), "workstation · s1 · tab1")
        assertTrue(mutedDone.isEmpty())
        val records = alerts.records(remote.id, pane1)
        assertEquals("done", records["turn1"]?.state)
        readState.update(pane1, records)
        val row = TabRow("s1", "tab1", "Build", "", "claude", "claude", 2, false, "done", "", false,
            block = pane1.block, terminalBlocks = listOf(pane1.block, pane2.block))
        val drawn = readState.activity(row, connected = true)
        assertEquals(TabIndicator.Done, drawn.badge)
        assertEquals(ActivityPriority.Done, activityPriority(row, drawn))

        // A new pane gained by the muted tab is covered automatically.
        val newPaneReport = alerts.receive(remote.id, PaneReport(pane2, id = "turn2", state = "blocked",
            kind = "question", updatedAt = "2026-12-06T10:01:00Z"), "workstation · s1 · tab1")
        assertTrue(newPaneReport.isEmpty())
        assertEquals("blocked", alerts.records(remote.id, pane2)["turn2"]?.state)

        // Another tab on the same remote and session still notifies.
        val otherAlerts = alerts.receive(remote.id, PaneReport(otherTab, id = "turn3", state = "done",
            updatedAt = "2026-12-06T10:02:00Z"), "workstation · s1 · tab2")
        assertEquals(listOf(PaneAlertKind.Done), otherAlerts.map { it.kind })

        // Mute survives restart of PaneAlertStore.
        val restartedAlerts = PaneAlertStore(prefs)
        assertTrue(restartedAlerts.receive(remote.id, PaneReport(pane1, id = "turn4", state = "blocked",
            kind = "permission", updatedAt = "2026-12-06T10:03:00Z"), "workstation · s1 · tab1").isEmpty())

        // Unmuting leaves per-pane switches intact and lets the next event notify (without replaying turn1).
        muted.unmute(remote.url, "tab1")
        assertTrue(restartedAlerts.find(remote.id, pane1)!!.enabled(PaneAlertKind.Done))
        assertTrue(restartedAlerts.receive(remote.id, PaneReport(pane1, id = "turn1", state = "done",
            updatedAt = "2026-12-06T10:00:00Z"), "workstation · s1 · tab1").isEmpty())
        val nextEvent = restartedAlerts.receive(remote.id, PaneReport(pane1, id = "turn5", state = "done",
            updatedAt = "2026-12-06T10:04:00Z"), "workstation · s1 · tab1")
        assertEquals(listOf(PaneAlertKind.Done), nextEvent.map { it.kind })
    }

    @Test fun unmutedTabDoesNotFilterSubTaskRecordsById() {
        val prefs = FakePrefs()
        val alerts = PaneAlertStore(prefs)
        val pane = PaneAddress("s1", "tab1", "pane1")

        // Record IDs are opaque in Rex; an unmuted tab notifies for every distinct record ID.
        for (recordId in listOf("main", "subtask-1", "agent/child/42", "9f1a")) {
            val emitted = alerts.receive("hostA", PaneReport(pane, id = recordId, state = "blocked",
                kind = "question", updatedAt = "2026-12-06T10:05:00Z"), "Build")
            assertEquals(recordId, listOf(PaneAlertKind.Blocked), emitted.map { it.kind })
        }
    }

    @Test fun muteAndUnmuteWriteNothingForARemoteThatIsNoLongerSaved() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val removed = store.saveRemote("workstation", workstation)!!
        val kept = store.saveRemote("mac", mac)!!
        val muted = store.mutedTabs
        muted.mute(workstation, window)
        muted.mute(mac, window)

        store.removeRemote(removed.id)
        assertNull(store.mutedTabsText(workstation))

        // The pane of a removed remote stays drawn until the user leaves it, so its menu still offers Mute.
        val afterRemoval = prefs.all
        muted.mute(removed.id, "window:other")
        muted.mute(workstation, "window:other")
        muted.unmute(workstation, window)
        assertEquals(afterRemoval, prefs.all)
        assertFalse(muted.isMuted(workstation, window))
        assertTrue(muted.shouldNotify(removed.id, window))

        // The same URL saved again starts unmuted: nothing was left to come back with it.
        val again = store.saveRemote("desk", workstation)!!
        assertFalse(muted.isMuted(again.id, window))
        assertTrue(muted.shouldNotify(workstation, window))
        // The other remote keeps its muted tab.
        assertTrue(muted.isMuted(kept.id, window))
        assertEquals("""["$window"]""", store.mutedTabsText(mac))
    }
}
