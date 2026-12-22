package io.github.yhzion.velo.ui

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.onNodeWithText
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.theme.UiSize
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A cut error notice opens its whole message on a tap (#1304); one that shows all of it takes no tap. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ErrorDetailTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val moved = "bad_request: the connection dropped before the tab move was confirmed; check both sessions"

    @Test fun aCutNoticeOpensItsWholeMessageWhichStaysAfterTheNoticeAndCopies() {
        val conn = fakeConnection(context, UiState())
        var whole by mutableStateOf<String?>(null)
        try {
            compose.setContent {
                VeloTheme {
                    Box(Modifier.width(411.dp)) { ErrorNotice(conn, Modifier.testTag("error"), onShowAll = { whole = it }) }
                    ErrorNoticeTimer(conn)
                    whole?.let { ErrorDetailDialog(it) { whole = null } }
                }
            }
            compose.runOnIdle { conn.error = "No app opens it." }
            compose.onNodeWithTag("error").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick)).performTouchInput { click() }
            compose.waitForIdle()
            assertNull(whole)

            compose.runOnIdle { conn.error = moved }
            compose.onNodeWithTag("error").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performTouchInput { click() }
            compose.waitForIdle()
            compose.onNodeWithTag("error-detail-body").assertTextEquals(moved)
            // The notice goes after its time; the message it opened does not.
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitForIdle()
            assertNull(conn.error)
            compose.onNodeWithTag("error-detail-body").assertTextEquals(moved)
            compose.onNodeWithTag("error-detail-confirm").performClick()
            compose.waitForIdle()
            assertNull(whole)
            assertEquals(moved, context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        } finally {
            conn.destroy()
        }
    }

    @Test fun theWorkspacesNoticeOpensItToo() {
        val conn = fakeConnection(context, UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s")), session = "s", window = "w",
            focused = "a", windows = listOf(WindowInfo("w", layout = LayoutNode(block = "a")))))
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
            compose.runOnIdle { conn.error = moved }
            compose.waitForIdle()
            compose.onNodeWithText(moved, useUnmergedTree = true).performTouchInput { click() }
            compose.waitForIdle()
            compose.onNodeWithTag("error-detail-body").assertTextEquals(moved)
        } finally {
            conn.destroy()
            app.destroy()
        }
    }
}
