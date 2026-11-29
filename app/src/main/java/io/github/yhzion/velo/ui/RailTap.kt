package io.github.yhzion.velo.ui

import io.github.yhzion.velo.RailNative

/** A touch the double-tap judge is told, with the code the core reads it by (`DoubleTap.zig`'s `Kind`). */
enum class RailTouch(val code: Int) {
    Down(0), Move(1), Up(2),
    /** The system or a parent took the gesture away. */
    Cancel(3),
    /** Another finger joined the gesture. */
    ExtraPointer(4),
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
 * told: it never takes them from the strip's own gestures.
 */
interface RailTapJudge {
    /** Steps the judge by one [touch] at ([x], [y]) px, [tMs] its uptime in ms; true when it completes a clean double tap. */
    fun step(touch: RailTouch, x: Float, y: Float, tMs: Long, config: RailTapConfig): Boolean
    /** Lets go of what the judge holds; it is not stepped again. */
    fun close()
}

/** The core's double-tap judge ([RailNative.tapNew]): it holds the detector's handle until [close]. */
class NativeRailTapJudge : RailTapJudge {
    private var handle = RailNative.tapNew()

    override fun step(touch: RailTouch, x: Float, y: Float, tMs: Long, config: RailTapConfig): Boolean =
        handle != 0L && RailNative.tapStep(handle, touch.code, x, y, tMs,
            config.doubleTapTimeoutMs, config.doubleTapMinTimeMs, config.doubleTapSlopPx, config.touchSlopPx, config.longPressTimeoutMs) == 1

    override fun close() {
        if (handle == 0L) return
        RailNative.tapFree(handle)
        handle = 0L
    }
}
