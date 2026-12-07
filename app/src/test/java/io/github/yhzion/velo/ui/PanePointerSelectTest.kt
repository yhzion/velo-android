package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.ActionMode
import android.view.InputDevice
import android.view.KeyEvent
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
import io.github.yhzion.velo.core.CoreListener
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.PointerStep
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.time.Duration

/**
 * A mouse or a trackpad selects text in a pane (#651): its drag selects from the press to the pointer, a secondary click
 * opens the text tools at the pointer, and none of it reaches the program, even one that takes the mouse. A finger still
 * pans and long-presses as before. The core's selection rules are tested on a real terminal in `test_pane.zig`; here the
 * core is [ShadowPointerCore], whose pane has four lines of 30 px each.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowPointerCore::class], instrumentedPackages = [CorePackage])
class PanePointerSelectTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var focused by mutableStateOf("a")
    private lateinit var input: TerminalInputView

    @Before fun clear() = ShadowPointerCore.reset()

    /** One pane, `a`, taking the keys; its view. */
    private fun pane(): PaneSurfaceView {
        val window = WindowInfo("w", layout = LayoutNode(block = "a"))
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            input = remember { TerminalInputView(context).apply { workspaceAcceptsInput = true } }
            VeloTheme {
                Box {
                    AndroidView({ input }, Modifier.size(1.dp))
                    WindowPanes(conn, window, focused, 4.dp, 4.dp, input, preview = false, controls = true,
                        haptics = false, handles = null, returning = emptySet(), focusMark = { 1f },
                        onFinger = {}, onFocus = { focused = it })
                }
            }
        }
        return compose.runOnIdle {
            val view = (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().single()
            // Robolectric lays out the SurfaceView without delivering the native surface callback.
            view.surfaceChanged(view.holder, android.graphics.PixelFormat.OPAQUE, view.width, view.height)
            view
        }
    }

    /** A pointer's [action] at ([x], [y]), [at] ms after [since]: a mouse's [buttons] (none on its up), or another [tool]. */
    private fun event(
        action: Int, x: Float, y: Float, since: Long, at: Long, buttons: Int = MotionEvent.BUTTON_PRIMARY, meta: Int = 0,
        tool: Int = MotionEvent.TOOL_TYPE_MOUSE, source: Int = InputDevice.SOURCE_MOUSE,
    ): MotionEvent {
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
        val pressed = if (action == MotionEvent.ACTION_UP || tool != MotionEvent.TOOL_TYPE_MOUSE) 0 else buttons
        return MotionEvent.obtain(since, since + at, action, 1, arrayOf(props), arrayOf(coords), meta, pressed, 1f, 1f, 1, 0, source, 0)
    }

    /** A mouse drag from ([x0], [y0]) through [to], let go at the last point. */
    private fun drag(view: PaneSurfaceView, x0: Float, y0: Float, vararg to: Pair<Float, Float>) {
        val t = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, x0, y0, t, 0))
        to.forEachIndexed { i, (x, y) -> view.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, x, y, t, 10L * (i + 1))) }
        val (x, y) = to.last()
        view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, x, y, t, 10L * (to.size + 1)))
    }

    /** A mouse click with [buttons] at ([x], [y]). */
    private fun click(view: PaneSurfaceView, x: Float, y: Float, buttons: Int = MotionEvent.BUTTON_PRIMARY, meta: Int = 0, at: Long = SystemClock.uptimeMillis()) {
        view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, x, y, at, 0, buttons, meta))
        view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, x, y, at, 20, buttons, meta))
    }

    /** The text tools the pane's view opened: Android's floating ActionMode, kept by the window's decor view. */
    private fun tools(): ActionMode? {
        val decor = input.rootView
        val field = decor.javaClass.getDeclaredField("mFloatingActionMode").apply { isAccessible = true }
        return field.get(decor) as ActionMode?
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun aMouseDragOverThreeLinesSelectsThemAndCopyFromTheSecondaryClickPutsThemOnTheClipboard() {
        val view = pane()
        compose.runOnIdle {
            // From the first line, through the second, to the third.
            drag(view, 10f, 15f, 40f to 45f, 60f to 75f)
            assertEquals(listOf("a Press 10.0 15.0 1 false", "a Drag 40.0 45.0 1 false", "a Drag 60.0 75.0 1 false",
                "a Release 60.0 75.0 1 false"), ShadowPointerCore.steps)
            assertEquals("alpha one\nbeta two\ngamma", ShadowPointerCore.selectedText())
            // No tools until the secondary click, which selects nothing of its own.
            assertNull(tools())
            click(view, 50f, 50f, MotionEvent.BUTTON_SECONDARY)
            val tools = checkNotNull(tools()) { "a secondary click opens the text tools" }
            assertTrue("Copy", tools.menu.findItem(android.R.id.copy).isVisible)
            assertTrue(tools.menu.performIdentifierAction(android.R.id.copy, 0))
            assertEquals("alpha one\nbeta two\ngamma", clipboardText(view.context))
            assertEquals(emptyList<String>(), ShadowPointerCore.words + ShadowPointerCore.pans)
        }
    }

    @Test fun aMouseDragInAPaneWhoseProgramTakesTheMouseSendsTheProgramNothing() {
        val view = pane()
        compose.runOnIdle {
            drag(view, 10f, 15f, 40f to 45f, 60f to 75f)
            assertEquals("alpha one\nbeta two\ngamma", ShadowPointerCore.selectedText())
            assertEquals(emptyList<String>(), ShadowPointerCore.clicks + ShadowPointerCore.pans + ShadowPointerCore.pointerScrolls)
            // A plain click there is still the program's click; the first one only ends the selection.
            click(view, 30f, 100f)
            assertEquals(emptyList<String>(), ShadowPointerCore.clicks)
            assertFalse(ShadowPointerCore.hasSelection())
            click(view, 30f, 100f, at = SystemClock.uptimeMillis() + 1000)
            assertEquals(listOf("a 30.0 100.0"), ShadowPointerCore.clicks)
        }
    }

    @Test fun aFingerStillPansAndLongPressesAsBeforeAndMakesNoPointerSelection() {
        val view = pane()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            val finger = MotionEvent.TOOL_TYPE_FINGER
            val screen = InputDevice.SOURCE_TOUCHSCREEN
            view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 15f, t, 0, tool = finger, source = screen))
            for (i in 1..4) view.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 10f, 15f + 20f * i, t, 10L * i, tool = finger, source = screen))
            idle(500)
            view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 10f, 95f, t, 540, tool = finger, source = screen))
            assertTrue("the drag pans", ShadowPointerCore.pans.isNotEmpty())
            // A long press selects the word under the finger.
            val s = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 20f, 45f, s, 0, tool = finger, source = screen))
            idle(ViewConfiguration.getLongPressTimeout() + 100L)
            view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 20f, 45f, s, ViewConfiguration.getLongPressTimeout() + 100L, tool = finger, source = screen))
            assertEquals(listOf("a 20.0 45.0"), ShadowPointerCore.words)
            assertEquals(emptyList<String>(), ShadowPointerCore.steps)
        }
    }

    @Test fun aSecondaryClickWithNoSelectionOffersPasteAndSelectAllButNoCopyAndSelectsNothing() {
        val view = pane()
        compose.runOnIdle {
            click(view, 50f, 50f, MotionEvent.BUTTON_SECONDARY)
            val tools = checkNotNull(tools()) { "a secondary click opens the text tools" }
            assertFalse("Copy", tools.menu.findItem(android.R.id.copy).isVisible)
            assertTrue("Select All", tools.menu.findItem(android.R.id.selectAll).isVisible)
            assertFalse(ShadowPointerCore.hasSelection())
            assertEquals(emptyList<String>(), ShadowPointerCore.steps + ShadowPointerCore.words + ShadowPointerCore.clicks)
        }
    }

    @Test fun clicksInARowChooseAWordThenALineAndShiftExtends() {
        val view = pane()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            click(view, 20f, 45f, at = t)
            click(view, 20f, 45f, at = t + 100)
            click(view, 20f, 45f, at = t + 200)
            // Slower than a double tap: a new run.
            click(view, 20f, 45f, at = t + 200 + ViewConfiguration.getDoubleTapTimeout() + 50)
            click(view, 20f, 105f, meta = KeyEvent.META_SHIFT_ON, at = t + 2000)
            assertEquals(listOf("1 false", "2 false", "3 false", "1 false", "1 true"),
                ShadowPointerCore.steps.filter { " Press " in it }.map { it.split(' ').takeLast(2).joinToString(" ") })
        }
    }

    @Test fun aPressAfterACancelledOneStartsANewRunOfClicks() {
        val view = pane()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 20f, 45f, t, 0))
            // The gesture is taken away (the window lost focus, another pointer came): its press counts for nothing.
            view.dispatchTouchEvent(event(MotionEvent.ACTION_CANCEL, 20f, 45f, t, 10))
            click(view, 20f, 45f, at = t + 100)
            assertEquals(listOf("1", "1"), ShadowPointerCore.steps.filter { " Press " in it }.map { it.split(' ')[4] })
            assertFalse("a click selects nothing", ShadowPointerCore.hasSelection())
        }
    }

    @Test fun aDragHeldPastTheTopScrollsTheHistoryRowByRowUntilItIsLetGo() {
        val view = pane()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 75f, t, 0))
            view.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 10f, -20f, t, 10))
            // Held still past the top: the rows keep coming, each at the pointer's place.
            idle(160)
            val scrolls = ShadowPointerCore.steps.filter { " Scroll " in it }
            assertTrue("rows: $scrolls", scrolls.size >= 2)
            assertTrue(scrolls.all { it == "a Scroll 10.0 -20.0 1 false" })
            view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 10f, -20f, t, 200))
            val after = ShadowPointerCore.steps.size
            idle(300)
            assertEquals(after, ShadowPointerCore.steps.size)
            assertTrue(ShadowPointerCore.hasSelection())
        }
    }
}

