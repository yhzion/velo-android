package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The copy-mode bar keeps its height on a phone: its words fit in two lines beside the four buttons. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage],
    qualifiers = "w411dp-h914dp-420dpi")
class CopyModeBarHeightTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theHintFitsInTwoLinesBesideTheButtonsOnAPhone() {
        val block = "block:two"
        val window = WindowInfo("tab", layout = LayoutNode(block = block))
        compose.setContent {
            val conn = rememberFakeConnection(UiState(status = "connected", window = window.id, windows = listOf(window)))
            VeloTheme { Box { PaneCopyMode(conn, block, "zsh") {} } }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("zsh · Copy mode", substring = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val text = layouts.single()
        assertTrue("the label and the hint take ${text.lineCount} lines", text.lineCount <= 2)
        assertFalse("the hint is cut off", text.hasVisualOverflow)
    }
}
