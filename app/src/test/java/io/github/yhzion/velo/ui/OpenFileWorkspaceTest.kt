package io.github.yhzion.velo.ui

import android.app.Application
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.awaitFirstDial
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
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

/**
 * Where Open File… of Rex Blocks puts its pane (#1331): beside the pane the tab draws in focus, on the side Split Auto
 * takes for the size that pane settles in once the page's keyboard is gone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class OpenFileWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var app: AppController
    private lateinit var conn: HostConnection
    private lateinit var input: TerminalInputView
    private lateinit var view: View
    private val surface = Surface(SurfaceTexture(0))

    /** Every request after the catalog, which lists the viewer. The server refuses each, so the page stays. */
    private val opened = CopyOnWriteArrayList<String>()

    @Before fun reset() {
        ShadowVeloCore.resetRex()
        ShadowVeloCore.rexReply = { _, request ->
            if ("catalog" in request) """{"viewer":true}""" else """{"code":"ServerRefused"}""".also { opened += request }
        }
    }

    @After fun stop() {
        ShadowVeloCore.resetRex()
        if (::app.isInitialized) app.destroy()
        surface.release()
        ShadowVeloCore.commands.clear()
    }

    private fun settle(millis: Long = 600) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    /** The server's focus is on a pane that is minimized: the tab draws the other one, `block:a`, in focus. */
    private fun publish(session: String) = compose.runOnIdle {
        conn.publish(UiState(status = "connected", server = "velo", session = session, window = "w", focused = "block:m",
            sessions = listOf("s", "t").map { SessionInfo(it, it, listOf(TabInfo("w", "shell", block = "block:a"))) },
            windows = listOf(WindowInfo("w", label = "build", layout = LayoutNode(block = "block:a"), minimized = true, minimizedBlocks = listOf("block:m"))),
            blocks = mapOf("block:a" to BlockInfo(program = "zsh"), "block:m" to BlockInfo(program = "zsh")), controlApiRevision = 48))
    }

    private fun show() {
        app = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("Studio", "https://studio.example.com")
        conn = checkNotNull(app.active)
        awaitFirstDial(conn)
        publish("s")
        compose.setContent {
            view = LocalView.current
            input = remember { TerminalInputView(view.context) }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, conn, input, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
    }

    /** The pane as the tab draws it, in dp. */
    private fun draw(width: Int, height: Int) = compose.runOnIdle {
        val density = view.resources.displayMetrics.density
        conn.surface("block:a", surface, (width * density).toInt(), (height * density).toInt())
    }

    /** The keyboard over the window, [height] dp tall, as the window tells the workspace; 0 when it is gone. */
    private fun keyboard(height: Int) = compose.runOnIdle {
        ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (height * view.resources.displayMetrics.density).toInt()))
            .setVisible(WindowInsetsCompat.Type.ime(), height > 0).build())
    }

    private fun command(typed: String, name: String) {
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(typed)
        settle()
        compose.onNodeWithText(name).performClick()
    }

    /** Opens Open File… as a person does, from the palette, and types [path]. */
    private fun type(path: String) {
        command("rex blocks", "Rex Blocks…")
        waitFor("Open File…")
        compose.onNodeWithText("Open File…").performScrollTo().assertIsEnabled().performClick()
        settle()
        compose.onNode(field).performTextInput(path)
    }

    /** The overview's stage takes a scroll only while its cards show. */
    private val overview = hasTestTag("overview-stage") and SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy)
    private val field = hasSetTextAction() and hasContentDescription("Remote file or folder")

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    /** Taps Open and waits for the one request it makes. */
    private fun request(): String {
        opened.clear()
        compose.onNodeWithText("Open").performClick()
        settle()
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); opened.isNotEmpty() }
        waitFor("The server refused the request. Check the path, port or permissions.")
        return opened.single()
    }

    private fun beside(side: String) = """{"action":"viewer","path":"/etc/hosts","block":"block:a","side":"$side"}"""

    @Test fun theFileOpensBesideTheDrawnPaneOnTheSideItsShapeGives() {
        show()
        draw(360, 700)
        type("/etc/hosts")
        assertEquals(beside("below"), request())
        // The phone was turned: the same pane is wide now.
        draw(760, 300)
        assertEquals(beside("right"), request())
        // Nothing went out as Split Auto would send it, which would make a shell.
        assertTrue(ShadowVeloCore.commands.none { "\"split\"" in it })
    }

    @Test fun thePaneIsMeasuredOnceThePagesKeyboardIsGone() {
        show()
        draw(393, 700)
        type("/etc/hosts")
        // The keyboard of the page squeezes the pane behind it into a wide one.
        keyboard(400)
        draw(393, 300)
        compose.onNodeWithText("Open").performClick()
        settle()
        assertTrue("nothing is sent while the keyboard stands", opened.isEmpty())
        compose.onNodeWithText("Opening…").assertExists()
        keyboard(0)
        draw(393, 700)
        settle()
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); opened.isNotEmpty() }
        assertEquals(beside("below"), opened.single())
    }

    @Test fun aPageThatStillMeasuresGoesWithItsSessionAndOpensNothingInTheNext() {
        show()
        draw(393, 700)
        type("/etc/hosts")
        keyboard(400)
        compose.onNodeWithText("Open").performClick()
        settle()
        compose.onNodeWithText("Opening…").assertExists()
        publish("t")
        settle()
        compose.onNodeWithText("Opening…").assertDoesNotExist()
        keyboard(0)
        draw(393, 700)
        settle(3_500)
        assertTrue(opened.isEmpty())
    }

    /** The overview draws cards in the panes' place, so no pane has its size until it closes (#1343). */
    @Test fun theTabOverviewClosesForTheFile() {
        show()
        command("tab overview", ShowTabOverview)
        settle()
        compose.onNode(overview).assertExists()
        type("/etc/hosts")
        compose.onNode(overview).assertExists()
        compose.onNodeWithText("Open").performClick()
        settle(1_500)
        compose.onNode(overview).assertDoesNotExist()
        draw(360, 700)
        settle()
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); opened.isNotEmpty() }
        assertEquals(beside("below"), opened.single())
    }

    @Test fun withoutRoomBesideThePaneNothingIsSentAndThePathStays() {
        show()
        type("/etc/hosts")
        // The pane has no size: it is not drawn yet.
        compose.onNodeWithText("Open").performClick()
        settle(3_500)
        compose.onNodeWithText("The pane is not visible yet. Try again.").assertExists()
        draw(150, 140)
        compose.onNodeWithText("Open").performClick()
        settle()
        compose.onNodeWithText("This pane is too small to split automatically.").assertExists()
        compose.onNode(field).assertTextEquals("/etc/hosts")
        assertTrue(opened.isEmpty())
        // The page says it, and not the workspace behind it as well.
        assertNull(conn.error)
        draw(360, 700)
        assertEquals(beside("below"), request())
    }
}
