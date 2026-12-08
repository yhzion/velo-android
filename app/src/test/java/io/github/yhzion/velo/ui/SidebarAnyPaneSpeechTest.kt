package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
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
 * A tab whose pane beside its lead pane works (#790), as a screen reader gets it: its row says the work once, in its
 * second line, with the working dots or the progress pie beside it, and Activity lists it under Working with the words
 * of the pane that works. Each reads the AccessibilityNodeInfo tree a service gets ([Speech]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class SidebarAnyPaneSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View

    private val actions = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
    )

    /**
     * The shown session's one tab, split: a shell is its focused pane, and `make` works in the pane beside it, at [progress] %
     * and saying [words], four seconds ago. The core lists the tab by its focused pane, and the top level describes both panes.
     */
    private fun split(progress: Int?, words: String = "") = UiState(
        status = "connected", server = "live", session = "session:s", window = "w", focused = "lead",
        sessions = listOf(SessionInfo("session:s", "live", listOf(TabInfo("w", label = "deploy", block = "lead", panes = 2,
            terminalBlocks = listOf("lead", "two"), title = "alice@mac:~", program = "zsh", cwd = "~/src")))),
        windows = listOf(WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "lead"), second = LayoutNode(block = "two")))),
        blocks = mapOf(
            "lead" to BlockInfo(title = "alice@mac:~", program = "zsh", cwd = "~/src"),
            "two" to BlockInfo(program = "make", activity = "working", since = System.currentTimeMillis() - 4_000, progress = progress, statusSummary = words),
        ),
    )

    /** Shows the scene [scene], built as the first composition runs, as a fidelity scene's is: its report's age counts from there. */
    private fun show(scene: () -> UiState, activity: Boolean) {
        val read = ActivityReadState()
        // The working dots and a running capsule never rest: the clock moves only when the test moves it.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val ui = remember { scene() }
            CompositionLocalProvider(
                LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                VeloTheme(UiSize.Medium) {
                    if (activity) observeActivity(ui, read, System.currentTimeMillis())
                    Sidebar(deviceRow(TailnetState.Running("velo-phone.tailnet.example", listOf("100.101.12.7")), paused = false, nodeName = "velo-phone"),
                        listOf(SidebarHost(Remote("remote:a", "a", "https://a.example.ts.net"), ui, read, active = true, removed = false)),
                        Modifier, actions, state = remember { SidebarState().apply { activityOnly = activity } })
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    /** What the node tagged [tag] says. */
    private fun said(tag: String): List<String> = compose.runOnIdle { Speech.saidAt(view, compose.onNodeWithTag(tag).fetchSemanticsNode().id) }

    /** The state a service says for the node tagged [tag], read from its AccessibilityNodeInfo. */
    private fun stateOf(tag: String): String? =
        compose.runOnIdle { Speech.node(view, compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().id).stateDescription?.toString() }

    /** How many times [word] is among the words a node [says]. */
    private fun times(says: List<String>, word: String): Int = says.joinToString().split(word).size - 1

    @Test fun aRowSaysTheWorkOfAPaneBesideItsLeadPaneOnceWithTheDotsBeside() {
        show({ split(progress = null) }, activity = false)
        compose.onNodeWithTag("tab-working-w", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tab-tile-w-logo", useUnmergedTree = true).assertExists()
        // The tile says the two panes' programs and the row its name, as for any split; the second line says the work and
        // when the pane reported it. The tile has no state of its own, so the work is said once.
        val said = said("tab-row-w")
        assertEquals(listOf("Selected", "zsh, 2 panes: 1 make, 1 zsh, deploy, Working · 4s since report · ~/src"), said)
        assertEquals("Working said once, among $said", 1, times(said, "Working"))
        assertEquals(null, stateOf("tab-tile-w"))
    }

    @Test fun aProgressPieOfTheWorkingPaneTakesTheDotsPlaceAndItsPercentIsSaidOnce() {
        show({ split(progress = 30) }, activity = false)
        compose.onNodeWithTag("tab-tile-w-pie", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tab-working-w", useUnmergedTree = true).assertDoesNotExist()
        val said = said("tab-row-w")
        assertEquals(listOf("Selected", "zsh, 2 panes: 1 make, 1 zsh, deploy, Working · 30% · 4s since report · ~/src"), said)
        assertEquals(listOf(1, 1), listOf(times(said, "Working"), times(said, "30%")))
        assertEquals(null, stateOf("tab-tile-w"))
    }

    @Test fun activityListsTheTabUnderWorkingAndSaysTheWorkingPanesWordsOnce() {
        show({ split(progress = null, words = "Compiling") }, activity = true)
        // The group's title says it works. The row of the shown tab says it is selected, then the tile's words, the tab,
        // its session, its age and the words of the pane that works, once.
        compose.onNodeWithTag("activity-group-Working").assertExists()
        compose.onNodeWithTag("activity-capsule-remote:a/session:s/w", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tab-row-w").assertDoesNotExist()
        val said = said("activity-row-remote:a/session:s/w")
        assertEquals(listOf("Selected", "zsh, 2 panes: 1 make, 1 zsh, deploy, live, now, Compiling"), said)
        assertEquals("Compiling said once, among $said", 1, times(said, "Compiling"))
        assertTrue(said.toString(), "Working" !in said)
    }
}
