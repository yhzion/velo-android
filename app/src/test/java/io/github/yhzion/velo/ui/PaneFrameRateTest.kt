package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/**
 * A pane's surface asks the display for 60 frames a second while its history is still (#440), and for the display's
 * full rate while a finger or a fling moves the history (#655): once as the move starts, once as it ends, never at
 * each frame. Robolectric's surfaces take no rate, so the view's rate goes to a list here instead of the surface.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneFrameRateTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Each rate the pane's surface was asked for, in order. */
    private val asked = mutableListOf<Float>()

    @Before fun clear() {
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.commands.clear()
    }

    /** One pane on a display of [displayHz], its surface come: it has asked for its still rate. */
    private fun pane(displayHz: Float = 120f): PaneSurfaceView {
        val window = WindowInfo("w", layout = LayoutNode(block = "a"))
        lateinit var input: TerminalInputView
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            input = remember { TerminalInputView(context).apply { workspaceAcceptsInput = true } }
            VeloTheme {
                Box {
                    AndroidView({ input }, Modifier.size(1.dp))
                    WindowPanes(conn, window, "a", 4.dp, 4.dp, input, preview = false, controls = true,
                        haptics = false, handles = null, returning = emptySet(), focusMark = { 1f },
                        onFinger = {}, onFocus = {})
                }
            }
        }
        return compose.runOnIdle {
            val view = (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().single()
            view.displayRate = { displayHz }
            view.frameRateSink = { asked += it }
            // Robolectric lays out the SurfaceView without delivering the native surface callbacks.
            view.surfaceCreated(view.holder)
            view.surfaceChanged(view.holder, android.graphics.PixelFormat.OPAQUE, view.width, view.height)
            view
        }
    }

    private fun touch(action: Int, x: Float, y: Float, since: Long, at: Long): MotionEvent =
        MotionEvent.obtain(since, since + at, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** A quick flick down, let go while it moves, all before the finger is known to be alone: the pane coasts. */
    private fun flick(view: PaneSurfaceView) {
        val t = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
        for (i in 1..4) view.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 30f, 40f + 60f * i, t, 10L * i))
        view.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 30f, 280f, t, 40))
    }

    @Test fun aDragAsksForTheDisplaysRateOnceAndItsEndForSixtyOnce() {
        val view = pane()
        compose.runOnIdle {
            assertEquals(listOf(60f), asked)
            val t = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
            // The finger stays alone past the tap's time, then drags: each move pans, and only the first asks.
            idle(150)
            for (i in 1..6) {
                view.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 30f, 40f + 40f * i, t, 150L + 20L * i))
                idle(20)
            }
            assertTrue("the drag pans", ShadowVeloCore.pans.size > 1)
            assertEquals(listOf(60f, 120f), asked)
            // It rests where it is, then lifts: no fling, and the history is still again.
            for (i in 1..4) {
                idle(100)
                view.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, 30f, 280f, t, 270L + 100L * i))
            }
            view.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 30f, 280f, t, 680))
            assertEquals(listOf(60f, 120f, 60f), asked)
            idle(3000)
            assertEquals(listOf(60f, 120f, 60f), asked)
        }
    }

    @Test fun aFlingKeepsTheDisplaysRateUntilItStopsAndThenAsksForSixtyOnce() {
        val view = pane()
        compose.runOnIdle {
            flick(view)
            // Let go, the fling carries the history on at the display's rate.
            assertEquals(listOf(60f, 120f), asked)
            // Robolectric runs the frames back to back and an idle runs the whole fling: one frame at a time here.
            val looper = shadowOf(Looper.getMainLooper())
            ShadowVeloCore.pans.clear()
            repeat(20) { if (ShadowVeloCore.pans.size < 3) looper.runOneTask() }
            assertEquals("the fling coasts", 3, ShadowVeloCore.pans.size)
            assertEquals(listOf(60f, 120f), asked)
            // The longest fling is over in 2.5 s; after it the pane is still and asks for nothing more.
            idle(3000)
            assertEquals(listOf(60f, 120f, 60f), asked)
            ShadowVeloCore.pans.clear()
            idle(5000)
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
            assertEquals(listOf(60f, 120f, 60f), asked)
        }
    }

    @Test fun aPressCatchingTheFlingReturnsToSixty() {
        val view = pane()
        compose.runOnIdle {
            flick(view)
            val looper = shadowOf(Looper.getMainLooper())
            ShadowVeloCore.pans.clear()
            repeat(20) { if (ShadowVeloCore.pans.size < 2) looper.runOneTask() }
            assertEquals(listOf(60f, 120f), asked)
            // A finger catches the coasting history: it stands still under it.
            val t = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
            assertEquals(listOf(60f, 120f, 60f), asked)
        }
    }

    @Test fun aTapThatMakesTheProgramRedrawMovesNoHistoryAndAsksForNothing() {
        val view = pane()
        compose.runOnIdle {
            // A tap is a click to the program, which may redraw all it shows: the history does not move.
            val t = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 30f, 40f, t, 0))
            view.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 30f, 40f, t, 50))
            idle(1000)
            assertTrue("the tap was the pane's", ShadowVeloCore.commands.any { "\"op\":\"touch\"" in it })
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
            assertEquals(listOf(60f), asked)
        }
    }

    @Test fun aSixtyHertzDisplayIsAskedForNothingMoreByAFling() {
        val view = pane(displayHz = 60f)
        compose.runOnIdle {
            flick(view)
            idle(3000)
            assertTrue("the fling coasts", ShadowVeloCore.pans.size > 2)
            assertEquals(listOf(60f), asked)
        }
    }

    /** A 60 Hz panel need not report exactly 60: 60.00002 is 60, so the move asks nothing new, nor does its end. */
    @Test fun aPanelReportingSixtyPoint00002IsAskedForNothingMore() {
        val view = pane(displayHz = 60.00002f)
        compose.runOnIdle {
            flick(view)
            idle(3000)
            assertTrue("the fling coasts", ShadowVeloCore.pans.size > 2)
            assertEquals(listOf(60f), asked)
        }
    }

    /** 119.99 is its own rate: the move asks for it once, and its end asks for 60 once. */
    @Test fun aPanelReporting119Point99IsAskedForThatRateOnceAndSixtyOnce() {
        val view = pane(displayHz = 119.99f)
        compose.runOnIdle {
            flick(view)
            idle(3000)
            assertTrue("the fling coasts", ShadowVeloCore.pans.size > 2)
            assertEquals(listOf(60f, 119.99f, 60f), asked)
        }
    }

    @Test fun aNewSurfaceIsAskedForTheRateAgain() {
        val view = pane()
        compose.runOnIdle {
            view.surfaceCreated(view.holder)
            assertEquals(listOf(60f, 60f), asked)
        }
    }

    private fun mode(width: Int, height: Int, hz: Float): Display.Mode = ReflectionHelpers.callConstructor(Display.Mode::class.java,
        ClassParameter.from(Int::class.javaPrimitiveType, width), ClassParameter.from(Int::class.javaPrimitiveType, height),
        ClassParameter.from(Float::class.javaPrimitiveType, hz))

    @Test fun theFullRateIsTheFastestModeOfTheCurrentSize() {
        val slow = mode(1080, 2400, 60f)
        val fast = mode(1080, 2400, 120f)
        // Running its 60 Hz mode, the display still gives 120 at this size; a mode of another size is no choice.
        assertEquals(120f, fullFrameRate(slow, arrayOf(slow, fast, mode(1440, 3200, 144f))), 0f)
        assertEquals(60f, fullFrameRate(slow, arrayOf(slow, mode(1440, 3200, 120f))), 0f)
    }
}
