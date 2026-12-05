package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.feel
import kotlin.math.roundToInt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/*
 * Tearing a tiled pane off its layout by its handle (#573), into the move of a floating pane (FloatMove.kt). The
 * handle reports the finger ([PaneHandleTear]); the rules say when the pane is off and where its box is then
 * ([FloatMoveRules], the core's); [FloatTears] keeps the pane's place while the state still has it tiled;
 * [WindowPanes] draws it. Before the threshold the pane only gives a little, and a finger that lifts there has done
 * nothing. Past it a picture of the pane is drawn at the usual floating size under the finger, over the tiled layout,
 * which stays as it is: no terminal is resized for a gesture that may yet be cut short. On release the place goes to
 * the core (`float` with x and y), which asks the server once: the layout is the session's, so every client shows it.
 */

/**
 * Whether a pane's handle offers the tear-off: where the pane's menu offers `Float` ([paneMenu]: a pane that is not
 * [floating], while the connection takes commands, which is when the panes draw their [controls]), on a pane of the
 * workspace (no [preview]) whose tab is not [zoomed].
 */
internal fun offersTearOff(floating: Boolean, zoomed: Boolean, preview: Boolean, controls: Boolean): Boolean =
    !floating && !zoomed && !preview && controls

/**
 * A tiled pane a finger pulls by its handle, or one let go off its layout whose request is on the way. Before it is
 * [off] it is drawn [give] px from its tiled place. Off, its picture ([still], a copy of its terminal as it was when
 * the pull began; none where the copy failed) is drawn in a box [size] of the pane area each way that starts at [at],
 * fractions of the area.
 */
@Stable
internal class FloatTear {
    var give by mutableStateOf(Offset.Zero)
    var off by mutableStateOf(false)
        private set
    var at by mutableStateOf(Offset.Zero)
        private set
    var size = 0f
        private set
    var still by mutableStateOf<ImageBitmap?>(null)

    /** The pane is off its layout, its box [size] long each way starting at [at]. */
    fun float(at: Offset, size: Float) {
        give = Offset.Zero
        this.size = size
        this.at = at
        off = true
    }
}

/**
 * The tiled panes of one tab that are pulled or torn off their layout (#573), by block: one a finger holds, or one let
 * go whose `float` is not yet in the state, as a floating layer's place is kept ([FloatMoves]). [area] is where the
 * tab's panes are laid out, for a finger's place in it.
 */
@Stable
internal class FloatTears {
    private val tears = mutableStateMapOf<String, FloatTear>()
    /** The tears sent, in order, for [outwait] to time. */
    private val waits = Channel<Pair<String, FloatTear>>(Channel.UNLIMITED)
    var area: LayoutCoordinates? = null

    /** The pull or tear of [block], if it has one. */
    fun of(block: String): FloatTear? = tears[block]

    /** Whether [block] is off its layout: held there by a finger, or let go with its `float` on the way. */
    fun isOff(block: String?): Boolean = block != null && tears[block]?.off == true

    /** The panes that are off their layout, each drawn over the tab ([TornPanes]). */
    fun off(): List<Pair<String, FloatTear>> = tears.entries.filter { it.value.off }.map { it.key to it.value }

    /** A finger pulls [block] by its handle. */
    fun begin(block: String): FloatTear = FloatTear().also { tears[block] = it }

    /** [block] was let go off its layout and its `float` was sent: [tear] stays drawn while the state has the pane tiled, and no longer than its wait ([outwait]). */
    fun sent(block: String, tear: FloatTear) {
        waits.trySend(block to tear)
    }

    /**
     * Ends each sent tear when its wait is over ([FloatMoveWaitMs], a move's): no state showed the pane floating, so the
     * server refused it or never had it, and the pane is drawn at its tiled place again. It never returns, and times
     * the tears for as long as its caller runs. That is the pane area ([WindowPanes]) and not the handle that sent the
     * tear, as for a place ([FloatMoves.outwait]): the handle goes when the connection is down or the overview opens.
     */
    suspend fun outwait(): Nothing = coroutineScope {
        for ((block, tear) in waits) launch {
            delay(FloatMoveWaitMs)
            forget(block, tear)
        }
        awaitCancellation()
    }

    /**
     * The state lays [tiled] out now. A tear whose pane is not among them is over at once, before its wait: the state
     * answered it (the pane floats, and is drawn where the state has it), or the pane went another way.
     */
    fun seen(tiled: Collection<String>) {
        if (tears.isEmpty()) return
        for (block in tears.keys.toList()) if (block !in tiled) tears.remove(block)
    }

