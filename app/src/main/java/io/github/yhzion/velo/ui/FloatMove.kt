package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.FloatMoveNative
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.feel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Moving a floating pane by its handle (#567). The handle reports the finger ([PaneHandleMove]); the rules say where
 * that puts the pane's layer ([FloatMoveRules], the core's); [FloatMoves] keeps the place while it is not the
 * server's; [WindowPanes] draws it. On release the place goes to the core (`moveLayer`), which asks the server: the
 * bounds are the session's, so every client shows the move.
 */

/**
 * The rules of moving a floating layer, one axis at a time: positions and sizes are fractions of the pane area,
 * travels, extents and reaches are px. The app's are the core's ([NativeFloatMoveRules],
 * `native/src/rex/FloatMove.zig`); a JVM test, which cannot load the core, provides its own through
 * [LocalFloatMoveRules]. An axis has three places: 0 at the left or top of the screen, 1 in the middle, 2 at the right
 * or bottom. [mirrored]: the axis is drawn from its end (x in a right-to-left layout).
 */
interface FloatMoveRules {
    /**
     * Where a finger's drag puts a box [size] long that started at [origin]: the finger has gone [travel] px along
     * an axis [extent] px long, the box stays whole on the axis, and a place takes it from [reach] px away.
     */
    fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, mirrored: Boolean): Float
    /** The place a box [size] long is at when it starts at [position]; null between places. */
    fun place(position: Float, size: Float, mirrored: Boolean): Int?
    /** Where one step to the right or down ([toFar]), or to the left or up, takes the box: the next place that way. */
    fun step(position: Float, size: Float, toFar: Boolean, mirrored: Boolean): Float
    /** The place nearest to [position], as where the box starts there. */
    fun settle(position: Float, size: Float): Float

    // A tiled pane's way off its layout into this move (#573, FloatTear.kt).

    /** The usual floating size, the same each way: what a pane torn off its layout is drawn at and asked for. */
    fun floated(): Float
    /**
     * Whether a pane pulled by its handle is off its layout: it [was] (it stays off until the finger lifts), or the
     * finger is past the threshold, ([dx], [dy]) px from where it went down on a screen of [density] px a dp.
     */
    fun torn(was: Boolean, dx: Float, dy: Float, density: Float): Boolean
    /**
     * How far a pane that has not come off moves with the finger along one axis, in px: the finger is [along] px away
     * on it and [across] px on the other, and the pane never moves [limit] px or more.
     */
    fun give(along: Float, across: Float, limit: Float): Float
    /**
     * Where a box [size] long starts when a finger holds it, for [drag] to fit as its origin: the finger is at
     * [finger] px on an axis [extent] px long, [along] of the box's length from its start and [inset] px farther.
     */
    fun under(finger: Float, extent: Float, size: Float, along: Float, inset: Float, mirrored: Boolean): Float
}

/** The core's rules ([FloatMoveNative]). */
object NativeFloatMoveRules : FloatMoveRules {
    override fun drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, mirrored: Boolean) =
        FloatMoveNative.drag(origin, size, travel, extent, reach, mirrored)
    override fun place(position: Float, size: Float, mirrored: Boolean) =
        FloatMoveNative.place(position, size, mirrored).takeIf { it != FloatMoveNative.NO_PLACE }
    override fun step(position: Float, size: Float, toFar: Boolean, mirrored: Boolean) = FloatMoveNative.step(position, size, toFar, mirrored)
    override fun settle(position: Float, size: Float) = FloatMoveNative.settle(position, size)
    override fun floated() = FloatMoveNative.floated()
    override fun torn(was: Boolean, dx: Float, dy: Float, density: Float) = FloatMoveNative.torn(was, dx, dy, density)
    override fun give(along: Float, across: Float, limit: Float) = FloatMoveNative.give(along, across, limit)
    override fun under(finger: Float, extent: Float, size: Float, along: Float, inset: Float, mirrored: Boolean) =
        FloatMoveNative.under(finger, extent, size, along, inset, mirrored)
}

