package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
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

    @Test fun changeOneDuplicateInPlaceAndReloadItsRole() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("dial-layout", Context.MODE_PRIVATE)
        val settings = Settings(prefs)
        settings.saveKeyBar(listOf("Dial.Next.1", "Esc", "Dial.Next.2"))
        compose.setContent {
            CompositionLocalProvider(LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides FakeKeyLayoutRules(), LocalReorderRules provides FakeReorderRules()) {
                VeloTheme(UiSize.Medium) { Column(Modifier.verticalScroll(rememberScrollState())) { KeyboardSettings(settings, BoardTypingSounds) } }
            }
        }
        compose.onNodeWithTag("keyboard-picker-switch").performScrollTo().performClick()
        compose.onNodeWithTag("keyboard-chip-dial-next-3").assertExists()
        compose.onNodeWithTag("keyboard-dial-role-Dial.Next.2").performScrollTo().performClick()
        compose.onNodeWithText("Switch sessions").performClick()
        compose.runOnIdle { assertEquals(listOf("Dial.Next.1", "Esc", "Dial.Sessions.1"), Settings(prefs).keyBar) }
    }
}
