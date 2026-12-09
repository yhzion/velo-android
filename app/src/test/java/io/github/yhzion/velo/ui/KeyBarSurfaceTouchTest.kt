package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The slot's own touch path, not the routing alone (#809, P2-A): the view the product composes,
 * [KeyBarSurfaceView], is driven with a real [MotionEvent] stream and a recording stand-in for the
 * hosted bar. A cover that arrives in the middle of a forwarded gesture must send the hosted bar
 * exactly one ACTION_CANCEL and nothing after it — the finger's UP included, or the key fires
 * under the cover — whichever of the view's cover paths runs (the branch that answers before the
 * routing, or the routing's own Cancel answer). The routing alone drives that second path, and
 * its Cancel answer must leave the gesture in flight until the cancel is sent: clearing it there
 * made `cancelGesture()` send nothing (round 2's finding).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarSurfaceTouchTest {
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule())

    /** What the hosted bar received, action by action. */
    private class RecordingHostedView(context: Context) : View(context) {
        val actions = mutableListOf<Int>()
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return true
        }
    }

    private fun view(covered: Boolean): Pair<KeyBarSurfaceView, RecordingHostedView> {
        val state = KeyBarSurfaceState()
        state.covered = covered
        val hosted = RecordingHostedView(RuntimeEnvironment.getApplication())
        val slot = KeyBarSurfaceView(RuntimeEnvironment.getApplication(), state, {}, {}, hostedViewForTest = hosted)
        return slot to hosted
    }

    private fun event(action: Int): MotionEvent {
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, 0f, 0f, 0)
    }

    @Test
    fun aCoverMidGestureSendsOneCancelAndTheFingersUpSendsNothing() {
        // The cover arrives, and the next event of the gesture is the finger's UP — a quick tap
        // that lands as the bar is covered. The hosted bar gets the DOWN, then exactly one CANCEL,
        // and the UP sends nothing: forwarded, the UP would fire the tapped key under the cover.
        val (slot, hosted) = view(covered = false)
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN))
        slot.state.covered = true
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_UP))
        assertEquals(
            "DOWN, then exactly one CANCEL, and the UP after the cover is dropped",
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL),
            hosted.actions,
        )
    }

    @Test
    fun aCoverMidGestureEndsTheGestureOnTheNextMoveAndDropsTheRest() {
        // The cover arrives and a MOVE is the next event; the finger's UP follows later. One cancel
        // reaches the hosted bar, and nothing after it does.
        val (slot, hosted) = view(covered = false)
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN))
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE))
        slot.state.covered = true
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE))
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_UP))
        assertEquals(
            "DOWN and one MOVE forwarded, then exactly one CANCEL and nothing after it",
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL),
            hosted.actions,
        )
    }

    @Test
    fun theCoversEffectSendsOneCancelAndTheLaterUpSendsNothing() {
        // The other real path to a cancel: KeyBarSurfaceHost's LaunchedEffect(covered) calls the
        // view's cancelGesture() itself when the cover's composition lands, before any touch of the
        // gesture arrives. It sends one cancel; the UP that follows is not forwarded.
        val (slot, hosted) = view(covered = false)
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN))
        slot.state.covered = true
        slot.cancelGesture()
        slot.cancelGesture()
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_UP))
        assertEquals(
            "DOWN, then exactly one CANCEL from the effect, and the UP is not forwarded",
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL),
            hosted.actions,
        )
    }

    @Test
    fun theRoutingsCancelAnswerKeepsTheGestureUntilTheCancelIsSent() {
        // The routing alone, as a cover that arrives between two events sees it: its Cancel answer
        // must not clear the gesture — the clearing belongs to cancel() alone — or the view's
        // cancelGesture() would find nothing in flight and send nothing (round 2's P2-A).
        val routing = SurfaceTouchRouting()
        assertEquals(SurfaceTouch.Forward, routing.event(MotionEvent.ACTION_DOWN, covered = false))
        assertEquals(SurfaceTouch.Cancel, routing.event(MotionEvent.ACTION_MOVE, covered = true))
        assertTrue("the gesture is still in flight until the cancel is sent", routing.forwarding)
        assertTrue("the cancel is sent", routing.cancel())
        assertTrue("a second cancel sends nothing", !routing.cancel())
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_UP, covered = true))
    }

    @Test
    fun anUncoveredGestureReachesTheHostedBarWhole() {
        // The other side of the same path: nothing covers it, so every event of the gesture goes on.
        val (slot, hosted) = view(covered = false)
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN))
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE))
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_UP))
        assertEquals(
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP),
            hosted.actions,
        )
    }

    @Test
    fun aGestureThatStartsCoveredNeverReachesTheHostedBar() {
        val (slot, hosted) = view(covered = true)
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN))
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE))
        slot.dispatchTouchEvent(event(MotionEvent.ACTION_UP))
        assertTrue("nothing was forwarded", hosted.actions.isEmpty())
    }
}
