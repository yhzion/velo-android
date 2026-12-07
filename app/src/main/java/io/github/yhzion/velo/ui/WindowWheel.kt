package io.github.yhzion.velo.ui

import android.view.HapticFeedbackConstants
import io.github.yhzion.velo.EndPullAnswer
import io.github.yhzion.velo.EndPullNative
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

// The rail's window wheel (#304). A long press on the rail's free strip turns the strip into a wheel of the
// session's windows: each window the wheel turns past ticks once, and the window at its front when the finger lifts is
// selected. A plain drag on the strip scrolls the focused pane instead. The numbers come from the mockup the owner chose
// (v2, 2026-11-23).

/** The fastest the wheel turns, in windows per second: one tick every 25 ms at most, so ticks never blur into a buzz. */
internal const val WheelMaxSpeed = 40f

/** How far past the line between two windows the wheel goes before the next one is in front: a finger resting on the line ticks once. */
internal const val WheelHysteresis = 0.1f

/** How far past an end, in windows, the finger pulls before the end is felt. */
internal const val WheelEndPull = 0.35f

/** Back within this much of the ends, a pull past an end may be felt again. */
private const val WheelEndRearm = 0.1f

/** The farthest the finger's pull counts past an end, in windows. */
private const val WheelMaxPull = 1.6f

/** How quickly a let-go wheel comes to rest on its window, in seconds. derived: the mockup (v2). */
private const val WheelSettleSeconds = 0.07f

/** The finger's travel that turns a slow wheel by one window. derived: the mockup (v2), 28 dp. */
internal const val WheelDetentDp = 28f

/** The angle between two titles on the rail's drum, in degrees. derived: the mockup (v2). */
internal const val WheelTitleAngle = 30f

/** The least time between two ticks out, in ms: ticks a dropped frame bunched up leave one after another. */
internal const val WheelTickGapMs = 22L

/** A press shows no charge ring for this long: most scrolls begin within it. derived: the mockup (v2). */
internal const val ChargeDelayMs = 110L

/** The finger's speed, dp per ms, below which the wheel turns one window per [WheelDetentDp]. */
private const val GainFrom = 0.35f

/** The finger's speed, dp per ms, from which the wheel turns [MaxGain] windows per [WheelDetentDp]. */
private const val GainTo = 1.6f

/** How much farther a fast finger turns the wheel. derived: the mockup (v2). */
private const val MaxGain = 2.6f

