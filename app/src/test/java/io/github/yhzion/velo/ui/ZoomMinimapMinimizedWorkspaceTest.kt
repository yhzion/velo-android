package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The workspace's caption lists a minimized terminal pane in its minimap only on a narrow screen, the folded phone's
 * (#667): wider, the minimap keeps the tiled panes alone, as before.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ZoomMinimapMinimizedWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var conn: HostConnection? = null
    private var app: AppController? = null

    /** Pane "a" full screen beside "b", and the terminal pane "m" minimized. */
    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w", focused = "a",
        windows = listOf(WindowInfo("w", label = "build", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")),
            zoomed = "a", minimized = true, minimizedBlocks = listOf("m"), minimizedLayers = listOf(listOf("m")))),
        sessions = listOf(SessionInfo("s", tabs = listOf(TabInfo("w", label = "build", panes = 2, terminalBlocks = listOf("a", "b", "m"),
            active = true, minimized = true)))),
        blocks = mapOf("a" to BlockInfo(title = "claude"), "b" to BlockInfo(title = "build"), "m" to BlockInfo(title = "logcat")))

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun workspace() {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        compose.setContent {
            val context = LocalContext.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects()) { VeloTheme(UiSize.Medium) {
                Workspace(app, c, remember { TerminalInputView(context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = false, onSettings = {}, onTailscale = {})
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    @Config(qualifiers = "w411dp-h914dp-420dpi")
    @Test fun aNarrowScreenListsTheMinimizedPane() {
        workspace()
        compose.onNodeWithTag("caption-minimap").assertContentDescriptionEquals("Full screen, pane 1 of 3. Show panes")
    }

    @Config(qualifiers = "w900dp-h1200dp-420dpi")
    @Test fun aWideScreenListsTheTiledPanesAlone() {
        workspace()
        compose.onNodeWithTag("caption-minimap").assertContentDescriptionEquals("Full screen, pane 1 of 2. Show panes")
    }
}
