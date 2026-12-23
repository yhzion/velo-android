package io.github.yhzion.velo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every page of Rex Blocks shows its words whole in a narrow tab and with large text (#1259): what does not fit wraps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexBlocksNarrowTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val catalog = """{"shell":true,"browser":true,"viewer":true,"send":true,"receive":true,"guide":true,"dial":true,""" +
        """"listen":true,"microphone":true,"speaker":true}"""
    private val pages = listOf(
        "File Browser…", "Open File…", "Send to Remote…", "Save to This Device…", "Reverse Forward…", "Rex Audio…", "Setup Guide…",
    )

    @After fun reset() = ShadowVeloCore.resetRex()

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    /** The words of the open page that lose their end or leave the window's right edge. */
    private fun cut(): List<String> {
        compose.waitForIdle()
        val drawn = SemanticsMatcher("draws text") { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
        return compose.onAllNodes(drawn, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
            val layout = layouts.single()
            // Not `hasVisualOverflow`: this result is made with the widest width allowed, and says so of every short text.
            val lines = 0 until layout.lineCount
            val out = layout.didOverflowHeight || lines.any(layout::isLineEllipsized) ||
                lines.any { layout.getLineRight(it) - layout.getLineLeft(it) > node.size.width + 1 } ||
                node.positionInRoot.x + node.size.width > generateSequence(node) { it.parent }.last().size.width
            layout.layoutInput.text.text.takeIf { out }
        }
    }

    private fun cutOnEveryPage(size: UiSize = UiSize.Medium): Map<String, List<String>> {
        ShadowVeloCore.rexReply = { _, request -> if (request.contains("catalog")) catalog else """{"code":"ServerRefused"}""" }
        ShadowVeloCore.rexHold = { _, request -> "\"action\":\"guide\"" in request }
        ShadowVeloCore.rexStatus = { """{"ready":true,"generation":4,"step":"tabs"}""" }
        compose.setContent {
            val context = LocalContext.current
            val conn = rememberFakeConnection(UiState(status = "connected", session = "s", sessions = listOf(SessionInfo("s", "Project"))))
            VeloTheme(size = size) {
                // A panel holds on to the scope it is opened on, which there is once the state has arrived.
                if (!conn.connected) return@VeloTheme
                val panel = remember(conn) { RexPanel(conn, "s", "Laptop") { true } }
                val audio = remember(conn) { RexAudioRuns(conn, context.applicationContext) }
                RexBlocks(panel, audio, "b", { SplitRoom(null, null) }, {}, {})
            }
        }
        waitFor("Setup Guide…")
        val found = linkedMapOf("Rex Blocks" to cut())
        for (page in pages) {
            compose.onNodeWithText(page).performScrollTo().performClick()
            waitFor(if (page == "Setup Guide…") " of 5" else "Back")
            found[page] = cut()
            compose.onNodeWithText("Back").performClick()
            waitFor("Setup Guide…")
        }
        return found.filterValues { it.isNotEmpty() }
    }

    private fun assertWhole(size: UiSize = UiSize.Medium) = assertEquals(emptyMap<String, List<String>>(), cutOnEveryPage(size))

    /** The Fold8's cover display, with the largest text of Android's settings and Velo's largest size. */
    @Test @Config(qualifiers = "w393dp-h800dp-420dpi", fontScale = 2f) fun onTheCoverDisplayWithTheLargestText() = assertWhole(UiSize.Large)

    /** The least width Android gives a window beside another. */
    @Test @Config(qualifiers = "w220dp-h800dp-420dpi") fun inTheNarrowestTab() = assertWhole()

    @Test @Config(qualifiers = "w220dp-h800dp-420dpi", fontScale = 1.3f) fun inTheNarrowestTabWithLargeText() = assertWhole()

    @Test @Config(qualifiers = "w220dp-h800dp-420dpi", fontScale = 2f) fun inTheNarrowestTabWithTheLargestText() = assertWhole()
}
