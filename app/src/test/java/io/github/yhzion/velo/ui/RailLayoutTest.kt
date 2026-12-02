package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * The rail on either edge of the workspace (#299), against the spec table of #297's mockup (WsBarRailLeft,
 * WsBarRailLeftSidebar, WsOpenRailLeft, WsOpenRailLeftDocked): on the left the row is rail, gap, sidebar, panes, the
 * mirror of the right rail's. Which side is the core's answer ([RailRules.effectiveOnLeft]); here a [FakeRailRules]
 * gives it, and the workspace must follow it. The palette's Move Rail command saves what the core's flip gives.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailLayoutTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null

    private var state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The workspace with [rules] at the app's default size, laid out in [direction]; [setUp] changes the settings first. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun workspace(
        rules: FakeRailRules,
        direction: LayoutDirection = LayoutDirection.Ltr,
        openProjectMonitor: (() -> Unit)? = null,
        setUp: AppController.() -> Unit = {},
    ): AppController {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), rules, FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore()).also { this.app = it }
        app.setUp()
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalLayoutDirection provides direction, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                LocalOpenProjectMonitor provides openProjectMonitor) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        return app
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot()

    /** The [tag]'s left edge and width, in dp, as the spec table gives them, within a dp. */
    private fun assertPlace(tag: String, x: Float, width: Float, b: DpRect = bounds(tag)) {
        assertEquals("$tag x in $b", x, b.left.value, 1f)
        assertEquals("$tag width in $b", width, (b.right - b.left).value, 1f)
    }

    private fun openSidebar() {
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
    }

    /** Opens the palette from the sidebar and types [query]: the list is lazy, so the commands it names are drawn. */
    private fun openPalette(query: String = "Move Rail") {
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(query)
        settle()
    }

    /** Whether the palette lists [text]. */
    private fun exists(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test fun onTheRightTheBarPhoneKeepsItsRow() {
        workspace(FakeRailRules(onLeft = false))
        assertPlace("rail", 325f, 60f)
        assertPlace("pane-area", 8f, 309f)
    }

    @Test fun onTheLeftTheBarPhoneHasTheRailFirstAndThePanesAsWide() {
        workspace(FakeRailRules(onLeft = true))
        assertPlace("rail", 8f, 60f)
        assertPlace("pane-area", 76f, 309f)
        assertTrue(bounds("rail").right < bounds("pane-area").left)
    }

    @Test fun onTheLeftTheSidebarThatCoversThePanesOpensBesideTheRail() {
        workspace(FakeRailRules(onLeft = true))
        openSidebar()
        assertPlace("rail", 8f, 60f)
        assertPlace("sidebar", 76f, 309f)
    }

    @Test fun onTheRightTheSidebarThatCoversThePanesStaysWhereItWas() {
        workspace(FakeRailRules(onLeft = false))
        openSidebar()
        assertPlace("sidebar", 8f, 309f)
        assertPlace("rail", 325f, 60f)
    }

    @Test fun leftAndRightAreTheScreensInARightToLeftLayout() {
        workspace(FakeRailRules(onLeft = false), LayoutDirection.Rtl)
        assertPlace("rail", 325f, 60f)
        assertPlace("pane-area", 8f, 309f)
    }

    @Test fun onTheLeftInARightToLeftLayoutTheRailIsAtTheScreensLeft() {
        workspace(FakeRailRules(onLeft = true), LayoutDirection.Rtl)
        assertPlace("rail", 8f, 60f)
        assertPlace("pane-area", 76f, 309f)
        openSidebar()
        assertPlace("sidebar", 76f, 309f)
    }

    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun onTheLeftTheUnfoldedScreenMirrorsItsRow() {
        workspace(FakeRailRules(onLeft = true))
        assertPlace("rail", 8f, 60f)
        assertPlace("pane-area", 76f, 737f)
    }

    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun onTheLeftTheDockedSidebarSitsBetweenTheRailAndThePanes() {
        workspace(FakeRailRules(onLeft = true)) { settings.saveSidebarDocked(true) }
        openSidebar()
        assertPlace("rail", 8f, 60f)
        assertPlace("sidebar", 76f, 320f)
        assertPlace("pane-area", 404f, 409f)
    }

    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun onTheRightTheDockedSidebarKeepsItsPlace() {
        workspace(FakeRailRules(onLeft = false)) { settings.saveSidebarDocked(true) }
        openSidebar()
        assertPlace("sidebar", 8f, 320f)
        assertPlace("pane-area", 336f, 409f)
        assertPlace("rail", 753f, 60f)
    }

    @Test fun thePaletteMovesAFixedRailToTheOtherFixedSide() {
        // The core's answers: Right is the right edge, Left the left one, and flipping Right gives Left.
        val rules = FakeRailRules(sides = mapOf(RailFlip(RailPosition.Right, false) to false, RailFlip(RailPosition.Left, false) to true),
            flipped = RailFlip(RailPosition.Left, onLeft = false))
        val app = workspace(rules)
        openSidebar()
        openPalette()
        assertTrue("only the move to the other side", exists(MoveRailLeftCommand) && !exists(MoveRailRightCommand))
        compose.onNodeWithText(MoveRailLeftCommand).performClick()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Right, false)), rules.flipsAsked)
        assertEquals(RailPosition.Left, app.settings.railPosition)
        assertEquals(false, app.settings.railOnLeft)
        // The sidebar that covers the panes stays open, beside the rail that moved under it.
        assertPlace("rail", 8f, 60f)
        assertPlace("sidebar", 76f, 309f)
        openPalette()
        assertTrue("now the move back", exists(MoveRailRightCommand) && !exists(MoveRailLeftCommand))
    }

    @Test fun thePaletteMovesADynamicRailBySavingItsSide() {
        val rules = FakeRailRules(sides = mapOf(RailFlip(RailPosition.Dynamic, true) to true),
            flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules) { settings.saveRailPosition(RailPosition.Dynamic) }
        assertPlace("rail", 325f, 60f)
        openSidebar()
        openPalette()
        compose.onNodeWithText(MoveRailLeftCommand).performClick()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, false)), rules.flipsAsked)
        assertEquals(RailPosition.Dynamic, app.settings.railPosition)
        assertEquals(true, app.settings.railOnLeft)
        assertPlace("rail", 8f, 60f)
    }

    @Test fun theRailMovesWithWhatItRemembersAndThePanesKeepTheirs() {
        var left by mutableStateOf(false)
        var railMade = 0; var railGone = 0; var contentMade = 0; var contentGone = 0
        compose.setContent {
            WorkspaceRow(left, 8.dp, Modifier.fillMaxSize(), content = {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    DisposableEffect(Unit) { contentMade++; onDispose { contentGone++ } }
                }
            }) {
                Box(Modifier.width(60.dp).fillMaxHeight()) {
                    DisposableEffect(Unit) { railMade++; onDispose { railGone++ } }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { left = true }
        compose.waitForIdle()
        compose.runOnIdle { left = false }
        compose.waitForIdle()
        assertEquals("the rail made once and kept", 1 to 0, railMade to railGone)
        assertEquals("the panes made once and kept", 1 to 0, contentMade to contentGone)
    }

    /**
     * Left, then Dynamic picked in the settings: the rail stays on the left, where the user saw it (#297). The setting
     * saves the side the core's `enter` gives (here the left, as the core gives it), and the workspace reads it back.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun enteringDynamicFromTheLeftLeavesTheRailOnTheLeft() {
        val rules = FakeRailRules(sides = mapOf(RailFlip(RailPosition.Left, false) to true, RailFlip(RailPosition.Dynamic, true) to true),
            entered = true)
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), rules, FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore()).also { this.app = it }
        app.settings.saveRailPosition(RailPosition.Left)
        var settingsShown by mutableStateOf(false)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        if (settingsShown) GroupCard { RailPositionSetting(app.settings, app.railRules, app.shakeSensor) }
                        else Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        assertPlace("rail", 8f, 60f)
        settingsShown = true
        settle()
        compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("appearance-rail-position-dynamic-option")), useUnmergedTree = true)
            .performClick()
        settle()
        settingsShown = false
        settle()
        assertEquals(listOf(Triple(RailPosition.Left, RailPosition.Dynamic, false)), rules.entersAsked)
        assertEquals(RailPosition.Dynamic, app.settings.railPosition)
        assertTrue(app.settings.railOnLeft)
        assertPlace("rail", 8f, 60f)
    }

    /** Whether the rail shows its strip: while a finger holds the wheel, the wheel is up in its place. */
    private fun stripShown() = compose.onAllNodes(hasContentDescription(WheelName)).fetchSemanticsNodes().isNotEmpty()

    @Test fun aFingerHoldingTheWheelKeepsItAsTheRailMoves() {
        state = state.copy(windows = state.windows + WindowInfo("w2", layout = LayoutNode(block = "b")))
        val app = workspace(FakeRailRules(sides = mapOf(RailFlip(RailPosition.Left, false) to true)))
        val strip = compose.onAllNodes(hasContentDescription(WheelName)).fetchSemanticsNodes().single().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(strip.center) }
        repeat(80) { compose.mainClock.advanceTimeByFrame() }
        assertFalse("held, the wheel is up", stripShown())
        compose.runOnUiThread { app.settings.saveRailPosition(RailPosition.Left) }
        repeat(40) { compose.mainClock.advanceTimeByFrame() }
        assertPlace("rail", 8f, 60f)
        // A rail made again would have had its gesture cancelled, and the wheel would have picked and closed.
        assertFalse("the rail moved under the finger, and the wheel is still held", stripShown())
        compose.onRoot().performTouchInput { up() }
        repeat(120) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        settle()
        assertTrue("let go, the wheel picks and closes", stripShown())
    }

    /** The part of the row each tag of a reading order is in: the rail, the sidebar or the pane column; null for another. */
    private fun part(tag: String): String? = when {
        tag.startsWith("rail-") -> "rail"
        tag.startsWith("sidebar-") || tag in SidebarTags -> "sidebar"
        tag.startsWith("caption-") || tag.startsWith("pane-caption") -> "panes"
        else -> null
    }

    /** The parts of the docked workspace in the order a screen reader goes through them, each named once per stretch. */
    private fun partsRead(onLeft: Boolean): List<String> {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        workspace(FakeRailRules(onLeft = onLeft)) { settings.saveSidebarDocked(true) }
        openSidebar()
        val order = compose.runOnIdle { readingOrder(view) }
        val parts = order.mapNotNull(::part).fold(emptyList<String>()) { seen, p -> if (seen.lastOrNull() == p) seen else seen + p }
        assertTrue("every part is read, in the order:\n" + order.joinToString("\n"), parts.toSet() == setOf("rail", "sidebar", "panes"))
        return parts
    }

    @Test fun theProjectMonitorButtonOpensTheMonitorWithoutTogglingKeepScreenOn() {
        var monitorOpens = 0
        val app = workspace(FakeRailRules(onLeft = false), openProjectMonitor = { monitorOpens++ })
        assertFalse(app.settings.keepScreenOn)
        compose.onNodeWithTag("rail-project-monitor").assertExists()
        compose.onNodeWithTag("rail-keep-screen-on").assertExists()

        compose.onNodeWithTag("rail-project-monitor").performClick()
        settle()
        assertEquals(1, monitorOpens)
        assertFalse(app.settings.keepScreenOn)

        compose.onNodeWithTag("rail-keep-screen-on").performClick()
        settle()
        assertTrue(app.settings.keepScreenOn)
        assertEquals(1, monitorOpens)

        compose.onNodeWithTag("rail-project-monitor").performClick()
        settle()
        assertEquals(2, monitorOpens)
        assertTrue(app.settings.keepScreenOn)
    }

    @Test fun withoutAMonitorCallbackTheRailOmitsTheProjectMonitorButton() {
        workspace(FakeRailRules(onLeft = false))
        compose.onNodeWithTag("rail-project-monitor").assertDoesNotExist()
        compose.onNodeWithTag("rail-keep-screen-on").assertExists()
    }

    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun onTheLeftAScreenReaderGoesFromTheRailToTheSidebarToThePanes() {
        assertEquals(listOf("rail", "sidebar", "panes"), partsRead(onLeft = true))
    }

    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun onTheRightAScreenReaderGoesFromTheSidebarToThePanesToTheRail() {
        assertEquals(listOf("sidebar", "panes", "rail"), partsRead(onLeft = false))
    }

    /** The tags of the nodes in the order Compose gives a screen reader (CaptionOrderTest's reading). */
    private fun readingOrder(view: View): List<String> {
        val provider = view.accessibilityNodeProvider
        val before = mutableMapOf<Int, Int>()
        val tags = mutableMapOf<Int, String>()
        fun walk(id: Int) {
            tags[id] = "#$id"
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            tags[id] = info.viewIdResourceName ?: "#$id"
            info.extras.getInt(TraversalBefore, -1).takeIf { it >= 0 }?.let { before[id] = it }
            for (c in 0 until info.childCount) childId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)
        // A node the order names but the tree walk did not reach (a lazy list's own node) is read on its own.
        while (true) (before.values.toSet() - tags.keys).firstOrNull()?.let(::walk) ?: break
        var node = (before.keys - before.values.toSet()).singleOrNull() ?: return emptyList()
        val order = mutableListOf(node)
        while (true) node = before[node]?.takeIf { it !in order }?.also(order::add) ?: break
        return order.map { tags[it] ?: "#$it" }
    }

    private fun childId(info: AccessibilityNodeInfo, index: Int): Int? {
        val id = AccessibilityNodeInfo::class.java.getMethod("getChildId", Int::class.javaPrimitiveType).invoke(info, index) as Long
        return (id ushr 32).toInt().takeIf { it != AccessibilityNodeProvider.HOST_VIEW_ID }
    }

    private companion object {
        /** The sidebar's rows without its prefix: This Device and Add Remote. */
        val SidebarTags = setOf("this-device-row", "add-remote-row")
        /** The extra in which Compose writes, for a test, the node a screen reader goes to after this one. */
        const val TraversalBefore = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
    }
}
