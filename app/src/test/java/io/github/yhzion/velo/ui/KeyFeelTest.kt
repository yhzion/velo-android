package io.github.yhzion.velo.ui

import android.view.HapticFeedbackConstants
import io.github.yhzion.velo.ui.theme.KeyTouch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The key feel's plumbing (#384): the core's answers unpacked, the player's gates, and the moments of a key's stroke. */
class KeyFeelTest {
    private val rules = FakeKeyFeelRules()
    private val output = RecordingHapticOutput()

    @Test fun anAnswerUnpacksAsTheCorePacksIt() {
        // The values of `test "pack"` in KeyFeel.zig.
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf(0)))
        assertEquals(Haptic.Constant(7), Haptic.unpack(intArrayOf(1, 7)))
        assertEquals(
            Haptic.Compose(listOf(FeelStep(1, 0.8f, 0, FeelStrength.CatchClick), FeelStep(7, 0.5f, 35, FeelStrength.CatchTick))),
            Haptic.unpack(intArrayOf(2, 1, 800, 0, 5, 7, 500, 35, 6)),
        )
        assertEquals(Haptic.Compose(listOf(FeelStep(1, 0.55f, 0, FeelStrength.PressNavigation))), Haptic.unpack(intArrayOf(2, 1, 550, 0, 2)))
        // Nothing for what the core never gives: no memory, an unknown kind, a step cut short.
        assertEquals(Haptic.None, Haptic.unpack(null))
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf()))
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf(3, 1)))
        assertEquals(Haptic.None, Haptic.unpack(intArrayOf(2, 1, 800)))
    }

    @Test fun eachCodeIsTheCores() {
        val zig = coreSource()
        for (m in KeyMoment.entries) assertTrue("Moment.${m.zigName} = ${m.code}", Regex("""\b${m.zigName} = ${m.code},""").containsMatchIn(zig.section("Moment")))
        for (s in FeelStrength.entries) {
            assertTrue("Strength.${s.zigName} = ${s.code}", Regex("""\b${s.zigName} = ${s.code},""").containsMatchIn(zig.section("Strength")))
            assertEquals(s, FeelStrength.ofCode(s.code))
            assertEquals(s, FeelStrength.ofName(s.zigName))
        }
        for (p in HapticPrimitive.entries) assertTrue("Primitive.${p.zigName} = ${p.code}", Regex("""\b${p.zigName} = ${p.code},""").containsMatchIn(zig.section("Primitive")))
        // No value is the core's alone.
        assertEquals("Moment values", KeyMoment.entries.size, zig.section("Moment").valueCount())
        assertEquals("Strength values", FeelStrength.entries.size, zig.section("Strength").valueCount())
        assertEquals("Primitive values", HapticPrimitive.entries.size, zig.section("Primitive").valueCount())
        // Android's own codes.
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_CLICK, HapticPrimitive.Click.code)
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_THUD, HapticPrimitive.Thud.code)
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_TICK, HapticPrimitive.Tick.code)
        assertEquals(android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK, HapticPrimitive.LowTick.code)
    }

    @Test fun thePlayerPlaysAConstantOnADeviceWithoutPrimitivesAndACompositionOnOneWith() {
        val plain = RecordingHapticOutput(supported = 0)
        KeyFeelPlayer(rules, plain, { true }, { true }, sdk = 34).play(KeyCapGroup.Modifier, KeyMoment.Up, latched = false)
        assertEquals(listOf(Haptic.Constant(HapticFeedbackConstants.TOGGLE_ON)), plain.played)
        KeyFeelPlayer(rules, output, { true }, { true }, sdk = 34).play(KeyCapGroup.Escape, KeyMoment.Down)
        assertEquals(listOf(Haptic.Compose(listOf(FeelStep(1, 1f, 0, FeelStrength.PressEscape)))), output.played)
    }

    @Test fun theHapticFeedbackSettingGatesEverything() {
        var on = false
        val player = KeyFeelPlayer(rules, output, { on }, { true }, sdk = 34)
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        output.supported = 0
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(emptyList<Haptic>(), output.played)
        assertEquals("nothing is asked while the setting is off", emptyList<Any>(), rules.asked)
        // Turned on while the bar shows: the next press is felt.
        on = true
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(listOf(Haptic.Constant(HapticFeedbackConstants.KEYBOARD_PRESS)), output.played)
    }

    @Test fun androidsTouchVibrationGatesAComposition() {
        // A constant goes through the view, which follows the system's setting itself; a composition is checked here.
        var system = false
        val player = KeyFeelPlayer(rules, output, { true }, { system }, sdk = 34)
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(emptyList<Haptic>(), output.played)
        system = true
        player.play(KeyCapGroup.Base, KeyMoment.Down)
        assertEquals(1, output.played.size)
    }

    @Test fun aTuningChangesEachStepBeforeItPlays() {
        val tune = { s: FeelStep -> if (s.strength == FeelStrength.CatchTick) s.copy(scale = 0.9f, delayMillis = 50) else s }
        KeyFeelPlayer(rules, output, { true }, { true }, sdk = 34, tune = tune).play(KeyCapGroup.Modifier, KeyMoment.Up, latched = false)
        assertEquals(Haptic.Compose(listOf(FeelStep(1, 0.8f, 0, FeelStrength.CatchClick), FeelStep(7, 0.9f, 50, FeelStrength.CatchTick))), output.played.single())
    }

    @Test fun aDebugTuningChangesTheNamedStrengthsAndTheLatchsDelay() {
        val unread = mutableListOf<String>()
        val tune = parseFeelTuning("press=0.8, catch_tick=0.6,latch_delay=40,thud=1,release=2,press_escape", unread::add)
        assertEquals(FeelStep(1, 0.8f, 0, FeelStrength.Press), tune(FeelStep(1, 0.7f, 0, FeelStrength.Press)))
        assertEquals(FeelStep(7, 0.6f, 40, FeelStrength.CatchTick), tune(FeelStep(7, 0.5f, 35, FeelStrength.CatchTick)))
        // A strength not named, or named with a value that does not read, stays the table's.
        assertEquals(FeelStep(7, 0.3f, 0, FeelStrength.Release), tune(FeelStep(7, 0.3f, 0, FeelStrength.Release)))
        assertEquals(listOf("thud=1", "release=2", "press_escape"), unread)
        val none = parseFeelTuning(null)
        val step = FeelStep(1, 0.7f, 0, FeelStrength.Press)
        assertEquals(step, none(step))
    }

    private val told = mutableListOf<KeyStroke>()
    private val strokes = KeyStrokes(listOf { told += it })

    private fun moments() = told.map { it.key to it.moment }.also { told.clear() }

    @Test fun aTapIsFeltAsTheFingerLandsAndLeavesAndNotAgainAsItIsSent() {
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Down, false)
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Up, false)
        strokes.sent("Tab", KeyCapGroup.Base, repeated = false, latched = false)
        assertEquals(listOf("Tab" to KeyMoment.Down, "Tab" to KeyMoment.Up), moments())
    }

    @Test fun aTouchThatTurnsIntoAScrollIsFeltOnlyAsItLands() {
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Down, false)
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Cancel, false)
        assertEquals(listOf("Tab" to KeyMoment.Down, "Tab" to KeyMoment.Cancel), moments())
    }

    @Test fun eachKeyAHoldSendsIsARepeatAndItsFingerUpStillLifts() {
        strokes.touch("Backspace", KeyCapGroup.Base, KeyTouch.Down, false)
        strokes.sent("Backspace", KeyCapGroup.Base, repeated = false, latched = false)
        strokes.sent("Backspace", KeyCapGroup.Base, repeated = true, latched = false)
        strokes.sent("Backspace", KeyCapGroup.Base, repeated = true, latched = false)
        strokes.touch("Backspace", KeyCapGroup.Base, KeyTouch.Up, false)
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Repeat, KeyMoment.Repeat, KeyMoment.Repeat, KeyMoment.Up), moments().map { it.second })
        // No click follows a hold's finger up: a screen reader's click after it is felt as its own.
        strokes.sent("Backspace", KeyCapGroup.Base, repeated = false, latched = false)
        assertEquals(listOf("Backspace" to KeyMoment.Click), moments())
    }

    @Test fun aClickWithNoFingerIsFeltOnce() {
        strokes.sent("Esc", KeyCapGroup.Escape, repeated = false, latched = false)
        strokes.sent("Ctrl", KeyCapGroup.Modifier, repeated = false, latched = true)
        assertEquals(listOf(KeyStroke("Esc", KeyCapGroup.Escape, KeyMoment.Click, false), KeyStroke("Ctrl", KeyCapGroup.Modifier, KeyMoment.Click, true)), told)
    }

    @Test fun twoFingersOnTwoKeysAreTwoStrokes() {
        strokes.touch("Ctrl", KeyCapGroup.Modifier, KeyTouch.Down, false)
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Down, false)
        strokes.touch("Tab", KeyCapGroup.Base, KeyTouch.Up, false)
        strokes.sent("Tab", KeyCapGroup.Base, repeated = false, latched = false)
        strokes.touch("Ctrl", KeyCapGroup.Modifier, KeyTouch.Up, false)
        strokes.sent("Ctrl", KeyCapGroup.Modifier, repeated = false, latched = false)
        assertEquals(listOf("Ctrl" to KeyMoment.Down, "Tab" to KeyMoment.Down, "Tab" to KeyMoment.Up, "Ctrl" to KeyMoment.Up), moments())
    }

    @Test fun everyOutputHearsEachMoment() {
        val heard = mutableListOf<KeyMoment>()
        val both = KeyStrokes(listOf({ told += it }, { heard += it.moment }))
        both.touch("Esc", KeyCapGroup.Escape, KeyTouch.Down, false)
        assertEquals(listOf(KeyMoment.Down), heard)
        assertEquals(listOf("Esc" to KeyMoment.Down), moments())
    }

    private fun String.valueCount() = Regex("""(?m)^\s+\w+ = \d+,""").findAll(this).count()

    /** The values of `pub const <name> = enum(u8) { ... }` in the core's source, up to its first function. */
    private fun String.section(name: String): String {
        val start = indexOf("pub const $name = enum(u8) {")
        assertTrue("enum $name in KeyFeel.zig", start >= 0)
        val end = indexOf("\n};", start)
        return substring(start, end).substringBefore("pub fn ")
    }

    /** KeyFeel.zig, from the app module's directory (Gradle's) or the repository's. */
    private fun coreSource(): String =
        listOf("../native/src/input/KeyFeel.zig", "native/src/input/KeyFeel.zig").map(::File).first { it.isFile }.readText()
}
