package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.PaneJump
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The jumps over a pane's history (#543) from the palette down to the core's call: the workspace sends the focused
 * pane and the command's place ([PaneJump]'s ordinal), and a connection that is gone sends nothing. Where a jump
 * takes the viewport is the core's rule (`Pane.jump`, test_pane.zig).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneJumpTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var conn: HostConnection? = null
    private var app: AppController? = null

    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun jumps() = ShadowVeloCore.events.filter { it.startsWith("jump") }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun thePaletteSendsEachJumpOfTheFocusedPaneToTheCore() {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(onLeft = false), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        ShadowVeloCore.events.clear()
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        for (to in PaneJump.entries) {
            compose.onNodeWithTag("rail-sidebar").performClick()
            settle()
            compose.onNodeWithTag("command-palette-button").performClick()
            settle()
            compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(jumpLabel(to).lowercase()) // not the row's own text: one node has it
            settle()
            compose.onNodeWithText(jumpLabel(to)).performClick()
            settle()
        }
        assertEquals(listOf("jump a 0", "jump a 1", "jump a 2", "jump a 3"), jumps())
    }

    @Test fun aConnectionThatIsGoneSendsNoJump() {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        ShadowVeloCore.events.clear()
        assertTrue(c.jump("a", PaneJump.Top))
        assertEquals(listOf("jump a 2"), jumps())
        c.destroy()
        assertFalse(c.jump("a", PaneJump.Bottom))
        assertEquals(listOf("jump a 2"), jumps())
    }
}
