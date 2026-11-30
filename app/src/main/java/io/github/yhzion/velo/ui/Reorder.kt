package io.github.yhzion.velo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import io.github.yhzion.velo.R
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ReorderNative
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.glass
import io.github.yhzion.velo.ui.theme.rounded
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Where a moved row goes: just before the row at index [before] of the order it leaves, or at the end when null. */
data class RowPlace(val before: Int?)

/**
 * How the list shows a row Move Up or Move Down moved (#334): it [Stay]s while wholly in view, else its top goes to the
 * view's top ([Top]) or its bottom to the view's bottom ([Bottom]), whichever scrolls the least.
 */
enum class KeepInView { Stay, Top, Bottom }

/** One row of a group as it lay when a row was lifted, in px along the list. */
data class RowSpan(val top: Float, val height: Float)

/**
 * The sidebar's reorder rules, shared by a remote's sessions (#316) and the saved remotes (#317). The app's are the
 * core's ([NativeReorderRules], `native/src/sidebar/Reorder.zig`); a JVM test, which cannot load the core, provides
 * its own through [LocalReorderRules]. A row is its index among its siblings.
 */
interface ReorderRules {
    /** Move Up ([up], toward index 0) or Move Down of the row at [index] of [count]: where it goes; null at the end it faces. */
    fun step(count: Int, index: Int, up: Boolean): RowPlace?
    /** The move a drop of the row at [moving] on index [target] makes; null at its own place, when nothing is sent. */
    fun before(count: Int, moving: Int, target: Int): RowPlace?
    /** The order after the row at [moving] goes to [place], as the indices of the order it leaves. */
    fun moved(count: Int, moving: Int, place: RowPlace): List<Int>
    /**
     * The index the lifted row ([lifted] of [rows], the group as it lay at the lift) lands at with its middle at
     * [middle] px, from the slot [current] shown now. It moves on only a quarter row past a boundary.
     */
    fun slot(rows: List<RowSpan>, lifted: Int, current: Int, middle: Float): Int
    /** [middle] kept within the group's places: the lifted row goes no farther than its first and last. */
    fun within(rows: List<RowSpan>, lifted: Int, middle: Float): Float
    /**
     * Whether a lifted row or key may scroll its list yet: not until the finger has moved, so that a long press inside
     * an edge band does not slide the list from under a finger that has gone nowhere. [armed] is what this gave before;
     * the finger is [dx], [dy] px from where the row was lifted, and [slop] is the platform's touch slop. Once armed, a
     * lift stays armed.
     */
    fun scrollArmed(armed: Boolean, dx: Float, dy: Float, slop: Float): Boolean
    /**
     * The px the list scrolls this frame with the finger at [y]: below 0 toward its start, within [edge] of [top] or
     * [bottom]. It never scrolls past the group's places, from its top ([first]) to its bottom ([last]), and not at
     * all before the lift is [armed] ([scrollArmed]). Nor toward an edge the finger is leaving, which would move the
     * list against the finger: [drift] is how far the finger has come along the list in the last moment
     * ([FingerTrail]), below 0 toward the start, weighed against the touch [slop]; at rest it scrolls.
     */
    fun autoScroll(armed: Boolean, drift: Float, slop: Float, y: Float, top: Float, bottom: Float, edge: Float, max: Float, first: Float, last: Float): Float
    /**
     * Whether a long press may lift a row of a group of [count] rows: not while [activity] is on, while [filtering],
     * while the order cannot be kept ([keepable]: a session needs its remote's connection), or with one row.
     */
    fun liftable(activity: Boolean, filtering: Boolean, keepable: Boolean, count: Int): Boolean
    /**
     * How the list shows a row Move Up or Move Down moved (#334), its top [top] px along the list after the move and
     * [height] tall, in a view from [viewTop] to [viewBottom] (the Filter band's top). A row the list did not lay out
     * lies before the view (a [top] of minus infinity) or after it (plus infinity), with the height it had, or a
     * [height] of NaN where it was never laid out.
     */
    fun keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float): KeepInView
}

/** The core's reorder rules ([ReorderNative]). */
object NativeReorderRules : ReorderRules {
    private fun place(code: Int): RowPlace? = when {
        code == ReorderNative.PLACE_END -> RowPlace(null)
        code >= 0 -> RowPlace(code)
        else -> null
    }

    private fun code(place: RowPlace) = place.before ?: ReorderNative.PLACE_END

