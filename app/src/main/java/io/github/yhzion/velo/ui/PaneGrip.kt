package io.github.yhzion.velo.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.VeloTheme

/** One step of a floating pane among its sizes, as a screen reader's action on its grip names it. */
internal enum class PaneSizeStep(val label: String) {
    Wider("Make Pane Wider"), Narrower("Make Pane Narrower"), Taller("Make Pane Taller"), Shorter("Make Pane Shorter"),
}

/**
 * What the corner grip of a floating pane does (#571): a drag resizes the pane's layer. [onBegin] as the finger passes
 * the touch slop; [onDrag] with how far the finger is from where it went down, in px of the screen; [onEnd] when it
 * lifts (true) or the drag is cut short, by a second finger or a touch the grip lost (false). [onStep] is a screen
 * reader's resize by one size, true when the pane changed; [size] says how large the pane is, for it to say.
 * [fingers] counts second fingers anywhere in the tab ([WindowPanes]): a change ends a drag.
 */
internal class PaneGripResize(
    val onBegin: () -> Unit,
    val onDrag: (travel: Offset) -> Unit,
    val onEnd: (dropped: Boolean) -> Unit,
    val onStep: (PaneSizeStep) -> Boolean,
    val size: () -> String,
    val fingers: IntState,
)

/** The grip's touch target, at the pane's end corner: as wide as the handle's, and square, since a finger comes to a corner from either side. */
internal val GripTarget = 48.dp
/** How far in from the pane's edges the middle of the arc runs: clear of the edge of the pane that takes the keys. */
private val GripInset = 6.dp
/** How far the arc runs on along each edge past the round of the corner. */
private val GripArm = 4.dp

/**
 * The grip at the end corner of a floating pane (#571): a short arc that goes round the corner inside the pane's edge,
 * of the handle's ink and thickness, its round the corner's ([radius]). A drag of it resizes the pane ([resize]); it
 * shows as strong as the handle, and at full strength while a finger is on it, as a split's divider does. The arc is
 * small to stay out of the terminal's way, and the touch target around it is larger. A tap of it does nothing. It is
 * drawn after the handle, the last child of the pane or of its layer's box, so that it lies above the terminal view
 * and takes its touches, and the system's back gesture leaves its target alone. [label] is the pane's name. A screen reader, which cannot drag, is offered an action for each
 * way, and hears the pane's size.
 */
@Composable
internal fun BoxScope.PaneGrip(label: String, radius: Dp, resize: PaneGripResize) {
    val resizing by rememberUpdatedState(resize)
    var held by remember { mutableStateOf(false) }
    val ink = VeloTheme.colors.backdrop.text
    Box(
        Modifier.align(Alignment.BottomEnd).size(GripTarget).testTag("pane-grip")
            // A pane that ends at the tab's end edge has its grip in the reach of the system's back gesture where the
            // rail is at the other side, and the system takes a drag from there while its bars show (the keyboard up).
            .systemGestureExclusion()
            .pointerInput(Unit) { detectGripGestures(onHeld = { held = it }) { resizing } }
            .semantics {
                contentDescription = "Resize $label"
                stateDescription = resize.size()
                customActions = PaneSizeStep.entries.map { step -> CustomAccessibilityAction(step.label) { resizing.onStep(step) } }
            }
            .drawBehind {
                val width = HandlePill.height.toPx()
                // The round of the pane's corner, brought in by the inset: its middle is the corner's own.
                val round = (radius - GripInset).coerceAtLeast(0.dp).toPx()
                val arm = GripArm.toPx()
                val middle = Offset(size.width - radius.toPx().coerceAtLeast(GripInset.toPx()), size.height - radius.toPx().coerceAtLeast(GripInset.toPx()))
                val arc = Path().apply {
                    moveTo(middle.x + round, middle.y - arm)
                    lineTo(middle.x + round, middle.y)
                    arcTo(Rect(middle, round), 0f, 90f, forceMoveTo = false)
                    lineTo(middle.x - arm, middle.y + round)
                }
                // The end corner is at the left in a right-to-left layout.
                scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                    drawPath(arc, ink.copy(alpha = if (held) 1f else HandleAlpha), style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            },
    )
}

/**
 * The gestures of a pane's grip (#571): a finger that passes the touch slop drags ([resize]) until it lifts; one that
 * stays does nothing. [onHeld] says while a finger is on the grip. A second finger, on the grip or anywhere in the tab
 * ([PaneGripResize.fingers]), ends a drag with nothing resized, as it ends a split's and a move's. The size let go is
 * the one where the finger lifted, as a move's place is (#596, [detectHandleGestures]): the lift is the drag's last step.
 */
private suspend fun PointerInputScope.detectGripGestures(onHeld: (Boolean) -> Unit, resize: () -> PaneGripResize) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        val drag = resize()
        val generation = drag.fingers.intValue
        var travel = Offset.Zero
        var dragging = false
        var dropped = false
        onHeld(true)
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.singleOrNull()
                if (change == null || change.id != down.id || change.isConsumed || generation != drag.fingers.intValue) break
                travel += change.positionChange()
                change.consume()
                if (!dragging && travel.getDistance() > viewConfiguration.touchSlop) {
                    dragging = true
                    drag.onBegin()
                }
                // The lift too: where the finger left the screen is where the drag ends.
                if (dragging) drag.onDrag(travel)
                if (!change.pressed) {
                    dropped = dragging
                    break
                }
            }
        } finally {
            onHeld(false)
            if (dragging) drag.onEnd(dropped)
        }
    }
}
