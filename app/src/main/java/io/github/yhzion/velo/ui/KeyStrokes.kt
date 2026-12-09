package io.github.yhzion.velo.ui

import android.os.Build
import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import io.github.yhzion.velo.KeyStrokeNative
import io.github.yhzion.velo.ui.theme.KeyTouch

// What happened to a key of the key bar (#384): the one source of each key's moments, which every sense takes. Which
// moment an event makes is the core's (native/src/input/KeyStroke.zig); this file keeps each key's state and tells.
// When each sense of a moment starts is the core's too (#386, native/src/input/KeyOnset.zig): on a phone it was
// measured on, a press is told in the frame that draws its face, planned to be felt and heard as that frame is shown.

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

    /**
     * Whether this phone aligns the senses of a key's moments (#386): only one measured on does. Any other tells each
     * moment to every sense at once, and each starts as soon as it can, as the key bar always did.
     */
    fun aligns(): Boolean = false

    /**
     * When the senses of a moment start on this phone (`KeyOnset.zig`), each time in ns on [System.nanoTime]'s clock.
     * A press or a lift ([shown]) is drawn by a frame whose time is [atNanos], and this is asked in that frame's
     * callback at [nowNanos]. A moment no frame shows ([KeyShown.None]) is due on a beat whose first is [atNanos],
     * [repeatIndex] repeats in (0 for a click), told at [nowNanos]. [framePeriodNanos] is the display's.
     * [barSurface] says the bar that shows the moment draws on a surface of its own (#809): a lift's frame is then on
     * time, and the lift is planned at the press's display time.
     * [KeyOnset.AtOnce] on a phone that does not [aligns].
     */
    fun onset(
        shown: KeyShown, nowNanos: Long, atNanos: Long, repeatIndex: Int, framePeriodNanos: Long, barSurface: Boolean = false,
    ): KeyOnset = KeyOnset.AtOnce
}

/** The core's stroke rules ([KeyStrokeNative]). */
object NativeKeyStrokeRules : KeyStrokeRules {
    /** The phone, as the core's table of the phones measured on names it. */
    private val device: String = Build.DEVICE.orEmpty()
    private val aligned by lazy { KeyStrokeNative.aligns(device) }

    override fun step(state: Int, event: StrokeEvent, repeats: Boolean) = StrokeStep.unpack(KeyStrokeNative.step(state, event.code, repeats))

    override fun aligns() = aligned

    override fun onset(
        shown: KeyShown, nowNanos: Long, atNanos: Long, repeatIndex: Int, framePeriodNanos: Long, barSurface: Boolean,
    ): KeyOnset = KeyOnset.unpack(KeyStrokeNative.onset(device, barSurface, shown.code, nowNanos, atNanos, repeatIndex, framePeriodNanos))
}

/**
 * What a frame shows of a key's moment (#386), as the core's `Shown` (`KeyOnset.zig`) names and codes it: a press, a
 * lift (a finger's leaving or a touch taken away), or nothing (a repeat, a click with no finger). A phone may show a
 * press and a lift at different delays.
 */
enum class KeyShown(val code: Int) {
    None(0),
    Press(1),
    Lift(2);

    companion object {
        /** What a frame shows of [moment]. */
        fun of(moment: KeyMoment): KeyShown = when (moment) {
            KeyMoment.Down -> Press
            KeyMoment.Up, KeyMoment.Cancel -> Lift
            else -> None
        }
    }
}

/**
 * When each sense of a key's moment starts (#386), each in ns on [System.nanoTime]'s clock (Choreographer's frames
 * and the key sounds' AAudio timestamps keep the same): [onsetNanos] the moment the face is seen, [hapticNanos] when its
 * vibration is asked for (the motor's start before it), [soundNanos] when its sound's first frame is heard.
 * [AtOnce]: each sense starts as soon as it is told.
 */
data class KeyOnset(val onsetNanos: Long, val hapticNanos: Long, val soundNanos: Long) {
    /** Whether each sense starts as soon as it is told, with no time of its own. */
    val atOnce: Boolean get() = this == AtOnce

