package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.yhzion.velo.KeyStrokeNative
import io.github.yhzion.velo.ui.theme.KeyTouch

// What happened to a key of the key bar (#384): the one source of each key's moments, which every sense takes. Which
// moment an event makes is the core's (native/src/input/KeyStroke.zig); this file keeps each key's state and tells.

/**
 * What happened to a key, or in the key bar's editor: the core's `Moment` (`KeyStroke.zig` for a key, `KeyFeel.zig`
 * adds the editor's), whose names and codes these are.
 */
enum class KeyMoment(val code: Int, internal val zigName: String) {
    /** A finger came down on the key. */
    Down(0, "down"),
    /** The finger left the screen on the key. */
    Up(1, "up"),
    /** The touch became a scroll or was taken away: no key is sent. */
    Cancel(2, "cancel"),
    /** A held key sent itself: at the long-press timeout, then at each repeat. */
    Repeat(3, "repeat"),
    /** A screen reader or a keyboard clicked the key: no finger came down or left. */
    Click(4, "click"),
    /** Keyboard settings: a long press lifted a key. */
    Lift(5, "lift"),
    /** Keyboard settings: the lifted key crossed into another cell. */
    Cross(6, "cross"),
    /** Keyboard settings: the key was dropped in place. */
    Drop(7, "drop"),
    /** Keyboard settings: the key was dropped off the bar. */
    Remove(8, "remove");

    companion object {
        fun ofCode(code: Int): KeyMoment? = entries.firstOrNull { it.code == code }
    }
}

/** What the key bar told of a key: the core's `Event` (`KeyStroke.zig`). */
enum class StrokeEvent(val code: Int, internal val zigName: String) {
    /** A finger came down on the key. */
    Down(0, "down"),
    /** The finger left the screen on the key. */
    Up(1, "up"),
    /** The touch became a scroll, left the key or was taken away. */
    Cancel(2, "cancel"),
    /** The bar sent the key, not repeated. */
    Sent(3, "sent"),
    /** The bar sent the key again: a hold repeats it. */
    SentRepeat(4, "sent_repeat");

    companion object {
        fun of(touch: KeyTouch): StrokeEvent = when (touch) {
            KeyTouch.Down -> Down
            KeyTouch.Up -> Up
            KeyTouch.Cancel -> Cancel
        }
    }
}

/** A key's next [state] (the core's `State` code; 0 is idle) and what happened, if anything is told. */
data class StrokeStep(val state: Int, val moment: KeyMoment?) {
    companion object {
        /** The idle state: nothing of a stroke. */
        const val Idle = 0

        /** A step packed as the core packs it (`KeyStroke.zig` `pack`). */
        fun unpack(packed: Int): StrokeStep = StrokeStep(packed and 0xFF, KeyMoment.ofCode(((packed shr 8) and 0xFF) - 1))
    }
}

/**
 * What happened to a key (#384). The app's are the core's ([NativeKeyStrokeRules], `native/src/input/KeyStroke.zig`); a
 * JVM test, which cannot load the core, provides its own through [LocalKeyStrokeRules].
 */
interface KeyStrokeRules {
    /** What [event] on a key in [state] makes happen; [repeats]: whether a hold repeats the key. */
    fun step(state: Int, event: StrokeEvent, repeats: Boolean): StrokeStep
}

/** The core's stroke rules ([KeyStrokeNative]). */
object NativeKeyStrokeRules : KeyStrokeRules {
    override fun step(state: Int, event: StrokeEvent, repeats: Boolean) = StrokeStep.unpack(KeyStrokeNative.step(state, event.code, repeats))
}

/** The stroke rules the key bar asks: the core's, unless a JVM test provides its own. */
val LocalKeyStrokeRules = staticCompositionLocalOf<KeyStrokeRules> { NativeKeyStrokeRules }

/**
 * One moment of a key's stroke on the key bar: what each sense takes from the same event. The feel plays it (#384);
 * a key's sound (#385) and the alignment of the three (#386) take it too. [latched]: whether the key, a modifier, was
 * latched before the moment.
 */
data class KeyStroke(val key: String, val group: KeyCapGroup, val moment: KeyMoment, val latched: Boolean)

/**
 * Keeps each key's stroke state, asks [rules] what each thing the key bar tells makes happen ([KeyTouch] as a finger
 * lands and leaves, and each key it sends), and tells each moment to every one of [outputs].
 */
class KeyStrokes(private val rules: () -> KeyStrokeRules, private val outputs: () -> List<(KeyStroke) -> Unit>) {
    /** Each key's state; a key not here is idle. */
    private val states = HashMap<String, Int>()

    private fun on(key: String, group: KeyCapGroup, event: StrokeEvent, repeats: Boolean, latched: Boolean) {
        val step = rules().step(states[key] ?: StrokeStep.Idle, event, repeats)
        if (step.state == StrokeStep.Idle) states -= key else states[key] = step.state
        val moment = step.moment ?: return
        val stroke = KeyStroke(key, group, moment, latched)
        for (out in outputs()) out(stroke)
    }

    /**
     * A finger did [touch] on [key], of [group]; [repeats]: whether a hold repeats the key; [latched]: whether the key, a
     * modifier, is latched now.
     */
    fun touch(key: String, group: KeyCapGroup, touch: KeyTouch, repeats: Boolean, latched: Boolean) =
        on(key, group, StrokeEvent.of(touch), repeats, latched)

    /** The bar sent [key], of [group], [repeated] by a hold or not; [latched]: whether the key is latched before it toggles. */
    fun sent(key: String, group: KeyCapGroup, repeated: Boolean, repeats: Boolean, latched: Boolean) =
        on(key, group, if (repeated) StrokeEvent.SentRepeat else StrokeEvent.Sent, repeats, latched)
}

/** The strokes of the key bar's keys, told to each of [outputs] ([KeyStrokes]), with [LocalKeyStrokeRules]. */
@Composable
fun rememberKeyStrokes(vararg outputs: (KeyStroke) -> Unit): KeyStrokes {
    val now by rememberUpdatedState(outputs.toList())
    val rules by rememberUpdatedState(LocalKeyStrokeRules.current)
    return remember { KeyStrokes({ rules }, { now }) }
}
