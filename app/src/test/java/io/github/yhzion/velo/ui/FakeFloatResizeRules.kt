package io.github.yhzion.velo.ui

/**
 * The rules of resizing a floating pane for a JVM test, which cannot load the core: the answers the test chose, never
 * the rules again (`native/src/rex/FloatResize.zig` and its tests hold them). It keeps the questions it was asked.
 */
class FakeFloatResizeRules : FloatResizeRules {
    /** One [drag] question. */
    data class Drag(val origin: Float, val size: Float, val travel: Float, val extent: Float, val reach: Float, val least: Float, val mirrored: Boolean)
    /** One [step] question. */
    data class Step(val origin: Float, val size: Float, val least: Float, val larger: Boolean)

    /** What [least] gives on the way across and on the way down. */
    var leastAcross = 0.4f
    var leastDown = 0.2f
    /** What [drag] gives; as it is, the box keeps its size. */
    var dragTo: (Drag) -> Float = { it.size }
    /** What [stop] gives for a size; as it is, no size is on a stop. */
    var stopOf: (size: Float) -> Int? = { null }
    /** What [step] gives; as it is, the size itself: no step. */
    var stepTo: (Step) -> Float = { it.size }

    /** The (extent, density, down) of each [least], in order. */
    val leasts = mutableListOf<Triple<Float, Float, Boolean>>()
    val drags = mutableListOf<Drag>()
    /** The slop of each [drag], in order: one for each of [drags]. */
    val slops = mutableListOf<Float>()
    val steps = mutableListOf<Step>()
    /** The (origin, size, least) of each [stop], in order. */
    val stops = mutableListOf<Triple<Float, Float, Float>>()

    override fun least(extent: Float, density: Float, down: Boolean): Float {
        leasts += Triple(extent, density, down)
        return if (down) leastDown else leastAcross
    }
    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, slop: Float, least: Float, mirrored: Boolean): Float {
        val asked = Drag(origin, size, travel, extent, reach, least, mirrored)
        drags += asked
        slops += slop
        return dragTo(asked)
    }
    override fun stop(origin: Float, size: Float, least: Float): Int? {
        stops += Triple(origin, size, least)
        return stopOf(size)
    }
    override fun step(origin: Float, size: Float, least: Float, larger: Boolean): Float {
        val asked = Step(origin, size, least, larger)
        steps += asked
        return stepTo(asked)
    }
}
