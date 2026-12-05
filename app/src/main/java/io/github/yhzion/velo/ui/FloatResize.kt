package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.yhzion.velo.FloatResizeNative
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.feel
import kotlin.math.roundToInt

/*
 * Resizing a floating pane by its corner grip (#571), beside its move (FloatMove.kt). The grip reports the finger
 * ([PaneGripResize]); the rules say what size that gives the pane's layer ([FloatResizeRules], the core's);
 * [FloatSizes] keeps the size while it is not the server's; [floatBox] draws it. On release the size goes to the core
 * (`resizeLayer`), which asks the server: the bounds are the session's, so every client shows the resize. The corner
 * opposite the grip stays: a resize changes the box's size and never where it starts.
 */

/**
 * The rules of resizing a floating layer, one axis at a time: origins (where the box starts), sizes and leasts are
 * fractions of the pane area, travels, extents and reaches are px. The app's are the core's
 * ([NativeFloatResizeRules], `native/src/rex/FloatResize.zig`); a JVM test, which cannot load the core, provides its
 * own through [LocalFloatResizeRules]. The moving edge of a box has two stops: 0 on the area's middle line, 1 on its
 * end edge.
 */
interface FloatResizeRules {
    /** The least size on an axis [extent] px long, where a dp is [density] px: the least height on the way [down], else the least width. */
    fun least(extent: Float, density: Float, down: Boolean): Float
    /**
     * The size a finger's drag gives a box that starts at [origin] and was [size] long: the finger has gone [travel]
     * px along an axis [extent] px long, the box is no smaller than [least] and ends on the axis, and a stop takes
     * its edge from [reach] px away. [went]: the finger has gone along the axis in this drag, as a move's rule says
     * ([FloatMoveRules.gone]). An axis it has not gone along keeps its size: a waver changes and snaps nothing.
     * [mirrored]: the axis is drawn from its end (x in a right-to-left layout).
     */
    fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, least: Float, mirrored: Boolean): Float
    /** The stop the moving edge of a box from [origin], [size] long, is on; null off both. */
    fun stop(origin: Float, size: Float, least: Float): Int?
    /** The next of the box's sizes that is [larger], or smaller; [size] itself when there is none. */
    fun step(origin: Float, size: Float, least: Float, larger: Boolean): Float
}

/** The core's rules ([FloatResizeNative]). */
object NativeFloatResizeRules : FloatResizeRules {
    override fun least(extent: Float, density: Float, down: Boolean) = FloatResizeNative.least(extent, density, down)
    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, least: Float, mirrored: Boolean) =
        FloatResizeNative.drag(origin, size, travel, extent, reach, went, least, mirrored)
    override fun stop(origin: Float, size: Float, least: Float) = FloatResizeNative.stop(origin, size, least).takeIf { it != FloatResizeNative.NO_STOP }
    override fun step(origin: Float, size: Float, least: Float, larger: Boolean) = FloatResizeNative.step(origin, size, least, larger)
}

/** The rules the pane area resizes a floating pane by. */
val LocalFloatResizeRules = staticCompositionLocalOf<FloatResizeRules> { NativeFloatResizeRules }

/** This pane's own box, which is its layer's for a layer of one pane ([layerBox]). */
internal val FloatingLayer.paneBox: LayerBox get() = LayerBox(x, y, w, h)

/**
 * Where and how large a floating pane is drawn in a pane area of [area] px: the state's box, or its layer's own place
 * ([moves], #567) and size ([sizes], #571) while a finger holds it or its request is on the way. Both are read while
 * the pane is measured and placed, so a drag composes nothing again. [box] is the box of the pane's [layer] in the
 * state and [pane] the pane's own: a pane keeps its share of its layer's box as that grows and shrinks, as the server
 * keeps it. Without [pane] the layer's whole box is drawn. The box is kept on the area to the px: at the far end the
 * place and the size may each round up.
 */
internal fun Modifier.floatBox(moves: FloatMoves, sizes: FloatSizes, layer: String, box: LayerBox, area: IntSize, pane: LayerBox = box): Modifier =
    layout { measurable, _ ->
        val at = moves.at(layer, box)
        val size = sizes.of(layer, box)
        val across = if (box.w > 0f) size.width / box.w else 1f
        val down = if (box.h > 0f) size.height / box.h else 1f
        val width = (pane.w * across * area.width).roundToInt().coerceAtLeast(0)
        val height = (pane.h * down * area.height).roundToInt().coerceAtLeast(0)
        val x = ((at.x + (pane.x - box.x) * across) * area.width).roundToInt().coerceIn(0, (area.width - width).coerceAtLeast(0))
        val y = ((at.y + (pane.y - box.y) * down) * area.height).roundToInt().coerceIn(0, (area.height - height).coerceAtLeast(0))
        val placeable = measurable.measure(Constraints.fixed(width, height))
        layout(width, height) { placeable.placeRelative(x, y) }
    }

/**
 * Whether the pane [f] of the drawn floating panes [floats] carries its layer's grip (#571): the layer holds the pane
 * that takes the keys ([focused]), as the grip is drawn on the selected floating pane alone, and [f] is the layer's
 * last pane, the one at its box's end corner (the last leaf of a split tree lies after every split above it).
 */
