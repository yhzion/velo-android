package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Close Other Tabs from a tab row's menu in the sidebar asks once, and confirming sends the core one intent naming the
 * row's session and tab as the one to keep (#663).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class CloseOtherTabsWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test
    fun confirmingCloseOtherTabsFromATabRowSendsOneIntentThatKeepsThatTab() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        try {
            app.addRemote("one", "https://one.example.ts.net")
            val remote = app.rows.single()
            val conn = checkNotNull(app.connectionOf(remote))
            app.activate(remote.url)
            // The session shows logs; the person keeps work, a tab that is not shown.
            conn.publish(UiState(status = "connected", server = "one", session = "s", window = "w2", focused = "b2",
                sessions = listOf(SessionInfo("s", "build", listOf(
                    TabInfo("w1", label = "work", program = "zsh", block = "b1"),
                    TabInfo("w2", label = "logs", program = "tail", block = "b2", active = true),
                    TabInfo("w3", label = "notes", program = "vim", block = "b3")))),
                windows = listOf(WindowInfo("w2", label = "logs", layout = LayoutNode(block = "b2"))),
                blocks = mapOf("b2" to BlockInfo(program = "tail"))))
            compose.setContent {
                val ctx = LocalContext.current
                // The sidebar's row rules are the core's, which a JVM test cannot load.
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, checkNotNull(app.active), remember { TerminalInputView(ctx) }, FoldInfo(), null,
                            remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
            settle()
            compose.onNodeWithTag("rail-sidebar").performClick()
            settle()
            // A long press on work's row opens its menu; Close Other Tabs is its last item.
            compose.onNodeWithTag("tab-row-w1").performScrollTo().performSemanticsAction(SemanticsActions.OnLongClick)
            settle()
            compose.onNodeWithText(CloseOtherTabsCommand).performScrollTo().performClick()
            settle()
            compose.onNodeWithText("Close the 2 other tabs, “logs” and “notes”? tail and vim are still running.").assertExists()
            ShadowVeloCore.commands.clear()
            // The dialog's action has the item's words.
            compose.onNodeWithText(CloseOtherTabsCommand).performClick()
            settle()
            assertEquals(listOf("""{"op":"closeOtherTabs","session":"s","window":"w1"}"""),
                ShadowVeloCore.commands.filter { it.contains("\"op\":\"close") })
        } finally {
            ShadowVeloCore.commands.clear()
            app.destroy()
        }
    }
}
