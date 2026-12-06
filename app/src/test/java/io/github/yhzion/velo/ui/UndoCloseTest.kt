package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notice after a close and the chord that undoes it (#631): what the notice says, and when Ctrl+Shift+Z is taken. */
class UndoCloseTest {
    private val state = UiState(status = "connected", server = "rex", session = "s",
        sessions = listOf(SessionInfo("s", "build", listOf(TabInfo("w1", label = "logs", block = "b1"), TabInfo("w2", label = "w2", block = "b2"))),
            SessionInfo("t", "", listOf(TabInfo("w3")))),
        windows = listOf(WindowInfo("w1", label = "logs", layout = LayoutNode(block = "b1")), WindowInfo("w2", layout = LayoutNode(block = "b2"))),
        window = "w1", focused = "b1", blocks = mapOf("b1" to BlockInfo(title = "logs"), "b2" to BlockInfo(title = "notes")))

    @Test fun theNoticeNamesThePaneTheTabOrTheSession() {
        assertEquals("Closed “logs”.", closedNoticeText(state, CloseTarget.Pane("b1")))
        assertEquals("Closed “notes”.", closedNoticeText(state, CloseTarget.Pane("b2")))
        // The last pane of a tab closes the tab: the tab is named.
        assertEquals("Closed “logs”.", closedNoticeText(state, CloseTarget.LastPane("s", "w1", "b1")))
        assertEquals("Closed “logs”.", closedNoticeText(state, CloseTarget.Tab("s", "w1")))
        assertEquals("Closed session “build”.", closedNoticeText(state, CloseTarget.Session("s")))
    }

    @Test fun whatHasNoNameIsNamedByWhatItIs() {
        assertEquals("Closed “Terminal”.", closedNoticeText(state, CloseTarget.Pane("gone")))
        assertEquals("Closed “tab”.", closedNoticeText(state, CloseTarget.Tab("t", "gone")))
        assertEquals("Closed session “Session”.", closedNoticeText(state, CloseTarget.Session("t")))
    }

    @Test fun theWordsAreTheSameInTheNoticeAndThePalette() {
        assertEquals("Undo Close", UndoCloseCommand)
    }

    @Test fun theChordIsTakenOnlyWhileAnUndoCanBeAskedFor() {
        assertTrue(undoCloseChord(accepting = true, overlayOpen = false, connected = true, available = true))
        // Nothing held for an undo, an overlay open, the remote down, or a workspace that takes no keys: Z is not claimed.
        assertFalse(undoCloseChord(accepting = true, overlayOpen = false, connected = true, available = false))
        assertFalse(undoCloseChord(accepting = true, overlayOpen = true, connected = true, available = true))
        assertFalse(undoCloseChord(accepting = true, overlayOpen = false, connected = false, available = true))
        assertFalse(undoCloseChord(accepting = false, overlayOpen = false, connected = true, available = true))
    }

    @Test fun onlyTheLatestCloseCanSendUndoOrDismissItsNotice() {
        val offers = CloseOffers<Any>()
        val a = Any()
        val b = Any()
        val sent = mutableListOf<Any>()
        offers.closed(a, "first")
        val old = offers.notice!!
        offers.closed(b, "second")
        val current = offers.notice!!
        assertEquals(null, offers.offered(a, true)) // Even if A's server still holds its last close.
        offers.undo(old, true, sent::add)
        offers.dismiss(old)
        assertEquals(current, offers.notice)
        offers.dismiss(current) // Timeout hides the button, not the palette action.
        assertEquals(current, offers.offered(b, true))
        assertEquals(null, offers.offered(b, false))
        offers.undo(current, false, sent::add)
        offers.undo(current, true, sent::add)
        offers.undo(current, true, sent::add)
        assertEquals(listOf(b), sent)
    }

    @Test fun shortcutReleaseCannotUndoOnANewOwnerAndAnUnavailablePressPassesThrough() {
        val shortcut = PaneMenuShortcut()
        var calls = 0
        fun key(action: Int, owner: Any?) = shortcut.dispatch(1, 30L, action, 0, true, false,
            if (owner != null) ({ calls++ }) else null, owner)
        val a = Any()
        assertFalse(key(android.view.KeyEvent.ACTION_DOWN, null))
        assertFalse(key(android.view.KeyEvent.ACTION_UP, a))
        assertTrue(key(android.view.KeyEvent.ACTION_DOWN, a))
        assertTrue(key(android.view.KeyEvent.ACTION_UP, Any()))
        assertEquals(0, calls)
        assertTrue(key(android.view.KeyEvent.ACTION_DOWN, a))
        assertTrue(key(android.view.KeyEvent.ACTION_UP, a))
        assertEquals(1, calls)
    }
}
