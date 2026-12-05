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
import androidx.compose.ui.geometry.Size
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
import kotlin.math.abs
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
 * Two fractions of the pane area no farther apart than this are one, as the core's rules have it (`near`,
 * `native/src/rex/FloatMove.zig`). The core tidies and fits what the app sends, so the state gives a place or a size
 * back a little off the one that was sent.
 */
internal const val FloatNear = 1e-4f

private fun near(a: Float, b: Float) = abs(a - b) <= FloatNear

/**
 * A place or a size of a layer that is not the state's: [value]. [held]: a finger holds it. Once sent it stays while the
 * state shows one of [before]: what the state had when the first of the layer's values still on their way was sent,
 * and each one sent since, in order. The state passes them one by one as the server answers.
 */
internal class FloatKept<T>(val value: T, val held: Boolean, val before: List<T>)

/**
 * One part of the box of each floating layer of a tab, its place ([FloatMoves], #567) or its size ([FloatSizes], #571),
 * while that is not what the state says: one a finger holds, or one sent and not yet back from the core, as a split's
 * ratio is kept ([WindowPanes]). By layer id. [part] reads the part off a box, and that part alone is compared: a place
 * does not wait on a size nor a size on a place, so a move and a resize let go one after the other each stay until the
 * state has its own (#571). [same]: the state's part is the one that was sent ([FloatNear]).
 */
@Stable
internal abstract class FloatKeeps<T>(private val part: (LayerBox) -> T, private val same: (T, T) -> Boolean) {
    private val kept = mutableStateMapOf<String, FloatKept<T>>()
    /** The values sent, in order, for [outwait] to time. */
    private val waits = Channel<Pair<String, FloatKept<T>>>(Channel.UNLIMITED)

    /** The part [layer]'s box is drawn with now: its own while it has one, else the [server]'s. Read while the panes are laid out. */
    protected fun drawn(layer: String, server: LayerBox): T {
        val own = kept[layer] ?: return part(server)
        val state = part(server)
        return if (own.held || own.before.any { same(it, state) }) own.value else state
    }

    /** What the state may show before it shows what [layer] has now: the values of [own] and before it that were sent. */
    private fun sentUpTo(own: FloatKept<T>?): List<T> = when {
        own == null -> emptyList()
        own.held -> own.before
        else -> own.before + own.value
    }

    /** A finger holds [layer] at [value]. What was sent before and is still on its way stays so ([awaited]). */
    fun follow(layer: String, value: T) {
        kept[layer] = FloatKept(value, held = true, before = sentUpTo(kept[layer]))
    }

    /**
     * [layer] was let go at [value] and that was sent: it stays while the state has the [server] box's part, or one sent
     * before it that the state has not passed yet, and no longer than its wait ([outwait]). An earlier value's answer
     * therefore does not end a later one's wait.
     */
    fun sent(layer: String, value: T, server: LayerBox): FloatKept<T> {
        val state = part(server)
        val before = sentUpTo(kept[layer])
        val at = before.indexOfLast { same(it, state) }
        return FloatKept(value, held = false, before = if (at >= 0) before.drop(at) else listOf(state)).also {
            kept[layer] = it
            waits.trySend(layer to it)
        }
    }

    /**
     * Whether a value of [layer] that was sent is still on its way: the state, which has the [server] box, shows neither
     * it nor anything after it. Letting go then is a request whatever the value: the same as the state's is a way back
     * from what the server is about to have.
     */
    fun awaited(layer: String, server: LayerBox): Boolean {
        val before = sentUpTo(kept[layer])
        val state = part(server)
        val at = before.indexOfLast { same(it, state) }
        return at >= 0 && at < before.lastIndex
    }

    /**
     * Ends each sent value when its wait is over ([FloatMoveWaitMs]): no state showed it, so the server refused it or
     * never had it, and the server's is drawn again. It never returns, and times the values for as long as its caller
     * runs. That is the pane area ([WindowPanes]) and not the handle or the grip that sent the value: those go when the
     * connection is down or the overview opens, and a wait that went with them would leave a box only this device has.
     */
    suspend fun outwait(): Nothing = coroutineScope {
        for ((layer, own) in waits) launch {
            delay(FloatMoveWaitMs)
            forget(layer, own)
        }
        awaitCancellation()
    }

