package io.github.yhzion.velo.ui

import androidx.compose.ui.unit.offset
import androidx.compose.ui.layout.layout
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.KeyCapColors
import io.github.yhzion.velo.ui.theme.KeyCapShape
import io.github.yhzion.velo.ui.theme.KeyStrip
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.keyCapBody
import io.github.yhzion.velo.ui.theme.keyLegendPadding
import io.github.yhzion.velo.ui.theme.keyLegendShift
import io.github.yhzion.velo.ui.theme.of
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.textAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

// The key bar's editor in Settings › Keyboard (#382; key bar canvas, boards SetClosedKeyboard, SetClosedKeyboardOneDrag
// and SetClosedKeyboardTwoRemove): the preview is the bar, and a long press lifts one of its keys, or one of the list
// under it, to drag it where it should go. The gesture and the drawing are here; every place and every edit is the
// core's ([KeyLayoutRules], `native/src/input/KeyLayout.zig`).

/** The key bar's two layouts, as Settings › Keyboard names them in its Layout switch. */
internal enum class KeyBarLayout(val label: String, val id: String) {
    OneRow("One row", "one-row"),
    TwoRows("Two rows", "two-rows"),
}

/** What the Layout row says under its switch: the layout the bar has in this window, which the dot marks. */
internal fun usedLayoutNote(used: KeyBarLayout): String = if (used == KeyBarLayout.TwoRows) "This screen uses two rows." else "This screen uses one row."

/** The line under the one-row preview. */
internal const val OneRowHint = "Long-press a key to move it. Drag it off the bar to remove it."

/** What the list of keys turns into while a key of the bar is held off the bar. */
internal const val RemoveZoneLabel = "Drop to remove"

/** A screen reader's actions on a key of the one-row preview. */
internal const val MoveEarlierAction = "Move earlier"
internal const val MoveLaterAction = "Move later"
internal const val RemoveKeyAction = "Remove"

/** What a screen reader hears after its action moved [key] to [place] of [count] on the one row: "Tab, position 2 of 12". */
internal fun keyMovedNote(key: String, place: Int, count: Int): String = "${spokenKeyName(key)}, position $place of $count"

/** One move a screen reader's action made, for its note: each has its own [id], so that a new node says it. */
internal data class KeyMoved(val id: Long, val words: String, val key: String)

/** Where a lifted key was: on the bar's preview, in [Bar.cell] (the one row is row 0), or in the list under it. */
internal sealed interface KeyOrigin {
    data class Bar(val cell: GridCell) : KeyOrigin
    data object List : KeyOrigin
}

/** A key of the bar under a long press: its [cell], and its cap's [bounds] in px of the bar. */
internal class BarKey(val key: String, val cell: GridCell, val bounds: Rect)

/**
 * What the layout being edited answers a [KeyDrag]: the one row here ([OneRowBoard]), the two-row grid in #383. Points
 * are px of the bar, 0 at its left and top edges, as the core's `Geometry` has them.
 */
internal interface KeyBoard {
    /** The key of the bar a long press at [at] lifts; null where there is none. */
    fun keyAt(at: Offset): BarKey?
    /** Where [lift] would drop with its cap's middle at [at]. */
    fun target(lift: KeyDrag.Lift, at: Offset): BarDrop
    /** How far the bar scrolls this frame with [lift]'s middle at [at]: below 0 toward its start, 0 for no scroll. */
    fun scrollStep(lift: KeyDrag.Lift, at: Offset): Float
    /** Scrolls the bar by [px]; gives how far it went. */
    suspend fun scrollBy(px: Float): Float
    /** The finger let go of [lift]: saves what its drop changes, and gives what the finger is told. */
    fun drop(lift: KeyDrag.Lift): Feel
}

/**
 * The long-press drag of a key in the Keyboard settings, for either layout: a long press on a key of the bar's preview
 * or of the list lifts it ([Feel.Lift]); it follows the finger, and each change of where it would drop ([Lift.target])
 * and each time it comes over or leaves the remove zone, is a [Feel.Step]. Letting go drops it there ([KeyBoard.drop]); a second finger, Back or a touch the window loses puts
 * it back and saves nothing. This keeps the gesture's state and where things lie; the [KeyBoard] decides every place.
 */
