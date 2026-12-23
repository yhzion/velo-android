package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.MenuSurface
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
import io.github.yhzion.velo.ComposerFailure

/** What can be read on a phone 360 dp wide at Android's largest font size (#1371), and what stays as it was at the usual one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-480dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class LargestTextTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fontScale = mutableFloatStateOf(1f)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.floatValue)) { VeloTheme(UiSize.Medium) { content() } }
    }

    private fun at(scale: Float) {
        fontScale.floatValue = scale
        compose.waitForIdle()
    }

    /** The [words] as they are drawn: words that only keep a room are measured and placed nowhere. */
    private fun placed(words: String) = compose.onNode(hasText(words) and SemanticsMatcher("is placed") { it.layoutInfo.isPlaced }, useUnmergedTree = true)

    private fun drawn(words: String): TextLayoutResult {
        val drawn = mutableListOf<TextLayoutResult>()
        val text = placed(words).fetchSemanticsNode()
        compose.runOnIdle { text.config[SemanticsActions.GetTextLayoutResult].action!!(drawn) }
        return drawn.single()
    }

    private fun TextLayoutResult.cut() = (0 until lineCount).any(::isLineEllipsized) || didOverflowHeight

    /** Whether a line of [words] ends inside a word. */
    private fun TextLayoutResult.breaksAWord(words: String) = (0 until lineCount - 1).any { words[getLineEnd(it) - 1] != ' ' }

    @Test fun aMenusCommandsAreReadWhole() {
        val commands = listOf("Text Size Larger", "Text Size Smaller", "Text Size Reset", "New Floating Pane", "Float and Minimize", "Mark as Unread",
            "Move Tab Forward", "Move Tab Backward", "Close Other Tabs…", "Remove Remote…", "Pane notifications…", EnterTabFullScreen)
        val name = "a-name-that-is-much-longer-than-the-menu"
        var room = 0f
        var widest = 0f
        show {
            room = VeloTheme.sizes.menuPadding.value
            widest = VeloTheme.sizes.menuWidth.value
            // As wide a place as an open menu has, and an icon before the words, as most of them have.
            Box(Modifier.padding(horizontal = VeloTheme.sizes.overlayMargin)) {
                MenuSurface(Modifier.testTag("menu")) {
                    for (command in commands) MenuItem(command, {}, Modifier.testTag(command), icon = Icons.Default.Search)
                    MenuItem(name, {}, lines = 1)
                }
            }
        }
        at(1f)
        fun menu() = compose.onNodeWithTag("menu").getUnclippedBoundsInRoot().let { (it.right - it.left).value }
        assertEquals("the menu is as wide as it was", widest, menu(), 0.5f)
        for (command in commands) {
            val row = compose.onNodeWithTag(command).getUnclippedBoundsInRoot()
            assertEquals("$command: one line at the usual size", 1, drawn(command).lineCount)
            assertEquals("$command: the row is as high as it was", 48f, (row.bottom - row.top).value, 0.5f)
        }
        assertTrue("a name is cut to its line", drawn(name).cut())
        at(2f)
        assertTrue("the menu keeps to its place: ${menu()}", menu() > widest && menu() <= 360f)
        for (command in commands) {
            assertTrue("$command is read whole", !drawn(command).cut())
            assertTrue("$command breaks between its words", !drawn(command).breaksAWord(command))
            val row = compose.onNodeWithTag(command).getUnclippedBoundsInRoot()
            val words = compose.onNodeWithText(command, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("$command has room above and under it: $row $words", (words.top - row.top).value >= room - 0.5f && (row.bottom - words.bottom).value >= room - 0.5f)
        }
        assertTrue("a name is cut to its line", drawn(name).cut())
    }

    @Test fun theFindBarSaysWhatItDoesWhereTheNameDoesNotFit() {
        val label = mutableStateOf("zsh")
        show {
            Box(Modifier.width(300.dp)) {
                PaneSearchBarContent("", PaneSearchState(), label.value, onQueryChange = {}, onPrev = {}, onNext = {}, onClose = {})
            }
        }
        fun says(hint: String) = placed(hint).assertExists()
        at(1f)
        says("Find in zsh")
        label.value = "a-name-that-is-much-longer-than-the-bar"
        compose.waitForIdle()
        // The start of a long name still says which pane.
        says("Find in a-name-that-is-much-longer-than-the-bar")
        at(2f)
        compose.onNode(hasText("Find") and SemanticsMatcher("is placed") { it.layoutInfo.isPlaced }, useUnmergedTree = true)
            .assertTextEquals("Find")
        assertTrue("it is read whole", !drawn("Find").cut())
        compose.onNodeWithContentDescription("Find in a-name-that-is-much-longer-than-the-bar").assertExists()
    }

    @Test fun composesTitleKeepsItsWordAndStandsBesideTheActionWhereBothFit() {
        show {
            val conn = rememberFakeConnection(UiState(status = "connected", server = "studio", session = "s", window = "w", focused = "pane",
                windows = listOf(WindowInfo("w", layout = LayoutNode(block = "pane")))))
            val target = remember(conn) { ComposerTarget(conn, "s", "pane", 1L, "studio · zsh") }
            OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize())
                ComposerDialog(target, notificationPending = false, isCurrent = { true }, onClose = {})
            }
        }
        for (scale in listOf(1f, 2f)) {
            at(scale)
            assertEquals("x$scale: the title is one line", 1, drawn("Compose").lineCount)
            val title = compose.onNodeWithText("Compose", useUnmergedTree = true).getBoundsInRoot()
            val action = placed("Send and submit").getBoundsInRoot()
            assertEquals("x$scale: the action is under the title", scale > 1f, action.top >= title.bottom)
            assertTrue("x$scale: the action is read whole", !drawn("Send and submit").cut())
        }
    }

    @Test fun composesTitleStaysWhereItIsWhenTheActionGoes() {
        val draft = ComposerDraft().apply { text = "ls" }
        var width by mutableStateOf(360.dp)
        show {
            val conn = rememberFakeConnection(UiState(status = "connected", server = "studio", session = "s", window = "w", focused = "pane",
                windows = listOf(WindowInfo("w", layout = LayoutNode(block = "pane")))))
            val target = remember(conn) { ComposerTarget(conn, "s", "pane", 1L, "studio · zsh") }
            OverlayLayerBox(remember { OverlayLayer() }, Modifier.width(width).fillMaxHeight()) {
                Box(Modifier.fillMaxSize())
                ComposerDialog(target, notificationPending = false, isCurrent = { true }, onClose = {}, draft = draft)
            }
        }
        fun top(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().top.value
        /** How far the title is over the line that says where the draft goes, with the button said to be there or not. */
        fun over(button: Boolean): Float {
            compose.waitForIdle()
            if (button) placed("Send and submit").assertExists() else placed("Send and submit").assertDoesNotExist()
            // Nor is the empty room read as a button.
            compose.onAllNodesWithText("Send and submit").assertCountEquals(if (button) 1 else 0)
            return top("studio · zsh") - top("Compose")
        }
        // In the narrowest window the button's words go on to a second line at the largest size, and "Sending…" does not.
        for (wide in listOf(360.dp, 260.dp)) for (scale in listOf(1f, 2f)) {
            width = wide
            // The question of a discard is there already as the size changes, as in an activity made again.
            compose.onNodeWithText("Cancel").performClick()
            at(scale)
            val asked = over(button = false)
            compose.onNodeWithText("Keep").performClick()
            assertEquals("$wide x$scale: as the button is back", asked, over(button = true), 0.5f)
            assertTrue(draft.beginSend(true))
            assertEquals("$wide x$scale: while it sends", asked, over(button = false), 0.5f)
            compose.onAllNodesWithText("Sending…").assertCountEquals(2) // The title's button and Send.
            draft.finish(ComposerFailure("no", wroteNothing = true))
        }
    }
}
