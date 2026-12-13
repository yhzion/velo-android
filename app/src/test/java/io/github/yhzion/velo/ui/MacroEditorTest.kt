package io.github.yhzion.velo.ui

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import android.view.KeyEvent
import org.robolectric.shadows.ShadowDialog
import android.app.Application
import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.platform.LocalView
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.MAX_MACROS
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class MacroEditorTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("macro-editor", Context.MODE_PRIVATE))

    private fun input(name: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("macro-$name-field")), useUnmergedTree = true)

    @Test fun macroChipTogglesPlacementByLabelInEitherLayout() {
        val layout = FakeKeyLayoutRules(groups = BoardKeyGroups)
        val bar = settings.keyBar
        settings.saveMacro(null, "Mark", "key Ctrl+B\nkey m")
        val id = settings.macros.single().id
        compose.setContent {
            CompositionLocalProvider(LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides layout,
                LocalReorderRules provides FakeReorderRules(), LocalSettingsOpen provides SettingsOpen(keyBarLayout = KeyBarLayout.OneRow)) {
                VeloTheme(UiSize.Medium) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { KeyboardSettings(settings, BoardTypingSounds, SettingsLevel.KeyBar) }
                }
            }
        }
        val chip = compose.onNodeWithTag("keyboard-chip-${keyTagId(id)}")
        layout.row = bar + id
        chip.performScrollTo().assertContentDescriptionEquals("Mark").assertIsNotSelected().performClick()
        chip.assertIsSelected()
        layout.row = bar
        chip.performScrollTo().performClick().assertIsNotSelected()
        compose.runOnIdle { assertEquals(bar, settings.keyBar) }
        compose.onNodeWithTag("keyboard-layout-${KeyBarLayout.TwoRows.id}", useUnmergedTree = true).performScrollTo().performClick()
        chip.assertIsNotSelected()
        layout.shown = UneditedKeyLayoutRules.halves(listOf(id))
        layout.saves = id
        chip.performScrollTo().assertContentDescriptionEquals("Mark").assertIsNotSelected().performClick()
        chip.assertIsSelected()
        layout.shown = KeyGrid.Empty
        layout.saves = ""
        chip.performScrollTo().performClick().assertIsNotSelected()
    }

    @Test fun restoresUnappliedTextAndLabelWithoutSaving() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { VeloTheme(UiSize.Medium) { Column { MacroSettings(settings) } } }
        compose.onNodeWithText("Create macro…").performClick()
        input("name").performTextReplacement("복구")
        compose.onNodeWithText("Add text").performClick()
        input("text").performTextReplacement("  복구  ")
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertTrue(settings.macros.isEmpty()) }
        compose.onNodeWithTag("macro-step-confirm").performClick()
        compose.onNodeWithTag("macro-editor-confirm").performClick()
        compose.runOnIdle {
            val saved = settings.macros.single()
            assertEquals("복구", saved.label)
            assertEquals("text   복구  ", saved.source)
        }
    }

    /** #443: the group is settings rows, not capsule buttons touching its border; at the limit Create macro is off. */
    @Test fun macrosAreRowsAndCreateStopsAtTheLimit() {
        assertTrue(settings.saveMacro(null, "M0", "key Ctrl+B"))
        lateinit var view: View
        compose.setContent { view = LocalView.current; VeloTheme(UiSize.Medium) { Column { MacroSettings(settings) } } }
        val id = settings.macros.single().id
        val row = compose.onNodeWithTag("keyboard-${keyTagId(id)}-row").assertContentDescriptionEquals("Edit M0")
        val create = compose.onNodeWithTag("keyboard-create-macro-row").assertIsEnabled()
        // Each row is as tall as the Controls board draws it (a navigation row 60, an action row 56), so neither
        // touches the group's border.
        assertTrue(row.getBoundsInRoot().height >= 60.dp)
        assertTrue(create.getBoundsInRoot().height >= 56.dp)
        // A screen reader hears the row's description alone, not the title beside it.
        val said = compose.runOnIdle { Speech.saidAt(view, row.fetchSemanticsNode().id) }
        assertEquals(listOf("Edit M0"), said)
        compose.onNodeWithTag("keyboard-macros-limit").assertDoesNotExist()
        compose.runOnIdle { repeat(MAX_MACROS - 1) { assertTrue(settings.saveMacro(null, "M${it + 1}", "key Ctrl+B")) } }
        create.assertIsNotEnabled()
        compose.onNodeWithTag("keyboard-macros-limit").assertTextEquals("You can save up to $MAX_MACROS macros.")
        compose.runOnIdle { settings.deleteMacro(id) }
        create.assertIsEnabled()
        compose.onNodeWithTag("keyboard-macros-limit").assertDoesNotExist()
        row.assertDoesNotExist()
    }

    private fun dismissBy(code: Int) {
        compose.waitForIdle()
        val window = ShadowDialog.getLatestDialog()
        compose.runOnUiThread {
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        compose.waitForIdle()
    }

    @Test fun aDirtyStepAndItsParentSurviveEscapeBackAndOutsideTapsUntilDiscarded() {
        compose.setContent { VeloTheme(UiSize.Small) { Column { MacroSettings(settings) } } }
        compose.onNodeWithText("Create macro…").performClick()
        input("name").performTextReplacement("Build")
        compose.onNodeWithText("Add key combination").performClick()
        compose.onNodeWithText("Alt").performClick().assertIsOn()
        dismissBy(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithTag("macro-discard-cancel").performClick()
        compose.onNodeWithText("Alt").assertIsOn()
        compose.onNodeWithTag("macro-step-scrim", true).performTouchInput { click(Offset(2f, 2f)) }
        compose.onNodeWithTag("macro-discard-confirm").performClick()
        input("name").assertTextContains("Build")
        dismissBy(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("macro-discard-cancel").performClick()
        compose.onNodeWithTag("macro-editor-scrim", true).performTouchInput { click(Offset(2f, 2f)) }
        compose.onNodeWithTag("macro-discard-cancel").performClick()
        input("name").assertTextContains("Build")
        dismissBy(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithTag("macro-discard-confirm").performClick()
        input("name").assertDoesNotExist()
        assertTrue(settings.macros.isEmpty())
    }

    private fun createOnBar(layout: KeyLayoutRules) {
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides layout) {
                VeloTheme(UiSize.Small) { Column { MacroSettings(settings) } }
            }
        }
        compose.onNodeWithText("Create macro…").performClick()
        input("name").performTextReplacement("All")
        compose.onNodeWithText("Add to key bar").performClick()
        compose.onNodeWithText("Add key combination").performClick()
        for (mod in listOf("Alt", "Shift", "Ctrl")) compose.onNodeWithText(mod).performClick()
        compose.onNodeWithText("Select key").performClick()
        input("search").performTextReplacement("escape")
        compose.onNodeWithText("Tab").assertDoesNotExist()
        compose.onNodeWithTag("macro-pick-Esc").performClick()
        compose.onNodeWithTag("macro-step-confirm").performClick()
        assertTrue(compose.onNodeWithTag("macro-edit-0").getBoundsInRoot().height >= 48.dp)
        for (action in listOf("Move step 1 up", "Move step 1 down", "Remove step 1")) {
            assertTrue(compose.onNodeWithContentDescription(action).getBoundsInRoot().height >= 48.dp)
        }
        compose.onNodeWithTag("macro-editor-confirm").performClick()
        compose.waitForIdle()
        assertEquals("key Ctrl+Alt+Shift+Esc", settings.macros.single().source)
    }

    @Test fun aNewMacroGoesOnBothSavedLayoutsByItsId() {
        val before = settings.keyBar
        settings.saveKeyBarGrid("Esc;Tab")
        val layout = object : FakeKeyLayoutRules() {
            override fun rowToggle(keys: List<String>, key: String) = listOf(key) + keys
            override fun gridToggle(saved: String?, keys: List<String>, key: String) = "Esc,$key;Tab,"
        }
        createOnBar(layout)
        val id = settings.macros.single().id
        assertEquals(listOf(id) + before, settings.keyBar)
        assertEquals("Esc,$id;Tab,", settings.keyBarGrid)
    }

    @Test fun aRefusedGridEditLeavesBothLayoutsAloneAndKeepsTheMacro() {
        val before = settings.keyBar
        settings.saveKeyBarGrid("Esc;Tab")
        createOnBar(FakeKeyLayoutRules(row = listOf("Esc"), saves = null))
        compose.onNodeWithTag("macro-full-title").assertTextEquals("Macro saved")
        assertEquals(before, settings.keyBar)
        assertEquals("Esc;Tab", settings.keyBarGrid)
    }

    @Test fun aNewMacroLeavesTheDerivedGridFollowingItsRow() {
        val layout = object : FakeKeyLayoutRules() {
            override fun rowToggle(keys: List<String>, key: String) = keys + key
        }
        createOnBar(layout)
        assertEquals(settings.macros.single().id, settings.keyBar.last())
        assertEquals(null, settings.keyBarGrid)
        assertTrue(layout.edits.isEmpty())
    }

    @Test fun explicitReturnAndLineFeedCanBePickedInSequence() {
        compose.setContent { VeloTheme(UiSize.Medium) { Column { MacroSettings(settings) } } }
        compose.onNodeWithText("Create macro…").performClick()
        input("name").performTextReplacement("CRLF")
        for (choice in listOf("Return (CR)", "Line feed (LF)")) {
            compose.onNodeWithText("Add key combination").performClick()
            compose.onNodeWithText("Ctrl").performClick()
            compose.onNodeWithText("Select key").performClick()
            compose.onNodeWithText(choice).performClick()
            compose.onNodeWithText("Ctrl").assertIsNotEnabled()
            compose.onNodeWithTag("macro-step-confirm").performClick()
        }
        compose.onNodeWithTag("macro-editor-confirm").performClick()
        compose.runOnIdle { assertEquals("key CR\nkey LF", settings.macros.single().source) }
    }

    @Test fun validatesBeforeSavingAndOnlyChangesTheDefinition() {
        val originalBar = settings.keyBar
        compose.setContent { VeloTheme(UiSize.Medium) { Column { MacroSettings(settings) } } }
        compose.onNodeWithText("Create macro…").performClick()
        val save = compose.onNodeWithTag("macro-editor-confirm")
        val name = input("name")
        fun click(label: String) = compose.onNodeWithText(label).performClick()
        val apply = compose.onNodeWithTag("macro-step-confirm")
        save.assertIsNotEnabled()
        name.performTextReplacement("표시")
        click("Add key combination")
        click("Ctrl"); click("Alt"); click("Shift"); click("Alt")
        apply.assertIsNotEnabled()
        click("Select key"); click("B")
        apply.performClick()
        click("Add text")
        val text = input("text")
        text.performTextReplacement("line\nkey Enter")
        apply.assertIsNotEnabled()
        text.performTextReplacement(" 한글  abc ")
        apply.performClick()
        compose.onNodeWithContentDescription("Move step 2 up").performClick()
        save.assertIsEnabled().performClick()
        val created = compose.runOnIdle { settings.macros.single() }
        assertEquals(originalBar, settings.keyBar)
        assertEquals("text  한글  abc \nkey Ctrl+Shift+B", created.source)
        compose.onNodeWithContentDescription("Edit 표시").performClick()
        click("1. Text: \" 한글  abc \"")
        text.performTextReplacement("discard")
        compose.onNodeWithTag("macro-step-cancel").performClick()
        compose.onNodeWithTag("macro-discard-confirm").performClick()
        compose.onNodeWithContentDescription("Remove step 2").performClick()
        compose.onNodeWithTag("macro-editor-cancel").performClick()
        compose.onNodeWithTag("macro-discard-confirm").performClick()
        compose.runOnIdle { assertEquals(created, settings.macros.single()) }
        compose.onNodeWithContentDescription("Edit 표시").performClick()
        name.performTextReplacement("Next")
        save.performClick()
        compose.runOnIdle {
            assertEquals(created.copy(label = "Next"), settings.macros.single())
            assertEquals(originalBar, settings.keyBar)
        }
        compose.onNodeWithContentDescription("Edit Next").performClick()
        name.performTextReplacement("Still editing")
        compose.onNodeWithText("Delete macro").performClick()
        compose.onNodeWithText("Cancel").performClick()
        name.assertTextContains("Still editing")
        compose.onNodeWithText("Delete macro").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertTrue(settings.macros.isEmpty()) }
    }
}
