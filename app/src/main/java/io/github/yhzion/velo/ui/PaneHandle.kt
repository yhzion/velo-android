package io.github.yhzion.velo.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded

/**
 * What a pane's handle does. [onTap] opens the menu of the pane that the block names. [onLongPress]
 * starts moving that pane: its second argument is where the finger is, in root coordinates, so a
 * caller that draws in other coordinates converts it into its own. [onMoveToTab] is the same move
 * without a drag (pick mode): the handle's action for a screen reader, which cannot long-press and drag.
 */
internal class PaneHandles(
    val onTap: (String) -> Unit,
    val onLongPress: (block: String, root: Offset) -> Unit,
    val onMoveToTab: ((String) -> Unit)? = null,
)

/** One step of a floating pane among its nine places, as a screen reader's action on its handle names it. */
internal enum class PaneStep(val label: String) {
    Up("Move Pane Up"), Down("Move Pane Down"), Left("Move Pane Left"), Right("Move Pane Right"),
}

/**
 * A drag of a pane's handle, between its tap and its long press ([detectHandleGestures]): a floating pane's move
 * ([PaneHandleMove]) or a tiled pane's way off its layout ([PaneHandleTear]). [fingers] counts second fingers anywhere
 * in the tab ([WindowPanes]): a change ends a drag.
 */
internal interface HandleDrag {
    val fingers: IntState
    /**
     * The finger passed the touch slop, before the long press. [root] is where it went down, in root coordinates, and
     * [hold] where that is on the pane, in px from the middle of the pane's top edge.
     */
    fun begin(root: Offset, hold: Offset)
    /** The finger is [travel] px of the screen from where it went down. The last one before a drop is where it lifted (#596). */
    fun drag(travel: Offset)
    /** The finger lifted ([dropped]), or the drag was cut short, by a second finger or a touch the handle lost. */
    fun end(dropped: Boolean)
}

/**
 * What the handle of a floating pane does besides (#567): a drag moves the pane in its tab. [onBegin] as the finger
 * passes the touch slop, before the long press; [onDrag] with how far the finger is from where it went down, in px
 * of the screen; [onEnd] when it lifts (true) or the drag is cut short, by a second finger or a touch the handle
 * lost (false). [onStep] is a screen reader's move by one place, true when the pane moved; [place] names where the
 * pane is, for it to say. [fingers] counts second fingers anywhere in the tab ([WindowPanes]): a change ends a drag.
 */
internal class PaneHandleMove(
    val onBegin: () -> Unit,
    val onDrag: (travel: Offset) -> Unit,
    val onEnd: (dropped: Boolean) -> Unit,
    val onStep: (PaneStep) -> Boolean,
    val place: () -> String?,
    override val fingers: IntState,
) : HandleDrag {
    override fun begin(root: Offset, hold: Offset) = onBegin()
    override fun drag(travel: Offset) = onDrag(travel)
    override fun end(dropped: Boolean) = onEnd(dropped)
}

/**
 * What the handle of a tiled pane does besides (#573): a drag pulls the pane off its layout, to float where the finger
 * lets go ([rememberFloatTear]). The same drag as a floating pane's move, and no action of a screen reader's: the
 * menu's `Float` is its way. [onBegin], [onDrag] and [onEnd] are [HandleDrag]'s.
 */
internal class PaneHandleTear(
    val onBegin: (root: Offset, hold: Offset) -> Unit,
    val onDrag: (travel: Offset) -> Unit,
    val onEnd: (dropped: Boolean) -> Unit,
    override val fingers: IntState,
) : HandleDrag {
    override fun begin(root: Offset, hold: Offset) = onBegin(root, hold)
    override fun drag(travel: Offset) = onDrag(travel)
    override fun end(dropped: Boolean) = onEnd(dropped)
}

// The divider between two splits has a touch band that reaches 16dp into each pane. The handle's
// touch target starts below it, so that no touch is shared with dragging a divider.
private val HandleTop = 16.dp
private val HandleTarget = DpSize(48.dp, 32.dp)
internal val HandlePill = DpSize(32.dp, 4.dp)
/** How far down a pane's top edge the handle's touch target reaches; what a row of capsules at a top corner stays below. */
internal val PaneHandleStrip = HandleTop + HandleTarget.height
/**
 * The handle near the top of a pane: a tap opens the pane's menu and a long press starts moving it.
 * The pill is small to stay out of the terminal's way, and the touch target around it is larger.
 * It is the last child of the pane, so that it lies above the terminal view and takes its touches.
 * [label] is the pane's name; [haptics] is the Haptic feedback setting. [onMoveToTab], when given, is
 * the handle's `Move Pane to Tab…` action for a screen reader. [move], for a floating pane, makes a drag of the
 * handle move the pane in its tab (#567), and gives a screen reader an action for each way. [tear], for a tiled pane
 * that may float, makes a drag pull the pane off its layout (#573), with no action more. A handle with neither has
 * no drag, and in all three its tap and long press mean the same.
 */
