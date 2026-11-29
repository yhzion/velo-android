package io.github.yhzion.velo

import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The watched panes of a remote change with its sessions' structure, not with what their tabs are saying. */
class PaneStructureTest {
    private val tab = TabInfo(id = "t1", title = "Building", terminalBlocks = listOf("b1", "b2"))

    @Test
    fun titleChangeKeepsTheStructure() {
        val titled = tab.copy(title = "Testing", statusTitle = "Running tests", statusSummary = "3 of 10", progress = 30, activity = "busy")
        assertEquals(paneStructure(listOf(SessionInfo("s", label = "Work", tabs = listOf(tab)))), paneStructure(listOf(SessionInfo("s", label = "Work", tabs = listOf(titled)))))
    }

    @Test
    fun tabChangeIsAnotherStructure() {
        val before = paneStructure(listOf(SessionInfo("s", tabs = listOf(tab))))
        assertFalse(before == paneStructure(listOf(SessionInfo("s", tabs = listOf(tab, TabInfo(id = "t2"))))))
        assertFalse(before == paneStructure(listOf(SessionInfo("s", tabs = emptyList()))))
    }

    @Test
    fun blockChangeIsAnotherStructure() {
        val before = paneStructure(listOf(SessionInfo("s", tabs = listOf(tab))))
        assertFalse(before == paneStructure(listOf(SessionInfo("s", tabs = listOf(tab.copy(terminalBlocks = listOf("b1")))))))
        assertFalse(before == paneStructure(listOf(SessionInfo("s", tabs = listOf(tab.copy(terminalBlocks = listOf("b2", "b1", "b3")))))))
    }

    @Test
    fun sessionChangeIsAnotherStructure() {
        val before = paneStructure(listOf(SessionInfo("s", tabs = listOf(tab))))
        assertFalse(before == paneStructure(listOf(SessionInfo("s", label = "Renamed", tabs = listOf(tab)), SessionInfo("s2", tabs = null))))
        assertFalse(before == paneStructure(listOf(SessionInfo("s", tabs = null))))
        assertFalse(paneStructure(emptyList()) == before)
        assertEquals(before, paneStructure(listOf(SessionInfo("s", tabs = listOf(tab.copy(title = "Other"))))))
    }

    @Test
    fun tabsMapCoversEveryTerminalBlockAndKeptUnknownSessions() {
        val kept = mapOf(PaneAddress("u", "t", "b") to ("u" to "t"))
        val tabs = paneTabs(listOf(SessionInfo("s", tabs = listOf(tab)), SessionInfo("u", tabs = null), SessionInfo("gone", tabs = listOf(TabInfo(id = "x")))), kept)
        assertEquals(setOf(PaneAddress("s", "t1", "b1"), PaneAddress("s", "t1", "b2"), PaneAddress("u", "t", "b")), tabs.keys)
        assertEquals("s" to "t1", tabs[PaneAddress("s", "t1", "b2")])
        assertEquals("u" to "t", tabs[PaneAddress("u", "t", "b")])
        assertNull(tabs[PaneAddress("gone", "x", "b")])
    }

    @Test
    fun labelIsReadFromTheCurrentState() {
        val sessions = listOf(SessionInfo("s", label = "Work", tabs = listOf(tab)))
        assertEquals("Rex · Work · Building", paneLabel("Rex", sessions, "s" to "t1"))
        val renamed = listOf(SessionInfo("s", label = "Work", tabs = listOf(tab.copy(title = "Deploying"))))
        assertEquals("Rex · Work · Deploying", paneLabel("Rex", renamed, "s" to "t1"))
        assertNull(paneLabel("Rex", emptyList(), "s" to "t1"))
    }
}
