package io.github.yhzion.velo.ui

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What the Typing group's rules give crosses from the core as numbers (#402): a group unpacks as the core packs it, and
 * each code, each word the group says and each ringer mode is the core's. The rules themselves are tested in
 * `TypingFeel.zig`.
 */
class TypingFeelTest {
    @Test fun aGroupUnpacksAsTheCorePacksIt() {
        // The values of `test "a group crosses JNI in seven bits"` in TypingFeel.zig.
        val plain = TypingGroup(volumeDimmed = false, feelDimmed = false, note = SilenceNote.None, hint = TryHint.Press)
        assertEquals(plain, TypingGroup.unpack(0))
        assertEquals(plain.copy(volumeDimmed = true), TypingGroup.unpack(0b01))
        assertEquals(plain.copy(feelDimmed = true), TypingGroup.unpack(0b10))
        assertEquals(plain.copy(note = SilenceNote.Vibrate), TypingGroup.unpack(0b0100))
        assertEquals(plain.copy(note = SilenceNote.Muted), TypingGroup.unpack(0b1000))
        assertEquals(plain.copy(hint = TryHint.Vibrate), TypingGroup.unpack(0b01_0000))
        assertEquals(plain.copy(hint = TryHint.Muted), TypingGroup.unpack(0b10_0000))
        assertEquals(TypingGroup(volumeDimmed = true, feelDimmed = true, note = SilenceNote.None, hint = TryHint.OnlyMove), TypingGroup.unpack(0b11_0011))
        assertEquals(plain.copy(note = SilenceNote.Muted, hint = TryHint.Muted), TypingGroup.unpack(0b10_1000))
        assertEquals(plain.copy(note = SilenceNote.Vibrate, hint = TryHint.Vibrate), TypingGroup.unpack(0b01_0100))
        // The note of an output too slow, and the hint that takes a third bit.
        assertEquals(plain.copy(note = SilenceNote.Paused), TypingGroup.unpack(0b1100))
        assertEquals(plain.copy(hint = TryHint.Paused), TypingGroup.unpack(0b100_0000))
        assertEquals(plain.copy(note = SilenceNote.Paused, hint = TryHint.Paused), TypingGroup.unpack(0b100_1100))
    }

    @Test fun eachCodeIsTheCores() {
        val core = coreSource()
        for (n in SilenceNote.entries) assertTrue("Note.${n.zigName} = ${n.code}", core.section("Note").has(n.zigName, n.code))
        for (h in TryHint.entries) assertTrue("Hint.${h.zigName} = ${h.code}", core.section("Hint").has(h.zigName, h.code))
        for (c in TypingChange.entries) assertTrue("Change.${c.zigName} = ${c.code}", core.section("Change").has(c.zigName, c.code))
        // And none is left out on either side.
        assertEquals(SilenceNote.entries.size, core.section("Note").valueCount())
        assertEquals(TryHint.entries.size, core.section("Hint").valueCount())
        assertEquals(TypingChange.entries.size, core.section("Change").valueCount())
    }

    @Test fun eachSentenceIsTheOneTheCoreNamesForItsCode() {
        val core = coreSource()
        // The core writes each sentence over the value that stands for it.
        for (n in SilenceNote.entries) n.words?.let { assertTrue(it, core.section("Note").saysOver(it, n.zigName)) }
        for (h in TryHint.entries) assertTrue(h.words, core.section("Hint").saysOver(h.words, h.zigName))
    }

    @Test fun theRingerModesTheCoreJudgesByAreAndroids() {
        val core = coreSource()
        assertTrue(core.contains("pub const ringer_silent: i32 = ${AudioManager.RINGER_MODE_SILENT};"))
        assertTrue(core.contains("pub const ringer_vibrate: i32 = ${AudioManager.RINGER_MODE_VIBRATE};"))
    }

    @Test fun theSixFeelsAndTheThreeLoudnessesKeepTheIdsTheSoundsAndTheHapticsTake() {
        assertEquals(listOf("hand", "water", "felt", "red", "blue", "domes"), KeyFeelPreset.entries.map { it.setting })
        assertEquals(listOf("soft", "medium", "loud"), KeyVolume.entries.map { it.id })
        assertEquals(KeyVolume.Loud, KeyVolume.of("loud"))
        // A value this build does not know is the default, as the sounds take it.
        assertEquals(KeyVolume.Medium, KeyVolume.of(""))
    }

    @Test fun eachFeelHasTheBoardsNameAndLine() {
        assertEquals(
            listOf(
                "Pebbles in hand" to "Two smooth stones meeting in your palm",
                "Pebbles by water" to "Wet stones touching, clear and round",
                "Pebbles on felt" to "A stone set down on felt, soft and low",
                "Red switches" to "Linear keys, smooth with a soft landing",
                "Blue switches" to "Clicky keys, a crisp snap down and back up",
                "Capacitive domes" to "Domed keys, a deep and rounded thock",
            ),
            KeyFeelPreset.entries.map { it.label to it.line },
        )
    }

    @Test fun aKeysPlaceAcrossTheBarIsTheMiddleOfItsCell() {
        assertEquals(0.5f / 7, tryKeyPosition("Esc"), 1e-6f)
        assertEquals(3.5f / 7, tryKeyPosition("Up"), 1e-6f)
        assertEquals(6.5f / 7, tryKeyPosition("Backspace"), 1e-6f)
        assertTrue(TryKeys.map(::tryKeyPosition).all { it > 0f && it < 1f })
    }

    private fun String.has(name: String, code: Int) = Regex("""\b$name = $code,""").containsMatchIn(this)

    private fun String.valueCount() = Regex("""(?m)^\s+\w+ = \d+,""").findAll(this).count()

    /** Whether [sentence] stands in the comment right over the value [name]. */
    private fun String.saysOver(sentence: String, name: String) =
        Regex("""///[^\n]*${Regex.escape(sentence)}[^\n]*\n\s+$name = \d+,""").containsMatchIn(this)

    /** The values of `pub const <name> = enum(u8) { ... }` in the core source. */
    private fun String.section(name: String): String {
        val start = indexOf("pub const $name = enum(u8) {")
        assertTrue("enum $name", start >= 0)
        return substring(start, indexOf("\n};", start))
    }

    /** native/src/input/TypingFeel.zig, from the app module's directory (Gradle's) or the repository's. */
    private fun coreSource(): String =
        listOf("../native/src/input/TypingFeel.zig", "native/src/input/TypingFeel.zig").map(::File).first { it.isFile }.readText()
}
