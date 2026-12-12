package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A settings page opened at one of its settings ([SettingsRoute.setting], as a `rex://settings/…` link asks, #860) on
 * the folded screen, where the page scrolls: the page comes up with that row in view. A page opened at its top comes
 * up there, and the row is below what the screen shows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class SettingsShownSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Appearance, opened at the row [setting] names, or at its top when null. */
    private fun show(setting: String?) {
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context) }
            val layer = OverlayLayer()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides host.keyLayoutRules,
                    LocalReorderRules provides FakeReorderRules(),
                ) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Appearance, setting = setting))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun aPageOpenedAtASettingComesUpWithItsRowInView() {
        show(setting = "appearance-cursor-style")
        compose.onNodeWithTag("appearance-cursor-style-row", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPageOpenedAtTheCursorsThicknessComesUpWithItsRowInView() {
        show(setting = "appearance-cursor-thickness")
        compose.onNodeWithTag("appearance-cursor-thickness-row", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPageOpenedAtItsTopComesUpThere() {
        show(setting = null)
        compose.onNodeWithTag("appearance-size-row", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("appearance-cursor-style-row", useUnmergedTree = true).assertIsNotDisplayed()
    }
}
