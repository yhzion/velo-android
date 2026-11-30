package io.github.yhzion.velo.ui

/**
 * Reorder rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/sidebar/Reorder.zig` and its tests hold them). It keeps the questions it was asked.
 */
class FakeReorderRules(
    /** What [step] gives for a row's index and a direction (up true); one not listed has no place. */
    var steps: Map<Pair<Int, Boolean>, RowPlace> = emptyMap(),
    /** What [before] gives for every drop: null is a drop at its own place. */
    var drop: RowPlace? = null,
    /** What [moved] gives, as indices; null gives the order as it is. */
    var order: List<Int>? = null,
    /** What [slot] gives; null keeps the slot shown now. */
    var slotAt: Int? = null,
    /** What [liftable] gives. */
    var lifts: Boolean = false,
    /** What [keepInView] gives. */
    var keep: KeepInView = KeepInView.Stay,
    /** What [autoScroll] gives: the px a held row or key scrolls its list in a frame. */
    var scrolls: Float = 0f,
) : ReorderRules {
    /** What [scrollArmed] gives: whether the finger has moved enough for a lift to scroll its list. */
    var arms: Boolean = true
    /** The (armed, dx, dy, slop) of each [scrollArmed], in order. */
    val armAsked = mutableListOf<List<Any>>()
    /** The (y, top, bottom, edge, max, first, last) of each [autoScroll], in order, and the armed each was asked with. */
    val scrollArmedAsked = mutableListOf<Boolean>()
    /** The (drift, slop) each [autoScroll] was asked with, in the same order. */
    val driftAsked = mutableListOf<Pair<Float, Float>>()
    val scrollAsked = mutableListOf<List<Float>>()
    /** The answer a test chose for each [autoScroll] by what it asks, where two lists ask (a bar and its page); else [scrolls]. */
    var scrollOf: ((List<Float>) -> Float)? = null
    /** The (moving, target) of each [before], in order. */
    val drops = mutableListOf<Pair<Int, Int>>()
    /** The (activity, filtering, keepable, count) of each [liftable], in order. */
    val liftAsked = mutableListOf<List<Any>>()
    /** The rows of each [slot], in order. */
    val slotRows = mutableListOf<List<RowSpan>>()
    /** The (top, height, viewTop, viewBottom) of each [keepInView], in order. */
    val keepAsked = mutableListOf<List<Float>>()

    override fun step(count: Int, index: Int, up: Boolean) = steps[index to up]
    override fun before(count: Int, moving: Int, target: Int): RowPlace? {
        drops += moving to target
        return drop
    }
    override fun moved(count: Int, moving: Int, place: RowPlace) = order ?: List(count) { it }
    override fun slot(rows: List<RowSpan>, lifted: Int, current: Int, middle: Float): Int {
        slotRows += rows
        return slotAt ?: current
    }
    override fun within(rows: List<RowSpan>, lifted: Int, middle: Float) = middle
    override fun scrollArmed(armed: Boolean, dx: Float, dy: Float, slop: Float): Boolean {
        armAsked += listOf(armed, dx, dy, slop)
        return arms
    }
    override fun autoScroll(armed: Boolean, drift: Float, slop: Float, y: Float, top: Float, bottom: Float, edge: Float, max: Float, first: Float, last: Float): Float {
        val asked = listOf(y, top, bottom, edge, max, first, last)
        scrollArmedAsked += armed
        driftAsked += drift to slop
        scrollAsked += asked
        return scrollOf?.invoke(asked) ?: scrolls
    }
    override fun liftable(activity: Boolean, filtering: Boolean, keepable: Boolean, count: Int): Boolean {
        liftAsked += listOf(activity, filtering, keepable, count)
        return lifts
    }
    override fun keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float): KeepInView {
        keepAsked += listOf(top, height, viewTop, viewBottom)
        return keep
    }
}
