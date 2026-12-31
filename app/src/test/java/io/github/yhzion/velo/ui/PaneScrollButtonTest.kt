package io.github.yhzion.velo.ui

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.VeloApplication
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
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
import java.time.Duration

/**
 * The button that takes a scrolled-back pane to its newest output ([PaneScrollButton]), from what the core tells
 * ([HostConnection.onPaneScrolled]) to the jump it is sent. When the core tells it is the core's rule (test_pane.zig).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneScrollButtonTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var focused by mutableStateOf("a")
    private var preview by mutableStateOf(false)
    private lateinit var input: TerminalInputView
    private lateinit var conn: HostConnection
    private var app: AppController? = null

    private val split = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))

    @Before fun clear() {
        ShadowVeloCore.events.clear()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.pans.clear()
    }

    @After fun destroy() {
        for (block in listOf("a", "b", "f")) conn.onPaneScrolled(block, false)
        conn.destroy()
        app?.destroy()
    }

    private fun panes(window: WindowInfo = split): List<PaneSurfaceView> {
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
            views
        }
    }

    private fun told(block: String, back: Boolean) {
        compose.runOnIdle { conn.onPaneScrolled(block, back) }
        compose.waitForIdle()
    }

    private fun button(block: String) = compose.onNodeWithTag("pane-scroll-bottom-$block")
    private fun jumps() = ShadowVeloCore.events.filter { it.startsWith("jump") }

    @Test fun theButtonShowsOnlyOnThePaneScrolledBackAndATapAsksForItsNewestOutput() {
        panes()
        button("a").assertDoesNotExist()
        button("b").assertDoesNotExist()
        val ime = compose.runOnIdle { input.context.getSystemService(InputMethodManager::class.java) }
        compose.runOnIdle {
            input.requestFocus()
            ime.showSoftInput(input, 0)
            assertTrue(input.hasFocus() && shadowOf(ime).isSoftInputVisible)
        }

        told("b", true)
        button("a").assertDoesNotExist()
        button("b").assertIsDisplayed().assertContentDescriptionEquals("Scroll to Bottom")
            .assertWidthIsAtLeast(MinTouch).assertHeightIsAtLeast(MinTouch)

        ShadowVeloCore.commands.clear()
        button("b").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf("jump b 3"), jumps())
            // The pane under it got no touch, and the keys and the keyboard stay where they were.
            assertEquals("a", focused)
            assertEquals(emptyList<String>(), ShadowVeloCore.commands.filter { "\"op\":\"touch\"" in it })
            assertTrue(input.hasFocus() && shadowOf(ime).isSoftInputVisible)
        }
        // It goes when the core says the pane is there, not with the tap.
        button("b").assertIsDisplayed()

        // A touch beside it is the pane's.
        compose.onNodeWithTag("pane-2").performTouchInput { click(Offset(40f, 40f)) }
        compose.runOnIdle {
            assertEquals("b", focused)
            assertEquals(listOf("jump b 3"), jumps())
        }

        told("b", false)
        button("b").assertDoesNotExist()
    }

    @Test fun theButtonGivesWayToASelectionAndIsNotOnAPreview() {
        val (a, _) = panes()
        told("a", true)
        button("a").assertIsDisplayed()
        compose.runOnIdle { a.onSelectionChanged!!.invoke(true) }
        button("a").assertDoesNotExist()
        compose.runOnIdle { a.onSelectionChanged!!.invoke(false) }
        button("a").assertIsDisplayed()
        compose.runOnIdle { preview = true }
        button("a").assertDoesNotExist()
    }

    @Test fun onAFloatingPaneTheButtonStandsAboveTheResizeGrip() {
        panes(WindowInfo("w", layout = LayoutNode(block = "a"), floating = listOf(FloatingLayer("f", layer = "l"))))
        told("f", true)
        val pane = compose.onNodeWithTag("pane-2").getBoundsInRoot()
        val shown = button("f").assertIsDisplayed().getBoundsInRoot()
        assertTrue("$shown in $pane", pane.bottom - shown.bottom >= GripTarget - 1.dp)
    }

    @Test fun goingToTheBottomStopsAFlingThePaneLetGo() {
        val (_, b) = panes()
        compose.runOnIdle {
            val t = SystemClock.uptimeMillis()
            fun touch(action: Int, y: Float, at: Long) = b.dispatchTouchEvent(
                MotionEvent.obtain(t, t + at, action, 30f, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN })
            touch(MotionEvent.ACTION_DOWN, 40f, 0)
            for (i in 1..4) touch(MotionEvent.ACTION_MOVE, 40f + 60f * i, 10L * i)
            touch(MotionEvent.ACTION_UP, 280f, 40)
            ShadowVeloCore.pans.clear()
            // Robolectric runs the frames back to back: one task at a time, until the first coasting frame.
            val looper = shadowOf(Looper.getMainLooper())
            repeat(20) { if (ShadowVeloCore.pans.isEmpty()) looper.runOneTask() }
            assertTrue("the fling coasts", ShadowVeloCore.pans.isNotEmpty())
            ShadowVeloCore.pans.clear()
            b.toBottom()
            looper.idleFor(Duration.ofMillis(3000))
            assertEquals(listOf("jump b 3"), jumps())
            assertEquals(emptyList<String>(), ShadowVeloCore.pans)
        }
    }

    @Test fun inTheWorkspaceTheButtonStandsAboveTheMinimizedCapsules() {
        val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"), minimized = true, minimizedBlocks = listOf("m"),
                minimizedLayers = listOf(listOf("m")))),
            blocks = mapOf("m" to BlockInfo(title = "notes", program = "vim")))
        conn = fakeConnection(ApplicationProvider.getApplicationContext(), state)
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(onLeft = false), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalPaneMoveRules provides FakePaneMoveRules(),
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box {
                        Workspace(app, conn, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        told("a", true)
        val capsule = compose.onNodeWithTag("minimized-capsule-m").assertIsDisplayed().getBoundsInRoot()
        val shown = button("a").assertIsDisplayed().getBoundsInRoot()
        assertTrue("$shown over $capsule", shown.bottom <= capsule.top)
    }
}
