package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.paletteRowTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A question a Rex action asks the person (#657), in the command palette: a pick shows its items and answers with the
 * one tapped, an input shows a field and answers with its text, a multiple pick answers with the checked items in the
 * question's order, and closing the palette answers that the person closed it. The question comes up uninvited, so it
 * takes no key until it is touched. The core's rules for the question and the reply are tested with `zig build test`
 * (`rex/Prompt.zig`, `test_core.zig`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ScriptPromptPaletteTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val answers = mutableListOf<PromptAnswer>()

    /** The core's handoffs, as `Prompt.read` words them for the measured `rex.ui.pick` and `rex.ui.input`. */
    private val fruitPick = ScriptPrompt.parse(
        """{"call":"7","action":"p2_pick","kind":"pick","title":"Pick a fruit","confirm":"Use","multiple":false,"allowOther":false,""" +
            """"items":[{"id":"a","title":"Apple","subtitle":"red","icon":"star","detail":"1","selected":false},{"id":"b","title":"Banana","selected":false}]}""",
    )!!
    private val branchInput = ScriptPrompt.parse(
        """{"call":"2","action":"p2_input","kind":"input","title":"Branch name","placeholder":"feature/...","value":"main","confirm":"Create","multiple":false,"allowOther":false,"items":[]}""",
    )!!

    private fun show(prompt: ScriptPrompt, remote: String? = null) {
        compose.setContent {
            VeloTheme {
                OverlayLayerBox(OverlayLayer(), Modifier.fillMaxSize()) {
                    ScriptPromptPalette(prompt, remote) { answers += it }
                }
            }
        }
    }

    /** The person taps the palette's field: the question was touched, and the field takes the keys. */
    private fun tapField() {
        compose.onNode(hasSetTextAction()).performClick()
    }

    @Test
    fun readsWhatTheCoreHandsOn() {
        assertEquals("pick", fruitPick.kind)
        assertEquals(listOf("a", "b"), fruitPick.items.map { it.id })
        assertEquals("red", fruitPick.items[0].subtitle)
        assertTrue(branchInput.input)
        assertEquals(ScriptPrompt("9", ended = true), ScriptPrompt.parse("""{"call":"9","ended":true}"""))
        assertNull(ScriptPrompt.parse("{"))
        assertNull(ScriptPrompt.parse("""{"kind":"pick"}"""))
        // What the `promptAnswered` op carries for the core.
        assertEquals("""{"ids":["b"]}""", PromptAnswer.Ids(listOf("b")).json().toString())
        assertEquals("""{"text":"feature/p2"}""", PromptAnswer.Text("feature/p2").json().toString())
        assertEquals("""{"cancelled":true}""", PromptAnswer.Cancelled.json().toString())
    }

    @Test
    fun aPickAnswersWithTheItemTapped() {
        show(fruitPick)
        compose.onNodeWithText("Pick a fruit").assertIsDisplayed()
        compose.onNodeWithText("Apple").assertIsDisplayed()
        compose.onNodeWithText("red · 1").assertIsDisplayed()
        // One item of a single pick is one choice of a group.
        compose.onNodeWithText("Apple").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        compose.onNodeWithText("Banana").performClick()
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Ids(listOf("b"))), answers) }
    }

    @Test
    fun typingFiltersAPickAndEnterTakesTheFirstMatch() {
        show(fruitPick)
        tapField()
        compose.onNode(hasSetTextAction()).performTextInput("ban")
        compose.onNodeWithText("Apple").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Ids(listOf("b"))), answers) }
    }

    @Test
    fun anInputAnswersWithItsText() {
        show(branchInput)
        compose.onNodeWithText("Branch name").assertIsDisplayed()
        tapField()
        compose.onNode(hasSetTextAction()).performTextReplacement("feature/p2")
        compose.onNodeWithTag(paletteRowTag("Create")).performClick()
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Text("feature/p2")), answers) }
    }

    @Test
    fun aMultiplePickAnswersWithTheCheckedItemsInTheQuestionsOrder() {
        show(
            ScriptPrompt(
                "3", kind = "pick", title = "Stage files", confirm = "Stage", multiple = true,
                items = listOf(ScriptPrompt.Item("x", "X"), ScriptPrompt.Item("y", "Y"), ScriptPrompt.Item("z", "Z", selected = true)),
            ),
        )
        compose.onNodeWithText("Y").performClick()
        compose.onNodeWithText("X").performClick()
        // A tap on a checked item unchecks it, and one taps it back.
        compose.onNodeWithText("Z").performClick()
        compose.onNodeWithText("Z").performClick()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag(paletteRowTag("Stage")).performClick()
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Ids(listOf("x", "y", "z"))), answers) }
    }

    @Test
    fun aPickThatAllowsOtherTextOffersWhatWasTyped() {
        show(ScriptPrompt("5", kind = "pick", title = "Pick or type", allowOther = true, items = listOf(ScriptPrompt.Item("a", "Apple"))))
        tapField()
        compose.onNode(hasSetTextAction()).performTextInput("Cherry")
        compose.onNodeWithTag(paletteRowTag("Use “Cherry”")).performClick()
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Text("Cherry")), answers) }
    }

    @Test
    fun closingThePaletteCancels() {
        show(fruitPick)
        compose.onNodeWithTag("palette-scrim").performTouchInput { click(Offset(centerX, bottom - 4f)) }
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Cancelled), answers) }
    }

    @Test
    fun aQuestionTakesNoKeyTypedForTheTerminalUntilItIsTouched() {
        val terminal = FocusRequester()
        var asked by mutableStateOf(false)
        var enters = 0
        compose.setContent {
            VeloTheme {
                OverlayLayerBox(OverlayLayer(), Modifier.fillMaxSize()) {
                    // The terminal, with the hardware keyboard's keys going to it.
                    Box(
                        Modifier.fillMaxSize().testTag("terminal").onKeyEvent {
                            if (it.key == Key.Enter && it.type == KeyEventType.KeyDown) enters++
                            false
                        }.focusRequester(terminal).focusable(),
                    )
                    if (asked) ScriptPromptPalette(branchInput) { answers += it }
                }
            }
        }
        compose.runOnIdle { terminal.requestFocus() }
        compose.runOnIdle { asked = true }
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        compose.onNodeWithTag("terminal").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        // The Enter went to the terminal, and the question did not take it as its answer.
        compose.runOnIdle {
            assertEquals(1, enters)
            assertTrue(answers.isEmpty())
        }
        tapField()
        compose.onNode(hasSetTextAction()).assertIsFocused().performImeAction()
        compose.runOnIdle { assertEquals(listOf<PromptAnswer>(PromptAnswer.Text("main")), answers) }
    }

    @Test
    fun aMultiplePicksItemsAreCheckboxes() {
        val checkbox = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        show(ScriptPrompt("3", kind = "pick", title = "Stage files", multiple = true, items = listOf(ScriptPrompt.Item("x", "X"), ScriptPrompt.Item("y", "Y", selected = true))))
        compose.onNodeWithText("X").assert(checkbox).assertIsOff().performClick()
        compose.onNodeWithText("X").assertIsOn()
        compose.onNodeWithText("Y").assert(checkbox).assertIsOn()
    }

    @Test
    fun theFirstLineNamesTheRemoteThatAsksWhenOneIsGiven() {
        show(fruitPick, remote = "Mac mini")
        compose.onNodeWithText("Mac mini · Pick a fruit").assertIsDisplayed()
    }
}