/** The rules the pane area moves a floating pane by. */
val LocalFloatMoveRules = staticCompositionLocalOf<FloatMoveRules> { NativeFloatMoveRules }

/** How near a place takes a dragged pane. */
internal val SnapReach = 12.dp

/** How long a place that was sent waits for the state to show it, as a split's ratio does ([WindowPanes]); then the server's place is back ([FloatMoves.outwait]). */
internal const val FloatMoveWaitMs = 1500L

/** A floating layer's own box, fractions of the pane area: where its panes are together. */
internal data class LayerBox(val x: Float, val y: Float, val w: Float, val h: Float)

/** The box of this pane's layer: [FloatingLayer.box], or the pane's own for a layer of one pane. */
internal val FloatingLayer.layerBox: LayerBox
    get() = box?.takeIf { it.size == 4 }?.let { LayerBox(it[0], it[1], it[2], it[3]) } ?: LayerBox(x, y, w, h)

/**
 * A place of a layer that is not the server's: [at], where its box starts. [from] is null while a finger holds it;
 * once sent it is the box the state had then, and the place holds while the state still has that box
 * ([FloatMoves.seen]) and its wait is not over ([FloatMoves.outwait]).
 */
internal class FloatPlace(val at: Offset, val from: LayerBox?)

/**
 * Where the floating layers of one tab are drawn while that is not where the state puts them (#567): one a finger
 * drags, or one sent and not yet back from the core, as a split's ratio is kept ([WindowPanes]). By layer id.
 */
@Stable
internal class FloatMoves {
    private val places = mutableStateMapOf<String, FloatPlace>()
    /** The places sent, in order, for [outwait] to time. */
    private val waits = Channel<Pair<String, FloatPlace>>(Channel.UNLIMITED)

    /** Where [layer]'s box starts now: its own place while it has one, else the [server]'s. Read while the panes are placed. */
    fun at(layer: String, server: LayerBox): Offset {
        val place = places[layer]
        return if (place != null && (place.from == null || place.from == server)) place.at else Offset(server.x, server.y)
    }

    /** A finger holds [layer] at [at]. */
    fun follow(layer: String, at: Offset) {
        places[layer] = FloatPlace(at, null)
    }

    /** [layer] was let go at [at] and that was sent: it stays there while the state has the [server] box, and no longer than its wait ([outwait]). */
    fun sent(layer: String, at: Offset, server: LayerBox): FloatPlace = FloatPlace(at, server).also {
        places[layer] = it
        waits.trySend(layer to it)
    }

    /**
     * Ends each sent place when its wait is over ([FloatMoveWaitMs]): no state showed the move, so the server refused it
     * or never had it, and the server's place is drawn again. It never returns, and times the places for as long as its
     * caller runs. That is the pane area ([WindowPanes]) and not the handle that sent the place: a handle goes when the
     * connection is down or the overview opens, and a wait that went with it would leave a place only this device has.
     */
    suspend fun outwait(): Nothing = coroutineScope {
        for ((layer, place) in waits) launch {
            delay(FloatMoveWaitMs)
            forget(layer, place)
        }
        awaitCancellation()
    }

    /**
     * The state draws [layers] now. A sent place whose layer is not at the box it left any more is over at once, before
     * its wait: the state answered it, or another client moved the layer, and when that box is the state's again later
     * it is not this place's. A place a finger holds stays.
     */
    fun seen(layers: List<FloatingLayer>) {
        if (places.isEmpty()) return
        for ((layer, place) in places.toMap()) {
            if (place.from != null && layers.none { it.layer == layer && it.layerBox == place.from }) places.remove(layer)
        }
    }

    /** [layer] is drawn at the server's place again; with [place], only if that is still its own. */
    fun forget(layer: String, place: FloatPlace? = null) {
        if (place == null || places[layer] === place) places.remove(layer)
    }
}

