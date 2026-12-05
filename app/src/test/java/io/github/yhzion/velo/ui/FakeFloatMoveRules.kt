package io.github.yhzion.velo.ui

/**
 * The rules of moving a floating pane for a JVM test, which cannot load the core: the answers the test chose, never
 * the rules again (`native/src/rex/FloatMove.zig` and its tests hold them). It keeps the questions it was asked.
 */
class FakeFloatMoveRules : FloatMoveRules {
    /** One [drag] question. [went]: the axis was said to be gone, which it is unless the test's [goneAt] says otherwise. */
    data class Drag(val origin: Float, val size: Float, val travel: Float, val extent: Float, val reach: Float, val mirrored: Boolean, val went: Boolean = true)
    /** One [step] question. */
    data class Step(val position: Float, val size: Float, val toFar: Boolean, val mirrored: Boolean)

    /** What [gone] gives for an axis that was not gone yet, by its travel and the slop; as it is, every axis is gone at once. */
    var goneAt: (travel: Float, slop: Float) -> Boolean = { _, _ -> true }
    /** What [drag] gives; as it is, the box stays where it started. */
    var dragTo: (Drag) -> Float = { it.origin }
    /** What [place] gives for a position; as it is, no position is a place. */
    var placeOf: (position: Float) -> Int? = { null }
    /** What [step] gives; as it is, the box stays where it is. */
    var stepTo: (Step) -> Float = { it.position }
    /** What [settle] gives; as it is, the position itself. */
    var settleTo: (position: Float) -> Float = { it }

    val drags = mutableListOf<Drag>()
    /** The (was, travel, slop) of each [gone], in order: one for each axis of each step of a drag. */
    val gones = mutableListOf<Triple<Boolean, Float, Float>>()
    /** The slop of each [gone], in order. */
    val slops get() = gones.map { it.third }
    val steps = mutableListOf<Step>()
    /** The (position, size) of each [settle], in order. */
    val settles = mutableListOf<Pair<Float, Float>>()
    /** The (position, size, mirrored) of each [place], in order. */
    val places = mutableListOf<Triple<Float, Float, Boolean>>()

    /** As the rule: an axis that [was] gone is gone. What the caller kept of the last answer is all that makes it so here. */
    override fun gone(was: Boolean, travel: Float, slop: Float): Boolean {
        gones += Triple(was, travel, slop)
        return was || goneAt(travel, slop)
    }
    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, mirrored: Boolean): Float {
        val asked = Drag(origin, size, travel, extent, reach, mirrored, went)
        drags += asked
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