private fun smoothStep(from: Float, to: Float, x: Float): Float {
    val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

/** How many windows one [WheelDetentDp] of travel turns at a finger's speed of [dpPerMs]: a quick flick goes farther. */
internal fun wheelGain(dpPerMs: Float): Float = 1f + (MaxGain - 1f) * smoothStep(GainFrom, GainTo, dpPerMs)

/** Where the wheel shows a pull of [over] windows past an end: it gives less and less, never three quarters of a window. */
internal fun wheelRubber(over: Float): Float = (1f - 1f / (over.coerceAtLeast(0f) * 0.6f + 1f)) * 0.75f

/** How full the ring around a press on the strip is after [heldMs]: empty while a scroll may still begin, full at the long press. */
internal fun pressCharge(heldMs: Long, longPressMs: Long): Float =
    if (longPressMs <= ChargeDelayMs) 1f else ((heldMs - ChargeDelayMs).toFloat() / (longPressMs - ChargeDelayMs)).coerceIn(0f, 1f)

/**
 * Where the ring's middle stands on a strip [height] px tall, px: at the press ([pressY]), kept [radius] inside the strip;
 * in the middle of a strip shorter than the ring. In landscape the rail's buttons can leave the strip no room at all, and
 * a press beside the page counter still reaches it through its touch target (#534).
 */
internal fun chargeCentre(pressY: Float, height: Float, radius: Float): Float =
    if (height < 2 * radius) height / 2 else pressY.coerceIn(radius, height - radius)

/** What the strip makes of a finger that has not yet held long enough to turn the wheel. */
internal enum class StripFinger {
    /** Still: it may become the wheel's. */
    Holding,
    /** It moved past the touch slop: it scrolls the focused pane. */
    Scrolls,
    /** Lifted, or joined by another finger: neither a scroll nor the wheel. */
    Gone,
}

/** A finger that went down on the strip and has moved by ([dx], [dy]). */
internal fun stripFinger(dx: Float, dy: Float, slop: Float, pressed: Boolean, fingers: Int): StripFinger = when {
    !pressed || fingers > 1 -> StripFinger.Gone
    abs(dx) > slop || abs(dy) > slop -> StripFinger.Scrolls
    else -> StripFinger.Holding
}

/** The haptic of a window the wheel turns past: the frequent tick of a dial where the system has it (API 34). */
internal fun wheelTickFeedback(sdk: Int): Int =
    if (sdk >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK

/**
 * The haptic of passing from one place of the order of every tab to the next (#507, [PassFeel]): another tab of the
 * same session is the wheel's tick ([wheelTickFeedback]); another session, or another remote, is the distinct tick of
 * a segment where the system has it (API 34), else a context click.
 */
internal fun passFeedback(feel: PassFeel, sdk: Int): Int = when (feel) {
    PassFeel.Tick -> wheelTickFeedback(sdk)
    PassFeel.Boundary -> if (sdk >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CONTEXT_CLICK
}

/** The haptic of a pull past an end; none below API 34, where no constant says it. */
internal fun wheelEndFeedback(sdk: Int): Int? =
    if (sdk >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE else null

/**
 * What the overview's row is felt as while it moves (#508), the same as the wheel: the card in front passing to another
 * tab of its session ([Tick]), into another session or remote ([Boundary]), and a pull past the first or the last card
 * ([End]).
 */
internal enum class RowFeel { Tick, Boundary, End }

/** The haptic of [feel] on API [sdk]: the wheel's own for each ([passFeedback], [wheelEndFeedback]); none for an end below API 34. */
internal fun rowFeedback(feel: RowFeel, sdk: Int): Int? = when (feel) {
    RowFeel.Tick -> passFeedback(PassFeel.Tick, sdk)
    RowFeel.Boundary -> passFeedback(PassFeel.Boundary, sdk)
    RowFeel.End -> wheelEndFeedback(sdk)
}

/**
 * Where a screen reader's step of the slider goes from the window at [at] of [count], asked for [value] (1 to [count]):
 * the window nearest [value], and at least the next one in the way it moved. A slider of two windows has no steps, and
 * its reader moves it a twentieth at a time: rounded, that would never leave the window.
 */
internal fun wheelStepTo(at: Int, value: Float, count: Int): Int {
    val asked = Math.round(value) - 1
    val target = when {
        value > at + 1 -> maxOf(asked, at + 1)
        value < at + 1 -> minOf(asked, at - 1)
        else -> at
    }
    return target.coerceIn(0, count - 1)
}

/** What a screen reader says of the wheel: the window in front and where it stands. */
internal fun wheelValueText(name: String, index: Int, count: Int): String = "$name, ${index + 1} of $count"

/**
 * What a screen reader says of the wheel that walks every tab (#510): the tab in front, its session and its remote, as a
 * card of another session is named ([otherCardDescription]), and where it stands in the order. A window whose session
 * has no name to say (the wheel of one session) is named alone, as before.
 */
internal fun wheelValueText(window: WheelWindow, index: Int, count: Int): String =
    if (window.sessionName.isEmpty() || window.remoteName.isEmpty()) wheelValueText(window.name, index, count)
    else "${otherCardDescription(window.name, window.sessionName, window.remoteName)}, ${index + 1} of $count"

/** The feel of passing between two windows of [fromGroup] and [toGroup] where no rules are given: the core's answer today. */
internal fun groupFeel(fromGroup: Int, toGroup: Int): PassFeel = if (fromGroup == toGroup) PassFeel.Tick else PassFeel.Boundary

/** Only titles within three places of the front of the drum are laid out. */
internal fun drumTitleRange(front: Int, count: Int): IntRange = maxOf(0, front - 3)..minOf(count - 1, front + 3)

/** Degrees from the front; the titles unroll as the drum opens. [open] is in 0..1. */
internal fun drumTitleAngle(index: Int, position: Float, open: Float): Float =
    (index - position) * WheelTitleAngle * (0.3f + 0.7f * open)

/** Degrees from the front of the divider after the title at [index] (#510): halfway to the next title, as the drum turns. */
internal fun drumDividerAngle(index: Int, position: Float, open: Float): Float = drumTitleAngle(index, position - 0.5f, open)

/**
 * Where a divider [off] pixels from the drum's middle is drawn, the front lens reaching [edge] pixels each side: where
 * it is outside the lens, and on the lens's edge on its own side while it is under it, so that it never crosses the
 * front title and the boundary next to the front stays in sight. It goes over to the other edge as the front passes it.
 */
internal fun drumDividerOffset(off: Float, edge: Float): Float = when {
    abs(off) >= edge -> off
    off < 0f -> -edge
    else -> edge
}

internal fun drumTitleVisible(angle: Float, open: Float): Boolean = open > 0f && abs(angle) < 88f

/** What the wheel felt in one step of the finger. */
internal enum class WheelTick { End }

/**
 * The window wheel of [count] windows, opened on the window at [start]. [position] is where it is drawn, in windows;
 * [index] the window in front, the last one it ticked past. The finger [drag]s it; time [advance]s it toward the
 * finger, no faster than [WheelMaxSpeed]; let go ([release]), it comes to rest on [index].
 */
internal class WindowWheel(val count: Int, start: Int) {
    init {
        require(count > 0) { "a wheel of no windows" }
    }

    var index = start.coerceIn(0, count - 1)
        private set
    var position = index.toFloat()
        private set
    /** Where the finger has pulled the wheel to, ends not held back. */
    private var pull = position
    private var held = true
    private var pastEnd = false

    private val last get() = (count - 1).toFloat()

    /** Where the finger's pull shows: past an end, held back by [wheelRubber]. */
    val target: Float get() = when {
        pull < 0f -> -wheelRubber(-pull)
        pull > last -> last + wheelRubber(pull - last)
        else -> pull
    }

    /** At rest on its window after the finger let go. */
    val resting: Boolean get() = !held && position == index.toFloat()

    /**
     * The finger turned the wheel by [windows], toward later windows when positive. [WheelTick.End] the first time
     * its pull passes an end; it may be felt again once the pull has come back ([EndPullNative.wheel]).
     */
    fun drag(windows: Float): WheelTick? {
        if (!held) return null
        pull = (pull + windows).coerceIn(-WheelMaxPull, last + WheelMaxPull)
        // How far past an end the finger now is, signed toward that end: the core's rule decides the feel (#524).
        val over = pull - pull.coerceIn(0f, last)
        val answer = EndPullAnswer.unpack(
            EndPullNative.wheel(felt = pastEnd, over = over, threshold = WheelEndPull, rearm = WheelEndRearm),
        )
        pastEnd = answer.felt
        return if (answer.feltNow) WheelTick.End else null
    }

    /** The finger let go: the wheel comes to rest on [index]. */
    fun release() {
        held = false
        pull = index.toFloat()
    }

    /**
     * [seconds] passed: the wheel turns toward the finger (held) or its window (let go), no faster than
     * [WheelMaxSpeed]. Returns how many windows it turned past, each one a tick.
     */
    fun advance(seconds: Float): Int {
        val goal = if (held) target else index.toFloat()
        val most = WheelMaxSpeed * seconds.coerceAtLeast(0f)
        var step = if (held) goal - position else (goal - position) * (1f - exp(-seconds / WheelSettleSeconds))
        if (abs(step) > most) step = most * sign(step)
        position += step
        if (!held && abs(goal - position) < 0.002f) position = goal
        var ticks = 0
        while (position > index + 0.5f + WheelHysteresis && index < count - 1) {
            index++
            ticks++
        }
        while (position < index - 0.5f - WheelHysteresis && index > 0) {
            index--
            ticks++
        }
        return ticks
    }
}
