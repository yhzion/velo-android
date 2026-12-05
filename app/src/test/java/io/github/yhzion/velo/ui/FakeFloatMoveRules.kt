package io.github.yhzion.velo.ui

/**
 * The rules of moving a floating pane for a JVM test, which cannot load the core: the answers the test chose, never
 * the rules again (`native/src/rex/FloatMove.zig` and its tests hold them). It keeps the questions it was asked.
 */
class FakeFloatMoveRules : FloatMoveRules {
    /** One [drag] question. */
    data class Drag(val origin: Float, val size: Float, val travel: Float, val extent: Float, val reach: Float, val mirrored: Boolean)
    /** One [step] question. */
    data class Step(val position: Float, val size: Float, val toFar: Boolean, val mirrored: Boolean)

    /** What [drag] gives; as it is, the box stays where it started. */
    var dragTo: (Drag) -> Float = { it.origin }
    /** What [place] gives for a position; as it is, no position is a place. */
    var placeOf: (position: Float) -> Int? = { null }
    /** What [step] gives; as it is, the box stays where it is. */
    var stepTo: (Step) -> Float = { it.position }
    /** What [settle] gives; as it is, the position itself. */
    var settleTo: (position: Float) -> Float = { it }

    val drags = mutableListOf<Drag>()
    /** The slop of each [drag], in order: one for each of [drags]. */
    val slops = mutableListOf<Float>()
    val steps = mutableListOf<Step>()
    /** The (position, size) of each [settle], in order. */
    val settles = mutableListOf<Pair<Float, Float>>()
    /** The (position, size, mirrored) of each [place], in order. */
    val places = mutableListOf<Triple<Float, Float, Boolean>>()

    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, slop: Float, mirrored: Boolean): Float {
        val asked = Drag(origin, size, travel, extent, reach, mirrored)
        drags += asked
        slops += slop
        return dragTo(asked)
    }
    override fun place(position: Float, size: Float, mirrored: Boolean): Int? {
        places += Triple(position, size, mirrored)
        return placeOf(position)
    }
    override fun step(position: Float, size: Float, toFar: Boolean, mirrored: Boolean): Float {
        val asked = Step(position, size, toFar, mirrored)
        steps += asked
        return stepTo(asked)
    }
    override fun settle(position: Float, size: Float): Float {
        settles += position to size
        return settleTo(position)
    }

    // The tear-off's (#573).

    /** One [under] question. */
    data class Under(val finger: Float, val extent: Float, val size: Float, val along: Float, val inset: Float, val mirrored: Boolean)

    /** What [floated] gives: the size a torn-off pane is drawn at. */
    var floatedSize = 0.5f
    /** What [torn] gives for a finger (dx, dy) px away that was not off yet; as it is, no pull tears a pane off. */
    var tornAt: (dx: Float, dy: Float) -> Boolean = { _, _ -> false }
    /** What [give] gives for the px along its axis; as it is, the pane does not move. */
    var giveOf: (along: Float) -> Float = { 0f }
    /** What [under] gives; as it is, the start of the axis. */
    var underOf: (Under) -> Float = { 0f }

    /** The (was, dx, dy, density) of each [torn], in order. */
    val torns = mutableListOf<List<Any>>()
    /** The (along, across, limit) of each [give], in order. */
    val gives = mutableListOf<Triple<Float, Float, Float>>()
    val unders = mutableListOf<Under>()

    override fun floated(): Float = floatedSize
    override fun torn(was: Boolean, dx: Float, dy: Float, density: Float): Boolean {
        torns += listOf(was, dx, dy, density)
        return was || tornAt(dx, dy)
    }
    override fun give(along: Float, across: Float, limit: Float): Float {
        gives += Triple(along, across, limit)
        return giveOf(along)
    }
    override fun under(finger: Float, extent: Float, size: Float, along: Float, inset: Float, mirrored: Boolean): Float {
        val asked = Under(finger, extent, size, along, inset, mirrored)
        unders += asked
        return underOf(asked)
    }
}