@Stable
internal class KeyDrag {
    /** The key lifted now, from the long press until the drop: its cap was [size] px, held [grab] px from its middle. */
    class Lift internal constructor(val key: String, val origin: KeyOrigin, val size: Size, internal val grab: Offset, finger: Offset) {
        /** Where the finger is, px of the editor. */
        var finger by mutableStateOf(finger)
            internal set
        /** Where the lifted cap's middle is, px of the editor. */
        val middle: Offset get() = finger - grab
        /** Where it would drop now. */
        var target by mutableStateOf<BarDrop>(BarDrop.Off)
            internal set
        /** Whether it is held over the list's place, which is the remove zone while a key of the bar is off the bar. */
        var overZone by mutableStateOf(false)
            internal set
    }

    var lift by mutableStateOf<Lift?>(null)
        private set

    /** The editor (the preview, its hint and the list), the bar and the list's place inside it, and the list's keys, as they were last placed. */
    internal var editor: LayoutCoordinates? = null
    internal var bar: LayoutCoordinates? = null
    internal var zone: LayoutCoordinates? = null
    private val listed = HashMap<String, LayoutCoordinates>()

    private var board: KeyBoard? = null
    private var feel: (Feel) -> Unit = {}

    /** What the drag asks and tells: the caller updates these as it composes. */
    fun bind(board: KeyBoard, feel: (Feel) -> Unit) {
        this.board = board
        this.feel = feel
    }

    /** A key of the list a long press may lift, where it is placed. */
    fun offer(key: String, at: LayoutCoordinates) {
        listed[key] = at
    }

    fun withdraw(key: String) {
        listed.remove(key)
    }

    /** [at] px of the editor in px of the bar; null while either is not laid out. */
    private fun onBar(at: Offset): Offset? {
        val editor = editor?.takeIf { it.isAttached } ?: return null
        val bar = bar?.takeIf { it.isAttached } ?: return null
        return bar.localPositionOf(editor, at)
    }

    /** A long press at [at] px of the editor: lifts the key of the bar there, else the key of the list there. False for none. */
    fun pickUp(at: Offset): Boolean {
        if (lift != null) return false
        val board = board ?: return false
        val editor = editor?.takeIf { it.isAttached } ?: return false
        val picked = onBar(at)?.let(board::keyAt)?.let { hit ->
            Lift(hit.key, KeyOrigin.Bar(hit.cell), hit.bounds.size, at - editor.localPositionOf(bar!!, hit.bounds.center), at)
        } ?: listed.firstNotNullOfOrNull { (key, cap) ->
            if (!cap.isAttached) return@firstNotNullOfOrNull null
            val size = cap.size.toSize()
            val inside = cap.localPositionOf(editor, at)
            if (!Rect(Offset.Zero, size).contains(inside)) null
            else Lift(key, KeyOrigin.List, size, at - editor.localPositionOf(cap, Offset(size.width / 2, size.height / 2)), at)
        } ?: return false
        picked.target = targetOf(picked)
        picked.overZone = overZone(picked)
        lift = picked
        feel(Feel.Lift)
        return true
    }

    /** The finger that holds the lifted key is at [at] px of the editor. */
    fun moveTo(at: Offset) {
        val l = lift ?: return
        l.finger = at
        follow(l)
    }

    /** The finger let go: the key drops where it is held. */
    fun drop() {
        val l = lift ?: return
        lift = null
        feel(board?.drop(l) ?: Feel.ThresholdOff)
    }

    /** A second finger, Back, a lost touch or a bar changed under the finger: the key goes back and nothing is saved. */
    fun cancel() {
        lift ?: return
        lift = null
        feel(Feel.ThresholdOff)
    }

    /** While [l] is lifted: the bar scrolls each frame the key is held near an edge it has more keys beyond; elsewhere this waits for the finger. */
    suspend fun hold(l: Lift) {
        while (lift === l) {
            val at = l.finger
            val step = onBar(l.middle)?.let { board?.scrollStep(l, it) } ?: 0f
            if (step != 0f) {
                withFrameNanos { }
                if (lift !== l) return
                if (board?.scrollBy(step) != 0f) {
                    follow(l)
                    continue
                }
            }
            // Nothing to scroll, or the bar is at its end: the finger has to move first.
            snapshotFlow { l.finger to (lift === l) }.first { (finger, held) -> finger != at || !held }
        }
    }

    private fun targetOf(l: Lift): BarDrop = onBar(l.middle)?.let { board?.target(l, it) } ?: BarDrop.Off

    /** Whether [l]'s middle is over the list's place. */
    private fun overZone(l: Lift): Boolean {
        val editor = editor?.takeIf { it.isAttached } ?: return false
        val zone = zone?.takeIf { it.isAttached } ?: return false
        return Rect(Offset.Zero, zone.size.toSize()).contains(zone.localPositionOf(editor, l.middle))
    }

