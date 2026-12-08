package io.github.yhzion.velo.ui

import android.app.Application
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Copy mode from the palette, and its own Select All and search (#648). What the keys do to the selection is the
 * core's rule (`Pane.copyModeKey`, `Pane.find`, test_pane.zig). Here: the palette opens copy mode on the focused
 * pane; the Select all button and Ctrl+A reach the core as copy-mode A; `/` opens the search, even when Shift is
 * pressed before `/` is released; the first Esc closes the search and the second copy mode; and none of `/`,
 * Ctrl+A or Esc reaches the program as a key or text. Typing into the search field is not covered here.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class CopyModeEntryTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var conn: HostConnection? = null
    private var app: AppController? = null

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun copyModeEvents() = ShadowVeloCore.events.filter { it.startsWith("copy-mode") }

    @Test fun thePaletteStartsCopyModeOnTheFocusedPane() {
        // Two panes, the second focused: copy mode must open there, not on the first.
        val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "b",
            windows = listOf(WindowInfo("w1", layout = LayoutNode(dir = "row", ratio = 0.5f, first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))))
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(onLeft = false), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        ShadowVeloCore.events.clear()
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        val field = compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette"))
        field.performTextInput("copy")
        settle()
        field.performImeAction()
        settle()
        compose.onNodeWithContentDescription("Exit copy mode").assertIsDisplayed()
        assertEquals(listOf("copy-mode b 0 false"), copyModeEvents())
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun selectAllAndTheSearchStayLocalAndEscapeLeavesTheSearchThenCopyMode() {
        val block = "block:two"
        val window = WindowInfo("tab", layout = LayoutNode(block = block))
        ShadowVeloCore.events.clear()
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
        compose.setContent {
            val conn = rememberFakeConnection(UiState(status = "connected", window = window.id, windows = listOf(window)))
            var open by remember { mutableStateOf(true) }
            VeloTheme { if (open) PaneCopyMode(conn, block, "Pane 1") { open = false } }
        }
        val selectAll = "copy-mode $block ${KeyEvent.KEYCODE_A} false"
        compose.onNodeWithContentDescription("Select all").performClick()
        compose.onNodeWithContentDescription("Copy selection").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.A) } }
        compose.runOnIdle { assertEquals(listOf("copy-mode $block 0 false", selectAll, selectAll), copyModeEvents()) }

        compose.onNodeWithContentDescription("Copy selection").performKeyInput { pressKey(Key.Slash) }
        settle()
        val search = compose.onNode(hasSetTextAction())
        search.assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit copy mode").assertDoesNotExist()
        search.performKeyInput { pressKey(Key.Escape) }
        settle()
        // The first Esc closes only the search: copy mode is still open, its selection kept.
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Pane 1 · Copy mode", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("copy-mode $block 0 false", selectAll, selectAll), copyModeEvents()) }

        compose.onNodeWithContentDescription("Copy selection").performKeyInput { pressKey(Key.Escape) }
        settle()
        compose.onNodeWithContentDescription("Exit copy mode").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("copy-mode $block ${KeyEvent.KEYCODE_ESCAPE} false", copyModeEvents().last())
            assertEquals(emptyList<Any>(), ShadowVeloCore.keys)
            assertEquals(emptyList<Any>(), ShadowVeloCore.texts)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun slashOpensTheSearchOnItsReleaseWhateverShiftDoesInBetween() {
        val block = "block:two"
        val window = WindowInfo("tab", layout = LayoutNode(block = block))
        compose.setContent {
            val conn = rememberFakeConnection(UiState(status = "connected", window = window.id, windows = listOf(window)))
            VeloTheme { PaneCopyMode(conn, block, "Pane 1") {} }
        }
        // The press is a plain `/`; Shift goes down before the release, so the release alone no longer reads as `/`.
        compose.onNodeWithContentDescription("Copy selection").performKeyInput {
            keyDown(Key.Slash)
            keyDown(Key.ShiftLeft)
            keyUp(Key.Slash)
        }
        settle()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit copy mode").assertDoesNotExist()
    }
}
