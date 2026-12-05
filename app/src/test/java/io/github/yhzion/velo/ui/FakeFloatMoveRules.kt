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
    val steps = mutableListOf<Step>()
    /** The (position, size) of each [settle], in order. */
    val settles = mutableListOf<Pair<Float, Float>>()
    /** The (position, size, mirrored) of each [place], in order. */
    val places = mutableListOf<Triple<Float, Float, Boolean>>()

    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, mirrored: Boolean): Float {
        val asked = Drag(origin, size, travel, extent, reach, mirrored)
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
}
