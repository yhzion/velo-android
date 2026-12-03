package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.FontSlot
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FontSlotPickerTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun chooseAndResetFacesWithoutChangingTheNormalFont() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext())
        var refreshes = 0
        val recordingHost = object : SettingsHost by host {
            override fun pushFont() { refreshes++ }
        }
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                    TerminalFontSettings(recordingHost)
                }
            }
        }
        val list = compose.onNodeWithTag("font-picker-content")
        fun open(slot: FontSlot) {
            list.performScrollToIndex(0)
            compose.onNodeWithTag("font-slot-menu").performClick()
            compose.onNodeWithText(slot.label).performClick()
        }
        fun pick(label: String) {
            list.performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick().assertIsSelected()
        }
        for (slot in FontSlot.entries) {
            open(slot)
            pick("Cascadia Code Regular")
        }
        open(FontSlot.Bold)
        pick("Automatic")
        compose.runOnIdle {
            assertEquals(4, refreshes)
            assertEquals(TerminalFont.JETBRAINS, host.settings.font)
            assertEquals(setOf(FontSlot.Italic, FontSlot.BoldItalic), host.settings.styleFaces.keys)
        }
    }
}
