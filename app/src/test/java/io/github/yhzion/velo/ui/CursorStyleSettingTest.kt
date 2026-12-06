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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Appearance › Cursor style and Force style (#652): Block and off until the person changes them, kept,
 * and each change is handed to [SettingsHost.pushSetting] as one `cursor` setting with the shape and Force style.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class CursorStyleSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theCursorRowsStartAtBlockAndOffAndEveryChoiceIsKeptAndSent() {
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
        fun option(style: CursorStyle) =
            compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("appearance-cursor-style-${style.saved}")), useUnmergedTree = true)
        option(CursorStyle.Block).performScrollTo().assertIsSelected()
        option(CursorStyle.Bar).assertIsNotSelected()
        compose.onNodeWithTag("appearance-force-cursor-style-row").performScrollTo().assertIsOff()

        option(CursorStyle.Bar).performScrollTo().performClick()
        compose.waitForIdle()
        option(CursorStyle.Bar).assertIsSelected()
        assertEquals(listOf("cursor" to """{"style":"bar","force":false}"""), pushed)

        compose.onNodeWithTag("appearance-force-cursor-style-row").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("appearance-force-cursor-style-row").assertIsOn()
        assertEquals("cursor" to """{"style":"bar","force":true}""", pushed.last())

        option(CursorStyle.Underline).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("cursor" to """{"style":"underline","force":true}""", pushed.last())
        assertEquals(3, pushed.size)

        // Kept: the settings read again from the same preferences have the choice.
        val again = Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE))
        assertEquals(CursorStyle.Underline, again.cursorStyle)
        assertTrue(again.forceCursorStyle)
    }

    @Test fun anUnknownSavedShapeReadsAsBlock() {
        assertEquals(CursorStyle.Block, CursorStyle.parse("comet"))
        assertEquals(CursorStyle.Block, CursorStyle.parse(null))
        assertEquals(CursorStyle.Bar, CursorStyle.parse("bar"))
    }
}
