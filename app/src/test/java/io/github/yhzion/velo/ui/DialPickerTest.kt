package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h720dp-320dpi")
class DialPickerTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun focusedDialBrowsesDismissesAndDropsAKeyHeldAcrossReplacement() {
        var open by mutableStateOf(false)
        var generation by mutableLongStateOf(0)
        var index by mutableIntStateOf(0)
        var confirmations = 0
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            SideEffect { inputMode.requestInputMode(InputMode.Keyboard) }
            Box(Modifier.size(48.dp).testTag("dial-input").dialNavigation(
                "Next action dial 1", true, open, if (open) "Confirm choice" else "Open preview",
                if (open) "Choice $index" else null, generation,
                activate = { if (open) confirmations++; open = !open },
                turn = { index += it; true }, dismiss = { open = false },
            ))
        }
        val dial = compose.onNodeWithTag("dial-input")
        dial.performSemanticsAction(SemanticsActions.RequestFocus)
        dial.assertIsFocused()
        dial.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertTrue(open); assertEquals(0, confirmations) }
        dial.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(1, index) }
        val actions = dial.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { assertTrue(actions.single { it.label == "Previous choice" }.action()); assertEquals(0, index) }
        dial.performKeyInput { keyDown(Key.Enter) }
        compose.runOnIdle { generation++ }
        dial.performKeyInput { keyUp(Key.Enter) }
        compose.runOnIdle { assertTrue(open); assertEquals(0, confirmations) }
        dial.performKeyInput { pressKey(Key.Escape) }
        compose.runOnIdle { assertFalse(open); assertEquals(0, confirmations) }
        dial.performSemanticsAction(SemanticsActions.OnClick)
        dial.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertFalse(open); assertEquals(1, confirmations) }
    }

    @Test fun aDirectDialTurnsFromKeyboardAndAccessibilityWithoutOpeningAPreview() {
        var position = 0
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            SideEffect { inputMode.requestInputMode(InputMode.Keyboard) }
            Box(Modifier.size(48.dp).testTag("direct").dialNavigation(
                "Switch tabs dial 1", true, false, "Turn forward", null, 0L,
                activate = { position++ }, turn = { position += it; true }, dismiss = {}, direct = true,
            ))
        }
        val dial = compose.onNodeWithTag("direct")
        dial.performSemanticsAction(SemanticsActions.RequestFocus)
        dial.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(1, position) }
        val actions = dial.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            assertEquals(listOf("Turn backward", "Turn forward"), actions.map { it.label })
            assertTrue(actions.first().action())
            assertEquals(0, position)
        }
    }

    @Test fun changeOneDuplicateInPlaceAndReloadItsRole() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("dial-layout", Context.MODE_PRIVATE)
        val settings = Settings(prefs)
        settings.saveKeyBar(listOf("Dial.Next.1", "Esc", "Dial.Next.2"))
        compose.setContent {
            CompositionLocalProvider(LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides FakeKeyLayoutRules(), LocalReorderRules provides FakeReorderRules()) {
                VeloTheme(UiSize.Medium) { Column(Modifier.verticalScroll(rememberScrollState())) { KeyboardSettings(settings, BoardTypingSounds) } }
            }
        }
        compose.onNodeWithText("Show dials").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-chip-dial-next-3").assertExists()
        compose.onNodeWithTag("key-dial.next.2").performScrollTo().performClick()
        compose.onNodeWithText("Switch sessions").performClick()
        compose.runOnIdle { assertEquals(listOf("Dial.Next.1", "Esc", "Dial.Sessions.1"), Settings(prefs).keyBar) }
    }
}