    override fun step(count: Int, index: Int, up: Boolean) = place(ReorderNative.step(count, index, up))
    override fun before(count: Int, moving: Int, target: Int) = place(ReorderNative.before(count, moving, target))
    override fun moved(count: Int, moving: Int, place: RowPlace): List<Int> =
        ReorderNative.moved(count, moving, code(place))?.toList() ?: List(count) { it }
    override fun slot(rows: List<RowSpan>, lifted: Int, current: Int, middle: Float) =
        ReorderNative.slot(FloatArray(rows.size) { rows[it].top }, FloatArray(rows.size) { rows[it].height }, lifted, current, middle)
    override fun within(rows: List<RowSpan>, lifted: Int, middle: Float) =
        ReorderNative.within(FloatArray(rows.size) { rows[it].top }, FloatArray(rows.size) { rows[it].height }, lifted, middle)
    override fun scrollArmed(armed: Boolean, dx: Float, dy: Float, slop: Float) = ReorderNative.scrollArmed(armed, dx, dy, slop)
    override fun autoScroll(armed: Boolean, drift: Float, slop: Float, y: Float, top: Float, bottom: Float, edge: Float, max: Float, first: Float, last: Float) =
        ReorderNative.autoScroll(armed, drift, slop, y, top, bottom, edge, max, first, last)
    override fun liftable(activity: Boolean, filtering: Boolean, keepable: Boolean, count: Int) =
        ReorderNative.liftable(activity, filtering, keepable, count)
    override fun keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float) =
        when (ReorderNative.keepInView(top, height, viewTop, viewBottom)) {
            ReorderNative.KEEP_TOP -> KeepInView.Top
            ReorderNative.KEEP_BOTTOM -> KeepInView.Bottom
            else -> KeepInView.Stay
        }
}

/** The reorder rules the sidebar asks: the core's, unless a JVM test provides its own. */
val LocalReorderRules = staticCompositionLocalOf<ReorderRules> { NativeReorderRules }

/**
 * A row a long press may lift ([RowDrag]): the [group] its siblings share (a remote's id for its sessions), its
 * [id], the group's [order] of ids, and how to find a sibling's item in the list ([keyOf]). [rowsAbove] is how many
 * items of the group above it the lift folds away (the tab rows of the sessions above it), so that the list can keep
 * it where it was. A group whose rows above it fold away whole (the remotes' sessions, #317) gives instead the index
 * its item has once they are folded ([foldedAt]).
 */
class LiftTarget(val group: String, val id: String, val order: List<String>, val keyOf: (String) -> Any, val rowsAbove: Int,
    val foldedAt: Int? = null)

/** A drop that moves its row: [id] of [group] goes to [place] of [order], which becomes [moved]. */
data class RowDrop(val group: String, val id: String, val order: List<String>, val place: RowPlace, val moved: List<String>)

/**
 * Where a finger that holds a lifted row or key was over the last moment: its place in each of the last
 * [ScrollTrailFrames] frames it was watched. What it has come since the oldest of them is its [drift], which the rules
 * weigh to tell a finger that is leaving an edge from one at rest there ([ReorderRules.autoScroll]). The places are
 * those on the screen, so a list that scrolls under a still finger leaves it still.
 */
internal class FingerTrail {
    private val places = ArrayDeque<Offset>()

    /** How far the finger at [here] has come in the last moment; nothing before it was first seen. */
    fun drift(here: Offset): Offset = places.firstOrNull()?.let { here - it } ?: Offset.Zero

    /** The finger is at [here] this frame. */
    fun add(here: Offset) {
        places.addLast(here)
        if (places.size > ScrollTrailFrames) places.removeFirst()
    }
}

/** The frames a [FingerTrail] keeps: about a tenth of a second at 60 frames a second. */
internal const val ScrollTrailFrames = 6

/**
 * The long-press reorder of sibling rows in a lazy list ([list]), for any group: a remote's sessions (#316) or the
 * saved remotes (#317). A long press on a row the caller [offers] lifts it ([Feel.ThresholdOn]); while it is lifted
 * the caller shows its siblings folded and the [shown] order, a slot where it lands and the lifted row at [middle];
 * each slot crossed is a [Feel.Step]. Letting go drops it: one move ([RowDrop], [Feel.Confirm]), or nothing at its own
 * place ([Feel.ThresholdOff]); a second finger, Back or a change of the group cancels it, sending nothing. The rules
 * ([ReorderRules]) decide every place; this keeps the gesture's state and reads the list's layout.
 */
