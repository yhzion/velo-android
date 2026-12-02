package io.github.yhzion.velo

import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.MonitorDestination
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Project monitor's open action ([MonitorOpening], [followMonitorRoute]): what it checks before anything is selected, the steps it takes
 * toward a tab or a pane with the ops the user's own navigation sends, and that an open which was replaced or closed
 * changes nothing when its answers come late.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MonitorRouteTest {
    private fun split(a: String, b: String) = LayoutNode(dir = "row", first = LayoutNode(block = a), second = LayoutNode(block = b))

    /** Session s1 shows tab t1 (panes a and b, a focused) beside t2 (pane c); session s2, not attached, holds u1. */
    private val shown = UiState(status = "connected", server = "blue-host", session = "s1", window = "t1", focused = "a",
        sessions = listOf(SessionInfo("s1", "Alpha", listOf(TabInfo("t1"), TabInfo("t2"))), SessionInfo("s2", "Beta", listOf(TabInfo("u1")))),
        windows = listOf(WindowInfo("t1", layout = split("a", "b")), WindowInfo("t2", layout = LayoutNode(block = "c"))))

    /** Session s2 once its attach answer came: u1 with panes d (focused) and e. */
    private val inBeta = shown.copy(session = "s2", window = "u1", focused = "d", windows = listOf(WindowInfo("u1", layout = split("d", "e"))))

    /** Session s2 just selected: the core cleared its view until the attach answer. */
    private val selectingBeta = shown.copy(session = "s2", window = null, focused = null, windows = emptyList())

    private fun tab(session: String, tab: String) = MonitorDestination("blue", session, tab)
    private fun pane(session: String, tab: String, pane: String) = MonitorDestination("blue", session, tab, pane)

    @Test fun checksTheRemoteSessionAndTabBeforeAnythingIsSelected() {
        assertEquals(MonitorMiss.RemoteGone, tab("s1", "t1").precheck(null))
        assertEquals(MonitorMiss.Offline, tab("s1", "t1").precheck(shown.copy(status = "connecting")))
        assertEquals(MonitorMiss.SessionGone, tab("s9", "t1").precheck(shown))
        assertEquals(MonitorMiss.TabGone, tab("s2", "u9").precheck(shown))
        // The shown session's view is newer than its row: a tab just closed there is gone, though the row still lists it.
        assertEquals(MonitorMiss.TabGone, tab("s1", "t2").precheck(shown.copy(windows = shown.windows.take(1))))
        assertNull(tab("s2", "u1").precheck(shown))
        // A pane is not checked here: one that is gone leaves its tab.
        assertNull(pane("s1", "t2", "gone").precheck(shown))
        // A session whose tabs are not known yet is checked by the route once it shows.
        assertNull(tab("s2", "u9").precheck(shown.copy(sessions = listOf(shown.sessions[0], SessionInfo("s2")))))
    }

    @Test fun aTabIsSelectedInItsSessionAndKeepsThePaneItsTabHasFocused() {
        val beta = tab("s2", "u1")
        assertEquals(MonitorStep.SelectTab, beta.step(shown))
        assertEquals(MonitorCommand("selectWindow", listOf("session" to "s2", "window" to "u1")), monitorCommand(beta, MonitorStep.SelectTab, shown))
        // Nothing is decided while the session's tabs are not known.
        assertEquals(MonitorStep.Wait, beta.step(selectingBeta))
        assertNull(monitorCommand(beta, MonitorStep.Wait, selectingBeta))
        // The attach answer may show the session's previous tab before the selection lands: it is asked for again.
        val previous = inBeta.copy(window = "u0", windows = inBeta.windows + WindowInfo("u0", layout = LayoutNode(block = "z")))
        assertEquals(MonitorStep.SelectTab, beta.step(previous))
        // Shown: pane d keeps the focus, and no focus op is asked for.
        assertEquals(MonitorStep.Ready, beta.step(inBeta))
        assertNull(monitorCommand(beta, MonitorStep.Ready, inBeta))
    }

    @Test fun aPaneOnAnotherTabOrSessionIsShownThenFocused() {
        val c = pane("s1", "t2", "c")
        assertEquals(MonitorStep.SelectTab, c.step(shown))
        assertEquals(MonitorStep.Ready, c.step(shown.copy(window = "t2", focused = "c")))
        val e = pane("s2", "u1", "e")
        assertEquals(MonitorStep.SelectTab, e.step(shown))
        assertEquals(MonitorStep.Wait, e.step(selectingBeta))
        assertEquals(MonitorStep.Focus, e.step(inBeta))
        assertEquals(MonitorCommand("focus", listOf("block" to "e")), monitorCommand(e, MonitorStep.Focus, inBeta))
        assertEquals(MonitorStep.Ready, e.step(inBeta.copy(focused = "e")))
    }

    @Test fun aMinimizedPaneComesBackAndAZoomOnAnotherPaneEnds() {
        val e = pane("s2", "u1", "e")
        val minimized = inBeta.copy(windows = listOf(WindowInfo("u1", layout = LayoutNode(block = "d"), minimized = true,
            minimizedBlocks = listOf("e"), minimizedLayers = listOf(listOf("e")))))
        assertEquals(MonitorStep.Restore, e.step(minimized))
        // What its capsule sends: the whole window back, on top and focused.
        assertEquals(MonitorCommand("restorePane", listOf("session" to "s2", "window" to "u1", "block" to "e", "focus" to true)),
            monitorCommand(e, MonitorStep.Restore, minimized))
        val zoomed = inBeta.copy(windows = listOf(WindowInfo("u1", layout = split("d", "e"), zoomed = "d")))
        assertEquals(MonitorStep.Unzoom, e.step(zoomed))
        assertEquals(MonitorCommand("unzoom", listOf("block" to "d")), monitorCommand(e, MonitorStep.Unzoom, zoomed))
        // The pane that fills its tab is shown as it is.
        assertEquals(MonitorStep.Ready, pane("s2", "u1", "d").step(zoomed))
    }

    @Test fun aPaneThatIsGoneLeavesItsTabWithTheTabsOwnFocus() {
        val gone = pane("s1", "t2", "gone")
        assertEquals(MonitorStep.SelectTab, gone.step(shown))
        val onT2 = shown.copy(window = "t2", focused = "c")
        assertEquals(MonitorStep.Ready, gone.step(onT2))
        // Not the pane focused before the open either: no focus op at all.
        assertNull(monitorCommand(gone, gone.step(onT2), onT2))
    }

    @Test fun aTabSessionOrConnectionThatGoesOnTheWayEndsTheRoute() {
        assertEquals(MonitorStep.TabGone, pane("s2", "u9", "e").step(inBeta))
        assertEquals(MonitorStep.SessionGone, tab("s3", "x").step(shown))
        assertEquals(MonitorStep.Offline, tab("s2", "u1").step(inBeta.copy(status = "disconnected")))
        assertEquals(MonitorMiss.TabGone, monitorMiss(MonitorStep.TabGone))
        assertEquals(MonitorMiss.SessionGone, monitorMiss(MonitorStep.SessionGone))
        assertEquals(MonitorMiss.Offline, monitorMiss(MonitorStep.Offline))
        assertEquals(MonitorMiss.Timeout, monitorMiss(null))
        assertNull(monitorMiss(MonitorStep.Ready))
    }

    @Test fun followsAPaneInAnotherSessionThroughTheCoresLateAnswers() = runTest {
        val e = pane("s2", "u1", "e")
        val live = MutableStateFlow(shown)
        val sent = mutableListOf<String>()
        val end = followMonitorRoute(live.map { e.step(it) }.distinctUntilChanged()) { step ->
            val command = monitorCommand(e, step, live.value) ?: return@followMonitorRoute
            sent += command.op
            when (command.op) {
                // As the core does: the session at once with its view cleared, its tabs a while later.
                "selectWindow" -> {
                    live.value = selectingBeta
                    launch { delay(300); live.value = inBeta }
                }
                "focus" -> launch { delay(50); live.value = inBeta.copy(focused = "e") }
                else -> {}
            }
        }
        assertEquals(MonitorStep.Ready, end)
        assertEquals(listOf("selectWindow", "focus"), sent)
    }

    @Test fun aRouteThatNeverArrivesEndsAfterItsWait() = runTest {
        val live = MutableStateFlow(selectingBeta)
        val start = currentTime
        assertNull(followMonitorRoute(live.map { tab("s2", "u1").step(it) }.distinctUntilChanged()) {})
        assertEquals(MonitorOpenTimeoutMs, currentTime - start)
    }

    @Test fun aRouteThatWasReplacedSendsNothingWhenItsAnswersComeLate() = runTest {
        val e = pane("s2", "u1", "e")
        val live = MutableStateFlow(shown)
        val sent = mutableListOf<String>()
        val route = launch {
            followMonitorRoute(live.map { e.step(it) }.distinctUntilChanged()) { step ->
                monitorCommand(e, step, live.value)?.let { sent += it.op }
            }
        }
        runCurrent()
        assertEquals(listOf("selectWindow"), sent)
        // A newer tap, or the monitor's close, cancels it; then the attach answer comes.
        route.cancel()
        live.value = inBeta
        advanceUntilIdle()
        assertEquals(listOf("selectWindow"), sent)
    }

    @Test fun onlyTheLastOpenEndsAndItsMissStaysInTheMonitor() {
        val opening = MonitorOpening()
        val first = opening.open(tab("s1", "t2"), "Blue", null)!!
        val second = opening.open(pane("s2", "u1", "e"), "Blue", null)!!
        assertSame(second, opening.request)
        // The first route's late end, shown or missed, changes nothing: no note, and the second still runs.
        assertFalse(opening.finish(first, null))
        assertFalse(opening.finish(first, MonitorMiss.TabGone))
        assertSame(second, opening.request)
        assertNull(opening.note)
        assertTrue(opening.finish(second, MonitorMiss.TabGone))
        assertNull(opening.request)
        assertEquals("That tab is no longer open on Blue.", opening.note?.text)
        // A later open starts without the note.
        opening.open(tab("s1", "t1"), "Blue", null)
        assertNull(opening.note)
    }

    @Test fun aCheckThatFailsSelectsNothingAndEndsTheOpenBeforeIt() {
        val opening = MonitorOpening()
        val running = opening.open(tab("s1", "t2"), "Blue", null)!!
        assertNull(opening.open(tab("s9", "x"), "Blue", MonitorMiss.SessionGone))
        assertNull(opening.request)
        assertEquals("That session is no longer open on Blue.", opening.note?.text)
        assertFalse(opening.finish(running, null))
        // The same miss again is a new note, which a screen reader reads again; the old note's time ends nothing.
        val note = opening.note!!
        opening.open(tab("s9", "x"), "Blue", MonitorMiss.SessionGone)
        assertNotSame(note, opening.note)
        opening.expire(note)
        assertNotNull(opening.note)
        opening.expire(opening.note!!)
        assertNull(opening.note)
    }

    @Test fun closingTheMonitorEndsTheOpenUnshown() {
        val opening = MonitorOpening()
        val running = opening.open(tab("s1", "t2"), "Blue", null)!!
        opening.cancel()
        assertNull(opening.request)
        assertFalse(opening.finish(running, null))
        assertNull(opening.note)
    }

    @Test fun namesTheRemoteAsTheMonitorDoes() {
        assertEquals("Build machine", monitorHostName(Remote("blue", "Build machine", ""), shown))
        assertEquals("blue-host", monitorHostName(Remote("blue", "", ""), shown))
        assertEquals("Remote", monitorHostName(null, null))
        assertEquals("Remote is offline. Try again once it is connected.", MonitorMiss.Offline.text("Remote"))
    }
}
