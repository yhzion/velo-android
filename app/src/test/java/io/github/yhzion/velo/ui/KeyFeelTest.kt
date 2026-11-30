package io.github.yhzion.velo.ui

import android.view.HapticFeedbackConstants
import io.github.yhzion.velo.ui.theme.KeyTouch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The key feel's and the key strokes' plumbing (#384): the core's answers unpacked, the codes the core's, the player's
 * gates, and each key's stroke state kept and passed back. The tables themselves are tested in `KeyFeel.zig` and
 * `KeyStroke.zig`; the fakes here give the answers each test chose.
 */
class KeyFeelTest {
    private val rules = FakeKeyFeelRules()
    private val output = RecordingHapticOutput()

    @Test fun anAnswerUnpacksAsTheCorePacksIt() {
        // The values of `test "pack"` in KeyFeel.zig.
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf(0)))
        assertEquals(Haptic.Constant(7), Haptic.unpack(intArrayOf(1, 7)))
        assertEquals(
            Haptic.Compose(listOf(FeelStep(1, 0.8f, 0, FeelStrength.CatchClick), FeelStep(7, 0.5f, 23, FeelStrength.CatchTick))),
            Haptic.unpack(intArrayOf(2, 1, 800, 0, 0, 5, 7, 500, 23, 0, 6)),
        )
        // Android 16: the tick 35 ms after the click starts.
        assertEquals(
            Haptic.Compose(listOf(FeelStep(1, 0.8f, 0, FeelStrength.CatchClick), FeelStep(7, 0.5f, 35, FeelStrength.CatchTick, fromStart = true))),
            Haptic.unpack(intArrayOf(2, 1, 800, 0, 0, 5, 7, 500, 35, 1, 6)),
        )
        assertEquals(Haptic.Compose(listOf(FeelStep(1, 0.55f, 0, FeelStrength.PressNavigation))), Haptic.unpack(intArrayOf(2, 1, 550, 0, 0, 2)))
        // Blue switches' press: the tick, then the click right behind it.
        assertEquals(
            Haptic.Compose(listOf(FeelStep(7, 0.6f, 0, FeelStrength.Press), FeelStep(1, 0.7f, 0, FeelStrength.Follow))),
            Haptic.unpack(intArrayOf(2, 7, 600, 0, 0, 0, 1, 700, 0, 0, 10)),
        )
        // Nothing for what the core never gives: no memory, an unknown kind, a step cut short.
        assertEquals(Haptic.None, Haptic.unpack(null))
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf()))
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf(3, 1)))
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf(2, 1, 800)))
        assertEquals("a step of the old four", Haptic.None, Haptic.unpack(intArrayOf(2, 1, 800, 0, 5)))
    }

    @Test fun aStepUnpacksAsTheCorePacksIt() {
        // The values of `test "pack and stepCodes"` in KeyStroke.zig.
        assertEquals(StrokeStep(1, KeyMoment.Down), StrokeStep.unpack(1 or (1 shl 8)))
        assertEquals(StrokeStep(0, null), StrokeStep.unpack(0))
        assertEquals(StrokeStep(3, KeyMoment.Up), StrokeStep.unpack(3 or (2 shl 8)))
        assertEquals(StrokeStep(2, KeyMoment.Repeat), StrokeStep.unpack(2 or (4 shl 8)))
        assertEquals(StrokeStep(0, KeyMoment.Click), StrokeStep.unpack(5 shl 8))
    }

    @Test fun eachCodeIsTheCores() {
        val feel = coreSource("KeyFeel.zig")
        val stroke = coreSource("KeyStroke.zig")
        for (m in KeyMoment.entries) assertTrue("Moment.${m.zigName} = ${m.code}", feel.section("Moment").has(m.zigName, m.code))
        // A key's moments are the stroke's, code for code; the editor's are the feel's alone.
        val strokeMoments = KeyMoment.entries.filter { it.code <= KeyMoment.Click.code }
        for (m in strokeMoments) assertTrue("KeyStroke Moment.${m.zigName} = ${m.code}", stroke.section("Moment").has(m.zigName, m.code))
        for (e in StrokeEvent.entries) assertTrue("Event.${e.zigName} = ${e.code}", stroke.section("Event").has(e.zigName, e.code))
        for (s in FeelStrength.entries) {
            assertTrue("Strength.${s.zigName} = ${s.code}", feel.section("Strength").has(s.zigName, s.code))
            assertEquals(s, FeelStrength.ofCode(s.code))
            assertEquals(s, FeelStrength.ofName(s.zigName))
        }
        for (p in HapticPrimitive.entries) assertTrue("Primitive.${p.zigName} = ${p.code}", feel.section("Primitive").has(p.zigName, p.code))
        for (p in KeyFeelPreset.entries) {
            assertTrue("Preset.${p.setting} = ${p.code}", feel.section("Preset").has(p.setting, p.code))
            assertEquals(p, KeyFeelPreset.ofSetting(p.setting))
        }
        assertTrue("Preset.default", feel.contains("pub const default: Preset = .${KeyFeelPreset.Default.setting};"))
        // Where each primitive's length sits, as the core reads it.
        for (p in HapticPrimitive.entries) assertTrue("lengthShift ${p.zigName}", Regex("""\.${p.zigName} => ${p.lengthShift},""").containsMatchIn(feel))
        // No value is the core's alone.
        assertEquals("Moment values", KeyMoment.entries.size, feel.section("Moment").valueCount())
        assertEquals("stroke Moment values", strokeMoments.size, stroke.section("Moment").valueCount())
        assertEquals("Event values", StrokeEvent.entries.size, stroke.section("Event").valueCount())
        assertEquals("Strength values", FeelStrength.entries.size, feel.section("Strength").valueCount())
        assertEquals("Primitive values", HapticPrimitive.entries.size, feel.section("Primitive").valueCount())
        assertEquals("Preset values", KeyFeelPreset.entries.size, feel.section("Preset").valueCount())
        // A packed step's size and the start-to-start delay type are the core's and Android's.
        assertTrue(feel.contains("pub const packed_step = ${Haptic.PackedStep};"))
        assertTrue(feel.section("DelayType").has("from_start", Haptic.DelayFromStart))
        assertEquals(android.os.VibrationEffect.Composition.DELAY_TYPE_RELATIVE_START_OFFSET, Haptic.DelayFromStart)
        assertEquals(android.os.VibrationEffect.Composition.DELAY_TYPE_PAUSE, 0)
        // Android's own codes.
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_CLICK, HapticPrimitive.Click.code)
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_THUD, HapticPrimitive.Thud.code)
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_TICK, HapticPrimitive.Tick.code)
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK, HapticPrimitive.LowTick.code)
    }

    @Test fun eachConstantOfTheCoreIsAndroids() {
        // Kotlin passes the core's constants to performHapticFeedback as they come: each must be Android's.
        val constants = coreSource("KeyFeel.zig").section("Constant")
        val android = mapOf(
            "long_press" to HapticFeedbackConstants.LONG_PRESS, "keyboard_press" to HapticFeedbackConstants.KEYBOARD_PRESS,
            "clock_tick" to HapticFeedbackConstants.CLOCK_TICK, "keyboard_release" to HapticFeedbackConstants.KEYBOARD_RELEASE,
            "confirm" to HapticFeedbackConstants.CONFIRM, "reject" to HapticFeedbackConstants.REJECT,
            "toggle_on" to HapticFeedbackConstants.TOGGLE_ON, "toggle_off" to HapticFeedbackConstants.TOGGLE_OFF,
            "segment_tick" to HapticFeedbackConstants.SEGMENT_TICK,
        )
        for ((name, code) in android) assertTrue("Constant.$name = $code", constants.has(name, code))
        assertEquals("Constant values", android.size, constants.valueCount())
    }

    @Test fun thePlayerPlaysAConstantThroughTheViewAndACompositionThroughTheVibrator() {
        val composed = Haptic.Compose(listOf(FeelStep(1, 1f, 0, FeelStrength.PressEscape)))
        rules.exact = mapOf(Triple(KeyCapGroup.Escape, KeyMoment.Down, false) to composed)
        val player = KeyFeelPlayer(rules, output, { true }, { true }, sdk = 34)
        player.play(KeyCapGroup.Escape, KeyMoment.Down)
        player.play(KeyCapGroup.Modifier, KeyMoment.Up, latched = true)
        assertEquals(listOf(composed, FakeKeyFeelRules.mark(KeyMoment.Up)), output.played)
        // The rules hear the key, the moment, the latch and what the device plays.
        assertEquals(listOf(Triple(KeyCapGroup.Escape, KeyMoment.Down, false), Triple(KeyCapGroup.Modifier, KeyMoment.Up, true)), rules.asked)
        assertEquals(RecordingHapticOutput.AllPrimitives, rules.supported)
        // Nothing is nothing.
        rules.byMoment = mapOf(KeyMoment.Cancel to Haptic.None)
        player.play(KeyCapGroup.Base, KeyMoment.Cancel)
        assertEquals(2, output.played.size)
    }

    @Test fun aStoredPresetReadsAsItsPresetAndAnythingElseAsPebblesInHand() {
        assertEquals(KeyFeelPreset.Blue, KeyFeelPreset.ofSetting("blue"))
        assertEquals(KeyFeelPreset.Domes, KeyFeelPreset.ofSetting("domes"))
        assertEquals(KeyFeelPreset.Hand, KeyFeelPreset.ofSetting(null))
        assertEquals(KeyFeelPreset.Hand, KeyFeelPreset.ofSetting("Blue"))
        assertEquals(KeyFeelPreset.Hand, KeyFeelPreset.ofSetting("pebbles"))
        assertEquals(listOf("hand", "water", "felt", "red", "blue", "domes"), KeyFeelPreset.entries.map { it.setting })
    }

    @Test fun thePlayerAsksInItsPresetOrTheOneAPressNames() {
        var preset = KeyFeelPreset.Hand
        rules.byPreset = KeyFeelPreset.entries.associate { (it to KeyMoment.Down) to Haptic.Constant(800 + it.code) }
        val player = KeyFeelPlayer(rules, output, { true }, { true }, sdk = 34, preset = { preset })
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        // The setting changes while the bar shows: the next press feels as the new preset.
        preset = KeyFeelPreset.Blue
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        // The settings' Try it bar names the preset it shows.
        player.play(KeyCapGroup.Base, KeyMoment.Down, preset = KeyFeelPreset.Felt)
        assertEquals(listOf(KeyFeelPreset.Hand, KeyFeelPreset.Blue, KeyFeelPreset.Felt), rules.presets)
        assertEquals(listOf(800, 804, 802).map { Haptic.Constant(it) }, output.played)
        // Without one, Pebbles in hand.
        KeyFeelPlayer(rules, output, { true }, { true }, sdk = 34).play(KeyCapGroup.Base, KeyMoment.Up)
        assertEquals(KeyFeelPreset.Hand, rules.presets.last())
    }

    @Test fun theRulesHearHowLongTheDevicePlaysEachPrimitive() {
        val lengths = HapticPrimitive.lengths(mapOf(HapticPrimitive.Click to 12, HapticPrimitive.Tick to 6, HapticPrimitive.LowTick to 300))
        // A byte each, from the click up; a length past a byte is cut to 255.
        assertEquals(12 or (6 shl 16) or (255 shl 24), lengths)
        assertEquals(0, HapticPrimitive.lengths(emptyMap()))
        KeyFeelPlayer(rules, RecordingHapticOutput(lengths = lengths), { true }, { true }, sdk = 34).play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(lengths, rules.lengths)
    }

    @Test fun theHapticFeedbackSettingGatesEverything() {
        var on = false
        val player = KeyFeelPlayer(rules, output, { on }, { true }, sdk = 34)
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(emptyList<Haptic>(), output.played)
        assertEquals("nothing is asked while the setting is off", emptyList<Any>(), rules.asked)
        // Turned on while the bar shows: the next press is felt.
        on = true
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(listOf(FakeKeyFeelRules.mark(KeyMoment.Down)), output.played)
    }

    @Test fun androidsTouchVibrationGatesAComposition() {
        // A constant goes through the view, which follows the system's setting itself; a composition is checked here.
        rules.byMoment = mapOf(KeyMoment.Down to Haptic.Compose(listOf(FeelStep(1, 0.7f, 0, FeelStrength.Press))))
        var system = false
        val player = KeyFeelPlayer(rules, output, { true }, { system }, sdk = 34)
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        player.play(KeyCapGroup.Base, KeyMoment.Up)
        assertEquals(listOf(FakeKeyFeelRules.mark(KeyMoment.Up)), output.played)
        system = true
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(2, output.played.size)
    }

    @Test fun aTuningChangesEachStepBeforeItPlays() {
        rules.byMoment = mapOf(KeyMoment.Up to Haptic.Compose(listOf(FeelStep(1, 0.8f, 0, FeelStrength.CatchClick), FeelStep(7, 0.5f, 35, FeelStrength.CatchTick))))
        val tune = { s: FeelStep -> if (s.strength == FeelStrength.CatchTick) s.copy(scale = 0.9f, delayMillis = 50) else s }
        KeyFeelPlayer(rules, output, { true }, { true }, sdk = 34, tune = tune).play(KeyCapGroup.Modifier, KeyMoment.Up, latched = false)
        assertEquals(Haptic.Compose(listOf(FeelStep(1, 0.8f, 0, FeelStrength.CatchClick), FeelStep(7, 0.9f, 50, FeelStrength.CatchTick))), output.played.single())
    }

    @Test fun aDebugTuningChangesTheNamedStrengthsAndTheLatchsBeat() {
        val unread = mutableListOf<String>()
        val tune = parseFeelTuning("press=0.8, catch_tick=0.6,latch_delay=40,thud=1,release=2,press_escape,follow=0.9", unread::add)
        assertEquals(FeelStep(1, 0.8f, 0, FeelStrength.Press), tune(FeelStep(1, 0.7f, 0, FeelStrength.Press)))
        assertEquals(FeelStep(1, 0.9f, 0, FeelStrength.Follow), tune(FeelStep(1, 0.7f, 0, FeelStrength.Follow)))
        // The tick starts 40 ms after the click instead of 35: the pause the core timed grows by 5 ms, whatever it was.
        assertEquals(FeelStep(7, 0.6f, 40, FeelStrength.CatchTick), tune(FeelStep(7, 0.5f, 35, FeelStrength.CatchTick)))
        assertEquals(FeelStep(7, 0.6f, 28, FeelStrength.CatchTick), tune(FeelStep(7, 0.5f, 23, FeelStrength.CatchTick)))
        assertEquals(FeelStep(7, 0.6f, 0, FeelStrength.CatchTick), parseFeelTuning("catch_tick=0.6,latch_delay=0")(FeelStep(7, 0.5f, 23, FeelStrength.CatchTick)))
        // The beat it moves from is the core's.
        assertTrue(coreSource("KeyFeel.zig").contains("pub const latch_delay_ms: u16 = $LatchBeatMillis;"))
        // A strength not named, or named with a value that does not read, stays the table's.
        assertEquals(FeelStep(7, 0.3f, 0, FeelStrength.Release), tune(FeelStep(7, 0.3f, 0, FeelStrength.Release)))
        assertEquals(listOf("thud=1", "release=2", "press_escape"), unread)
        val none = parseFeelTuning(null)
        val step = FeelStep(1, 0.7f, 0, FeelStrength.Press)
        assertEquals(step, none(step))
    }

    private val strokeRules = FakeKeyStrokeRules()
    private val told = mutableListOf<KeyStroke>()
    private val strokes = KeyStrokes({ strokeRules }, { listOf({ s: KeyStroke -> told += s }) })

    @Test fun eachKeysStateIsPassedBackAndAnIdleKeyForgetsIt() {
        strokeRules.answers = mapOf(
            StrokeEvent.Down to StrokeStep(1, KeyMoment.Down),
            StrokeEvent.Up to StrokeStep(3, KeyMoment.Up),
            StrokeEvent.Sent to StrokeStep(StrokeStep.Idle, null),
        )
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Down, repeats = false, latched = false)
        strokes.touch("Left", KeyCapGroup.Navigation, KeyTouch.Down, repeats = true, latched = false)
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Up, repeats = false, latched = false)
        strokes.sent("Tab", KeyCapGroup.Base, repeated = false, repeats = false, latched = false)
        // Idle again: its next touch starts from idle.
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Down, repeats = false, latched = false)
        strokes.sent("Left", KeyCapGroup.Navigation, repeated = true, repeats = true, latched = false)
        assertEquals(listOf(
            Triple(0, StrokeEvent.Down, false), Triple(0, StrokeEvent.Down, true), Triple(1, StrokeEvent.Up, false),
            Triple(3, StrokeEvent.Sent, false), Triple(0, StrokeEvent.Down, false), Triple(1, StrokeEvent.SentRepeat, true),
        ), strokeRules.asked)
    }

    @Test fun eachMomentIsToldWithItsKeyAndNothingIsToldForNoMoment() {
        strokes.touch("Ctrl", KeyCapGroup.Modifier, KeyTouch.Down, repeats = false, latched = true)
        strokes.sent("Ctrl", KeyCapGroup.Modifier, repeated = false, repeats = false, latched = true)
        strokes.touch("Ctrl", KeyCapGroup.Modifier, KeyTouch.Cancel, repeats = false, latched = true)
        assertEquals(listOf(
            KeyStroke("Ctrl", KeyCapGroup.Modifier, KeyMoment.Down, true),
            KeyStroke("Ctrl", KeyCapGroup.Modifier, KeyMoment.Cancel, true),
        ), told)
    }

    @Test fun everyOutputHearsEachMoment() {
        val heard = mutableListOf<KeyMoment>()
        val both = KeyStrokes({ strokeRules }, { listOf({ s: KeyStroke -> told += s }, { s: KeyStroke -> heard += s.moment }) })
        both.touch("Esc", KeyCapGroup.Escape, KeyTouch.Down, repeats = false, latched = false)
        assertEquals(listOf(KeyMoment.Down), heard)
        assertEquals(listOf(KeyMoment.Down), told.map { it.moment })
    }

    private fun String.has(name: String, code: Int) = Regex("""\b$name = $code,""").containsMatchIn(this)

    private fun String.valueCount() = Regex("""(?m)^\s+\w+ = \d+,""").findAll(this).count()

    /** The values of `pub const <name> = enum(u8) { ... }` in a core source, up to its first function. */
    private fun String.section(name: String): String {
        val start = indexOf("pub const $name = enum(u8) {")
        assertTrue("enum $name", start >= 0)
        val end = indexOf("\n};", start)
        return substring(start, end).substringBefore("pub fn ")
    }

    /** native/src/input/[file], from the app module's directory (Gradle's) or the repository's. */
    private fun coreSource(file: String): String =
        listOf("../native/src/input/$file", "native/src/input/$file").map(::File).first { it.isFile }.readText()
}