@Stable
class RowDrag(private val list: LazyListState) {
    /** The row lifted now, from the long press until the drop. */
    class Lift internal constructor(val target: LiftTarget, val from: Int, internal val grab: Float) {
        val group get() = target.group
        val id get() = target.id
        /** The index the row lands at now. */
        var slot by mutableIntStateOf(from)
            internal set
        /** The group's ids as they show now: the lifted row at [slot]. */
        var shown by mutableStateOf(target.order)
            internal set
        /** Where the lifted row's middle is drawn, px from the list's top: under the finger, within the group. */
        var middle by mutableFloatStateOf(0f)
            internal set
        /** Where the finger is, px from the list's top. */
        internal var finger by mutableFloatStateOf(0f)
        /** The finger's distance from the row's middle: from where it was lifted, then from its slot once the fold has laid the group out. */
        internal var hold = grab
        internal var settled = false
        internal val heights = HashMap<String, Float>()
        /** Where the finger was when the row was lifted, px, and whether it has moved enough since for the list to scroll under it ([ReorderRules.scrollArmed]). */
        internal var pressed = Offset.Zero
        internal var armed by mutableStateOf(false)
    }

    var lift by mutableStateOf<Lift?>(null)
        private set

    /** The rows a long press may lift now, by their item's key ([Offer]): those composed and liftable. */
    private val offers = HashMap<Any, LiftTarget>()

    fun offer(key: Any, target: LiftTarget) {
        offers[key] = target
    }

    fun withdraw(key: Any) {
        offers.remove(key)
    }

    private var rules: ReorderRules = NativeReorderRules
    private var feel: (Feel) -> Unit = {}
    private var onDrop: (RowDrop) -> Unit = {}
    private var slop = 0f

    /** What the drag asks and tells, and the platform's touch [slop] in px: the caller updates these as it composes. */
    fun bind(rules: ReorderRules, feel: (Feel) -> Unit, slop: Float = 0f, onDrop: (RowDrop) -> Unit) {
        this.rules = rules
        this.feel = feel
        this.slop = slop
        this.onDrop = onDrop
    }

