package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.text.TextLayoutResult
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * enablement, accessibility live regions, key handling, narrow-pane side inset drop, the
 * `searchColors` setting push (#911), and the option row's switches, instant rerun, collapsed
 * indicator and invalid-pattern state (#928). Drives [PaneSearchBarContent] with synthetic
 * [PaneSearchState] answers rather than faking native find.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage],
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

    @Test fun paneSearchOverlayRetainsQueryAcrossPaneSwitchAndCloseReopen() {
        val host = PaneSearchHost()
        val state = UiState(
            status = "connected",
            server = "velo",
            session = "s",
            window = "w1",
            focused = "a",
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
        try {
            compose.setContent {
                VeloTheme {
                    Box {
                        PaneSearchOverlay(host, conn, "a", "Pane A")
                        PaneSearchOverlay(host, conn, "b", "Pane B")
                    }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(300)
                compose.waitForIdle()
            }
            // Open on Pane A and type a query.
            host.targetBlock = "a"
            settle()
            compose.onNode(hasSetTextAction() and hasContentDescription("Find in Pane A")).performTextInput("retained")
            settle()

            // Close search, then open on Pane B: the composed field carries the retained query.
            host.targetBlock = null
            settle()
            compose.onNodeWithTag("pane-search-bar").assertDoesNotExist()

            host.targetBlock = "b"
            settle()
            compose.onNode(hasSetTextAction() and hasContentDescription("Find in Pane B")).assertIsDisplayed()
            compose.onNodeWithText("retained").assertIsDisplayed()
        } finally {
            conn.destroy()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun searchLoopRefreshesAfterIdleIntervalWhileKeepingTerminalTextStable() = runTest {
        val gate = SearchFindGate(StandardTestDispatcher(testScheduler))
        val epoch = gate.advance("b1")
        var state = PaneSearchState(query = "err")
        val calls = mutableListOf<String>()
        // 1st call: 1 of 1 (terminal); 2nd call (idle refresh): pending; 3rd call: 2 of 2 (terminal).
        val answers = ArrayDeque(
            listOf(
                (1L shl 32) or 1L,
                (1L shl 62) or (1L shl 32) or 1L,
                (2L shl 32) or 2L,
            ),
        )
        val job = launch {
            runPaneSearchLoop(
                block = "b1",
                query = "err",
                options = 0,
                debounce = false,
                gate = gate,
                epoch = epoch,
                currentInsetPx = { 48 },
                onState = { transform -> state = transform(state) },
                invokeFind = { needle, dir, inset, _ ->
                    calls += "$needle:$dir:$inset"
                    if (answers.isNotEmpty()) answers.removeFirst() else (2L shl 32) or 2L
                },
            )
        }
        try {
            runCurrent()
            assertEquals(1, calls.size)
            assertEquals(SearchCountSlot.Text("1 of 1", "1 of 1", CountTone.Primary), state.countSlot)

            // Before 250 ms idle passes, no extra call fires and "1 of 1" stays shown.
            advanceTimeBy(SEARCH_IDLE_REFRESH_MS - 1)
            runCurrent()
            assertEquals(1, calls.size)
            assertEquals(SearchCountSlot.Text("1 of 1", "1 of 1", CountTone.Primary), state.countSlot)

            // At 250 ms idle, refresh fires with direction=0; pending result keeps "1 of 1" stable
            // (no flicker while < 150 ms spinner delay).
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, calls.size)
            assertEquals("err:0:48", calls[1])
            assertEquals(SearchCountSlot.Text("1 of 1", "1 of 1", CountTone.Primary), state.countSlot)

            // Next 120 ms pending tick lands with terminal "2 of 2" before the 150 ms spinner delay.
            advanceTimeBy(SEARCH_TICK_DELAY_MS)
            runCurrent()
            assertEquals(3, calls.size)
            assertEquals(SearchCountSlot.Text("2 of 2", "2 of 2", CountTone.Primary), state.countSlot)
        } finally {
            job.cancel()
        }
    }

    @Test fun findAfterDestroyReturnsUnavailableAndInFlightFindBlocksCoreDestroy() {
        ShadowVeloCore.finds.clear()
        ShadowVeloCore.destroyedCores.clear()
        val window = WindowInfo("tab", layout = LayoutNode(block = "b1"))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        ShadowVeloCore.onPaneFind = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        try {
            var inFlightResult = -99L
            val worker = Thread { inFlightResult = conn.find("b1", "inflight", 0, 0) }
            worker.start()
            assertTrue("paneFind did not start", entered.await(2, TimeUnit.SECONDS))

            // Destroying while paneFind holds coreLock must NOT reach VeloCore.destroy yet.
            conn.destroy()
            Thread.sleep(50)
            assertTrue("VeloCore.destroy ran while paneFind was still in flight", ShadowVeloCore.destroyedCores.isEmpty())

            release.countDown()
            worker.join(2000)
            assertEquals(0L, inFlightResult)

            // Once paneFind returned, destroyCore finishes.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (ShadowVeloCore.destroyedCores.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            assertFalse("VeloCore.destroy never ran after paneFind finished", ShadowVeloCore.destroyedCores.isEmpty())

            // A find called after destroy returns -1 without touching VeloCore.paneFind.
            val countBefore = ShadowVeloCore.finds.size
            assertEquals(-1L, conn.find("b1", "after-destroy", 0, 0))
            assertEquals(countBefore, ShadowVeloCore.finds.size)
        } finally {
            ShadowVeloCore.onPaneFind = null
            release.countDown()
            conn.destroy()
        }
    }

    @Test fun cancelledQueryFindNeverLandsAfterClear() = runBlocking {
        // Case 1: query find already in flight when clear arrives — clear waits on mutex and lands last.
        val gate = SearchFindGate(Dispatchers.Default)
        val calls = CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val queryEpoch = gate.advance("b1")
        val queryJob = launch(Dispatchers.Default) {
            gate.runIfCurrent("b1", queryEpoch) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                calls += "find:err"
                (1L shl 32) or 1L
            }
        }
        assertTrue("query find did not enter gate", entered.await(2, TimeUnit.SECONDS))
        queryJob.cancel()
        val clearEpoch = gate.advance("b1")
        val clearJob = launch(Dispatchers.Default) {
            gate.runClear("b1", clearEpoch) {
                calls += "clear:"
                0L
            }
        }
        Thread.sleep(30)
        release.countDown()
        queryJob.join()
        clearJob.join()
        assertEquals(listOf("find:err", "clear:"), calls.toList())

        // Case 2: clear runs first and a late query coroutine arrives with an old epoch — skipped completely.
        calls.clear()
        val staleEpoch = gate.advance("b1")
        val clearEpoch2 = gate.advance("b1")
        gate.runClear("b1", clearEpoch2) {
            calls += "clear:"
            0L
        }
        val lateResult = gate.runIfCurrent("b1", staleEpoch) {
            calls += "find:late"
            (1L shl 32) or 1L
        }
        assertEquals(null, lateResult)
        assertEquals(listOf("clear:"), calls.toList())
    }

    @Test fun findAfterDestroyReturnsImmediatelyWhileDestroyCoreHoldsLock() {
        ShadowVeloCore.finds.clear()
        ShadowVeloCore.destroyedCores.clear()
        val window = WindowInfo("tab", layout = LayoutNode(block = "b1"))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        val destroyEntered = CountDownLatch(1)
        val destroyRelease = CountDownLatch(1)
        ShadowVeloCore.onDestroy = {
            destroyEntered.countDown()
            destroyRelease.await(5, TimeUnit.SECONDS)
        }
        try {
            conn.destroy()
            assertTrue("destroyCore did not enter VeloCore.destroy", destroyEntered.await(2, TimeUnit.SECONDS))

            // While `destroyCore` holds `coreLock`, a main-thread clear `find` must return -1
            // immediately via the early `destroyed` check rather than blocking until destroy finishes.
            val callDone = CountDownLatch(1)
            var result = -99L
            val caller = Thread {
                result = conn.find("b1", "", 0, 0)
                callDone.countDown()
            }
            caller.start()
            assertTrue("find after destroy blocked on coreLock held by destroyCore", callDone.await(500, TimeUnit.MILLISECONDS))
            assertEquals(-1L, result)
            assertTrue("post-destroy find must not reach VeloCore.paneFind", ShadowVeloCore.finds.isEmpty())
        } finally {
            ShadowVeloCore.onDestroy = null
            destroyRelease.countDown()
            conn.destroy()
        }
    }

    @Test fun remountingPaneSearchOverlayForSameTargetKeepsNativeSearchWhileClosingClearsIt() {
        ShadowVeloCore.finds.clear()
        val host = PaneSearchHost().apply {
            targetBlock = "a"
            query = "needle"
        }
        val window = WindowInfo("w1", layout = LayoutNode(block = "a"))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        var remountKey by mutableStateOf(1)
        try {
            compose.setContent {
                VeloTheme {
                    Box {
                        key(remountKey) {
                            PaneSearchOverlay(host, conn, "a", "Pane A")
                        }
                    }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(300)
                compose.waitForIdle()
            }
            settle()
            ShadowVeloCore.finds.clear()

            // Remounting the overlay while `host.targetBlock` is still "a" (e.g. zoom toggle or
            // docked<->floating) must NOT clear the native search.
            remountKey = 2
            settle()
            assertFalse("remounting the same target must not send a clear", ShadowVeloCore.finds.any { it.startsWith("a::") })

            // Actually closing search (`targetBlock = null`) MUST send the clear.
            host.targetBlock = null
            settle()
            waitUntil("closing search must send a clear") { ShadowVeloCore.finds.any { it == "a::0:0:0" } }
        } finally {
            conn.destroy()
        }
    }

    @Test fun replacingConnectionOrLeavingOwnerClearsOldNativeSearch() {
        ShadowVeloCore.finds.clear()
        val windowA = WindowInfo("wA", layout = LayoutNode(block = "a"))
        val windowB = WindowInfo("wB", layout = LayoutNode(block = "b"))
        val connA = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", server = "a", window = windowA.id, windows = listOf(windowA)))
        val connB = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", server = "b", window = windowB.id, windows = listOf(windowB)))
        var activeConn by mutableStateOf(connA)
        var target by mutableStateOf("a")
        var showOwner by mutableStateOf(true)
        try {
            compose.setContent {
                VeloTheme {
                    Box {
                        if (showOwner) {
                            val host = rememberPaneSearchHost(activeConn)
                            val curTarget = target
                            SideEffect {
                                host.targetBlock = curTarget
                                host.query = "err"
                            }
                            key(activeConn) {
                                PaneSearchOverlay(host, activeConn, curTarget, "Pane")
                            }
                        }
                    }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(300)
                compose.waitForIdle()
            }
            settle()
            ShadowVeloCore.finds.clear()

            // Switching to connB replaces `PaneSearchHost` while connA stays alive: connA's native
            // search on "a" must be cleared instead of leaking background syncs.
            activeConn = connB
            target = "b"
            settle()
            assertTrue("replacing connection must clear the old target", ShadowVeloCore.finds.any { it == "a::0:0:0" })

            // Leaving the owner composition (e.g. Workspace -> Pairing/Tailscale screen) while
            // connB stays alive must clear connB's native search on "b".
            ShadowVeloCore.finds.clear()
            showOwner = false
            settle()
            assertTrue("leaving owner composition must clear active target", ShadowVeloCore.finds.any { it == "b::0:0:0" })
        } finally {
            connA.destroy()
            connB.destroy()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun hostedCopyModeSearchOpensOverlayBarSharesQueryAndReturnsToCopyModeOnEscape() {
        ShadowVeloCore.events.clear()
        val block = "block:two"
        val window = WindowInfo("tab", layout = LayoutNode(block = block))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        val host = PaneSearchHost()
        try {
            compose.setContent {
                var copySearching by remember { mutableStateOf(false) }
                val target = if (copySearching) block else null
                SideEffect {
                    host.targetBlock = target
                    host.onClose = { copySearching = false }
                }
                VeloTheme {
                    Box {
                        PaneCopyMode(
                            conn, block, "Pane 1",
                            searching = copySearching,
                            onSearchingChange = { copySearching = it },
                        ) {}
                        PaneSearchOverlay(host, conn, block, "Pane 1")
                    }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(300)
                compose.waitForIdle()
            }
            settle()
            compose.onNodeWithText("Pane 1 · Copy mode", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("pane-search-bar").assertDoesNotExist()

            // Pressing `/` opens the hosted overlay bar and hides the bottom copy-mode bar without exiting copy mode.
            compose.onNodeWithContentDescription("Copy selection").performKeyInput { pressKey(Key.Slash) }
            settle()
            compose.onNodeWithContentDescription("Exit copy mode").assertDoesNotExist()
            val searchField = compose.onNode(hasSetTextAction() and hasContentDescription("Find in Pane 1"))
            searchField.assertIsDisplayed()
            searchField.performTextInput("copyneedle")
            settle()
            assertEquals("copyneedle", host.query)

            // The hosted bar toggles the host's option mask, and the next find carries it (#928):
            // copy-mode search uses the same overlay host as workspace search.
            compose.onNodeWithTag("pane-search-tune").performClick()
            settle()
            compose.onNodeWithTag("pane-search-chip-Regex").performClick()
            settle()
            assertEquals(SEARCH_OPT_REGEX, host.options)
            waitUntil("copy-mode find must carry the host's mask") {
                ShadowVeloCore.finds.any { it.startsWith("block:two:copyneedle:0:") && it.endsWith(":$SEARCH_OPT_REGEX") }
            }

            // Pressing Escape closes the overlay bar and returns to copy mode without ending copy mode.
            searchField.performKeyInput { pressKey(Key.Escape) }
            settle()
            compose.onNodeWithTag("pane-search-bar").assertDoesNotExist()
            compose.onNodeWithText("Pane 1 · Copy mode", substring = true).assertIsDisplayed()
            assertFalse(ShadowVeloCore.events.any { it.contains("copy-mode $block 111") })

            // Reopening search from copy mode carries the retained query from PaneSearchHost.
            compose.onNodeWithContentDescription("Copy selection").performKeyInput { pressKey(Key.Slash) }
            settle()
            compose.onNodeWithText("copyneedle").assertIsDisplayed()
        } finally {
            conn.destroy()
        }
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

    /** For a native find, which runs on Dispatchers.Default: neither Compose's idle nor its clock waits for it. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(what, condition())
    }

    @Test fun optionsToggleKeepsTheQueryAndFocusAndRerunsTheSearchWithItsMask() {
        ShadowVeloCore.finds.clear()
        val window = WindowInfo("tab", layout = LayoutNode(block = "b1"))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        val host = PaneSearchHost().apply { targetBlock = "b1" }
        try {
            compose.setContent {
                VeloTheme {
                    Box { PaneSearchOverlay(host, conn, "b1", "Pane B") }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(400)
                compose.waitForIdle()
            }
            settle()
            val field = compose.onNode(hasSetTextAction() and hasContentDescription("Find in Pane B"))
            field.performClick()
            field.performTextInput("err")
            settle()
            waitUntil("the typed query reached the native find") { ShadowVeloCore.finds.any { it.startsWith("b1:err:") } }

            // Opening row 2 keeps the field focused and the query intact.
            compose.onNodeWithContentDescription("Search options, 0 on, collapsed").performClick()
            settle()
            compose.onNodeWithContentDescription("Search options, 0 on, expanded").assertExists()
            field.assertIsFocused()
            compose.onNodeWithText("err").assertIsDisplayed()

            // Turning Case on re-runs the same query at once with bit 0 set.
            compose.onNodeWithTag("pane-search-chip-Case").performClick()
            settle()
            waitUntil("the Case option reached the native find") { ShadowVeloCore.finds.any { it.startsWith("b1:err:") && it.endsWith(":1") } }
            field.assertIsFocused()
            compose.onNodeWithText("err").assertIsDisplayed()
            compose.onNodeWithContentDescription("Search options, 1 on, expanded").assertExists()

            // Closing and reopening keeps both the mask and row 2's state in the host.
            host.targetBlock = null
            settle()
            compose.onNodeWithTag("pane-search-bar").assertDoesNotExist()
            host.targetBlock = "b1"
            settle()
            compose.onNodeWithContentDescription("Search options, 1 on, expanded").assertExists()
        } finally {
            conn.destroy()
        }
    }

    @Test fun anEmptyQueryClearsTheNativeSearchWithOptionsOn() {
        ShadowVeloCore.finds.clear()
        val window = WindowInfo("tab", layout = LayoutNode(block = "b1"))
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", window = window.id, windows = listOf(window)))
        val host = PaneSearchHost().apply {
            targetBlock = "b1"
            query = "err"
            options = SEARCH_OPT_ALL
        }
        try {
            compose.setContent {
                VeloTheme {
                    Box { PaneSearchOverlay(host, conn, "b1", "Pane B") }
                }
            }
            fun settle() {
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(400)
                compose.waitForIdle()
            }
            settle()
            waitUntil("the mask rode the first find") { ShadowVeloCore.finds.any { it.startsWith("b1:err:") && it.endsWith(":7") } }
            ShadowVeloCore.finds.clear()
            host.query = ""
            settle()
            waitUntil("the empty query cleared the native search") { ShadowVeloCore.finds.any { it == "b1::0:0:0" } }
        } finally {
            conn.destroy()
        }
    }

    @Test fun openingRowTwoGrowsTheBarAndReportsTheTallerBottomInset() {
        var expanded by mutableStateOf(false)
        var insetPx = 0
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(320.dp)) {
                    PaneSearchBarContent(
                        query = "err(or|no)",
                        state = PaneSearchState(query = "err(or|no)", lastTerminal = SearchTerminalState.Matches(2, 9)),
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                        onBarBottomPx = { insetPx = it },
                        options = SEARCH_OPT_CASE or SEARCH_OPT_REGEX,
                        optionsExpanded = expanded,
                        onOptionsExpandedChange = { expanded = it },
                    )
                }
            }
        }
        compose.waitForIdle()
        val collapsedHeight = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot().height
        val collapsedInset = insetPx
        assertEquals(48f, collapsedHeight.value, 1f)
        expanded = true
        compose.waitForIdle()
        val expandedHeight = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot().height
        val expandedInset = insetPx
        assertEquals(84f, expandedHeight.value, 1f)
        assertEquals(36f, (expandedHeight - collapsedHeight).value, 1f)
        val rowDelta = with(compose.density) { 36.dp.toPx() }
        assertEquals(rowDelta, (expandedInset - collapsedInset).toFloat(), 2f)
    }

    @Test fun theOptionDotShowsOnlyWhileRowTwoIsClosedAndAnOptionIsOn() {
        var expanded by mutableStateOf(false)
        var options by mutableIntStateOf(SEARCH_OPT_CASE or SEARCH_OPT_REGEX)
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(320.dp)) {
                    PaneSearchBarContent(
                        query = "err",
                        state = PaneSearchState(query = "err"),
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                        options = options,
                        onOptionsChange = { options = it },
                        optionsExpanded = expanded,
                        onOptionsExpandedChange = { expanded = it },
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("pane-search-options-dot").assertExists()
        expanded = true
        compose.waitForIdle()
        compose.onNodeWithTag("pane-search-options-dot").assertDoesNotExist()
        expanded = false
        options = 0
        compose.waitForIdle()
        compose.onNodeWithTag("pane-search-options-dot").assertDoesNotExist()
    }

    @Test fun chipsAreSwitchesWithOnOffStateAndTheTuneNameCountsThem() {
        var options by mutableIntStateOf(SEARCH_OPT_CASE or SEARCH_OPT_WORD)
        val isSwitch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(320.dp)) {
                    PaneSearchBarContent(
                        query = "err",
                        state = PaneSearchState(query = "err", lastTerminal = SearchTerminalState.Matches(2, 9)),
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                        options = options,
                        onOptionsChange = { options = it },
                        optionsExpanded = true,
                        onOptionsExpandedChange = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Case").assert(isSwitch).assertIsOn()
        compose.onNodeWithText("Regex").assert(isSwitch).assertIsOff()
        compose.onNodeWithText("Word").assert(isSwitch).assertIsOn()
        compose.onNodeWithContentDescription("Search options, 2 on, expanded").assertExists()

        compose.onNodeWithText("Regex").performClick()
        compose.runOnIdle { assertEquals(SEARCH_OPT_ALL, options) }
        compose.onNodeWithContentDescription("Search options, 3 on, expanded").assertExists()
        compose.onNodeWithText("Case").performClick()
        compose.runOnIdle { assertEquals(SEARCH_OPT_REGEX or SEARCH_OPT_WORD, options) }
        compose.onNodeWithContentDescription("Search options, 2 on, expanded").assertExists()
    }

    @Test fun anInvalidRegexIsATerminalDangerStateThatRecoversWhenThePatternIsFixed() {
        var state = PaneSearchState(query = "(err").onSearchStarted()
        state = state.onNativeResult(decodeFindResult(-2L))
        assertEquals(SearchCountSlot.Text("Invalid", "Invalid regular expression", CountTone.Danger), state.countSlot)
        assertFalse(state.canNavigate)
        assertTrue(state.invalidPattern)
        assertTrue(decodeFindResult(-1L) is NativeFindResult.Unavailable)
        assertTrue(decodeFindResult(-2L) is NativeFindResult.Invalid)

        var query by mutableStateOf("(err")
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(320.dp)) {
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
        }
        val isPoliteLive = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.waitForIdle()
        compose.onNodeWithText("Invalid").assertIsDisplayed().assert(isPoliteLive)
        compose.onNodeWithContentDescription("Invalid regular expression").assertIsDisplayed().assert(isPoliteLive)
        val field = compose.onNode(hasSetTextAction())
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Invalid regular expression"))
        // TalkBack says an `error` value again after every letter typed (#1260).
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        compose.onNodeWithContentDescription("Previous match").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Next match").assertIsNotEnabled()

        query = "err"
        state = PaneSearchState(query = "err", lastTerminal = SearchTerminalState.Matches(2, 9))
        compose.waitForIdle()
        compose.onNodeWithText("2 of 9").assertIsDisplayed()
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithContentDescription("Previous match").assertIsEnabled()
    }

    @Test fun aTwoHundredFortyDpPaneFitsThreeChipsAndRowOneControlsInsideTheBar() {
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(240.dp)) {
                    PaneSearchBarContent(
                        query = "err(or|no)",
                        state = PaneSearchState(query = "err(or|no)", lastTerminal = SearchTerminalState.Matches(2, 9)),
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                        options = SEARCH_OPT_ALL,
                        optionsExpanded = true,
                        onOptionsExpandedChange = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        val bar = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot()
        assertEquals(240f, bar.width.value, 0.5f)

        val labels = listOf("Case", "Regex", "Word")
        val chips = labels.map { label -> compose.onNodeWithTag("pane-search-chip-$label").getUnclippedBoundsInRoot() }
        for ((index, chip) in chips.withIndex()) {
            assertTrue("chip $index left ${chip.left} is outside the bar ${bar.left}", chip.left >= bar.left)
            assertTrue("chip $index right ${chip.right} is outside the bar ${bar.right}", chip.right <= bar.right)
            assertEquals("chip $index height", 30f, chip.height.value, 0.5f)
            assertEquals("chips must share one width", chips.first().width.value, chip.width.value, 0.5f)
        }
        // The bar's 4 dp padding and two 6 dp gaps split 240 dp three ways.
        assertEquals((232f - 12f) / 3f, chips.first().width.value, 0.75f)
        for (label in labels) {
            val textNode = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            textNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            // `hasVisualOverflow` is a false positive for a single-line Text in a centred Box; the
            // beating instrument is the ellipsis and the intrinsic width against the constraint.
            assertFalse(
                "$label must not be clipped at 240 dp (width ${layout.size.width}, max ${layout.layoutInput.constraints.maxWidth}, intrinsic ${layout.multiParagraph.maxIntrinsicWidth})",
                layout.isLineEllipsized(0) || layout.multiParagraph.maxIntrinsicWidth > layout.layoutInput.constraints.maxWidth,
            )
        }

        val tune = compose.onNodeWithTag("pane-search-tune").getUnclippedBoundsInRoot()
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val prev = compose.onNodeWithTag("pane-search-prev").getUnclippedBoundsInRoot()
        val next = compose.onNodeWithTag("pane-search-next").getUnclippedBoundsInRoot()
        val close = compose.onNodeWithTag("pane-search-close").getUnclippedBoundsInRoot()
        for ((name, bounds) in listOf("tune" to tune, "Previous" to prev, "Next" to next, "Close" to close)) {
            assertTrue("$name left ${bounds.left} is outside the bar ${bar.left}", bounds.left >= bar.left)
            assertTrue("$name right ${bounds.right} is outside the bar ${bar.right}", bounds.right <= bar.right)
        }
        assertEquals("the tune button draws at 36 dp", 36f, tune.width.value, 0.5f)
        assertTrue("the tune button reaches the field", tune.right <= field.left + 0.5.dp)
        assertTrue("the field reaches Previous", field.right <= prev.left + 0.5.dp)
        assertTrue("Previous reaches Next", prev.right <= next.left + 0.5.dp)
        assertTrue("Next reaches Close", next.right <= close.left + 0.5.dp)
        assertTrue("the field ${field.width} must keep room for the query and count", field.width.value >= 82f)
        val count = compose.onNodeWithText("2 of 9").getUnclippedBoundsInRoot()
        assertTrue("the count ${count.top} must sit below the field ${field.bottom}", count.top >= field.bottom - 0.5.dp)
        assertTrue("the count ${count.right} must stay inside the bar ${bar.right}", count.left >= bar.left && count.right <= bar.right)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun everyOptionCombinationRidesTheNativeFind() = runTest {
        val gate = SearchFindGate(StandardTestDispatcher(testScheduler))
        for (mask in listOf(SEARCH_OPT_CASE, SEARCH_OPT_REGEX, SEARCH_OPT_WORD, SEARCH_OPT_ALL)) {
            val epoch = gate.advance("b1")
            val calls = mutableListOf<Int>()
            val job = launch {
                runPaneSearchLoop(
                    block = "b1",
                    query = "err",
                    options = mask,
                    debounce = false,
                    gate = gate,
                    epoch = epoch,
                    currentInsetPx = { 48 },
                    onState = { _ -> },
                    invokeFind = { _, _, _, options ->
                        calls += options
                        0L
                    },
                )
            }
            runCurrent()
            assertEquals("mask $mask must ride the first find", listOf(mask), calls)
            job.cancel()
        }
    }

    @Test fun aLongStatusAtTwoHundredFortyDpMovesBelowTheQueryAndKeepsTheCaretRoom() {
        val cases = listOf(
            SearchTerminalState.Matches(3, 120) to "3 of 120",
            SearchTerminalState.NoMatches to "No matches",
            SearchTerminalState.Invalid to "Invalid",
            SearchTerminalState.Unavailable to "Unavailable",
            SearchTerminalState.Matches(1234, 56789) to "1234 of 56789",
        )
        var state by mutableStateOf(PaneSearchState(query = "err(or|no)", lastTerminal = cases.first().first))
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(240.dp)) {
                    PaneSearchBarContent(
                        query = state.query,
                        state = state,
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        // The status moves below the row on a narrow pane, so the query keeps the field's width at
        // every count. 65 dp is below the measured field width and leaves room for a caret.
        val minimumQueryDp = 65f
        for ((terminal, full) in cases) {
            state = PaneSearchState(query = "err(or|no)", lastTerminal = terminal)
            compose.waitForIdle()
            val bar = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot()
            val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
            val query = compose.onNodeWithTag("pane-search-query", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val countNode = compose.onNodeWithText(full, useUnmergedTree = true)
            val count = countNode.getUnclippedBoundsInRoot()
            // The editable paragraph is laid out unbounded (a text field scrolls); its one line and
            // width prove text and a caret exist, and the query box is the visible viewport.
            val editable = mutableListOf<TextLayoutResult>()
            compose.onNode(hasSetTextAction()).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(editable)
            val editableLayout = editable.single()
            println(
                "240 dp '$full': field ${field.width}, query ${query.width} " +
                    "(paragraph ${editableLayout.size.width}px, ${editableLayout.lineCount} line), " +
                    "count ${count.width} below=${count.top >= field.bottom}",
            )
            assertTrue("$full: the query viewport ${query.width} collapses below $minimumQueryDp dp", query.width.value >= minimumQueryDp)
            assertEquals("$full: the editable paragraph must stay one line", 1, editableLayout.lineCount)
            assertTrue("$full: the editable paragraph is empty", editableLayout.size.width > 0)
            assertTrue("$full: the query box starts outside the field", query.left >= field.left)
            assertTrue("$full: the count ${count.top} must sit below the field ${field.bottom}", count.top >= field.bottom - 0.5.dp)
            assertTrue("$full: the count ${count.right} leaves the bar ${bar.right}", count.left >= bar.left && count.right <= bar.right)
            val layouts = mutableListOf<TextLayoutResult>()
            countNode.fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            assertFalse(
                "$full: the status must not be clipped (width ${layout.size.width}, max ${layout.layoutInput.constraints.maxWidth})",
                layout.isLineEllipsized(0) || layout.multiParagraph.maxIntrinsicWidth > layout.layoutInput.constraints.maxWidth,
            )
            val spoken = when (terminal) {
                SearchTerminalState.Invalid -> "Invalid regular expression"
                SearchTerminalState.Unavailable -> "Search unavailable"
                else -> full
            }
            if (spoken != full) compose.onNodeWithContentDescription(spoken).assertExists()
        }
    }

    @Test fun aThreeHundredTwentyDpPaneKeepsTheFullStatusWording() {
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(320.dp)) {
                    PaneSearchBarContent(
                        query = "err(or|no)",
                        state = PaneSearchState(query = "err(or|no)", lastTerminal = SearchTerminalState.Matches(3, 120)),
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("3 of 120").assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val query = compose.onNodeWithTag("pane-search-query", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val count = compose.onNodeWithText("3 of 120", useUnmergedTree = true).getUnclippedBoundsInRoot()
        println("320 dp full status: field ${field.width}, query ${query.width}, count ${count.width}")
        assertTrue("320 dp query viewport ${query.width} must stay wide", query.width.value >= 80f)
        assertTrue("count left ${count.left} outside the field", count.left >= field.left && count.right <= field.right)
    }

    @Test fun aNarrowBarReservesTheStatusRowBeforeTheFirstResult() {
        var expanded by mutableStateOf(false)
        var state by mutableStateOf(PaneSearchState(query = "err(or|no)", options = SEARCH_OPT_ALL))
        var reportedInset by mutableStateOf(0)
        compose.setContent {
            VeloTheme {
                Box(Modifier.width(240.dp)) {
                    PaneSearchBarContent(
                        query = state.query,
                        state = state,
                        label = "zsh",
                        onQueryChange = {},
                        onPrev = {},
                        onNext = {},
                        onClose = {},
                        options = SEARCH_OPT_ALL,
                        onOptionsExpandedChange = {},
                        optionsExpanded = expanded,
                        onBarBottomPx = { reportedInset = it },
                    )
                }
            }
        }
        fun height(): Float = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot().height.value
        fun assertHeightHolds() {
            val blankHeight = height()
            val blankInset = reportedInset
            state = state.copy(lastTerminal = SearchTerminalState.Matches(3, 120))
            compose.waitForIdle()
            assertEquals("the reserved status row must not change the bar height", blankHeight, height(), 0.5f)
            assertEquals("the reported top inset must not change with the first result", blankInset, reportedInset)
        }
        compose.waitForIdle()
        val collapsedHeight = height()
        assertHeightHolds()
        expanded = true
        state = PaneSearchState(query = "err(or|no)", options = SEARCH_OPT_ALL)
        compose.waitForIdle()
        assertTrue("opening row 2 must make the bar taller", height() > collapsedHeight)
        assertHeightHolds()
    }

    @Test fun aRetainedNarrowQueryReportsTheMeasuredInsetBeforeItsFirstFind() {
        val conn = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected"))
        try {
            ShadowVeloCore.finds.clear()
            compose.setContent {
                VeloTheme {
                    Box(Modifier.width(240.dp)) {
                        PaneSearchBar(
                            conn = conn,
                            block = "block:narrow",
                            label = "zsh",
                            query = "err",
                            onQueryChange = {},
                            onClose = {},
                            options = SEARCH_OPT_ALL,
                            optionsExpanded = true,
                        )
                    }
                }
            }
            compose.waitForIdle()
            repeat(4) {
                compose.mainClock.advanceTimeBy(50)
                compose.waitForIdle()
            }
            val bar = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot()
            waitUntil("the retained query must run a first find") { ShadowVeloCore.finds.any { it.startsWith("block:narrow:err:") } }
            val entry = ShadowVeloCore.finds.first { it.startsWith("block:narrow:err:") }
            // The recorded shape is block:needle:direction:topInsetPx:options, and this block id
            // itself contains a colon, so the inset is the fifth field.
            val inset = entry.split(":")[4].toInt()
            val density = ApplicationProvider.getApplicationContext<Application>().resources.displayMetrics.density
            // The bar reports the outer box: the surface plus the 8 dp top inset.
            val expected = ((bar.height.value + 8f) * density).roundToInt()
            println("240 retained query: bar ${bar.height}, inset $inset px, measured $expected px (density $density)")
            assertTrue(
                "the first find inset $inset px must be the measured bar bottom $expected px",
                kotlin.math.abs(inset - expected) <= 2,
            )
        } finally {
            conn.destroy()
        }
    }

    private fun barAt(width: androidx.compose.ui.unit.Dp, fontScale: Float = 1f, options: Boolean = false, taps: MutableList<String> = mutableListOf()) {
        compose.setContent {
            val base = androidx.compose.ui.platform.LocalDensity.current
            // Android's own scaling, which is not a straight line.
            val density = remember(base) {
                val context = ApplicationProvider.getApplicationContext<Application>()
                val config = android.content.res.Configuration(context.resources.configuration).apply { this.fontScale = fontScale }
                androidx.compose.ui.unit.Density(context.createConfigurationContext(config))
            }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
                VeloTheme {
                    Box(Modifier.width(width)) {
                        PaneSearchBarContent(query = "gy", state = PaneSearchState(query = "gy", lastTerminal = SearchTerminalState.Matches(2, 9)),
                            label = "Pane 2", onQueryChange = {}, onPrev = { taps += "prev" }, onNext = { taps += "next" }, onClose = { taps += "close" },
                            optionsExpanded = options, onOptionsExpandedChange = { taps += "tune" })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private val barButtons = listOf("tune", "prev", "next", "close")

    /** Each button takes the touches of its own place, up to the next one's, and no part of another's (#1309). */
    private fun eachButtonHasItsPlace(width: androidx.compose.ui.unit.Dp, least: Float) {
        val taps = mutableListOf<String>()
        barAt(width, taps = taps)
        for (name in barButtons) {
            val b = compose.onNodeWithTag("pane-search-$name").getUnclippedBoundsInRoot()
            assertTrue("$name takes ${b.width} at $width", b.width.value >= least - 0.5f)
            val root = compose.onNodeWithTag("pane-search-bar")
            val bar = root.getUnclippedBoundsInRoot()
            for (x in listOf(b.left + 1.dp, b.right - 1.dp)) for (y in listOf(b.top + 1.dp, b.bottom - 1.dp)) {
                taps.clear()
                root.performTouchInput { click(androidx.compose.ui.geometry.Offset((x - bar.left).toPx(), (y - bar.top).toPx())) }
                compose.waitForIdle()
                assertEquals("$name at $x, $y of $width", listOf(name), taps)
            }
        }
    }

    @Test fun theButtonsTakeFortyEightDpEachInAWidePane() = eachButtonHasItsPlace(400.dp, 48f)
    @Test fun theButtonsTakeWhatTheFieldLeavesInAPaneOf344Dp() = eachButtonHasItsPlace(344.dp, 42f)
    @Test fun theButtonsKeepTheirOwnThirtySixDpInTheNarrowestPane() = eachButtonHasItsPlace(240.dp, 36f)

    @Test fun theSlotGivesTheFieldItsWidthFirst() {
        assertEquals(36.dp, searchButtonSlot(232.dp))
        assertEquals(40.dp, searchButtonSlot(312.dp))
        assertEquals(48.dp, searchButtonSlot(344.dp))
        assertEquals(48.dp, searchButtonSlot(800.dp))
    }

    /** The words of the count, the query and the chips are as tall as their lines, and lie inside the bar (#1302). */
    private fun nothingIsCut(width: androidx.compose.ui.unit.Dp, scale: Float) {
        barAt(width, scale, options = true)
        val bar = compose.onNodeWithTag("pane-search-bar").getUnclippedBoundsInRoot()
        for (words in listOf("2 of 9", "gy", "Case", "Regex", "Word")) {
            val node = compose.onNodeWithText(words, useUnmergedTree = true)
            val results = mutableListOf<TextLayoutResult>()
            compose.runOnIdle { node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results) }
            val line = with(compose.density) { results.single().multiParagraph.height.toDp() }
            val box = node.getUnclippedBoundsInRoot()
            assertTrue("$words: a line of $line in ${box.height} at $width, scale $scale", box.height.value >= line.value - 0.6f)
            val shown = node.fetchSemanticsNode().boundsInRoot.height
            assertEquals("$words is clipped at $width, scale $scale", with(compose.density) { box.height.toPx() }, shown, 1f)
            assertTrue("$words ends at ${box.bottom}, the bar at ${bar.bottom}", box.bottom <= bar.bottom)
        }
    }

    @Test fun aNarrowPaneCutsNoWordsAtFontScale1_3() = nothingIsCut(240.dp, 1.3f)
    @Test fun aNarrowPaneCutsNoWordsAtFontScale1_5() = nothingIsCut(240.dp, 1.5f)
    @Test fun aNarrowPaneCutsNoWordsAtFontScale2() = nothingIsCut(240.dp, 2f)
    @Test fun aWidePaneCutsNoWordsAtFontScale2() = nothingIsCut(400.dp, 2f)
}
