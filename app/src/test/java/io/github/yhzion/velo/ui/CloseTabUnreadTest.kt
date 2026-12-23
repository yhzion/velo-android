package io.github.yhzion.velo.ui

import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What a close asks of a tab names what ends, and what a tab with only a shell in front still holds (#649, #1333).
 * Whether it asks at all is Confirm before closing's to say ([ConfirmCloseTest]).
 */
class CloseTabUnreadTest {
    private val lead = PaneAddress("session:s", "window:w", "block:1")
    private val shellTab = TabRow(lead.session, lead.window, "work", "~", "zsh", "zsh", 1, false, "idle", "", false,
        block = lead.block, terminalBlocks = listOf(lead.block), atPrompt = true)

    private fun question(row: TabRow, read: ActivityReadState) =
        closeTabQuestion(row.name, row.program, row.panes, row.minimized, row.others, unreadOutput(row, read), row.atPrompt)

    @Test
    fun aShellTabMarkedUnreadSaysSoUntilItIsRead() {
        val read = ActivityReadState()
        assertNull(question(shellTab, read))

        read.manual.mark(UnreadTarget(shellTab.session, shellTab.tab))
        assertEquals("Close work? It is marked unread, and its shell will end.", question(shellTab, read))

        // Seeing the tab takes the mark away: there is nothing to say of it again.
        read.manual.visit(UnreadTarget(shellTab.session, shellTab.tab))
        assertNull(question(shellTab, read))
    }

    @Test
    fun aMarkOnOneOfItsPanesCountsAndAMarkOnAnotherTabDoesNot() {
        val read = ActivityReadState()
        read.manual.mark(UnreadTarget(shellTab.session, "window:other"))
        assertNull(question(shellTab, read))

        read.manual.mark(UnreadTarget(shellTab.session, shellTab.tab, lead.block))
        assertEquals("Close work? It is marked unread, and its shell will end.", question(shellTab, read))
    }

    @Test
    fun aShellTabSaysWhatItsReportIsForAsLongAsTheAppShowsIt() {
        val read = ActivityReadState()
        for ((state, holds) in listOf("blocked" to "waiting for an answer", "working" to "working", "done" to "showing a result", "error" to "showing an error")) {
            read.update(lead, mapOf("turn" to SeenReport(state, "2026-12-06T01:00:00Z", kind = "question")))
            assertEquals("Close work? It is $holds, and its shell will end.", question(shellTab, read))
            // Looking at the tab takes the report's badge away and leaves the report.
            read.show(1, mapOf(lead to null))
            assertEquals("$state, seen", "Close work? It is $holds, and its shell will end.", question(shellTab, read))
            read.hide(1)
        }
        // The program took it back: there is nothing to say of the tab.
        read.update(lead, mapOf("turn" to SeenReport("clear", "2026-12-06T01:00:09Z")))
        assertNull(question(shellTab, read))
    }

    @Test
    fun aSnapshotsReportIsSaidBeforeItsRecordsArrive() {
        for ((state, holds) in listOf("blocked" to "waiting for an answer", "working" to "working", "done" to "showing a result", "error" to "showing an error"))
            assertEquals("Close work? It is $holds, and its shell will end.", question(shellTab.copy(activity = state), ActivityReadState()))
    }

    @Test
    fun itsReasonsAreSaidTogether() {
        assertEquals("Close work? It is marked unread and waiting for an answer, and its shell will end.",
            closeTabQuestion("work", "zsh", panes = 1, minimized = false, unread = UnreadOutput(marked = true, waiting = true)))
        assertEquals("Close work? It is working, marked unread and showing a result, and its shell will end.",
            closeTabQuestion("work", "zsh", panes = 1, minimized = false, unread = UnreadOutput(marked = true, working = true, result = true)))
        assertNull(closeTabQuestion("work", "zsh", panes = 1, minimized = false, unread = UnreadOutput()))
    }

    @Test
    fun aMarkOrAnOldResultDoesNotHideThatAScriptMayRun() {
        fun script(unread: UnreadOutput) = closeTabQuestion("work", "bash", panes = 1, minimized = false, unread = unread, atPrompt = false)
        assertEquals("Close work? It may be running a program.", script(UnreadOutput()))
        assertEquals("Close work? It is marked unread, and it may be running a program.", script(UnreadOutput(marked = true)))
        assertEquals("Close work? It is showing a result, and it may be running a program.", script(UnreadOutput(result = true)))
        // One that works or waits says it already.
        assertEquals("Close work? It is working, and its shell will end.", script(UnreadOutput(working = true)))
        assertEquals("Close work? It is waiting for an answer, and its shell will end.", script(UnreadOutput(waiting = true)))
    }

    @Test
    fun aThreePaneTabNamesWhatRunsInTheThreeButNotAShell() {
        assertEquals("Close work? vim, python3 and htop are still running, and its 3 panes will end.",
            closeTabQuestion("work", "vim", panes = 3, minimized = false, others = listOf("python3", "htop")))
        val beside = closeTabQuestion("work", "zsh", panes = 3, minimized = false, others = listOf("vim", "bash"))!!
        assertEquals("Close work? vim is still running, and its 3 panes will end.", beside)
        assertFalse(beside, beside.contains("zsh") || beside.contains("bash"))
        // A pane whose program is not known is not named, and a shell's tab name does not stand for another pane's program.
        assertEquals("Close htop? htop is still running, and its 2 panes will end.",
            closeTabQuestion("htop", "zsh", panes = 2, minimized = false, others = listOf("htop", null)))
    }

    @Test
    fun theDialogOfAThreePaneTabNamesItsProgramsFromTheState() {
        val w = WindowInfo("window:w", "Window 0a0a0a0a", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:1"),
            second = LayoutNode(dir = "column", first = LayoutNode(block = "block:2"), second = LayoutNode(block = "block:3"))))
        val state = UiState(status = "connected", sessions = listOf(SessionInfo("session:s", "s")), session = "session:s",
            windows = listOf(w), window = w.id, focused = "block:1", blocks = mapOf(
                "block:1" to BlockInfo(title = "notes", program = "vim", cwd = "~"),
                "block:2" to BlockInfo(program = "python3", cwd = "~"),
                "block:3" to BlockInfo(program = "htop", cwd = "~"),
            ))

        assertEquals("Close notes? vim, python3 and htop are still running, and its 3 panes will end.",
            closeQuestion(state, CloseTarget.Tab("session:s", "window:w")))

        // The one-pane shell tab the dialog is open for says what may be unread in it.
        val shell = state.copy(windows = listOf(w.copy(layout = LayoutNode(block = "block:1"))),
            blocks = mapOf("block:1" to BlockInfo(title = "work", program = "zsh", cwd = "~", atPrompt = true)))
        assertEquals("Close work?", closeQuestion(shell, CloseTarget.Tab("session:s", "window:w")))
        assertEquals("Close work? It is marked unread, and its shell will end.",
            closeQuestion(shell, CloseTarget.Tab("session:s", "window:w")) { UnreadOutput(marked = true) })
    }
}