    /** A long press at [y] px from the list's top, [x] px along it: lifts the offered row there. False, with nothing lifted, for none. */
    fun pickUp(y: Float, x: Float = 0f): Boolean {
        if (lift != null) return false
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size } ?: return false
        val target = offers[item.key] ?: return false
        val from = target.order.indexOf(target.id)
        if (from < 0) return false
        val rowMiddle = item.offset + item.size / 2f
        lift = Lift(target, from, y - rowMiddle).also {
            it.finger = y
            it.middle = rowMiddle
            it.pressed = Offset(x, y)
        }
        // The fold takes away the rows above it in the group: the list keeps it where it was, under the finger.
        list.requestScrollToItem(target.foldedAt ?: (item.index - target.rowsAbove), -item.offset)
        feel(Feel.ThresholdOn)
        return true
    }

    /** The finger that holds the lifted row is at [y], [x] px along the list. */
    fun moveTo(y: Float, x: Float = 0f) {
        val l = lift ?: return
        // The list scrolls under the row only once the finger has moved: the rule says when that is.
        if (!l.armed) l.armed = rules.scrollArmed(false, x - l.pressed.x, y - l.pressed.y, slop)
        l.finger = y
        follow(l)
    }

    /** The finger let go: the row moves to its slot, or stays. */
    fun drop() {
        val l = lift ?: return
        lift = null
        val count = l.target.order.size
        val place = if (l.settled) rules.before(count, l.from, l.slot) else null
        if (place == null) return feel(Feel.ThresholdOff)
        feel(Feel.Confirm)
        val moved = rules.moved(count, l.from, place).map { l.target.order[it] }
        onDrop(RowDrop(l.group, l.id, l.target.order, place, moved))
    }

    /** A second finger, Back, or a change of the group: the row goes back and nothing is sent. */
    fun cancel() {
        lift ?: return
        lift = null
        feel(Feel.ThresholdOff)
    }

    /**
     * While [l] is lifted: once the fold has laid its group out, the row is held from where it lies. While the finger is
     * within [edge] px of the list's top or of [bottom] (the Filter band's top) the list scrolls each frame, by [max] px
     * a frame at most, as the rules weigh the finger's place and where it has just come from ([FingerTrail]); elsewhere
     * this waits for the finger to move.
     */
    suspend fun hold(l: Lift, edge: Float, max: Float, bottom: () -> Float) {
        // Two frames: the fold's composition, then its layout.
        repeat(2) { withFrameNanos { } }
        if (lift !== l) return
        // Where the list could not keep the slot under the finger (its top was in view), the lifted row glides from the
        // finger to its slot, so that a drop in place stays in place; still while animations are off.
        val slot = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == l.target.keyOf(l.id) }
        if (slot != null) animate(l.hold, l.finger - (slot.offset + slot.size / 2f), animationSpec = spring(LiftDamping, LiftStiffness)) { value, _ ->
            l.hold = value
            l.middle = l.finger - value
        }
        if (lift !== l) return
        l.settled = true
        follow(l)
        // The finger's way starts where it lifted the row: what it came before this loop began is its way too.
        val trail = FingerTrail().apply { add(Offset(0f, l.pressed.y)) }
        while (lift === l) {
            val at = l.finger
            val armed = l.armed
            val drift = trail.drift(Offset(0f, at)).y
            val dy = rows(l)?.let { rules.autoScroll(armed, drift, slop, at, 0f, bottom(), edge, max, it.first().top, it.last().top + it.last().height) } ?: 0f
            // A finger that has moved within the moment may be at rest the next: the rule is asked again then.
            if (dy != 0f || drift != 0f) {
                withFrameNanos { }
                if (lift !== l) return
                trail.add(Offset(0f, l.finger))
                val moved = dy != 0f && list.scrollBy(dy) != 0f
                if (moved) follow(l)
                if (moved || drift != 0f) continue
            }
            // Nothing to scroll, or the list is at its end: the finger has to move first, or enough to arm the lift.
            snapshotFlow { Triple(l.finger, l.armed, lift === l) }.first { (finger, now, held) -> finger != at || now != armed || !held }
        }
    }

    /** The group's rows as they lay at the lift, in its order then, from the list's layout now; null while none is in view. */
    private fun rows(l: Lift): List<RowSpan>? {
        val keys = l.target.order.associateBy(l.target.keyOf)
        val items = list.layoutInfo.visibleItemsInfo
        for (item in items) keys[item.key]?.let { l.heights[it] = item.size.toFloat() }
        val anchor = items.firstOrNull { it.key in keys } ?: return null
        val fallback = l.heights[l.id] ?: anchor.size.toFloat()
        fun height(id: String) = l.heights[id] ?: fallback
        // The group's top: the anchor's, less the rows shown above it.
        val shownAbove = l.shown.takeWhile { l.target.keyOf(it) != anchor.key }
        var top = anchor.offset - shownAbove.sumOf { height(it).toDouble() }.toFloat()
        return l.target.order.map { id -> RowSpan(top, height(id)).also { top += it.height } }
    }

    private fun follow(l: Lift) {
        if (!l.settled) {
            l.middle = l.finger - l.hold
            return
        }
        val rows = rows(l) ?: return
        l.middle = rules.within(rows, l.from, l.finger - l.hold)
        val slot = rules.slot(rows, l.from, l.slot, l.middle)
        if (slot == l.slot) return
        l.slot = slot
        val count = l.target.order.size
        l.shown = rules.before(count, l.from, slot)?.let { place -> rules.moved(count, l.from, place).map { l.target.order[it] } }
            ?: l.target.order
        feel(Feel.Step)
    }
}

/**
 * The list's part of a [RowDrag]: a long press lifts the row under the finger ([RowDrag.pickUp]), and from then on the
 * finger's moves are the drag's alone, taken before the list scrolls or a row sees them, until it lets go.
 */
fun Modifier.rowDrag(drag: RowDrag): Modifier = pointerInput(drag) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!drag.pickUp(pressed.position.y, pressed.position.x)) return@awaitEachGesture
        pressed.consume()
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                // The window lost the touch (a cancel): Compose lifts every finger with the change already consumed.
                // Only a finger let go that no one took is a drop.
                val lost = change == null || (!change.pressed && change.isConsumed)
                event.changes.forEach { it.consume() }
                if (lost || event.changes.count { it.pressed } > 1) return@awaitEachGesture drag.cancel()
                if (!change.pressed) return@awaitEachGesture drag.drop()
                drag.moveTo(change.position.y, change.position.x)
            }
        } catch (e: CancellationException) {
            drag.cancel()
            throw e
        }
    }
}

