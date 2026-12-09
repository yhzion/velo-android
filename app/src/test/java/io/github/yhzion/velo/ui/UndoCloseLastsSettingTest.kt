package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Appearance › Interface › Undo Close lasts (#793): the row after Closing last tab, with Rex's range and a
 * minute picked until the person picks another. Each pick is kept, and every remote's core hears it
 * (`setting{undoCloseSecs}`), with 0 for Off.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class UndoCloseLastsSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** A segment of Undo Close lasts: the tag is on a node inside the selectable one, which holds the state. */
    private fun option(lasts: UndoCloseLasts) =
        compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("appearance-undo-close-${lasts.saved}-option")), useUnmergedTree = true)

    @Test fun theRowFollowsClosingLastTabAndEachPickIsKeptAndHeardByEveryCore() {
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
        compose.onNodeWithTag("appearance-undo-close-row").performScrollTo()
        compose.onNodeWithTag("appearance-undo-close-label", useUnmergedTree = true).assertTextEquals("Undo Close lasts")
        // Right after Closing last tab, and before Balance splits: read with the three rows on the screen together.
        fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
        assertTrue(top("appearance-last-tab-row") < top("appearance-undo-close-row") && top("appearance-undo-close-row") < top("appearance-auto-balance-row"))
        // Rex's range, each said in words, and a minute picked until the person picks another.
        for (lasts in UndoCloseLasts.entries) option(lasts).performScrollTo().assertContentDescriptionEquals(lasts.label)
        option(UndoCloseLasts.Minute).assertIsSelected()
        option(UndoCloseLasts.Off).assertIsNotSelected()
        assertEquals(UndoCloseLasts.Minute, fake.settings.undoCloseLasts)

        option(UndoCloseLasts.Minutes5).performScrollTo().performClick()
        compose.waitForIdle()
        option(UndoCloseLasts.Minutes5).assertIsSelected()
        assertEquals(UndoCloseLasts.Minutes5, fake.settings.undoCloseLasts)
        assertEquals(listOf<Pair<String, Any>>("undoCloseSecs" to 300), pushed)

        // Off is a choice too, and says so to the core as 0: no close is held for an undo.
        option(UndoCloseLasts.Off).performScrollTo().performClick()
        compose.waitForIdle()
        option(UndoCloseLasts.Off).assertIsSelected()
        assertEquals(UndoCloseLasts.Off, fake.settings.undoCloseLasts)
        assertEquals(listOf<Pair<String, Any>>("undoCloseSecs" to 300, "undoCloseSecs" to 0), pushed)
    }
}
