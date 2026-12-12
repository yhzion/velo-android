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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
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
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, open = SettingsOpen(keyBarLayout = layout)))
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
     * Scrolls the page on until the middle of the list's last key, F12, is its own height under the top of the page's
     * view: inside the band where a held key scrolls the page, and far enough down that the lifted cap, which
     * [LiftedKey] keeps inside the editor, can be under the finger once the editor reaches the top. Where the rows
     * under the list would leave it is no part of what is tested.
     */
    private fun holdTheLastKeyNearTheTop() {
        val chip = compose.onNodeWithTag("keyboard-chip-f12", useUnmergedTree = true).fetchSemanticsNode()
        val page = generateSequence(chip.parent) { it.parent }.first { SemanticsActions.ScrollBy in it.config }
        val under = chip.boundsInRoot.center.y - page.boundsInRoot.top
        compose.onNode(SemanticsMatcher("the page") { it.id == page.id })
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, under - chip.size.height) }
        compose.waitForIdle()
    }

    /**
     * A key at the end of the list is lifted with the bar ([editor]) above the page's view, the page scrolled until
     * that key is in view, and on until it is near the view's top where [nearTheTop] ([holdTheLastKeyNearTheTop]);
     * the page scrolls what the rule gives, the cap stays under the finger, and the bar comes into view.
     */
    private fun liftAtTheEndOfTheListAndWaitForTheBar(editor: String, nearTheTop: Boolean = false) {
        compose.onNodeWithTag("keyboard-chip-f12").performScrollTo()
        compose.waitForIdle()
        if (nearTheTop) holdTheLastKeyNearTheTop()
        compose.onNodeWithTag(editor).assertIsNotDisplayed()
        val chip = compose.onNodeWithTag("keyboard-chip-f12").assertIsDisplayed()
        // Stop when the editor reaches the top of the scroll viewport, as the real rule does.
        val barWidth = compose.onNodeWithTag(editor).fetchSemanticsNode().size.width.toFloat()
        val before = placeOf("keyboard-key-bar-editing").top
        reorder.scrollOf = { ask -> if (ask[2] == barWidth) 0f else ask[5].coerceIn(-50f, 0f) }
        val finger = placeOf("keyboard-chip-f12").center
        chip.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val topInViewport = reorder.scrollAsked.first { it[2] != barWidth }[5]
        assertTrue("the editor began above the viewport", topInViewport < 0f)
        assertEquals("the editor reached the viewport top", before - topInViewport, placeOf("keyboard-key-bar-editing").top, 1f)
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
        keyRules.row = listOf("F12") + bar
        dropAfterAMove("keyboard-key-bar-editor")
        assertEquals(listOf("F12") + bar, host.settings.keyBar)
    }

    @Config(qualifiers = "w894dp-h300dp-land-420dpi")
    @Test fun onAFoldedScreenOnItsSideAListKeyReachesTheTwoRowsAboveTheView() {
        val keyRules = FakeKeyLayoutRules(shown = KeyGrid(2, listOf("/", "Ctrl", "Esc", "Tab")), drop = BarDrop.Off)
        show(KeyBarLayout.TwoRows, keyRules)
        liftAtTheEndOfTheListAndWaitForTheBar("keyboard-key-grid-editor")
        keyRules.drop = BarDrop.Extra(0)
        keyRules.saves = "/,Ctrl,F12;Esc,Tab,"
        dropAfterAMove("keyboard-key-grid-editor")
        assertEquals("/,Ctrl,F12;Esc,Tab,", host.settings.keyBarGrid)
    }

    // The sheet is drawn where neither side of the window is under 600 dp: the page is its right part, and scrolls there.
    @Config(qualifiers = "w900dp-h600dp-420dpi")
    @Test fun onTheUnfoldedScreenSSheetAListKeyReachesTheOneRowAboveTheView() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off)
        show(KeyBarLayout.OneRow, keyRules)
        compose.onNodeWithTag("settings-sheet").assertExists()
        // A view this high shows the bar with the end of the list: the page is scrolled on until that key is near the top.
        liftAtTheEndOfTheListAndWaitForTheBar("keyboard-key-bar-editor", nearTheTop = true)
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        keyRules.row = listOf("F12") + bar
        dropAfterAMove("keyboard-key-bar-editor")
        assertEquals(listOf("F12") + bar, host.settings.keyBar)
    }
}
