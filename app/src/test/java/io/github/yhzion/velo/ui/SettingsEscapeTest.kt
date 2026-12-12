package io.github.yhzion.velo.ui

import android.app.Application
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Hardware Escape over the settings (H9, #918): one layer at a time, wherever the focus is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
class SettingsEscapeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var session: SettingsSession
    private lateinit var focusManager: FocusManager
    private var closes = 0

    private fun show(width: Int, start: SettingsRoute, layered: Boolean = true, inSheet: Boolean = false) {
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context) }
            session = rememberSettingsSession(start)
            focusManager = LocalFocusManager.current
            SettingsShellFrame(fake, fake, width, session, layered, onClose = { closes++ }, start = start, inSheet = inSheet)
        }
        compose.waitForIdle()
    }

    private fun title() = compose.onNodeWithTag("settings-page-title")
    private fun escape() {
        compose.onAllNodes(isRoot()).onFirst().pressEscape()
        compose.waitForIdle()
    }

    /** Escape pressed and released on the settings' own window, the sheet, as Android delivers it to a window. */
    private fun escapeOnSheet() {
        val sheet = ShadowDialog.getLatestDialog()
        compose.runOnUiThread {
            sheet.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_ESCAPE))
            sheet.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_ESCAPE))
        }
        compose.waitForIdle()
    }

    @Test fun escapeInTheSettingsOwnWindowStepsBackRatherThanClosingThem() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.About, SettingsLevel.Updates), inSheet = true)
        // The window would close the whole sheet on Escape; the settings take the key first and step back once.
        escapeOnSheet()
        assertEquals(0, closes)
        title().assertTextEquals("About")
        escapeOnSheet()
        assertEquals(1, closes)
    }

    @Test fun onTheUnfoldedScreenEscapeClearsTheSearchThenGoesBackThenCloses() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.About, SettingsLevel.Updates))
        compose.searchInput().performTextInput("undo")
        compose.waitForIdle()
        compose.onNodeWithTag("settings-search-results").assertExists()

        escape()
        assertEquals("", session.query)
        compose.onNodeWithTag("settings-search-results").assertDoesNotExist()
        title().assertTextEquals("Updates")

        escape()
        title().assertTextEquals("About")
        assertEquals(0, closes)

        escape()
        assertEquals(1, closes)
    }

    @Test fun onTheFoldedScreenEscapeGoesToTheCategoryThenTheCategoriesThenClearsTheSearchThenCloses() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey))
        escape()
        title().assertTextEquals("Remotes")
        escape()
        title().assertTextEquals("Settings")
        compose.searchInput().performTextInput("cursor")
        compose.waitForIdle()

        escape()
        assertEquals("", session.query)
        title().assertTextEquals("Settings")
        assertEquals(0, closes)

        escape()
        assertEquals(1, closes)
    }

    @Test fun aHeldEscapeStepsOnceAsItComesUp() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.About, SettingsLevel.Updates))
        val root = compose.onRoot()
        root.performKeyPress(hardwareKey(NativeKeyEvent.ACTION_DOWN))
        for (repeat in 1..3) root.performKeyPress(hardwareKey(NativeKeyEvent.ACTION_DOWN, repeat = repeat))
        compose.waitForIdle()
        title().assertTextEquals("Updates")

        root.performKeyPress(hardwareKey(NativeKeyEvent.ACTION_UP))
        compose.waitForIdle()
        title().assertTextEquals("About")
    }

    @Test fun movingTheFocusBackFromTheFirstRowNeverStopsOnTheSettingsThemselves() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.About))
        val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        fun stops() = compose.onAllNodes(focused, useUnmergedTree = true).fetchSemanticsNodes().size
        // The settings hold the focus as they open; the first move goes to their first row.
        compose.runOnIdle { focusManager.moveFocus(FocusDirection.Next) }
        assertEquals(1, stops())
        // Back from there the focus stays on a row: the settings' own focus, which has nothing to say, is no stop.
        compose.runOnIdle { focusManager.moveFocus(FocusDirection.Previous) }
        assertEquals(1, stops())
    }

    @Test fun escapeReachesTheSettingsFromAFocusedRowThatLeavesWithItsPage() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.About, SettingsLevel.Updates))
        compose.onNodeWithTag("updates-auto-check-row").requestFocus()
        compose.waitForIdle()
        escape()
        title().assertTextEquals("About")
        // The row went with its page: the settings took the focus back, so the next Escape still reaches them.
        escape()
        title().assertTextEquals("Settings")
    }

    @Test fun escapeInTheSearchFieldClearsItsWordsAndLeavesTheFocusThere() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.Keyboard))
        val input = compose.searchInput()
        input.performTextInput("joystick")
        input.requestFocus()
        compose.waitForIdle()
        input.pressEscape()
        compose.waitForIdle()
        assertEquals("", session.query)
        input.assertIsFocused()
        input.pressEscape()
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test fun escapeInADialogOverTheSettingsClosesTheDialogAlone() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes, open = SettingsOpen(addingRemote = RemoteDraft("Lab", "lab.example"))), layered = false)
        compose.onAllNodes(isDialog()).assertCountEquals(1)
        // The dialog is a window of its own, as in the app: the key goes to it, and it closes itself.
        val dialog = ShadowDialog.getLatestDialog()
        compose.runOnUiThread {
            dialog.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_ESCAPE))
            dialog.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_ESCAPE))
        }
        compose.waitForIdle()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        title().assertTextEquals("Remotes")
        assertEquals(0, closes)

        escape()
        title().assertTextEquals("Settings")
    }

    @Test fun escapeInAnAddRemoteDialogWithSomethingTypedAsksBeforeItDropsIt() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes, open = SettingsOpen(addingRemote = RemoteDraft("Lab", "lab.example"))), layered = false)
        compose.onNode(androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("add-remote-address-field")))
            .performTextInput(".net")
        fun escapeTheLatestDialog() {
            val dialog = ShadowDialog.getLatestDialog()
            compose.runOnUiThread {
                dialog.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.KEYCODE_ESCAPE))
                dialog.dispatchKeyEvent(NativeKeyEvent(NativeKeyEvent.ACTION_UP, NativeKeyEvent.KEYCODE_ESCAPE))
            }
            compose.waitForIdle()
        }
        escapeTheLatestDialog()
        // The question is over the dialog: both are there, and nothing was dropped.
        compose.onAllNodes(isDialog()).assertCountEquals(2)
        compose.onNodeWithTag("add-remote-discard-confirm", useUnmergedTree = true).assertExists()
        // Escape in the question keeps editing; the dialog stays.
        escapeTheLatestDialog()
        compose.onAllNodes(isDialog()).assertCountEquals(1)
        compose.onNodeWithTag("add-remote-dialog", useUnmergedTree = true).assertExists()
        title().assertTextEquals("Remotes")
        assertEquals(0, closes)
    }

    @Test fun escapeOverADialogDrawnInTheSameWindowIsTheDialogsAndMovesNothing() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes, open = SettingsOpen(addingRemote = RemoteDraft("Lab", "lab.example"))))
        compose.onNodeWithTag("add-remote-dialog", useUnmergedTree = true).assertExists()
        // The key reaches the settings, as when the dialog took no focus: they leave it to the dialog.
        compose.onNodeWithTag("settings-back").requestFocus()
        escape()
        title().assertTextEquals("Remotes")
        compose.onNodeWithTag("add-remote-dialog", useUnmergedTree = true).assertExists()
        assertEquals(0, closes)
    }
}
