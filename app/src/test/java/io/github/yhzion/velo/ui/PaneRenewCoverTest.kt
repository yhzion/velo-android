package io.github.yhzion.velo.ui

import android.app.Application
import android.graphics.PixelFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import androidx.core.view.descendants
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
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
 * The pane's own cover of a card whose view was made anew while the pane had drawn (#532): it stands on a card made
 * as a preview, and on none whose pane card was made while the pane was shown — the shown tab's panes are drawn by
 * this composable in the workspace and in the overview alike, and a wait left unkept while shown would flash a cover
 * over a drawn surface on the frame the overview makes the pane a preview.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneRenewCoverTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Whether the tab is drawn as a preview, as the overview's roles make it (#532). */
    private var preview by mutableStateOf(false)
    private lateinit var view: android.view.View

    @Before fun forget() {
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.demands.clear()
        ShadowVeloCore.ready.clear()
        ShadowVeloCore.swaps.clear()
        ShadowVeloCore.generations.clear()
        ShadowVeloCore.previews.clear()
        preview = false
    }

    /** Robolectric lays the SurfaceViews out without the native surface callback: each pane view is told of its surface here. */
    private fun giveSurfaces() = compose.runOnIdle {
        (view.rootView as android.view.ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().forEach {
            it.surfaceChanged(it.holder, PixelFormat.OPAQUE, it.width, it.height)
        }
    }

    private fun covers(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The frames and the device's clock go on by [ms], as the panes' waits run on both. */
    private fun settle(ms: Long = 400) {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** One shown pane, drawn by the call the workspace and the overview share; the pane had drawn before the card was made. */
    private fun drawPane() {
        ShadowVeloCore.ready += "w"
        ShadowVeloCore.swaps["w"] = 5
        compose.setContent {
            view = LocalView.current
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context).apply { workspaceAcceptsInput = true } }
            VeloTheme {
                WindowPanes(conn, WindowInfo("w", layout = LayoutNode(block = "w")), "w", 4.dp, 4.dp, input,
                    preview = preview, controls = false, haptics = false, handles = null, returning = emptySet(),
                    focusMark = { 1f }, onFinger = {}, onFocus = {})
            }
        }
        compose.waitForIdle()
    }

    @Test fun aPaneCardBornShownGainsNoCoverWhenTheOverviewMakesItAPreview() {
        drawPane()
        assertFalse("no cover while shown", covers("pane-renewing-w"))
        // The overview makes the same tab a preview in the same composition (OverviewMotion's tabRoles): the pane's
        // surface is the drawn one it has been all along, and no cover flashes over it (#532).
        compose.runOnIdle { preview = true }
        compose.waitForIdle()
        assertFalse("no cover flashes over the drawn pane", covers("pane-renewing-w"))
    }

    @Test fun aPaneCardBornAPreviewIsCoveredTillItsSurfacePresents() {
        preview = true
        drawPane()
        // The view made anew holds a surface with no frame of the pane: the cover stands from its birth.
        assertTrue("the view made anew is covered", covers("pane-renewing-w"))
        // Its surface arrives with the pane's frames behind it, and the pane presents past them: the cover lifts.
        giveSurfaces()
        compose.runOnIdle { ShadowVeloCore.swaps["w"] = 6 }
        settle()
        assertFalse("the cover lifted with the first frame", covers("pane-renewing-w"))
    }
}
