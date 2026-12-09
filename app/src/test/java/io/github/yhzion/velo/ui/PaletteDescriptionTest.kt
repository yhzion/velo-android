package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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

/**
 * The command palette draws a command's description line under its title whether the row can be run or not, and a note
 * only under a row that cannot (#800): a pane's resume line is the first kind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class PaletteDescriptionTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun palette(commands: List<PaletteCommand>) = compose.setContent {
        VeloTheme(UiSize.Medium) {
            // The palette opens over the content, as it does over the workspace, for the test to see it.
            val layer = remember { OverlayLayer() }
            OverlayLayerBox(layer, Modifier.fillMaxSize()) {
                CommandPalette(
                    query = "", onQueryChange = {}, commands = commands, connectedRemotes = emptyList(),
                    onNewSessionOn = {}, onDismiss = {},
                )
            }
        }
    }

    @Test fun anEnabledCommandShowsTheLineAboutItUnderItsTitle() {
        palette(
            listOf(
                PaletteCommand("Focus Pane: Pane 2 · claude", enabled = true, description = "claude resumes after a restart") {},
                PaletteCommand("Focus Pane: Pane 3 · htop") {},
            ),
        )
        compose.onNodeWithText("Focus Pane: Pane 2 · claude").assertExists()
        compose.onNodeWithText("claude resumes after a restart").assertExists()
        compose.onAllNodesWithText("resumes after a restart", substring = true).assertCountEquals(1)
    }

    @Test fun aNoteIsDrawnOnlyUnderARowThatCannotBeRun() {
        palette(
            listOf(
                PaletteCommand("Focus Pane: Pane 2 · claude", enabled = true, note = "not shown while it can run") {},
                PaletteCommand("Focus Pane: Pane 3 · htop", enabled = false, note = "Offline") {},
            ),
        )
        // The reason a row cannot be run is drawn under it, and only there: an enabled row's note has no place.
        compose.onNodeWithText("Offline").assertExists()
        compose.onAllNodesWithText("not shown while it can run", substring = true).assertCountEquals(0)
    }
}
