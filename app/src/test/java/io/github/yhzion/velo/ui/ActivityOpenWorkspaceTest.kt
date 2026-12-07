package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.LocalPaneOpenRules
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.StandInPaneOpenRules
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end Activity row opening through [Workspace], [Sidebar], [ActivityRow], [HostConnection] and
 * [ShadowVeloCore] (#642): a row opens the pane that reported by the core's rule, one step at a time as a
 * notification's opening does, so the keyboard goes there and its unread state clears. The rule is a stand-in that
 * answers by the remote's state ([StandInPaneOpenRules]); the core's own has its cases in `PaneOpen.zig`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ActivityOpenWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private lateinit var input: TerminalInputView

    private val t1 = "2026-12-06T10:00:01Z"
    private val t2 = "2026-12-06T10:00:02Z"

    private val shell = TabInfo("w1", "shell", block = "p0", terminalBlocks = listOf("p0"), program = "zsh")

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        ShadowVeloCore.texts.clear()
    }

    /** Runs posted main-looper updates and advances Compose without waiting on infinite attention animations. */
    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(500)
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
    }

    /** Each step's intent sent since the list was last cleared, in order; a `selectSession` is in [ShadowVeloCore.selected]. */
    private fun ops(): List<Map<String, String>> = ShadowVeloCore.commands.mapNotNull { raw ->
        val obj = Json.parseToJsonElement(raw).jsonObject
        val op = obj["op"]?.jsonPrimitive?.content ?: return@mapNotNull null
        if (op !in setOf("selectWindow", "restorePane", "unzoom", "focus")) return@mapNotNull null
        obj.mapValues { it.value.jsonPrimitive.content }
    }

    private fun selectWindow(session: String, window: String) =
        mapOf("op" to "selectWindow", "session" to session, "window" to window)

    private fun launch(initial: UiState): Pair<AppController, String> {
        compose.mainClock.autoAdvance = false
        val context = ApplicationProvider.getApplicationContext<Application>()
        val controller = AppController(context, FakeRailRules(onLeft = false), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        controller.addRemote("velo", "https://velo.example.ts.net")
        val remote = controller.saved.single()
        val conn = checkNotNull(controller.connectionOf(remote))
        conn.publish(initial)
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                LocalPaneOpenRules provides StandInPaneOpenRules(),
            ) {
                VeloTheme(UiSize.Medium) {
                    Workspace(controller, conn, remember { TerminalInputView(view.context) }.also { input = it },
                        FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        return controller to remote.id
    }

    /** The remote shows [state], as it does after it took a step. */
    private fun shows(state: UiState, controller: AppController) {
        compose.runOnUiThread { checkNotNull(controller.active).publish(state) }
        settle()
    }

    @Test fun choosingActivityRowFocusesSecondPaneRoutesKeyboardAndClearsUnread() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2"), program = "zsh")
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split)))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        val waiting = PaneAddress("s1", "w2", "p2")
        compose.runOnUiThread {
            conn.activityReadState.update(waiting, mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            conn.activityReadState.manual.mark(UnreadTarget("s1", "w2", "p2"))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // The tab is selected alone: the pane is focused once the state shows the tab.
        compose.onNodeWithTag("activity-row-$remoteId/s1/w2").performClick()
        settle()
        assertEquals(listOf(selectWindow("s1", "w2")), ops())
        assertTrue(ShadowVeloCore.selected.isEmpty())

        // The tab is on screen with its first pane focused: the pane that reported is focused.
        val tabShown = initial.copy(window = "w2", focused = "p1")
        shows(tabShown, controller)
        assertEquals(listOf(selectWindow("s1", "w2"), mapOf("op" to "focus", "block" to "p2")), ops())

        // The focus took: nothing more is sent, the keyboard goes to the pane and its unread state clears.
        val focusedSecond = tabShown.copy(focused = "p2")
        shows(focusedSecond, controller)
        assertEquals(listOf(selectWindow("s1", "w2"), mapOf("op" to "focus", "block" to "p2")), ops())
        assertEquals("p2", input.target())
        compose.runOnUiThread { input.sendText("yes\n") }
        assertEquals(listOf("p2" to "yes\n"), ShadowVeloCore.texts)

        val tabRow = checkNotNull(tabOf(focusedSecond, "s1", "w2"))
        val p2Row = tabRow.copy(pane = true, block = "p2", terminalBlocks = listOf("p2"))
        assertNull(conn.activityReadState.activity(p2Row, connected = true).badge)
        assertFalse(conn.activityReadState.manual.includes(p2Row))
    }

    @Test fun choosingActivityRowAfterReportingPaneChangedFocusesThePaneReportingNow() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"),
            second = LayoutNode(dir = "column", first = LayoutNode(block = "p2"), second = LayoutNode(block = "p3")))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2", "p3"), program = "zsh")
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split)))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q1" to SeenReport("blocked", t1, kind = "question")))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // Capture the drawn row's click handler while p2 is the reporting pane, then switch
        // reporting to p3 before the tap runs: the handler must still open p3, not stale p2.
        val clickDrawnRow = checkNotNull(
            compose.onNodeWithTag("activity-row-$remoteId/s1/w2").fetchSemanticsNode().config[SemanticsActions.OnClick].action,
        )
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p3"), mapOf("q2" to SeenReport("blocked", t2, kind = "permission")))
            conn.noteActivity()
            clickDrawnRow()
        }
        settle()
        assertEquals(listOf(selectWindow("s1", "w2")), ops())

        shows(initial.copy(window = "w2", focused = "p1"), controller)
        assertEquals(listOf(selectWindow("s1", "w2"), mapOf("op" to "focus", "block" to "p3")), ops())
    }

    @Test fun choosingActivityRowForZoomedTabUnzoomsAndClearsOpenedPaneUnreadWhileHiddenPaneStaysUnread() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2", "p3"),
            program = "zsh", minimized = true)
        val agents = WindowInfo("w2", layout = split, zoomed = "p1", minimized = true, minimizedBlocks = listOf("p3"))
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), agents))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            conn.activityReadState.update(PaneAddress("s1", "w2", "p3"), mapOf("d" to SeenReport("done", t1)))
            conn.activityReadState.manual.mark(UnreadTarget("s1", "w2", "p2"))
            conn.activityReadState.manual.mark(UnreadTarget("s1", "w2", "p3"))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // The tab is selected alone; on screen with its first pane zoomed, that zoom is undone alone.
        compose.onNodeWithTag("activity-row-$remoteId/s1/w2").performClick()
        settle()
        assertEquals(listOf(selectWindow("s1", "w2")), ops())
        val zoomed = initial.copy(window = "w2", focused = "p1")
        shows(zoomed, controller)
        assertEquals(listOf(selectWindow("s1", "w2"), mapOf("op" to "unzoom", "block" to "p1")), ops())

        // The zoom undone, the pane that reported is focused; its focus sends nothing more.
        val unzoomed = zoomed.copy(windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), agents.copy(zoomed = null)))
        shows(unzoomed, controller)
        val steps = listOf(selectWindow("s1", "w2"), mapOf("op" to "unzoom", "block" to "p1"), mapOf("op" to "focus", "block" to "p2"))
        assertEquals(steps, ops())
        val focused = unzoomed.copy(focused = "p2")
        shows(focused, controller)
        assertEquals(steps, ops())

        val tabRow = checkNotNull(tabOf(focused, "s1", "w2"))
        val p2Row = tabRow.copy(pane = true, block = "p2", terminalBlocks = listOf("p2"))
        val p3Row = tabRow.copy(pane = true, block = "p3", terminalBlocks = listOf("p3"))
        assertNull(conn.activityReadState.activity(p2Row, connected = true).badge)
        assertFalse(conn.activityReadState.manual.includes(p2Row))
        // p3 was not opened (still minimized), so its unread state stays.
        assertEquals(TabIndicator.Done, conn.activityReadState.activity(p3Row, connected = true).badge)
        assertTrue(conn.activityReadState.manual.includes(p3Row))
    }

    @Test fun choosingActivityRowAfterReportingPaneClosedSelectsTheTabOnly() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2"), program = "zsh")
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split)))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // Capture the drawn row's click handler while p2 is present, then close p2 before the tap runs.
        val clickDrawnRow = checkNotNull(
            compose.onNodeWithTag("activity-row-$remoteId/s1/w2").fetchSemanticsNode().config[SemanticsActions.OnClick].action,
        )
        val closedP2 = initial.copy(
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2.copy(terminalBlocks = listOf("p1"))))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = LayoutNode(block = "p1"))),
        )
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        compose.runOnUiThread { conn.publish(closedP2) }
        shadowOf(Looper.getMainLooper()).idle()
        compose.runOnUiThread { clickDrawnRow() }
        settle()

        assertEquals(listOf(selectWindow("s1", "w2")), ops())
        assertTrue(ShadowVeloCore.selected.isEmpty())
    }

    @Test fun aRowForAMinimizedPaneInAnotherSessionsTabSendsEachStepOnceTheStateShowsTheLast() {
        val build = TabInfo("w8", "build", block = "b1", terminalBlocks = listOf("b1"), program = "zsh")
        val agents = TabInfo("w9", "agents", block = "a1", terminalBlocks = listOf("a1", "a2"), program = "zsh", minimized = true,
            layout = LayoutNode(block = "a1"))
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell)), SessionInfo("s2", "Agents", listOf(build, agents))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0"))))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s2", "w9", "a2"), mapOf("d" to SeenReport("done", t1)))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // Another session is shown: its selection goes alone. A restore sent with it would be dropped, as the core
        // restores only the shown session's panes, and the focus would go to a pane that is not on screen.
        compose.onNodeWithTag("activity-row-$remoteId/s2/w9").performClick()
        settle()
        assertEquals(emptyList<Map<String, String>>(), ops())
        assertEquals(listOf("s2"), ShadowVeloCore.selected)
        settle()
        assertEquals(emptyList<Map<String, String>>(), ops())

        // The session is shown, another of its tabs on screen and the pane still minimized: it is restored, alone.
        val sessionShown = initial.copy(session = "s2", window = "w8", focused = "b1",
            windows = listOf(WindowInfo("w8", layout = LayoutNode(block = "b1")),
                WindowInfo("w9", layout = LayoutNode(block = "a1"), minimized = true, minimizedBlocks = listOf("a2"))))
        shows(sessionShown, controller)
        val restored = listOf(mapOf("op" to "restorePane", "session" to "s2", "window" to "w9", "block" to "a2"))
        assertEquals(restored, ops())

        // Back in its tab, which is not on screen: the tab is selected, alone.
        val pair = LayoutNode(dir = "row", first = LayoutNode(block = "a1"), second = LayoutNode(block = "a2"))
        val paneRestored = sessionShown.copy(
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell)),
                SessionInfo("s2", "Agents", listOf(build, agents.copy(terminalBlocks = listOf("a1", "a2"), layout = pair, minimized = false)))),
            windows = listOf(WindowInfo("w8", layout = LayoutNode(block = "b1")), WindowInfo("w9", layout = pair)))
        shows(paneRestored, controller)
        val tabSelected = restored + selectWindow("s2", "w9")
        assertEquals(tabSelected, ops())

        // The tab on screen with another pane focused: the pane is focused, alone.
        val tabShown = paneRestored.copy(window = "w9", focused = "a1")
        shows(tabShown, controller)
        val focused = tabSelected + mapOf("op" to "focus", "block" to "a2")
        assertEquals(focused, ops())

        // Shown and focused: the opening is over.
        shows(tabShown.copy(focused = "a2"), controller)
        assertEquals(focused, ops())
        assertEquals(listOf("s2"), ShadowVeloCore.selected)
    }

    @Test fun aRowWhoseDrawnPaneLeftItsTabInAnotherSessionSelectsTheTabOnly() {
        val build = TabInfo("w8", "build", block = "b1", terminalBlocks = listOf("b1"), program = "zsh")
        val agents = TabInfo("w9", "agents", block = "a1", terminalBlocks = listOf("a1", "a2"), program = "zsh",
            layout = LayoutNode(dir = "row", first = LayoutNode(block = "a1"), second = LayoutNode(block = "a2")))
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell)), SessionInfo("s2", "Agents", listOf(build, agents))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0"))))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s2", "w9", "a2"), mapOf("d" to SeenReport("done", t1)))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // The pane the row was drawn with closes in its session, which is not the shown one, before the tap runs.
        val clickDrawnRow = checkNotNull(
            compose.onNodeWithTag("activity-row-$remoteId/s2/w9").fetchSemanticsNode().config[SemanticsActions.OnClick].action,
        )
        val closed = initial.copy(sessions = listOf(SessionInfo("s1", "Work", listOf(shell)),
            SessionInfo("s2", "Agents", listOf(build, agents.copy(terminalBlocks = listOf("a1"), layout = LayoutNode(block = "a1"))))))
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        compose.runOnUiThread { conn.publish(closed) }
        shadowOf(Looper.getMainLooper()).idle()
        compose.runOnUiThread { clickDrawnRow() }
        settle()

        assertEquals(listOf(selectWindow("s2", "w9")), ops())
        assertTrue(ShadowVeloCore.selected.isEmpty())
    }

    @Test fun aRowChosenWhileAnotherOpensEndsThatOpening() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val review = LayoutNode(dir = "row", first = LayoutNode(block = "p3"), second = LayoutNode(block = "p4"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2"), program = "zsh")
        val w3 = TabInfo("w3", "review", block = "p3", terminalBlocks = listOf("p3", "p4"), program = "zsh")
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2, w3))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split),
                WindowInfo("w3", layout = review)))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            conn.activityReadState.update(PaneAddress("s1", "w3", "p3"), mapOf("d" to SeenReport("done", t1)))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // The remote has not shown the first row's tab when the second row is chosen.
        compose.onNodeWithTag("activity-row-$remoteId/s1/w2").performClick()
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()
        compose.onNodeWithTag("activity-row-$remoteId/s1/w3").performClick()
        settle()
        val both = listOf(selectWindow("s1", "w2"), selectWindow("s1", "w3"))
        assertEquals(both, ops())

        // The first tab shows late: its opening is over, so its pane is not focused and its tab is not asked for again.
        shows(initial.copy(window = "w2", focused = "p1"), controller)
        assertEquals(both, ops())

        shows(initial.copy(window = "w3", focused = "p4"), controller)
        val steps = both + mapOf("op" to "focus", "block" to "p3")
        assertEquals(steps, ops())
        shows(initial.copy(window = "w3", focused = "p3"), controller)
        assertEquals(steps, ops())
    }

    @Test fun aTabChosenWhileAnActivityRowOpensEndsThatOpening() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val review = LayoutNode(dir = "row", first = LayoutNode(block = "p3"), second = LayoutNode(block = "p4"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2"), program = "zsh")
        val w3 = TabInfo("w3", "review", block = "p3", terminalBlocks = listOf("p3", "p4"), program = "zsh")
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2, w3))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split),
                WindowInfo("w3", layout = review)))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()

        // The row asks for its tab, which the remote has not shown.
        compose.onNodeWithTag("activity-row-$remoteId/s1/w2").performClick()
        settle()
        assertEquals(listOf(selectWindow("s1", "w2")), ops())

        // The person chooses another tab meanwhile: that ends the row's opening.
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("tab-row-w3").performScrollTo().performClick()
        settle()
        val both = listOf(selectWindow("s1", "w2"), selectWindow("s1", "w3"))
        assertEquals(both, ops())

        // The row's tab shows late: its pane is not focused.
        shows(initial.copy(window = "w2", focused = "p1"), controller)
        assertEquals(both, ops())

        // So does the tab chosen: the row's tab is not asked for again over it.
        shows(initial.copy(window = "w3", focused = "p4"), controller)
        assertEquals(both, ops())
    }

    @Test fun aRowOfARemoteThatIsNotTheActiveOneOpensItsPaneThere() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2"), program = "zsh")
        val state = UiState(status = "connected", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split)))
        val (controller, _) = launch(state.copy(server = "velo"))
        // A second remote, connected too, whose second tab's second pane waits for an answer.
        controller.addRemote("studio", "https://studio.example.ts.net")
        val studio = controller.saved.single { it.url == "https://studio.example.ts.net" }
        val studioConn = checkNotNull(controller.connectionOf(studio))
        compose.runOnUiThread {
            studioConn.publish(state.copy(server = "studio"))
            studioConn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            studioConn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()
        compose.onNodeWithTag("activity-row-${studio.id}/s1/w2").performClick()
        settle()
        // Its remote is made the active one, and its tab is selected alone; shown with its first pane focused, the
        // pane that reported is focused.
        assertSame(studioConn, controller.active)
        assertEquals(listOf(selectWindow("s1", "w2")), ops())
        shows(state.copy(server = "studio", window = "w2", focused = "p1"), controller)
        assertEquals(listOf(selectWindow("s1", "w2"), mapOf("op" to "focus", "block" to "p2")), ops())
    }

    @Test fun aPaneThatClosesWhileItsRowOpensSelectsTheTabAlone() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "p1"), second = LayoutNode(block = "p2"))
        val w2 = TabInfo("w2", "agents", block = "p1", terminalBlocks = listOf("p1", "p2"), program = "zsh")
        val initial = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p0",
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = split)))
        val (controller, remoteId) = launch(initial)
        val conn = checkNotNull(controller.active)
        compose.runOnUiThread {
            conn.activityReadState.update(PaneAddress("s1", "w2", "p2"), mapOf("q" to SeenReport("blocked", t1, kind = "question")))
            conn.noteActivity()
        }
        settle()

        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("activity-toggle").performClick()
        settle()
        compose.onNodeWithTag("activity-row-$remoteId/s1/w2").performClick()
        settle()
        assertEquals(listOf(selectWindow("s1", "w2")), ops())

        // The pane closes in its tab before the tab shows: the opening is over, and the tab is selected alone.
        val closed = initial.copy(
            sessions = listOf(SessionInfo("s1", "Work", listOf(shell, w2.copy(terminalBlocks = listOf("p1"))))),
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "p0")), WindowInfo("w2", layout = LayoutNode(block = "p1"))),
        )
        shows(closed, controller)
        assertEquals(listOf(selectWindow("s1", "w2"), selectWindow("s1", "w2")), ops())
        shows(closed.copy(window = "w2", focused = "p1"), controller)
        assertEquals(listOf(selectWindow("s1", "w2"), selectWindow("s1", "w2")), ops())
    }
}
