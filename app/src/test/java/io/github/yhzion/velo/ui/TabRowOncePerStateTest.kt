package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.core.steady
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A tab's row is derived once per state (#358). The sidebar, the Activity list ([observeActivity]), the wheel and the
 * palette each ask for the rows of the state they read; within one state they all get the same row for a tab. A new
 * state derives its own, and the arguments a row is derived with ([shown], its session) tell its rows apart.
 */
class TabRowOncePerStateTest {
    private val shell = TabInfo("window:a", block = "block:a", title = "alice@mac:~", program = "zsh", cwd = "~")
    private val agent = TabInfo("window:b", icon = "claude", panes = 2, active = true, block = "block:b",
        title = "claude", program = "node", cwd = "~/src/app", activity = "working")
    private val notes = TabInfo("window:x", "notes", block = "block:x", title = "vim notes", program = "vim", cwd = "~/notes")
    /** Two sessions, the first the one the panes show, with its second tab the shown one. */
    private val state = UiState(status = "connected",
        sessions = listOf(SessionInfo("s", "work", listOf(shell, agent)), SessionInfo("other", "other", listOf(notes))),
        session = "s", window = "window:b", focused = "block:b",
        windows = listOf(
            WindowInfo("window:a", layout = LayoutNode(block = "block:a")),
            WindowInfo("window:b", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:b"), second = LayoutNode(block = "block:c"))),
        ),
        blocks = mapOf(
            "block:a" to BlockInfo(title = "alice@mac:~", program = "zsh", cwd = "~"),
            "block:b" to BlockInfo(title = "claude", program = "node", cwd = "~/src/app", activity = "working"),
            "block:c" to BlockInfo(title = "logs", program = "tail", cwd = "/var/log"),
        ),
    )

    private fun rows(s: UiState, active: Boolean = true, filter: Boolean = false) =
        sessionGroups(s, active, emptySet(), filter, "").flatMap { it.rows }

    @Test
    fun theSidebarListsTheSameRowsOfAStateHoweverOftenItAsks() {
        val first = rows(state)
        assertEquals(listOf("window:a", "window:b", "window:x"), first.map { it.tab })
        first.zip(rows(state)).forEach { (a, b) -> assertSame(a, b) }
        // The filtered list (the Activity filter, a query) shows fewer rows, of the same instances.
        rows(state, filter = true).forEach { assertSame(it, first.first { other -> other.tab == it.tab }) }
    }

    @Test
    fun theActivityListAndThePaletteGetTheSidebarsRows() {
        val listed = rows(state)
        assertSame(listed[0], tabOf(state, "s", "window:a"))
        assertSame(listed[1], tabOf(state, "s", "window:b"))
        assertSame(listed[2], tabOf(state, "other", "window:x"))
        // The Activity list reads a remote as one whose panes are not shown: a row that is not the shown one is
        // the same row either way.
        val unshown = rows(state, active = false)
        assertSame(listed[0], unshown[0])
        assertSame(listed[2], unshown[2])
    }

    @Test
    fun theSelectedSessionsWindowsGiveTheWheelAndTheCaptionTheSameRows() {
        val a = state.windows[0]
        val b = state.windows[1]
        assertSame(a.row(state, "s", false), a.row(state, "s", false))
        // The caption's row of the shown tab ([shownTab]) is the wheel's.
        assertSame(b.row(state, "s", true), shownTab(state))
        assertEquals(b.row(state, "s", true).name, tabTitle(state, b))
    }

    @Test
    fun aPaneRowIsDerivedOnceToo() {
        val b = state.windows[1]
        assertSame(b.paneRow(state, "s", "block:c"), b.paneRow(state, "s", "block:c"))
        assertNotSame(b.paneRow(state, "s", "block:b"), b.paneRow(state, "s", "block:c"))
    }

    @Test
    fun differentArgumentsAreDifferentRows() {
        val a = state.windows[0]
        val hidden = a.row(state, "s", false)
        assertNotSame(hidden, a.row(state, "s", true))
        assertEquals(hidden.copy(shown = true), a.row(state, "s", true))
        assertNotSame(hidden, a.row(state, "other", false))
        // The tab of a session's list and the window of the selected session are read from different places.
        assertNotSame(hidden, tabOf(state, "s", "window:a"))
    }

    @Test
    fun aNewStateDerivesItsRowsAnew() {
        val before = rows(state)
        // Even a copy that changed nothing: the memo is not carried over to a state it was not derived from.
        rows(state.copy()).zip(before).forEach { (a, b) -> assertNotSame(a, b) }
        assertEquals(before, rows(state.copy()))
        // The steady state has other titles, and rows of its own.
        val steady = state.steady()
        rows(steady).zip(before).forEach { (a, b) -> assertNotSame(a, b) }
        assertEquals("zsh", rows(steady)[0].name)
        assertEquals(before[0].name, rows(state)[0].name)
    }
}
