package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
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
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Undo Close lasts at Off (#793): a close sends its intent, and its receipt is no undoable close, so the workspace
 * shows no notice and the palette does not list Undo Close. At a minute, as before, the notice follows the state, and
 * at five minutes it stays as long as the state says the close is held, as the issue asks. The notice's close button
 * (#845) hides the notice and leaves the close undoable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class UndoCloseOffWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null

    // Two shell tabs with nothing unread: either closes at once, with no question in the way.
    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        sessions = listOf(SessionInfo("s", "build", listOf(
            TabInfo("w1", label = "logs", program = "zsh", block = "a", atPrompt = true), TabInfo("w2", label = "notes", program = "zsh", block = "b", atPrompt = true)))),
        windows = listOf(WindowInfo("w1", label = "logs", layout = LayoutNode(block = "a")), WindowInfo("w2", label = "notes", layout = LayoutNode(block = "b"))),
        blocks = mapOf("a" to BlockInfo(title = "logs", program = "zsh", atPrompt = true), "b" to BlockInfo(title = "notes", program = "zsh", atPrompt = true)))

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.receipt = { 0 }
        ShadowVeloCore.commands.clear()
    }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The workspace of a remote with [state], its sidebar open on the tab rows. */
    private fun workspace(lasts: UndoCloseLasts): io.github.yhzion.velo.HostConnection {
        val a = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        a.settings.saveUndoCloseLasts(lasts)
        a.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(a.active)
        c.publish(state)
        compose.setContent {
            val view = LocalView.current
            // The palette lists the pane's moves, which ask the pane rules for its neighbours: the stand-in, as a JVM test
            // has no core to load.
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(a, c, remember { TerminalInputView(view.context) }, FoldInfo(), null,
                            remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        return c
    }

    private fun closes() = ShadowVeloCore.commands.filter { "\"op\":\"closeWindow\"" in it }
    private fun rowActions(tab: String) =
        compose.onNodeWithTag("tab-row-$tab").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]

    @OptIn(ExperimentalComposeUiApi::class)
    private fun paletteListsUndoClose(): Boolean {
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("undo")
        settle()
        val listed = runCatching { compose.onNodeWithText(UndoCloseCommand).fetchSemanticsNode() }.isSuccess
        // The palette closes on its scrim, leaving the sidebar's list as it was.
        compose.onNodeWithTag("palette-scrim").performClick()
        settle()
        return listed
    }

    /**
     * Whether the notice's words are cut off where they are drawn. A line laid out for an ellipsis is as wide as the
     * room it was given, so what tells is the words' own width against that room.
     */
    private fun closedNotesIsCut(): Boolean {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Closed notes").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val r = results.single()
        return r.isLineEllipsized(0) || r.multiParagraph.maxIntrinsicWidth > r.layoutInput.constraints.maxWidth
    }

    @Test fun atOffACloseShowsNoNoticeEvenWhenTheStateSaysACloseIsHeld() {
        val c = workspace(UndoCloseLasts.Off)
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        compose.runOnIdle { rowActions("w2").first { it.label == "Close" }.action() }
        settle()
        assertEquals(listOf("""{"op":"closeWindow","session":"s","window":"w2"}"""), closes())
        // The core asked the server for no hold, but even a state that says a close is held shows no notice at Off.
        c.publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed notes").assertDoesNotExist()
        compose.onNodeWithText(UndoCloseCommand).assertDoesNotExist()
        assertTrue(ShadowVeloCore.commands.none { "\"op\":\"undoClose\"" in it })
    }

    @Test fun atAMinuteTheSameCloseShowsItsNotice() {
        val c = workspace(UndoCloseLasts.Minute)
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        compose.runOnIdle { rowActions("w2").first { it.label == "Close" }.action() }
        settle()
        assertEquals(listOf("""{"op":"closeWindow","session":"s","window":"w2"}"""), closes())
        c.publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed notes").assertExists()
        compose.onNodeWithText(UndoCloseCommand).assertExists()
    }

    @Test fun atFiveMinutesTheNoticeStaysAsLongAsTheStateSaysTheCloseIsHeld() {
        val c = workspace(UndoCloseLasts.Minutes5)
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        compose.runOnIdle { rowActions("w2").first { it.label == "Close" }.action() }
        settle()
        c.publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed notes").assertExists()
        compose.onNodeWithText(UndoCloseCommand).assertExists()
        // 10 s after the close, past the six seconds a notice once kept: the state still says the close is held, so
        // the notice and its Undo Close are still there.
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        compose.onNodeWithText("Closed notes").assertExists()
        compose.onNodeWithText(UndoCloseCommand).assertExists()
        // The state says the server keeps the close no longer: the notice goes with its Undo Close.
        c.publish(state.copy(undoCloseAvailable = false, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed notes").assertDoesNotExist()
        compose.onNodeWithText(UndoCloseCommand).assertDoesNotExist()
    }

    @Test fun atOffThePaletteDoesNotListUndoClose() {
        workspace(UndoCloseLasts.Off)
        assertEquals(false, paletteListsUndoClose())
    }

    @Test fun atAMinuteThePaletteListsUndoClose() {
        workspace(UndoCloseLasts.Minute)
        assertEquals(true, paletteListsUndoClose())
    }

    @Test fun theNoticesCloseButtonHidesItAndLeavesTheCloseUndoable() {
        val c = workspace(UndoCloseLasts.Minute)
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        compose.runOnIdle { rowActions("w2").first { it.label == "Close" }.action() }
        settle()
        c.publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed notes").assertExists()
        // At the phone's width, in the sidebar: the name stays whole beside the two controls.
        assertEquals(false, closedNotesIsCut())
        compose.onNodeWithContentDescription(DismissNotice).performClick()
        settle()
        // Hidden at once, and nothing was asked of the server: the close stays made.
        compose.onNodeWithText("Closed notes").assertDoesNotExist()
        assertTrue(ShadowVeloCore.commands.none { "\"op\":\"undoClose\"" in it })
        // It does not come back while the state still says the close is held.
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        compose.onNodeWithText("Closed notes").assertDoesNotExist()
        // The palette's Undo Close still brings the closed tab back.
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("undo")
        settle()
        compose.onNodeWithText(UndoCloseCommand).performClick()
        settle()
        assertEquals(listOf("""{"op":"undoClose","request":42}"""), ShadowVeloCore.commands.filter { "\"op\":\"undoClose\"" in it })
    }
}