/**
 * The native core for [PanePointerSelectTest]: as [ShadowVeloCore] where the connection needs it, and a pane of [lines]
 * whose rows are [ROW] px high and that takes the mouse. A pointer's drag selects from its press's row to the pointer's;
 * two or more clicks select the press's row; a pointer held above the pane asks to scroll up.
 */
@Implements(VeloCore::class)
class ShadowPointerCore {
    companion object {
        private val lines = listOf("alpha one", "beta two", "gamma", "delta")
        private const val ROW = 30f

        /** Each pointer step, as `block step x y clicks extend`. */
        val steps = mutableListOf<String>()
        /** Each click the program was sent, each word a long press selected, each pan and pointer scroll, as `block x y`. */
        val clicks = mutableListOf<String>()
        val words = mutableListOf<String>()
        val pans = mutableListOf<String>()
        val pointerScrolls = mutableListOf<String>()
        private var selected: IntRange? = null
        private var anchor: Float? = null
        private var made = false

        fun reset() {
            listOf(steps, clicks, words, pans, pointerScrolls).forEach { it.clear() }
            selected = null
            anchor = null
            made = false
        }

        fun hasSelection() = selected != null
        fun selectedText() = selected?.let { lines.slice(it).joinToString("\n") }.orEmpty()
        private fun row(y: Float) = (y / ROW).toInt().coerceIn(0, lines.lastIndex)

        @JvmStatic @Implementation fun __staticInitializer__() {}
        @JvmStatic @Implementation fun start(listener: CoreListener, caDirs: Array<String>, fontScaleDp: Float): Long = 1L
        @JvmStatic @Implementation fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long =
            ShadowVeloCore.questionPollMs(remotes, reconnectingSince, asking, now)
        @JvmStatic @Implementation fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean =
            ShadowVeloCore.firstDialWaits(sshLogin, nodeStarting, sshReady)
        @JvmStatic @Implementation fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean =
            ShadowVeloCore.dialsWhenSshReady(sshLogin, nodeStarting)
        @JvmStatic @Implementation fun reconnectingSince(previous: Long, status: Int, now: Long): Long =
            ShadowVeloCore.reconnectingSince(previous, status, now)

        @JvmStatic @Implementation fun panePointerSelect(core: Long, block: String, step: Int, x: Float, y: Float, clicks: Int, extend: Boolean): Int {
            steps += "$block ${PointerStep.entries[step]} $x $y $clicks $extend"
            when (PointerStep.entries[step]) {
                PointerStep.Press -> {
                    anchor = y
                    made = clicks >= 2
                    if (made) selected = row(y)..row(y)
                }
                PointerStep.Drag, PointerStep.Scroll -> anchor?.let { a ->
                    selected = minOf(row(a), row(y))..maxOf(row(a), row(y))
                    made = true
                }
                PointerStep.Release -> {
                    val was = made
                    anchor = null
                    made = false
                    return if (was) 1 else 0
                }
            }
            return (if (made) 1 else 0) or (if (anchor != null && y < 0) 2 else 0)
        }

        @JvmStatic @Implementation fun paneHasSelection(core: Long, block: String): Boolean = selected != null
        @JvmStatic @Implementation fun paneSelectionBounds(core: Long, block: String): IntArray? =
            selected?.let { intArrayOf(0, ((it.first + 1) * ROW).toInt(), 100, ((it.last + 1) * ROW).toInt()) }
        @JvmStatic @Implementation fun paneSelectedText(core: Long, block: String): String = selectedText()
        @JvmStatic @Implementation fun paneClearSelection(core: Long, block: String) {
            selected = null
        }
        @JvmStatic @Implementation fun paneSelectWord(core: Long, block: String, x: Float, y: Float) {
            words += "$block $x $y"
            selected = row(y)..row(y)
        }
        @JvmStatic @Implementation fun paneClick(core: Long, block: String, x: Float, y: Float): Boolean {
            clicks += "$block $x $y"
            return true
        }
        @JvmStatic @Implementation fun panePan(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
            pans += "$block $xPx $yPx"
        }
        @JvmStatic @Implementation fun panePointerScroll(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
            pointerScrolls += "$block $xPx $yPx"
        }
    }
}
