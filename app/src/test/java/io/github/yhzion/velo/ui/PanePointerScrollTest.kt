package io.github.yhzion.velo.ui

import android.app.Application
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A pointer's scroll over a pane (a mouse's wheel, #542) pans that pane as a finger dragged that far would, at the
 * pointer's place: the pane that takes the keys stays the one it was, and the server is not told this device is in use.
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

    @Before fun clear() {
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.commands.clear()
    }

    /** A tab split in two, `a` beside `b`, with `a` taking the keys; the panes' views in that order. */
    private fun panes(): List<PaneSurfaceView> {
        val window = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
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
            assertTrue(b.dispatchGenericMotionEvent(scroll(1f)))
            assertTrue(b.dispatchGenericMotionEvent(scroll(-1f, x = 12f, y = 7f)))
            assertTrue(b.dispatchGenericMotionEvent(scroll(0.25f)))
            assertEquals(listOf("b 0.0 $notch 30.0 40.0", "b 0.0 ${-notch} 12.0 7.0", "b 0.0 ${notch * 0.25f} 30.0 40.0"), ShadowVeloCore.pans)
        }
        compose.runOnIdle {
            assertEquals("a", focused)
            // No finger went down: the server is not told this device is the one in use.
            assertEquals(emptyList<String>(), ShadowVeloCore.commands.filter { "\"op\":\"touch\"" in it })
        }
    }

    @Test fun whatIsNoVerticalPointerScrollPansNothing() {
        val (a, _) = panes()
        compose.runOnIdle {
            // Sideways alone, no turn at all, and a scroll that is no pointer's (a rotary's).
            assertFalse(a.dispatchGenericMotionEvent(scroll(0f, h = 1f)))
            assertFalse(a.dispatchGenericMotionEvent(scroll(0f)))
            assertFalse(a.dispatchGenericMotionEvent(scroll(1f, source = InputDevice.SOURCE_ROTARY_ENCODER)))
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
        }
    }

    @Test fun aPreviewOfTheOverviewPansNothing() {
        val (a, _) = panes()
        preview = true
        compose.runOnIdle {
            assertTrue(a.preview)
            assertFalse(a.dispatchGenericMotionEvent(scroll(1f)))
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
        }
    }
}