/** What a screen reader hears of where a floating pane is: the name of its place among the nine ([column], [row]); null between places. */
internal fun floatPlaceSaid(column: Int?, row: Int?): String? {
    if (column == null || row == null) return null
    val across = listOf("left", "", "right").getOrNull(column) ?: return null
    val down = listOf("Top", "", "Bottom").getOrNull(row) ?: return null
    return when {
        across.isEmpty() && down.isEmpty() -> "Middle"
        down.isEmpty() -> across.replaceFirstChar(Char::uppercase)
        across.isEmpty() -> down
        else -> "$down $across"
    }
}

/** What changes under a move while its handle stays: read as each event comes. */
private class MoveFrame(val server: LayerBox, val area: IntSize, val rtl: Boolean, val reach: Float, val haptics: Boolean)

/**
 * The move of the floating layer [layer] by a pane's handle (#567), its box [server] in the state, in a pane area of
 * [area] px. A drag follows the finger by the rules, feels each place it comes onto ([Feel.Step], a stop passed, as a
 * slider's), and on release sends the place it is at. A step (a screen reader's action) sends the next place that
 * way, the other axis on its nearest place, so that the pane is on one of the nine. A second finger anywhere in the
 * tab ([fingers]) ends a drag with nothing sent.
 */
@Composable
internal fun rememberFloatMove(
    conn: HostConnection, moves: FloatMoves, layer: String, server: LayerBox, area: IntSize, fingers: IntState, haptics: Boolean,
): PaneHandleMove {
    val rules = LocalFloatMoveRules.current
    val view = LocalView.current
    val reach = with(LocalDensity.current) { SnapReach.toPx() }
    val frame by rememberUpdatedState(MoveFrame(server, area, LocalLayoutDirection.current == LayoutDirection.Rtl, reach, haptics))
    return remember(conn, moves, layer, rules, view, fingers) {
        var origin = Offset.Zero
        var column: Int? = null
        var row: Int? = null
        fun places(at: Offset, f: MoveFrame) = rules.place(at.x, f.server.w, f.rtl) to rules.place(at.y, f.server.h, false)
        // The place goes to the core, and stays drawn until the state has it or its wait is over (the server refused it).
        // The wait is the pane area's ([FloatMoves.outwait]): it goes on when this handle is gone.
        fun send(at: Offset, f: MoveFrame) {
            moves.sent(layer, at, f.server)
            conn.op("moveLayer", "layer" to layer, "x" to at.x, "y" to at.y)
        }
        PaneHandleMove(
            onBegin = {
                val f = frame
                origin = moves.at(layer, f.server)
                places(origin, f).let { (c, r) -> column = c; row = r }
            },
            onDrag = { travel ->
                val f = frame
                val at = Offset(
                    rules.drag(origin.x, f.server.w, travel.x, f.area.width.toFloat(), f.reach, f.rtl),
                    rules.drag(origin.y, f.server.h, travel.y, f.area.height.toFloat(), f.reach, false),
                )
                moves.follow(layer, at)
                val (c, r) = places(at, f)
                if (f.haptics && ((c != null && c != column) || (r != null && r != row))) view.feel(Feel.Step)
                column = c
                row = r
            },
            onEnd = { dropped ->
                val f = frame
                val at = moves.at(layer, f.server)
                if (dropped && at != Offset(f.server.x, f.server.y)) send(at, f) else moves.forget(layer)
            },
            onStep = { step ->
                val f = frame
                val from = moves.at(layer, f.server)
                val far = step == PaneStep.Right || step == PaneStep.Down
                val to = if (step == PaneStep.Left || step == PaneStep.Right) {
                    Offset(rules.step(from.x, f.server.w, far, f.rtl), rules.settle(from.y, f.server.h))
                } else {
                    Offset(rules.settle(from.x, f.server.w), rules.step(from.y, f.server.h, far, false))
                }
                // The same place among the nine is no move: the pane is at that end already.
                if (places(to, f) == places(from, f)) false else {
                    send(to, f)
                    true
                }
            },
            place = {
                val f = frame
                places(moves.at(layer, f.server), f).let { (c, r) -> floatPlaceSaid(c, r) }
            },
            fingers = fingers,
        )
    }
}
