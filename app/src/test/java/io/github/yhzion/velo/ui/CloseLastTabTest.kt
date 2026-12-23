package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Closing a session's last tab closes the session, asked about as a session, when Session on last tab closed says so (#661). */
class CloseLastTabTest {
    private val work = WindowInfo("window:w", layout = LayoutNode(block = "block:1"))
    private val logs = WindowInfo("window:x", layout = LayoutNode(block = "block:2"))
    // The selected session, whose tabs the state's top level holds: one shell tab.
    private val oneTab = UiState(status = "connected", sessions = listOf(SessionInfo("session:s", "build")), session = "session:s",
        windows = listOf(work), window = work.id, focused = "block:1", blocks = mapOf(
            "block:1" to BlockInfo(title = "work", program = "zsh", cwd = "~", atPrompt = true),
            "block:2" to BlockInfo(title = "logs", program = "zsh", cwd = "~", atPrompt = true),
        ))
    // Another device added a tab.
    private val twoTabs = oneTab.copy(windows = listOf(work, logs))

    @Test
    fun keepingTheSessionClosesTheLastShellTabAtOnce() {
        val target = tabCloseTarget(oneTab, "session:s", work.id, LastTabClose.KeepSession)
        assertEquals(CloseTarget.Tab("session:s", work.id), target)
        // As on the base: a tab with only a shell and nothing unread is not asked about.
        assertFalse(closeAsks(ConfirmClose.Automatic, oneTab, target, ActivityReadState()))
    }

    @Test
    fun closingTheSessionAsksTheSessionsQuestionWhichFollowsTheState() {
        val target = tabCloseTarget(oneTab, "session:s", work.id, LastTabClose.CloseSession)
        // Confirming closes the session, not the tab.
        assertEquals(CloseTarget.Session("session:s"), target)
        assertEquals("Close build? 1 tab will end.", closeQuestion(oneTab, target))
        // The question shown while another device adds a tab names both.
        assertEquals("Close build? 2 tabs will end.", closeQuestion(twoTabs, target))
    }

    @Test
    fun closingOneOfTwoTabsFollowsTheTabRules() {
        val target = tabCloseTarget(twoTabs, "session:s", work.id, LastTabClose.CloseSession)
        assertEquals(CloseTarget.Tab("session:s", work.id), target)
        assertFalse(closeAsks(ConfirmClose.Automatic, twoTabs, target, ActivityReadState()))
    }

    @Test
    fun aSessionNotShownReadsItsOwnListOfTabs() {
        val other = oneTab.copy(sessions = oneTab.sessions + SessionInfo("session:t", "", listOf(TabInfo("window:t1"))))
        assertEquals(CloseTarget.Session("session:t"), tabCloseTarget(other, "session:t", "window:t1", LastTabClose.CloseSession))
        assertEquals("Close Session? 1 tab will end.", closeQuestion(other, CloseTarget.Session("session:t")))

        val grown = other.copy(sessions = oneTab.sessions + SessionInfo("session:t", "", listOf(TabInfo("window:t1"), TabInfo("window:t2"))))
        assertEquals(CloseTarget.Tab("session:t", "window:t1"), tabCloseTarget(grown, "session:t", "window:t1", LastTabClose.CloseSession))
    }

    @Test
    fun aSessionWhoseTabsAreNotKnownOrWhoseOnlyTabIsAnotherKeepsTheTab() {
        // Not shown, and no list of its own: nothing says the tab is its last one.
        val unknown = oneTab.copy(sessions = oneTab.sessions + SessionInfo("session:t", "t"))
        assertEquals(CloseTarget.Tab("session:t", "window:t1"), tabCloseTarget(unknown, "session:t", "window:t1", LastTabClose.CloseSession))
        // A row that is gone: the session's only tab now is another one, which this close must not end.
        val replaced = oneTab.copy(windows = listOf(logs), window = logs.id)
        assertEquals(CloseTarget.Tab("session:s", work.id), tabCloseTarget(replaced, "session:s", work.id, LastTabClose.CloseSession))
    }
}