    private fun follow(l: Lift) {
        val target = targetOf(l)
        val overZone = overZone(l)
        if (target == l.target && overZone == l.overZone) return
        l.target = target
        l.overZone = overZone
        feel(Feel.Step)
    }
}

/**
 * The editor's part of a [KeyDrag]: a long press lifts the key under the finger ([KeyDrag.pickUp]), and from then on
 * the finger's moves are the drag's alone, taken before the page or the bar scrolls or a key of the list sees them,
 * until it lets go. Before the long press the touch is anyone's: a move scrolls, a tap on a key of the list ticks it.
 */
internal fun Modifier.keyDrag(drag: KeyDrag): Modifier = pointerInput(drag) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!drag.pickUp(pressed.position)) return@awaitEachGesture
        pressed.consume()
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                // The finger that holds the key is the one the long press ended on: the first, unless it left while a second one stayed.
                val change = event.changes.firstOrNull { it.id == pressed.id }
                // The window lost the touch (a cancel): Compose lifts every finger with the change already consumed.
                // Only a finger let go that no one took is a drop.
                val lost = change == null || (!change.pressed && change.isConsumed)
                event.changes.forEach { it.consume() }
                if (lost || event.changes.count { it.pressed } > 1) return@awaitEachGesture drag.cancel()
                if (!change.pressed) return@awaitEachGesture drag.drop()
                drag.moveTo(change.position)
            }
        } catch (e: CancellationException) {
            drag.cancel()
            throw e
        }
    }
}

/** What the one-row preview shows: [keys] in order, and the key whose place is drawn as the slot the lifted key lands in. */
internal class RowShown(val keys: List<String>, val slot: String?)

/**
 * The one row under a [KeyDrag] (#382): the saved row ([keys]), how its preview lies ([measured]), and the core's
 * answer for each place and each drop. What the preview shows while a key is lifted ([shown]) is the row a drop there
 * would save, so the hand sees the bar it is making.
 */
@Stable
internal class OneRowBoard(val scroll: ScrollState) : KeyBoard {
    var rules: KeyLayoutRules = NativeKeyLayoutRules
    var reorder: ReorderRules = NativeReorderRules
    var keys: List<String> = emptyList()
    var save: (List<String>) -> Unit = {}

    // How the preview last laid out the row a drop on the bar would leave: plain memory the gestures read.
    private var cellWidth = 0f
    private var cellHeight = 0f
    private var gap = 0f
    private var viewport = 0f
    /** The band at each end of the bar where a held key scrolls it, and the most it scrolls in a frame, px. */
    var edge = 0f
    var step = 0f

    /** The preview's cells: [cellWidth] × [cellHeight] px, [gap] apart and from the bar's edges, in a bar [viewport] wide. */
    fun measured(cellWidth: Float, cellHeight: Float, gap: Float, viewport: Float) {
        this.cellWidth = cellWidth
        this.cellHeight = cellHeight
        this.gap = gap
        this.viewport = viewport
    }

    private fun geometry(extra: Boolean) = BarGeometry(cellWidth, cellHeight, gap, gap, keys.size, 1, scroll.value.toFloat(), viewport, extra)

    /** Whether a drop of [lift] on the bar adds a key: one from the list that is not on the bar, which may also go past the last. */
    fun adds(lift: KeyDrag.Lift): Boolean = lift.origin is KeyOrigin.List && lift.key !in keys

    override fun keyAt(at: Offset): BarKey? {
        val cell = (rules.dropTarget(geometry(extra = false), at.x, at.y) as? BarDrop.OnCell)?.cell ?: return null
        val key = keys.getOrNull(cell.column) ?: return null
        val left = gap + cell.column * (cellWidth + gap) - scroll.value
        return BarKey(key, cell, Rect(left, gap, left + cellWidth, gap + cellHeight))
    }

    override fun target(lift: KeyDrag.Lift, at: Offset): BarDrop = rules.dropTarget(geometry(extra = adds(lift)), at.x, at.y)

    /** The row a drop of [lift] where it is held would save; null when it changes nothing. */
    fun edit(lift: KeyDrag.Lift): List<String>? {
        val at = when (val target = lift.target) {
            BarDrop.Off -> null
            is BarDrop.OnCell -> target.cell.column
            is BarDrop.Extra -> keys.size
        }
        return when (val origin = lift.origin) {
            // Off the bar a key of the bar is removed only over the remove zone; let go anywhere else, it stays.
            is KeyOrigin.Bar -> when {
                at != null -> rules.rowMove(keys, origin.cell.column, at)
                lift.overZone -> rules.rowRemove(keys, lift.key)
                else -> null
            }
            KeyOrigin.List -> if (at == null) null else rules.rowInsert(keys, lift.key, at)
        }
    }

