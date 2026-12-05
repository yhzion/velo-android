package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.yhzion.velo.FloatResizeNative
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.feel
import kotlin.math.roundToInt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
     * its edge from [reach] px away. [mirrored]: the axis is drawn from its end (x in a right-to-left layout).
     */
    fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, least: Float, mirrored: Boolean): Float
    /** The stop the moving edge of a box from [origin], [size] long, is on; null off both. */
    fun stop(origin: Float, size: Float, least: Float): Int?
    /** The next of the box's sizes that is [larger], or smaller; [size] itself when there is none. */
    fun step(origin: Float, size: Float, least: Float, larger: Boolean): Float
}

/** The core's rules ([FloatResizeNative]). */
object NativeFloatResizeRules : FloatResizeRules {
    override fun least(extent: Float, density: Float, down: Boolean) = FloatResizeNative.least(extent, density, down)
    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, least: Float, mirrored: Boolean) =
        FloatResizeNative.drag(origin, size, travel, extent, reach, least, mirrored)
    override fun stop(origin: Float, size: Float, least: Float) = FloatResizeNative.stop(origin, size, least).takeIf { it != FloatResizeNative.NO_STOP }
    override fun step(origin: Float, size: Float, least: Float, larger: Boolean) = FloatResizeNative.step(origin, size, least, larger)
}

/** The rules the pane area resizes a floating pane by. */
val LocalFloatResizeRules = staticCompositionLocalOf<FloatResizeRules> { NativeFloatResizeRules }

/** This pane's own box, which is its layer's for a layer of one pane ([layerBox]). */
internal val FloatingLayer.paneBox: LayerBox get() = LayerBox(x, y, w, h)

/**
 * A size of a layer that is not the server's: [size], its box's width and height. [from] is null while a finger holds
 * it; once sent it is the box the state had then, and the size holds while the state still has that box.
 */
internal class FloatSize(val size: Size, val from: LayerBox?)

/**
 * How large the floating layers of one tab are drawn while that is not what the state says (#571): one a finger
 * resizes, or one sent and not yet back from the core, as a layer's place is kept ([FloatMoves]). By layer id.
 */
@Stable
internal class FloatSizes {
    private val sizes = mutableStateMapOf<String, FloatSize>()
    /** The sizes sent, in order, for [outwait] to time. */
    private val waits = Channel<Pair<String, FloatSize>>(Channel.UNLIMITED)

    /** How large [layer]'s box is now: its own size while it has one, else the [server]'s. Read while the panes are measured. */
    fun of(layer: String, server: LayerBox): Size {
        val size = sizes[layer]
        return if (size != null && (size.from == null || size.from == server)) size.size else Size(server.w, server.h)
    }

    /** A finger holds [layer] at [size]. */
    fun follow(layer: String, size: Size) {
        sizes[layer] = FloatSize(size, null)
    }

    /** [layer] was let go at [size] and that was sent: it stays so while the state has the [server] box, and no longer than its wait ([outwait]). */
    fun sent(layer: String, size: Size, server: LayerBox): FloatSize = FloatSize(size, server).also {
        sizes[layer] = it
        waits.trySend(layer to it)
    }

    /**
     * Ends each sent size when its wait is over ([FloatMoveWaitMs], a move's): no state showed the resize, so the server
     * refused it or never had it, and the server's size is drawn again. It never returns, and times the sizes for as
     * long as its caller runs. That is the pane area ([WindowPanes]) and not the grip that sent the size, as for a place
     * ([FloatMoves.outwait]): the grip goes when the connection is down or the overview opens.
     */
    suspend fun outwait(): Nothing = coroutineScope {
        for ((layer, size) in waits) launch {
            delay(FloatMoveWaitMs)
            forget(layer, size)
        }
        awaitCancellation()
    }

    /**
     * The state draws [layers] now. A sent size whose layer is not at the box it left any more is over at once, before
     * its wait, as a sent place is ([FloatMoves.seen]): when that box is the state's again later, another client's
     * doing, it is not this size's. A size a finger holds stays.
     */
    fun seen(layers: List<FloatingLayer>) {
        if (sizes.isEmpty()) return
        for ((layer, size) in sizes.toMap()) {
            if (size.from != null && layers.none { it.layer == layer && it.layerBox == size.from }) sizes.remove(layer)
        }
    }

    /** [layer] is drawn at the server's size again; with [size], only if that is still its own. */
    fun forget(layer: String, size: FloatSize? = null) {
        if (size == null || sizes[layer] === size) sizes.remove(layer)
    }
}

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

/** What changes under a resize while its grip stays: read as each event comes. */
private class ResizeFrame(val server: LayerBox, val area: IntSize, val rtl: Boolean, val reach: Float, val density: Float, val haptics: Boolean)

/**
 * The resize of the floating layer [layer] by its corner grip (#571), its box [server] in the state, in a pane area of
 * [area] px. A drag follows the finger by the rules from where the box is drawn ([moves]), feels each stop its edge
 * comes onto ([Feel.Step], as a move's place), and on release sends the size it has. A step (a screen reader's action)
 * sends the next size that way on its axis. A second finger anywhere in the tab ([fingers]) ends a drag with nothing
 * sent. The size sent stays drawn until the state has it, or for [FloatMoveWaitMs] when the server refused it
 * ([FloatSizes]).
 */
@Composable
internal fun rememberFloatResize(
    conn: HostConnection, moves: FloatMoves, sizes: FloatSizes, layer: String, server: LayerBox, area: IntSize, fingers: IntState, haptics: Boolean,
): PaneGripResize {
    val rules = LocalFloatResizeRules.current
    val view = LocalView.current
    val density = LocalDensity.current
    val frame by rememberUpdatedState(ResizeFrame(server, area, LocalLayoutDirection.current == LayoutDirection.Rtl, with(density) { SnapReach.toPx() }, density.density, haptics))
    return remember(conn, moves, sizes, layer, rules, view, fingers) {
        var origin = Offset.Zero
        var began = Size.Zero
        var across: Int? = null
        var down: Int? = null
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
            },
            onDrag = { travel ->
                val f = frame
                val size = Size(
                    rules.drag(origin.x, began.width, travel.x, f.area.width.toFloat(), f.reach, leastAcross(f), f.rtl),
                    rules.drag(origin.y, began.height, travel.y, f.area.height.toFloat(), f.reach, leastDown(f), false),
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
                if (dropped && size != Size(f.server.w, f.server.h)) send(size, f) else sizes.forget(layer)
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