    /** [block] is drawn at its tiled place again; with [tear], only if that is still its own. */
    fun forget(block: String, tear: FloatTear? = null) {
        if (tear == null || tears[block] === tear) tears.remove(block)
    }

    /** [root], a point in root coordinates, in px of the pane area. */
    fun inArea(root: Offset): Offset = area?.takeIf { it.isAttached }?.let { it.localPositionOf(it.findRootCoordinates(), root) } ?: root

    /** How large the pane area is now, in px. */
    fun areaSize(): IntSize = area?.takeIf { it.isAttached }?.size ?: IntSize.Zero
}

private fun LayoutCoordinates.findRootCoordinates(): LayoutCoordinates {
    var root = this
    while (true) root = root.parentLayoutCoordinates ?: return root
}

/** A tiled pane's tear-off, as its card takes it ([rememberFloatTear]): what its handle does, and where its pull is kept. */
internal class PaneTear(val tears: FloatTears, val handle: PaneHandleTear)

/** What changes under a pull while its handle stays: read as each event comes. [slop] is the touch slop, in px. */
private class TearFrame(val rtl: Boolean, val reach: Float, val slop: Float, val gap: Float, val density: Float, val haptics: Boolean)

/**
 * The tear-off of the tiled pane [block] by its handle (#573), its tab's panes [gap] apart. A pull gives a little with
 * the finger until the rules say the pane is off ([FloatMoveRules.torn]): that is felt once ([Feel.ThresholdOn], a
 * threshold crossed, as a lifted row's), and from there the drag is a floating pane's move ([rememberFloatMove]): the
 * same rules put the box, of the usual floating size, with the held point of its handle under the finger, it feels each
 * place it comes onto ([Feel.Step]), and on release its place is sent. The axes the finger has gone along are those of
 * the whole pull ([DragAxes], #592): its travel is from where it went down, so an axis it went along before the pane
 * came off is gone when it does, and the box is under the finger there from its first frame. A finger that lifts
 * before the pane is off sends nothing. A second finger anywhere in the tab ([fingers]) ends the pull with nothing
 * sent, and a pane that was off goes back ([Feel.ThresholdOff], as a lifted row put back); one that left the layout
 * meanwhile, floated or closed by another client, goes back nowhere and is not felt. The tear sent stays drawn until
 * the state has the pane floating, or for [FloatMoveWaitMs] when the server refused it ([FloatTears]).
 */
@Composable
internal fun rememberFloatTear(conn: HostConnection, tears: FloatTears, block: String, gap: Dp, fingers: IntState, haptics: Boolean): PaneTear {
    val rules = LocalFloatMoveRules.current
    val view = LocalView.current
    val density = LocalDensity.current
    val slop = LocalViewConfiguration.current.touchSlop
    val frame by rememberUpdatedState(with(density) {
        TearFrame(LocalLayoutDirection.current == LayoutDirection.Rtl, SnapReach.toPx(), slop, gap.toPx(), density.density, haptics)
    })
    return remember(conn, tears, block, rules, view, fingers) {
        var tear: FloatTear? = null
        // Where the finger went down, in px of the pane area, and where that is on the pane, from the middle of its top edge.
        var down = Offset.Zero
        var held = Offset.Zero
        var column: Int? = null
        var row: Int? = null
        val axes = DragAxes()
        PaneTear(tears, PaneHandleTear(
            onBegin = { root, hold ->
                down = tears.inArea(root)
                held = hold
                column = null
                row = null
                axes.begin()
                tear = tears.begin(block)
            },
            onDrag = drag@{ travel ->
                val t = tear ?: return@drag
                val f = frame
                val was = t.off
                // From the first step of the pull, before the pane is off: the travel is the whole pull's.
                axes.at(rules, travel, f.slop)
                if (!rules.torn(was, travel.x, travel.y, f.density)) {
                    t.give = Offset(rules.give(travel.x, travel.y, f.gap), rules.give(travel.y, travel.x, f.gap))
                    return@drag
                }
                // Off: a floating pane's move from here, its box held by its handle, which is at the middle of its top edge.
                val area = tears.areaSize()
                val size = rules.floated()
                val width = area.width.toFloat()
                val height = area.height.toFloat()
                val at = Offset(
                    rules.drag(rules.under(down.x, width, size, 0.5f, held.x, f.rtl), size, travel.x, width, f.reach, axes.across, f.rtl),
                    rules.drag(rules.under(down.y, height, size, 0f, held.y, false), size, travel.y, height, f.reach, axes.down, false),
                )
                val c = rules.place(at.x, size, f.rtl)
                val r = rules.place(at.y, size, false)
                if (f.haptics) {
                    if (!was) view.feel(Feel.ThresholdOn)
                    else if ((c != null && c != column) || (r != null && r != row)) view.feel(Feel.Step)
                }
                column = c
                row = r
                t.float(at, size)
            },
            onEnd = { dropped ->
                val t = tear
                tear = null
                if (t != null && t.off && dropped) {
                    // One request, with the place. The picture stays until the state has the pane floating or the wait is over,
                    // and the wait is the pane area's ([FloatTears.outwait]): it goes on when this handle is gone.
                    tears.sent(block, t)
                    conn.op("float", "block" to block, "x" to t.at.x, "y" to t.at.y)
                } else {
                    // Cut short, the pane goes back, and that is felt only where it has a place to go back to: a pane the
                    // state lays out no longer (another client floated or closed it) has no tear by now ([FloatTears.seen]).
                    if (t != null && t.off && tears.of(block) === t && frame.haptics) view.feel(Feel.ThresholdOff)
                    tears.forget(block, t)
                }
            },
            fingers = fingers,
        ))
    }
}

