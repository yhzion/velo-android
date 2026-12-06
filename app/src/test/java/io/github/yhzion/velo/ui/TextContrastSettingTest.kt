package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Appearance → Terminal → Improve text contrast (#653): the switch is on until the person turns it off, it is
 * kept, and every remote's core hears each change (`setting{textContrast}`), as each cell's text is drawn by it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class TextContrastSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theSwitchIsOnUntilThePersonTurnsItOffAndEveryCoreHearsIt() {
        val pushed = mutableListOf<Pair<String, Any>>()
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                fake = FakeSettingsHost(context)
                object : SettingsHost by fake {
                    override fun pushSetting(key: String, value: Any) { pushed += key to value }
                }
            }
            val layer = remember { OverlayLayer() }
            VeloTheme(UiSize.Medium) {
                OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                    SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Appearance))
                }
            }
        }
        compose.waitForIdle()
        val row = "appearance-text-contrast"
        assertTrue(fake.settings.textContrast)
        compose.onNodeWithTag("$row-label", useUnmergedTree = true).assertTextEquals(TEXT_CONTRAST)
        compose.onNodeWithTag("$row-caption", useUnmergedTree = true).assertTextEquals(TEXT_CONTRAST_LINE)
        compose.onNodeWithTag("$row-row").performScrollTo().assertIsOn().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("$row-row").assertIsOff()
        assertFalse(fake.settings.textContrast)
        assertEquals(listOf<Pair<String, Any>>("textContrast" to false), pushed)

        compose.onNodeWithTag("$row-row").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("$row-row").assertIsOn()
        assertTrue(fake.settings.textContrast)
        assertEquals(listOf<Pair<String, Any>>("textContrast" to false, "textContrast" to true), pushed)
    }
}