    /** The row as the preview shows it while [lift] is held, null for none: the saved row, or the one its drop would save. */
    fun shown(lift: KeyDrag.Lift?): RowShown {
        lift ?: return RowShown(keys, null)
        val row = edit(lift) ?: keys
        // Its place is the slot where a drop puts it: on the bar, or back where it was for a key of the bar held off the bar.
        return RowShown(row, lift.key.takeIf { it in row && (lift.target != BarDrop.Off || lift.origin is KeyOrigin.Bar) })
    }

    /** Whether a key of the bar is held off the bar: the list is the remove zone then. */
    fun offBar(lift: KeyDrag.Lift): Boolean = lift.origin is KeyOrigin.Bar && lift.target == BarDrop.Off

    /** Whether letting go of [lift] now takes its key off the bar: a key of the bar held over the remove zone. */
    fun removes(lift: KeyDrag.Lift): Boolean = offBar(lift) && lift.overZone

    override fun drop(lift: KeyDrag.Lift): Feel {
        val row = edit(lift) ?: return Feel.ThresholdOff
        save(row)
        return if (removes(lift)) Feel.Remove else Feel.Confirm
    }

    override fun scrollStep(lift: KeyDrag.Lift, at: Offset): Float {
        // Held off the bar, or over a bar that shows all of its keys: nothing scrolls.
        if (lift.target == BarDrop.Off || scroll.maxValue == 0) return 0f
        // The row lies from its start, scrolled out of view, to its end: the bar scrolls no farther than either.
        return reorder.autoScroll(at.x, 0f, viewport, edge, step, 0f - scroll.value, viewport + (scroll.maxValue - scroll.value))
    }

    override suspend fun scrollBy(px: Float): Float = scroll.scrollBy(px)
}

/** How long the keys beside a slot take to slide aside, on a decelerating curve (the key bar's design, Motion). */
internal const val KeySlideMillis = 150

/** Within this of an end of the bar a held key scrolls it, by at most [KeyScrollStep] a frame, as the sidebar's rows do. */
internal val KeyScrollEdge = 56.dp
internal val KeyScrollStep = 12.dp

/**
 * A key's cap as the bar draws it, for the editor: the Velo keycap's body at rest (#381, `keyCapBody`) and its legend
 * alone, with no press and no button's role, since a tap on a key of the preview does nothing. [legendRoom] is the
 * room it keeps at each side of its legend.
 */
@Composable
internal fun KeyFace(key: String, modifier: Modifier = Modifier, legendRoom: Dp = keyLegendPadding()) {
    val tone = KeyCapColors.of(rememberKeyCapGroup(key))
    val unit = with(LocalDensity.current) { VeloTheme.medium(1.dp).toPx() }
    // One modifier while nothing it draws with changes, as the bar's caps keep theirs: the cap's drawing is built once.
    val body = remember(tone, unit, key) { Modifier.keyCapBody(tone, unit, key.hashCode(), null, AtRest, AtRest) }
    Box(modifier.then(body), contentAlignment = Alignment.Center) {
        // The legend stands in the middle of the face; a cap narrower than its legend's room keeps the legend whole, as the bar's does.
        KeyLegend(key, tone.legend, Modifier.wrapContentWidth(unbounded = true).padding(horizontal = legendRoom)
            .graphicsLayer { translationY = keyLegendShift(0f, unit) })
    }
}

/** A face that is up: neither held nor armed. */
private val AtRest: () -> Float = { 0f }

/**
 * Draws what follows whole at [alpha], with [room] around it inside the layer: a keycap's shadow falls a little
 * outside the cap, and a layer as large as the cap alone would cut it. The layout keeps the cap's size and place.
 */
internal fun Modifier.fadedWhole(alpha: Float, room: Dp): Modifier = if (alpha == 1f) this else layout { measurable, constraints ->
    val around = room.roundToPx()
    val placeable = measurable.measure(constraints.offset(2 * around, 2 * around))
    layout(placeable.width - 2 * around, placeable.height - 2 * around) { placeable.place(-around, -around) }
}.graphicsLayer { this.alpha = alpha }.padding(room)

