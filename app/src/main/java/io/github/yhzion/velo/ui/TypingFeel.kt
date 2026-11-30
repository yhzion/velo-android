package io.github.yhzion.velo.ui

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.yhzion.velo.KeySoundNative
import io.github.yhzion.velo.TypingFeelNative

// The Typing group of Settings › Keyboard lets the user choose and try the key feel (#402, boards SetTyping,
// SetFeelSpec). What it dims, what it says of the phone and when a change is answered with a tap are the core's
// (native/src/input/TypingFeel.zig); this file names its answers, the six feels and the three loudnesses.

/** What the group says under Key sounds of a phone that keeps them silent: the core's `Note`. */
enum class PhoneNote(val code: Int, internal val zigName: String, val words: String?) {
    None(0, "none", null),
    Vibrate(1, "vibrate", "Your phone is on vibrate, so keys make no sound."),
    Muted(2, "muted", "Your phone is muted, so keys make no sound.");

    companion object {
        fun ofCode(code: Int): PhoneNote = entries.firstOrNull { it.code == code } ?: None
    }
}

/** What the line under the Try it bar says: the core's `Hint`. */
enum class TryHint(val code: Int, internal val zigName: String, val words: String) {
    Press(0, "press", "Press a key to hear and feel it. Nothing is sent to the terminal."),
    Vibrate(1, "vibrate", "No sound while your phone is on vibrate. Nothing is sent to the terminal."),
    Muted(2, "muted", "No sound while your phone is muted. Nothing is sent to the terminal."),
    OnlyMove(3, "only_move", "Haptic feedback and Key sounds are off, so the keys only move.");

    companion object {
        fun ofCode(code: Int): TryHint = entries.firstOrNull { it.code == code } ?: Press
    }
}

/** What was changed in the group: the core's `Change`. */
enum class TypingChange(val code: Int, internal val zigName: String) {
    /** A key feel was picked. */
    Feel(0, "feel"),
    /** A loudness was picked. */
    Volume(1, "volume"),
    /** Haptic feedback was switched. */
    Haptics(2, "haptics"),
    /** Key sounds was switched. */
    KeySounds(3, "key_sounds"),
}

/**
 * The group as it is shown: Volume cannot be chosen while [volumeDimmed], nor a key feel while [feelDimmed], when a
 * line says why; [note] is said under Key sounds, [hint] under the Try it bar.
 */
data class TypingGroup(val volumeDimmed: Boolean, val feelDimmed: Boolean, val note: PhoneNote, val hint: TryHint) {
    companion object {
        /** A group packed as the core packs it (`TypingFeel.zig` `pack`). */
        fun unpack(packed: Int): TypingGroup =
            TypingGroup(packed and 1 != 0, packed and 2 != 0, PhoneNote.ofCode((packed shr 2) and 3), TryHint.ofCode((packed shr 4) and 3))
    }
}

/**
 * What the Typing group shows and answers with (#402). The app's are the core's ([NativeTypingFeelRules],
 * `native/src/input/TypingFeel.zig`); a JVM test, which cannot load the core, provides its own through
 * [LocalTypingFeelRules].
 */
interface TypingFeelRules {
    /** The group with Haptic feedback [haptics], Key sounds [keySounds] and the phone's ringer in [ringerMode] (`AudioManager`'s). */
    fun group(haptics: Boolean, keySounds: Boolean, ringerMode: Int): TypingGroup

    /**
     * Whether [change] is answered with one tap of the Try it bar's Tab key. [on]: what a switch was turned to (true for
     * a pick); [haptics], [keySounds]: the two switches after the change; [tabHeld]: a finger holds that key.
     */
    fun tap(change: TypingChange, on: Boolean, haptics: Boolean, keySounds: Boolean, tabHeld: Boolean): Boolean

    /** How long after it went down the key of an answering tap comes back up, in ms. */
    val tapMillis: Int
}

/** The core's rules for the Typing group ([TypingFeelNative]). */
object NativeTypingFeelRules : TypingFeelRules {
    override fun group(haptics: Boolean, keySounds: Boolean, ringerMode: Int) = TypingGroup.unpack(TypingFeelNative.group(haptics, keySounds, ringerMode))
    override fun tap(change: TypingChange, on: Boolean, haptics: Boolean, keySounds: Boolean, tabHeld: Boolean) =
        TypingFeelNative.tap(change.code, on, haptics, keySounds, tabHeld)
    override val tapMillis: Int by lazy { TypingFeelNative.tapMillis() }
}

/** The rules the Typing group asks: the core's, unless a JVM test provides its own. */
val LocalTypingFeelRules = staticCompositionLocalOf<TypingFeelRules> { NativeTypingFeelRules }

/**
 * The key sounds as the Typing group uses them: the app's [io.github.yhzion.velo.KeySounds] (#385), whose gate decides
 * what is heard. A test gives one that records.
 */
interface TypingSounds {
    /**
     * The phone's ringer mode (`AudioManager`'s) as the key sounds' gate last read it, a state: the group is drawn again
     * when it changes.
     */
    val ringerMode: Int

    /** Key sounds, the key feel or the loudness was saved: the sounds follow it. */
    fun settingChanged()

    /** Plays the press and the release of the feel [preset] once at [volume], if a key sound may be heard. */
    fun preview(preset: String, volume: String)

    /** Plays the sound of [stroke] for a key at [barPosition] across its bar (0 its left edge, 1 its right), if it may be heard. */
    fun stroke(stroke: KeyStroke, barPosition: Float)

    /** A bar of keys of [owner] is [shown] or gone: the sounds are ready while any is shown. */
    fun barShown(owner: Any, shown: Boolean)
}

/**
 * No key sounds: nothing is heard, and nothing is known of the phone's ringer. What the Keyboard settings get where
 * no host gives them the app's.
 */
object SilentTypingSounds : TypingSounds {
    override val ringerMode: Int get() = KeySoundNative.RINGER_UNKNOWN
    override fun settingChanged() {}
    override fun preview(preset: String, volume: String) {}
    override fun stroke(stroke: KeyStroke, barPosition: Float) {}
    override fun barShown(owner: Any, shown: Boolean) {}
}

/**
 * A key feel (#400, #401): one choice sets the sound and the haptics of every key. [id] is what the setting keeps and
 * the sounds and the haptics take; [label] and [line] are what the group says of it (board SetTyping).
 */
enum class KeyFeelChoice(val id: String, val label: String, val line: String) {
    Hand("hand", "Pebbles in hand", "Two smooth stones meeting in your palm"),
    Water("water", "Pebbles by water", "Wet stones touching, clear and round"),
    Felt("felt", "Pebbles on felt", "A stone set down on felt, soft and low"),
    Red("red", "Red switches", "Linear keys, smooth with a soft landing"),
    Blue("blue", "Blue switches", "Clicky keys, a crisp snap down and back up"),
    Domes("domes", "Capacitive domes", "Domed keys, a deep and rounded thock");

    companion object {
        /** The feel saved as [id]; one this build does not know is the first, as the sounds take it. */
        fun of(id: String): KeyFeelChoice = entries.firstOrNull { it.id == id } ?: Hand
    }
}

/** How loud the key sounds are: [id] is what the setting keeps and the sounds take. */
enum class KeyVolume(val id: String, val label: String) {
    Soft("soft", "Soft"),
    Medium("medium", "Medium"),
    Loud("loud", "Loud");

    companion object {
        fun of(id: String): KeyVolume = entries.firstOrNull { it.id == id } ?: Medium
    }
}
