package io.github.yhzion.velo.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The workspace's windows as Android makes the activity again (#1367): one that is open stays open with what was typed or
 * chosen in it, and one whose subject went closes as it always does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class, ShadowEndPullNative::class],
    instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecreatedWindowsTest : RecreatedWorkspace() {
    @Before @After fun forget() {
        ShadowVeloCore.finds.clear()
        ShadowVeloCore.selection = ""
    }

    /** The text input of the field whose parts are named by [prefix]. */
    private fun input(prefix: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("$prefix-field")))

    private fun field(text: String) = compose.onNode(hasSetTextAction() and hasText(text))

    /** Opens Find in Pane… from the pane's menu and types [words]. */
    private fun search(words: String) {
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        compose.onNodeWithText("Find in Pane…").performScrollTo().performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("pane-search-bar"))).performTextInput(words)
        settle()
    }

    @Test fun aNameBeingTypedStaysAndRenamesWhatItWasAskedFor() {
        palette(RenameTabCommand)
        input("rename").performTextReplacement("builds")
        settle()
        makeAgain()
        field("builds").assertIsDisplayed()
        compose.onNodeWithText("Rename").performClick()
        settle()
        field("builds").assertDoesNotExist()
        makeAgain()
        field("builds").assertDoesNotExist()
    }

    @Test fun aRemoteBeingAddedStaysWithItsLabelAndAddress() {
        palette(AddRemoteCommand)
        input("add-remote-label").performTextInput("Attic")
        input("add-remote-address").performTextInput("https://attic.example.ts.net")
        settle()
        makeAgain()
        field("Attic").assertIsDisplayed()
        field("https://attic.example.ts.net").assertIsDisplayed()
        // Leaving it still asks: what was typed counts as typed in the new activity too.
        compose.onNodeWithText("Cancel").performClick()
        settle()
        compose.onNodeWithText("Discard this remote?").assertIsDisplayed()
        makeAgain()
        compose.onNodeWithText("Discard").performClick()
        settle()
        field("Attic").assertDoesNotExist()
        assertEquals(listOf("Studio"), app.saved.map { it.label })
    }

    @Test fun thePaletteStaysWithItsSearch() {
        openPalette()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("copy mo")
        settle()
        makeAgain()
        field("copy mo").assertIsDisplayed()
    }

    @Test fun aSearchInAPaneStaysAndIsNotEndedInTheCore() {
        search("error")
        ShadowVeloCore.finds.clear()
        makeAgain()
        field("error").assertIsDisplayed()
        assertEquals("the search is not cleared", emptyList<String>(), ShadowVeloCore.finds.filter { it.startsWith("pane::") })
    }

    @Test fun aSearchInAPaneEndsInTheCoreWithTheWorkspace() {
        search("error")
        ShadowVeloCore.finds.clear()
        workspaceShown = false
        settle()
        assertEquals(1, ShadowVeloCore.finds.count { it.startsWith("pane::") })
    }

    @Test fun copyModeStaysWithWhatIsSelected() {
        palette("Copy Mode")
        compose.onNodeWithText("Copy mode", substring = true).assertIsDisplayed()
        ShadowVeloCore.selection = "chosen"
        makeAgain()
        compose.onNodeWithText("Copy mode", substring = true).assertIsDisplayed()
        assertEquals("chosen", ShadowVeloCore.selection)
        workspaceShown = false
        settle()
        assertEquals("the core leaves copy mode with the workspace", "", ShadowVeloCore.selection)
    }

    @Test fun aQuestionBeforeACloseStaysAndGoesOnce() {
        app.settings.saveConfirmClose(ConfirmClose.Always)
        palette("Close Tab")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        makeAgain()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        settle()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        makeAgain()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test fun aQuestionWhoseTabWentMeanwhileCloses() {
        app.settings.saveConfirmClose(ConfirmClose.Always)
        palette("Close Tab")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        makeAgain()
        conn.publish(state("pane").copy(window = "v", focused = "other", windows = listOf(WindowInfo("v", label = "v", layout = LayoutNode(block = "other"))),
            sessions = listOf(SessionInfo("s", "s", listOf(TabInfo("v", label = "v", panes = 1, active = true))))))
        settle()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test fun aQuestionBeforeAPasteStaysAndPastesOnceOnlyWhenAnswered() {
        val before = ShadowVeloCore.texts.size
        compose.runOnIdle { input.pasteTextIntoPane(conn, "pane", "one\ntwo") }
        settle()
        compose.onNodeWithText("Paste").assertIsDisplayed()
        makeAgain()
        assertEquals("nothing is pasted unasked", before, ShadowVeloCore.texts.size)
        compose.onNodeWithText("Paste").performClick()
        settle()
        assertEquals(listOf("one\ntwo"), ShadowVeloCore.texts.drop(before).map { it.second })
        compose.onNodeWithText("Paste").assertDoesNotExist()
    }

    @Test fun aQuestionBeforeAPasteFromThePaneMenuStaysAndPastesOnceOnlyWhenAnswered() {
        val before = ShadowVeloCore.texts.size
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Velo", "make\nmake test"))
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        compose.onNodeWithText("Paste").performClick()
        settle()
        compose.onNodeWithText(PasteRunsLinesText).assertIsDisplayed()
        makeAgain()
        compose.onNodeWithText(PasteRunsLinesText).assertIsDisplayed()
        assertEquals(before, ShadowVeloCore.texts.size)
        compose.onNodeWithText("Paste").performClick()
        settle()
        assertEquals(listOf("make\nmake test"), ShadowVeloCore.texts.drop(before).map { it.second })
        compose.onNodeWithText(PasteRunsLinesText).assertDoesNotExist()
    }

    @Test fun aScriptsQuestionStaysWithWhatWasTypedAndIsDeclinedWithTheWorkspace() {
        val said = mutableListOf<String>()
        val link = object : PromptLink {
            override val live = true
            override fun answered(call: String, answer: PromptAnswer) { said += "answered $call $answer" }
            override fun declined(call: String, busy: Boolean) { said += "declined $call" }
        }
        compose.runOnIdle { app.scriptPrompt = HeldPrompt(link, ScriptPrompt("1", action = "prompt", kind = "input", title = "Branch", value = "main"), "Studio") }
        settle()
        field("main").performTextReplacement("topic")
        settle()
        makeAgain()
        field("topic").assertIsDisplayed()
        assertEquals("the script still waits", emptyList<String>(), said)
        assertEquals("one workspace shows questions", 1, app.promptHosts)
        workspaceShown = false
        settle()
        assertEquals(listOf("declined 1"), said)
        assertEquals(0, app.promptHosts)
    }

    @Test fun theSidebarStaysWithItsFilter() {
        palette(ToggleSidebarCommand)
        compose.onNode(hasSetTextAction() and hasContentDescription("Filter")).performTextInput("stu")
        settle()
        makeAgain()
        field("stu").assertIsDisplayed()
    }

    @Test fun theFullScreenOfATabStays() {
        palette(EnterTabFullScreen)
        makeAgain()
        openPalette()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("full screen")
        settle()
        compose.onNodeWithText(ExitTabFullScreen).assertIsDisplayed()
    }
}