    /**
     * The state draws [layers] now. A sent value whose layer shows none of what it waits through any more is over at
     * once, before its wait: the state answered it, or another client changed the layer, and when that part is the
     * state's again later it is not this value's. A value a finger holds stays.
     */
    fun seen(layers: List<FloatingLayer>) {
        if (kept.isEmpty()) return
        for ((layer, own) in kept.toMap()) {
            if (!own.held && layers.none { it.layer == layer && part(it.layerBox).let { state -> own.before.any { b -> same(b, state) } } }) kept.remove(layer)
        }
    }

    /** [layer] is drawn as the server has it again; with [own], only if that is still its own. */
    fun forget(layer: String, own: FloatKept<T>? = null) {
        if (own == null || kept[layer] === own) kept.remove(layer)
    }
}

/** Where the floating layers of one tab are drawn while that is not where the state puts them (#567): [FloatKeeps] of a box's place. */
@Stable
internal class FloatMoves : FloatKeeps<Offset>({ Offset(it.x, it.y) }, { a, b -> near(a.x, b.x) && near(a.y, b.y) }) {
    /** Where [layer]'s box starts now: its own place while it has one, else the [server]'s. Read while the panes are placed. */
    fun at(layer: String, server: LayerBox): Offset = drawn(layer, server)
}

/** How large the floating layers of one tab are drawn while that is not what the state says (#571): [FloatKeeps] of a box's size. */
@Stable
internal class FloatSizes : FloatKeeps<Size>({ Size(it.w, it.h) }, { a, b -> near(a.width, b.width) && near(a.height, b.height) }) {
    /** How large [layer]'s box is now: its own size while it has one, else the [server]'s. Read while the panes are measured. */
    fun of(layer: String, server: LayerBox): Size = drawn(layer, server)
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
 * tab ([fingers]) ends a drag with nothing sent. The box moved is as large as it is drawn ([sizes], #571): a resize
 * that is on its way has changed how far the box may go and where its places are. Without [sizes] it is the state's size.
 */
@Composable
internal fun rememberFloatMove(
    conn: HostConnection, moves: FloatMoves, layer: String, server: LayerBox, area: IntSize, fingers: IntState, haptics: Boolean, sizes: FloatSizes? = null,
): PaneHandleMove {
    val rules = LocalFloatMoveRules.current
    val view = LocalView.current
    val reach = with(LocalDensity.current) { SnapReach.toPx() }
    val frame by rememberUpdatedState(MoveFrame(server, area, LocalLayoutDirection.current == LayoutDirection.Rtl, reach, haptics))
    return remember(conn, moves, sizes, layer, rules, view, fingers) {
        var origin = Offset.Zero
        var column: Int? = null
        var row: Int? = null
        fun size(f: MoveFrame) = sizes?.of(layer, f.server) ?: Size(f.server.w, f.server.h)
        fun places(at: Offset, f: MoveFrame) = size(f).let { rules.place(at.x, it.width, f.rtl) to rules.place(at.y, it.height, false) }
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
                val size = size(f)
                val at = Offset(
                    rules.drag(origin.x, size.width, travel.x, f.area.width.toFloat(), f.reach, f.rtl),
                    rules.drag(origin.y, size.height, travel.y, f.area.height.toFloat(), f.reach, false),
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
                // Where the state has the layer is no move, unless another place is on its way to the server: then it is the way back.
                if (dropped && (at != Offset(f.server.x, f.server.y) || moves.awaited(layer, f.server))) send(at, f) else moves.forget(layer)
            },
            onStep = { step ->
                val f = frame
                val from = moves.at(layer, f.server)
                val size = size(f)
                val far = step == PaneStep.Right || step == PaneStep.Down
                val to = if (step == PaneStep.Left || step == PaneStep.Right) {
                    Offset(rules.step(from.x, size.width, far, f.rtl), rules.settle(from.y, size.height))
                } else {
                    Offset(rules.settle(from.x, size.width), rules.step(from.y, size.height, far, false))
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
