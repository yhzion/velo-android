package io.github.yhzion.velo.ui

import androidx.compose.runtime.snapshots.Snapshot
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.ui.theme.TileDot
import org.junit.Assert.*
import org.junit.Test

class ActivityReadStateTest {
    private val lead = PaneAddress("s", "w", "one")
    private val split = lead.copy(block = "two")
    private val row = TabRow("s", "w", "Thread", "", "claude", "claude", 2, false, "idle", "", false,
        block = lead.block, terminalBlocks = listOf(lead.block, split.block))
    private val time = "2026-11-21T01:00:00.123456Z"
    private val later = "2026-11-21T01:00:00.123789Z"

    @Test fun manualReminderNeedsNoReportAndDoesNotMarkOtherTargets() {
        var saved: String? = null
        val state = ActivityReadState(manual = ManualUnread { saved = it })
        val target = UnreadTarget(row.session, row.tab, split.block)
        val splitRow = row.copy(pane = true, block = split.block, terminalBlocks = listOf(split.block))
        val leadRow = row.copy(pane = true, block = lead.block, terminalBlocks = listOf(lead.block))
        state.manual.mark(target)
        val drawn = state.activity(row, true)
        assertEquals(TileDot.Unread, tabTile(row, drawn).dot)
        assertEquals("Unread", tabRowTileSpeech(tabTile(row, drawn), row.icon, row.name, drawn.badge, drawn.indicator).state)
        assertNull(drawn.indicator)
        assertNull(activityPriority(row, drawn))
        assertEquals(TabIndicator.Unread, state.activity(splitRow, true).badge)
        assertNull(state.activity(leadRow, true).badge)
        assertNull(state.activity(row.copy(session = "other"), true).badge)
        assertNull(state.activity(row.copy(tab = "other"), true).badge)
        assertNull(ActivityReadState().activity(row, true).badge)

        val restored = ActivityReadState(manual = ManualUnread(saved))
        assertEquals(TabIndicator.Unread, restored.activity(row, false).badge)
        restored.manual.mark(target.copy(block = null))
        restored.manual.visit(target)
        // A tab reminder survives visiting just a pane, but never labels the pane itself unread.
        assertNull(restored.activity(splitRow, true).badge)
        assertEquals(TabIndicator.Unread, restored.activity(row, true).badge)
        restored.manual.visit(target.copy(block = null))
        assertNull(restored.activity(row, true).badge)
    }

    @Test fun manualReminderNeitherCreatesNorConsumesAReport() {
        val state = ActivityReadState()
        val target = UnreadTarget(row.session, row.tab, split.block)
        val report = mapOf("turn" to SeenReport("error", time))
        state.manual.mark(target)
        state.update(split, report)
        assertEquals(TabIndicator.Error, state.activity(row, true).badge)
        state.manual.visit(target)
        assertEquals(TabIndicator.Error, state.activity(row, true).badge)
        state.show(1, mapOf(split to null))
        state.manual.mark(target)
        state.update(split, report)
        assertEquals(TabIndicator.Unread, state.activity(row, true).badge)
        state.update(split, emptyMap())
        assertEquals(TabIndicator.Unread, state.activity(row, true).badge)
        val working = row.copy(activity = "working", indicator = TabIndicator.Working, progress = 35)
        val tile = tabTile(working, state.activity(working, true))
        assertEquals(TileDot.Unread, tile.dot)
        assertEquals(35, tile.progress)
    }

    @Test fun missingTabListPreservesRemindersButRemovedTargetsAreForgotten() {
        val state = ActivityReadState()
        val target = UnreadTarget(row.session, row.tab)
        state.manual.mark(target)
        state.manual.mark(target.copy(block = split.block))
        state.manual.retain(listOf(SessionInfo(row.session)))
        val splitRow = row.copy(pane = true, block = split.block, terminalBlocks = listOf(split.block))
        assertEquals(TabIndicator.Unread, state.activity(splitRow, true).badge)
        state.manual.retain(listOf(SessionInfo(row.session, tabs = listOf(TabInfo(row.tab, block = lead.block)))))
        assertNull(state.activity(splitRow, true).badge)
        assertEquals(TabIndicator.Unread, state.activity(row, true).badge)
        state.manual.retain(listOf(SessionInfo(row.session, tabs = emptyList())))
        assertNull(state.activity(row, true).badge)
    }

