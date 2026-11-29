package io.github.yhzion.velo.ui

import io.github.yhzion.velo.RailNative

/**
 * What a pointer did in a touch event on the strip, as the system reports it, with the code the core reads it by
 * (`DoubleTap.zig`'s `ChangeKind`). [Move] is any change of a pointer that stays down, moved or not.
 */
enum class RailTouch(val code: Int) {
    Down(0), Move(1), Up(2),
}

/** The device's thresholds the double tap is judged with, in ms and px (the system's `ViewConfiguration`). */
data class RailTapConfig(
    val doubleTapTimeoutMs: Long, val doubleTapSlopPx: Float, val touchSlopPx: Float, val longPressTimeoutMs: Long,
    /** The least time from the first lift to the second press: a sooner press is one contact bounced, not a second tap. */
    val doubleTapMinTimeMs: Long,
)

/**
 * The judge of a double tap on the rail's free strip, one per strip: the core's (`native/src/input/DoubleTap.zig`,
 * [NativeRailTapJudge]); a JVM test, which cannot load the core, passes its own. It only watches the touches it is
 * told: it never takes them from the strip's own gestures. It is told every pointer's change as the system reports it,
 * and decides itself which pointer's touches are the taps, another finger joined, and a lift taken away.
 */
interface RailTapJudge {
    /**
     * Steps the judge by one pointer's change in a touch event: [touch] what [pointer] did at ([x], [y]) px, [tMs] its
     * uptime in ms, [pressed] how many pointers of the event are down after it, [consumed] whether a handler before the
     * strip took it. True when it completes a clean double tap.
     */
    fun step(touch: RailTouch, pointer: Long, x: Float, y: Float, tMs: Long, pressed: Int, consumed: Boolean, config: RailTapConfig): Boolean
    /** Lets go of what the judge holds; it is not stepped again. */
    fun close()
}

/** The core's double-tap judge ([RailNative.tapNew]): it holds the detector's handle until [close]. */
class NativeRailTapJudge : RailTapJudge {
    private var handle = RailNative.tapNew()

    override fun step(touch: RailTouch, pointer: Long, x: Float, y: Float, tMs: Long, pressed: Int, consumed: Boolean, config: RailTapConfig): Boolean =
        // Named, so the compiler keeps each value in its place: the JNI call takes them by position alone.
        handle != 0L && RailNative.tapStep(
            handle = handle, kind = touch.code, pointer = pointer, x = x, y = y, tMs = tMs, pressed = pressed, consumed = consumed,
            doubleTapTimeoutMs = config.doubleTapTimeoutMs, doubleTapMinTimeMs = config.doubleTapMinTimeMs,
            doubleTapSlopPx = config.doubleTapSlopPx, touchSlopPx = config.touchSlopPx, longPressTimeoutMs = config.longPressTimeoutMs,
        ) == 1

    override fun close() {
        if (handle == 0L) return
        RailNative.tapFree(handle)
        handle = 0L
    }
}
