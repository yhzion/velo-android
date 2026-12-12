package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pins the pane search bar's count-slot state machine, spinner-after-150 ms rule, navigation
 * enablement, accessibility live regions, key handling, narrow-pane side inset drop, and the
 * `searchColors` setting push (#911). Drives [PaneSearchBarContent] with synthetic [PaneSearchState]
 * answers rather than faking native find.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage],
    qualifiers = "w411dp-h914dp-420dpi")
class PaneSearchBarTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun countSlotStateMachinePinsBlankSpinnerDelayNoFlickerAndNavigationEnablement() {
        var s = PaneSearchState()
        assertEquals(SearchCountSlot.Blank, s.countSlot)
        assertFalse(s.canNavigate)

        // Typing a query and starting a fast search keeps the slot blank until 150 ms passes.
        s = s.onQueryChanged("err").onSearchStarted()
        assertEquals(SearchCountSlot.Blank, s.countSlot)
        assertFalse(s.canNavigate)

        // Still running at 150 ms: spinner appears.
        s = s.onSpinnerDue()
        assertEquals(SearchCountSlot.Spinner, s.countSlot)
        assertFalse(s.canNavigate)

        // Terminal result with hits: swaps to "n of m" and enables prev/next.
        val foundMany = decodeFindResult((17L shl 32) or 3L)
        s = s.onNativeResult(foundMany)
        assertEquals(SearchCountSlot.Text("3 of 17", "3 of 17", CountTone.Primary), s.countSlot)
        assertTrue(s.canNavigate)

        // A single hit still enables prev/next ("at least one hit").
        s = s.onNativeResult(decodeFindResult((1L shl 32) or 1L))
        assertEquals(SearchCountSlot.Text("1 of 1", "1 of 1", CountTone.Primary), s.countSlot)
        assertTrue(s.canNavigate)

        // Refining the query and receiving pending ticks keeps the last terminal text (no flicker).
        s = s.onQueryChanged("erro").onSearchStarted()
        assertEquals(SearchCountSlot.Text("1 of 1", "1 of 1", CountTone.Primary), s.countSlot)
        s = s.onNativeResult(decodeFindResult((1L shl 62) or (2L shl 32) or 1L))
        assertEquals(SearchCountSlot.Text("1 of 1", "1 of 1", CountTone.Primary), s.countSlot)

        // Once 150 ms elapses while still running, spinner replaces the old terminal text.
        s = s.onSpinnerDue()
        assertEquals(SearchCountSlot.Spinner, s.countSlot)

        // Terminal zero matches: "No matches" and prev/next disabled.
        s = s.onNativeResult(decodeFindResult(0L))
        assertEquals(SearchCountSlot.Text("No matches", "No matches", CountTone.Secondary), s.countSlot)
        assertFalse(s.canNavigate)

        // Spinner due after completion does nothing.
        s = s.onSpinnerDue()
        assertEquals(SearchCountSlot.Text("No matches", "No matches", CountTone.Secondary), s.countSlot)

        // Failure (-1): "Unavailable" with spoken "Search unavailable" and prev/next disabled.
        s = s.onNativeResult(decodeFindResult(-1L))
        assertEquals(SearchCountSlot.Text("Unavailable", "Search unavailable", CountTone.Danger), s.countSlot)
        assertFalse(s.canNavigate)

