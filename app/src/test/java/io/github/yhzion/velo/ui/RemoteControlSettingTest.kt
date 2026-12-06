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
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.Settings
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
 * Settings › Remotes › Remote Control (#546): the switch that lets Rex users open links on this phone. It is off
 * until the person turns it on, it is kept, and every remote's core hears each change (`setting{remoteControl}`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RemoteControlSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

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
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertFalse(fake.settings.remoteControl)
        compose.onNodeWithTag("remotes-control-header").performScrollTo().assertTextEquals(REMOTE_CONTROL_GROUP)
        compose.onNodeWithTag("remotes-open-links-label", useUnmergedTree = true).assertTextEquals(REMOTE_OPEN_LINKS)
        compose.onNodeWithTag("remotes-open-links-caption", useUnmergedTree = true).assertTextEquals(REMOTE_OPEN_LINKS_LINE)
        compose.onNodeWithTag("remotes-open-links-row").assertIsOff().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-open-links-row").assertIsOn()
        assertTrue(fake.settings.remoteControl)
        assertEquals(listOf<Pair<String, Any>>("remoteControl" to true), pushed)

        compose.onNodeWithTag("remotes-open-links-row").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-open-links-row").assertIsOff()
        assertFalse(fake.settings.remoteControl)
        assertEquals(listOf<Pair<String, Any>>("remoteControl" to true, "remoteControl" to false), pushed)
    }

    @Test fun programsMayCopyIsOffBesideOpenLinksIsKeptAndEveryCoreHearsIt() {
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
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertFalse(fake.settings.programCopy)
        val copy = compose.onNodeWithTag("remotes-program-copy-row").performScrollTo()
        compose.onNodeWithTag("remotes-program-copy-label", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_COPY)
        compose.onNodeWithTag("remotes-program-copy-caption", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_COPY_LINE)
        // The next row of the Remote Control card, right under Open links from Rex.
        val links = compose.onNodeWithTag("remotes-open-links-row").getUnclippedBoundsInRoot()
        val copyBounds = copy.getUnclippedBoundsInRoot()
        assertTrue(copyBounds.top >= links.bottom && copyBounds.top - links.bottom < links.bottom - links.top)
        copy.assertIsOff().performClick()
        compose.waitForIdle()
        copy.assertIsOn()
        compose.onNodeWithTag("remotes-open-links-row").assertIsOff()
        assertEquals(listOf<Pair<String, Any>>("programCopy" to true), pushed)
        // Kept: the next start reads it back.
        assertTrue(Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)).programCopy)

        copy.performClick()
        compose.waitForIdle()
        copy.assertIsOff()
        assertFalse(Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)).programCopy)
        assertEquals(listOf<Pair<String, Any>>("programCopy" to true, "programCopy" to false), pushed)
    }
}
