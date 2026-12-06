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

    @Test fun theChordNeedsAnOfferAndAnUncoveredConnection() {
        assertTrue(undoCloseChord(overlayOpen = false, connected = true, available = true))
        assertFalse(undoCloseChord(overlayOpen = false, connected = true, available = false))
        assertFalse(undoCloseChord(overlayOpen = true, connected = true, available = true))
        assertFalse(undoCloseChord(overlayOpen = false, connected = false, available = true))
    }

    @Test fun rejectedLastPaneLeavesTheOriginalOfferAndStaleStateNeverEnablesTheReplacement() {
        val offers = CloseOffers<Any>()
        val conn = Any()
        val a = offers.closed(conn, 11, "A")!!
        offers.settled(conn, 11, 11, 11)
        assertEquals(null, offers.closed(conn, 0, "B"))
        assertEquals(a, offers.offered(conn, 11))
        val b = offers.closed(conn, 12, "B")!!
        assertEquals(null, offers.offered(conn, 11)) // Main thread hasn't received B's state yet.
        val sent = mutableListOf<Long>()
        fun send(owner: Any, id: Long) { assertEquals(conn, owner); sent += id }
        offers.settled(conn, 12, 12, 12)
        offers.undo(a, 12, ::send)
        offers.undo(b, 11, ::send)
        assertEquals(b, offers.offered(conn, 12))
        offers.undo(b, 12, ::send)
        offers.undo(b, 12, ::send)
        assertEquals(listOf(12L), sent)
    }

    @Test fun serverRefusalRestoresOnlyTheConfirmedPredecessor() {
        val offers = CloseOffers<Any>()
        val owner = Any()
        val a = offers.closed(owner, 8, "A")!!
        offers.closed(owner, 9, "B")
        offers.settled(owner, 8, 8, 8) // Delayed state from before B was sent.
        assertEquals(null, offers.offered(owner, 8))
        assertEquals(null, offers.offered(owner, 9))
        offers.settled(owner, 9, 8, 8)
        assertEquals(a, offers.offered(owner, 8))
        assertEquals(null, offers.offered(owner, 9))
    }

    @Test fun aNewRemoteWithTheSameReceiptSupersedesTheFirst() {
        val offers = CloseOffers<Any>()
        val a = Any()
        val b = Any()
        val old = offers.closed(a, 1, "first")!!
        offers.settled(a, 1, 1, 1)
        val current = offers.closed(b, 1, "second")!!
        assertEquals(null, offers.offered(a, 1))
        offers.undo(old, 1) { _, _ -> error("undo on previous remote") }
        offers.settled(b, 1, 1, 1)
        assertEquals(current, offers.offered(b, 1))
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
