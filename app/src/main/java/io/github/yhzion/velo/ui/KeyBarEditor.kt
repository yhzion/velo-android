package io.github.yhzion.velo.ui

import androidx.compose.ui.unit.offset
import androidx.compose.ui.layout.layout
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.lerp
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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

/** The lines under the two-row preview: while the grid is the one row split in half, and once it is kept on its own. */
internal const val TwoRowsStartHint = "Starts as your one row split in half. Move any key and the two rows are kept on their own."
internal const val TwoRowsHint = "Drop a key on another to swap them, or on an empty cell to move it. Drag it off the bar to remove it."

/** The button that goes back to the one row split in half, and what a screen reader hears once it has. */
internal const val SplitAgainLabel = "Split one row again"
internal const val SplitAgainNote = "Two rows follow the one-row order again"

/** The line over the two-row preview: whose width it is drawn at, [width] dp. */
internal fun lastTwoRowNote(width: Float): String = "As on your last two-row screen · ${width.roundToInt()} dp"

/** A screen reader's actions on a key of the one-row preview. */
internal const val MoveEarlierAction = "Move earlier"
internal const val MoveLaterAction = "Move later"
internal const val RemoveKeyAction = "Remove"

/** A screen reader's action that moves a key of the two-row preview one cell: "Move up", "Move down", "Move left", "Move right". */
internal fun gridMoveAction(move: GridMove): String = "Move ${move.name.lowercase()}"

/** What a screen reader hears on an empty cell of the two-row preview, [cell] counted from 1: "Empty, row 1, column 6". */
internal fun emptyCellNote(cell: GridCell): String = "Empty, row ${cell.row + 1}, column ${cell.column + 1}"

/** What a screen reader hears after its action moved [key] to [cell] of the two rows: "Tab, row 2, column 2". */
internal fun gridMovedNote(key: String, cell: GridCell, name: String = spokenKeyName(key)): String = "$name, row ${cell.row + 1}, column ${cell.column + 1}"

/**
 * What a screen reader hears after its Remove took [key] off the bar (#393): "Tab removed", and from the two rows the
 * [row] it was in, "Tab removed, row 2". No column: the columns after an emptied one move up as it is trimmed.
 */
internal fun keyRemovedNote(key: String, row: Int? = null, name: String = spokenKeyName(key)): String = "$name removed" + if (row != null) ", row ${row + 1}" else ""

/** What a screen reader hears after its action moved [key] to [place] of [count] on the one row: "Tab, position 2 of 12". */
internal fun keyMovedNote(key: String, place: Int, count: Int, name: String = spokenKeyName(key)): String = "$name, position $place of $count"

/**
 * What a screen reader is told after one of its actions, for the note: each has its own [id], so that a new node says
 * it. [key] is the key the bar keeps in view with it: the one moved, or the one the focus went to.
 */
internal data class KeyMoved(val id: Long, val words: String, val key: String?)

/** Where the focus goes after a screen reader's Remove (#393): a key of the preview, or with no [key] the list's first heading. */
internal data class FocusTo(val id: Long, val key: String?)

/**
 * What the editor tells a screen reader and where it sends its focus: the note after a move or a removal ([said]),
 * and after a removal the node that takes the focus the removed key had ([focus]).
 */
@Stable
internal class EditorSpeech {
    var said by mutableStateOf<KeyMoved?>(null)
    var focus by mutableStateOf<FocusTo?>(null)
    private var count = 0L

    fun say(words: String, key: String?) {
        said = KeyMoved(++count, words, key)
    }

    fun focusOn(key: String?) {
        focus = FocusTo(++count, key)
    }

    /**
     * What a screen reader had its focus on is gone (a key its Remove took off, the button that split the one row
     * again): the focus goes to [next] (a key of the preview, or the list's first heading for null), and once it has
     * moved, [words] say what happened. The steps are apart as far as Compose batches its accessibility events, so a
     * screen reader hears the focus move and then the note, as SSH details' Forget does it.
     */
    suspend fun focusThenSay(words: String, next: String?) {
        focusOn(next)
        delay(2 * FocusStepMillis)
        say(words, next)
    }
}

/** Compose reports what changed in the semantics in batches about 100 ms apart: two changes this far apart are two events. */
internal const val FocusStepMillis = 200L

/**
 * Lets this node take the focus a removed key had ([EditorSpeech.focus] names [key], or the list's heading for null):
 * only then can it be focused, so a keyboard's Tab passes it at every other time, and it gives the place up once the
 * focus leaves it. A screen reader's focus follows the keyboard's.
 */
@Composable
internal fun Modifier.takesFocusAfterRemove(speech: EditorSpeech, key: String?): Modifier {
    val requester = remember { FocusRequester() }
    val mine = speech.focus?.takeIf { it.key == key }
    LaunchedEffect(mine?.id) {
        mine ?: return@LaunchedEffect
        // A step after it is composed as one that can take the focus.
        delay(FocusStepMillis)
        val moved = try {
            requester.requestFocus()
        } catch (_: IllegalStateException) {
            // It is not on screen: there is no focus to move.
            false
        }
        // A focus that did not come leaves no Tab stop behind.
        if (!moved && speech.focus?.id == mine.id) speech.focus = null
    }
    var focused by remember { mutableStateOf(false) }
    return focusRequester(requester).focusProperties { canFocus = mine != null }
        .onFocusChanged {
            if (focused && !it.isFocused && speech.focus?.id == mine?.id) speech.focus = null
            focused = it.isFocused
        }
        .focusable()
}

