package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Close Other Panes from the pane menu asks once, and confirming sends the core one intent naming the kept pane (#663). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class CloseOtherPanesWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test
    fun confirmingCloseOtherPanesSendsOneIntentThatKeepsTheFocusedPane() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val w = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "one"),
            second = LayoutNode(dir = "column", first = LayoutNode(block = "two"), second = LayoutNode(block = "three"))))
        val state = UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s")), session = "s", window = "w",
            focused = "one", windows = listOf(w), blocks = mapOf(
                "one" to BlockInfo(program = "zsh"), "two" to BlockInfo(program = "vim"), "three" to BlockInfo(program = "htop")))
        val conn = fakeConnection(context, state)
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        try {
            compose.setContent {
                val ctx = LocalContext.current
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, conn, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
            compose.onNodeWithTag("rail-pane-menu").performClick()
            // The item is last in a menu taller than this screen: it is scrolled to first.
            compose.onNodeWithText(CloseOtherPanesCommand).performScrollTo().performClick()
            compose.onNodeWithText("Close the 2 other panes? vim and htop are still running.").assertExists()
            ShadowVeloCore.commands.clear()
            // The dialog's action has the item's words.
            compose.onNodeWithText(CloseOtherPanesCommand).performClick()
            compose.waitForIdle()
            assertEquals(listOf("""{"op":"closeOtherPanes","session":"s","window":"w","block":"one"}"""),
                ShadowVeloCore.commands.filter { it.contains("\"op\":\"close") })
        } finally {
            ShadowVeloCore.commands.clear()
            conn.destroy()
            app.destroy()
        }
    }
}
