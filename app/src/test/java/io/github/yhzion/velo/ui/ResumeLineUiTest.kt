package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import io.github.yhzion.velo.core.BlockInfo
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
 * The hardware keys' pane switcher lists the panes of the shown tab: a pane whose terminal has a resume record says under
 * its name that its program resumes after a restart, and a pane without one has no such line (#800).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ResumeLineUiTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun switcher(blocks: Map<String, BlockInfo>, minimized: List<String> = emptyList()) = compose.setContent {
        VeloTheme(UiSize.Medium) {
            // The menu opens over the content, as it does over the workspace, for the test to see it.
            val layer = remember { OverlayLayer() }
            OverlayLayerBox(layer, Modifier.fillMaxSize()) {
                KeyboardPanePicker(listOf("a", "b"), listOf("a", "b"), focused = "b", blocks = blocks,
                    minimized = minimized, onDismiss = {}, onPick = {})
            }
        }
    }

    @Test fun aPaneWithAResumeRecordSaysUnderItsNameThatItsProgramResumesAfterARestart() {
        switcher(mapOf("a" to BlockInfo(title = "claude", resume = "claude"), "b" to BlockInfo(title = "build")))
        // The line is the row's own, under its name, as a menu item's note is.
        compose.onNode(hasText("Pane 1 · claude") and hasText("claude resumes after a restart")).assertExists()
        compose.onNode(hasText("Pane 2 (focused) · build") and hasText("resumes after a restart", substring = true).not()).assertExists()
        compose.onAllNodesWithText("resumes after a restart", substring = true).assertCountEquals(1)
    }

    @Test fun aPaneWithoutAResumeRecordHasNoLineUnderItsName() {
        switcher(mapOf("a" to BlockInfo(title = "claude"), "b" to BlockInfo(title = "build", resume = "")))
        compose.onNode(hasText("Pane 1 · claude")).assertExists()
        compose.onNode(hasText("Pane 2 (focused) · build")).assertExists()
        compose.onAllNodesWithText("resumes after a restart", substring = true).assertCountEquals(0)
    }
    @Test fun aMinimizedPanesViewRowSaysWhatItResumesToo() {
        // A minimized pane's capsule cannot hold the line, so the switcher's row under it says it (#800).
        switcher(mapOf("a" to BlockInfo(title = "claude"), "b" to BlockInfo(title = "build"),
            "m" to BlockInfo(title = "claude", resume = "claude")), minimized = listOf("m"))
        compose.onNode(hasText("View on This Device: claude") and hasText("claude resumes after a restart")).assertExists()
    }
}