    @Test fun aSplitMarksTheTileButTheFocusedPaneNamesItAndOnlyTheActuallyVisiblePanesAreRead() {
        val state = ActivityReadState()
        state.update(lead, mapOf("work" to SeenReport("working", time)))
        state.update(split, mapOf("error" to SeenReport("error", time, agent = "codex")))
        assertEquals(setOf(lead), state.show(1, mapOf(lead to null)))
        assertEquals(TabIndicator.Error, state.activity(row, true).badge)
        // The split's report gives the tile its dot; the focused pane still names it (#162).
        assertEquals("claude", state.activity(row, true).icon)
        assertEquals(setOf(lead, split), state.show(2, mapOf(split to null)))
        assertEquals(setOf(split), state.hide(1))
        assertNull(state.activity(row, true).badge)
        assertEquals(TabIndicator.Working, state.activity(row, true).indicator)
        state.hide(2)
        assertNull(state.activity(row, true).badge)
    }

    @Test fun readReceiptSurvivesRestartAndRepeatedStatusesUsePreciseTimestampsAndRecordIDs() {
        var saved: String? = null
        val original = ActivityReadState { saved = it }
        val report = SeenReport("blocked", time, kind = "permission")
        original.update(split, mapOf("first" to report))
        assertEquals(TabIndicator.Permission, original.activity(row, true).badge)
        original.show(1, mapOf(lead to null, split to null))
        original.hide(1)
        val restored = ActivityReadState(saved)
        restored.update(split, mapOf("first" to report))
        assertNull(restored.activity(row, true).badge)
        restored.update(split, mapOf("first" to report.copy(updatedAt = later)))
        assertEquals(TabIndicator.Permission, restored.activity(row, true).badge)
        restored.show(1, mapOf(split to null))
        restored.hide(1)
        restored.update(split, mapOf("second" to report.copy(updatedAt = later)))
        assertEquals(TabIndicator.Permission, restored.activity(row, true).badge)
        restored.update(split, emptyMap())
        assertNull(restored.activity(row, true).badge)
    }

    @Test fun olderReportsWithNoTimestampBecomeUnreadAfterTheNextStateTransition() {
        val state = ActivityReadState()
        val finished = mapOf("turn" to SeenReport("done"))
        state.update(split, finished)
        state.show(1, mapOf(split to null))
        state.hide(1)
        assertNull(state.activity(row, true).badge)
        state.update(split, mapOf("turn" to SeenReport("working")))
        state.update(split, finished)
        assertEquals(TabIndicator.Done, state.activity(row, true).badge)
    }

    @Test fun viewingASnapshotBeforeRecordsArriveAlsoReadsTheMatchingInitialRecord() {
        val state = ActivityReadState()
        val ms = java.time.Instant.parse(time).toEpochMilli()
        val finished = row.copy(activity = "done", since = ms, indicator = TabIndicator.Done)
        assertEquals(TabIndicator.Done, state.activity(finished, true).badge)
        state.show(1, mapOf(lead to BlockInfo(activity = "done", since = ms)))
        state.hide(1)
        assertNull(state.activity(finished, true).badge)
        state.update(lead, mapOf("x" to SeenReport("done", time)))
        assertNull(state.activity(finished, true).badge)
        state.update(lead, mapOf("x" to SeenReport("done", later)))
        assertEquals(TabIndicator.Done, state.activity(finished, true).badge)
        assertNull(state.activity(finished, false).badge)
    }

    @Test fun aRecordWithTheSnapshotsExactTimeIsReadFromTheSnapshot() {
        val state = ActivityReadState()
        val ms = java.time.Instant.parse(time).toEpochMilli()
        val finished = row.copy(activity = "done", since = ms, indicator = TabIndicator.Done)
        state.show(1, mapOf(lead to BlockInfo(activity = "done", since = ms)))
        state.hide(1)
        state.update(lead, mapOf("x" to SeenReport("done", java.time.Instant.ofEpochMilli(ms).toString())))
        assertNull(state.activity(finished, true).badge)
    }

