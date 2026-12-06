package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Close Other Tabs and Close Other Panes (#663): the menu items and the one question they ask first. */
class CloseOthersTest {
    private fun row(tab: String, name: String, program: String = "zsh", others: List<String?> = emptyList(), minimized: Boolean = false) =
        TabRow("session:s", tab, name, "~", null, program, 1 + others.size, minimized, "idle", "", false, others = others)

    @Test
    fun theTabQuestionNamesEachOtherTabAndWhatStillRunsInThem() {
        assertNull(closeOtherTabsQuestion(emptyList()))
        assertEquals("Close the other tab, “logs”?", closeOtherTabsQuestion(listOf(row("w2", "logs"))))
        assertEquals("Close the 2 other tabs, “logs” and “notes”? vim is still running.",
            closeOtherTabsQuestion(listOf(row("w2", "logs"), row("w3", "notes", program = "vim"))))
        // A shell is not named; a program in another pane of a tab is, once.
        val beside = closeOtherTabsQuestion(listOf(row("w2", "build", program = "bash", others = listOf("cargo", "zsh")), row("w3", "top", program = "htop", others = listOf("cargo"))))!!
        assertEquals("Close the 2 other tabs, “build” and “top”? cargo and htop are still running.", beside)
        assertFalse(beside, beside.contains("bash") || beside.contains("zsh"))
        // Many tabs: the first three by name, then how many more.
        assertEquals("Close the 5 other tabs, “a”, “b”, “c” and 2 more?",
            closeOtherTabsQuestion(listOf("a", "b", "c", "d", "e").map { row("w$it", it) }))
        // Minimized panes run unseen, so they are said.
        assertEquals("Close the other tab, “logs”? Its minimized panes are still running.",
            closeOtherTabsQuestion(listOf(row("w2", "logs", minimized = true))))
        assertEquals("Close the 2 other tabs, “logs” and “notes”? vim is still running, and so are their minimized panes.",
            closeOtherTabsQuestion(listOf(row("w2", "logs", minimized = true), row("w3", "notes", program = "vim"))))
    }

    @Test
    fun aTabNameWithACommaOrAndStaysOneNameInTheQuestion() {
        // Three tabs, not four: each name is quoted whole, as the Undo Close notice quotes a name.
        assertEquals("Close the 3 other tabs, “a, b”, “c and d” and “e”?",
            closeOtherTabsQuestion(listOf(row("w1", "a, b"), row("w2", "c and d"), row("w3", "e"))))
    }

    @Test
    fun thePaneQuestionCountsTheOtherPanesAndNamesTheirProgramsButNotAShell() {
        assertNull(closeOtherPanesQuestion(emptyList()))
        assertEquals("Close the other pane? Its process will end.", closeOtherPanesQuestion(listOf("zsh")))
        assertEquals("Close the other pane? vim is still running.", closeOtherPanesQuestion(listOf("vim")))
        assertEquals("Close the 3 other panes? vim and htop are still running.", closeOtherPanesQuestion(listOf("vim", "zsh", "htop")))
        assertEquals("Close the 2 other panes? Their processes will end.", closeOtherPanesQuestion(listOf("bash", null)))
    }

    @Test
    fun thePaneQuestionSaysHowManyOfThePanesAreMinimized() {
        // A tab with one pane on screen and three minimized shells: nothing on screen shows them, so the question does.
        assertEquals("Close the 3 other panes? 3 of them are minimized, and their processes will end.",
            closeOtherPanesQuestion(listOf("zsh", "zsh", "bash"), minimized = 3))
        assertEquals("Close the 2 other panes? vim is still running, and 1 of them is minimized.",
            closeOtherPanesQuestion(listOf("vim", "zsh"), minimized = 1))
        assertEquals("Close the other pane? It is minimized, and its process will end.", closeOtherPanesQuestion(listOf("zsh"), minimized = 1))
        assertEquals("Close the other pane? htop is still running, and it is minimized.", closeOtherPanesQuestion(listOf("htop"), minimized = 1))
    }

    private val tabs = listOf(
        TabInfo("w1", label = "work", panes = 1, program = "zsh", block = "block:w1"),
        TabInfo("w2", label = "logs", panes = 1, program = "tail", block = "block:w2", active = true),
        TabInfo("w3", label = "notes", panes = 1, program = "vim", block = "block:w3"),
    )
    private val listed = UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("session:s", "s", tabs), SessionInfo("session:t", "t", tabs.take(1))))

    @Test
    fun theTabDialogAsksAboutEveryTabOfTheSessionButTheKeptOne() {
        val question = closeQuestion(listed, CloseTarget.OtherTabs("session:s", "w2"))!!
        assertEquals("Close the 2 other tabs, “work” and “notes”? vim is still running.", question)
        // The kept tab is neither named nor its program said.
        assertFalse(question, question.contains("logs") || question.contains("tail"))
        // Nothing to ask about, and the dialog ends: the kept tab went, it is the only one, or the remote is down.
        assertNull(closeQuestion(listed, CloseTarget.OtherTabs("session:s", "gone")))
        assertNull(closeQuestion(listed, CloseTarget.OtherTabs("session:t", "w1")))
        assertNull(closeQuestion(listed.copy(status = "reconnecting"), CloseTarget.OtherTabs("session:s", "w2")))
    }

    private val shown = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:1"),
        second = LayoutNode(dir = "column", first = LayoutNode(block = "block:2"), second = LayoutNode(block = "block:3"))),
        minimized = true, minimizedBlocks = listOf("block:4"))
    private val panes = UiState(status = "connected", sessions = listOf(SessionInfo("session:s", "s")), session = "session:s",
        windows = listOf(shown, WindowInfo("other", layout = LayoutNode(block = "block:9"))), window = "w", focused = "block:1", blocks = mapOf(
            "block:1" to BlockInfo(program = "zsh"),
            "block:2" to BlockInfo(program = "python3"),
            "block:3" to BlockInfo(program = "/bin/zsh"),
            "block:4" to BlockInfo(program = "less"),
            "block:9" to BlockInfo(program = "top"),
        ))

    @Test
    fun thePaneDialogCountsTheTabsOtherPanesMinimizedOnesTooAndNotOtherTabs() {
        // The kept pane's shell, the other shell and the other tab's program are not named; the minimized pane is
        // counted and said.
        assertEquals("Close the 3 other panes? python3 and less are still running, and 1 of them is minimized.",
            closeQuestion(panes, CloseTarget.OtherPanes("session:s", "w", "block:1")))
        assertEquals("Close the 3 other panes? less is still running, and 1 of them is minimized.",
            closeQuestion(panes, CloseTarget.OtherPanes("session:s", "w", "block:2")))
        // The kept pane is the minimized one: the others are all on screen.
        assertEquals("Close the 3 other panes? python3 is still running.",
            closeQuestion(panes, CloseTarget.OtherPanes("session:s", "w", "block:4")))
        // A pane no longer in the tab, a tab of one pane, another session, a lost connection: nothing is asked.
        assertNull(closeQuestion(panes, CloseTarget.OtherPanes("session:s", "w", "block:9")))
        assertNull(closeQuestion(panes, CloseTarget.OtherPanes("session:s", "other", "block:9")))
        assertNull(closeQuestion(panes, CloseTarget.OtherPanes("session:x", "w", "block:1")))
        assertNull(closeQuestion(panes.copy(status = "reconnecting"), CloseTarget.OtherPanes("session:s", "w", "block:1")))
    }

    @Test
    fun closingTheOtherTabsChangesThePanesOnlyWhenTheShownTabIsNotTheKeptOne() {
        val state = listed.copy(session = "session:s", window = "w2")
        assertFalse(closeChangesThePanes(state, active = true, CloseTarget.OtherTabs("session:s", "w2")))
        assertTrue(closeChangesThePanes(state, active = true, CloseTarget.OtherTabs("session:s", "w1")))
        assertFalse(closeChangesThePanes(state, active = true, CloseTarget.OtherTabs("session:t", "w1")))
        assertTrue(closeChangesThePanes(panes, active = true, CloseTarget.OtherPanes("session:s", "w", "block:1")))
    }

    @Test
    fun theTabMenuListsCloseOtherTabsAfterCloseTabAndGreysItOutWithNothingElseOrNoConnection() {
        val menu = tabMenu(true, true, true, others = true)
        assertEquals(listOf(TabAction.Close, TabAction.CloseOthers), menu.takeLast(2).map { it.action })
        assertEquals(MenuItem(TabAction.CloseOthers, "Close Other Tabs"), menu.last())
        assertFalse(tabMenu(true, true, true, others = false).single { it.action == TabAction.CloseOthers }.enabled)
        assertFalse(tabMenu(false, true, true, others = true).single { it.action == TabAction.CloseOthers }.enabled)
        assertTrue(tabMenu(true, true, true).none { it.action == TabAction.CloseOthers })
    }

    @Test
    fun thePaneMenuListsCloseOtherPanesAfterTheCloseAndGreysItOutWithNothingElseOrNoConnection() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 2, otherPanes = 1)
        assertEquals(listOf(PaneAction.Close, PaneAction.CloseOthers), menu.takeLast(2).map { it.action })
        assertEquals(MenuItem(PaneAction.CloseOthers, "Close Other Panes"), menu.last())
        assertFalse(paneMenu(false, false, 1, otherPanes = 0).single { it.action == PaneAction.CloseOthers }.enabled)
        assertFalse(paneMenu(false, false, 2, connected = false, otherPanes = 1).single { it.action == PaneAction.CloseOthers }.enabled)
        // The one pane on screen of a tab with minimized panes cannot close its tab, but can close those.
        val alone = paneMenu(false, false, 1, minimized = true, otherPanes = 1)
        assertTrue(alone.none { it.action == PaneAction.Close })
        assertTrue(alone.single { it.action == PaneAction.CloseOthers }.enabled)
        assertTrue(paneMenu(false, false, 2).none { it.action == PaneAction.CloseOthers })
    }

    @Test
    fun theOtherPanesAreTheTabsDrawnAndMinimizedPanesButTheKeptOne() {
        assertEquals(listOf("block:2", "block:3", "block:4"), otherPanes(shown, "block:1"))
        assertEquals(listOf("block:1", "block:2", "block:3"), otherPanes(shown, "block:4"))
        assertNull(otherPanes(shown, "block:9"))
        assertEquals(listOf("w1", "w3"), otherTabs(listed, "session:s", "w2")!!.map { it.tab })
        assertNull(otherTabs(listed, "session:s", "gone"))
    }

    @Test
    fun closingOneOtherTabOrPaneOffersItsUndoAsItsOwnCloseWouldButClosingSeveralOffersNone() {
        // Session t's tabs: work and logs. Keeping work closes logs alone, named as Close Tab names it.
        val two = listed.copy(sessions = listOf(SessionInfo("session:t", "t", tabs.take(2))))
        assertEquals("Closed “logs”.", closedNoticeText(two, CloseTarget.OtherTabs("session:t", "w1")))
        assertEquals(closedNoticeText(two, CloseTarget.Tab("session:t", "w2")), closedNoticeText(two, CloseTarget.OtherTabs("session:t", "w1")))
        // Two other tabs: an undo would bring back only the last, so none is offered.
        assertNull(closedNoticeText(listed, CloseTarget.OtherTabs("session:s", "w2")))
        // A tab of two panes: keeping one closes the other alone, named as Close Pane names it.
        val pair = UiState(status = "connected", sessions = listOf(SessionInfo("session:s", "s")), session = "session:s", window = "w",
            windows = listOf(WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:1"), second = LayoutNode(block = "block:2")))),
            blocks = mapOf("block:1" to BlockInfo(title = "logs"), "block:2" to BlockInfo(title = "notes")))
        assertEquals("Closed “notes”.", closedNoticeText(pair, CloseTarget.OtherPanes("session:s", "w", "block:1")))
        assertEquals(closedNoticeText(pair, CloseTarget.Pane("block:2")), closedNoticeText(pair, CloseTarget.OtherPanes("session:s", "w", "block:1")))
        // Three other panes (one minimized): none.
        assertNull(closedNoticeText(panes, CloseTarget.OtherPanes("session:s", "w", "block:1")))
        // Nothing else, or the kept one gone: nothing closes, and nothing is offered.
        assertNull(closedNoticeText(listed, CloseTarget.OtherTabs("session:t", "w1")))
        assertNull(closedNoticeText(pair, CloseTarget.OtherPanes("session:s", "w", "block:9")))
    }
}