internal fun carriesGrip(floats: List<FloatingLayer>, f: FloatingLayer, focused: String?): Boolean =
    f.layer.isNotEmpty() && focused != null && floats.last { it.layer == f.layer }.block == f.block && floats.any { it.layer == f.layer && it.block == focused }

/** What a screen reader hears of how large a floating pane is: its share of the pane area each way. */
internal fun floatSizeSaid(size: Size): String = "${(size.width * 100).roundToInt()}% wide, ${(size.height * 100).roundToInt()}% tall"

/** What changes under a resize while its grip stays: read as each event comes. [slop] is the touch slop, in px. */
private class ResizeFrame(val server: LayerBox, val area: IntSize, val rtl: Boolean, val reach: Float, val slop: Float, val density: Float, val haptics: Boolean)

/**
 * The resize of the floating layer [layer] by its corner grip (#571), its box [server] in the state, in a pane area of
 * [area] px. A drag follows the finger by the rules from where the box is drawn ([moves]), along each axis the finger
 * has gone farther than the touch slop, from the moment it has and for the rest of the drag (#592: a move's rule and
 * its memory, [FloatMoveRules.gone], [DragAxes]), feels each stop its edge comes onto ([Feel.Step], as a
 * move's place), and on release sends the size it has. A step (a screen reader's action) sends the next size that way
 * on its axis. A second finger anywhere in the tab ([fingers]) ends a drag with nothing sent. The size sent stays
 * drawn until the state has it, or for [FloatMoveWaitMs] when the server refused it ([FloatSizes]).
 */
@Composable
internal fun rememberFloatResize(
    conn: HostConnection, moves: FloatMoves, sizes: FloatSizes, layer: String, server: LayerBox, area: IntSize, fingers: IntState, haptics: Boolean,
): PaneGripResize {
    val rules = LocalFloatResizeRules.current
    // Which axes the finger has gone along is a move's rule: one for both.
    val moving = LocalFloatMoveRules.current
    val view = LocalView.current
    val density = LocalDensity.current
    val slop = LocalViewConfiguration.current.touchSlop
    val frame by rememberUpdatedState(ResizeFrame(server, area, LocalLayoutDirection.current == LayoutDirection.Rtl, with(density) { SnapReach.toPx() }, slop, density.density, haptics))
    return remember(conn, moves, sizes, layer, rules, moving, view, fingers) {
        var origin = Offset.Zero
        var began = Size.Zero
        var across: Int? = null
        var down: Int? = null
        val axes = DragAxes()
        fun leastAcross(f: ResizeFrame) = rules.least(f.area.width.toFloat(), f.density, false)
        fun leastDown(f: ResizeFrame) = rules.least(f.area.height.toFloat(), f.density, true)
        fun stops(at: Offset, size: Size, f: ResizeFrame) = rules.stop(at.x, size.width, leastAcross(f)) to rules.stop(at.y, size.height, leastDown(f))
        // The size goes to the core, and stays drawn until the state has it or the wait is over ([FloatSizes.sent]).
        fun send(size: Size, f: ResizeFrame) {
            sizes.sent(layer, size, f.server)
            conn.op("resizeLayer", "layer" to layer, "w" to size.width, "h" to size.height)
        }
        PaneGripResize(
            onBegin = {
                val f = frame
                origin = moves.at(layer, f.server)
                began = sizes.of(layer, f.server)
                stops(origin, began, f).let { (a, d) -> across = a; down = d }
                axes.begin()
            },
            onDrag = { travel ->
                val f = frame
                axes.at(moving, travel, f.slop)
                val size = Size(
                    rules.drag(origin.x, began.width, travel.x, f.area.width.toFloat(), f.reach, axes.across, leastAcross(f), f.rtl),
                    rules.drag(origin.y, began.height, travel.y, f.area.height.toFloat(), f.reach, axes.down, leastDown(f), false),
                )
                sizes.follow(layer, size)
                val (a, d) = stops(origin, size, f)
                if (f.haptics && ((a != null && a != across) || (d != null && d != down))) view.feel(Feel.Step)
                across = a
                down = d
            },
            onEnd = { dropped ->
                val f = frame
                val size = sizes.of(layer, f.server)
                // The size the state has is no resize, unless another size is on its way to the server: then it is the way back.
                if (dropped && (size != Size(f.server.w, f.server.h) || sizes.awaited(layer, f.server))) send(size, f) else sizes.forget(layer)
            },
            onStep = { step ->
                val f = frame
                val at = moves.at(layer, f.server)
                val from = sizes.of(layer, f.server)
                val to = when (step) {
                    PaneSizeStep.Wider, PaneSizeStep.Narrower -> from.copy(width = rules.step(at.x, from.width, leastAcross(f), step == PaneSizeStep.Wider))
                    PaneSizeStep.Taller, PaneSizeStep.Shorter -> from.copy(height = rules.step(at.y, from.height, leastDown(f), step == PaneSizeStep.Taller))
                }
                // The rules give the size itself where none is farther that way: no step, and nothing to send.
                if (to == from) false else {
                    send(to, f)
                    true
                }
            },
            size = { floatSizeSaid(sizes.of(layer, frame.server)) },
            fingers = fingers,
        )
    }
}
