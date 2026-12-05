package io.github.yhzion.velo

/**
 * JNI bridge to the rules of resizing a floating pane (`native/src/rex/FloatResize.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #571). Pure decisions with no state, one axis at a time. An origin (where the box starts, which
 * a resize keeps), a size and a least are fractions of the pane area, as the state gives a floating pane's box; a
 * travel, an extent and a reach are px. A stop of the box's moving edge crosses as its code (the area's middle line 0,
 * its end edge 1), or [NO_STOP] off both.
 * Use it through [io.github.yhzion.velo.ui.FloatResizeRules] ([io.github.yhzion.velo.ui.NativeFloatResizeRules]).
 */
object FloatResizeNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * The least size of a floating pane on an axis [extent] px long, as a fraction of it, where a dp is [density] px:
     * the least height on the way [down], else the least width.
     */
    @JvmStatic external fun least(extent: Float, density: Float, down: Boolean): Float
    /**
     * The size a finger's drag of the grip gives a box that starts at [origin] and was [size] long: the finger has gone
     * [travel] px along an axis [extent] px long, the box is no smaller than [least] and ends inside the area, and a
     * stop takes its edge from [reach] px away. [went]: the finger has gone along the axis in this drag, as a move's
     * rule says ([FloatMoveNative.gone]); an axis it has not gone along keeps its size (#592). [mirrored]: the axis is
     * drawn from its end (x in a right-to-left layout).
     */
    @JvmStatic external fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, least: Float, mirrored: Boolean): Float
    /** The code of the stop the moving edge of a box from [origin], [size] long, is on, or [NO_STOP]. */
    @JvmStatic external fun stop(origin: Float, size: Float, least: Float): Int
    /** The next of the box's sizes that is [larger], or smaller: [least], the one that ends at the middle line, the one that ends at the end edge. [size] itself when there is none. */
    @JvmStatic external fun step(origin: Float, size: Float, least: Float, larger: Boolean): Float

    /** What [stop] gives off both stops (`no_stop` in jni.zig). */
    const val NO_STOP = -1
}
