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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import io.github.yhzion.velo.fidelity.fakeConnection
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
 * The shake that moves the rail (#301): the workspace feels shakes only while the core's rules say the shake is the
 * switch action now ([RailRules.activeAction], here a [FakeRailRules]), the workspace is resumed and nothing covers it,
 * and each shake moves the rail once. The sensor is the core's; here a [FakeRailShake] is shaken by the test.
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
    private val lifecycle = TestLifecycle()

    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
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
        val app = AppController(ApplicationProvider.getApplicationContext(), rules, FakeRailTapJudges()::make, shake).also { this.app = it }
        app.settings.saveRailPosition(RailPosition.Dynamic)
        app.settings.saveRailSwitchAction(RailSwitchAction.Shake)
        app.setUp()
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = settingsOpen, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        return app
    }

    @Test fun theAppAsksTheCoreWhetherAShakeCanBeFelt() {
        val none = FakeRailShake(sensorCode = 0)
        assertFalse(AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, none).also { app = it }.shakeAvailable)
        app?.destroy()
        val accelerometer = FakeRailShake(sensorCode = 2)
        assertTrue(AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, accelerometer).also { app = it }.shakeAvailable)
    }

    @Test fun shakesAreFeltWhileTheShakeIsTheSwitchAction() {
        val shake = FakeRailShake()
        val rules = FakeRailRules(active = RailSwitchAction.Shake)
        workspace(rules, shake)
        assertTrue(shake.running)
        assertEquals(listOf(Surface.ROTATION_0), shake.startedAt)
        assertTrue("asked with the core's sensor answer: ${rules.askedWithSensor}", rules.askedWithSensor.isNotEmpty() && rules.askedWithSensor.all { it })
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

    @Test fun anOverlayOfTheWorkspaceStopsTheShake() {
        val shake = FakeRailShake()
        workspace(FakeRailRules(active = RailSwitchAction.Shake), shake)
        // The sidebar covers no pane on its own: the shake goes on.
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        assertTrue(shake.running)
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        assertTrue("the palette is open", compose.onAllNodes(hasSetTextAction() and hasContentDescription("Command Palette")).fetchSemanticsNodes().isNotEmpty())
        assertFalse(shake.running)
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