/** The corners of a cap's slot, its outline and an empty place: the cap's own (the canvas's 6). */
private val CapCorner = KeyCapShape.skirtRadius

/** The colour of the editor's marks on the keys ([KeyCapColors.mark]), on the bar and in the list alike. */
private val keyMark: Color get() = KeyCapColors.mark

/** A dashed outline of a cap's place, [width] wide inside the box, on [fill] (the canvas's `1.5px dashed`). */
private fun DrawScope.dashedBox(color: Color, width: Float, corner: Float, fill: Color? = null) {
    val radius = CornerRadius(corner)
    if (fill != null) drawRoundRect(fill, cornerRadius = radius)
    // A dash and a gap of three lines each, as a browser draws a dashed border (the sidebar's drop slot does the same).
    val dash = 3 * width
    drawRoundRect(color, Offset(width / 2, width / 2), Size(size.width - width, size.height - width), CornerRadius(corner - width / 2),
        Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
}

/** The line of the editor's dashes: 1.5 at Medium. */
private val DashLine = 1.5.dp

/** Where a lifted key lands on the bar, in its place among the keys: dashes of the accent on 14% of it. A screen reader passes it by. */
@Composable
private fun KeySlot(modifier: Modifier = Modifier) {
    val accent = keyMark
    val line = VeloTheme.medium(DashLine)
    val corner = VeloTheme.medium(CapCorner)
    Box(modifier.testTag("keyboard-key-slot").clearAndSetSemantics { }.drawBehind { dashedBox(accent, line.toPx(), corner.toPx(), accent.copy(alpha = 0.14f)) })
}

private enum class EditorSlot { Legends, Keys }

/**
 * The one row as the bar draws it, to edit (board SetClosedKeyboard): the caps of [board]'s row ([keys]) across the preview's
 * width at one width ([keyCaps]), or at their least width and scrolling sideways when they do not fit, the edge with
 * more keys beyond it fading out. While a key is lifted it shows the row its drop would save, the lifted key's place
 * as a slot, and the keys beside the slot slide aside. A screen reader finds each key by its name, with [onStep]
 * (Move earlier, Move later) and [onRemove] as its actions; [moved] is the key such an action last moved, which the
 * bar scrolls into view.
 */
@Composable
internal fun OneRowPreview(
    board: OneRowBoard, drag: KeyDrag, keys: List<String>, radius: Dp, moved: KeyMoved?, modifier: Modifier = Modifier,
    onStep: (key: String, later: Boolean) -> Boolean, onRemove: (String) -> Boolean,
) {
    val sizes = VeloTheme.sizes
    val density = LocalDensity.current
    // The bar's own measures ([keyBarMetrics]): the gap is two halves of whole pixels, and the strip's padding is one gap.
    val metrics = keyBarMetrics(VeloTheme.uiSize, density.density)
    val gap = metrics.gap
    val floor = metrics.floor
    val capHeight = with(density) { sizes.keyCap.roundToPx() }
    val legendRoom = keyLegendPadding()
    val lift = drag.lift
    val shown = remember(board.rules, keys, lift, lift?.target, lift?.overZone) { board.shown(lift) }
    // The row a drop on the bar would leave: the places a held key may take are measured for it.
    val landing = if (lift != null && board.adds(lift)) keys + lift.key else keys
    KeyStrip(modifier.testTag("keyboard-key-bar-editor"), radius) {
        BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned { drag.bar = it }) {
            val viewport = constraints.maxWidth
            SubcomposeLayout(Modifier.fillMaxWidth().horizontalScroll(board.scroll)) { _ ->
                val measured = (landing + shown.keys).distinct()
                val legends = subcompose(EditorSlot.Legends) {
                    for (key in measured) KeyLegend(key, Color.Unspecified, Modifier.padding(horizontal = legendRoom))
                }
                val need = measured.zip(legends.map { it.maxIntrinsicWidth(capHeight) }).toMap()
                // One row whatever the window: the caps share the bar, or take their least width and the row scrolls.
                fun caps(row: List<String>) = keyCaps(row.map(need::getValue), floor, gap, viewport - 2 * gap)
                // One width stands for every cell: a pixel the share could not split is in the first caps.
                val places = caps(landing)
                val cell = if (places.widths.isEmpty()) floor.toFloat() else places.widths.sum().toFloat() / places.widths.size
                board.measured(cell, capHeight.toFloat(), gap.toFloat(), viewport.toFloat())
                val drawn = caps(shown.keys)
                val lefts = drawn.widths.runningFold(gap) { left, width -> left + width + gap }
                val cells = subcompose(EditorSlot.Keys) {
                    shown.keys.forEachIndexed { i, key ->
                        key(key) {
                            EditKey(key, i, shown.keys.size, lefts[i], slot = key == shown.slot, bringIntoView = moved?.takeIf { it.key == key }?.id,
                                onStep = { later -> onStep(key, later) }, onRemove = { onRemove(key) })
                        }
                    }
                }.mapIndexed { i, it -> it.measure(Constraints.fixed(drawn.widths[i], capHeight)) }
                val width = if (cells.isEmpty()) 0 else lefts.last()
                layout(maxOf(viewport, width), capHeight + 2 * gap) {
                    // Each key moves itself to its place ([EditKey]), sliding there when the place changes.
                    for (cap in cells) cap.place(0, gap)
                }
            }
            ScrollFades(board.scroll)
        }
    }
}

