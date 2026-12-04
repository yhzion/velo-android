package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The two lines a remote's Details panel opens with (#544): the running Rex Server version and the
 * control API revision. Each is named, says [NOT_KNOWN_YET] for what the server has not said, and is
 * read by a screen reader as "name, value".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ServerDiagnosticsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var state: UiState? by mutableStateOf(null)

    private fun show() {
        compose.setContent { VeloTheme(UiSize.Medium) { Column { ServerDiagnostics(state) } } }
        compose.waitForIdle()
    }

    /** What a screen reader says of the lines with [value], by the text under each name. */
    private fun spoken(): List<String> = listOf("Rex Server version", "Control API revision").map { label ->
        val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        // The lines clear their children's semantics and speak as one: the node holding the label is the line itself.
        checkNotNull(node.parent?.config?.getOrNull(SemanticsProperties.ContentDescription)).single()
    }

    @Test
    fun theTwoLinesAreNamedAndReadAsNameAndValue() {
        state = UiState(status = "connected", serverVersion = "1.0.1", controlApiRevision = 22)
        show()
        compose.onNodeWithText("1.0.1", useUnmergedTree = true)
        compose.onNodeWithText("22", useUnmergedTree = true)
        assertEquals(listOf("Rex Server version, 1.0.1", "Control API revision, 22"), spoken())
    }

    @Test
    fun whatTheServerHasNotSaidIsNotKnownYetAndFollowsTheState() {
        show()
        assertEquals(listOf("Rex Server version, Not known yet", "Control API revision, Not known yet"), spoken())
        compose.onAllNodesWithText("Not known yet", useUnmergedTree = true).fetchSemanticsNodes().also { assertEquals(2, it.size) }
        // An older server names its revision but has no version to give; the lines change as the state does.
        state = UiState(status = "connected", controlApiRevision = 21)
        compose.waitForIdle()
        assertEquals(listOf("Rex Server version, Not known yet", "Control API revision, 21"), spoken())
    }
}
