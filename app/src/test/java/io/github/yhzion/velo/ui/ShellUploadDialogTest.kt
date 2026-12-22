package io.github.yhzion.velo.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.LaunchKind
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.awaitFirstDial
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The dialog of Upload to Shell Folder… and the launches that come while it is open (#1300, #1311). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ShellUploadDialogTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null

    @After fun stop() {
        ShadowVeloCore.composerTargetAnswer = 0L
        app?.destroy()
        ShadowVeloCore.commands.clear()
    }

    private class HeldDocuments : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
            try { CountDownLatch(1).await(20, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            return null
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
    }

    @Test fun aLaunchThatComesWhileTheDialogIsOpenWaitsAndOpensOnceItCloses() {
        val controller = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        controller.addRemote("Studio", "https://studio.example.com")
        val remote = controller.saved.single()
        val conn = checkNotNull(controller.connectionOf(remote))
        awaitFirstDial(conn)
        ShadowVeloCore.composerTargetAnswer = 7L
        compose.runOnIdle {
            conn.publish(UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s", listOf(TabInfo("w", "shell", block = "a")))),
                session = "s", window = "w", focused = "a", windows = listOf(WindowInfo("w", layout = LayoutNode(block = "a"))), canUploadToShellFolder = true))
        }
        val launches = PaneNotificationLaunches()
        lateinit var input: TerminalInputView
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    input = remember { TerminalInputView(view.context) }
                    Workspace(controller, conn, input, FoldInfo(), null, launches, settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("upload")
        settle()
        compose.onNodeWithTag("palette-row-upload-to-shell-folder").performClick()
        settle()
        compose.onNodeWithText("Add Files…").assertExists()

        val generation = launches.generation
        compose.runOnIdle { launches.open("token", LaunchKind.Pane) }
        settle()
        // The workspace, and the upload in it, stays as it is, and the dialog says what waits.
        assertEquals(generation, launches.generation)
        assertNull(launches.token)
        compose.onNodeWithText("The notification will open when you close this.").assertExists()
        compose.runOnIdle { launches.open("address", LaunchKind.Shortcut) }
        settle()
        compose.onNodeWithText("The shortcut will open when you close this.").assertExists()

        compose.onNodeWithText("Close").performClick()
        settle()
        assertEquals("address", launches.token)
        assertEquals(LaunchKind.Shortcut, launches.kind)
        assertEquals(generation + 1, launches.generation)
    }

    @Test fun duringARunTheDialogSaysWhyItStaysAndCancelAllTakesTheClosesPlace() {
        // A document that is never answered: the run stays in its first item until it is canceled.
        ShadowContentResolver.registerProviderInternal("held.docs", HeldDocuments())
        var closes = 0
        lateinit var queue: ShellUploadQueue
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val target = remember(conn) { ShellUploadTarget(conn, "s", "p", 1L, "Shell pane") }
            VeloTheme {
                ShellUploadDialog(target, isCurrent = { true }, onClose = { closes++ }, onQueue = { queue = it })
            }
        }
        compose.onNodeWithText(UPLOAD_RUNNING).assertDoesNotExist()
        compose.onNodeWithText("Close").assertIsEnabled()
        compose.runOnIdle { queue.add(UploadItem("a.txt", Uri.parse("content://held.docs/document/a"), false)); queue.start() }
        compose.onNodeWithText(UPLOAD_RUNNING).assertExists()
        compose.onNodeWithText("Close").assertDoesNotExist()
        compose.onNodeWithText("Cancel All").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(UPLOAD_RUNNING).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        assertEquals(1, closes)
    }
}
