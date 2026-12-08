package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.ShadowTailnetNative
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
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A file dialog the workspace draws is a question for a request of Rex (#791, the review of round 1 of #811): while
 * the question before an app package waits, a `mailto:` request is answered `busy` and its own question is not put
 * over it. The wiring is [Workspace]'s: `UrlOpens` counts the dialogs [RemoteFileOpener] holds, and the person's
 * finger stays over the dialog it was about to answer.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowTailnetNative::class], instrumentedPackages = [CorePackage])
class FileDialogQuestionWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var app: AppController
    private val opener = RemoteFileOpener.of(ApplicationProvider.getApplicationContext())

    @After fun close() {
        opener.question?.let { opener.dismiss(it) }
        opener.question = null
        if (::app.isInitialized) app.destroy()
        ShadowVeloCore.commands.clear()
    }

    @Test
    fun aMailRequestOverAnAppPackagesQuestionIsAnsweredBusyAndAsksNothingItself() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val state = UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s")), session = "s",
            window = "w", focused = "one", windows = listOf(WindowInfo("w", layout = LayoutNode(block = "one"))),
            blocks = mapOf("one" to BlockInfo(program = "zsh")))
        val conn = fakeConnection(context, state)
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        try {
            // The question before an app package, as a download that ended under it leaves it.
            opener.question = FileQuestion(conn, File("tool.apk"), "application/vnd.android.package-archive")
            compose.setContent {
                val ctx = LocalContext.current
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalReorderRules provides FakeReorderRules(),
                    LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                ) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, conn, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
            compose.onNodeWithText("Install tool.apk?").assertExists()
            val taker = checkNotNull(app.urlOpenTaker)
            ShadowVeloCore.commands.clear()
            taker(conn, UrlOpenRequest("8", "mailto:a@b.c?subject=hi", mail = true))
            compose.waitForIdle()
            // The request hears Busy, so its caller does not wait its ten seconds out...
            assertTrue(
                ShadowVeloCore.commands.toString(),
                ShadowVeloCore.commands.any { "\"op\":\"urlOpened\"" in it && "\"outcome\":\"busy\"" in it },
            )
            // ...and its question is not over the one the person may be about to answer.
            compose.onNodeWithText("Install tool.apk?").assertExists()
            compose.onNodeWithText("Open mail link?").assertDoesNotExist()
        } finally {
            conn.destroy()
        }
    }
}