/** Where a lifted key was: on the bar's preview, in [Bar.cell] (the one row is row 0), or in the list under it. */
internal sealed interface KeyOrigin {
    data class Bar(val cell: GridCell) : KeyOrigin
    data object List : KeyOrigin
}

/** Whether a key of the bar is held off the bar: the list is the remove zone then. */
internal val KeyDrag.Lift.offBar: Boolean get() = origin is KeyOrigin.Bar && target == BarDrop.Off

/** Whether letting go now takes the key off the bar: a key of the bar held over the remove zone. */
internal val KeyDrag.Lift.removes: Boolean get() = offBar && overZone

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
    /**
     * The middle of [lift]'s own cell as the bar lies now, for a key of the bar whose lift changed the layout under it;
     * null where a lift leaves the cells where they were.
     */
    fun home(lift: KeyDrag.Lift): Offset? = null
    /** The size the lifted cap is drawn at, where it is not the one it had when it was lifted; null for that one. */
    fun liftedSize(lift: KeyDrag.Lift): Size? = null
    /**
     * How far the bar scrolls this frame with [lift]'s middle at [at]: below 0 toward its start, 0 for no scroll. The
     * finger has come [drift] px along the bar in the last moment, which the rules weigh against the touch [slop].
     */
    fun scrollStep(lift: KeyDrag.Lift, at: Offset, drift: Float, slop: Float): Float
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
    class Lift internal constructor(val key: String, val origin: KeyOrigin, val size: Size, grab: Offset, finger: Offset) {
        /** Where the finger is, px of the editor. */
        var finger by mutableStateOf(finger)
            internal set
        /** The finger's distance from the cap's middle: from where it was lifted, then from its own cell once the layout a lift changes has laid it out. */
        internal var grab by mutableStateOf(grab)
        /** Whether the cap follows the finger from its own cell yet ([KeyDrag.hold]); until then it would drop where it was. */
        internal var settled = false
        /** Where the finger was when the key was lifted, px of the editor. */
        internal val pressed = finger
        /** Whether the finger has moved enough since the lift for the bar or the page to scroll under the key ([ReorderRules.scrollArmed]). */
        var armed by mutableStateOf(false)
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
        private set
    internal var bar: LayoutCoordinates? = null
    internal var zone: LayoutCoordinates? = null
    private val listed = HashMap<String, LayoutCoordinates>()

    private var board: KeyBoard? = null
    private var feel: (Feel) -> Unit = {}

    /** How a held key scrolls what is under it ([scrolls]): the rules, the platform's touch slop, and the page the editor lies on; no page, and nothing scrolls it. */
    private var rules: ReorderRules? = null
    private var slop = 0f
    private var page: PageScroll? = null
    private var pageEdge = 0f
    private var pageStep = 0f

    /**
     * The editor's top in what the page scrolls, px. Where the editor lies in the page's view is this less how far
     * the page is scrolled now, which holds in the frame the page scrolled too, before it is laid out again.
     */
    private var topOnPage = 0f

    /** What the drag asks and tells: the caller updates these as it composes. */
    fun bind(board: KeyBoard, feel: (Feel) -> Unit) {
        this.board = board
        this.feel = feel
    }

    /**
     * How a held key scrolls what is under it. Nothing scrolls before the finger has moved from where it lifted the
     * key, by the platform's touch [slop] px as the [rules] weigh it ([ReorderRules.scrollArmed]): the bar, and the
     * [page] the editor lies on (#392). A key held within [edge] px of the top or the bottom of the page's view scrolls
     * the page, by [step] px a frame at most, as far as the rules give ([ReorderRules.autoScroll], as a key held near
     * an end of the bar scrolls the bar).
     */
    fun scrolls(rules: ReorderRules, slop: Float, page: PageScroll?, edge: Float, step: Float) {
        this.rules = rules
        this.slop = slop
        this.page = page
        pageEdge = edge
        pageStep = step
    }

    /** The editor was placed [at]. */
    fun placed(at: LayoutCoordinates) {
        editor = at
        val page = page ?: return
        val view = page.view?.takeIf { it.isAttached } ?: return
        topOnPage = view.localPositionOf(at, Offset.Zero).y + page.state.value
    }

    /**
     * The px the page scrolls this frame under [l]: below 0 toward its top. Asked along the page's view with the
     * cap's middle and how far down it the finger has just come ([drift]), and no farther than the editor reaches: up
     * until the bar's preview is in view, down until the end of the list is.
     */
    private fun pageScroll(l: Lift, drift: Float): Float {
        val page = page ?: return 0f
        val rules = rules ?: return 0f
        val view = page.view?.takeIf { it.isAttached } ?: return 0f
        val editor = editor?.takeIf { it.isAttached } ?: return 0f
        val top = topOnPage - page.state.value
        return rules.autoScroll(l.armed, drift, slop, top + l.middle.y, 0f, view.size.height.toFloat(), pageEdge, pageStep, top, top + editor.size.height)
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
        // The bar and the page scroll under the key only once the finger has moved: the rule says when that is.
        if (!l.armed) l.armed = rules?.scrollArmed(false, at.x - l.pressed.x, at.y - l.pressed.y, slop) ?: true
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

    /**
     * While [l] is lifted. A lift can change the layout under the key (the two rows gain a column, and every cell is
     * narrower): once that is laid out the cap glides from the finger to its own cell as it lies now, so that a drop
     * in place stays in place, as a lifted row of the sidebar does; until then it would drop where it was. From then
     * on the bar scrolls each frame the key is held near an edge it has more keys beyond, and the page each frame the
     * key is held near the top or the bottom of its view with more of the editor beyond (#392: a key of the list
     * reaches a bar that is out of view); elsewhere this waits for the finger. Neither scrolls before the finger has
     * moved from where it lifted the key ([Lift.armed]): a key lifted inside an edge band stays where it was lifted.
     * Nor toward an edge the finger is leaving: the rules are told how far it has just come ([FingerTrail]).
     */
    suspend fun hold(l: Lift) {
        val board = board
        // Two frames: the lift's composition, then its layout.
        repeat(2) { withFrameNanos { } }
        if (lift !== l) return
        val home = board?.home(l)?.let { at -> editor?.takeIf { it.isAttached }?.let { editor -> bar?.takeIf { it.isAttached }?.let { editor.localPositionOf(it, at) } } }
        if (home != null) {
            val from = l.grab
            val to = l.finger - home
            if (from != to) animate(0f, 1f, animationSpec = tween(KeySlideMillis, easing = LinearOutSlowInEasing)) { part, _ -> l.grab = lerp(from, to, part) }
            if (lift !== l) return
        }
        l.settled = true
        follow(l)
        // The finger's way starts where it lifted the key: what it came before this loop began is its way too, or a
        // finger already leaving an edge would look at rest for the frames it takes to tell.
        val trail = FingerTrail().apply { add(onScreen(l, l.pressed)) }
        while (lift === l) {
            val at = l.finger
            val armed = l.armed
            val drift = trail.drift(onScreen(l))
            val across = onBar(l.middle)?.let { board?.scrollStep(l, it, drift.x, slop) } ?: 0f
            val down = pageScroll(l, drift.y)
            // A finger that has moved within the moment may be at rest the next: the rules are asked again then.
            val moving = drift != Offset.Zero
            if (across != 0f || down != 0f || moving) {
                withFrameNanos { }
                if (lift !== l) return
                trail.add(onScreen(l))
                val movedAcross = if (across != 0f) board?.scrollBy(across) ?: 0f else 0f
                val movedDown = if (down != 0f) page?.state?.scrollBy(down) ?: 0f else 0f
                // The page moved under a finger that did not: the finger is as far along the editor as the page moved
                // (which may be less than was asked, at its end), and the cap stays under it.
                if (movedDown != 0f) l.finger += Offset(0f, movedDown)
                if (movedAcross != 0f || movedDown != 0f) follow(l)
                if (movedAcross != 0f || movedDown != 0f || moving) continue
            }
            // Nothing to scroll, or the bar and the page are at their ends: the finger has to move first, or enough to arm the lift.
            snapshotFlow { Triple(l.finger, l.armed, lift === l) }.first { (finger, now, held) -> finger != at || now != armed || !held }
        }
    }

    /**
     * Where [l]'s finger, at [at] px of the editor, is on the screen, but for where the screen starts: its place in the
     * editor less how far the page is scrolled, which stays as it is while the page moves under a still finger.
     */
    private fun onScreen(l: Lift, at: Offset = l.finger) = Offset(at.x, at.y - (page?.state?.value ?: 0))

    private fun targetOf(l: Lift): BarDrop = onBar(l.middle)?.let { board?.target(l, it) } ?: BarDrop.Off

    /** Whether [l]'s middle is over the list's place. */
    private fun overZone(l: Lift): Boolean {
        val editor = editor?.takeIf { it.isAttached } ?: return false
        val zone = zone?.takeIf { it.isAttached } ?: return false
        return Rect(Offset.Zero, zone.size.toSize()).contains(zone.localPositionOf(editor, l.middle))
    }

    private fun follow(l: Lift) {
        if (!l.settled) return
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

    override fun drop(lift: KeyDrag.Lift): Feel {
        // The bar's only key stays on it (the core refuses): let go over the remove zone it goes back, and the hand is told no.
        val row = edit(lift) ?: return if (lift.removes) Feel.Remove else Feel.ThresholdOff
        save(row)
        return if (lift.removes) Feel.Remove else Feel.Confirm
    }

    override fun scrollStep(lift: KeyDrag.Lift, at: Offset, drift: Float, slop: Float): Float {
        // Held off the bar, or over a bar that shows all of its keys: nothing scrolls.
        if (lift.target == BarDrop.Off || scroll.maxValue == 0) return 0f
        // The row lies from its start, scrolled out of view, to its end: the bar scrolls no farther than either.
        return reorder.autoScroll(lift.armed, drift, slop, at.x, 0f, viewport, edge, step, 0f - scroll.value, viewport + (scroll.maxValue - scroll.value))
    }

    override suspend fun scrollBy(px: Float): Float = scroll.scrollBy(px)
}

/** How long the keys beside a slot take to slide aside, on a decelerating curve (the key bar's design, Motion). */
internal const val KeySlideMillis = 150

/**
 * Within this of an end of the bar a held key scrolls the bar, and within it of the top or the bottom of the page's
 * view the page (#392), by at most [KeyScrollStep] a frame, as the sidebar's rows do.
 */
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
 * (Move earlier, Move later) and [onRemove] as its actions; the key such an action last moved, or the one the focus
 * went to after a removal ([speech]), the bar scrolls into view.
 */
@Composable
internal fun OneRowPreview(
    board: OneRowBoard, drag: KeyDrag, keys: List<String>, radius: Dp, speech: EditorSpeech, modifier: Modifier = Modifier,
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
                            EditKey(key, i, shown.keys.size, lefts[i], slot = key == shown.slot, speech,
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
private fun BoxScope.ScrollFades(scroll: ScrollState, surface: Color = KeyCapColors.strip) {
    if (!scroll.canScrollBackward && !scroll.canScrollForward) return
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
    key: String, index: Int, count: Int, left: Int, slot: Boolean, speech: EditorSpeech,
    onStep: (later: Boolean) -> Boolean, onRemove: () -> Boolean,
) {
    val x by animateIntAsState(left, if (slot) snap() else tween(KeySlideMillis, easing = LinearOutSlowInEasing), label = "key place")
    val place = Modifier.offset { IntOffset(x, 0) }
    if (slot) return KeySlot(place.fillMaxSize())
    val shows = remember { BringIntoViewRequester() }
    val bringIntoView = speech.said?.takeIf { it.key == key }?.id
    LaunchedEffect(bringIntoView) {
        if (bringIntoView == null) return@LaunchedEffect
        // Once it has slid to its place.
        delay(KeySlideMillis.toLong())
        shows.bringIntoView()
    }
    // A move past an end is left out, as the sidebar leaves its rows'; and Remove from the bar's only key, which stays.
    val actions = listOfNotNull(
        if (index > 0) CustomAccessibilityAction(MoveEarlierAction) { onStep(false) } else null,
        if (index < count - 1) CustomAccessibilityAction(MoveLaterAction) { onStep(true) } else null,
        if (count > 1) CustomAccessibilityAction(RemoveKeyAction) { onRemove() } else null,
    )
    val name = LocalMacroKeys.current.macroLabel(key) ?: spokenKeyName(key)
    KeyFace(key, place.bringIntoViewRequester(shows).fillMaxSize().testTag(keyTestTag(key)).takesFocusAfterRemove(speech, key).clearAndSetSemantics {
        contentDescription = name
        customActions = actions
    })
}

/** A lifted key is this many times its size. */
private const val LiftScale = 1.08f

/**
 * The lifted key ([lift]), drawn over the editor where the finger holds it (board SetClosedKeyboardOneDrag): its cap
 * 1.08 times its size, a 2 dp outline 1 dp around it, of the accent, or of the red while [removing], and the canvas's
 * shadow (0 12 18, black at 65%), [capSize] px large. It is drawn inside the editor ([bounds], px), wherever the finger goes. A screen reader passes it by.
 */
@Composable
internal fun LiftedKey(lift: KeyDrag.Lift, removing: Boolean, bounds: Size, capSize: Size = lift.size) {
    val density = LocalDensity.current
    val c = VeloTheme.surface
    val outline = if (removing) c.dangerText else keyMark
    val line = VeloTheme.medium(2.dp)
    val around = VeloTheme.medium(1.dp)
    val corner = VeloTheme.medium(CapCorner)
    val shape = rounded(corner)
    val cap = with(density) { DpSize(capSize.width.toDp(), capSize.height.toDp()) }
    Box(
        Modifier.offset {
            // The whole of it stays inside the editor, its outline too: the group clips what is drawn past its border.
            val middle = lift.middle
            val reach = around.toPx() + line.toPx()
            val halfWide = capSize.width * LiftScale / 2 + reach
            val halfHigh = capSize.height * LiftScale / 2 + reach
            val x = if (bounds.width > 2 * halfWide) middle.x.coerceIn(halfWide, bounds.width - halfWide) else middle.x
            val y = if (bounds.height > 2 * halfHigh) middle.y.coerceIn(halfHigh, bounds.height - halfHigh) else middle.y
            IntOffset((x - capSize.width / 2).roundToInt(), (y - capSize.height / 2).roundToInt())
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

/** The ring sits outside the cap so neither the legend nor the face changes colour (#920). */
@Composable
internal fun OnBarRing(modifier: Modifier) {
    val corner = VeloTheme.medium(CapCorner)
    val accent = VeloTheme.colors.sheet.accent
    Box(modifier.drawBehind {
        val out = 1.dp.toPx()
        drawRoundRect(accent, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out),
            CornerRadius(corner.toPx() + out), Stroke(2.dp.toPx()))
    })
}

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
internal fun KeyMoveAnnouncement(speech: EditorSpeech) {
    val moved = speech.said ?: return
    val onClear = { if (speech.said?.id == moved.id) speech.said = null }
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
 * judged as the bar judges it ([keyBarOneRowFits], with the legends measured as it measures them). [content] gets
 * the layout with the sidebar closed and whether it varies at [besideWidth] with the sidebar beside the panes.
 */
@Composable
internal fun WithUsedLayout(keys: List<String>, barWidth: Int, besideWidth: Int = barWidth,
    content: @Composable (KeyBarLayout, Boolean) -> Unit,
) {
    val rules = LocalKeyLayoutRules.current
    val density = LocalDensity.current
    val window = LocalConfiguration.current
    val upright = window.screenHeightDp > window.screenWidthDp
    val metrics = keyBarMetrics(VeloTheme.uiSize, density.density)
    val capHeight = with(density) { VeloTheme.sizes.keyCap.roundToPx() }
    val legendRoom = keyLegendPadding()
    SubcomposeLayout { constraints ->
        val legends = subcompose(EditorSlot.Legends) {
            for (key in keys) KeyLegend(key, Color.Unspecified, Modifier.padding(horizontal = legendRoom))
        }
        val widths = legends.map { it.maxIntrinsicWidth(capHeight) }
        val fits = keyBarOneRowFits(widths, barWidth, metrics)
        val used = if (rules.usesGrid(upright, fits)) KeyBarLayout.TwoRows else KeyBarLayout.OneRow
        val varies = besideWidth != barWidth && rules.usesGrid(upright, keyBarOneRowFits(widths, besideWidth, metrics)) != (used == KeyBarLayout.TwoRows)
        val page = subcompose(EditorSlot.Keys) { content(used, varies) }.map { it.measure(constraints) }
        layout(page.maxOfOrNull { it.width } ?: constraints.minWidth, page.maxOfOrNull { it.height } ?: constraints.minHeight) {
            for (part in page) part.place(0, 0)
        }
    }
}

/**
 * The two-row grid under a [KeyDrag] (#383): the grid in use ([grid], the saved one or the one row split in half), how
 * its preview lies ([measured]), and the core's answer for each cell and each drop. The grid shows as it is while a key
 * is held, the lifted key's cell empty and the cell under it marked; a drop asks the core for the grid to save.
 */
@Stable
internal class GridBoard(val scroll: ScrollState) : KeyBoard {
    var rules: KeyLayoutRules = NativeKeyLayoutRules
    var reorder: ReorderRules = NativeReorderRules
    /** The one row, which the grid is derived from while none is saved. */
    var keys: List<String> = emptyList()
    /** The grid as saved; null while it is derived. */
    var saved: String? = null
    var grid: KeyGrid = KeyGrid.Empty
    var save: (String) -> Unit = {}

    // How the preview last laid the cells out: plain memory the gestures read.
    private var cellWidth = 0f
    private var cellHeight = 0f
    private var gap = 0f
    private var width = 0f
    private var viewport = 0f
    /** A cell's size as last laid out, for the lifted cap, which is drawn as large as the cells are while it is held. */
    private var cell by mutableStateOf(Size.Zero)
    /** The band at each end of the preview where a held key scrolls it, and the most it scrolls in a frame, px. */
    var edge = 0f
    var step = 0f

    /** The cells: [cellWidth] × [cellHeight] px, [gap] apart and from the strip's edges, on a strip [width] wide seen through [viewport] px. */
    fun measured(cellWidth: Float, cellHeight: Float, gap: Float, width: Float, viewport: Float) {
        this.cellWidth = cellWidth
        this.cellHeight = cellHeight
        this.gap = gap
        this.width = width
        this.viewport = viewport
        val size = Size(cellWidth, cellHeight)
        if (cell != size) cell = size
    }

    private fun middleOf(cell: GridCell) = Offset(gap + cell.column * (cellWidth + gap) + cellWidth / 2, gap + cell.row * (cellHeight + gap) + cellHeight / 2)

    // A lift adds the extra column, and the cells share the bar anew: the key's own cell is elsewhere than under the finger.
    override fun home(lift: KeyDrag.Lift): Offset? = (lift.origin as? KeyOrigin.Bar)?.let { middleOf(it.cell) }

    override fun liftedSize(lift: KeyDrag.Lift): Size? = cell.takeIf { it.width > 0f }

    // The strip moves under the preview's scroll as a whole, so its own px need none: the points come in px of the strip.
    private fun geometry(extra: Boolean) = BarGeometry(cellWidth, cellHeight, gap, gap, grid.columns, 2, 0f, width, extra)

    override fun keyAt(at: Offset): BarKey? {
        val cell = (rules.dropTarget(geometry(extra = false), at.x, at.y) as? BarDrop.OnCell)?.cell ?: return null
        val key = grid.at(cell) ?: return null
        val left = gap + cell.column * (cellWidth + gap)
        val top = gap + cell.row * (cellHeight + gap)
        return BarKey(key, cell, Rect(left, top, left + cellWidth, top + cellHeight))
    }

    // While a key is held the column past the last is offered, in both rows. A part of the strip scrolled out of the
    // preview's view is off the bar, as it is on the one row.
    override fun target(lift: KeyDrag.Lift, at: Offset): BarDrop =
        if (at.x - scroll.value !in 0f..viewport) BarDrop.Off else rules.dropTarget(geometry(extra = true), at.x, at.y)

    /** The cell a drop on [target] goes to: a cell of the grid, or one of the extra column, past the last. Null off the bar. */
    fun cellOf(target: BarDrop): GridCell? = when (target) {
        BarDrop.Off -> null
        is BarDrop.OnCell -> target.cell
        is BarDrop.Extra -> GridCell(target.row, grid.columns)
    }

    /** The grid a drop of [lift] where it is held would save; null when it changes nothing. */
    fun edit(lift: KeyDrag.Lift): String? {
        val to = cellOf(lift.target)
        return when (val origin = lift.origin) {
            is KeyOrigin.Bar -> when {
                to != null -> rules.gridMove(saved, keys, origin.cell, to)
                lift.overZone -> rules.gridRemove(saved, keys, lift.key)
                else -> null
            }
            KeyOrigin.List -> if (to == null) null else rules.gridPlace(saved, keys, lift.key, to)
        }
    }

    override fun drop(lift: KeyDrag.Lift): Feel {
        // The grid's only key stays on it (the core refuses): let go over the remove zone it goes back, and the hand is told no.
        val next = edit(lift) ?: return if (lift.removes) Feel.Remove else Feel.ThresholdOff
        save(next)
        return if (lift.removes) Feel.Remove else Feel.Confirm
    }

    override fun scrollStep(lift: KeyDrag.Lift, at: Offset, drift: Float, slop: Float): Float {
        // Held off the bar, or over a preview that shows the whole strip: nothing scrolls.
        if (lift.target == BarDrop.Off || scroll.maxValue == 0) return 0f
        // Along the preview's view: the strip lies from its start, scrolled out of view, to its end.
        return reorder.autoScroll(lift.armed, drift, slop, at.x - scroll.value, 0f, viewport, edge, step, 0f - scroll.value, width - scroll.value)
    }

    override suspend fun scrollBy(px: Float): Float = scroll.scrollBy(px)
}

private enum class GridSlot { Legends, Strip, Cells, Edge }

/** The grey of an empty cell's dashes and of the extra column's plus (the canvas's `#4A4D55` and `#8C8F94`). */
private val EmptyCellLine = Color(0xFF4A4D55)
private val ExtraColumnPlus = Color(0xFF8C8F94)

private val PlusIcon = lineIcon("Plus", "M12 5 V19 M5 12 H19", 2f)

/** How far past the strip, above and below, the line at the bar's edge runs (the canvas's 8). */
private val EdgeLineReach = 8.dp

/**
 * The two-row grid as the bar draws it, to edit (boards SetClosedKeyboardTwoStart to SetClosedKeyboardTwoChip): two
 * rows of cells at one width on a strip [barWidth] px wide, the width of the last screen that showed two rows. Columns
 * that do not fit that width at the least cap width make the strip wider: what is past [barWidth] is covered with
 * black at 55% behind a dashed line at that width, and a strip wider than the preview scrolls sideways. An empty cell
 * shows dashes. While a key is lifted its cell is empty, a column with a plus stands past the last, the key under it
 * is outlined (a drop swaps the two) and an empty cell or the extra column under it is marked (a drop moves it there).
 *
 * A screen reader finds the rows as a grid: each key by its name with [onStep] (Move up, down, left, right, those the
 * grid has room for) and [onRemove] as its actions, and each empty cell by its place.
 */
@Composable
internal fun GridEditorPreview(
    board: GridBoard, drag: KeyDrag, grid: KeyGrid, barWidth: Int, radius: Dp, speech: EditorSpeech, modifier: Modifier = Modifier,
    onStep: (key: String, move: GridMove) -> Boolean, onRemove: (String) -> Boolean,
) {
    val density = LocalDensity.current
    val (gap, floor) = keyBarMetrics(VeloTheme.uiSize, density.density)
    val capHeight = with(density) { VeloTheme.sizes.keyCap.roundToPx() }
    val legendRoom = keyLegendPadding()
    val lift = drag.lift
    // A key's cap keeps its node when the key changes rows, so that a screen reader's focus stays on a key its Move up
    // or Move down moved: a key is one movable content, whichever row draws it.
    val step by rememberUpdatedState(onStep)
    val remove by rememberUpdatedState(onRemove)
    // The grid's only key stays on the bar: it has no Remove.
    val only by rememberUpdatedState(grid.cells.count { it != null } == 1)
    val caps = remember { HashMap<String, @Composable (GridCell, Int, Boolean) -> Unit>() }
    fun cap(key: String) = caps.getOrPut(key) {
        movableContentOf { cell, columns, swaps -> GridKey(key, cell, columns, swaps, removable = !only, speech, { step(key, it) }, { remove(key) }) }
    }
    SideEffect { caps.keys.retainAll(grid.cells.filterNotNull().toSet()) }
    // The lifted key's cell shows empty while it is held; a key of the list held over the bar is measured with the grid's.
    val lifted = (lift?.origin as? KeyOrigin.Bar)?.cell
    val target = lift?.let { board.cellOf(it.target) }
    val legends = remember(grid, lift?.key) { (grid.cells.filterNotNull() + listOfNotNull(lift?.key)).distinct() }
    // The column past the last, offered while a key is held.
    val columns = grid.columns + if (lift != null) 1 else 0
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val viewport = constraints.maxWidth
        SubcomposeLayout(Modifier.testTag("keyboard-key-grid-editor").horizontalScroll(board.scroll)) { _ ->
            val need = subcompose(GridSlot.Legends) {
                for (key in legends) KeyLegend(key, Color.Unspecified, Modifier.padding(horizontal = legendRoom))
            }.map { it.maxIntrinsicWidth(capHeight) }
            val caps = keyCaps(need, floor, gap, barWidth - 2 * gap, columns = columns, rows = 2)
            val cells = caps.widths.sum() + gap * (columns - 1).coerceAtLeast(0)
            // The bar's width while its columns fit it; as wide as they need at their least width when they do not.
            val stripWidth = if (caps.scrolls) cells + 2 * gap else barWidth
            val stripHeight = 2 * capHeight + 3 * gap
            board.measured(if (columns == 0) floor.toFloat() else caps.widths.sum().toFloat() / columns, capHeight.toFloat(), gap.toFloat(), stripWidth.toFloat(), viewport.toFloat())
            val strip = subcompose(GridSlot.Strip) { KeyStrip(Modifier.testTag("keyboard-key-grid-strip").onGloballyPositioned { drag.bar = it }, radius) { } }
                .map { it.measure(Constraints.fixed(stripWidth, stripHeight)) }
            val rows = subcompose(GridSlot.Cells) {
                GridRows(caps.widths, gap, capHeight, grid.columns) { row ->
                    for (column in 0 until columns) {
                        val cell = GridCell(row, column)
                        val key = if (cell == lifted) null else grid.at(cell)
                        val under = lift != null && cell == target
                        when {
                            // A key held from the list over its own cell would change nothing there: no outline.
                            key != null -> cap(key)(cell, grid.columns, under && key != lift?.key)
                            column >= grid.columns -> key(column) { ExtraCell(marked = under) }
                            else -> key(column) { EmptyCell(cell, marked = under) }
                        }
                    }
                }
            }.map { it.measure(Constraints.fixed(cells, 2 * capHeight + gap)) }
            val edge = subcompose(GridSlot.Edge) { if (stripWidth > barWidth) BarEdge(radius) }
            val reach = EdgeLineReach.roundToPx()
            val past = edge.map { it.measure(Constraints.fixed(stripWidth - barWidth, stripHeight + 2 * reach)) }
            layout(maxOf(stripWidth, viewport), stripHeight) {
                for (part in strip) part.place(0, 0)
                for (part in rows) part.place(gap, gap)
                for (part in past) part.place(barWidth, -reach)
            }
        }
        // The strip scrolls on the panes' black: its ends fade into that.
        ScrollFades(board.scroll, VeloTheme.colors.backdrop.surface)
    }
}

/**
 * The grid's two rows ([cell] draws row 0 and row 1, a node for each column), [widths] wide and [gap] apart, as a grid
 * a screen reader can count: each row is a node of its own, since Compose sets a direct child's place in a collection
 * by itself.
 */
@Composable
private fun GridRows(widths: List<Int>, gap: Int, capHeight: Int, columns: Int, cell: @Composable (row: Int) -> Unit) {
    Layout(
        content = {
            for (row in 0..1) {
                Layout({ cell(row) }, Modifier.testTag("keyboard-grid-row-${row + 1}").semantics { }) { measurables, _ ->
                    val caps = measurables.mapIndexed { i, it -> it.measure(Constraints.fixed(widths[i], capHeight)) }
                    val lefts = widths.runningFold(0) { left, width -> left + width + gap }
                    layout((lefts.last() - gap).coerceAtLeast(0), capHeight) { caps.forEachIndexed { i, cap -> cap.place(lefts[i], 0) } }
                }
            }
        },
        modifier = Modifier.semantics { collectionInfo = CollectionInfo(rowCount = 2, columnCount = columns) },
    ) { measurables, constraints ->
        val rows = measurables.map { it.measure(Constraints.fixed(constraints.maxWidth, capHeight)) }
        layout(constraints.maxWidth, 2 * capHeight + gap) { rows.forEachIndexed { i, row -> row.place(0, i * (capHeight + gap)) } }
    }
}

/**
 * A key of the two-row preview in [cell]: its cap, with a 2 dp outline of the mark while a held key is over it and a
 * drop would swap the two ([swaps]). Not a button: a screen reader hears its name and finds its moves among its
 * actions, those the grid of [columns] has a cell for, and Remove while it is [removable] (the grid's only key stays).
 */
@Composable
private fun GridKey(
    key: String, cell: GridCell, columns: Int, swaps: Boolean, removable: Boolean, speech: EditorSpeech, onStep: (GridMove) -> Boolean, onRemove: () -> Boolean,
) {
    val line = VeloTheme.medium(2.dp)
    val around = VeloTheme.medium(1.dp)
    val corner = VeloTheme.medium(CapCorner)
    val shows = remember { BringIntoViewRequester() }
    val bringIntoView = speech.said?.takeIf { it.key == key }?.id
    LaunchedEffect(bringIntoView) { if (bringIntoView != null) shows.bringIntoView() }
    val actions = listOfNotNull(
        GridMove.Up.takeIf { cell.row > 0 }, GridMove.Down.takeIf { cell.row < 1 },
        GridMove.Left.takeIf { cell.column > 0 }, GridMove.Right.takeIf { cell.column < columns - 1 },
    ).map { move -> CustomAccessibilityAction(gridMoveAction(move)) { onStep(move) } } +
        listOfNotNull(if (removable) CustomAccessibilityAction(RemoveKeyAction) { onRemove() } else null)
    // The outline is a node of its own around the cap, so that the cap keeps its own tag.
    Box(Modifier.fillMaxSize().then(if (swaps) Modifier.testTag("keyboard-grid-swap").drawWithContent {
        drawContent()
        val out = around.toPx() + line.toPx() / 2
        drawRoundRect(KeyCapColors.mark, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), CornerRadius(corner.toPx() + out), Stroke(line.toPx()))
    } else Modifier)) {
        val name = LocalMacroKeys.current.macroLabel(key) ?: spokenKeyName(key)
        KeyFace(key, Modifier.bringIntoViewRequester(shows).fillMaxSize().testTag(keyTestTag(key)).takesFocusAfterRemove(speech, key)
            .clearAndSetSemantics {
                contentDescription = name
                collectionItemInfo = CollectionItemInfo(cell.row, 1, cell.column, 1)
                customActions = actions
            })
    }
}

/**
 * An empty cell of the two-row preview: dashes of the grey, or of the mark on 14% of it
 * while a held key is over it ([marked]). A screen reader reads its place.
 */
@Composable
private fun EmptyCell(cell: GridCell, marked: Boolean) {
    val line = VeloTheme.medium(DashLine)
    val corner = VeloTheme.medium(CapCorner)
    Box(Modifier.fillMaxSize().testTag(if (marked) "keyboard-key-slot" else "keyboard-grid-empty-${cell.row + 1}-${cell.column + 1}")
        .semantics {
            contentDescription = emptyCellNote(cell)
            collectionItemInfo = CollectionItemInfo(cell.row, 1, cell.column, 1)
        }
        .drawBehind {
            if (marked) dashedBox(KeyCapColors.mark, line.toPx(), corner.toPx(), KeyCapColors.mark.copy(alpha = 0.14f))
            else dashedBox(EmptyCellLine, line.toPx(), corner.toPx())
        })
}

/** A cell of the column past the last, offered while a key is held: dashes and a plus, in the mark's colour while the key is over it ([marked]). A screen reader passes it by. */
@Composable
private fun ExtraCell(marked: Boolean) {
    val line = VeloTheme.medium(DashLine)
    val corner = VeloTheme.medium(CapCorner)
    Box(Modifier.fillMaxSize().testTag(if (marked) "keyboard-key-slot" else "keyboard-grid-extra").clearAndSetSemantics { }
        .drawBehind {
            if (marked) dashedBox(KeyCapColors.mark, line.toPx(), corner.toPx(), KeyCapColors.mark.copy(alpha = 0.14f))
            else dashedBox(EmptyCellLine, line.toPx(), corner.toPx())
        }, contentAlignment = Alignment.Center) {
        Icon(PlusIcon, null, Modifier.size(VeloTheme.medium(16.dp)), tint = if (marked) KeyCapColors.mark else ExtraColumnPlus)
    }
}

/**
 * What lies past the bar's width on a strip made wider: black at 55% over the columns the screen would not show at
 * once, rounded as the strip's end is, behind a 2 dp dashed line of the mark at the bar's edge that runs past the
 * strip above and below. A screen reader passes it by.
 */
@Composable
private fun BarEdge(radius: Dp) {
    val line = VeloTheme.medium(2.dp)
    val reach = EdgeLineReach
    Box(Modifier.testTag("keyboard-grid-edge").clearAndSetSemantics { }.drawBehind {
        val over = reach.toPx()
        val corner = CornerRadius(radius.toPx())
        // The strip's part: its end rounded, its start square at the bar's edge.
        val shade = Path().apply {
            addRoundRect(RoundRect(Rect(0f, over, size.width, size.height - over), topLeft = CornerRadius.Zero, topRight = corner, bottomRight = corner, bottomLeft = CornerRadius.Zero))
        }
        drawPath(shade, Color.Black.copy(alpha = 0.55f))
        val width = line.toPx()
        // Astride the bar's edge, as the canvas draws it.
        drawLine(KeyCapColors.mark, Offset(0f, 0f), Offset(0f, size.height), width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3 * width, 3 * width)))
    })
}
