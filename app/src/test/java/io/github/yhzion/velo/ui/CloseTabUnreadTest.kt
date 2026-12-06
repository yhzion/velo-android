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

/** A tab that may hold output nobody has read is asked about before it closes, and the question names what ends (#649). */
class CloseTabUnreadTest {
    private val lead = PaneAddress("session:s", "window:w", "block:1")
    private val shellTab = TabRow(lead.session, lead.window, "work", "~", "zsh", "zsh", 1, false, "idle", "", false,
        block = lead.block, terminalBlocks = listOf(lead.block))

    @Test
    fun aShellTabMarkedUnreadAsksAndClosesAtOnceOnceRead() {
        val read = ActivityReadState()
        assertNull(closeTabQuestion(shellTab, read, connected = true))

        read.manual.mark(UnreadTarget(shellTab.session, shellTab.tab))
        assertEquals("Close work? It is marked unread, and its shell will end.", closeTabQuestion(shellTab, read, connected = true))

        // Seeing the tab takes the mark away: the same tab closes at once again.
        read.manual.visit(UnreadTarget(shellTab.session, shellTab.tab))
        assertNull(closeTabQuestion(shellTab, read, connected = true))
    }

    @Test
    fun aMarkOnOneOfItsPanesCountsAndAMarkOnAnotherTabDoesNot() {
        val read = ActivityReadState()
        read.manual.mark(UnreadTarget(shellTab.session, "window:other"))
        assertNull(closeTabQuestion(shellTab, read, connected = true))

        read.manual.mark(UnreadTarget(shellTab.session, shellTab.tab, lead.block))
        assertEquals("Close work? It is marked unread, and its shell will end.", closeTabQuestion(shellTab, read, connected = true))
    }

    @Test
    fun aShellTabWithAnUnansweredReportAsks() {
        val read = ActivityReadState()
        read.update(lead, mapOf("turn" to SeenReport("blocked", "2026-12-06T01:00:00Z", kind = "question")))
        assertEquals("Close work? It is waiting for an answer, and its shell will end.", closeTabQuestion(shellTab, read, connected = true))

        // The report is answered: nothing is unread any more.
        read.update(lead, mapOf("turn" to SeenReport("working", "2026-12-06T01:00:05Z")))
        assertNull(closeTabQuestion(shellTab, read, connected = true))
    }

    @Test
    fun aReportTheTabWasSeenWithStillWaitsForAnAnswer() {
        val read = ActivityReadState()
        read.show(1, mapOf(lead to null))
        read.update(lead, mapOf("turn" to SeenReport("blocked", "2026-12-06T01:00:00Z")))
        read.hide(1)
        // Seen, but nobody answered: the lead pane still waits.
        assertEquals("Close work? It is waiting for an answer, and its shell will end.",
            closeTabQuestion(shellTab.copy(activity = "blocked", indicator = TabIndicator.Waiting), read, connected = true))
    }

    @Test
    fun bothReasonsAreSaidTogether() {
        assertEquals("Close work? It is marked unread and waiting for an answer, and its shell will end.",
            closeTabQuestion("work", "zsh", panes = 1, minimized = false, unread = UnreadOutput(marked = true, waiting = true)))
        assertNull(closeTabQuestion("work", "zsh", panes = 1, minimized = false, unread = UnreadOutput()))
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
            blocks = mapOf("block:1" to BlockInfo(title = "work", program = "zsh", cwd = "~")))
        assertEquals("Close work?", closeQuestion(shell, CloseTarget.Tab("session:s", "window:w")))
        assertEquals("Close work? It is marked unread, and its shell will end.",
            closeQuestion(shell, CloseTarget.Tab("session:s", "window:w")) { UnreadOutput(marked = true) })
    }
}
