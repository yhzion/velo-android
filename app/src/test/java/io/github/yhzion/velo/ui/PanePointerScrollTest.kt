package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A pointer's scroll over a pane (a mouse's wheel, #542) pans that pane as a finger dragged that far would, at the
 * pointer's place: the pane that takes the keys stays the one it was, and the server is not told this device is in use.
 * It reaches the core as a pointer's scroll and not as a finger's pan (#554): the core keeps a slow wheel's parts of a
 * row, which it must not do for a finger.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PanePointerScrollTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var focused by mutableStateOf("a")
    private var preview by mutableStateOf(false)
    private lateinit var input: TerminalInputView
    private lateinit var conn: HostConnection

    @Before fun clear() {
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.pointerScrolls.clear()
        ShadowVeloCore.commands.clear()
    }

    /** A tab split in two, `a` beside `b`, with `a` taking the keys; the panes' views in that order. */
    private fun panes(): List<PaneSurfaceView> {
        val window = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))
        compose.setContent {
            conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            input = remember { TerminalInputView(context).apply { workspaceAcceptsInput = true } }
            VeloTheme {
                Box {
                    AndroidView({ input }, Modifier.size(1.dp))
                    WindowPanes(conn, window, focused, 4.dp, 4.dp, input, preview = preview, controls = true,
                        haptics = false, handles = null, returning = emptySet(), focusMark = { 1f },
                        onFinger = {}, onFocus = { focused = it })
                }
            }
        }
        return compose.runOnIdle {
            val views = (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().sortedBy { it.block }.toList()
            // Robolectric lays out the SurfaceViews without delivering the native surface callback.
            views.forEach { it.surfaceChanged(it.holder, android.graphics.PixelFormat.OPAQUE, it.width, it.height) }
            ShadowVeloCore.commands.clear()
            views
        }
    }

    /** A finger's [action] at ([x], [y]) of a view, [at] ms after [since]. */
    private fun touch(action: Int, x: Float, y: Float, since: Long, at: Long): MotionEvent =
        MotionEvent.obtain(since, since + at, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }

    /** The main looper runs what is due in the next [ms]. */
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** A pointer of [source] at ([x], [y]) of a view scrolls by [v] of a notch up or down and [h] sideways. */
    private fun scroll(v: Float, x: Float = 30f, y: Float = 40f, h: Float = 0f, source: Int = InputDevice.SOURCE_MOUSE): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            setAxisValue(MotionEvent.AXIS_VSCROLL, v)
            setAxisValue(MotionEvent.AXIS_HSCROLL, h)
        }
        return MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 1, 0, source, 0)
    }

    @Test fun aWheelOverThePaneThatTakesNoKeysPansThatPaneAndLeavesTheKeysWhereTheyWere() {
        val (_, b) = panes()
        val notch = ViewConfiguration.get(b.context).scaledVerticalScrollFactor
        compose.runOnIdle {
            // Away from the user: earlier rows, as a finger dragging down. Towards the user: later rows. Parts of a notch count.
            // The first through the window, as the app gets it: Compose's pointer input hands it to the pane's view.
            val at = IntArray(2).also(b::getLocationInWindow)
            assertTrue(input.rootView.dispatchGenericMotionEvent(scroll(1f, x = at[0] + 30f, y = at[1] + 40f)))
            assertTrue(b.dispatchGenericMotionEvent(scroll(-1f, x = 12f, y = 7f)))
            assertTrue(b.dispatchGenericMotionEvent(scroll(0.25f)))
            assertEquals(listOf("b 0.0 $notch 30.0 40.0", "b 0.0 ${-notch} 12.0 7.0", "b 0.0 ${notch * 0.25f} 30.0 40.0"), ShadowVeloCore.pointerScrolls)
            // None of it as a finger's pan: the core lets a finger's part of a row go when the pane rests.
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
        }
        compose.runOnIdle {
            assertEquals("a", focused)
            // No finger went down: the server is not told this device is the one in use.
            assertEquals(emptyList<String>(), ShadowVeloCore.commands.filter { "\"op\":\"touch\"" in it })
        }
    }

    @Test fun whatIsNoPointerScrollPansNothing() {
        val (a, _) = panes()
        compose.runOnIdle {
            // No turn at all, and a scroll that is no pointer's (a rotary's).
            assertFalse(a.dispatchGenericMotionEvent(scroll(0f, h = 1f, source = InputDevice.SOURCE_ROTARY_ENCODER)))
            assertFalse(a.dispatchGenericMotionEvent(scroll(0f)))
            assertEquals(emptyList<String>(), ShadowVeloCore.pointerScrolls + ShadowVeloCore.pans)
        }
    }

    @Test fun aTiltWheelOrATrackpadsSwipeReportedAsAMousePansThePaneSideways() {
        val (_, b) = panes()
        val notch = ViewConfiguration.get(b.context).scaledHorizontalScrollFactor
        compose.runOnIdle {
            // Turned right: the later columns, as a finger dragged left (so the core is told a drag to the left).
            // Turned left: the earlier columns. Parts of a notch count, and no rows move.
            assertTrue(b.dispatchGenericMotionEvent(scroll(0f, h = 1f)))
            assertTrue(b.dispatchGenericMotionEvent(scroll(0f, h = -1f, x = 12f, y = 7f)))
            assertTrue(b.dispatchGenericMotionEvent(scroll(0f, h = 0.25f)))
            assertEquals(listOf("b ${-notch} 0.0 30.0 40.0", "b $notch 0.0 12.0 7.0", "b ${-(notch * 0.25f)} 0.0 30.0 40.0"), ShadowVeloCore.pointerScrolls)
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
            // Both ways at once: one scroll, with each part.
            ShadowVeloCore.pointerScrolls.clear()
            val vertical = ViewConfiguration.get(b.context).scaledVerticalScrollFactor
            assertTrue(b.dispatchGenericMotionEvent(scroll(0.5f, h = -2f)))
            assertEquals(listOf("b ${notch * 2} ${vertical * 0.5f} 30.0 40.0"), ShadowVeloCore.pointerScrolls)
        }
    }

    @Test fun aHorizontalWheelReachesThePanesViewThroughTheWindow() {
        val (_, b) = panes()
        val notch = ViewConfiguration.get(b.context).scaledHorizontalScrollFactor
        compose.runOnIdle {
            // Through the window, as the app gets a real wheel: Compose's pointer input hands it to the pane's view,
            // the same way it hands the vertical wheel (#542).
            val at = IntArray(2).also(b::getLocationInWindow)
            assertTrue(input.rootView.dispatchGenericMotionEvent(scroll(0f, x = at[0] + 30f, y = at[1] + 40f, h = 1f)))
            assertEquals(listOf("b ${-notch} 0.0 30.0 40.0"), ShadowVeloCore.pointerScrolls)
        }
    }

    @Test fun aPreviewOfTheOverviewPansNothing() {
        val (a, _) = panes()
        preview = true
        compose.runOnIdle {
            assertTrue(a.preview)
            assertFalse(a.dispatchGenericMotionEvent(scroll(1f)))
            assertEquals(emptyList<String>(), ShadowVeloCore.pointerScrolls + ShadowVeloCore.pans)
        }
    }

    @Test fun aFingersDragPansAndIsNoPointerScroll() {
        val (_, b) = panes()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            b.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
            for (i in 1..4) b.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 30f, 40f + 60f * i, t, 10L * i))
            // Let go after a rest, so no fling coasts: what reaches the core is the drag itself. A pointer's
            // scroll would keep the parts of a row that a finger lets go of (#554).
            idle(500)
            b.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 30f, 280f, t, 540))
            idle(500)
            assertTrue("the drag pans", ShadowVeloCore.pans.isNotEmpty())
            assertEquals(emptyList<String>(), ShadowVeloCore.pointerScrolls)
        }
    }

    @Test fun aWheelStopsAFlingThePaneLetGo() {
        val (_, b) = panes()
        compose.runOnIdle {
            // A quick flick down, let go while it moves: the pane coasts on.
            val t = SystemClock.uptimeMillis()
            b.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
            for (i in 1..4) b.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 30f, 40f + 60f * i, t, 10L * i))
            b.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 30f, 280f, t, 40))
            ShadowVeloCore.pans.clear()
            // Robolectric runs the frames back to back: one task at a time, until the first coasting frame.
            val looper = shadowOf(Looper.getMainLooper())
            repeat(20) { if (ShadowVeloCore.pans.isEmpty()) looper.runOneTask() }
            assertTrue("the fling coasts", ShadowVeloCore.pans.isNotEmpty())
            ShadowVeloCore.pans.clear()
            assertTrue(b.dispatchGenericMotionEvent(scroll(-1f)))
            idle(3000)
            // The wheel's own scroll, and no frame of the fling after it.
            assertEquals(1, ShadowVeloCore.pointerScrolls.size)
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
        }
    }

    @Test fun whileALongPressChoosesTextTheWheelMovesNothing() {
        val (_, b) = panes()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            b.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
            idle(ViewConfiguration.getLongPressTimeout() + 100L)
            ShadowVeloCore.pans.clear()
            // Held: the range keeps the rows it is chosen on.
            assertTrue(b.dispatchGenericMotionEvent(scroll(1f)))
            assertEquals(emptyList<String>(), ShadowVeloCore.pointerScrolls + ShadowVeloCore.pans)
            // Let go: the wheel scrolls again.
            b.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 30f, 40f, t, ViewConfiguration.getLongPressTimeout() + 100L))
            assertTrue(b.dispatchGenericMotionEvent(scroll(1f)))
            assertEquals(1, ShadowVeloCore.pointerScrolls.size)
        }
    }

    @Test fun aWheelEndsTheRunOfTapsUnsent() {
        val (_, b) = panes()
        compose.runOnIdle {
            // A single waits for a second tap; the wheel moves the program meanwhile, so the single must not click.
            val waiting = mutableListOf<Runnable>()
            val taps = TapGestureInput<Pair<HostConnection, String>>(300, { 8f }, { r, _ -> waiting += r }, { waiting -= it },
                SystemClock::uptimeMillis)
            taps.keys = { TapKey.Tab to TapKey.None }
            taps.target = { conn to "b" }
            b.taps = taps
            var clicked = false
            val t = SystemClock.uptimeMillis()
            taps.down(conn to "b", t, 30f, 40f)
            assertTrue(taps.tap(conn to "b", t + 50) { clicked = true })
            assertEquals(1, waiting.size)
            assertTrue(b.dispatchGenericMotionEvent(scroll(1f)))
            waiting.toList().forEach(Runnable::run)
            assertFalse(clicked)
        }
    }
}
