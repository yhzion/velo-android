package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.Settings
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

/**
 * Appearance › Terminal › Bold text uses bright colors (#908): Off until the person chooses, kept, and each of the
 * four choices is handed to [SettingsHost.pushSetting] as the core's `boldBright` string.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class BoldBrightSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theFourChoicesStartAtOffAndEveryChoiceIsKeptAndSent() {
        val pushed = mutableListOf<Pair<String, String>>()
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                fake = FakeSettingsHost(context)
                object : SettingsHost by fake {
                    override fun pushSetting(key: String, value: Any) { pushed += key to value.toString() }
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
        // Opening the page sends nothing: a remote that connects is given the setting with its other settings
        // (`pushSettings`), so a page opened and left alone moves no state on any core.
        assertEquals(emptyList<Pair<String, String>>(), pushed)
        fun option(choice: BoldBright) =
            compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("appearance-bold-bright-${choice.saved}")), useUnmergedTree = true)
        assertEquals(BoldBright.Off, fake.settings.boldBright)
        option(BoldBright.Off).performScrollTo().assertIsSelected()
        option(BoldBright.Always).assertIsNotSelected()

        option(BoldBright.Always).performScrollTo().performClick()
        compose.waitForIdle()
        option(BoldBright.Always).assertIsSelected()
        assertEquals(listOf("boldBright" to "always"), pushed)

        option(BoldBright.Light).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("boldBright" to "light", pushed.last())

        option(BoldBright.Dark).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("boldBright" to "dark", pushed.last())
        assertEquals(3, pushed.size)
        // Written, not only in memory and pushed: a fresh Settings over the same preferences reads the choice
        // back, so the page's write is what a later start of the app would see.
        assertEquals(BoldBright.Dark, Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)).boldBright)

        // Off again from the UI, not only as a remote's first value: the choice is handed to the core like the
        // other three, so a person who turns the setting back off moves a connected core's panes too.
        option(BoldBright.Off).performScrollTo().performClick()
        compose.waitForIdle()
        option(BoldBright.Off).assertIsSelected()
        assertEquals("boldBright" to "off", pushed.last())
        assertEquals(4, pushed.size)

        // Kept, and written as `off` rather than only being the default of a missing key: the stored string
        // says so, which a removed write cannot fake.
        val prefs = fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)
        assertEquals("off", prefs.getString("boldBright", null))
        assertEquals(BoldBright.Off, Settings(prefs).boldBright)
    }

    @Test fun anUnknownSavedChoiceReadsAsOff() {
        assertEquals(BoldBright.Off, BoldBright.parse(null))
        assertEquals(BoldBright.Off, BoldBright.parse("sometimes"))
        assertEquals(BoldBright.Light, BoldBright.parse("light"))
    }
}
