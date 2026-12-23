package io.github.yhzion.velo.ui

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.rules.ActivityScenarioRule
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Terminal › New Sessions › Default folder (#1335): the folder typed there is kept, and told to every remote's
 * core, once the person is done with it, at the keyboard's Done or as they leave the field or the page. Before that, and
 * for a text no server starts a session in, nothing is kept or told.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi")
class DefaultFolderSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val pushed = mutableListOf<Pair<String, Any>>()
    private lateinit var fake: FakeSettingsHost
    private lateinit var focus: FocusManager
    private lateinit var session: SettingsSession
    private var open by mutableStateOf(true)
    private var keyboard by mutableStateOf(0)
    private lateinit var view: View
    /** How often the field put the keyboard away. */
    private var hidden = 0
    private val keys = object : SoftwareKeyboardController {
        override fun show() = Unit
        override fun hide() { hidden++ }
    }

    private fun show(saved: String = "", width: Int = 393, height: Int = 894) {
        compose.setContent {
            val context = LocalContext.current
            focus = LocalFocusManager.current
            view = LocalView.current
            val host = remember {
                fake = FakeSettingsHost(context).apply { settings.saveNewSessionFolder(saved) }
                object : SettingsHost by fake {
                    override fun pushSetting(key: String, value: Any) { pushed += key to value }
                }
            }
            if (open) {
                session = rememberSettingsSession(SettingsRoute(SettingsCategory.Terminal))
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keys) {
                    SettingsShellFrame(host, fake, width, session, onClose = { open = false }, height = height, keyboard = keyboard)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)
    private fun input() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("terminal-default-folder-field"))).performScrollTo()
    private fun typed() = input().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** What was kept, and what every core was told, since the last look. */
    private fun kept(folder: String, vararg told: String) {
        compose.waitForIdle()
        assertEquals(folder, fake.settings.newSessionFolder)
        assertEquals(told.map { "newSessionFolder" to it }, pushed.toList())
        pushed.clear()
    }

    @Test fun aTypedPathIsKeptAtDoneAndToldToEveryCoreAndEmptyingItGoesBackToTheHomeFolder() {
        show()
        tag("terminal-new-sessions-header").performScrollTo()
        input().performTextInput(" /srv/two words ")
        tag("terminal-default-folder-error").assertDoesNotExist()
        input().performImeAction()
        // The spaces a keyboard leaves around the path go, in the field too.
        kept("/srv/two words", "/srv/two words")
        assertEquals("/srv/two words", typed())
        // Done again, and leaving, say nothing twice.
        input().performImeAction()
        tag("settings-back").performClick()
        kept("/srv/two words")

        compose.runOnIdle { session.select(SettingsCategory.Terminal) }
        assertEquals("/srv/two words", typed())
        input().performTextReplacement("   ")
        input().performImeAction()
        kept("", "")
        assertEquals("", typed())
    }

    @Test fun aPathTypedLetterByLetterReachesNoCoreBeforeItIsDoneAndMayHoldASpace() {
        show()
        input().performClick()
        for (letter in "/srv/my folder") {
            input().performTextInput(letter.toString())
            kept("")
        }
        assertEquals("/srv/my folder", typed())
        input().performImeAction()
        kept("/srv/my folder", "/srv/my folder")
    }

    @Test fun aLongPathShowsItsEndAndIsTypedOnAKeyboardThatCorrectsNothing() {
        val path = "/srv/projects/a-folder-whose-path-is-longer/than-the-field-is-wide/on-a-phone"
        show(path)
        assertEquals(TextRange(path.length), input().fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        input().performClick()
        compose.waitForIdle()
        val asked = compose.runOnIdle { EditorInfo().also { assertNotNull("an input session is open", view.onCreateInputConnection(it)) } }
        assertEquals(InputType.TYPE_TEXT_VARIATION_URI, asked.inputType and InputType.TYPE_MASK_VARIATION)
        assertEquals(0, asked.inputType and (InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS))
        assertEquals("any script may be typed", 0, asked.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII)
        assertEquals(EditorInfo.IME_ACTION_DONE, asked.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    @Test fun doneLeavesTheKeyboardForAPathThatIsStillWrong() {
        show()
        input().performTextInput("~/src")
        input().performImeAction()
        assertEquals(0, hidden)
        input().performTextReplacement("/srv/src")
        input().performImeAction()
        assertEquals(1, hidden)
        kept("/srv/src", "/srv/src")
    }

    @Test fun everyWayToLeaveThePageKeepsWhatWasTypedInIt() {
        show()
        val ways = listOf<Pair<String, () -> Unit>>(
            "Back" to { tag("settings-back").performClick() },
            "Close" to { tag("settings-close").performClick() },
            "another page" to { tag("appearance-cursor-row").performScrollTo().performClick() },
            "a link to another setting" to { compose.runOnIdle { session.go(SettingsRoute(SettingsCategory.Keyboard)) } },
        )
        for ((way, leave) in ways) {
            val path = "/srv/${way.replace(' ', '-')}"
            input().performTextReplacement(path)
            pushed.clear()
            leave()
            compose.waitForIdle()
            tag("terminal-default-folder-field").assertDoesNotExist()
            kept(path, path)
            compose.runOnIdle { open = true; session.select(SettingsCategory.Terminal) }
            compose.waitForIdle()
            assertEquals(path, typed())
        }
    }

    /** Android ends the screen, to make it anew for another language say, while the field still has the focus. */
    @Test fun theEndOfTheScreenKeepsWhatWasTypedInIt() {
        show()
        input().performTextInput("/srv/app")
        kept("")
        val settings = fake.settings
        ((compose as AndroidComposeTestRule<*, *>).activityRule as ActivityScenarioRule<*>).scenario.recreate()
        assertEquals("/srv/app", settings.newSessionFolder)
        assertEquals(listOf<Pair<String, Any>>("newSessionFolder" to "/srv/app"), pushed.toList())
    }

    @Test fun besideTheCategoriesAnotherOneKeepsWhatWasTyped() {
        RuntimeEnvironment.setQualifiers("w886dp-h1000dp-420dpi")
        show(width = 886, height = 1000)
        input().performTextInput("/srv/wide")
        kept("")
        tag("settings-nav-keyboard").performClick()
        kept("/srv/wide", "/srv/wide")
    }

    @Test fun leavingTheFieldKeepsWhatWasTypedInIt() {
        show()
        input().performTextInput("/srv/app ")
        kept("")
        compose.runOnIdle { focus.clearFocus() }
        kept("/srv/app", "/srv/app")
        assertEquals("/srv/app", typed())
    }

    // Measured on Rex 1.0.1 and 1.1.0-preview.3: a session told any of these starts in the home folder, without an error.
    @Test fun aTextThatIsNoFullPathIsKeptNowhereAndTheFieldSaysSo() {
        show("/srv/app")
        tag("terminal-default-folder-help").assertTextEquals(DEFAULT_FOLDER_HELP)
        for (wrong in listOf("~", "~/src", "src", "\$HOME/src", "C:", "C:src")) {
            input().performTextReplacement(wrong)
            tag("terminal-default-folder-error").assertTextEquals(DEFAULT_FOLDER_ERROR)
            tag("terminal-default-folder-help").assertDoesNotExist()
            input().performImeAction()
            compose.runOnIdle { focus.clearFocus() }
            kept("/srv/app")
            // It stays there to be put right.
            assertEquals(wrong, typed())
        }
        tag("settings-back").performClick()
        kept("/srv/app")

        compose.runOnIdle { session.select(SettingsCategory.Terminal) }
        assertEquals("/srv/app", typed())
        tag("terminal-default-folder-error").assertDoesNotExist()
        input().performTextReplacement("~/src")
        input().performTextReplacement("/home/me/src")
        tag("terminal-default-folder-error").assertDoesNotExist()
        input().performImeAction()
        kept("/home/me/src", "/home/me/src")
        input().performTextReplacement("C:\\Users\\me")
        tag("terminal-default-folder-error").assertDoesNotExist()
        input().performImeAction()
        kept("C:\\Users\\me", "C:\\Users\\me")
    }

    @Test fun onlyLookingAtThePageTellsNoCore() {
        show("/srv/app")
        tag("terminal-new-sessions-header").performScrollTo()
        tag("appearance-terminal-header").performScrollTo()
        input().performClick()
        input().performImeAction()
        compose.runOnIdle { focus.clearFocus() }
        tag("settings-back").performClick()
        compose.runOnIdle { session.select(SettingsCategory.Terminal) }
        compose.waitForIdle()
        tag("settings-close").performClick()
        kept("/srv/app")
    }

    @Test fun theFieldSaysItsNameWhereASessionStartsWithoutAFolderAndWhichFormWorks() {
        show()
        input().assertContentDescriptionEquals(DEFAULT_FOLDER)
        // Under its label the empty field says what an empty one means.
        assertTrue(input().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == HOME_FOLDER })
        assertTrue(DEFAULT_FOLDER_HELP, listOf("full path", "~", "home folder").all { it in DEFAULT_FOLDER_HELP })
        input().performTextInput("x")
        input().performTextClearance()
        tag("terminal-default-folder-help").assertTextEquals(DEFAULT_FOLDER_HELP)
    }

    @Test fun thePageOpensAtItsTop() {
        show(height = 500)
        val first = tag("appearance-terminal-header").getUnclippedBoundsInRoot()
        val field = tag("terminal-default-folder-field").getUnclippedBoundsInRoot()
        assertTrue("$first", first.top.value >= 0)
        assertTrue("the field is further down: $field", field.bottom.value > 500)
    }

    /** A soft keyboard leaves half the page: what the field says under itself has to stand above the keyboard, with the field. */
    @Test fun whatTheFieldSaysStandsAboveTheOpenKeyboard() {
        show()
        input().performClick()
        compose.runOnIdle { keyboard = 420 }
        compose.waitForIdle()
        fun inView(name: String) {
            val page = tag("settings-detail").getUnclippedBoundsInRoot()
            val said = tag(name).getUnclippedBoundsInRoot()
            assertTrue("$name $said above the keyboard at ${894 - 420}: $page", said.bottom.value <= 894 - 420 + .5f)
        }
        inView("terminal-default-folder-help")
        input().performTextInput("~/src")
        compose.waitForIdle()
        inView("terminal-default-folder-error")
        inView("terminal-default-folder-input")
    }
}
