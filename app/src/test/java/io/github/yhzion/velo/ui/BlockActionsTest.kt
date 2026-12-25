package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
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
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Block Actions… in the menu of a file browser's or another creator's pane (#1388): the list is the block's own, asked
 * for at the tap; an action goes to the core as the block named it; one that opens a text field in the block is typed
 * into it once the pane has the focus, and the keyboard comes up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class BlockActionsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val shell = "a"
    private val files = "b"
    private val window = WindowInfo("w", label = "logs", layout = LayoutNode(dir = "row", first = LayoutNode(block = shell), second = LayoutNode(block = files)))
    private val browser = BlockInfo(title = "Files", terminalApi = false)
    private var app: AppController? = null
    private var made: HostConnection? = null
    private var open by mutableStateOf(true)
    private val typed = mutableListOf<Pair<String, String>>()

    private fun state(focused: String = shell, info: BlockInfo = browser) = UiState(status = "connected", server = "velo", session = "s", window = window.id,
        focused = focused, windows = listOf(window),
        sessions = listOf(SessionInfo("s", "build", listOf(TabInfo(window.id, label = "logs", block = shell, panes = 2, terminalBlocks = listOf(shell, files))))),
        blocks = mapOf(shell to BlockInfo(title = "zsh"), files to info))

    @Before @After fun forget() {
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.texts.clear()
        ShadowVeloCore.blockActionLists.clear()
        ShadowVeloCore.blockActionsAsked.clear()
    }

    @After fun destroy() {
        app?.destroy()
        made?.destroy()
    }

    private fun answers(actions: String) {
        ShadowVeloCore.blockActionLists[files] = """{"status":"ok","actions":[$actions]}"""
    }

    /** The menu of the files pane, opened anew. */
    private fun menu(): HostConnection {
        val conn = fakeConnection(ApplicationProvider.getApplicationContext<Application>(), state()).also { made = it }
        compose.setContent {
            VeloTheme {
                Box {
                    PaneMenu(window, files, { open = false }, conn, onCopyMode = {}, onAutoSplit = {}, onFind = {}, onNotifications = {}, onClose = {},
                        onCloseOthers = { _, _ -> }, onCompose = { _, _ -> }, showing = { it }, keyboard = true, expanded = open, onMoveToNewTab = {},
                        onForwardPort = {}, onTypeInto = { block, text -> typed += block to text })
                }
            }
        }
        compose.waitForIdle()
        ShadowVeloCore.commands.clear()
        return conn
    }

    private fun says(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun await(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        says(text)
    }

    /** Opens the list from the pane menu and waits for [text] in it. */
    private fun list(text: String) {
        open = true
        compose.waitForIdle()
        compose.onNodeWithText(BlockActionsCommand).performScrollTo().performClick()
        await(text)
    }

    private fun commands() = ShadowVeloCore.commands.toList().also { ShadowVeloCore.commands.clear() }

    @Test fun anActionGoesToTheCoreAsTheBlockNamedItAndTheMenuCloses() {
        answers("""{"title":"Toggle Hidden Files","method":"com.superlogical.fs.toggle_hidden","checked":true},
            {"title":"Go to Downloads","method":"com.superlogical.fs.go_to","args":{"path":"~/Downloads"},"checked":false},
            {"title":"Open","method":"com.superlogical.fs.open_entry","checked":false,"disabledReason":"Nothing is selected."},
            {"title":"Toggle Line Wrapping","method":"com.superlogical.fs.toggle_wrap","checked":true,"disabledReason":"Not in this view."}""")
        menu()
        assertTrue("asked only at the tap", ShadowVeloCore.blockActionsAsked.isEmpty())
        list("Toggle Hidden Files")
        assertEquals(listOf(files), ShadowVeloCore.blockActionsAsked.toList())
        // In the place of the pane menu, with what is on and why one cannot be done.
        assertFalse(says("Rename Pane…") || says("Copy mode"))
        compose.onNodeWithText("Toggle Hidden Files").assert(hasText("On"))
        compose.onNodeWithText("Go to Downloads").assert(!hasText("On"))
        compose.onNodeWithText("Open").assertIsNotEnabled().assert(hasText("Nothing is selected."))
        compose.onNodeWithText("Toggle Line Wrapping").assertIsNotEnabled().assert(hasText("On · Not in this view."))
        assertEquals(emptyList<String>(), commands())

        compose.onNodeWithText("Toggle Hidden Files").performClick()
        compose.waitForIdle()
        assertFalse(open)
        assertEquals(listOf("""{"op":"blockAction","block":"b","method":"com.superlogical.fs.toggle_hidden"}"""), commands())

        // Opened again, the menu is the pane's, and the list is asked for anew.
        list("Go to Downloads")
        assertEquals(2, ShadowVeloCore.blockActionsAsked.size)
        compose.onNodeWithText("Go to Downloads").performClick()
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"blockAction","block":"b","method":"com.superlogical.fs.go_to","args":{"path":"~/Downloads"}}"""), commands())
        assertTrue(typed.isEmpty())
    }

    @Test fun aBlockWithoutActionsAndAnAnswerThatDidNotComeAreSaid() {
        menu()
        // No answer of the core's, a refusal in the server's words, and a block that lists nothing.
        list(BlockActionsFailedText)
        open = false
        ShadowVeloCore.blockActionLists[files] = """{"status":"error","code":"block_unavailable","message":"The block is starting."}"""
        compose.waitForIdle()
        list("The block is starting.")
        for ((code, words) in listOf("not_found" to "This pane is gone.", "UnknownBlock" to "This pane is gone.", "NotConnected" to "The remote is not connected.",
            "Unavailable" to PaneUnavailableText)) {
            open = false
            ShadowVeloCore.blockActionLists[files] = """{"status":"error","code":"$code"}"""
            compose.waitForIdle()
            list(words)
        }
        open = false
        answers("")
        compose.waitForIdle()
        list(NoBlockActionsText)
        assertFalse(says(BlockActionsFailedText) || says("Loading…"))
        assertEquals(emptyList<String>(), commands())
    }

    @Test fun aBlockThatStopsWhileItsListIsOpenTakesNoAction() {
        answers("""{"title":"Refresh Folder","method":"com.superlogical.fs.reload"}""")
        val conn = menu()
        list("Refresh Folder")
        compose.onNodeWithText("Refresh Folder").assertIsEnabled()
        conn.publish(state(info = browser.copy(unavailableReason = "The Files plugin stopped.")))
        compose.waitForIdle()
        compose.onNodeWithText("Refresh Folder").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), commands())
    }

    @Test fun aTapOnAnItemDrawnBeforeTheBlockStoppedReachesNothing() {
        answers("""{"title":"Refresh Folder","method":"com.superlogical.fs.reload"}""")
        val conn = menu()
        list("Refresh Folder")
        // No frame is drawn after the news, so the item still looks as it did.
        compose.mainClock.autoAdvance = false
        conn.publish(state(info = browser.copy(unavailableReason = "The Files plugin stopped.")))
        shadowOf(Looper.getMainLooper()).idle()
        compose.onNodeWithText("Refresh Folder").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertFalse(open)
        assertEquals(emptyList<String>(), commands())
    }

    private lateinit var input: TerminalInputView

    /** The workspace with the shell focused beside the files pane, whose list has an action that asks for text. */
    private fun workspace(): HostConnection {
        answers("""{"title":"Filter This Folder","method":"com.superlogical.fs.filter","press":"/"}""")
        val a = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        a.addRemote("velo", "https://velo.example.ts.net")
        val conn = checkNotNull(a.active)
        conn.publish(state())
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(a, conn, remember { TerminalInputView(view.context) }.also { input = it }, FoldInfo(), null,
                        remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        if (keyboardUp()) compose.runOnIdle { input.hideTerminalKeyboard() }
        settle()
        assertFalse(keyboardUp())
        commands()
        return conn
    }

    private fun keyboardUp() = shadowOf(input.context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible

    /** Filter This Folder from the menu of the files pane, which has not the focus. */
    private fun filterBesideTheFocus() {
        compose.runOnIdle { input.onPaneMenuShortcut!!.invoke() }
        settle()
        compose.onNode(hasText("Pane 2", substring = true)).performClick()
        settle()
        compose.onNodeWithText(BlockActionsCommand).performScrollTo().performClick()
        await("Filter This Folder")
        compose.onNodeWithText("Filter This Folder").performClick()
        settle()
    }

    @Test fun aFocusThatDoesNotComeInTimeLeavesTheTextUntyped() {
        val conn = workspace()
        filterBesideTheFocus()
        compose.mainClock.advanceTimeBy(3_000)
        settle()
        // The person goes to the pane by themselves, long after.
        conn.publish(state(focused = files))
        settle()
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts.toList())
        assertFalse(keyboardUp())
    }

    @Test fun goingToAThirdPaneBeforeTheFocusComesDropsTheText() {
        val conn = workspace()
        filterBesideTheFocus()
        // The person goes to a third pane, and to the files pane after it: that is no wish to filter.
        compose.runOnIdle { conn.op("focus", "block" to "c") }
        conn.publish(state(focused = files))
        settle()
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts.toList())
        assertFalse(keyboardUp())
    }

    @Test fun anActionThatAsksForTextIsTypedIntoTheFocusedBlockAndTheKeyboardComesUp() {
        val conn = workspace()
        filterBesideTheFocus()
        // Typed now, what follows would go to the shell: the pane is focused first.
        assertEquals(listOf("""{"op":"focus","block":"b"}"""), commands().filter { "focus" in it })
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts.toList())
        conn.publish(state(focused = files))
        settle()
        assertEquals(listOf(files to "/"), ShadowVeloCore.texts.toList())
        assertTrue(keyboardUp())

        // From the menu of the focused pane it is typed at once, and once.
        ShadowVeloCore.texts.clear()
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        compose.onNodeWithText(BlockActionsCommand).performScrollTo().performClick()
        await("Filter This Folder")
        compose.onNodeWithText("Filter This Folder").performClick()
        settle()
        assertEquals(listOf(files to "/"), ShadowVeloCore.texts.toList())
        assertTrue(commands().none { "\"op\":\"focus\"" in it || "blockAction" in it })
    }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}
