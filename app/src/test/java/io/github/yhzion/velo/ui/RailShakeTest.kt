package io.github.yhzion.velo.ui

import android.app.Application
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.RailNative
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

/**
 * The shake that moves the rail (#301): the workspace feels shakes only while the core's rules say the shake is the
 * switch action now ([RailRules.activeAction], here a [FakeRailRules]), the workspace is resumed and the settings are
 * closed. Each shake moves the rail once, unless an overlay, a window that took the focus, a finger on the window
 * wheel or any finger down on the workspace holds it: then it is dropped, and the sensor stays on. The sensor is the core's; here a
 * [FakeRailShake] is shaken by the test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailShakeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null
    private var settingsOpen by mutableStateOf(false)
    /** Whether an app dialog is up beside the workspace, as MainActivity puts the SSH questions over it. */
    private var dialogShown by mutableStateOf(false)
    private val lifecycle = TestLifecycle()

    private var state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    /** The workspace's lifecycle, which the test pauses and resumes. */
    private class TestLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The workspace with [rules] and [shake], in Dynamic with the shake saved unless [setUp] says otherwise. */
    private fun workspace(rules: FakeRailRules, shake: FakeRailShake, setUp: AppController.() -> Unit = {}): AppController {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), rules, FakeRailTapJudges()::make, shake, FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveRailPosition(RailPosition.Dynamic)
        app.settings.saveRailSwitchAction(RailSwitchAction.Shake)
        app.setUp()
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle, LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalPaneMoveRules provides FakePaneMoveRules(),
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = settingsOpen, onSettings = {}, onTailscale = {})
                    if (dialogShown) VeloDialog(DialogTitle, onDismissRequest = {}, confirmText = "Trust", onConfirm = {})
                }
            }
        }
        settle()
        return app
    }

    @Test fun theAppAsksTheCoreForTheSensorAndKnowsNoneUntilItAnswers() {
        val none = FakeRailShake(sensorCode = 0, answersAtOnce = false)
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, none, FakeKeySoundCore()).also { app = it }
        assertEquals(RailNative.SENSOR_UNKNOWN, app.shakeSensor)
        none.answerSensor()
        assertEquals(0, app.shakeSensor)
        app.destroy()
        val accelerometer = FakeRailShake(sensorCode = 2)
        assertEquals(2, AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, accelerometer, FakeKeySoundCore())
            .also { this.app = it }.shakeSensor)
    }

    @Test fun shakesAreFeltWhileTheShakeIsTheSwitchAction() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake)
        workspace(rules, shake)
        assertTrue(shake.running)
        assertEquals(listOf(Surface.ROTATION_0), shake.startedAt)
        assertTrue("asked with the core's sensor answer: ${rules.askedWithSensor}", rules.askedWithSensor.isNotEmpty() && rules.askedWithSensor.all { it == 1 })
    }

    @Test fun theRulesHearTheSensorNotKnownUntilTheAnswerAndThenTheAnswer() {
        val shake = FakeRailShake(sensorCode = 2, answersAtOnce = false)
        val rules = FakeRailRules(active = RailSwitchAction.Shake)
        workspace(rules, shake)
        assertTrue("before the answer: ${rules.askedWithSensor}", rules.askedWithSensor.isNotEmpty() && rules.askedWithSensor.all { it == RailNative.SENSOR_UNKNOWN })
        // The rules said the shake is the action, sensor or not yet: the sensor is on, and the answer does not turn it off and on.
        assertTrue(shake.running)
        rules.askedWithSensor.clear()
        compose.runOnUiThread { shake.answerSensor() }
        settle()
        assertEquals(listOf(2), rules.askedWithSensor.distinct())
        assertTrue(shake.running)
        assertEquals(1, shake.startedAt.size)
    }

    @Test fun noShakeIsFeltForAFixedRail() {
        val shake = FakeRailShake()
        workspace(FakeRailRules(active = null), shake) { settings.saveRailPosition(RailPosition.Right) }
        assertFalse(shake.running)
        assertEquals(emptyList<Int>(), shake.startedAt)
    }

    @Test fun anotherSwitchActionStopsTheShake() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake)
        val app = workspace(rules, shake)
        assertTrue(shake.running)

        // The switch action changed in the settings: the core now gives the double tap.
        rules.active = RailSwitchAction.DoubleTapRail
        app.settings.saveRailSwitchAction(RailSwitchAction.DoubleTapRail)
        settle()
        assertFalse(shake.running)
        assertEquals(1, shake.stops)

        // Back to the shake, then a fixed rail, which no action moves.
        rules.active = RailSwitchAction.Shake
        app.settings.saveRailSwitchAction(RailSwitchAction.Shake)
        settle()
        assertTrue(shake.running)
        rules.active = null
        app.settings.saveRailPosition(RailPosition.Left)
        settle()
        assertFalse(shake.running)
        assertEquals(2, shake.stops)
    }

    @Test fun theSettingsStopTheShakeUntilTheyClose() {
        val shake = FakeRailShake()
        workspace(FakeRailRules(active = RailSwitchAction.Shake), shake)
        assertTrue(shake.running)
        settingsOpen = true
        settle()
        assertFalse(shake.running)
        settingsOpen = false
        settle()
        assertTrue(shake.running)
        assertEquals(2, shake.startedAt.size)
    }

    /**
     * The workspace's window gaining or losing the focus to a window over it. On a device the window manager does it as
     * a dialog opens and closes; Robolectric moves no focus, so the test hands it over.
     */
    private fun workspaceWindowFocused(focused: Boolean) {
        Shadow.extract<ShadowViewRootImpl>(view.rootView.parent).callWindowFocusChanged(focused)
    }

    /** Whether the last haptic of the workspace was the confirm a moved rail gives. */
    private fun confirmed() = shadowOf(view).lastHapticFeedbackPerformed() == HapticFeedbackConstants.CONFIRM

    @Test fun anOverlayOfTheWorkspaceDropsTheShakeAndKeepsTheSensorOn() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        // The sidebar covers no pane on its own: a shake moves the rail.
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        assertTrue("the palette is open", compose.onAllNodes(hasSetTextAction() and hasContentDescription("Command Palette")).fetchSemanticsNodes().isNotEmpty())
        shake.shake()
        settle()
        assertEquals(emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        assertFalse("no feel for a dropped shake", confirmed())
        // The sensor stayed on through it: not stopped, not started again.
        assertTrue(shake.running)
        assertEquals(0, shake.stops)
        assertEquals(1, shake.startedAt.size)
    }

    @Test fun aDialogOverTheWorkspaceDropsTheShake() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        // An app dialog is a window of its own over the workspace's, and takes the focus from it.
        dialogShown = true
        workspaceWindowFocused(false)
        settle()
        assertTrue("the dialog is up", compose.onAllNodes(hasText(DialogTitle)).fetchSemanticsNodes().isNotEmpty())
        shake.shake()
        settle()
        assertEquals(emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        assertFalse("no feel for a dropped shake", confirmed())
        assertTrue(shake.running)
        assertEquals(1, shake.startedAt.size)

        // Closed, the next shake moves the rail.
        dialogShown = false
        workspaceWindowFocused(true)
        settle()
        shake.shake()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, false)), rules.flipsAsked)
        assertTrue(app.settings.railOnLeft)
        assertTrue(confirmed())
    }

    @Test fun aFingerHoldingTheWindowWheelDropsTheShake() {
        state = state.copy(windows = state.windows + WindowInfo("w2", layout = LayoutNode(block = "b")))
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        val strip = compose.onAllNodes(hasContentDescription(WheelName)).fetchSemanticsNodes().single().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(strip.center); moveBy(Offset(0f, -viewConfiguration.touchSlop - 1f)) }
        repeat(80) { compose.mainClock.advanceTimeByFrame() }
        assertTrue("held, the wheel is up in the strip's place", compose.onAllNodes(hasContentDescription(WheelName)).fetchSemanticsNodes().isEmpty())
        compose.runOnUiThread { shake.shake() }
        repeat(40) { compose.mainClock.advanceTimeByFrame() }
        assertEquals("the rail stays under the finger", emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        assertFalse("no feel for a dropped shake", confirmed())

        // Let go, the wheel picks and closes; the dropped shake is not kept for later, and the next one moves the rail.
        compose.onRoot().performTouchInput { up() }
        repeat(120) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        shake.shake()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, false)), rules.flipsAsked)
        assertTrue(app.settings.railOnLeft)
        assertTrue(confirmed())
    }

    @Test fun aFingerOnAPaneDropsTheShakeAndItsLiftLetsTheNextOneMove() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        // The rail is on the right: the middle of the workspace is the pane's.
        val panes = compose.onNodeWithTag("screen-workspace").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(panes.center) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread { shake.shake() }
        assertEquals("the rail stays beside the thumb", emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        assertFalse("no feel for a dropped shake", confirmed())
        // Not for an overlay: the press is too short for the pane's menu.
        assertTrue("no overlay is up", compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())

        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals("the dropped shake is not kept", emptyList<RailFlip>(), rules.flipsAsked)
        shake.shake()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, false)), rules.flipsAsked)
        assertTrue(app.settings.railOnLeft)
        assertTrue(confirmed())
        assertTrue(shake.running)
        assertEquals(1, shake.startedAt.size)
    }

    @Test fun aFingerOnTheWorkspacesOuterMarginDropsTheShake() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        // The rail is on the right: the window's left edge is the outer margin, outside the panes, the key bar and the rail.
        val window = compose.onNodeWithTag("screen-workspace").fetchSemanticsNode().boundsInRoot
        val pane = compose.onNodeWithTag("pane-area").fetchSemanticsNode().boundsInRoot
        assertTrue("the margin is left of the pane: $window, $pane", pane.left > window.left + 2f)
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(Offset(window.left + 1f, window.center.y)) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread { shake.shake() }
        assertEquals("the rail stays beside the thumb on the edge", emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        assertFalse("no feel for a dropped shake", confirmed())

        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        shake.shake()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, false)), rules.flipsAsked)
        assertTrue(app.settings.railOnLeft)
    }

    /** The pinch's fingers are down as well, so the finger down on the workspace drops this shake too, not only the pinch. */
    @Test fun aPinchOfTheOverviewDropsTheShake() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        val pane = compose.onNodeWithTag("pane-area").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        // Two fingers come together past the smallest text size: the pinch opens the overview part way, and holds it.
        compose.onRoot().performTouchInput { pinchIn(pane.center, from = pane.width * 0.4f, to = pane.width * 0.16f) }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertTrue("the overview is part way open, the text on its way back", conn!!.scaleOf("a") < 1f)
        compose.runOnUiThread { shake.shake() }
        assertEquals("the rail stays beside the pinch", emptyList<RailFlip>(), rules.flipsAsked)
        assertFalse(app.settings.railOnLeft)
        assertFalse("no feel for a dropped shake", confirmed())
        compose.onRoot().performTouchInput { up(0); up(1) }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals("the dropped shake is not kept", emptyList<RailFlip>(), rules.flipsAsked)
    }

    @Test fun aPausedWorkspaceFeelsNoShake() {
        val shake = FakeRailShake()
        workspace(FakeRailRules(active = RailSwitchAction.Shake), shake)
        lifecycle.registry.currentState = Lifecycle.State.STARTED
        settle()
        assertFalse(shake.running)
        lifecycle.registry.currentState = Lifecycle.State.RESUMED
        settle()
        assertTrue(shake.running)
    }

    @Test fun oneShakeMovesTheRailOnceWithOneConfirm() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake)
        shake.shake()
        settle()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, false)), rules.flipsAsked)
        assertEquals(RailPosition.Dynamic, app.settings.railPosition)
        assertTrue(app.settings.railOnLeft)
        assertEquals(HapticFeedbackConstants.CONFIRM, shadowOf(view).lastHapticFeedbackPerformed())
        // The move keeps the sensor on: it is not started again.
        assertTrue(shake.running)
        assertEquals(1, shake.startedAt.size)
    }

    @Test fun withHapticsOffAShakeMovesTheRailWithoutAFeel() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake, flipped = RailFlip(RailPosition.Dynamic, onLeft = true))
        val app = workspace(rules, shake) { settings.saveHaptics(false) }
        shake.shake()
        settle()
        assertTrue(app.settings.railOnLeft)
        assertEquals(-1, shadowOf(view).lastHapticFeedbackPerformed())
    }

    @Test fun aTurnOfTheScreenTurnsTheShake() {
        val shake = FakeRailShake()
        workspace(FakeRailRules(active = RailSwitchAction.Shake), shake)
        shadowOf(view.display).setRotation(Surface.ROTATION_180)
        settle()
        assertEquals(Surface.ROTATION_180, shake.rotatedTo.lastOrNull())
        assertEquals(1, shake.startedAt.size)
    }
}

private const val DialogTitle = "Trust this host?"

/**
 * Two fingers (pointers 0 and 1) land [from] px either side of [center] and come in to [to] px in ten moves, and stay
 * down: a pinch in, which past the smallest text size opens the overview. The first move is the touch slop's: the
 * pinch's ratio counts from the second.
 */
internal fun TouchInjectionScope.pinchIn(center: Offset, from: Float, to: Float) {
    down(0, center - Offset(from, 0f))
    down(1, center + Offset(from, 0f))
    for (i in 1..10) {
        val half = from + (to - from) * i / 10
        updatePointerTo(0, center - Offset(half, 0f))
        updatePointerTo(1, center + Offset(half, 0f))
        move()
    }
}
