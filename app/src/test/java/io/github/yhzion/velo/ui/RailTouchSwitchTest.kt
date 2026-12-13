package io.github.yhzion.velo.ui

import android.app.Application
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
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
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * The touch switch actions of the Dynamic rail (#300) in the workspace: the double tap on the rail's strip and the long
 * press on its sidebar button each move the rail only while the core's [RailRules.activeAction] says it is the action
 * now. Here a [FakeRailRules] gives that answer and a [FakeRailTapJudges] judges the double tap.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowEndPullNative::class], instrumentedPackages = [CorePackage])
class RailTouchSwitchTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null
    private val judges = FakeRailTapJudges(FakeRailTapJudges.onTheSecondLift)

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

    /**
     * The workspace in Dynamic on the side [onLeft], with [active] the switch action the core answers; a flip puts it on
     * the other side. The side follows the saved one, as the core's does, so a flip really moves the rail.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun workspace(active: RailSwitchAction?, onLeft: Boolean = false, haptics: Boolean = true): FakeRailRules {
        val rules = FakeRailRules(sides = mapOf(RailFlip(RailPosition.Dynamic, false) to false, RailFlip(RailPosition.Dynamic, true) to true),
            flipped = RailFlip(RailPosition.Dynamic, onLeft = !onLeft), active = active)
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), rules, judges::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveRailPosition(RailPosition.Dynamic)
        app.settings.saveRailOnLeft(onLeft)
        app.settings.saveHaptics(haptics)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        return rules
    }

    private fun doubleTapStrip() {
        compose.onNodeWithTag("rail-strip").performTouchInput { doubleClick(center) }
        settle()
    }

    private fun longPressSidebar() {
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
    }

    /** Where the rail's left edge is, in dp from the screen's left. */
    private fun railLeft() = compose.onNodeWithTag("rail").getBoundsInRoot().left.value

    /**
     * Forgets the haptic the workspace's view played last: Robolectric's shadow keeps only that one
     * ([org.robolectric.shadows.ShadowView.lastHapticFeedbackPerformed]), so a test forgets it before each step.
     */
    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)

    /** The haptic the workspace's view played since [forgetHaptic], or [NoHaptic]. */
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    private fun longClickAction() = compose.onNodeWithTag("rail-sidebar").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)

    @Test fun theDoubleTapMovesTheRailWhileItIsTheAction() {
        val rules = workspace(RailSwitchAction.DoubleTapRail)
        doubleTapStrip()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false)), rules.flipsAsked)
        assertEquals(RailPosition.Dynamic, app!!.settings.railPosition)
        assertTrue(app!!.settings.railOnLeft)
        // The sidebar button keeps its tap alone.
        assertNull(longClickAction())
    }

    @Test fun theDoubleTapDoesNothingWhileTheLongPressIsTheAction() {
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        doubleTapStrip()
        assertTrue("no judge is made: ${judges.made.size}", judges.made.isEmpty())
        assertTrue(rules.flipsAsked.isEmpty())
    }

    @Test fun noTouchMovesTheRailWhileNoActionIs() {
        val rules = workspace(null)
        doubleTapStrip()
        longPressSidebar()
        assertTrue(judges.made.isEmpty())
        assertNull(longClickAction())
        assertTrue(rules.flipsAsked.isEmpty())
        assertFalse(app!!.settings.railOnLeft)
    }

    @Test fun theLongPressMovesTheRailWhileItIsTheActionAndATapStillOpensTheSidebar() {
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        longPressSidebar()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false)), rules.flipsAsked)
        assertTrue(app!!.settings.railOnLeft)
        // A tap is the sidebar's, as before.
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("sidebar").assertExists()
        assertEquals(1, rules.flipsAsked.size)
    }

    @Test fun theLongPressDoesNothingWhileTheDoubleTapIsTheAction() {
        val rules = workspace(RailSwitchAction.DoubleTapRail)
        longPressSidebar()
        assertTrue(rules.flipsAsked.isEmpty())
    }

    @Test fun theLongPressIsNamedForTheSideTheRailGoesTo() {
        workspace(RailSwitchAction.LongPressSidebar, onLeft = false)
        assertEquals("Move rail to left", longClickAction()?.label)
    }

    @Test fun onTheLeftTheLongPressIsNamedForTheRight() {
        workspace(RailSwitchAction.LongPressSidebar, onLeft = true)
        assertEquals("Move rail to right", longClickAction()?.label)
    }

    @Test fun twoDoubleTapsMoveTheRailOverAndBackWithOneJudge() {
        val rules = workspace(RailSwitchAction.DoubleTapRail)
        val right = railLeft()
        forgetHaptic()
        doubleTapStrip()
        val left = railLeft()
        assertTrue("the rail moved from $right to $left", left < right)
        assertTrue(app!!.settings.railOnLeft)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        rules.flipped = RailFlip(RailPosition.Dynamic, onLeft = false)
        forgetHaptic()
        doubleTapStrip()
        assertEquals(right, railLeft(), 0.01f)
        assertFalse(app!!.settings.railOnLeft)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        // One move for each double tap, so one confirming haptic for each.
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false), RailFlip(RailPosition.Dynamic, onLeft = true)), rules.flipsAsked)
        // The strip and its judge stay as the rail moves (#299), so the one judge heard both double taps.
        val judge = judges.made.single()
        assertFalse(judge.closed)
        // Each click of the test's double tap holds a still move, told as it comes.
        val click = listOf(RailTouch.Down, RailTouch.Move, RailTouch.Up)
        assertEquals(List(4) { click }.flatten(), judge.touches)
    }

    @Test fun theDoubleTapFeelsNothingWithHapticsOff() {
        workspace(RailSwitchAction.DoubleTapRail, haptics = false)
        forgetHaptic()
        doubleTapStrip()
        assertTrue(app!!.settings.railOnLeft)
        assertEquals(NoHaptic, lastHaptic())
    }

    @Test fun aHeldLongPressMovesTheRailOnceAndItsLiftOpensNoSidebar() {
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        val right = railLeft()
        forgetHaptic()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("rail-sidebar").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        // The rail moves while the finger is still down, and the finger feels it then.
        assertTrue("the rail moved from $right to ${railLeft()}", railLeft() < right)
        assertEquals(1, rules.flipsAsked.size)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        forgetHaptic()
        compose.onNodeWithTag("rail-sidebar").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        // The lift moves nothing, opens nothing and feels nothing.
        compose.onNodeWithTag("sidebar").assertDoesNotExist()
        assertEquals(1, rules.flipsAsked.size)
        assertEquals(NoHaptic, lastHaptic())
    }

    @Test fun aLongPressWhileAFingerHoldsTheWindowWheelLeavesTheRailUnderIt() {
        state = state.copy(windows = state.windows + WindowInfo("w2", layout = LayoutNode(block = "b")))
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        val strip = compose.onAllNodes(hasContentDescription(WheelName)).fetchSemanticsNodes().single().boundsInRoot
        val button = compose.onNodeWithTag("rail-sidebar").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(0, strip.center); moveBy(androidx.compose.ui.geometry.Offset(0f, -viewConfiguration.touchSlop - 1f)) }
        repeat(80) { compose.mainClock.advanceTimeByFrame() }
        assertTrue("held, the wheel is up", compose.onAllNodes(hasContentDescription(WheelName)).fetchSemanticsNodes().isEmpty())
        forgetHaptic()
        // A second finger holds the sidebar button past the long press.
        compose.onRoot().performTouchInput { down(1, button.center) }
        repeat(80) { compose.mainClock.advanceTimeByFrame() }
        assertEquals("the rail stays under the wheel's finger", emptyList<RailFlip>(), rules.flipsAsked)
        assertNotEquals("no feel for a dropped long press", HapticFeedbackConstants.CONFIRM, lastHaptic())
        compose.onRoot().performTouchInput { up(1) }
        compose.onRoot().performTouchInput { up(0) }
        repeat(120) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(emptyList<RailFlip>(), rules.flipsAsked)
        // With the wheel let go, the long press moves the rail again.
        longPressSidebar()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false)), rules.flipsAsked)
    }

    @Test fun aLongPressWhileTwoFingersPinchTheOverviewLeavesTheRailBesideThem() {
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        val pane = compose.onNodeWithTag("pane-area").fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithTag("rail-sidebar").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        // Two fingers come together past the smallest text size: the overview opens part way under them, and they hold it.
        compose.onRoot().performTouchInput { pinchIn(pane.center, from = pane.width * 0.4f, to = pane.width * 0.16f) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertTrue("the overview is part way open, the text on its way back", conn!!.scaleOf("a") < 1f)
        forgetHaptic()
        // A third finger holds the sidebar button past the long press.
        compose.onRoot().performTouchInput { down(2, button.center) }
        repeat(80) { compose.mainClock.advanceTimeByFrame() }
        assertEquals("the rail stays beside the pinch", emptyList<RailFlip>(), rules.flipsAsked)
        assertNotEquals("no feel for a dropped long press", HapticFeedbackConstants.CONFIRM, lastHaptic())
        compose.onRoot().performTouchInput { up(2); up(1); up(0) }
        repeat(120) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(emptyList<RailFlip>(), rules.flipsAsked)
        // With the fingers lifted, the long press moves the rail again.
        longPressSidebar()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false)), rules.flipsAsked)
    }

    @Test fun theLongPressFeelsNothingWithHapticsOff() {
        val rules = workspace(RailSwitchAction.LongPressSidebar, haptics = false)
        forgetHaptic()
        longPressSidebar()
        assertEquals(1, rules.flipsAsked.size)
        assertEquals(NoHaptic, lastHaptic())
    }

    private companion object {
        /** What [lastHaptic] gives when nothing was played: no haptic constant is negative. */
        const val NoHaptic = -1
    }
}