    @Test fun theNewestReportTakesTheTileAlsoWithinAMillisecondAndAfterItReportsAgain() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", later)))
        state.update(split, mapOf("turn" to SeenReport("done", time)))
        assertEquals(lead.block, state.activity(row, true).block)
        // The same record in the same state, later within the same millisecond.
        state.update(split, mapOf("turn" to SeenReport("done", "2026-11-21T01:00:00.123999Z")))
        assertEquals(split.block, state.activity(row, true).block)
        state.update(lead, mapOf("turn" to SeenReport("done", "2026-11-21T01:00:07Z")))
        val drawn = state.activity(row, true)
        assertEquals(lead.block, drawn.block)
        assertEquals(java.time.Instant.parse("2026-11-21T01:00:07Z").toEpochMilli(), drawn.since)
    }

    @Test fun aSnapshotIsDrawnAtItsOwnTimeAndGivesWayToARecordLaterInItsMillisecond() {
        val state = ActivityReadState()
        val ms = java.time.Instant.parse(time).toEpochMilli()
        val finished = row.copy(activity = "done", since = ms, indicator = TabIndicator.Done)
        val alone = state.activity(finished, true)
        assertEquals(lead.block, alone.block)
        assertEquals(ms, alone.since)
        state.update(split, mapOf("turn" to SeenReport("done", time)))
        assertEquals(split.block, state.activity(finished, true).block)
    }

    @Test fun aReportThatArrivesAgainUnchangedRedrawsNothing() {
        val state = ActivityReadState()
        fun invalidates(at: String): Boolean {
            var changed = false
            val handle = Snapshot.registerApplyObserver { _, _ -> changed = true }
            try {
                state.update(lead, mapOf("turn" to SeenReport("working", at)))
                Snapshot.sendApplyNotifications()
            } finally {
                handle.dispose()
            }
            return changed
        }
        assertTrue(invalidates(time))
        assertFalse(invalidates(time))
        assertTrue(invalidates(later))
    }

    @Test fun aReportsTimeIsParsedOnceHoweverOftenItArrivesAndIsDrawn() {
        var parses = 0
        val state = ActivityReadState(parse = { parses++; java.time.Instant.parse(it) })
        // A pane's report can arrive again unchanged, and every message from the remote reads each tab's tile again.
        repeat(3) {
            state.update(lead, mapOf("turn" to SeenReport("done", time)))
            assertEquals(TabIndicator.Done, state.activity(row, true).badge)
        }
        assertEquals(1, parses)
        // Another report of the same pane is parsed alone: the first one is as it was.
        repeat(3) {
            state.update(lead, mapOf("turn" to SeenReport("done", time), "work" to SeenReport("error", later)))
            assertEquals(TabIndicator.Error, state.activity(row, true).badge)
        }
        assertEquals(2, parses)
    }

    @Test fun aSnapshotIsDrawnWithoutParsingItsTime() {
        var parses = 0
        val state = ActivityReadState(parse = { parses++; java.time.Instant.parse(it) })
        val ms = java.time.Instant.parse(time).toEpochMilli()
        assertEquals(ms, state.activity(row.copy(activity = "done", since = ms, indicator = TabIndicator.Done), true).since)
        assertEquals(0, parses)
    }

    @Test fun aWaitingReportThatChangesOnlyItsKindShowsTheNewKind() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("blocked", time, kind = "question")))
        assertEquals(TabIndicator.Question, state.activity(row, true).badge)
        state.update(lead, mapOf("turn" to SeenReport("blocked", time, kind = "permission")))
        assertEquals(TabIndicator.Permission, state.activity(row, true).badge)
    }

    /** A `node` tab whose pane runs Claude: the tile is Claude only because a report names it. */
    private val node = row.copy(icon = "node", program = "node")

    @Test fun aSeenReportKeepsTheAgentItNamesButLosesItsBadge() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        state.show(1, mapOf(lead to null))
        state.hide(1)
        val seen = state.activity(node, true)
        assertEquals("claude", seen.icon)
        assertNull(seen.badge)
    }

    @Test fun anUnseenReportShowsItsBadgeAndTheAgentItNames() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        val unseen = state.activity(node, true)
        assertEquals("claude", unseen.icon)
        assertEquals(TabIndicator.Done, unseen.badge)
    }

    @Test fun aReportThatChangesOnlyItsAgentShowsTheNewAgent() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        assertEquals("claude", state.activity(node, true).icon)
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "codex")))
        assertEquals("codex", state.activity(node, true).icon)
    }

    @Test fun aSeenReportThatLeavesThePaneTakesItsAgentWithIt() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        state.show(1, mapOf(lead to null))
        state.hide(1)
        state.update(lead, emptyMap())
        assertEquals("node", state.activity(node, true).icon)
        // The app removes a report by a tombstone that still names its agent.
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        state.show(1, mapOf(lead to null))
        state.hide(1)
        state.update(lead, mapOf("turn" to SeenReport("clear", time, agent = "claude")))
        assertEquals("node", state.activity(node, true).icon)
    }

    @Test fun aSeenAgentStaysWhenTheShownReportNamesNone() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        state.show(1, mapOf(lead to null))
        state.hide(1)
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude"), "work" to SeenReport("working", time)))
        val working = state.activity(node, true)
        assertEquals("claude", working.icon)
        assertEquals(TabIndicator.Working, working.indicator)
        assertNull(working.badge)
        // Both seen: the agentless Error outranks the Done, but only the Done names an agent.
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude"), "work" to SeenReport("error", time)))
        state.show(1, mapOf(lead to null))
        state.hide(1)
        assertEquals("claude", state.activity(node, true).icon)
    }

    @Test fun movingTheFocusMovesTheTilesFrontFace() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        // Claude runs in the first pane; the focus moves to the zsh pane beside it.
        val onShell = node.copy(icon = "zsh", program = "zsh", glyph = "zsh", block = split.block)
        val unseen = state.activity(onShell, true)
        assertEquals("zsh", unseen.icon)
        assertEquals("claude", tabTile(onShell, unseen).icon.glyphID)
        // Claude's finish in the other pane still puts its dot on the tile.
        assertEquals(TabIndicator.Done, unseen.badge)
        state.show(1, mapOf(lead to null))
        state.hide(1)
        assertEquals("zsh", state.activity(onShell, true).icon)
        assertNull(state.activity(onShell, true).badge)
        assertEquals("zsh", tabTile(onShell, state.activity(onShell, true)).icon.glyphID)
        // The focus comes back: Claude's seen report names the tile again.
        assertEquals("claude", state.activity(node, true).icon)
    }

    @Test fun offlineShowsTheProgramEvenWhileAReportNamesAnAgent() {
        val state = ActivityReadState()
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        assertEquals("node", state.activity(node, false).icon)
        state.show(1, mapOf(lead to null))
        state.hide(1)
        assertEquals("node", state.activity(node, false).icon)
    }

    /** The focused pane holds two seen reports; returns the tile's icon and checks the seen reports show no badge. */
    private fun seenIcon(first: SeenReport, second: SeenReport): String? {
        val state = ActivityReadState()
        state.update(lead, mapOf("one" to first, "two" to second))
        state.show(1, mapOf(lead to null))
        state.hide(1)
        assertNull(state.activity(node, true).badge)
        return state.activity(node, true).icon
    }

    @Test fun amongSeenReportsTheAgentFollowsTheShownReportsRanking() {
        // Error outranks Done, as it would if both were unseen, although the Done report is newer and comes later.
        assertEquals("codex", seenIcon(SeenReport("error", time, agent = "codex"), SeenReport("done", later, agent = "claude")))
        // On equal rank the newer report wins, whichever comes first.
        assertEquals("claude", seenIcon(SeenReport("done", later, agent = "claude"), SeenReport("done", time, agent = "codex")))
        assertEquals("codex", seenIcon(SeenReport("done", time, agent = "claude"), SeenReport("done", later, agent = "codex")))
    }

    @Test fun anotherPanesSeenAgentNeverNamesTheTile() {
        val state = ActivityReadState()
        state.update(split, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        state.show(1, mapOf(split to null))
        state.hide(1)
        assertEquals("node", state.activity(node, true).icon)
    }

    @Test fun aNodeTabWhoseReportNamesGeminiGetsGeminisTile() {
        for (agent in listOf("gemini", "gemini-cli")) {
            val state = ActivityReadState()
            state.update(lead, mapOf("work" to SeenReport("working", time, agent = agent)))
            val activity = state.activity(node, true)
            assertEquals(agent, activity.icon)
            assertEquals(TabAgent.Gemini, TabAgent.from(activity.icon))
            val tile = tabTile(node, activity)
            assertEquals("gemini", tile.icon.glyphID)
            assertEquals("Gemini, 2 panes", tabTileDescription(tile, activity.icon ?: node.icon))
        }
    }

    @Test fun unmarkRemovesManualRemindersAndPersistsWithoutTouchingOtherTargets() {
        var saves = 0
        var saved: String? = null
        val state = ActivityReadState(manual = ManualUnread { saves++; saved = it })
        val tabTarget = UnreadTarget(row.session, row.tab)
        val leadTarget = UnreadTarget(row.session, row.tab, lead.block)
        val splitTarget = UnreadTarget(row.session, row.tab, split.block)
        val otherTab = row.copy(tab = "other", block = "other-b", terminalBlocks = listOf("other-b"))
        val splitRow = row.copy(pane = true, block = split.block, terminalBlocks = listOf(split.block))
        val leadRow = row.copy(pane = true, block = lead.block, terminalBlocks = listOf(lead.block))

        // Unmarking when nothing is marked does not write.
        state.manual.unmark(tabTarget)
        assertEquals(0, saves)

        // Pane unmark clears only that pane; sibling pane and tab-level marks survive.
        state.manual.mark(tabTarget)
        state.manual.mark(leadTarget)
        state.manual.mark(splitTarget)
        state.manual.mark(UnreadTarget(otherTab.session, otherTab.tab))
        val savesBeforeUnmark = saves
        state.manual.unmark(splitTarget)
        assertEquals(savesBeforeUnmark + 1, saves)
        assertNull(state.activity(splitRow, true).badge)
        assertEquals(TabIndicator.Unread, state.activity(leadRow, true).badge)
        assertEquals(TabIndicator.Unread, state.activity(row, true).badge)

        // Tab unmark clears both the tab mark and any remaining pane marks in that tab, leaving other tabs untouched.
        state.manual.unmark(tabTarget)
        assertNull(state.activity(row, true).badge)
        assertNull(tabTile(row, state.activity(row, true)).dot)
        assertNull(state.activity(leadRow, true).badge)
        assertEquals(TabIndicator.Unread, state.activity(otherTab, true).badge)

        val restored = ActivityReadState(manual = ManualUnread(saved))
        assertNull(restored.activity(row, false).badge)
        assertNull(restored.activity(leadRow, false).badge)
        assertEquals(TabIndicator.Unread, restored.activity(otherTab, false).badge)
    }

    @Test fun markReadClearsManualRemindersAndUnseenReportsWithoutOpeningTheTab() {
        var savedReceipts: String? = null
        var savedManual: String? = null
        val state = ActivityReadState(
            manual = ManualUnread { savedManual = it },
            persist = { savedReceipts = it },
        )
        // A manual reminder clears its dot and stays out of the activity list.
        state.manual.mark(UnreadTarget(row.session, row.tab))
        assertEquals(TileDot.Unread, tabTile(row, state.activity(row, true)).dot)
        assertNull(activityPriority(row, state.activity(row, true)))
        state.markRead(row, connected = true)
        assertNull(state.activity(row, true).badge)
        assertNull(tabTile(row, state.activity(row, true)).dot)
        assertNull(ActivityReadState(manual = ManualUnread(savedManual)).activity(row, true).badge)

        // Unseen reports (both live records and snapshot fallback) also clear locally while keeping the agent icon.
        state.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        state.update(split, mapOf("err" to SeenReport("error", time)))
        assertEquals(TabIndicator.Error, state.activity(node, true).badge)
        assertEquals(TileDot.Failed, tabTile(node, state.activity(node, true)).dot)

        // Offline markRead clears only manual reminders and does not consume hidden server reports.
        state.manual.mark(UnreadTarget(node.session, node.tab))
        state.markRead(node, connected = false)
        assertNull(state.activity(node, false).badge)
        assertEquals(TabIndicator.Error, state.activity(node, true).badge)

        // Online markRead clears the unseen reports, persists receipts, and preserves the agent's tile.
        state.markRead(node, connected = true)
        val after = state.activity(node, true)
        assertNull(after.badge)
        assertNull(tabTile(node, after).dot)
        assertEquals("claude", after.icon)
        // A restored read state remembers the receipt, and a newer report becomes unread again.
        val restored = ActivityReadState(savedReceipts, ManualUnread(savedManual))
        restored.update(lead, mapOf("turn" to SeenReport("done", time, agent = "claude")))
        restored.update(split, mapOf("err" to SeenReport("error", time)))
        assertNull(restored.activity(node, true).badge)
        restored.update(split, mapOf("err" to SeenReport("error", later)))
        assertEquals(TabIndicator.Error, restored.activity(node, true).badge)

        // Snapshot-only report (before records arrive) also clears and bridges to the matching record.
        val ms = java.time.Instant.parse(time).toEpochMilli()
        val snapshot = row.copy(tab = "snap", block = "b-snap", terminalBlocks = listOf("b-snap"),
            activity = "done", since = ms, indicator = TabIndicator.Done)
        assertEquals(TabIndicator.Done, state.activity(snapshot, true).badge)
        state.markRead(snapshot, connected = true)
        assertNull(state.activity(snapshot, true).badge)
        state.update(PaneAddress(snapshot.session, snapshot.tab, "b-snap"), mapOf("r" to SeenReport("done", time)))
        assertNull(state.activity(snapshot, true).badge)
    }

    @Test fun manualUnmarkAloneDoesNotConsumeAnUnseenReport() {
        val state = ActivityReadState()
        val target = UnreadTarget(row.session, row.tab, split.block)
        state.manual.mark(target)
        state.update(split, mapOf("turn" to SeenReport("error", time)))
        state.manual.unmark(target)
        assertEquals(TabIndicator.Error, state.activity(row, true).badge)
    }

    @Test fun markReadReadsEachPaneAsAVisitToItWould() {
        val state = ActivityReadState()
        val ms = java.time.Instant.parse(time).toEpochMilli()
        val mixed = row.copy(activity = "done", since = ms, indicator = TabIndicator.Done)
        // The focused pane has only its snapshot and its sibling a record: both are read, as a visit reads them.
        state.update(split, mapOf("err" to SeenReport("error", time)))
        assertEquals(TabIndicator.Error, state.activity(mixed, true).badge)
        state.markRead(mixed, connected = true)
        assertNull(state.activity(mixed, true).badge)
        val visited = ActivityReadState()
        visited.update(split, mapOf("err" to SeenReport("error", time)))
        visited.show(1, mapOf(lead to BlockInfo(activity = "done", since = ms), split to null))
        assertEquals(state.activity(mixed, true).badge, visited.activity(mixed, true).badge)

        // Of a sibling without records the row knows nothing: the first report there still shows.
        val silent = mixed.copy(tab = "silent")
        val silentLead = lead.copy(window = "silent")
        val silentSplit = split.copy(window = "silent")
        state.update(silentLead, mapOf("turn" to SeenReport("done", time)))
        assertEquals(TabIndicator.Done, state.activity(silent, true).badge)
        state.markRead(silent, connected = true)
        assertNull(state.activity(silent, true).badge)
        state.update(silentSplit, mapOf("turn" to SeenReport("done", time)))
        assertEquals(TabIndicator.Done, state.activity(silent, true).badge)
    }
}