/** The fade at each edge of the bar that has more keys beyond it, as the workspace's bar has. */
@Composable
private fun BoxScope.ScrollFades(scroll: ScrollState) {
    if (!scroll.canScrollBackward && !scroll.canScrollForward) return
    val surface = KeyCapColors.strip
    val clear = surface.copy(alpha = 0f)
    val toStart = remember(surface) { Brush.horizontalGradient(listOf(surface, clear)) }
    val toEnd = remember(surface) { Brush.horizontalGradient(listOf(clear, surface)) }
    Box(Modifier.matchParentSize()) {
        if (scroll.canScrollBackward) Box(Modifier.align(Alignment.CenterStart).width(VeloTheme.sizes.icon).fillMaxHeight().background(toStart))
        if (scroll.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(VeloTheme.sizes.icon).fillMaxHeight().background(toEnd))
    }
}

/**
 * One key of the one-row preview, at index [index] of [count], [left] px from the row's start: its cap, or the slot
 * while it is the key held over the bar. It slides to a new place in [KeySlideMillis]; the slot is where it is at
 * once. Not a button: a screen reader hears its name and finds its moves among its actions.
 */
@Composable
private fun EditKey(
    key: String, index: Int, count: Int, left: Int, slot: Boolean, bringIntoView: Long?,
    onStep: (later: Boolean) -> Boolean, onRemove: () -> Boolean,
) {
    val x by animateIntAsState(left, if (slot) snap() else tween(KeySlideMillis, easing = LinearOutSlowInEasing), label = "key place")
    val place = Modifier.offset { IntOffset(x, 0) }
    if (slot) return KeySlot(place.fillMaxSize())
    val shows = remember { BringIntoViewRequester() }
    LaunchedEffect(bringIntoView) {
        if (bringIntoView == null) return@LaunchedEffect
        // Once it has slid to its place.
        delay(KeySlideMillis.toLong())
        shows.bringIntoView()
    }
    // A move past an end is left out, as the sidebar leaves its rows'.
    val actions = listOfNotNull(
        if (index > 0) CustomAccessibilityAction(MoveEarlierAction) { onStep(false) } else null,
        if (index < count - 1) CustomAccessibilityAction(MoveLaterAction) { onStep(true) } else null,
        CustomAccessibilityAction(RemoveKeyAction) { onRemove() },
    )
    KeyFace(key, place.bringIntoViewRequester(shows).fillMaxSize().testTag(keyTestTag(key)).clearAndSetSemantics {
        contentDescription = spokenKeyName(key)
        customActions = actions
    })
}

/** A lifted key is this many times its size. */
private const val LiftScale = 1.08f

/**
 * The lifted key ([lift]), drawn over the editor where the finger holds it (board SetClosedKeyboardOneDrag): its cap
 * 1.08 times its size, a 2 dp outline 1 dp around it, of the accent, or of the red while [removing], and the canvas's
 * shadow (0 12 18, black at 65%). It is drawn inside the editor ([bounds], px), wherever the finger goes. A screen reader passes it by.
 */
