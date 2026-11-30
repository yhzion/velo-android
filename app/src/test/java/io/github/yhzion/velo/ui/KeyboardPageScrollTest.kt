package io.github.yhzion.velo.ui

import android.app.Application
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.toSize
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
 * The settings as the app lays them out, on a window too short to show the key bar's preview and its whole list
 * (#392): a key of the list held near the top of the page's view scrolls the page until the bar is in view, and is
 * dropped there. The folded screen on its side and the unfolded screen's sheet each scroll their own page, and each
 * has to offer it to the Keyboard page. The step is the rule's ([FakeReorderRules] gives the answer the test chose).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class KeyboardPageScrollTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val reorder = FakeReorderRules()
    private lateinit var host: FakeSettingsHost
    private val bar = listOf("/", "Ctrl", "Esc", "Tab")

    private fun show(layout: KeyBarLayout, keyRules: FakeKeyLayoutRules) {
        compose.setContent {
            val context = LocalContext.current
            host = FakeSettingsHost(context).apply {
                settings.saveKeyBar(bar)
                keyLayoutRules = keyRules
            }
            val layer = OverlayLayer()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides keyRules, LocalReorderRules provides reorder,
                    LocalKeyFeelRules provides FakeKeyFeelRules(byMoment = mapOf(KeyMoment.Lift to Haptic.Constant(HapticFeedbackConstants.LONG_PRESS))),
                ) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Keyboard, open = SettingsOpen(keyBarLayout = layout)))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Where the node tagged [tag] is in the root, px, past what the page's view clips. */
    private fun placeOf(tag: String): Rect {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    /**
     * A key at the end of the list is lifted with the bar ([editor]) above the page's view, the page scrolled until
     * the node tagged [low] is in view; the page scrolls what the rule gives, the cap stays under the finger, and the
     * bar comes into view.
     */
    private fun liftAtTheEndOfTheListAndWaitForTheBar(editor: String, low: String = "keyboard-chip-page-down", steps: Int = Steps) {
        compose.onNodeWithTag(low).performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithTag(editor).assertIsNotDisplayed()
        compose.onNodeWithTag("keyboard-chip-page-down").assertIsDisplayed()
        // The bar asks along its own width; the other list that asks is the page. Its answers: steps toward its top, then none.
        val barWidth = compose.onNodeWithTag(editor).fetchSemanticsNode().size.width.toFloat()
        var asked = 0
        reorder.scrollOf = { ask -> if (ask[2] != barWidth && asked++ < steps) -Step else 0f }
        val finger = placeOf("keyboard-chip-page-down").center
        val before = placeOf("keyboard-key-bar-editing").top
        compose.onNodeWithTag("keyboard-chip-page-down").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertTrue("the page was asked", asked >= steps)
        assertEquals("the page scrolled what the rule gave", before + steps * Step, placeOf("keyboard-key-bar-editing").top, 1f)
        compose.onNodeWithTag(editor).assertIsDisplayed()
        val cap = placeOf("keyboard-key-lifted").center
        assertEquals(finger.x, cap.x, 1f)
        assertEquals(finger.y, cap.y, 1f)
    }

    private fun dropAfterAMove(editor: String) {
        compose.onNodeWithTag(editor).performTouchInput { moveBy(Offset(12f, 0f)) }
        compose.waitForIdle()
        compose.onNodeWithTag(editor).performTouchInput { up() }
        compose.waitForIdle()
    }

    @Config(qualifiers = "w894dp-h300dp-land-420dpi")
    @Test fun onAFoldedScreenOnItsSideAListKeyReachesTheOneRowAboveTheView() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off)
        show(KeyBarLayout.OneRow, keyRules)
        compose.onNodeWithTag("settings-sheet").assertDoesNotExist()
        liftAtTheEndOfTheListAndWaitForTheBar("keyboard-key-bar-editor")
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        keyRules.row = listOf("PgDn") + bar
        dropAfterAMove("keyboard-key-bar-editor")
        assertEquals(listOf("PgDn") + bar, host.settings.keyBar)
    }

    @Config(qualifiers = "w894dp-h300dp-land-420dpi")
    @Test fun onAFoldedScreenOnItsSideAListKeyReachesTheTwoRowsAboveTheView() {
        val keyRules = FakeKeyLayoutRules(shown = KeyGrid(2, listOf("/", "Ctrl", "Esc", "Tab")), drop = BarDrop.Off)
        show(KeyBarLayout.TwoRows, keyRules)
        liftAtTheEndOfTheListAndWaitForTheBar("keyboard-key-grid-editor")
        keyRules.drop = BarDrop.Extra(0)
        keyRules.saves = "/,Ctrl,PgDn;Esc,Tab,"
        dropAfterAMove("keyboard-key-grid-editor")
        assertEquals("/,Ctrl,PgDn;Esc,Tab,", host.settings.keyBarGrid)
    }

    // The sheet is drawn where neither side of the window is under 600 dp: the page is its right part, and scrolls there.
    @Config(qualifiers = "w900dp-h600dp-420dpi")
    @Test fun onTheUnfoldedScreenSSheetAListKeyReachesTheOneRowAboveTheView() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off)
        show(KeyBarLayout.OneRow, keyRules)
        compose.onNodeWithTag("settings-sheet").assertExists()
        // A view this high shows the bar with the end of the list: the page is scrolled on into the group under the list.
        liftAtTheEndOfTheListAndWaitForTheBar("keyboard-key-bar-editor", low = "keyboard-volume-row", steps = 14)
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        keyRules.row = listOf("PgDn") + bar
        dropAfterAMove("keyboard-key-bar-editor")
        assertEquals(listOf("PgDn") + bar, host.settings.keyBar)
    }

    private companion object {
        /** The steps a test's rule gives the page where the test names no other count, and each one's px toward the page's top. */
        const val Steps = 13
        const val Step = 50f
    }
}
