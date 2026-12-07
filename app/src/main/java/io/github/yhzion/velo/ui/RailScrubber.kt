package io.github.yhzion.velo.ui

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.theme.TabTile
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.tileBrand
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * A window the rail's wheel turns past: its tab's [id], the [name] the sidebar shows, and the icon its tile shows
 * ([icon]: [TabActivity.icon], the agent a report names, else the program). The wheel walks every tab of every session
 * of every connected remote (#510): the tab is of the session [session] on the remote whose row id is [remote]
 * ([GlobalSlot]), and [group] numbers its session in the order, so that two windows of one group are tabs of one
 * session. [sessionName] and [remoteName] are what a screen reader calls them; empty, it names the tab alone.
 */
internal data class WheelWindow(
    val id: String, val name: String, val icon: String?,
    val remote: String = "", val session: String = "", val group: Int = 0,
    val sessionName: String = "", val remoteName: String = "",
) {
    /** The place of the order it stands for. */
    val slot: GlobalSlot get() = GlobalSlot(remote, session, id, group)

    /** What tells it from the windows of other sessions and remotes, whose tabs may have the same id: the rail counts by it. */
    val key: String get() = "$remote\u0000$session\u0000$id"
}

/**
 * The wheel's windows for the selected session's tabs, in [UiState.windows]' order. Each tile is the tab's activity's
 * icon, as the sidebar row's: the agent a report names, else the program ([ActivityReadState.activity]). They are of
 * the session [UiState.session] on the remote [remote], named [remoteName] for a screen reader, in the order's group [group].
 */
internal fun wheelWindows(state: UiState, reads: ActivityReadState, connected: Boolean, remote: String = "", group: Int = 0,
    remoteName: String = ""): List<WheelWindow> {
    val session = state.session.orEmpty()
    val sessionName = if (remoteName.isEmpty()) "" else state.sessions.firstOrNull { it.id == session }?.label?.ifEmpty { "Session" } ?: "Session"
    return state.windows.map { w ->
        val row = w.row(state, session, w.id == state.window)
        WheelWindow(w.id, row.name, reads.activity(row, connected).icon, remote, session, group, sessionName, remoteName)
    }
}

/**
 * The wheel's windows for every tab of [order] (#510), the order of every session of every connected remote without
 * New Tab cards: the shown session's tabs as [wheelWindows] makes them of [state], the state of the active remote
 * [active] (named [activeName]), and the other places as [other] makes them, null for one it cannot name (its remote
 * or its tab went). An order that does not hold the shown session (the core gave none, its tabs are not known yet)
 * gives the shown session's windows alone, as the wheel was before.
 */
internal fun globalWheelWindows(
    order: GlobalOrder, active: String?, activeName: String, state: UiState, reads: ActivityReadState, connected: Boolean,
    other: (GlobalSlot) -> WheelWindow?,
): List<WheelWindow> {
    val places = orderPlaces(GlobalOrder(order.slots.filter { it.tab != null }, -1), active, state.session, state.windows.size)
    val own = wheelWindows(state, reads, connected, active.orEmpty(), places.group, if (places.before.isEmpty() && places.after.isEmpty()) "" else activeName)
    if (places.before.isEmpty() && places.after.isEmpty()) return own
    return places.before.mapNotNull(other) + own + places.after.mapNotNull(other)
}

/**
 * The wheel's places for every tab of [order] without any name (#525): the same places [globalWheelWindows] makes,
 * as [GlobalSlot]s. The rail's counter and its shown place are derived from these and from the state without the
 * titles: they count places, so a title an agent changes builds none of them again.
 */
internal fun globalWheelSlots(order: GlobalOrder, active: String?, steady: UiState): List<GlobalSlot> {
    val places = orderPlaces(GlobalOrder(order.slots.filter { it.tab != null }, -1), active, steady.session, steady.windows.size)
    val remote = active.orEmpty()
    val session = steady.session.orEmpty()
    val own = steady.windows.map { GlobalSlot(remote, session, it.id, places.group) }
    if (places.before.isEmpty() && places.after.isEmpty()) return own
    return places.before + own + places.after
}

/**
 * The wheel's window that stands for the place [slot] names while the wheel is closed (#525): the place alone, with
 * no name and no tile. A closed wheel shows no title of another session's tab: its name and tile are built when the
 * wheel opens ([globalWheelWindows]), so nothing while it is closed reads a state of its remote.
 */
internal fun otherWheelPlace(slot: GlobalSlot): WheelWindow? =
    slot.tab?.let { WheelWindow(it, "", null, slot.remote, slot.session, slot.group) }

/**
 * The wheel's drum in the order of the overview's [slots] ([OverviewState.openWheel]), each one the window of [windows]
 * that stands for it, found by its key (#525), or a window with no name for one that has none.
 */
internal fun drumWindows(slots: List<GlobalSlot>, windows: List<WheelWindow>): List<WheelWindow> {
    val byKey = windows.associateBy(WheelWindow::key)
    return slots.map { slot -> byKey[slot.key] ?: WheelWindow(slot.tab.orEmpty(), "", null, slot.remote, slot.session, slot.group) }
}

/** Whether a divider stands between the window at [index] of [windows] and the one after it: they are of two sessions (#510). */
internal fun dividerAfter(windows: List<WheelWindow>, index: Int): Boolean {
    val here = windows.getOrNull(index) ?: return false
    val next = windows.getOrNull(index + 1) ?: return false
    return here.group != next.group || here.remote != next.remote || here.session != next.session
}

/** What a screen reader calls the strip. */
internal const val WheelName = "Windows"

/** How long the strip's scroll samples are kept, in ms: a long drag collects no more, and the fling's speed is read from the last of them (#384). */
internal const val ScrollSampleKeepMs = 130L

// The rail's drum of titles. derived: the mockup the owner chose (v2).
/** One title's height on the drum. */
internal val TitleHeight = 50.dp
/** A title's tile, the caption's 18 at the drum's own fixed size: two lines of name fit under it in [TitleHeight]. */
private val TitleTile = CaptionTile.dp
/** The eye's distance from the drum's front title: titles turned away are drawn smaller. */
private val TitleEye = 240.dp
/** The lens behind the front title. */
private val LensHeight = 58.dp
private val LensInset = 6.dp
private val LensCorner = 18.dp
/** The marks at the strip's sides, level with the lens. */
private val NotchWidth = 3.dp
private val NotchHeight = 14.dp
/** The ring that fills while a press becomes a long press. */
private val ChargeRadius = 22.dp
private val ChargeStroke = 3.dp
/** Room kept under the drum, empty since the count of windows moved to the tab counter under the strip. */
private val CountRoom = 26.dp
/** The divider between the titles of two sessions (#510): a hairline, short of the strip's sides. */
private val DividerHeight = 1.5.dp
private val DividerInset = 10.dp
/** How far outside the lens's edge a divider under the lens stands. */
private val DividerGap = 2.dp
/** The ridges at the strip's sides: four to a title, the title's own one longer. */
private const val RidgesPerTitle = 4
private val RidgeInset = 4.dp
private val RidgeLong = 6.dp
private val RidgeShort = 4.dp

/**
 * The rail's free strip, between the keyboard and the keep-screen-on buttons (#304). A plain drag on it scrolls the
 * pane [pane] names, as a finger on the pane would ([onScroll], in px); let go at a flick, that pane keeps the
 * finger's speed and coasts (#384): a press on the strip catches it before anything else, it starts only while
 * [pressed] says no finger is down anywhere in the workspace, any new touch in the workspace ([touchEpoch]) ends
 * it, and a pane that has gone ends it ([onScroll] says so when it takes no scroll).
 * A long press turns it into a wheel of the [windows], every tab of every session of every connected remote (#510), the
 * one at [shown] in front: [onOpen] opens the overview as the wheel's drum and gives its windows in the drum's order,
 * which the wheel counts by (null when the overview could not open), the strip shows the window titles on a drum of its
 * own with a divider between the titles of two sessions, each window turned past is felt as [feel] says of the two
 * windows' groups ([passFeedback]: a tick inside a session, a distinct tick into another), and [onTurn] follows the
 * wheel's position and the window in front. Turning sends nothing. Let go, the window in front is [onPick]ed, which
 * says whether it shows another tab (felt as done). A screen reader moves the wheel as a slider, and its window is
 * [onSelect]ed at once.
 *
 * [scrolls]: a pane can be scrolled. [turns]: the wheel may open. Both are read when a finger goes down.
 *
 * [onDoubleTap]: while it is given (the Dynamic rail's switch action is the double tap, #300), every touch on the
 * strip is also told to a judge [tapJudge] makes, which only watches ([watchDoubleTaps]): a clean double tap calls
 * it, and the scroll, its coast and the wheel run as they do without it. The judge is let go when it is taken away.
 */
@Composable
internal fun RailScrubber(
    windows: List<WheelWindow>, shown: Int, scrolls: Boolean, turns: Boolean, haptics: Boolean,
    pane: () -> String?, touchEpoch: () -> Int, pressed: () -> Boolean,
    onScroll: (block: String?, dy: Float) -> Boolean, onOpen: () -> List<WheelWindow>?, onTurn: (position: Float, front: Int) -> Unit,
    onPick: (WheelWindow) -> Boolean, onSelect: (WheelWindow) -> Unit, modifier: Modifier = Modifier,
    onDoubleTap: (() -> Unit)? = null, tapJudge: () -> RailTapJudge = ::NativeRailTapJudge,
    feel: (fromGroup: Int, toGroup: Int) -> PassFeel = ::groupFeel,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val colors = VeloTheme.surface
    val scope = rememberCoroutineScope()
    val windowsNow by rememberUpdatedState(windows)
    val shownNow by rememberUpdatedState(shown)
    val scrollsNow by rememberUpdatedState(scrolls)
    val turnsNow by rememberUpdatedState(turns)
    val hapticsNow by rememberUpdatedState(haptics)
    val scrollNow by rememberUpdatedState(onScroll)
    val paneNow by rememberUpdatedState(pane)
    val epochNow by rememberUpdatedState(touchEpoch)
    val pressedNow by rememberUpdatedState(pressed)
    val openNow by rememberUpdatedState(onOpen)
    val turnNow by rememberUpdatedState(onTurn)
    val pickNow by rememberUpdatedState(onPick)
    val feelNow by rememberUpdatedState(feel)
    val doubleTapNow by rememberUpdatedState(onDoubleTap)
    // The double tap's judge, only while the double tap moves the rail: the core holds its state until it is let go,
    // when the composition forgets it or abandons it before it is applied ([HeldRailTapJudge]).
    val judge = remember(onDoubleTap != null) { if (onDoubleTap != null) HeldRailTapJudge(tapJudge()) else null }?.judge
    // The system's distance between the two taps' presses, px (Compose's own configuration has none).
    val doubleTapSlop = remember(view, density.density) { android.view.ViewConfiguration.get(view.context).scaledDoubleTapSlop.toFloat() }

    /** The wheel while a finger holds it and until it rests; null otherwise. */
    var wheel by remember { mutableStateOf<WindowWheel?>(null) }
    /** The pane's scroll fling a flick on the strip left; null while none runs. */
    var fling by remember { mutableStateOf<ScrollFling?>(null) }
    /** The pane the fling scrolls, captured when it began: a change of focus never redirects it. */
    var flingBlock by remember { mutableStateOf<String?>(null) }
    /** The touch count when the fling began, read where it began: any finger that lands after it ends the fling. */
    var flingEpoch by remember { mutableIntStateOf(0) }
    /** The windows the wheel was opened on: the list may change under the finger, the wheel does not. */
    var turned by remember { mutableStateOf<List<WheelWindow>>(emptyList()) }
    var position by remember { mutableFloatStateOf(0f) }
    /** The window in front, the one a let go wheel picks ([WindowWheel.index]): what the strip shows as in front. */
    var front by remember { mutableIntStateOf(0) }
    /** How far the titles are out of the strip; the lens springs past 1 as it opens. */
    val open = remember { Animatable(0f) }
    /** The drum's middle in the strip, px: where the long press was. NaN: the strip's middle. */
    var centre by remember { mutableFloatStateOf(Float.NaN) }
    /** The angle of the ridges at the strip's sides, degrees: they roll with a scroll and turn with the wheel. */
    var ridges by remember { mutableFloatStateOf(0f) }
    var scrolling by remember { mutableStateOf(false) }
    var pressY by remember { mutableFloatStateOf(0f) }
    var pressAt by remember { mutableLongStateOf(0L) }
    var pressing by remember { mutableStateOf(false) }
    var longPress by remember { mutableLongStateOf(400L) }
    var charge by remember { mutableFloatStateOf(0f) }
    /** The light of the last tick, 1 when it is felt. */
    val flash = remember { Animatable(0f) }
    var flashEnd by remember { mutableStateOf(false) }
    /** Ticks waiting to be felt, each its haptic constant. */
    val ticks = remember { Channel<Int>(Channel.UNLIMITED) }
    var stripHeight by remember { mutableIntStateOf(0) }

    val titleHeight = with(density) { TitleHeight.toPx() }
    // A title's drum: one title's height between two titles WheelTitleAngle apart.
    val radius = titleHeight / (2f * kotlin.math.tan(Math.toRadians(WheelTitleAngle / 2.0)).toFloat())
    val eye = with(density) { TitleEye.toPx() }

    // Ticks are felt one after another, no closer than WheelTickGapMs: a frame that turned the wheel past two windows
    // gives two ticks, not one buzz.
    LaunchedEffect(ticks) {
        for (feedback in ticks) {
            if (hapticsNow) view.performHapticFeedback(feedback)
            flashEnd = false
            launch { flash.snapTo(1f); flash.animateTo(0f, tween(170)) }
            delay(WheelTickGapMs)
        }
    }
    // The ring fills while a press may become a long press.
    LaunchedEffect(pressing) {
        if (!pressing) {
            charge = 0f
            return@LaunchedEffect
        }
        while (true) {
            withFrameMillis { }
            charge = pressCharge(SystemClock.uptimeMillis() - pressAt, longPress)
        }
    }
    // The wheel turns toward the finger frame by frame, no faster than WheelMaxSpeed; each window it passes is felt:
    // a tick within its session, a distinct tick into another session or remote (#510).
    LaunchedEffect(wheel) {
        val w = wheel ?: return@LaunchedEffect
        val start = w.position
        val base = ridges
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val from = w.index
            val passed = w.advance((now - last) / 1e9f)
            last = now
            val drum = turned
            val way = sign((w.index - from).toFloat()).toInt()
            for (k in 0 until passed) {
                val was = drum.getOrNull(from + k * way)
                val next = drum.getOrNull(from + (k + 1) * way)
                val pass = if (was != null && next != null) feelNow(was.group, next.group) else PassFeel.Tick
                ticks.trySend(passFeedback(pass, Build.VERSION.SDK_INT))
            }
            position = w.position
            front = w.index
            ridges = base + (w.position - start) * WheelTitleAngle
            turnNow(w.position, w.index)
            if (w.resting) break
        }
    }

    /** The pane [block]'s terminal moves by [dy], the knurl turning with it; false when the pane took no scroll. */
    fun scrollStep(block: String?, dy: Float): Boolean {
        if (!scrollNow(block, dy)) return false
        ridges -= Math.toDegrees((dy / (radius * 1.05f)).toDouble()).toFloat()
        return true
    }

    // A fling the strip let go: the pane it began for keeps the finger's speed frame by frame, the knurl turning
    // with it as for a drag, until the fling stops. A new touch anywhere in the workspace ends it before another
    // step, and so does a pane that has gone; a press on the strip catches it before anything else.
    LaunchedEffect(fling) {
        val f = fling ?: return@LaunchedEffect
        val block = flingBlock
        val epoch = flingEpoch
        var last = withFrameNanos { it }
        while (f.moving) {
            val now = withFrameNanos { it }
            val dt = (now - last) / 1e9f
            last = now
            if (epochNow() != epoch) break
            val dy = f.step(dt).second
            if (dy != 0f && !scrollStep(block, dy)) break
        }
        if (fling === f) fling = null
    }

    val count = turned.size
    val shownAt = shown.takeIf { it in windows.indices } ?: -1
    val canTurnAloud = turns && windows.size >= 2 && shownAt >= 0

    Box(
        modifier.fillMaxWidth().clipToBounds().onSizeChanged { stripHeight = it.height }
            // A slider of the session's windows for a screen reader; without windows to turn to, nothing to read.
            .then(if (canTurnAloud) Modifier.semantics {
                contentDescription = WheelName
                progressBarRangeInfo = ProgressBarRangeInfo((shownAt + 1).toFloat(), 1f..windows.size.toFloat(), steps = (windows.size - 2).coerceAtLeast(0))
                stateDescription = wheelValueText(windows[shownAt], shownAt, windows.size)
                setProgress { value ->
                    val at = wheelStepTo(shownAt, value, windows.size)
                    if (at != shownAt) onSelect(windows[at])
                    true
                }
            } else Modifier.clearAndSetSemantics {})
            // Its sizes are the density's: another density (a fold, a display size) starts the gestures again.
            .pointerInput(density.density) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // A fling the strip let go: the press catches it before anything else.
                    if (fling != null) fling = null
                    val canScroll = scrollsNow
                    val list = windowsNow
                    val canTurn = turnsNow && list.size >= 2 && wheel == null
                    if (!canScroll && !canTurn) return@awaitEachGesture
                    val slop = viewConfiguration.touchSlop
                    longPress = viewConfiguration.longPressTimeoutMillis
                    pressY = down.position.y
                    pressAt = down.uptimeMillis
                    pressing = canTurn
                    var moved: PointerInputChange? = null
                    val decided = withTimeoutOrNull(if (canTurn) longPress else Long.MAX_VALUE) {
                        var finger = StripFinger.Holding
                        while (finger == StripFinger.Holding) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            finger = if (change == null) StripFinger.Gone else stripFinger(change.position.x - down.position.x,
                                change.position.y - down.position.y, slop, change.pressed, event.changes.count { it.pressed })
                            if (finger == StripFinger.Scrolls) moved = change
                        }
                        finger
                    }
                    pressing = false
                    val first = moved
                    if (decided == StripFinger.Scrolls && canScroll && first != null) {
                        // A plain drag: the pane's terminal moves with the finger from where the slop ended.
                        // Only the travel down or up past the slop: a finger that went sideways first does not jump back.
                        val travel = first.position.y - down.position.y
                        first.consume()
                        scrolling = true
                        // The pane the drag and its coast are for: a change of focus under them never redirects either.
                        val block = paneNow()
                        // The places the finger scrolled to, in px as it moved it: its speed as it lifts is read from them.
                        val sSamples = ArrayList<ScrollSample>()
                        var place = 0f
                        if (abs(travel) > slop) {
                            val d = travel - sign(travel) * slop
                            scrollStep(block, d)
                            place += d
                        }
                        sSamples.add(ScrollSample(first.uptimeMillis, place))
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val cancelled = change.isConsumed
                            change.consume()
                            if (!change.pressed) {
                                // Lifted: the pane keeps the finger's speed and coasts, only while no finger is
                                // pressed anywhere in the workspace ([pressedNow]) — the root sees every pointer,
                                // the strip only its own, so one that took the touch over in the panes would
                                // otherwise be invisible here. A finger that tapped and lifted before this one
                                // allows the coast; a cancelled pointer (a palm, a system gesture) flings nothing.
                                val v = if (cancelled || pressedNow()) 0f else flingVelocity(sSamples, change.uptimeMillis)
                                val f = ScrollFling(0f, v, density.density)
                                if (f.moving) {
                                    flingBlock = block
                                    flingEpoch = epochNow()
                                    fling = f
                                }
                                break
                            }
                            val dy = change.position.y - change.previousPosition.y
                            if (dy != 0f) {
                                scrollStep(block, dy)
                                place += dy
                            }
                            sSamples.add(ScrollSample(change.uptimeMillis, place))
                            while (sSamples.isNotEmpty() && change.uptimeMillis - sSamples.first().at > ScrollSampleKeepMs) sSamples.removeAt(0)
                        }
                        scrolling = false
                        return@awaitEachGesture
                    }
                    if (decided != null || !canTurn) return@awaitEachGesture
                    // A long press: the wheel, opened on the window shown now, counting the windows in the drum's order.
                    val drum = openNow() ?: return@awaitEachGesture
                    if (drum.isEmpty()) return@awaitEachGesture
                    if (hapticsNow) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val shownWindow = list.getOrNull(shownNow)
                    val start = drum.indexOfFirst { shownWindow != null && it.key == shownWindow.key }.coerceAtLeast(0)
                    val w = WindowWheel(drum.size, start)
                    turned = drum
                    position = start.toFloat()
                    front = start
                    val room = radius + titleHeight
                    val bottom = size.height - with(density) { CountRoom.toPx() }
                    centre = if (bottom - room < room) bottom / 2 else pressY.coerceIn(room, bottom - room)
                    wheel = w
                    scope.launch { open.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 520f)) }
                    val detent = with(density) { WheelDetentDp.dp.toPx() }
                    var speed = 0f
                    var lastAt = down.uptimeMillis
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        val dy = change.position.y - change.previousPosition.y
                        val dt = (change.uptimeMillis - lastAt).coerceAtLeast(1L)
                        lastAt = change.uptimeMillis
                        speed = speed * 0.7f + 0.3f * abs(dy) / density.density / dt
                        // Up is the next window: the titles move with the finger.
                        if (w.drag(-dy / detent * wheelGain(speed)) == WheelTick.End) {
                            wheelEndFeedback(Build.VERSION.SDK_INT)?.let { if (hapticsNow) view.performHapticFeedback(it) }
                            flashEnd = true
                            scope.launch { flash.snapTo(1f); flash.animateTo(0f, tween(260)) }
                        }
                    }
                    w.release()
                    // Letting go on another tab is felt as done once that tab is asked for; on the shown one, or one that
                    // went while the wheel turned, nothing is.
                    if (pickNow(drum[w.index]) && hapticsNow) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    scope.launch {
                        open.animateTo(0f, tween(240))
                        if (wheel === w) {
                            wheel = null
                            centre = Float.NaN
                        }
                    }
                }
            }
            // After the strip's own gestures, so that taking the double tap away or giving it leaves theirs in place.
            .then(if (judge == null) Modifier else Modifier.pointerInput(judge, density.density, doubleTapSlop) {
                watchDoubleTaps(judge, doubleTapSlop) { doubleTapNow?.invoke() }
            }),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val bottom = size.height - CountRoom.toPx()
            val middle = if (centre.isNaN()) bottom / 2 else centre
            val shown = open.value
            drawRidges(ridges, middle, radius * 1.05f, eye, bottom, glow = 0.22f + 0.32f * shown.coerceIn(0f, 1f) + if (scrolling) 0.22f else 0f,
                ink = colors.text)
            // The drum draws only while it stands whole where it was pressed, judged against the strip's height
            // as it is now: the strip grows when the wheel opens (the keyboard button gives way) and the middle
            // stays where the press put it (#536).
            if (shown > 0.001f && drumStands(middle, size.height)) {
                // The lens behind the front title springs out of the press.
                val k = shown
                val w = (size.width - 2 * LensInset.toPx()) * (0.5f + 0.5f * k)
                val h = LensHeight.toPx() * (0.35f + 0.65f * k)
                val a = (k * 1.2f).coerceIn(0f, 1f)
                val topLeft = Offset((size.width - w) / 2, middle - h / 2)
                drawRoundRect(colors.glassSelected.copy(alpha = a), topLeft, Size(w, h), CornerRadius(LensCorner.toPx()))
                drawRoundRect(colors.glassEdge.copy(alpha = a), topLeft, Size(w, h), CornerRadius(LensCorner.toPx()), style = Stroke(0.65.dp.toPx()))
                val light = if (flashEnd) colors.danger else colors.accent
                if (flash.value > 0f) drawRoundRect(light.copy(alpha = 0.9f * flash.value * a), topLeft, Size(w, h), CornerRadius(LensCorner.toPx()),
                    style = Stroke(1.5.dp.toPx()))
                val notch = (if (flash.value > 0f) light else colors.disabled).copy(alpha = 0.9f * a)
                val nh = NotchHeight.toPx() * (1f + 0.7f * flash.value)
                drawRoundRect(notch, Offset(0f, middle - nh / 2), Size(NotchWidth.toPx(), nh), CornerRadius(NotchWidth.toPx() / 2))
                drawRoundRect(notch, Offset(size.width - NotchWidth.toPx(), middle - nh / 2), Size(NotchWidth.toPx(), nh), CornerRadius(NotchWidth.toPx() / 2))
            }
            if (charge > 0f) {
                // The ring that fills while the press becomes a long press.
                val r = ChargeRadius.toPx()
                val at = Offset(size.width / 2, chargeCentre(pressY, size.height, r))
                val a = (charge * 4f).coerceIn(0f, 1f)
                drawCircle(colors.text.copy(alpha = 0.14f * a), r, at, style = Stroke(ChargeStroke.toPx()))
                drawArc(colors.accent.copy(alpha = a), -90f, 360f * charge, false, Offset(at.x - r, at.y - r), Size(2 * r, 2 * r),
                    style = Stroke(ChargeStroke.toPx(), cap = StrokeCap.Round))
            }
        }
        // The drum's titles and dividers, in one box over the strip, drawn only while the drum stands whole where
        // it was pressed: judged once here for all of them, by this box's own height in the same frame the Canvas
        // judges the lens by its own (#536). A guard on a title's own layer would read a height of its own — the
        // stripHeight a frame behind the draw, or the layer's 50 dp — and could leave a frame where the lens goes
        // and the titles stay.
        Box(Modifier.matchParentSize().drawWithContent {
            // The drum's middle, as the Canvas takes it: fixed at the long press, unset while the wheel is closed.
            val middle = if (centre.isNaN()) (size.height - CountRoom.toPx()) / 2 else centre
            if (drumStands(middle, size.height)) drawContent()
        }) {
            // The titles on the strip's own drum, turned in the draw phase: only a new front recomposes them.
            if (wheel != null) for (i in drumTitleRange(front, count)) {
                val window = turned[i]
                // Between the titles of two sessions, a divider, on the drum halfway between them (#510).
                if (dividerAfter(turned, i)) key(window.key, "divider") {
                    Box(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth().height(DividerHeight).padding(horizontal = DividerInset).graphicsLayer {
                                val o = open.value.coerceIn(0f, 1f)
                                val angle = drumDividerAngle(i, position, o)
                                val rad = Math.toRadians(angle.toDouble())
                                val c = cos(rad).toFloat()
                                val depth = eye / (eye - radius * (c - 1f))
                                val middle = if (centre.isNaN()) (stripHeight - CountRoom.toPx()) / 2 else centre
                                // Never across the lens: under it, on the lens's edge on its side.
                                val edge = LensHeight.toPx() * (0.35f + 0.65f * o) / 2 + DividerGap.toPx()
                                translationY = middle - size.height / 2 + drumDividerOffset(radius * sin(rad).toFloat() * depth, edge)
                                rotationX = -angle
                                scaleX = depth
                                alpha = if (drumTitleVisible(angle, o)) c.pow(1.3f) * o else 0f
                            }.testTag("wheel-divider-$i").clearAndSetSemantics {}.background(colors.secondary.copy(alpha = 0.55f), rounded(DividerHeight / 2)),
                    )
                }
                key(window.key) {
                    Column(
                        // The slider says the window in front; the titles are only seen.
                        Modifier.align(Alignment.TopCenter).fillMaxWidth().height(TitleHeight).padding(horizontal = 4.dp).clearAndSetSemantics {}.graphicsLayer {
                            val o = open.value.coerceIn(0f, 1f)
                            val angle = drumTitleAngle(i, position, o)
                            val rad = Math.toRadians(angle.toDouble())
                            val c = cos(rad).toFloat()
                            val depth = eye / (eye - radius * (c - 1f))
                            val middle = if (centre.isNaN()) (stripHeight - CountRoom.toPx()) / 2 else centre
                            // The title is laid out at the strip's top: its middle goes to the drum's.
                            translationY = middle - size.height / 2 + radius * sin(rad).toFloat() * depth
                            rotationX = -angle
                            scaleX = depth
                            scaleY = depth
                            val near = (1f - abs(i - position)).coerceAtLeast(0f)
                            alpha = if (drumTitleVisible(angle, o)) c.pow(1.3f) * (0.5f + 0.5f * near) * o else 0f
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    ) {
                        val inFront = i == front
                        // The tab's tile, as the sidebar draws it, laid out by its face so the face is centred over the name.
                        TabTile(tileBrand(window.icon), size = TitleTile, tag = "wheel-title-${window.id}-tile", byFace = true)
                        Text(window.name, Modifier.testTag("wheel-title-${window.id}-name"), color = if (inFront) colors.text else colors.secondary,
                            fontSize = 10.5.sp, lineHeight = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/**
 * Holds a [judge] in the composition: it is closed when the composition forgets it, and also when the composition is
 * abandoned before it is applied, which runs no effect's `onDispose`.
 */
private class HeldRailTapJudge(val judge: RailTapJudge) : RememberObserver {
    override fun onRemembered() {}
    override fun onForgotten() = judge.close()
    override fun onAbandoned() = judge.close()
}

/**
 * Tells [judge] of every touch on the strip, in the Initial pass and taking none, so the strip's scroll, its coast
 * and its wheel see them as before; [onDoubleTap] when the judge says a touch completed a clean double tap. Each
 * pointer's change is told as the system reports it: what it did, its id, how many pointers are down, and whether a
 * handler before the strip took it (Compose reports a cancelled gesture as lifts so taken). Which finger is followed,
 * which is another finger joined and which lift is a cancel are the judge's to decide (the core's).
 */
internal suspend fun PointerInputScope.watchDoubleTaps(judge: RailTapJudge, doubleTapSlopPx: Float, onDoubleTap: () -> Unit) {
    val config = RailTapConfig(viewConfiguration.doubleTapTimeoutMillis, doubleTapSlopPx, viewConfiguration.touchSlop,
        viewConfiguration.longPressTimeoutMillis, viewConfiguration.doubleTapMinTimeMillis)
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.count { it.pressed }
            for (change in event.changes) {
                val touch = when {
                    change.changedToDownIgnoreConsumed() -> RailTouch.Down
                    change.changedToUpIgnoreConsumed() -> RailTouch.Up
                    change.pressed -> RailTouch.Move
                    else -> continue
                }
                if (judge.step(touch, change.id.value, change.position.x, change.position.y, change.uptimeMillis, pressed,
                        change.isConsumed, config)) onDoubleTap()
            }
        }
    }
}

/**
 * Whether the drum's front stands whole in a strip [height] px tall, centred at [middle] px: the front title and,
 * about it, the lens — the taller of the two, so the title comes with it. The Canvas and the drum's box judge this
 * where they draw, each by its own size.height in the same frame, because the drum's middle is fixed at the long
 * press and stays until the wheel rests, while the strip itself grows when the wheel opens (the keyboard button
 * gives way): a judgement made of the height at the press, or of a layer a frame behind the draw, drew half a title
 * in a strip that had grown past its room (#536). The lens is judged at its height at rest; the spring that opens
 * it stands taller for about 176 ms — some ten frames at 60 Hz — and can clip its edge by about 1.6 dp for that
 * long on a strip of 84–87 dp.
 */
private fun Density.drumStands(middle: Float, height: Float): Boolean {
    val front = maxOf(TitleHeight, LensHeight).toPx()
    return middle - front / 2 >= 0f && middle + front / 2 <= height
}

/**
 * The ridges at the strip's sides, on a drum of [radius] turned [angle] degrees about [middle], seen from [eye]: they
 * roll with the finger as the knurled edge of a thumb wheel does. Above [bottom] only; [glow] is their light.
 */
private fun DrawScope.drawRidges(angle: Float, middle: Float, radius: Float, eye: Float, bottom: Float, glow: Float, ink: androidx.compose.ui.graphics.Color) {
    val step = WheelTitleAngle / RidgesPerTitle
    val first = kotlin.math.floor((angle - 90f) / step).toInt()
    val last = kotlin.math.ceil((angle + 90f) / step).toInt()
    val inset = RidgeInset.toPx()
    for (j in first..last) {
        val phi = angle - j * step
        if (abs(phi) >= 86f) continue
        val rad = Math.toRadians(phi.toDouble())
        val c = cos(rad).toFloat()
        val depth = eye / (eye - radius * (c - 1f))
        val y = middle - radius * sin(rad).toFloat() * depth
        if (y < 2f || y > bottom - 2f) continue
        val major = Math.floorMod(j, RidgesPerTitle) == 0
        val a = (glow * c.pow(1.4f) * if (major) 1f else 0.5f).coerceIn(0f, 1f)
        val len = (if (major) RidgeLong else RidgeShort).toPx() * (0.6f + 0.4f * c)
        val width = maxOf(0.6f, (if (major) 1.5f else 1f) * c).dp.toPx()
        val color = ink.copy(alpha = a)
        drawLine(color, Offset(inset, y), Offset(inset + len, y), width)
        drawLine(color, Offset(size.width - inset - len, y), Offset(size.width - inset, y), width)
    }
}