@Composable
internal fun LiftedKey(lift: KeyDrag.Lift, removing: Boolean, bounds: Size) {
    val density = LocalDensity.current
    val c = VeloTheme.surface
    val outline = if (removing) c.dangerText else keyMark
    val line = VeloTheme.medium(2.dp)
    val around = VeloTheme.medium(1.dp)
    val corner = VeloTheme.medium(CapCorner)
    val shape = rounded(corner)
    val cap = with(density) { DpSize(lift.size.width.toDp(), lift.size.height.toDp()) }
    Box(
        Modifier.offset {
            // The whole of it stays inside the editor, its outline too: the group clips what is drawn past its border.
            val middle = lift.middle
            val reach = around.toPx() + line.toPx()
            val halfWide = lift.size.width * LiftScale / 2 + reach
            val halfHigh = lift.size.height * LiftScale / 2 + reach
            val x = if (bounds.width > 2 * halfWide) middle.x.coerceIn(halfWide, bounds.width - halfWide) else middle.x
            val y = if (bounds.height > 2 * halfHigh) middle.y.coerceIn(halfHigh, bounds.height - halfHigh) else middle.y
            IntOffset((x - lift.size.width / 2).roundToInt(), (y - lift.size.height / 2).roundToInt())
        }.size(cap).testTag("keyboard-key-lifted").graphicsLayer { scaleX = LiftScale; scaleY = LiftScale }
            // The canvas's CSS blur of 18 is a Gaussian of sigma 9; Android turns a blur radius r into a sigma of 0.57735 r + 0.5.
            .dropShadow(shape, Shadow(radius = VeloTheme.medium(15.dp), color = Color.Black, offset = DpOffset(0.dp, VeloTheme.medium(12.dp)), alpha = 0.65f))
            .drawBehind {
                val out = around.toPx() + line.toPx() / 2
                drawRoundRect(outline, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), CornerRadius(corner.toPx() + out), Stroke(line.toPx()))
            }
            .clearAndSetSemantics { },
    ) { KeyFace(lift.key, Modifier.fillMaxSize()) }
}

private fun lineIcon(name: String, path: String, stroke: Float): ImageVector = ImageVector.Builder(
    name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).addPath(PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = stroke,
    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

/** The canvas's icons of the editor: the tick of a key that is on the bar, and the bin of the remove zone. */
private val TickIcon = lineIcon("Tick", "M5 12.5 L10 17.5 L19 7", 3.5f)
private val BinIcon = lineIcon("Bin", "M4 7 H20 M9 7 V4 H15 V7 M6 7 L7 20 H17 L18 7", 2f)

/** The badge of a key of the list that is on the bar: a 16 dp disc of the accent with a tick, and a 2 dp ring of the page around it. */
@Composable
internal fun OnBarBadge(modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    val ring = VeloTheme.medium(2.dp)
    Box(modifier.size(VeloTheme.medium(16.dp)).testTag("keyboard-chip-badge").drawBehind {
        drawCircle(c.surface, radius = size.minDimension / 2 + ring.toPx())
        drawCircle(c.accent)
    }, contentAlignment = Alignment.Center) {
        Icon(TickIcon, null, Modifier.size(VeloTheme.medium(10.dp)), tint = c.onAccent)
    }
}

/** A key of the list is this much of itself while it is on the bar (the canvas's 42%). */
internal const val OnBarAlpha = 0.42f

/** Where a key lifted from the list was: dashes of the accent around its place (board SetClosedKeyboardTwoChip). */
@Composable
internal fun ListKeyOrigin(modifier: Modifier = Modifier) {
    val accent = keyMark
    val line = VeloTheme.medium(DashLine)
    val corner = VeloTheme.medium(CapCorner)
    Box(modifier.testTag("keyboard-chip-origin").drawBehind { dashedBox(accent, line.toPx(), corner.toPx()) })
}

/** How far under the remove zone's middle its words stand: a lifted cap is about 54 high, and the canvas sets the words 31.5 under its middle. */
private val RemoveLabelDrop = 40.dp

/**
 * What the list of keys turns into while a key of the bar is held off the bar (board SetClosedKeyboardTwoRemove):
 * dashes of the red on 10% of it, rounded 12, with a bin and "Drop to remove" a little under its middle. Letting go there takes the key off;
 * letting go off the bar anywhere else leaves the key where it was.
 */
@Composable
internal fun RemoveZone(modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    val line = VeloTheme.medium(DashLine)
    val corner = VeloTheme.medium(12.dp)
    Box(modifier.testTag("keyboard-remove-zone").drawBehind { dashedBox(c.dangerText, line.toPx(), corner.toPx(), c.danger.copy(alpha = 0.10f)) },
        contentAlignment = Alignment.Center) {
        // Under the zone's middle, where the canvas has it under the key: a key held in the middle does not cover the words.
        Row(Modifier.testTag("keyboard-remove-zone-label").padding(top = VeloTheme.medium(RemoveLabelDrop) * 2),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8)) {
            Icon(BinIcon, null, Modifier.size(VeloTheme.medium(18.dp)), tint = c.dangerText)
            Text(RemoveZoneLabel, style = textAt(15f, FontWeight.SemiBold), color = c.dangerText, maxLines = 1)
        }
    }
}