/** A length the Sidebar board gives, at the current size ([VeloTheme.medium]). */
private val Int.bd: Dp @Composable @ReadOnlyComposable get() = VeloTheme.medium(this.dp)

/** Offers the row of item [key] to [drag]'s long press while it is composed, as [target] says; null offers nothing. */
@Composable
fun Offer(drag: RowDrag, key: Any, target: LiftTarget?) {
    DisposableEffect(drag, key) { onDispose { drag.withdraw(key) } }
    SideEffect { if (target != null) drag.offer(key, target) else drag.withdraw(key) }
}

/**
 * Where a lifted row lands (Sidebar board, drop-slot): a slot [height] tall (a session header's 44, a remote row's
 * 56), 8 in from the list's sides and 4 from the rows around it, with a 1 dp dashed glass edge, radius 22. A screen
 * reader passes it by.
 */
@Composable
fun DropSlot(height: Dp, modifier: Modifier = Modifier) {
    val edge = VeloTheme.surface.glassEdge
    val radius = 22.bd
    val line = VeloTheme.sizes.edge
    val dash = SlotDash.bd
    Box(modifier.testTag("drop-slot").fillMaxWidth().padding(horizontal = 8.bd, vertical = 4.bd).height(height).clearAndSetSemantics { }
        .drawBehind {
            val width = line.toPx()
            val inset = width / 2
            drawRoundRect(edge, Offset(inset, inset), Size(size.width - width, size.height - width), CornerRadius(radius.toPx() - inset),
                Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash.toPx(), dash.toPx()))))
        })
}

/** The dash and the gap of a [DropSlot]'s edge, as a browser draws a 1 px dashed border. */
private const val SlotDash = 3

/**
 * The lifted row ([lift]), drawn over the list where the finger holds it (Sidebar board, lifted-…): a glass pill
 * [height] tall, radius 22, with the board's shadow (0 8 24, black at 45%), as wide as a [DropSlot]'s dashed edge (8
 * in from the list's sides) and raised 8 above the slot it would land in: the board's `left:-1; top:-9` are inside
 * that 1 dp edge. Its [content] starts [start] in, and a drag handle ends it. A screen reader passes it
 * by: its row's header says the same.
 */
@Composable
fun LiftedRow(lift: RowDrag.Lift, height: Dp, modifier: Modifier = Modifier, start: Dp = 12.bd, content: @Composable RowScope.() -> Unit) {
    val shape = rounded(22.bd)
    val density = LocalDensity.current
    val above = with(density) { (height / 2 + LiftRaise.bd).toPx() }
    // Offset and margins first: its test tag ([modifier]) is the pill where it is drawn, for the fidelity review to measure.
    Row(Modifier.offset { IntOffset(0, (lift.middle - above).roundToInt()) }.padding(horizontal = 8.bd).then(modifier).fillMaxWidth().height(height)
        .dropShadow(shape, Shadow(radius = LiftShadowBlur.bd, color = Color.Black, offset = DpOffset(0.dp, 8.bd), alpha = 0.45f))
        .glass(shape).clearAndSetSemantics { }.padding(start = start, end = 4.bd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.bd)) {
        content()
        Box(Modifier.size(40.bd), contentAlignment = Alignment.Center) {
            Icon(ImageVector.vectorResource(R.drawable.ic_drag_handle), null, Modifier.size(20.bd), tint = VeloTheme.surface.secondary)
        }
    }
}

/** How far a lifted row rises above its slot, in the board's dp. */
private const val LiftRaise = 8

/**
 * The blur of a lifted row's shadow, in the board's dp. The board's CSS blur of 24 is a Gaussian of sigma 12; Android
 * turns a blur radius r into a sigma of 0.57735 r + 0.5, so 20 draws the board's spread.
 */
private const val LiftShadowBlur = 20

/** The spring a lifted row glides to its slot on: Activity's (Rex for Mac's sidebar, #247). */
private const val LiftDamping = 0.98f
private const val LiftStiffness = 784f

/**
 * The index of each item of a lazy list by its key, as its content last listed them ([indexed]): the list itself tells
 * only those it lays out, and a row moved out of view (#334) is scrolled to by its index.
 */
class ItemIndex {
    internal val keys = HashMap<Any, Int>()
    /** How many times the content has listed its items: once more after each change the list measures. */
    internal var lists = 0
    operator fun get(key: Any): Int? = keys[key]
}

