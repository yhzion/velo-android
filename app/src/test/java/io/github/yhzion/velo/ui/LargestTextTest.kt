package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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

    private fun drawn(words: String): TextLayoutResult {
        val drawn = mutableListOf<TextLayoutResult>()
        val text = compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode()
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
        show {
            room = VeloTheme.sizes.menuPadding.value
            MenuSurface {
                for (command in commands) MenuItem(command, {}, Modifier.testTag(command))
                MenuItem(name, {}, lines = 1)
            }
        }
        at(1f)
        for (command in commands) {
            val row = compose.onNodeWithTag(command).getUnclippedBoundsInRoot()
            assertEquals("$command: one line at the usual size", 1, drawn(command).lineCount)
            assertEquals("$command: the row is as high as it was", 48f, (row.bottom - row.top).value, 0.5f)
        }
        assertTrue("a name is cut to its line", drawn(name).cut())
        at(2f)
        for (command in commands) {
            assertTrue("$command is read whole", !drawn(command).cut())
            assertTrue("$command breaks between its words", !drawn(command).breaksAWord(command))
            val row = compose.onNodeWithTag(command).getUnclippedBoundsInRoot()
            val words = compose.onNodeWithText(command, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("$command has room above and under it: $row $words", (words.top - row.top).value >= room - 0.5f && (row.bottom - words.bottom).value >= room - 0.5f)
        }
        assertTrue("a name is cut to its line", drawn(name).cut())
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
            val action = compose.onNodeWithText("Send and submit", useUnmergedTree = true).getBoundsInRoot()
            assertEquals("x$scale: the action is under the title", scale > 1f, action.top >= title.bottom)
            assertTrue("x$scale: the action is read whole", !drawn("Send and submit").cut())
        }
    }

    @Test fun composesTitleStaysWhereItIsWhenTheActionGoes() {
        show {
            val conn = rememberFakeConnection(UiState(status = "connected", server = "studio", session = "s", window = "w", focused = "pane",
                windows = listOf(WindowInfo("w", layout = LayoutNode(block = "pane")))))
            val target = remember(conn) { ComposerTarget(conn, "s", "pane", 1L, "studio · zsh") }
            OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize())
                ComposerDialog(target, notificationPending = false, isCurrent = { true }, onClose = {})
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("ls")
        for (scale in listOf(1f, 2f)) {
            at(scale)
            fun rows() = listOf("Compose", "studio · zsh").map { compose.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot() }
            val (title, target) = rows()
            compose.onNodeWithText("Cancel").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Discard this draft?").assertExists()
            compose.onNodeWithText("Send and submit").assertDoesNotExist()
            val (titleThen, targetThen) = rows()
            assertEquals("x$scale: the title is as far over the draft", (target.top - title.top).value, (targetThen.top - titleThen.top).value, 0.5f)
            compose.onNodeWithText("Keep").performClick()
            compose.waitForIdle()
        }
    }
}
