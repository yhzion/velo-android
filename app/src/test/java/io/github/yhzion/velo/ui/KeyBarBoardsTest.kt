package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onParent
import androidx.compose.ui.unit.DpRect
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The workspace's key bar at the key bar canvas's board sizes (#380; `Main` section 1): which layout it draws, asked of
 * the core's rule with the one row's fit, the grid's caps of one width, an empty cell with no node, and the width it
 * saves for the Keyboard settings. The rule's answers are the board's ([FakeKeyLayoutRules]); `zig build test` holds
 * the rule itself.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class KeyBarBoardsTest {
    private val compose = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private lateinit var input: TerminalInputView
    private var conn: HostConnection? = null
    private var app: AppController? = null

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    // The boards' keys: the one row, and the grid arranged with Up over Down and the sixth cell of row 1 empty.
    private val row = listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "/", "Tab", "Enter", "Left", "Down", "Right")
    private val grid = KeyGrid(6, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))
    private val rules = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = grid)

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    /** The workspace at Medium, the core answering [takesGrid] whether to show the grid. */
    private fun workspace(takesGrid: Boolean, row: List<String> = this.row): AppController {
        rules.grid = takesGrid
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveKeyBar(row)
        app.settings.saveKeyBarGrid("Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right")
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalKeyLayoutRules provides rules,
                // A key pressed here is told and felt (#384): the core cannot load in a JVM test.
                LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalKeyFeelRules provides FakeKeyFeelRules(),
                LocalModifierLockRules provides FakeModifierLockRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }.also { input = it }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        return app
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun width(b: DpRect) = (b.right - b.left).value
    private fun height(b: DpRect) = (b.bottom - b.top).value

    /** The grid drawn: two rows of caps of one width, Up over Down, nothing in the empty cell; its width saved. */
    private fun assertTheGrid(app: AppController) {
        assertEquals(listOf(true to false), rules.usesGridAsked.distinct())
        val bar = bounds("key-bar")
        assertEquals("two rows: 6 + 44 + 6 + 44 + 6", 106f, height(bar), 1f)
        val caps = row.associateWith { bounds(keyTestTag(it)) }
        for (cap in caps.values) assertEquals(width(caps.getValue("Esc")), width(cap), 0.5f)
        assertEquals(caps.getValue("Down").left.value, caps.getValue("Up").left.value, 0.5f)
        assertEquals(caps.getValue("Esc").bottom.value + 6f, caps.getValue("/").top.value, 0.5f)
        // The empty cell keeps its column: Right, under it, ends a gap from the strip's end.
        assertEquals(6f, bar.right.value - caps.getValue("Right").right.value, 0.5f)
        // Eleven keys and no twelfth node for the empty cell.
        assertEquals(11, compose.onAllNodes(androidx.compose.ui.test.hasTestTag("key-bar").let { androidx.compose.ui.test.hasAnyAncestor(it) }
            and androidx.compose.ui.test.hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.runOnIdle { assertEquals(width(bar), app.settings.twoRowWidth!!, 0.5f) }
        assertTheWidthTheSettingsJudge(app, bar)
    }

    /** The bar is as wide as [workspaceKeyBarWidth] says from the window, the size and the margins (#382 judges by it). */
    private fun assertTheWidthTheSettingsJudge(app: AppController, bar: DpRect) {
        val config = view.resources.configuration
        val density = view.resources.displayMetrics.density
        val window = view.resources.displayMetrics.widthPixels / density
        val m = workspaceMargins(UiSize.Medium, app.settings.paneStyle == "compact",
            isCompact(config.screenWidthDp.toFloat(), config.screenHeightDp.toFloat()), density)
        assertEquals(workspaceKeyBarWidth(window, UiSize.Medium, m.outerX.value, m.gap.value), width(bar), 1f)
    }

    /** One row drawn, the grid never shown: no width saved. */
    private fun assertOneRow(app: AppController, upright: Boolean, fits: Boolean?) {
        val asked = rules.usesGridAsked.distinct()
        assertTrue("$asked", asked.isNotEmpty() && asked.all { it.first == upright && (fits == null || it.second == fits) })
        val bar = bounds("key-bar")
        assertEquals("one row: 6 + 44 + 6", 56f, height(bar), 1f)
        val caps = row.map { bounds(keyTestTag(it)) }
        for (cap in caps) assertEquals(caps.first().top.value, cap.top.value, 0.5f)
        compose.runOnIdle { assertNull(app.settings.twoRowWidth) }
        assertTheWidthTheSettingsJudge(app, bar)
    }

    // WsBarKeyBar: the bar phone upright. Eleven caps of 36 do not fit its bar of 309.
    @Config(qualifiers = "w393dp-h894dp-420dpi")
    @Test fun theBarPhoneUprightShowsTheGrid() = assertTheGrid(workspace(takesGrid = true))

    // WsClosedKeyBar: the folded screen upright.
    @Config(qualifiers = "w475dp-h751dp-420dpi")
    @Test fun theFoldedScreenUprightShowsTheGrid() = assertTheGrid(workspace(takesGrid = true))

    // WsOpenKeyBar: the unfolded screen upright, where the one row fits.
    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun theUnfoldedScreenUprightKeepsOneRow() = assertOneRow(workspace(takesGrid = false), upright = true, fits = true)

    // WsBarLandKeyBar, WsClosedLandKeyBar, WsOpenLandKeyBar: any window lying down keeps one row.
    @Config(qualifiers = "w894dp-h393dp-420dpi")
    @Test fun theBarPhoneOnItsSideKeepsOneRow() = assertOneRow(workspace(takesGrid = false), upright = false, fits = null)

    @Config(qualifiers = "w751dp-h475dp-420dpi")
    @Test fun theFoldedScreenOnItsSideKeepsOneRow() = assertOneRow(workspace(takesGrid = false), upright = false, fits = null)

    @Config(qualifiers = "w1088dp-h821dp-420dpi")
    @Test fun theUnfoldedScreenOnItsSideKeepsOneRow() = assertOneRow(workspace(takesGrid = false), upright = false, fits = true)

    // A modifier armed on the one row lets go when the layout shown next lacks it (#380): Shift is on the one row only.
    @Config(qualifiers = "w393dp-h894dp-420dpi")
    @Test fun aModifierArmedOnOneLayoutLetsGoWhenTheNextLacksIt() {
        val app = workspace(takesGrid = false, row = listOf("Shift", "Ctrl") + row.filter { it != "Ctrl" })
        fun key(name: String) = compose.onNodeWithTag(keyTestTag(name), useUnmergedTree = true).onParent()
        key("Shift").performClick()
        key("Ctrl").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(stickyMeta(setOf("Ctrl", "Shift")), input.stickyMeta) }
        // The window now takes the grid, which has Ctrl and no Shift; the core keeps Ctrl.
        rules.grid = true
        rules.keeps = setOf("Ctrl")
        rules.shown = KeyGrid(grid.columns, grid.cells.toList())
        compose.runOnIdle { app.settings.saveKeyBarGrid("Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right,") }
        compose.waitForIdle()
        assertEquals(setOf("Ctrl", "Shift") to grid.cells.filterNotNull(), rules.keepAsked.last())
        compose.runOnIdle { assertEquals(stickyMeta(setOf("Ctrl")), input.stickyMeta) }
        key("Ctrl").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithTag(keyTestTag("Shift"), useUnmergedTree = true).assertDoesNotExist()
        // Nothing armed: the core is not asked again when the layout changes back.
        key("Ctrl").performClick()
        compose.waitForIdle()
        val asked = rules.keepAsked.size
        rules.grid = false
        compose.runOnIdle { app.settings.saveKeyBarGrid("Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right") }
        compose.waitForIdle()
        assertEquals(asked, rules.keepAsked.size)
    }
}
