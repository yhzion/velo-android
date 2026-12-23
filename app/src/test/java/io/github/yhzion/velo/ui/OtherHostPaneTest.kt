package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.awaitFirstDial
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.ForwardInfo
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a pane of another machine of the remote (#1330) makes in the workspace: a tap on a `localhost` link, Forward
 * Port…, a link Rex was asked to open and Upload to Shell Folder… are for the machine the pane, or the request, names.
 * The server's own port 5173 is forwarded already, under both names a pane may use for it, and stands for none of them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class OtherHostPaneTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var app: AppController
    private lateinit var conn: HostConnection
    private lateinit var input: TerminalInputView

    /** The pane, by the name the fake core answers a pane's ports for ([ShadowVeloCore.ports]). */
    private val shell = "block:one"
    private val link = loopbackLink("http://localhost:5173/")!!
    private val here = listOf(ForwardInfo("f", "localhost", 5173, 5173, 0), ForwardInfo("g", "127.0.0.1", 5173, 41000, 0))

    @After fun stop() {
        ShadowVeloCore.composerTargetAnswer = 0L
        ShadowVeloCore.ports = null
        ShadowVeloCore.forwards.clear()
        if (::app.isInitialized) app.destroy()
        ShadowVeloCore.commands.clear()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(400)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun publish(rexHost: String?, forwards: List<ForwardInfo> = here) = compose.runOnIdle {
        conn.publish(UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s", listOf(TabInfo("w", "shell", block = shell)))),
            session = "s", window = "w", focused = shell, windows = listOf(WindowInfo("w", label = "build", layout = LayoutNode(block = shell))),
            blocks = mapOf(shell to BlockInfo(program = "zsh", rexHost = rexHost)), forwards = forwards, controlApiRevision = 48, canUploadToShellFolder = true))
    }

    /** The workspace of the remote Studio over one shell that runs where [rexHost] says ([BlockInfo.rexHost]). */
    private fun show(rexHost: String?) {
        app = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("Studio", "https://studio.example.com")
        conn = checkNotNull(app.active)
        awaitFirstDial(conn)
        ShadowVeloCore.composerTargetAnswer = 7L
        publish(rexHost)
        compose.setContent {
            val context = LocalContext.current
            input = remember { TerminalInputView(context) }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box {
                        AndroidView({ input }, Modifier.size(1.dp))
                        Workspace(app, conn, input, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
    }

    private fun tap(tap: LinkTap) {
        compose.runOnIdle {
            val pane = (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().single { it.block == shell }
            pane.onLink(tap) { error("the link opens nothing") }
        }
        settle()
    }

    private fun rexOpen(rexHost: String?) {
        val request = UrlOpenRequest("7", link.url, UrlOpenRequest.Loopback("http", "localhost", 5173, "/"), block = shell, rexHost = rexHost)
        compose.runOnIdle { app.urlOpenTaker!!(conn, request) }
        settle()
    }

    /** Whether the forward question of another machine is on screen; it is answered with [button]. */
    private fun answered(button: String) {
        compose.onNodeWithText("Forward port 5173?").assertExists()
        compose.onNodeWithText("Velo forwards port 5173 of another machine of Studio to this phone.", substring = true).assertExists()
        assertTrue("nothing is forwarded before the answer", ShadowVeloCore.forwards.isEmpty())
        compose.onNodeWithText(button).performClick()
        settle()
    }

    /** The one forward asked of the core since the last look: its pane, the machine it names and its port. */
    private fun asked(): Triple<String, String?, String> {
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.forwards.isNotEmpty() }
        return ShadowVeloCore.forwards.single().also { ShadowVeloCore.forwards.clear() }
    }

    private fun forwardPort() {
        ShadowVeloCore.ports = """{"status":"ok","total":1,"ports":[{"port":5173,"address":"127.0.0.1","target":"127.0.0.1","process":"vite"}]}"""
        compose.onNodeWithTag("rail-pane-menu").performClick()
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().performClick()
        settle()
        val row = "forward-port-row-127.0.0.1-5173"
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithTag(row).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithTag(row).performScrollTo().performClick()
        settle()
    }

    /** Opens Upload to Shell Folder… from the palette: the line that says where the files go. */
    private fun upload() {
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("upload")
        settle()
        compose.onNodeWithTag("palette-row-upload-to-shell-folder").performClick()
        settle()
        compose.onNodeWithText("Add Files…").assertExists()
    }

    @Test fun eachWayToThePortOfAPaneOfAnotherMachineAsksAndForwardsFromThatMachine() {
        show(rexHost = "host:1")
        tap(LinkTap.Forward(link))
        answered("Cancel")
        assertTrue(ShadowVeloCore.forwards.isEmpty())
        tap(LinkTap.Forward(link))
        answered("Forward")
        assertEquals(Triple(shell, null, "localhost:5173"), asked())
        // A link the terminal did not show gets the same question, not the one for a forward that is open.
        tap(LinkTap.Hidden(LinkTap.Forward(link)))
        answered("Forward")
        assertEquals(Triple(shell, null, "localhost:5173"), asked())
        forwardPort()
        answered("Forward")
        assertEquals(Triple(shell, null, "127.0.0.1:5173"), asked())
        rexOpen(rexHost = "host:1")
        answered("Forward")
        assertEquals(Triple(shell, "host:1", "localhost:5173"), asked())
    }

    @Test fun aForwardOfThePanesOwnMachineIsUsedAgainAndNotForAThirdOne() {
        show(rexHost = "host:1")
        publish("host:1", here + ForwardInfo("h", "localhost", 5173, 41001, 0, rexHost = "host:1"))
        tap(LinkTap.Forward(link))
        compose.onNodeWithText("Forward port 5173?").assertDoesNotExist()
        assertEquals(Triple(shell, null, "localhost:5173"), asked())
        rexOpen(rexHost = "host:1")
        assertEquals(Triple(shell, "host:1", "localhost:5173"), asked())
        rexOpen(rexHost = "host:2")
        answered("Cancel")
        publish("host:2", here + ForwardInfo("h", "localhost", 5173, 41001, 0, rexHost = "host:1"))
        tap(LinkTap.Forward(link))
        answered("Cancel")
        assertTrue(ShadowVeloCore.forwards.isEmpty())
    }

    /** The pane that asked is not shown, so the shown one, of another machine, carries the request: the server's own port is meant. */
    @Test fun aRequestedLinkOfTheServersOwnMachineIsNotThatOfThePaneItGoesThrough() {
        show(rexHost = "host:1")
        rexOpen(rexHost = null)
        compose.onNodeWithText("Forward port 5173?").assertDoesNotExist()
        assertEquals(Triple(shell, "", "localhost:5173"), asked())
    }

    @Test fun aPaneOfTheServersOwnMachineIsAsBefore() {
        show(rexHost = null)
        tap(LinkTap.Forward(link))
        compose.onNodeWithText("Forward port 5173?").assertDoesNotExist()
        assertEquals(Triple(shell, null, "localhost:5173"), asked())
        tap(LinkTap.Hidden(LinkTap.Forward(link)))
        compose.onNodeWithText("Open http link?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        tap(LinkTap.Hidden(LinkTap.File("/srv/a.png")))
        compose.onNodeWithText("Velo downloads the file from Studio and opens it on this phone.", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        upload()
        // The dialog's line, not the pane's own caption behind it.
        compose.onNode(hasText("Studio · build") and !hasTestTag("pane-caption-title")).assertExists()
    }

    @Test fun aQuestionAboutAPaneOfAnotherMachineNamesThatMachine() {
        show(rexHost = "host:1")
        tap(LinkTap.Hidden(LinkTap.File("/srv/a.png")))
        compose.onNodeWithText("Velo downloads the file from another machine of Studio and opens it on this phone.", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        compose.runOnIdle { app.urlOpenTaker!!(conn, UrlOpenRequest("8", "file:///srv/a.png", block = shell, file = UrlOpenRequest.RemoteFile("/srv/a.png"))) }
        settle()
        compose.onNodeWithText("Velo downloads it from another machine of Studio and opens it on this phone.", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        compose.onNodeWithTag("rail-pane-menu").performClick()
        compose.onNodeWithText("Compose…").performScrollTo().performClick()
        settle()
        compose.onNodeWithText("Another machine of Studio · build").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        upload()
        compose.onNodeWithText("Another machine of Studio · build").assertExists()
        assertNull(conn.error)
    }
}