        // Clearing the query resets to blank and disables navigation.
        s = s.onQueryChanged("")
        assertEquals(SearchCountSlot.Blank, s.countSlot)
        assertFalse(s.canNavigate)
    }

    @Test fun searchColorsSettingMatchesDarkTokensAndIsPushedOnConnect() {
        val payload = searchColorsSetting(VeloPalettes.dark.search)
        assertEquals("#8A6D1F", payload["highlight"]?.jsonPrimitive?.content)
        assertEquals("#F5F8FE", payload["onHighlight"]?.jsonPrimitive?.content)
        assertEquals("#FFC24B", payload["active"]?.jsonPrimitive?.content)
        assertEquals("#0F1015", payload["onActive"]?.jsonPrimitive?.content)

        ShadowVeloCore.commands.clear()
        val window = WindowInfo("tab", layout = LayoutNode(block = "b1"))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        try {
            val pushed = ShadowVeloCore.commands.filter { "\"$SEARCH_COLORS_SETTING\"" in it }
            assertEquals(1, pushed.size)
            assertTrue(pushed.single().contains("#8A6D1F"))
            assertTrue(pushed.single().contains("#F5F8FE"))
            assertTrue(pushed.single().contains("#FFC24B"))
            assertTrue(pushed.single().contains("#0F1015"))
        } finally {
            conn.destroy()
        }
    }

    @Test fun composedBarRendersCountStatesLiveRegionAndNavEnablement() {
        var query by mutableStateOf("")
        var state by mutableStateOf(PaneSearchState())
        val isPoliteLive = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val hasNoLiveRegion = SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)

        compose.setContent {
            VeloTheme {
                PaneSearchBarContent(
                    query = query,
                    state = state,
                    label = "zsh",
                    onQueryChange = { query = it },
                    onPrev = {},
                    onNext = {},
                    onClose = {},
                )
            }
        }

        // Empty state: placeholder names the pane, prev/next disabled, no count or spinner.
        compose.onNodeWithContentDescription("Find in zsh").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous match").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Searching").assertDoesNotExist()
        compose.onNodeWithText("No matches").assertDoesNotExist()

        // Spinner state: "Searching" is present and NOT a live region.
        query = "err"
        state = PaneSearchState(query = "err", running = true, showSpinner = true)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Searching").assertIsDisplayed().assert(hasNoLiveRegion)
        compose.onNodeWithContentDescription("Previous match").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsNotEnabled()

        // Done with hits: polite live region and prev/next enabled.
        state = PaneSearchState(query = "err", lastTerminal = SearchTerminalState.Matches(3, 17))
        compose.waitForIdle()
        compose.onNodeWithText("3 of 17").assertIsDisplayed().assert(isPoliteLive)
        compose.onNodeWithContentDescription("Previous match").assertIsEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsEnabled()

        // Done with one hit: prev/next still enabled.
        state = PaneSearchState(query = "err", lastTerminal = SearchTerminalState.Matches(1, 1))
        compose.waitForIdle()
        compose.onNodeWithText("1 of 1").assertIsDisplayed().assert(isPoliteLive)
        compose.onNodeWithContentDescription("Previous match").assertIsEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsEnabled()

        // Done, none: polite live region and prev/next disabled.
        state = PaneSearchState(query = "err", lastTerminal = SearchTerminalState.NoMatches)
        compose.waitForIdle()
        compose.onNodeWithText("No matches").assertIsDisplayed().assert(isPoliteLive)
        compose.onNodeWithContentDescription("Previous match").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsNotEnabled()

        // Unavailable: visible "Unavailable", spoken "Search unavailable", polite live region, nav disabled.
        state = PaneSearchState(query = "err", lastTerminal = SearchTerminalState.Unavailable)
        compose.waitForIdle()
        compose.onNodeWithText("Unavailable").assertIsDisplayed().assert(isPoliteLive)
        compose.onNodeWithContentDescription("Search unavailable").assertIsDisplayed().assert(isPoliteLive)
        compose.onNodeWithContentDescription("Previous match").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsNotEnabled()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun keysDriveNextPreviousImeSearchAndEscapeClose() {
        var prevs = 0
        var nexts = 0
        var closes = 0
        val state = PaneSearchState(query = "hit", lastTerminal = SearchTerminalState.Matches(1, 3))
        compose.setContent {
            VeloTheme {
                PaneSearchBarContent(
                    query = "hit",
                    state = state,
                    label = "zsh",
                    onQueryChange = {},
                    onPrev = { prevs += 1 },
                    onNext = { nexts += 1 },
                    onClose = { closes += 1 },
                )
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1, nexts) }
        field.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        compose.runOnIdle { assertEquals(1, prevs) }
        field.performImeAction()
        compose.runOnIdle { assertEquals(2, nexts) }
        field.performKeyInput { pressKey(Key.Escape) }
        compose.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun narrowPaneDropsSideInsetWhileWidePaneKeepsEightDpInset() {
        var paneWidth by mutableStateOf(320.dp)
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(paneWidth)) {
                    PaneSearchBarContent(
                        query = "",
                        state = PaneSearchState(),
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                    )
                }
            }
        }
        val wideWidth = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot().width
        assertEquals(304f, wideWidth.value, 1f)

        paneWidth = 240.dp
        compose.waitForIdle()
        val narrowWidth = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot().width
        assertEquals(240f, narrowWidth.value, 1f)
    }

    @Test fun paneSearchHostRetainsQueryAcrossCloseAndPaneSwitch() {
        val host = PaneSearchHost()
        host.targetBlock = "block:one"
        host.query = "needle"
        host.targetBlock = null
        assertEquals("needle", host.query)
        host.targetBlock = "block:two"
        assertEquals("needle", host.query)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun workspaceSearchFloatsOverSearchedPaneWithoutShrinkingItAndKeepsQueryOnReopen() {
        // Two panes side by side, second focused: search must sit inside pane-2 without shrinking
        // its height, and reopening search in the same connection must keep the typed query.
        val state = UiState(
            status = "connected",
            server = "velo",
            session = "s",
            window = "w1",
            focused = "b",
            windows = listOf(
                WindowInfo(
                    "w1",
                    layout = LayoutNode(
                        dir = "row",
                        ratio = 0.5f,
                        first = LayoutNode(block = "a"),
                        second = LayoutNode(block = "b"),
                    ),
                ),
            ),
        )
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), state)
        val app = AppController(
            ApplicationProvider.getApplicationContext(),
            FakeRailRules(onLeft = false),
            FakeRailTapJudges()::make,
            FakeRailShake(),
            FakeKeySoundCore(),
            FakeGlobalTabRules(),
        )
        try {
            compose.setContent {
                val view = LocalView.current
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalPaneMoveRules provides FakePaneMoveRules(),
                    LocalReorderRules provides FakeReorderRules(),
                    LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                ) {
                    VeloTheme(UiSize.Medium) {
                        Box(Modifier.semantics { testTagsAsResourceId = true }) {
                            Workspace(
                                app, conn, remember { TerminalInputView(view.context) }, FoldInfo(), null,
                                remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {},
                            )
                        }
                    }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(400)
                compose.waitForIdle()
            }
            settle()
            val paneBefore = compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot()

            // Open Find from the focused pane's menu (targets focused pane "b").
            compose.onNodeWithTag("rail-pane-menu").performClick()
            settle()
            compose.onNodeWithText("Find in Pane…").performScrollTo().performClick()
            settle()

            val barBounds = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot()
            val paneDuring = compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot()
            // Pane height does not change when search opens; bar stays within pane-2's width.
            assertEquals(paneBefore.height.value, paneDuring.height.value, 1f)
            assertTrue("bar left ${barBounds.left} must lie inside pane-2 left ${paneDuring.left}", barBounds.left >= paneDuring.left - 0.5.dp)
            assertTrue("bar right ${barBounds.right} must lie inside pane-2 right ${paneDuring.right}", barBounds.right <= paneDuring.right + 0.5.dp)

            // Type a query, close with Escape, then reopen Find — query survives.
            val searchField = compose.onNode(hasSetTextAction() and hasContentDescription("Find in Pane 2"))
            searchField.performTextInput("needle")
            settle()
            searchField.performKeyInput { pressKey(Key.Escape) }
            settle()
            compose.onNodeWithTag("pane-search-bar").assertDoesNotExist()

            compose.onNodeWithTag("rail-pane-menu").performClick()
            settle()
            compose.onNodeWithText("Find in Pane…").performScrollTo().performClick()
            settle()
            compose.onNodeWithText("needle").assertIsDisplayed()
        } finally {
            conn.destroy()
            app.destroy()
        }
    }
}
