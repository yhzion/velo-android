package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a screen reader hears when the rail moves (#338): every user move through `onFlipRail` (the palette's Move
 * Rail command, a long press on the sidebar button, a double tap on the strip, a shake) announces the new side once
 * through a polite live region, taking that side from the core's rules rather than computing it in Kotlin. First
 * composition, a Rail position change in Settings (whose radio button already says "Selected"), a change made
 * elsewhere and a dropped gesture say nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailMoveSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null
    private var settingsOpen by mutableStateOf(false)
    private val lifecycle = TestLifecycle()

    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    private class TestLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    /** A screen reader is on before anything is composed: Compose sends its events only then. */
    @Before fun screenReaderOn() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    /** Lets Compose send the events it holds back (it sends them at most every 100 ms). */
    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun mark() = shadowOf(manager).sentAccessibilityEvents.size

    /**
     * What TalkBack reads out of the events sent since [from]: each content change whose source node is a live
     * region, as the words of that node and its descendants, together with the live region mode.
     */
    private fun liveEvents(from: Int): List<Pair<Int, List<String>>> = compose.runOnIdle {
        val provider = view.accessibilityNodeProvider
        shadowOf(manager).sentAccessibilityEvents.drop(from)
            .filter { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }
            .mapNotNull { e -> sourceId(e).takeIf { it != Int.MAX_VALUE }?.let(provider::createAccessibilityNodeInfo) }
            .filter { it.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE }
            .map { it.liveRegion to subtreeWords(it) }
            .distinct()
    }

    private fun readOut(from: Int): List<List<String>> = liveEvents(from).map { it.second }

    private fun subtreeWords(info: AccessibilityNodeInfo): List<String> {
        val provider = view.accessibilityNodeProvider
        val words = Speech.words(info).toMutableList()
        for (c in 0 until info.childCount) {
            val id = (AccessibilityNodeInfo::class.java.getMethod("getChildId", Int::class.javaPrimitiveType).invoke(info, c) as Long ushr 32).toInt()
            provider.createAccessibilityNodeInfo(id)?.let { words += subtreeWords(it) }
        }
        return words
    }

    private fun sourceId(event: AccessibilityEvent): Int =
        (AccessibilityEvent::class.java.getMethod("getSourceNodeId").invoke(event) as Long ushr 32).toInt()

    /** The workspace with [railRules], [judges] and [shake]; draws [RailPositionSetting] over it while [settingsOpen] is true. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun workspace(
        railRules: FakeRailRules,
        judges: FakeRailTapJudges = FakeRailTapJudges(),
        shake: FakeRailShake = FakeRailShake(),
        setUp: AppController.() -> Unit = {},
    ): AppController {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val controller = AppController(ApplicationProvider.getApplicationContext(), railRules, judges::make, shake).also { app = it }
        controller.setUp()
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycle,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(controller, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = settingsOpen, onSettings = { settingsOpen = true }, onTailscale = {})
                        if (settingsOpen) GroupCard { RailPositionSetting(controller.settings, controller.railRules, controller.shakeSensor) }
                    }
                }
            }
        }
        settle()
        return controller
    }

    /** The core's side table for Dynamic: left follows saved `railOnLeft`. */
    private fun dynamicSides() = mapOf(
        RailFlip(RailPosition.Dynamic, false) to false,
        RailFlip(RailPosition.Dynamic, true) to true,
    )

    private fun openSidebar() {
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
    }

    private fun runMoveRailFromPalette(command: String) {
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("Move Rail")
        settle()
        compose.onNodeWithText(command).performClick()
        settle()
    }

    @Test fun theFirstCompositionSaysNothing() {
        val from = mark()
        workspace(FakeRailRules(sides = dynamicSides(), onLeft = false)) {
            settings.saveRailPosition(RailPosition.Dynamic)
            settings.saveRailOnLeft(true)
        }
        assertEquals(emptyList<List<String>>(), readOut(from))
        assertTrue(compose.onAllNodesWithTag("rail-moved-note").fetchSemanticsNodes().isEmpty())
    }

    @Test fun thePaletteAnnouncesADynamicMoveToBothSidesOnce() {
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        workspace(railRules) { settings.saveRailPosition(RailPosition.Dynamic) }
        openSidebar()

        val toLeft = mark()
        runMoveRailFromPalette(MoveRailLeftCommand)
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the left")), liveEvents(toLeft))

        railRules.flipped = RailFlip(RailPosition.Dynamic, onLeft = false)
        val toRight = mark()
        runMoveRailFromPalette(MoveRailRightCommand)
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the right")), liveEvents(toRight))
    }

    @Test fun thePaletteAnnouncesAFixedMoveUsingTheCoresSideNotSavedOnLeft() {
        // Flipping fixed Right with savedOnLeft=false yields Left with savedOnLeft=false; the core's effectiveOnLeft says left.
        // Flipping fixed Left with savedOnLeft=true yields Right with savedOnLeft=true; the core's effectiveOnLeft says right.
        val sides = mapOf(
            RailFlip(RailPosition.Right, false) to false,
            RailFlip(RailPosition.Left, false) to true,
            RailFlip(RailPosition.Left, true) to true,
            RailFlip(RailPosition.Right, true) to false,
        )
        val railRules = FakeRailRules(sides = sides, flipped = RailFlip(RailPosition.Left, onLeft = false))
        val controller = workspace(railRules) {
            settings.saveRailPosition(RailPosition.Right)
            settings.saveRailOnLeft(false)
        }
        openSidebar()

        val toLeft = mark()
        runMoveRailFromPalette(MoveRailLeftCommand)
        assertEquals(listOf(listOf("Rail moved to the left")), readOut(toLeft))

        controller.settings.saveRailOnLeft(true)
        settle()
        railRules.flipped = RailFlip(RailPosition.Right, onLeft = true)
        val toRight = mark()
        runMoveRailFromPalette(MoveRailRightCommand)
        assertEquals(listOf(listOf("Rail moved to the right")), readOut(toRight))
    }

    @Test fun theAnnouncementUsesTheSideTheCoreReturnsInsteadOfNegatingTheOldSide() {
        // Even if the core answers the same side for the flipped settings, Kotlin speaks the core's side rather than negating the old one.
        val railRules = FakeRailRules(
            sides = mapOf(RailFlip(RailPosition.Dynamic, false) to false, RailFlip(RailPosition.Dynamic, true) to false),
            flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.LongPressSidebar,
        )
        workspace(railRules) {
            settings.saveRailPosition(RailPosition.Dynamic)
            settings.saveRailOnLeft(false)
        }
        val from = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(listOf("Rail moved to the right")), readOut(from))
    }

    @Test fun aLongPressOnTheSidebarButtonAnnouncesEachMoveOnce() {
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.LongPressSidebar)
        workspace(railRules) { settings.saveRailPosition(RailPosition.Dynamic) }

        val toLeft = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the left")), liveEvents(toLeft))

        railRules.flipped = RailFlip(RailPosition.Dynamic, onLeft = false)
        val toRight = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the right")), liveEvents(toRight))
    }

    @Test fun aDoubleTapOnTheStripAnnouncesEachMoveOnce() {
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.DoubleTapRail)
        workspace(railRules, judges = FakeRailTapJudges(FakeRailTapJudges.onTheSecondLift)) {
            settings.saveRailPosition(RailPosition.Dynamic)
        }

        val toLeft = mark()
        compose.onNodeWithTag("rail-strip").performTouchInput { doubleClick(center) }
        settle()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the left")), liveEvents(toLeft))

        railRules.flipped = RailFlip(RailPosition.Dynamic, onLeft = false)
        val toRight = mark()
        compose.onNodeWithTag("rail-strip").performTouchInput { doubleClick(center) }
        settle()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the right")), liveEvents(toRight))
    }

    @Test fun aShakeAnnouncesEachMoveOnceAndADroppedShakeSaysNothing() {
        val shake = FakeRailShake()
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.Shake)
        workspace(railRules, shake = shake) {
            settings.saveRailPosition(RailPosition.Dynamic)
            settings.saveRailSwitchAction(RailSwitchAction.Shake)
        }

        val toLeft = mark()
        shake.shake()
        settle()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the left")), liveEvents(toLeft))

        railRules.flipped = RailFlip(RailPosition.Dynamic, onLeft = false)
        val toRight = mark()
        shake.shake()
        settle()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Rail moved to the right")), liveEvents(toRight))

        // While the command palette covers the workspace, a shake is dropped and says nothing.
        openSidebar()
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        val dropped = mark()
        shake.shake()
        settle()
        assertEquals(emptyList<List<String>>(), readOut(dropped))
    }

    @Test fun changingRailPositionInSettingsSaysNothing() {
        val sides = mapOf(
            RailFlip(RailPosition.Right, false) to false,
            RailFlip(RailPosition.Left, false) to true,
            RailFlip(RailPosition.Dynamic, true) to true,
            RailFlip(RailPosition.Right, true) to false,
        )
        val railRules = FakeRailRules(sides = sides, entered = true)
        workspace(railRules) {
            settings.saveRailPosition(RailPosition.Right)
            settings.saveRailOnLeft(false)
        }

        settingsOpen = true
        settle()
        val from = mark()
        for (target in listOf(RailPosition.Left, RailPosition.Dynamic, RailPosition.Right)) {
            compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("appearance-rail-position-${target.saved}-option")), useUnmergedTree = true)
                .performClick()
            settle()
        }
        assertEquals(emptyList<List<String>>(), readOut(from))

        val back = mark()
        settingsOpen = false
        settle()
        assertEquals(emptyList<List<String>>(), readOut(back))
    }

    @Test fun aRailSettingChangeMadeElsewhereSaysNothing() {
        val sides = mapOf(
            RailFlip(RailPosition.Right, false) to false,
            RailFlip(RailPosition.Left, false) to true,
            RailFlip(RailPosition.Dynamic, true) to true,
            RailFlip(RailPosition.Dynamic, false) to false,
        )
        val controller = workspace(FakeRailRules(sides = sides)) {
            settings.saveRailPosition(RailPosition.Right)
            settings.saveRailOnLeft(false)
        }

        val from = mark()
        compose.runOnUiThread {
            controller.settings.saveRailPosition(RailPosition.Left)
            controller.settings.saveRailPosition(RailPosition.Dynamic)
            controller.settings.saveRailOnLeft(true)
            controller.settings.saveRailOnLeft(false)
        }
        settle()
        assertEquals(emptyList<List<String>>(), readOut(from))
    }

    @Test fun theAnnouncementClearsAfterAWhileWithoutSpeakingAgain() {
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.LongPressSidebar)
        workspace(railRules) { settings.saveRailPosition(RailPosition.Dynamic) }

        val first = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(listOf("Rail moved to the left")), readOut(first))

        val afterClear = mark()
        compose.mainClock.advanceTimeBy(2_500)
        compose.waitForIdle()
        assertEquals(emptyList<List<String>>(), readOut(afterClear))
        assertTrue(compose.onAllNodesWithTag("rail-moved-note").fetchSemanticsNodes().isEmpty())

        // A later move after the note cleared announces again.
        railRules.flipped = RailFlip(RailPosition.Dynamic, onLeft = false)
        val second = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(listOf("Rail moved to the right")), readOut(second))
    }

    @Test fun openingTheSidebarOrSettingsAfterAMoveDoesNotRepeatTheAnnouncement() {
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.LongPressSidebar)
        workspace(railRules) { settings.saveRailPosition(RailPosition.Dynamic) }

        val first = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(listOf("Rail moved to the left")), readOut(first))

        val sidebarToggle = mark()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        assertEquals(emptyList<List<String>>(), readOut(sidebarToggle))

        val settingsToggle = mark()
        settingsOpen = true
        settle()
        settingsOpen = false
        settle()
        assertEquals(emptyList<List<String>>(), readOut(settingsToggle))
    }

    @Test fun aSecondMoveToTheSameSideWithinTheWindowAnnouncesAgain() {
        val railRules = FakeRailRules(sides = dynamicSides(), flipped = RailFlip(RailPosition.Dynamic, onLeft = true),
            active = RailSwitchAction.LongPressSidebar)
        val controller = workspace(railRules) { settings.saveRailPosition(RailPosition.Dynamic) }

        val first = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(listOf("Rail moved to the left")), readOut(first))

        // Another source moves it back silently; moving it to the left again within 2 s still announces.
        compose.runOnUiThread { controller.settings.saveRailOnLeft(false) }
        settle()
        val second = mark()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
        assertEquals(listOf(listOf("Rail moved to the left")), readOut(second))
    }
}
