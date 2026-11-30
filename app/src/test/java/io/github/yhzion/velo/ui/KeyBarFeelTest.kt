package io.github.yhzion.velo.ui

import android.app.Application
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings as SystemSettings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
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
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowVibrator
import org.robolectric.util.ReflectionHelpers

/**
 * The key bar's keys are felt on the workspace (#384): as the finger lands and as it leaves, a modifier's catch as it
 * latches and one tick as it lets go, a tick for each key a hold sends, and nothing more for a touch that turns into a
 * scroll or is taken away. The table's answers are the fake's ([FakeKeyFeelRules]); what is played is recorded by a
 * fake device ([RecordingHapticOutput]) or seen on the view (a device that does not compose) and the vibrator (one
 * that does).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class KeyBarFeelTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    /** The workspace with the default keys (`/`, Ctrl, Esc, Tab, the arrows, Backspace), its haptics [output], or the device's. */
    private fun workspace(output: ((View) -> HapticOutput)? = null, haptics: Boolean = true) {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake()).also { this.app = it }
        app.settings.saveHaptics(haptics)
        compose.setContent {
            view = LocalView.current
            val given = remember(view) { output?.invoke(view) }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalHapticOutput provides given,
            ) { VeloTheme(UiSize.Medium) {
                Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = false, onSettings = {}, onTailscale = {})
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun key(key: String) = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true)

    private fun tap(k: String) {
        key(k).performTouchInput { down(center); up() }
        compose.waitForIdle()
    }

    private fun press(p: HapticPrimitive, s: FeelStrength, scale: Float, delay: Int = 0) = FeelStep(p.code, scale, delay, s)
    private fun composed(vararg steps: FeelStep) = Haptic.Compose(steps.toList())

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", -1)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    @Test fun eachKeyIsFeltAsTheFingerLandsAsHardAsItLooksHeavyAndLightlyAsItLeaves() {
        val out = RecordingHapticOutput()
        workspace({ out })
        tap("Esc")
        tap("Tab")
        tap("Left")
        val release = composed(press(HapticPrimitive.Tick, FeelStrength.Release, 0.3f))
        assertEquals(listOf(
            composed(press(HapticPrimitive.Click, FeelStrength.PressEscape, 1f)), release,
            composed(press(HapticPrimitive.Click, FeelStrength.Press, 0.7f)), release,
            composed(press(HapticPrimitive.Click, FeelStrength.PressNavigation, 0.55f)), release,
        ), out.played)
    }

    @Test fun aModifierCatchesAsTheFingerLeavesAndLetsGoWithOneTick() {
        val out = RecordingHapticOutput()
        workspace({ out })
        val down = composed(press(HapticPrimitive.Click, FeelStrength.PressModifier, 0.7f))
        tap("Ctrl")
        assertEquals(listOf(down, composed(press(HapticPrimitive.Click, FeelStrength.CatchClick, 0.8f), press(HapticPrimitive.Tick, FeelStrength.CatchTick, 0.5f, 35))), out.played)
        out.played.clear()
        tap("Ctrl")
        assertEquals(listOf(down, composed(press(HapticPrimitive.Tick, FeelStrength.Unlatch, 0.6f))), out.played)
        out.played.clear()
        // Latched again, then used by the next key: that key is felt as its own, and Ctrl is free with no feel of its own.
        tap("Ctrl")
        out.played.clear()
        tap("Tab")
        assertEquals(listOf(composed(press(HapticPrimitive.Click, FeelStrength.Press, 0.7f)), composed(press(HapticPrimitive.Tick, FeelStrength.Release, 0.3f))), out.played)
    }

    @Test fun aTouchTakenAwayIsFeltOnlyAsItLanded() {
        val out = RecordingHapticOutput()
        workspace({ out })
        key("Tab").performTouchInput { down(center) }
        compose.waitForIdle()
        key("Tab").performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(listOf(composed(press(HapticPrimitive.Click, FeelStrength.Press, 0.7f))), out.played)
        // And a modifier taken away neither catches nor latches.
        out.played.clear()
        key("Ctrl").performTouchInput { down(center) }
        compose.waitForIdle()
        key("Ctrl").performTouchInput { cancel() }
        compose.waitForIdle()
        tap("Tab")
        assertEquals(3, out.played.size)
        assertEquals(composed(press(HapticPrimitive.Tick, FeelStrength.Release, 0.3f)), out.played.last())
    }

    @Test fun eachKeyAHeldKeySendsTicks() {
        val out = RecordingHapticOutput()
        workspace({ out })
        compose.mainClock.autoAdvance = false
        key("Left").performTouchInput { down(center) }
        // Past the long press and many repeats of 60 ms.
        compose.mainClock.advanceTimeBy(1_000)
        key("Left").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val tick = composed(press(HapticPrimitive.LowTick, FeelStrength.Repeat, 0.4f))
        assertEquals(composed(press(HapticPrimitive.Click, FeelStrength.PressNavigation, 0.55f)), out.played.first())
        assertEquals(composed(press(HapticPrimitive.Tick, FeelStrength.Release, 0.3f)), out.played.last())
        val ticks = out.played.drop(1).dropLast(1)
        assertTrue("$ticks", ticks.size >= 5 && ticks.all { it == tick })
    }

    @Test fun theHapticFeedbackSettingOffFeelsNothing() {
        val out = RecordingHapticOutput()
        workspace({ out }, haptics = false)
        tap("Esc")
        tap("Ctrl")
        assertEquals(emptyList<Haptic>(), out.played)
    }

    @Test fun androidsTouchVibrationOffSilencesTheComposition() {
        SystemSettings.System.putInt(ApplicationProvider.getApplicationContext<Application>().contentResolver, SystemSettings.System.HAPTIC_FEEDBACK_ENABLED, 0)
        val out = RecordingHapticOutput()
        workspace({ out })
        tap("Esc")
        assertEquals(emptyList<Haptic>(), out.played)
    }

    @Test fun aDeviceThatDoesNotComposeFeelsTheKeyboardsConstants() {
        // Robolectric's vibrator plays no primitive: the plain column, through the view.
        workspace()
        forgetHaptic()
        key("Tab").performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(HapticFeedbackConstants.KEYBOARD_PRESS, lastHaptic())
        key("Tab").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(HapticFeedbackConstants.KEYBOARD_RELEASE, lastHaptic())
        tap("Ctrl")
        assertEquals(HapticFeedbackConstants.TOGGLE_ON, lastHaptic())
        tap("Ctrl")
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, lastHaptic())
        // A touch taken away: the press was felt, and nothing after it.
        forgetHaptic()
        key("Esc").performTouchInput { down(center) }
        compose.waitForIdle()
        forgetHaptic()
        key("Esc").performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(-1, lastHaptic())
        // Each key a hold sends: the clock's tick.
        compose.mainClock.autoAdvance = false
        key("Left").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, lastHaptic())
        key("Left").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test fun aDeviceThatComposesPlaysTheCatchThroughTheVibratorAsTouchFeedback() {
        val vibrator = ApplicationProvider.getApplicationContext<Application>().getSystemService(VibratorManager::class.java).defaultVibrator
        val shadow = shadowOf(vibrator)
        shadow.setSupportedPrimitives(HapticPrimitive.entries.map { it.code })
        // Asked at once, so that the first press already knows.
        workspace({ v -> DeviceHapticOutput(v) { it() } })
        tap("Ctrl")
        // The last vibration: the catch, its tick 35 ms after its click.
        assertEquals(listOf(
            ShadowVibrator.PrimitiveEffect(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f, 0),
            ShadowVibrator.PrimitiveEffect(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f, 35),
        ), shadow.primitiveSegmentsInPrimitiveEffects)
        val usage = shadow.vibrationAttributesFromLastVibration as android.os.VibrationAttributes
        assertEquals(android.os.VibrationAttributes.USAGE_TOUCH, usage.usage)
    }

    @Test fun theEditorsLiftCrossDropAndRemoveAreTheTablesMoments() {
        val out = RecordingHapticOutput()
        lateinit var feel: (Feel) -> Unit
        compose.setContent {
            CompositionLocalProvider(LocalKeyFeelRules provides FakeKeyFeelRules(), LocalHapticOutput provides out) {
                feel = rememberKeyEditorFeel()
            }
        }
        compose.runOnIdle {
            for (f in listOf(Feel.Lift, Feel.Step, Feel.Confirm, Feel.Remove)) feel(f)
        }
        assertEquals(listOf(
            composed(press(HapticPrimitive.Thud, FeelStrength.Lift, 0.6f)),
            Haptic.Constant(HapticFeedbackConstants.SEGMENT_TICK),
            Haptic.Constant(HapticFeedbackConstants.CONFIRM),
            Haptic.Constant(HapticFeedbackConstants.REJECT),
        ), out.played)
    }
}