/**
 * A tiled pane's card drawn where its pull has it: [FloatTear.give] from its place while it has not come off. Read
 * while the card is placed, so a pull composes nothing again, and the card's size stays: its terminal is not resized.
 */
internal fun Modifier.tornGive(tears: FloatTears, block: String): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val give = tears.of(block)?.give ?: Offset.Zero
        placeable.place(give.x.roundToInt(), give.y.roundToInt())
    }
}

/**
 * What a tiled pane's card does for its tear-off, over all of it, the terminal [view] and the handle: it copies the
 * terminal as a pull begins, for the picture drawn once the pane is off ([TornPanes]), and while the pane is off it
 * dims its tiled place with the scrim that lies under a floating pane (#566). The place stays the pane's, and the panes
 * beside it stay as they are. Dimmed, it takes the touches that begin on it: the finger that holds the pane went down
 * before and keeps its handle, and until the state answers the tear sent no second one, no menu and no key starts here.
 * (All but the band of a divider that does not name the pane, a nested split's outer one, where that lies over the place.)
 */
@Composable
internal fun BoxScope.TornFrom(tears: FloatTears, block: String, view: PaneSurfaceView?) {
    LaunchedEffect(tears, block, view) {
        val v = view ?: return@LaunchedEffect
        // A copy that fails (no frame yet, the surface went) leaves the picture empty: the pane's frame alone.
        snapshotFlow { tears.of(block) }.collectLatest { tear -> if (tear != null && tear.still == null) tear.still = v.still(1f)?.asImageBitmap() }
    }
    if (tears.of(block)?.off == true) Box(Modifier.matchParentSize().background(VeloTheme.colors.scrim).testTag("torn-from").pointerInput(Unit) {})
}

/** A torn-off pane's box in the pane area: [FloatTear.size] of it each way, starting at [FloatTear.at], kept on the area to the px as a floating pane's is ([floatBox]). */
private fun Modifier.tornBox(tear: FloatTear): Modifier = layout { measurable, constraints ->
    val width = (tear.size * constraints.maxWidth).roundToInt().coerceAtLeast(0)
    val height = (tear.size * constraints.maxHeight).roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) {
        // Read while placing: a drag composes and measures nothing again.
        val at = tear.at
        placeable.placeRelative(
            (at.x * constraints.maxWidth).roundToInt().coerceIn(0, (constraints.maxWidth - width).coerceAtLeast(0)),
            (at.y * constraints.maxHeight).roundToInt().coerceIn(0, (constraints.maxHeight - height).coerceAtLeast(0)),
        )
    }
}

/**
 * The panes torn off their layout ([FloatTears.off]), each drawn over everything else of the tab as the floating pane
 * it is becoming: a pane's card of the usual floating size where the finger has it, with the terminal's picture at its
 * own scale from the top corner (the text keeps its size, and what does not fit is cut, as the floating pane will cut
 * it), and the handle's pill where the finger holds it. It takes the touches on it, so that none falls through to the
 * panes under it, and it is nothing a screen reader finds: the pane is still its tiled one until the state says so.
 * It has no handle and no grip of its own: the floating layer has no name before the state has it, so nothing moves
 * or resizes the pane between the tear sent and its answer.
 */
@Composable
internal fun TornPanes(tears: FloatTears, focused: String?, radius: Dp, focusMark: () -> Float) {
    for ((block, tear) in tears.off()) key(block) {
        Box(Modifier.tornBox(tear).testTag("torn-pane").paneFrame(block == focused, radius, focusMark).pointerInput(Unit) {}) {
            Spacer(Modifier.matchParentSize().drawBehind { tear.still?.let { drawImage(it) } })
            HandleMark()
        }
    }
}
