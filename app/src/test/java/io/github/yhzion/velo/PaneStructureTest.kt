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
    fun automaticAlertUsesLatestKnownTitleWhileTabsAreUnknown() {
        val targets = PaneAlertTargets("id", PaneAlertStore(FakePrefs())) // No explicit subscription.
        val session = SessionInfo("s", "Work", listOf(tab))
        val b1 = PaneAddress("s", "t1", "b1")
        val b2 = b1.copy(block = "b2")
        val report = PaneReport(b2, id = "job", state = "blocked")
        assertEquals(setOf(b1, b2), targets.update(listOf(session)))
        val renamed = listOf(session.copy(tabs = listOf(tab.copy(title = "Deploying"))))
        assertNull(targets.update(renamed))

        // No report while the new title was live: the fallback cannot depend on a previous alert.
        val unknown = listOf(SessionInfo("s"))
        assertEquals(setOf(b1, b2), targets.update(unknown))
        val alert = targets.receive("Renamed host", unknown, report).single()
        assertEquals(PaneAlertKind.Blocked, alert.kind)
        assertEquals("Renamed host · Work · Deploying", alert.location)
        val stillUnknown = unknown + SessionInfo("new")
        assertEquals(setOf(b1, b2), targets.update(stillUnknown))
        assertEquals("Renamed host · Work · Deploying", targets.receive("Renamed host", stillUnknown, report.copy(target = b1)).single().location)
        assertEquals(emptyList<PaneAlert>(), targets.receive("Rex", stillUnknown, report.copy(target = b1.copy(block = "unseen"))))

        val restored = listOf(session.copy(tabs = listOf(tab.copy(title = "Shipped", terminalBlocks = listOf("b1")))))
        assertEquals(setOf(b1), targets.update(restored))
        val done = report.copy(state = "done")
        assertEquals("Rex · Work · Shipped", targets.receive("Rex", restored, done.copy(target = b1)).single().location)
        assertEquals(emptyList<PaneAlert>(), targets.receive("Rex", restored, done))
    }

    @Test
    fun knownEmptyOrRemovedSessionForgetsAutomaticPanesButNotSubscriptions() {
        val automatic = PaneAddress("s", "t1", "b1")
        val explicit = automatic.copy(block = "b2")
        val session = SessionInfo("s", "Work", listOf(tab))
        val unknown = listOf(session.copy(tabs = null))
        for (absent in listOf(listOf(session.copy(tabs = emptyList())), emptyList())) {
            val store = PaneAlertStore(FakePrefs())
            store.set("id", explicit, "Saved pane", PaneAlertKind.Blocked, true)
            val targets = PaneAlertTargets("id", store)
            val report = PaneReport(automatic, id = "job", state = "blocked")
            targets.update(listOf(session))
            targets.update(unknown)
            assertEquals("Rex · Work · Building", targets.receive("Rex", unknown, report).single().location)
            assertEquals(setOf("job"), store.records("id", automatic).keys)
            assertEquals(setOf(explicit), targets.update(absent))
            assertEquals(emptySet<String>(), store.records("id", automatic).keys)
            assertEquals(emptyList<PaneAlert>(), targets.receive("Rex", absent, report.copy(state = "done")))
            assertEquals(setOf(explicit), targets.update(unknown))
            assertEquals(emptyList<PaneAlert>(), targets.receive("Rex", unknown, report.copy(state = "done")))
            assertEquals("Saved pane", targets.receive("Rex", unknown, report.copy(target = explicit)).single().location)
        }
    }
}
