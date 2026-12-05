package io.github.yhzion.velo

/**
 * JNI bridge to the rules of moving a floating pane (`native/src/rex/FloatMove.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #567). Pure decisions with no state, one axis at a time. A position and a size are fractions
 * of the pane area, as the state gives a floating pane's box; a travel, an extent and a reach are px. A place crosses
 * as its code as the screen shows it (left or top 0, centre 1, right or bottom 2), or [NO_PLACE] between places.
 * Use it through [io.github.yhzion.velo.ui.FloatMoveRules] ([io.github.yhzion.velo.ui.NativeFloatMoveRules]).
 */
object FloatMoveNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * Where a finger's drag puts a box [size] long that started at [origin]: the finger has gone [travel] px along an
     * axis [extent] px long, and a place takes the box from [reach] px away. [mirrored]: the axis is drawn from its
     * end (x in a right-to-left layout).
     */
    @JvmStatic external fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, mirrored: Boolean): Float
    /** The code of the place a box [size] long is at when it starts at [position], as the screen shows it, or [NO_PLACE]. */
    @JvmStatic external fun place(position: Float, size: Float, mirrored: Boolean): Int
    /** Where one step to the right or down ([toFar]), or to the left or up, takes a box [size] long from [position]. */
    @JvmStatic external fun step(position: Float, size: Float, toFar: Boolean, mirrored: Boolean): Float
    /** The place nearest to [position], as where a box [size] long starts there. */
    @JvmStatic external fun settle(position: Float, size: Float): Float

    /** What [place] gives between places (`no_place` in jni.zig). */
    const val NO_PLACE = -1
}