    companion object {
        val AtOnce = KeyOnset(Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE)

        /** A plan as the core gives it: onset, haptic, sound; [AtOnce] for none. */
        fun unpack(times: LongArray?): KeyOnset =
            if (times == null || times.size != 3) AtOnce else KeyOnset(times[0], times[1], times[2])
    }
}

/** A frame as its callback runs: its time ([timeNanos], Choreographer's), and when the callback runs ([nowNanos]). */
data class KeyFrame(val timeNanos: Long, val nowNanos: Long)

/** The frames a key's moment is planned in (#386): the display's, unless a JVM test gives its own. */
interface KeyFrames {
    /** The display's frame period, in ns. */
    val periodNanos: Long

    /** Calls [then] in the callback of the next frame: the one that draws what a touch just changed. */
    fun next(then: (KeyFrame) -> Unit)
}

/** The display's frames, through [Choreographer] on the main thread, at [refreshRate] frames a second. */
class ChoreographerFrames(refreshRate: Float) : KeyFrames {
    override val periodNanos: Long = (1e9 / refreshRate.takeIf { it > 1f }.let { it ?: 60f }).toLong()

    override fun next(then: (KeyFrame) -> Unit) {
        Choreographer.getInstance().postFrameCallback { time -> then(KeyFrame(time, System.nanoTime())) }
    }
}

/** The frames the key bar plans its keys' moments in: the display's, unless a JVM test provides its own. */
val LocalKeyFrames = staticCompositionLocalOf<KeyFrames?> { null }

/**
 * Sees what the key bar tells each sense, and when, for a debug build that measures a press's senses on a phone (#386).
 * Nothing in a build for use watches.
 */
interface KeyOnsetProbe {
    /** [stroke] is told to every sense now, planned in [frame]: null for a moment no frame shows, or with no plan. */
    fun told(stroke: KeyStroke, frame: KeyFrame?)

    /** The vibration of [stroke] is asked for now, at [nanos] on [System.nanoTime]'s clock. */
    fun vibrated(stroke: KeyStroke, nanos: Long) {}
}

/** The probe a debug build measures with; none otherwise. */
val LocalKeyOnsetProbe = staticCompositionLocalOf<KeyOnsetProbe?> { null }

/** The stroke rules the key bar asks: the core's, unless a JVM test provides its own. */
val LocalKeyStrokeRules = staticCompositionLocalOf<KeyStrokeRules> { NativeKeyStrokeRules }

/**
 * One moment of a key's stroke on the key bar: what each sense takes from the same event. The feel plays it (#384);
 * a key's sound (#385) and the alignment of the three (#386) take it too. [latched]: whether the key, a modifier, was
 * latched before the moment.
 */
data class KeyStroke(val key: String, val group: KeyCapGroup, val moment: KeyMoment, val latched: Boolean) {
    /**
     * When each sense starts (#386): not part of what happened, so two strokes of the same moment are equal whenever
     * they are felt. [KeyOnset.AtOnce] unless the key bar planned it ([at]).
     */
    var onset: KeyOnset = KeyOnset.AtOnce
        private set

    /** This stroke, its senses starting as [onset] says. */
    fun at(onset: KeyOnset): KeyStroke = copy().also { it.onset = onset }
}

/**
 * Keeps each key's stroke state, asks [rules] what each thing the key bar tells makes happen ([KeyTouch] as a finger
 * lands and leaves, and each key it sends), and tells each moment to every one of [outputs].
 *
 * On a phone whose senses are aligned ([KeyStrokeRules.aligns], #386) a moment carries when its senses start
 * ([KeyStroke.onset]). A press, a lift and a touch taken away are told in the callback of the next frame of [frames],
 * the one that draws the face they moved, planned from that frame's time. A held key's repeats are told as they come,
 * each on the hold's beat: the n-th one is due n repeat intervals after the first, however late it is told. A click
 * with no finger is due as it is told. On any other phone every moment is told at once, with no time of its own.
 * [barSurface] says, for the key it is asked about, that this key's lift is drawn on a surface of its own (#809) and
 * may be planned at the press's display time ([surfaceLiftOnTime]); the bar passes the key. [nanoTime] is
 * [System.nanoTime] unless a test gives its own; [probe] sees each moment as it is told.
 */
