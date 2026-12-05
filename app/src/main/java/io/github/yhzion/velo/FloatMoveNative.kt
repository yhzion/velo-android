package io.github.yhzion.velo

/**
 * JNI bridge to the rules of moving a floating pane (`native/src/rex/FloatMove.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #567). Pure decisions with no state, one axis at a time. A position and a size are fractions
 * of the pane area, as the state gives a floating pane's box; a travel, an extent, a reach and a slop are px. A place crosses
 * as its code as the screen shows it (left or top 0, centre 1, right or bottom 2), or [NO_PLACE] between places.
 * A tiled pane torn off its layout by its handle (#573) is moved by the same rules, from [under] the finger.
 * Use it through [io.github.yhzion.velo.ui.FloatMoveRules] ([io.github.yhzion.velo.ui.NativeFloatMoveRules]).
 */
object FloatMoveNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * Whether a finger has gone along an axis in the drag it is on (#592): it [was], or it is [travel] px from where it
     * went down there and that is farther than [slop] px, the touch slop. The caller keeps the answer for each axis of
     * a drag and says it again as [was], so that an axis once gone stays gone until the finger lifts.
     */
    @JvmStatic external fun gone(was: Boolean, travel: Float, slop: Float): Boolean
    /**
     * Where a finger's drag puts a box [size] long that started at [origin]: the finger has gone [travel] px along an
     * axis [extent] px long, and a place takes the box from [reach] px away. [went]: the finger has gone along the
     * axis in this drag ([gone]); an axis it has not gone along keeps the box where it began (#592). [mirrored]: the
     * axis is drawn from its end (x in a right-to-left layout).
     */
    @JvmStatic external fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, mirrored: Boolean): Float
    /** The code of the place a box [size] long is at when it starts at [position], as the screen shows it, or [NO_PLACE]. */
    @JvmStatic external fun place(position: Float, size: Float, mirrored: Boolean): Int
    /** Where one step to the right or down ([toFar]), or to the left or up, takes a box [size] long from [position]. */
    @JvmStatic external fun step(position: Float, size: Float, toFar: Boolean, mirrored: Boolean): Float
    /** The place nearest to [position], as where a box [size] long starts there. */
    @JvmStatic external fun settle(position: Float, size: Float): Float

    // A tiled pane's way off its layout into that move (#573).

    /** The usual floating size, the same each way: what a pane torn off its layout is drawn at and asked for. */
    @JvmStatic external fun floated(): Float
    /**
     * Whether a pane pulled by its handle is off its layout: it [was], or the finger is past the threshold, ([dx], [dy])
     * px from where it went down on a screen of [density] px a dp.
     */
    @JvmStatic external fun torn(was: Boolean, dx: Float, dy: Float, density: Float): Boolean
    /**
     * How far a pane that has not come off moves with the finger along one axis, in px: the finger is [along] px away on
     * it and [across] px on the other, and the pane never moves [limit] px or more.
     */
    @JvmStatic external fun give(along: Float, across: Float, limit: Float): Float
    /**
     * Where a box [size] long starts when a finger holds it, before it is fitted: the finger is at [finger] px on an
     * axis [extent] px long, [along] of the box's length from its start and [inset] px farther. [mirrored]: the axis is
     * drawn from its end.
     */
    @JvmStatic external fun under(finger: Float, extent: Float, size: Float, along: Float, inset: Float, mirrored: Boolean): Float

    /** What [place] gives between places (`no_place` in jni.zig). */
    const val NO_PLACE = -1
}