@Composable
internal fun BoxScope.PaneHandle(
    label: String, haptics: Boolean, onTap: () -> Unit, onLongPress: (Offset) -> Unit, onMoveToTab: (() -> Unit)? = null, move: PaneHandleMove? = null,
    tear: PaneHandleTear? = null,
) {
    val view = LocalView.current
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    val moveToTab by rememberUpdatedState(onMoveToTab)
    val feel by rememberUpdatedState(haptics)
    val moving by rememberUpdatedState(move)
    val dragging by rememberUpdatedState<HandleDrag?>(move ?: tear)
    var placed by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val pressed: (Offset) -> Unit = { at ->
        if (feel) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // The press is in the target's own coordinates; the caller wants the root's.
        longPress(placed?.takeIf { it.isAttached }?.localToRoot(at) ?: at)
    }
    Box(
        Modifier.align(Alignment.TopCenter).offset(y = HandleTop).size(HandleTarget)
            .onGloballyPositioned { placed = it }
            // Two detectors, chosen by whether a drag of the handle means something: without one it stays the library's own.
            .pointerInput(move != null, tear != null) {
                if (move == null && tear == null) detectTapGestures(onTap = { tap() }, onLongPress = pressed)
                else detectHandleGestures(onTap = { tap() }, onLongPress = pressed, drag = { dragging },
                    toRoot = { at -> placed?.takeIf { it.isAttached }?.localToRoot(at) ?: at },
                    // The target is centred on the pane, [HandleTop] below its top edge.
                    hold = { at -> Offset(at.x - size.width / 2f, HandleTop.toPx() + at.y) })
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                // Named for what a double tap does. A screen reader cannot drag the handle; the moves are actions below (#1299).
                contentDescription = "$label menu"
                onClick(label = "Open menu") { tap(); true }
                val toTab = if (onMoveToTab != null) listOf(CustomAccessibilityAction("Move Pane to Tab…") { moveToTab?.let { it(); true } ?: false }) else emptyList()
                // A screen reader cannot drag: it moves a floating pane a place at a time, and hears the place it is at.
                val steps = if (move != null) PaneStep.entries.map { step -> CustomAccessibilityAction(step.label) { moving?.onStep?.invoke(step) ?: false } } else emptyList()
                if (toTab.isNotEmpty() || steps.isNotEmpty()) customActions = toTab + steps
                move?.place?.invoke()?.let { stateDescription = it }
            },
        contentAlignment = Alignment.Center,
    ) {
        HandlePillMark()
    }
}

/** The pill alone, in the ink the applied terminal look gives the marks over the panes ([io.github.yhzion.velo.ui.theme.VeloColors.markOnTerminal], #1153). */
@Composable
private fun HandlePillMark() {
    Box(Modifier.size(HandlePill).background(VeloTheme.colors.markOnTerminal, rounded(HandlePill.height / 2)))
}

/** The handle's pill alone, where [PaneHandle] draws it, with no touch and no name: on the picture of a pane torn off its layout ([TornPanes]). */
@Composable
internal fun BoxScope.HandleMark() {
    Box(Modifier.align(Alignment.TopCenter).offset(y = HandleTop).size(HandleTarget), contentAlignment = Alignment.Center) { HandlePillMark() }
}

/**
 * The gestures of a handle whose drag means something (#567, #573): a tap and a long press as [detectTapGestures]
 * gives them, and between the two a drag. A finger that passes the touch slop before the long press drags the pane
 * ([drag]) until it lifts; one that stays is a tap when it lifts in time and a long press when it does not. A second
 * finger, on the handle or anywhere in the tab ([HandleDrag.fingers]), ends a drag with nothing done, as it ends a
 * split's. [toRoot] and [hold] say where the finger went down, for [HandleDrag.begin].
 *
 * The pane is let go where the finger lifted (#596): the lift is the drag's last step. The system's last move event
 * need not be there. It may be a place the system predicted for the frame, up to 8 ms ahead of the finger (measured:
 * 28 px past the lift on a quick drag), or one the finger had left behind before it lifted. The lift carries the
 * finger's own place, and no speed is added to it: a pane flung is where the finger left it.
 */
private suspend fun PointerInputScope.detectHandleGestures(
    onTap: () -> Unit, onLongPress: (Offset) -> Unit, drag: () -> HandleDrag?, toRoot: (Offset) -> Offset, hold: (Offset) -> Offset,
) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        val fingers = drag()?.fingers
        val generation = fingers?.intValue
        var travel = Offset.Zero
        // What the press became before the long press was due: a tap (true), a drag (false), or nothing (null).
        var tapped: Boolean? = null
        var cut = false
        val waited = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (tapped == null && !cut) {
                val event = awaitPointerEvent()
                val change = event.changes.singleOrNull()
                if (change == null || change.id != down.id || change.isConsumed || generation != fingers?.intValue) {
                    cut = true
                } else if (change.changedToUp()) {
                    change.consume()
                    tapped = true
                } else {
                    travel += change.positionChange()
                    if (travel.getDistance() > viewConfiguration.touchSlop) {
                        change.consume()
                        tapped = false
                    } else if (change.isOutOfBounds(size, extendedTouchPadding)) cut = true
                }
            }
        }
        when {
            cut -> {}
            waited == null -> {
                onLongPress(down.position)
                // The press is the caller's from here: no tap and no drag comes of it.
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                }
            }
            tapped == true -> onTap()
            else -> {
                val dragged = drag() ?: return@awaitEachGesture
                var dropped = false
                dragged.begin(toRoot(down.position), hold(down.position))
                try {
                    dragged.drag(travel)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.singleOrNull()
                        if (change == null || change.id != down.id || change.isConsumed || generation != fingers?.intValue) break
                        travel += change.positionChange()
                        change.consume()
                        // The lift too: where the finger left the screen is where the drag ends.
                        dragged.drag(travel)
                        if (!change.pressed) {
                            dropped = true
                            break
                        }
                    }
                } finally {
                    dragged.end(dropped)
                }
            }
        }
    }
}
