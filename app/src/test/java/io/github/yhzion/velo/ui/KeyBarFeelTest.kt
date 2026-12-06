package io.github.yhzion.velo.ui

import android.app.Application
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings as SystemSettings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewConfiguration
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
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
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.KeyTouch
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
 * The key bar's keys on the workspace tell what happens to them, and each moment is felt (#384): a finger landing and
 * leaving, a touch taken away, a hold, a screen reader's click, a modifier before and after it latches. What happens
 * and what is felt are the core's tables (`KeyStroke.zig`, `KeyFeel.zig`); here the fakes give the answers the test
 * chose, and the test checks what the workspace asks them and plays: through a fake device ([RecordingHapticOutput]),
 * the view (a device that does not compose) or the vibrator (one that does). Each key feel preset (#401) reaches the
 * rules, and its answer the device.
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
    private val feel = FakeKeyFeelRules()
    private val strokes = FakeKeyStrokeRules()
    private val out = RecordingHapticOutput()
    /** The time on the clock the touches are told by ([LocalUptimeMillis]). */
    private var now = 10_000L

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    /**
     * The workspace with the default keys (`/`, Ctrl, Esc, Tab, the arrows, Backspace), its haptics [output] ([out]
     * unless given) and the Haptic feedback setting [haptics].
     */
    private fun workspace(output: (View) -> HapticOutput = { out }, haptics: Boolean = true, lockRules: ModifierLockRules = FakeModifierLockRules()) {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveHaptics(haptics)
        compose.setContent {
            view = LocalView.current
            val given = remember(view) { output(view) }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalKeyFeelRules provides feel, LocalKeyStrokeRules provides strokes, LocalHapticOutput provides given,
                LocalModifierLockRules provides lockRules, LocalUptimeMillis provides { now },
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

    private fun mark(m: KeyMoment) = FakeKeyFeelRules.mark(m)
    private fun asked(g: KeyCapGroup, m: KeyMoment, latched: Boolean = false) = Triple(g, m, latched)

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", -1)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    @Test fun aTapTellsDownUpAndTheSendAndEachKeyIsFeltWithItsGroup() {
        workspace()
        tap("Esc")
        tap("Tab")
        tap("Left")
        // Each key's state is passed back; whether a hold repeats the key goes with each question.
        assertEquals(listOf(StrokeEvent.Down, StrokeEvent.Up, StrokeEvent.Sent).let { it + it + it }, strokes.asked.map { it.second })
        assertEquals(listOf(false, false, false, false, false, false, true, true, true), strokes.asked.map { it.third })
        assertEquals(listOf(
            asked(KeyCapGroup.Escape, KeyMoment.Down), asked(KeyCapGroup.Escape, KeyMoment.Up),
            asked(KeyCapGroup.Base, KeyMoment.Down), asked(KeyCapGroup.Base, KeyMoment.Up),
            asked(KeyCapGroup.Navigation, KeyMoment.Down), asked(KeyCapGroup.Navigation, KeyMoment.Up),
        ), feel.asked)
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Up).let { it + it + it }.map(::mark), out.played)
    }

    @Test fun aModifierIsAskedWithItsLatchAsTheFingerLeaves() {
        workspace(lockRules = FakeModifierLockRules(timed = true))
        val past = ViewConfiguration.getDoubleTapTimeout() + 100L
        tap("Ctrl")
        now += past
        tap("Ctrl")
        // Latched as the first tap's finger left: the second tap, after the double-tap timeout, carries the latch, and its
        // finger up lets it go.
        assertEquals(listOf(
            asked(KeyCapGroup.Modifier, KeyMoment.Down), asked(KeyCapGroup.Modifier, KeyMoment.Up),
            asked(KeyCapGroup.Modifier, KeyMoment.Down, true), asked(KeyCapGroup.Modifier, KeyMoment.Up, true),
        ), feel.asked)
        // And it is free again: the next tap, after the timeout too, is asked unlatched.
        now += past
        tap("Ctrl")
        assertEquals(asked(KeyCapGroup.Modifier, KeyMoment.Up), feel.asked.last())
        // A second tap within the timeout locks it: it lands latched, and its finger's leaving is the latch, not the release.
        tap("Ctrl")
        assertEquals(listOf(asked(KeyCapGroup.Modifier, KeyMoment.Down, true), asked(KeyCapGroup.Modifier, KeyMoment.Up)), feel.asked.takeLast(2))
    }

    @Test fun aTouchTakenAwayTellsTheCancelAndSendsNothing() {
        workspace()
        key("Tab").performTouchInput { down(center) }
        compose.waitForIdle()
        key("Tab").performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(listOf(StrokeEvent.Down, StrokeEvent.Cancel), strokes.asked.map { it.second })
        assertEquals(listOf(asked(KeyCapGroup.Base, KeyMoment.Down), asked(KeyCapGroup.Base, KeyMoment.Cancel)), feel.asked)
        // A modifier taken away does not latch: its next tap is asked unlatched.
        key("Ctrl").performTouchInput { down(center) }
        compose.waitForIdle()
        key("Ctrl").performTouchInput { cancel() }
        compose.waitForIdle()
        tap("Ctrl")
        assertEquals(asked(KeyCapGroup.Modifier, KeyMoment.Down), feel.asked[feel.asked.size - 2])
    }

    @Test fun aHoldTellsEachSendAsTheHoldsAndTheFingerUpAfterThem() {
        workspace()
        compose.mainClock.autoAdvance = false
        key("Left").performTouchInput { down(center) }
        // Past the long press and many repeats of 60 ms.
        compose.mainClock.advanceTimeBy(1_000)
        key("Left").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val events = strokes.asked.map { it.second }
        assertEquals(StrokeEvent.Down, events.first())
        assertEquals("the long press's send", StrokeEvent.Sent, events[1])
        assertEquals(StrokeEvent.Up, events.last())
        val repeats = events.drop(2).dropLast(1)
        assertTrue("$events", repeats.size >= 5 && repeats.all { it == StrokeEvent.SentRepeat })
        assertTrue("Left repeats", strokes.asked.all { it.third })
        assertEquals(mark(KeyMoment.Repeat), out.played[1])
    }

    @Test fun aScreenReadersClickIsAskedAsASendWithNoTouch() {
        strokes.answers = mapOf(StrokeEvent.Sent to StrokeStep(StrokeStep.Idle, KeyMoment.Click))
        workspace()
        // The click a screen reader makes: the key's own action, no pointer.
        for (name in listOf("Escape", "Control", "Control")) compose.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(List(3) { Triple(0, StrokeEvent.Sent, false) }, strokes.asked)
        assertEquals(listOf(
            asked(KeyCapGroup.Escape, KeyMoment.Click), asked(KeyCapGroup.Modifier, KeyMoment.Click),
            asked(KeyCapGroup.Modifier, KeyMoment.Click, true),
        ), feel.asked)
    }

    @Test fun theHapticFeedbackSettingOffFeelsNothing() {
        workspace(haptics = false)
        tap("Esc")
        tap("Ctrl")
        assertEquals(emptyList<Haptic>(), out.played)
        assertEquals(emptyList<Any>(), feel.asked)
        // What happened is still told: another sense may take it.
        assertEquals(6, strokes.asked.size)
    }

    @Test fun androidsTouchVibrationOffSilencesAComposition() {
        SystemSettings.System.putInt(ApplicationProvider.getApplicationContext<Application>().contentResolver, SystemSettings.System.HAPTIC_FEEDBACK_ENABLED, 0)
        feel.byMoment = mapOf(KeyMoment.Down to Haptic.Compose(listOf(FeelStep(1, 0.7f, 0, FeelStrength.Press))))
        workspace()
        tap("Esc")
        // The composition is not played; the constant goes to the view, which follows the setting itself.
        assertEquals(listOf(mark(KeyMoment.Up)), out.played)
    }

    @Test fun aDeviceThatDoesNotComposePlaysTheConstantsThroughTheView() {
        // Robolectric's vibrator plays no primitive; asked at once.
        workspace({ v -> DeviceHapticOutput(v) { it() } })
        forgetHaptic()
        key("Tab").performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(mark(KeyMoment.Down).constant, lastHaptic())
        key("Tab").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(mark(KeyMoment.Up).constant, lastHaptic())
        assertEquals("the rules hear a device that composes nothing", 0, feel.supported)
    }

    @Test fun aDeviceThatComposesPlaysTheCompositionThroughTheVibratorAsTouchFeedback() {
        val vibrator = ApplicationProvider.getApplicationContext<Application>().getSystemService(VibratorManager::class.java).defaultVibrator
        val shadow = shadowOf(vibrator)
        shadow.setSupportedPrimitives(HapticPrimitive.entries.map { it.code })
        feel.exact = mapOf(asked(KeyCapGroup.Modifier, KeyMoment.Up) to Haptic.Compose(listOf(
            FeelStep(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f, 0, FeelStrength.CatchClick),
            FeelStep(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f, 35, FeelStrength.CatchTick),
        )))
        // Asked at once, so that the first press already knows.
        workspace({ v -> DeviceHapticOutput(v) { it() } })
        forgetHaptic()
        tap("Ctrl")
        assertEquals("the rules hear what the vibrator plays", RecordingHapticOutput.AllPrimitives, feel.supported)
        // The last vibration: the catch as the rules gave it, its tick's 35 ms pause after the click passed on as it is,
        // as touch feedback.
        assertEquals(listOf(
            ShadowVibrator.PrimitiveEffect(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f, 0),
            ShadowVibrator.PrimitiveEffect(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f, 35),
        ), shadow.primitiveSegmentsInPrimitiveEffects)
        assertEquals(VibrationAttributes.USAGE_TOUCH, (shadow.vibrationAttributesFromLastVibration as VibrationAttributes).usage)
        // The press before it was a constant: through the view.
        assertEquals(mark(KeyMoment.Down).constant, lastHaptic())
    }

    @Test fun theStoredKeyFeelPresetIsTheOneTheWorkspaceFeels() {
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("velo", Context.MODE_PRIVATE)
            .edit().putString("keySound", "blue").commit()
        val landing = Haptic.Compose(listOf(FeelStep(7, 0.6f, 0, FeelStrength.Press), FeelStep(1, 0.7f, 0, FeelStrength.Follow)))
        feel.byPreset = mapOf((KeyFeelPreset.Blue to KeyMoment.Down) to landing)
        workspace()
        tap("Tab")
        assertEquals(listOf(KeyFeelPreset.Blue, KeyFeelPreset.Blue), feel.presets)
        assertEquals(listOf(landing, mark(KeyMoment.Up)), out.played)
    }

    @Test fun aKeyFeelPickedWhileTheWorkspaceShowsIsTheNextPresssFeel() {
        workspace()
        tap("Tab")
        // As the settings' Key feel picks it (#402).
        compose.runOnIdle { app!!.settings.saveKeySound("blue") }
        compose.waitForIdle()
        tap("Tab")
        assertEquals(listOf(KeyFeelPreset.Hand, KeyFeelPreset.Hand, KeyFeelPreset.Blue, KeyFeelPreset.Blue), feel.presets)
    }

    @Test fun nothingStoredFeelsAsPebblesInHand() {
        workspace()
        tap("Esc")
        assertEquals(listOf(KeyFeelPreset.Hand, KeyFeelPreset.Hand), feel.presets)
    }

    @Test fun aPressInEachPresetReachesTheDeviceWithThatPresetsAnswer() {
        // The answer the test chose for each preset's press: its own scale, so no two are alike.
        val answers = KeyFeelPreset.entries.associateWith { p -> Haptic.Compose(listOf(FeelStep(1, (p.code + 1) / 10f, 0, FeelStrength.PressEscape))) }
        feel.byPreset = answers.mapKeys { (p, _) -> p to KeyMoment.Down }
        var preset by mutableStateOf(KeyFeelPreset.Default)
        lateinit var keys: KeyStrokes
        compose.setContent {
            CompositionLocalProvider(LocalKeyFeelRules provides feel, LocalKeyStrokeRules provides strokes, LocalHapticOutput provides out) {
                // As the workspace has it: the strokes told to the player, the player feeling the setting's preset.
                keys = rememberKeyStrokes(rememberKeyFeel(on = true, preset = preset))
            }
        }
        for (p in KeyFeelPreset.entries) {
            preset = p
            compose.waitForIdle()
            compose.runOnIdle { keys.touch("Esc", KeyCapGroup.Escape, KeyTouch.Down, repeats = false, latched = false) }
        }
        assertEquals(KeyFeelPreset.entries, feel.presets)
        assertEquals(KeyFeelPreset.entries.map { answers.getValue(it) }, out.played)
    }

    @Test fun aDeviceThatComposesTellsTheRulesHowLongItsPrimitivesLast() {
        val vibrator = ApplicationProvider.getApplicationContext<Application>().getSystemService(VibratorManager::class.java).defaultVibrator
        val shadow = shadowOf(vibrator)
        shadow.setSupportedPrimitives(HapticPrimitive.entries.map { it.code })
        // A length of its own for each primitive, so that a mix-up shows.
        shadow.setPrimitiveDurations(VibrationEffect.Composition.PRIMITIVE_CLICK, 12)
        shadow.setPrimitiveDurations(VibrationEffect.Composition.PRIMITIVE_THUD, 20)
        shadow.setPrimitiveDurations(VibrationEffect.Composition.PRIMITIVE_TICK, 6)
        shadow.setPrimitiveDurations(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 10)
        workspace({ v -> DeviceHapticOutput(v) { it() } })
        tap("Tab")
        assertEquals(12 or (20 shl 8) or (6 shl 16) or (10 shl 24), feel.lengths)
        assertEquals(RecordingHapticOutput.AllPrimitives, feel.supported)
    }

    @Test fun theEditorsLiftCrossDropAndRemoveAreTheTablesMoments() {
        lateinit var editorFeel: (Feel) -> Unit
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalKeyFeelRules provides feel, LocalHapticOutput provides out) {
                editorFeel = rememberKeyEditorFeel()
            }
        }
        compose.runOnIdle {
            for (f in listOf(Feel.Lift, Feel.Step, Feel.Confirm, Feel.Remove)) editorFeel(f)
        }
        assertEquals(listOf(KeyMoment.Lift, KeyMoment.Cross, KeyMoment.Drop, KeyMoment.Remove).map { asked(KeyCapGroup.Base, it) }, feel.asked)
        assertEquals(listOf(KeyMoment.Lift, KeyMoment.Cross, KeyMoment.Drop, KeyMoment.Remove).map(::mark), out.played)
        // Any other feel is the view's, as before.
        forgetHaptic()
        compose.runOnIdle { editorFeel(Feel.ThresholdOff) }
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE, lastHaptic())
        assertEquals(4, out.played.size)
    }
}
