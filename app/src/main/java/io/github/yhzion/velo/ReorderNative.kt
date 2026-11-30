package io.github.yhzion.velo

/**
 * JNI bridge to the sidebar's reorder rules (`native/src/sidebar/Reorder.zig`, through libvelocore.so,
 * `native/src/jni.zig`). Pure decisions with no state: a row is its index among its siblings. A place crosses as one
 * Int: the index of the row it goes before (0 or more), [PLACE_END] for the end, or -2 for no move.
 * Use it through [io.github.yhzion.velo.ui.ReorderRules] ([io.github.yhzion.velo.ui.NativeReorderRules]).
 */
object ReorderNative {
    init {
        System.loadLibrary("velocore")
    }

    /** Move Up ([up]) or Move Down of the row at [index] of [count]: the place it goes to, or -2 at the end it faces. */
    @JvmStatic external fun step(count: Int, index: Int, up: Boolean): Int
    /** The place a drop of the row at [moving] on index [target] sends, or -2 at its own place. */
    @JvmStatic external fun before(count: Int, moving: Int, target: Int): Int
    /** The order after the row at [moving] goes to [place], as the indices of the order it leaves; null without memory. */
    @JvmStatic external fun moved(count: Int, moving: Int, place: Int): IntArray?
    /**
     * The index the lifted row ([lifted]) lands at with its middle at [middle] px, from the slot [current]: the group's
     * rows as they lay at the lift, by their [tops] and [heights] in px.
     */
    @JvmStatic external fun slot(tops: FloatArray, heights: FloatArray, lifted: Int, current: Int, middle: Float): Int
    /** [middle] kept within the group's places. */
    @JvmStatic external fun within(tops: FloatArray, heights: FloatArray, lifted: Int, middle: Float): Float
    /** Whether a lifted row or key may scroll its list yet: [armed] before, or the finger [dx], [dy] from where it was lifted has moved [slop] or more. */
    @JvmStatic external fun scrollArmed(armed: Boolean, dx: Float, dy: Float, slop: Float): Boolean
    /**
     * The px the list scrolls this frame with the finger at [y]: below 0 toward its start, within [edge] of [top] or
     * [bottom]; never past the group's top ([first]) or bottom ([last]), 0 before the lift is [armed], and 0 toward an
     * edge the finger is leaving ([drift] px along the list in the last moment, weighed against [slop]).
     */
    @JvmStatic external fun autoScroll(
        armed: Boolean, drift: Float, slop: Float, y: Float, top: Float, bottom: Float, edge: Float, max: Float, first: Float, last: Float,
    ): Float
    /** Whether a long press may lift a row of a group of [count]: not with Activity, a filter, an order it cannot keep, or one row. */
    @JvmStatic external fun liftable(activity: Boolean, filtering: Boolean, keepable: Boolean, count: Int): Boolean
    /**
     * How the list shows a row Move Up or Move Down moved, its top [top] px along the list and [height] tall, in a view
     * from [viewTop] to [viewBottom]: 0 (stay), [KEEP_TOP] or [KEEP_BOTTOM]. A row not laid out has a top of minus
     * or plus infinity, and one never laid out a [height] of NaN.
     */
    @JvmStatic external fun keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float): Int

    /** The place after every row (`place_end` in jni.zig). */
    const val PLACE_END = -1
    /** Its top goes to the view's top (`Keep.top`). */
    const val KEEP_TOP = 1
    /** Its bottom goes to the view's bottom (`Keep.bottom`). */
    const val KEEP_BOTTOM = 2
}