class KeyStrokes(
    private val rules: () -> KeyStrokeRules,
    private val outputs: () -> List<(KeyStroke) -> Unit>,
    private val frames: () -> KeyFrames? = { null },
    private val nanoTime: () -> Long = System::nanoTime,
    private val probe: () -> KeyOnsetProbe? = { null },
    private val barSurface: (String) -> Boolean = { false },
) {
    /** Each key's state; a key not here is idle. */
    private val states = HashMap<String, Int>()

    /**
     * A held key's run of repeats: when the first was told, and how many came. A timer woken late skips the places it
     * missed (`nextRepeat`), so the count can fall behind the beat: a repeat whose place is past is planned as one told
     * late, its senses together as soon as they can start (`KeyOnset.unframed`), which is where the timer has put it.
     */
    private class Run(val firstNanos: Long) {
        var count = 0
    }

    /** Each held key's run of repeats, from its first. */
    private val runs = HashMap<String, Run>()

    private fun on(key: String, group: KeyCapGroup, event: StrokeEvent, repeats: Boolean, latched: Boolean) {
        val r = rules()
        val step = r.step(states[key] ?: StrokeStep.Idle, event, repeats)
        if (step.state == StrokeStep.Idle) states -= key else states[key] = step.state
        val moment = step.moment ?: return
        if (moment != KeyMoment.Repeat) runs -= key
        val stroke = KeyStroke(key, group, moment, latched)
        val clock = frames()
        if (!r.aligns() || clock == null) return tell(stroke, null)
        val shown = KeyShown.of(moment)
        when {
            shown != KeyShown.None -> clock.next { frame ->
                // A lift's surface rule is asked per key: a modifier's lift frame on the bar's surface is still the
                // latch redraw's, one frame late for most of its taps, so the bar leaves it out (#419, [surfaceLiftOnTime]).
                val surface = shown == KeyShown.Lift && barSurface(key)
                tell(stroke.at(r.onset(shown, frame.nowNanos, frame.timeNanos, 0, clock.periodNanos, surface)), frame)
            }
            moment == KeyMoment.Repeat -> {
                val now = nanoTime()
                val run = runs.getOrPut(key) { Run(now) }
                tell(stroke.at(r.onset(KeyShown.None, now, run.firstNanos, run.count++, clock.periodNanos, false)), null)
            }
            else -> {
                val now = nanoTime()
                tell(stroke.at(r.onset(KeyShown.None, now, now, 0, clock.periodNanos, false)), null)
            }
        }
    }

    private fun tell(stroke: KeyStroke, frame: KeyFrame?) {
        probe()?.told(stroke, frame)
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

/**
 * The strokes of the key bar's keys, told to each of [outputs] ([KeyStrokes]), with [LocalKeyStrokeRules], planned in
 * the frames of [LocalKeyFrames] (the display's unless a test gives its own) and seen by [LocalKeyOnsetProbe].
 * [barSurface]: whether the bar draws on a surface of its own (#809), asked per key as each lift is planned; the bar
 * leaves its sticky modifiers out ([surfaceLiftOnTime], [KeyBar.kt]).
 */
@Composable
fun rememberKeyStrokes(vararg outputs: (KeyStroke) -> Unit, barSurface: (String) -> Boolean = { false }): KeyStrokes {
    val now by rememberUpdatedState(outputs.toList())
    val rules by rememberUpdatedState(LocalKeyStrokeRules.current)
    val given = LocalKeyFrames.current
    val view = LocalView.current
    val display = remember(view) { ChoreographerFrames(view.display?.refreshRate ?: 60f) }
    val frames by rememberUpdatedState(given ?: display)
    val probe by rememberUpdatedState(LocalKeyOnsetProbe.current)
    val surfaceOf = rememberUpdatedState(barSurface)
    return remember { KeyStrokes({ rules }, { now }, { frames }, probe = { probe }, barSurface = { surfaceOf.value(it) }) }
}