/**
 * Where a screen reader hears where its action moved a key ([moved]): a polite live region that is there only while
 * it has words, since one that comes is read, words or none. [onClear] takes the words away once they were said.
 */
@Composable
internal fun KeyMoveAnnouncement(moved: KeyMoved?, onClear: () -> Unit) {
    moved ?: return
    LaunchedEffect(moved) {
        delay(MOVED_NOTE_MS)
        onClear()
    }
    DisposableEffect(Unit) { onDispose(onClear) }
    key(moved.id) {
        Box(Modifier.testTag("keyboard-key-moved-note").size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = moved.words
        })
    }
}

/**
 * Whether the workspace's bar shows the two-row grid in this window, for the row [keys]: the core's rule
 * ([KeyLayoutRules.usesGrid]) for a window taller than wide and whether the one row fits a bar [barWidth] px wide,
 * judged as the bar judges it ([keyBarOneRowFits], with the legends measured as it measures them). [content] is
 * composed with the answer, in the same frame.
 */
@Composable
internal fun WithUsedLayout(keys: List<String>, barWidth: Int, modifier: Modifier = Modifier, content: @Composable (KeyBarLayout) -> Unit) {
    val rules = LocalKeyLayoutRules.current
    val density = LocalDensity.current
    val window = LocalConfiguration.current
    val upright = window.screenHeightDp > window.screenWidthDp
    val metrics = keyBarMetrics(VeloTheme.uiSize, density.density)
    val capHeight = with(density) { VeloTheme.sizes.keyCap.roundToPx() }
    val legendRoom = keyLegendPadding()
    SubcomposeLayout(modifier) { constraints ->
        val legends = subcompose(EditorSlot.Legends) {
            for (key in keys) KeyLegend(key, Color.Unspecified, Modifier.padding(horizontal = legendRoom))
        }
        val fits = keyBarOneRowFits(legends.map { it.maxIntrinsicWidth(capHeight) }, barWidth, metrics)
        val used = if (rules.usesGrid(upright, fits)) KeyBarLayout.TwoRows else KeyBarLayout.OneRow
        val page = subcompose(EditorSlot.Keys) { content(used) }.map { it.measure(constraints) }
        layout(page.maxOfOrNull { it.width } ?: constraints.minWidth, page.maxOfOrNull { it.height } ?: constraints.minHeight) {
            for (part in page) part.place(0, 0)
        }
    }
}

/**
 * The two-row grid as it is ([grid]), for the Layout switch's Two rows until its editor is here (#383): the cells at
 * one width across the preview, or at their least width and scrolling when they do not fit; an empty cell keeps its
 * room and draws nothing. Nothing in it takes a touch; a screen reader hears each key's name.
 */
@Composable
internal fun GridPreview(grid: KeyGrid, radius: Dp, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val (gap, floor) = keyBarMetrics(VeloTheme.uiSize, density.density)
    val capHeight = with(density) { VeloTheme.sizes.keyCap.roundToPx() }
    val scroll = rememberScrollState()
    val cells = (0 until 2 * grid.columns).mapNotNull { i -> grid.cells[i]?.let { i to it } }
    KeyStrip(modifier.testTag("keyboard-key-grid-preview"), radius) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val viewport = constraints.maxWidth
            Layout(
                content = {
                    for ((_, key) in cells) key(key) {
                        KeyFace(key, Modifier.testTag(keyTestTag(key)).clearAndSetSemantics { contentDescription = spokenKeyName(key) })
                    }
                },
                modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
            ) { measurables, _ ->
                val columns = grid.columns
                val widths = keyCaps(emptyList(), floor, gap, viewport - 2 * gap, columns = columns, rows = 2).widths
                val lefts = widths.runningFold(gap) { left, width -> left + width + gap }
                val caps = measurables.mapIndexed { i, it -> it.measure(Constraints.fixed(widths[cells[i].first % columns], capHeight)) }
                layout(maxOf(viewport, lefts.lastOrNull() ?: 0), 2 * capHeight + 3 * gap) {
                    caps.forEachIndexed { i, cap ->
                        val cell = cells[i].first
                        cap.place(lefts[cell % columns], gap + (cell / columns) * (capHeight + gap))
                    }
                }
            }
            ScrollFades(scroll)
        }
    }
}
