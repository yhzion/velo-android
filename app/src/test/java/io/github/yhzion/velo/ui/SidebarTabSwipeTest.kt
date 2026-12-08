package io.github.yhzion.velo.ui

import android.app.Application
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import kotlin.math.abs

/**
 * A tab row's swipe in the workspace's sidebar (#662): a half swipe shows Rename and Close, a full one closes the tab
 * through the menu's Close Tab path (its question, then the Undo Close notice), the shown tab keeps its X, and a screen
 * reader has Rename and Close as actions of the row. On the unfolded screen in landscape, where the sidebar sits beside the
 * panes and their notices show; on a phone ([Phone]), where it covers them and holds the notices itself. Where a drag
 * leaves the row is the core's rule (`native/src/sidebar/TabSwipe.zig`); here [FakeTabSwipeRules] answers, and the test
 * checks what the row does with it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1088dp-h821dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SidebarTabSwipeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val apps = mutableListOf<AppController>()

    // A row closes past half its width and shows its buttons past the reveal point: the test's numbers, not the core's.
    private val swipeRules = FakeTabSwipeRules { shown, _, to, reveal, width ->
        TabSwipeStep(when {
            to <= -width / 2 -> TabSwipe.Close
            to <= -reveal -> TabSwipe.Buttons
            to >= reveal -> TabSwipe.Hidden
            shown -> TabSwipe.Buttons
            else -> TabSwipe.Hidden
        }, null)
    }

    // The shown tab "work", a shell tab "logs" with its own label, and "editor" running vim.
    private val state = UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("session:s", "build", listOf(
            TabInfo("window:w1", block = "a", title = "work", program = "zsh", cwd = "~"),
            TabInfo("window:w2", "logs", block = "b", title = "logs", program = "zsh", cwd = "~"),
            TabInfo("window:w3", block = "c", title = "editor", program = "vim", cwd = "~"),
        ))), session = "session:s",
        windows = listOf(
            WindowInfo("window:w1", layout = LayoutNode(block = "a")),
            WindowInfo("window:w2", "logs", layout = LayoutNode(block = "b")),
            WindowInfo("window:w3", layout = LayoutNode(block = "c")),
        ), window = "window:w1", focused = "a", blocks = mapOf(
            "a" to BlockInfo(title = "work", program = "zsh", cwd = "~"),
            "b" to BlockInfo(title = "logs", program = "zsh", cwd = "~"),
            "c" to BlockInfo(title = "editor", program = "vim", cwd = "~"),
        ))

    @After fun destroy() {
        apps.forEach { it.destroy() }
        ShadowVeloCore.receipt = { 0 }
        ShadowVeloCore.commands.clear()
    }

    /** The view the workspace is drawn in, which records the haptics it plays. */
    private lateinit var view: View

    /** The workspace of a remote with [state], its sidebar open. */
    private fun workspace(): HostConnection {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(),
            FakeKeySoundCore(), FakeGlobalTabRules()).also { apps += it }
        app.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(app.active)
        c.publish(state)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalSidebarFoldRules provides FakeSidebarFoldRules(), LocalTabSwipeRules provides swipeRules,
            ) { VeloTheme(UiSize.Medium) {
                Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = false, onSettings = {}, onTailscale = {})
            } }
        }
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        ShadowVeloCore.commands.clear()
        return c
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun row(tab: String) = compose.onNodeWithTag("tab-row-$tab")

    /** A swipe to the left across most of the row. */
    private fun fullSwipe(tab: String) {
        row(tab).performTouchInput { swipeLeft(startX = right - 2f, endX = left + 2f) }
        settle()
    }

    /** A swipe to the left of 80 dp from the row's end: past the reveal point, short of half the row. */
    private fun halfSwipe(tab: String) {
        row(tab).performTouchInput { swipeLeft(startX = right - 2f, endX = right - 2f - 80.dp.toPx()) }
        settle()
    }

    private fun closes(tab: String) = ShadowVeloCore.commands.filter { "\"op\":\"closeWindow\"" in it && "\"window\":\"$tab\"" in it }

    /** The server holds the close whose receipt is 42: its notice offers it back. */
    private fun held(c: HostConnection) {
        c.publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
    }

    private val closedLogs get() = compose.onNodeWithText("Closed “logs”.")

    /** The notice "Closed “logs”." in the sidebar that covers the panes. */
    private val closedLogsInTheSidebar get() = compose.onNode(hasText("Closed “logs”.") and hasAnyAncestor(hasTestTag("sidebar")))

    /** Whether that notice is a live region, which a screen reader reads out as it appears. */
    private fun closedLogsIsLive() = closedLogs.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion) != null

    @Test fun aHalfSwipeShowsRenameAndCloseAndRenameOpensTheDialogOfThatTab() {
        workspace()
        halfSwipe("window:w2")
        compose.onNodeWithTag("tab-rename-window:w2").assertIsDisplayed()
        compose.onNodeWithTag("tab-swipe-close-window:w2").assertIsDisplayed()
        // Showing the buttons closes nothing.
        assertEquals(emptyList<String>(), closes("window:w2"))

        compose.onNodeWithTag("tab-rename-window:w2").performClick()
        settle()
        compose.onNodeWithText("Rename Tab").assertIsDisplayed()
        // The dialog is that tab's: it starts from the label given to it.
        val field = hasSetTextAction() and hasAnyAncestor(isDialog())
        compose.onNode(field).assertTextContains("logs")
        compose.onNode(field).performTextReplacement("tail")
        compose.onNodeWithText("Rename").performClick()
        settle()
        assertEquals(listOf("""{"op":"renameWindow","session":"session:s","window":"window:w2","label":"tail"}"""),
            ShadowVeloCore.commands.filter { "renameWindow" in it })
    }

    @Test fun aFullSwipeOnAShellTabClosesItAndShowsTheUndoNotice() {
        val c = workspace()
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        fullSwipe("window:w2")
        assertEquals(listOf("""{"op":"closeWindow","session":"session:s","window":"window:w2"}"""), closes("window:w2"))
        compose.onNodeWithTag("tab-swipe-fill-window:w2").assertDoesNotExist()

        // The server holds what was closed: the notice offers it back.
        c.publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed “logs”.").assertIsDisplayed()
        compose.onNodeWithText(UndoCloseCommand).assertIsDisplayed()

        // The row gave the rule the reveal point of 40 dp and its own width.
        val density = compose.density.density
        val width = row("window:w2").fetchSemanticsNode().size.width
        assertTrue(swipeRules.asked.isNotEmpty())
        assertTrue(swipeRules.asked.toString(), swipeRules.asked.all { abs(it.revealPx - 40 * density) < 0.5f && abs(it.widthPx - width) < 1f })
    }

    @Test fun aFullSwipeOnATabThatAsksClosesItOnlyOnceTheQuestionIsConfirmed() {
        workspace()
        fullSwipe("window:w3")
        assertEquals("nothing closes before the answer", emptyList<String>(), closes("window:w3"))
        compose.onNodeWithText("Close editor? vim is still running.").assertIsDisplayed()

        compose.onNodeWithText("Close Tab").performClick()
        settle()
        assertEquals(listOf("""{"op":"closeWindow","session":"session:s","window":"window:w3"}"""), closes("window:w3"))
    }

    @Test fun whileTheFingerIsPastTheFullPointCloseFillsTheSwipedAreaAndGoingBackCancels() {
        workspace()
        row("window:w2").performTouchInput {
            down(centerRight - Offset(2f, 0f))
            moveBy(Offset(-(width * 0.8f), 0f))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tab-swipe-fill-window:w2").assertIsDisplayed()
        row("window:w2").performTouchInput {
            moveBy(Offset(width * 0.75f, 0f))
            up()
        }
        settle()
        compose.onNodeWithTag("tab-swipe-fill-window:w2").assertDoesNotExist()
        assertEquals("moving back before letting go closes nothing", emptyList<String>(), closes("window:w2"))
    }

    @Test fun theShownTabKeepsItsXAndASwipeNeitherClosesItNorShowsButtons() {
        workspace()
        compose.onNodeWithTag("tab-close-window:w1").assertIsDisplayed()
        fullSwipe("window:w1")
        assertEquals(emptyList<String>(), closes("window:w1"))
        compose.onNodeWithTag("tab-close-window:w1").assertIsDisplayed()
        compose.onNodeWithTag("tab-rename-window:w1").assertDoesNotExist()
        compose.onNodeWithTag("tab-swipe-fill-window:w1").assertDoesNotExist()
    }

    @Test fun aScreenReaderHasRenameAndCloseAsActionsOfTheRow() {
        workspace()
        fun actions(tab: String) = row(tab).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Rename", "Close"), actions("window:w2").map { it.label })
        // The shown tab's X is its Close: the row offers Rename alone, so Close is not there twice.
        assertEquals(listOf("Rename"), actions("window:w1").map { it.label })
        compose.onNodeWithTag("tab-close-window:w1").assertIsDisplayed()
        // No swipe: the actions alone close the tab and open its dialog.
        compose.runOnIdle { actions("window:w2").first { it.label == "Close" }.action() }
        settle()
        assertEquals(listOf("""{"op":"closeWindow","session":"session:s","window":"window:w2"}"""), closes("window:w2"))
        compose.runOnIdle { actions("window:w2").first { it.label == "Rename" }.action() }
        settle()
        compose.onNodeWithText("Rename Tab").assertIsDisplayed()
    }

    @Test fun theRowPlaysTheFeelTheRuleAnswersForACrossing() {
        // The rule feels the reveal point crossed on the way out, and nothing else.
        swipeRules.answer = { _, from, to, reveal, _ ->
            TabSwipeStep(if (to <= -reveal) TabSwipe.Buttons else TabSwipe.Hidden, if (from > -reveal && to <= -reveal) Feel.ThresholdOn else null)
        }
        workspace()
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", -1)
        halfSwipe("window:w2")
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, shadowOf(view).lastHapticFeedbackPerformed())
    }

    @Test fun aRightSwipeHidesTheButtonsAHalfSwipeShowed() {
        workspace()
        halfSwipe("window:w2")
        compose.onNodeWithTag("tab-rename-window:w2").assertIsDisplayed()
        row("window:w2").performTouchInput { swipeRight(startX = left + 2f, endX = left + 2f + 80.dp.toPx()) }
        settle()
        compose.onNodeWithTag("tab-rename-window:w2").assertDoesNotExist()
        compose.onNodeWithTag("tab-swipe-close-window:w2").assertDoesNotExist()
        assertEquals(emptyList<String>(), closes("window:w2"))
    }

    @Test @Config(qualifiers = Phone)
    fun onAPhoneAFullSwipeLeavesTheSidebarOpenAndShowsTheUndoNoticeInIt() {
        val c = workspace()
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        fullSwipe("window:w2")
        assertEquals(listOf("""{"op":"closeWindow","session":"session:s","window":"window:w2"}"""), closes("window:w2"))
        held(c)
        // At once, in the sidebar that still covers the panes.
        closedLogsInTheSidebar.assertIsDisplayed()
        compose.onNodeWithText(UndoCloseCommand).performClick()
        settle()
        assertEquals(listOf("""{"op":"undoClose","request":42}"""), ShadowVeloCore.commands.filter { "\"op\":\"undoClose\"" in it })
        closedLogs.assertDoesNotExist()
        compose.onNodeWithTag("sidebar").assertIsDisplayed()
    }

    @Test @Config(qualifiers = Phone)
    fun onAPhoneTheMenusCloseTabShowsTheUndoNoticeInTheSidebar() {
        val c = workspace()
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        row("window:w2").performTouchInput { longClick() }
        settle()
        compose.onNodeWithText("Close Tab").performClick()
        settle()
        assertEquals(listOf("""{"op":"closeWindow","session":"session:s","window":"window:w2"}"""), closes("window:w2"))
        held(c)
        closedLogsInTheSidebar.assertIsDisplayed()
    }

    @Test @Config(qualifiers = Phone)
    fun theNoticeThatMovesFromTheSidebarToThePanesIsReadOnceAndStaysWhileTheCloseIsHeld() {
        val c = workspace()
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        fullSwipe("window:w2")
        held(c)
        closedLogsInTheSidebar.assertIsDisplayed()
        assertTrue("read out where it first shows", closedLogsIsLive())
        // 4.5 s go by in the sidebar (the half second of the settle after the state included).
        compose.mainClock.advanceTimeBy(4_000)
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        // The sidebar closed: the notice is in the pane column now, and not read again there.
        compose.onNodeWithTag("sidebar").assertDoesNotExist()
        closedLogs.assertIsDisplayed()
        assertTrue("read again where it only moved", !closedLogsIsLive())
        // The notice has no time of its own (#793): 7 s after it showed, past the six seconds it once kept, the close
        // is still held, so it is still there.
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        closedLogs.assertIsDisplayed()
        // It goes when the state says the server keeps the close no longer.
        c.publish(state.copy(undoCloseAvailable = false, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        closedLogs.assertDoesNotExist()
    }

    @Test fun theCoresCodeCarriesThePlaceAndTheFeel() {
        assertEquals(TabSwipeStep(TabSwipe.Hidden, null), tabSwipeStep(0))
        assertEquals(TabSwipeStep(TabSwipe.Buttons, Feel.ThresholdOn), tabSwipeStep(1 + 4 * 1))
        assertEquals(TabSwipeStep(TabSwipe.Close, Feel.ThresholdOn), tabSwipeStep(2 + 4 * 1))
        assertEquals(TabSwipeStep(TabSwipe.Buttons, Feel.ThresholdOff), tabSwipeStep(1 + 4 * 2))
        assertEquals(TabSwipeStep(TabSwipe.Hidden, Feel.ThresholdOff), tabSwipeStep(0 + 4 * 2))
    }
}

/** A phone in portrait, where the open sidebar covers the panes and holds their notices. */
private const val Phone = "w393dp-h894dp-420dpi"
