package io.github.yhzion.velo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.KeySoundNative

/**
 * Typing group rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/input/TypingFeel.zig` and its tests hold them). [group] is what the page shows, whatever it asked with;
 * [taps] whether a change is answered with a tap. It keeps the questions it was asked.
 */
class FakeTypingFeelRules(
    group: TypingGroup = TypingGroup(volumeDimmed = false, feelDimmed = false, note = SilenceNote.None, hint = TryHint.Press),
    var taps: Boolean = true,
    override var tapMillis: Int = 110,
) : TypingFeelRules {
    /** A state: the page is drawn again when a test changes the answer. */
    var group by mutableStateOf(group)

    /** One question of [group]. */
    data class GroupAsked(val haptics: Boolean, val keySounds: Boolean, val ringerMode: Int, val outputSlow: Boolean = false)
    val groupAsked = mutableListOf<GroupAsked>()

    /** One question of [tap]. */
    data class TapAsked(val change: TypingChange, val on: Boolean, val haptics: Boolean, val keySounds: Boolean, val tabHeld: Boolean)
    val tapAsked = mutableListOf<TapAsked>()

    override fun group(haptics: Boolean, keySounds: Boolean, ringerMode: Int, outputSlow: Boolean): TypingGroup {
        groupAsked += GroupAsked(haptics, keySounds, ringerMode, outputSlow)
        return group
    }

    override fun tap(change: TypingChange, on: Boolean, haptics: Boolean, keySounds: Boolean, tabHeld: Boolean): Boolean {
        tapAsked += TapAsked(change, on, haptics, keySounds, tabHeld)
        return taps
    }
}

/**
 * Key sounds that only record what the Typing group asks of them. [ringerMode] and [outputSlow] are states a test sets,
 * as the app's gate would hear of the phone's ringer and judge its output.
 */
class RecordingTypingSounds(ringerMode: Int = KeySoundNative.RINGER_UNKNOWN) : TypingSounds {
    override var ringerMode by mutableIntStateOf(ringerMode)
    override var outputSlow by mutableStateOf(false)

    /** Each call in order: "preview <preset> <volume>", "stroke <key> <moment>", "bar shown" and "bar gone". */
    val calls = mutableListOf<String>()
    val previews = mutableListOf<Pair<String, String>>()
    val strokes = mutableListOf<Pair<KeyStroke, Float>>()
    /** The owners whose bar is shown now. */
    val bars = mutableSetOf<Any>()

    override fun preview(preset: String, volume: String) {
        calls += "preview $preset $volume"
        previews += preset to volume
    }

    override fun stroke(stroke: KeyStroke, barPosition: Float) {
        calls += "stroke ${stroke.key} ${stroke.moment}"
        strokes += stroke to barPosition
    }

    override fun barShown(owner: Any, shown: Boolean) {
        calls += if (shown) "bar shown" else "bar gone"
        if (shown) bars += owner else bars -= owner
    }
}
