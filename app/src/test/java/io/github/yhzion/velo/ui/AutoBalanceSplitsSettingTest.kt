package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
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
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.Settings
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
 * Settings › Appearance › Interface › Balance splits after opening or closing (#666): off until the person turns it
 * on, kept, and every remote's core hears each change (`setting{autoBalanceSplits}`), which does the balancing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class AutoBalanceSplitsSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun offUntilTurnedOnAndKept() {
        val prefs = FakePrefs()
        assertFalse(Settings(prefs).autoBalanceSplits)
        Settings(prefs).saveAutoBalanceSplits(true)
        assertTrue(Settings(prefs).autoBalanceSplits)
    }

    @Test fun theSwitchIsOffUntilThePersonTurnsItOnAndEveryCoreHearsIt() {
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
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Appearance))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertFalse(fake.settings.autoBalanceSplits)
        compose.onNodeWithTag("appearance-auto-balance-label", useUnmergedTree = true)
            .assertTextEquals("Balance splits after opening or closing")
        compose.onNodeWithTag("appearance-auto-balance-row").performScrollTo().assertIsOff().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("appearance-auto-balance-row").assertIsOn()
        assertTrue(fake.settings.autoBalanceSplits)
        assertEquals(listOf<Pair<String, Any>>("autoBalanceSplits" to true), pushed)

        compose.onNodeWithTag("appearance-auto-balance-row").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("appearance-auto-balance-row").assertIsOff()
        assertFalse(fake.settings.autoBalanceSplits)
        assertEquals(listOf<Pair<String, Any>>("autoBalanceSplits" to true, "autoBalanceSplits" to false), pushed)
    }
}