/**
 * A list's content ([content]) that notes each item's index by its key in [index] as it lists them. The list runs it as
 * it measures, where it reads the state the content does; [index] is plain memory, read after that measure.
 */
fun LazyListScope.indexed(index: ItemIndex, content: LazyListScope.() -> Unit) {
    index.keys.clear()
    index.lists++
    IndexingScope(this, index.keys).content()
}

private class IndexingScope(private val scope: LazyListScope, private val keys: HashMap<Any, Int>) : LazyListScope by scope {
    private var next = 0

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        if (key != null) keys[key] = next
        next++
        scope.item(key, contentType, content)
    }

    override fun items(count: Int, key: ((Int) -> Any)?, contentType: (Int) -> Any?, itemContent: @Composable LazyItemScope.(Int) -> Unit) {
        if (key != null) for (i in 0 until count) keys[key(i)] = next + i
        next += count
        scope.items(count, key, contentType, itemContent)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    @Deprecated("The list's own deprecation", level = DeprecationLevel.WARNING)
    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        if (key != null) keys[key] = next
        next++
        scope.stickyHeader(key, contentType) { content() }
    }

    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.(Int) -> Unit) {
        if (key != null) keys[key] = next
        next++
        scope.stickyHeader(key, contentType, content)
    }
}

/**
 * A row Move Up or Move Down moved, from its menu or a screen reader's action, that the list keeps in view (#334): its
 * item's [key], how many times the content had listed its items before the move ([ItemIndex.lists]), and its height
 * then in px, null where it was not laid out. A drag keeps its row under the finger and has none.
 */
class KeptRow(val key: Any, val lists: Int, val height: Float?)

/** The [KeptRow] of the item of [key] as [list] and [index] have it now, before its move. */
fun keptRow(list: LazyListState, index: ItemIndex, key: Any): KeptRow? {
    if (index[key] == null) return null
    return KeptRow(key, index.lists, list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.size?.toFloat())
}

/**
 * Keeps [row] in view once its move has changed the order: in the first layout of the list's content listed again after
 * the move, by [timeoutMs] at most. A remote's order changes at once, and a session's shows as the sidebar holds it
 * until the server lists it. The rules ([ReorderRules.keepInView]) say whether the list scrolls and to which edge, in a
 * view from the list's top to [bottom] (the Filter band's top).
 */
suspend fun keepInView(list: LazyListState, index: ItemIndex, row: KeptRow, rules: ReorderRules, timeoutMs: Long, bottom: () -> Float) {
    // The layout and the row's index in it, from the same measure.
    val (layout, at) = withTimeoutOrNull(timeoutMs) {
        snapshotFlow { list.layoutInfo }.first { index.lists != row.lists }.let { it to index[row.key] }
    } ?: return
    at ?: return
    val item = layout.visibleItemsInfo.firstOrNull { it.key == row.key }
    val first = layout.visibleItemsInfo.firstOrNull()?.index ?: 0
    // A row the list did not lay out is above the view or below it, with the height it had.
    val top = item?.offset?.toFloat() ?: if (at < first) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
    val height = item?.size?.toFloat() ?: row.height ?: Float.NaN
    val end = bottom()
    when (rules.keepInView(top, height, 0f, end)) {
        KeepInView.Stay -> return
        KeepInView.Top -> list.requestScrollToItem(at, 0)
        // Its bottom at the view's: the item starts that much above the bottom. The rules give no bottom without a height.
        KeepInView.Bottom -> list.requestScrollToItem(at, if (height.isNaN()) 0 else -(end - height).roundToInt())
    }
    // The scroll lands in the next layout; until then the row stays composed ([KeepComposed]).
    snapshotFlow { list.layoutInfo }.first { it !== layout }
}

/**
 * Keeps the item of [key] it is composed in composed while it is the row [keeping] gives, also out of view: a screen
 * reader's focus stays on a row the list scrolls back to after a move (#334), since its node stays the same. Only the
 * item it names is composed again as [keeping] changes.
 */
@Composable
fun KeepComposed(key: Any, keeping: () -> KeptRow?) {
    val kept by remember(key) { derivedStateOf { keeping()?.key == key } }
    if (!kept) return
    val container = LocalPinnableContainer.current
    DisposableEffect(container) {
        val handle = container?.pin()
        onDispose { handle?.release() }
    }
}
