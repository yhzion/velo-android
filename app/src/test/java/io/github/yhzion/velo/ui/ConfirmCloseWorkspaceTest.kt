package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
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
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.paletteRowTag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every control of the workspace that closes something follows Confirm before closing (#1333): the sidebar's rows and
 * menus, the pane menu, the palette, the overview's cards and its session strip. At Never each sends its close at once,
 * at Always each asks first and sends nothing before the answer, and at Automatic each asks only about what is not
 * known to be an idle shell. Which closes that is has its cases in [ConfirmCloseTest].
 *
 * Then what a close without a question must not lose: the notice with Undo Close, the look at what is still there, and
 * the remote it belongs to; and that an open question is ended by its answer or by its target going, never by the setting.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ConfirmCloseWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private lateinit var conn: HostConnection
    private lateinit var input: TerminalInputView

    // A row closes past half its width and shows its buttons past the reveal point: where the core's rule leaves it.
    private val swipes = FakeTabSwipeRules { _, _, to, reveal, width ->
        TabSwipeStep(if (to <= -width / 2) TabSwipe.Close else if (to <= -reveal) TabSwipe.Buttons else TabSwipe.Hidden, null)
    }

    /** build shows [shown]: logs, two panes, and notes, one; docs, not shown, holds one tab. [program] is in front in every pane, a zsh at its prompt. */
    private fun state(program: String, shown: String = "w1") = UiState(status = "connected", server = "velo", session = "s", window = shown,
        focused = if (shown == "w1") "a" else "c",
        sessions = listOf(
            SessionInfo("s", "build", listOf(
                TabInfo("w1", label = "logs", program = program, block = "a", panes = 2, terminalBlocks = listOf("a", "b"), others = listOf(program), atPrompt = program == "zsh"),
                TabInfo("w2", label = "notes", program = program, block = "c", terminalBlocks = listOf("c"), atPrompt = program == "zsh"))),
            SessionInfo("t", "docs", listOf(TabInfo("x1", label = "draft", program = program, block = "x", terminalBlocks = listOf("x"), atPrompt = program == "zsh")))),
        windows = listOf(
            WindowInfo("w1", label = "logs", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b"))),
            WindowInfo("w2", label = "notes", layout = LayoutNode(block = "c"))),
        blocks = listOf("a", "b", "c").associateWith { BlockInfo(title = it, program = program, atPrompt = program == "zsh") })

    /** The same sessions with docs on screen: draft, its only tab. */
    private fun docs(program: String) = state(program).copy(session = "t", window = "x1", focused = "x",
        windows = listOf(WindowInfo("x1", label = "draft", layout = LayoutNode(block = "x"))),
        blocks = mapOf("x" to BlockInfo(title = "x", program = program, atPrompt = program == "zsh")))

    @Before fun forget() = ShadowVeloCore.commands.clear()

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.commandsByCore.clear()
        ShadowVeloCore.receipt = { 0 }
    }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    /** The workspace of the remote velo; [others] adds what else is saved before it shows. */
    private fun workspace(others: (AppController) -> Unit = {}) {
        val a = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        a.addRemote("velo", "https://velo.example.ts.net")
        others(a)
        conn = checkNotNull(a.active)
        conn.publish(state("zsh"))
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules(), LocalTabSwipeRules provides swipes) {
                VeloTheme(UiSize.Medium) {
                    Workspace(a, conn, remember { TerminalInputView(view.context) }.also { input = it }, FoldInfo(), null,
                        remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
    }

    /** What the core was asked to close, since this was last read. */
    private fun closes() = ShadowVeloCore.commands.filter { "\"op\":\"close" in it }.also { ShadowVeloCore.commands.clear() }

    private val question = hasAnyAncestor(isDialog()) and hasText("Close ", substring = true) and hasText("?", substring = true)
    private fun asked() = compose.onAllNodes(question).fetchSemanticsNodes().isNotEmpty()

    /**
     * Runs [close], one control's close, at each choice, in a workspace that shows [scene] with an idle shell or a vim in
     * every pane: [sent] goes to the core either at once or only once the question, whose button is [button], is answered.
     */
    private fun follows(sent: String, button: String, lastTab: LastTabClose = LastTabClose.KeepSession, scene: (program: String) -> UiState = { state(it) },
        close: () -> Unit) {
        workspace()
        compose.runOnIdle { app!!.settings.saveLastTabClose(lastTab) }
        fun once(choice: ConfirmClose, program: String, asks: Boolean) {
            val case = "$choice with $program in the panes"
            compose.runOnIdle { app!!.settings.saveConfirmClose(choice) }
            conn.publish(scene(program))
            settle()
            closes()
            close()
            settle()
            assertEquals("$case asks", asks, asked())
            if (asks) {
                assertEquals("$case sends nothing before the answer", emptyList<String>(), closes())
                answer(button)
            }
            assertEquals(case, listOf(sent), closes())
            assertEquals("$case leaves no question behind", false, asked())
        }
        once(ConfirmClose.Never, "vim", asks = false)
        once(ConfirmClose.Automatic, "zsh", asks = false)
        once(ConfirmClose.Automatic, "vim", asks = true)
        once(ConfirmClose.Always, "zsh", asks = true)
    }

    private fun shows(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun showSidebar() {
        // A close that changes what the panes show took it away.
        if (!shows("sidebar")) {
            compose.onNodeWithTag("rail-sidebar").performClick()
            settle()
        }
    }

    /** Takes [item] in the menu that a long press on the row [tag] opens. */
    private fun rowMenu(tag: String, item: String) {
        compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        compose.onNodeWithText(item).performScrollTo().performClick()
    }

    /** Takes [item] in the menu of the tab [tab]'s row in Activity. */
    private fun activityMenu(tab: String, item: String) {
        showSidebar()
        val row = "activity-row-${app!!.saved.single().id}/s/$tab"
        if (!shows(row)) {
            compose.onNodeWithTag("activity-toggle").performClick()
            settle()
        }
        rowMenu(row, item)
    }

    private fun answer(button: String) {
        compose.onNode(hasText(button) and hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()
        settle()
    }

    private fun says(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun action(tag: String, label: String) = compose.runOnIdle {
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }.action()
    }

    private fun openPalette(command: String) {
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(command)
        settle()
    }

    private fun palette(command: String) {
        openPalette(command)
        compose.onNodeWithTag(paletteRowTag(command)).performClick()
    }

    private fun paneMenu(item: String) {
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        compose.onNodeWithText(item).performScrollTo().performClick()
    }

    private fun showOverview() {
        // Open already, or closed by the close before.
        if (compose.onAllNodes(hasTestTag("strip-chip-t")).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("rail-overview").performClick()
            settle()
        }
    }

    /** Lifts the overview's card of the tab named [name] away, as its action for a screen reader does. */
    private fun liftAway(name: String) {
        showOverview()
        // The card lifted before comes back when the server takes no tab away, as the state here never does.
        compose.mainClock.advanceTimeBy(10_000)
        settle()
        card(name).run {
            compose.runOnIdle { fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Close tab" }.action() }
        }
    }

    @Test fun theCloseOfATabRowInTheSidebar() = follows("""{"op":"closeWindow","session":"s","window":"w2"}""", "Close Tab") {
        showSidebar()
        action("tab-row-w2", "Close")
    }

    @Test fun theXOfTheShownTabsRow() = follows("""{"op":"closeWindow","session":"s","window":"w1"}""", "Close Tab") {
        showSidebar()
        compose.onNodeWithTag("tab-close-w1").performClick()
    }

    @Test fun aFullSwipeOfATabRow() = follows("""{"op":"closeWindow","session":"s","window":"w2"}""", "Close Tab") {
        showSidebar()
        compose.onNodeWithTag("tab-row-w2").performScrollTo().performTouchInput { swipeLeft(startX = right - 2f, endX = left + 2f) }
    }

    @Test fun theCloseButtonThatAHalfSwipeShows() = follows("""{"op":"closeWindow","session":"s","window":"w2"}""", "Close Tab") {
        showSidebar()
        compose.onNodeWithTag("tab-row-w2").performScrollTo().performTouchInput { swipeLeft(startX = right - 2f, endX = right - 2f - 80.dp.toPx()) }
        settle()
        compose.onNodeWithTag("tab-swipe-close-w2").performClick()
    }

    @Test fun closeTabInATabRowsMenu() = follows("""{"op":"closeWindow","session":"s","window":"w2"}""", "Close Tab") {
        showSidebar()
        rowMenu("tab-row-w2", "Close Tab")
    }

    @Test fun closeOtherTabsInATabRowsMenu() = follows("""{"op":"closeOtherTabs","session":"s","window":"w2"}""", CloseOtherTabsCommand) {
        showSidebar()
        rowMenu("tab-row-w2", CloseOtherTabsCommand)
    }

    /** [state] with every tab reported idle: that lists them in Activity, and is no reason to ask. */
    private fun reportedIdle(program: String) = state(program).let { s ->
        s.copy(sessions = s.sessions.map { it.copy(tabs = it.tabs!!.map { tab -> tab.copy(reportedIdle = true) }) },
            blocks = s.blocks.mapValues { it.value.copy(reportedIdle = true) })
    }

    @Test fun closeTabInAnActivityRowsMenu() =
        follows("""{"op":"closeWindow","session":"s","window":"w2"}""", "Close Tab", scene = ::reportedIdle) { activityMenu("w2", "Close Tab") }

    @Test fun closeOtherTabsInAnActivityRowsMenu() =
        follows("""{"op":"closeOtherTabs","session":"s","window":"w2"}""", CloseOtherTabsCommand, scene = ::reportedIdle) { activityMenu("w2", CloseOtherTabsCommand) }

    @Test fun closeSessionInASessionsMenu() = follows("""{"op":"closeSession","session":"t"}""", "Close Session") {
        showSidebar()
        compose.onNodeWithTag("session-menu-docs").performScrollTo().performClick()
        settle()
        compose.onNodeWithText("Close Session").performScrollTo().performClick()
    }

    @Test fun closePaneInThePaneMenu() = follows("""{"op":"close","block":"a"}""", "Close Pane") { paneMenu("Close Pane") }

    @Test fun closeTabInThePaneMenuOfATabsOnlyPane() =
        follows("""{"op":"closeLastPane","session":"s","window":"w2","block":"c"}""", "Close Tab", scene = { state(it, "w2") }) { paneMenu("Close Tab") }

    @Test fun closeOtherPanesInThePaneMenu() =
        follows("""{"op":"closeOtherPanes","session":"s","window":"w1","block":"a"}""", CloseOtherPanesCommand) { paneMenu(CloseOtherPanesCommand) }

    @Test fun thePalettesClosePane() = follows("""{"op":"close","block":"a"}""", "Close Pane") { palette("Close Pane") }

    @Test fun thePalettesCloseTab() = follows("""{"op":"closeWindow","session":"s","window":"w1"}""", "Close Tab") { palette("Close Tab") }

    @Test fun thePalettesCloseSession() = follows("""{"op":"closeSession","session":"s"}""", "Close Session") { palette("Close Session") }

    @Test fun closeSessionInTheMenuOfAChipOfTheOverviewsStrip() = follows("""{"op":"closeSession","session":"t"}""", "Close Session") {
        showOverview()
        compose.onNodeWithTag("strip-chip-t").performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        compose.onNodeWithText("Close Session").performScrollTo().performClick()
    }

    @Test fun aCardLiftedAwayInTheOverview() = follows("""{"op":"closeWindow","session":"s","window":"w1"}""", "Close Tab") { liftAway("logs") }

    // Session on last tab closed at Close: the close of a session's only tab closes the session, and follows the setting too.

    @Test fun theOnlyTabsRowInTheSidebar() = follows("""{"op":"closeSession","session":"t"}""", "Close Session", LastTabClose.CloseSession) {
        showSidebar()
        action("tab-row-x1", "Close")
    }

    @Test fun theOnlyPaneOfASessionsOnlyTabInThePaneMenu() =
        follows("""{"op":"closeSession","session":"t"}""", "Close Session", LastTabClose.CloseSession, ::docs) { paneMenu("Close Tab") }

    @Test fun theOnlyTabsCardLiftedAway() =
        follows("""{"op":"closeSession","session":"t"}""", "Close Session", LastTabClose.CloseSession, ::docs) { liftAway("draft") }

    /** At Automatic [close] asks [words] about a tab with an idle shell that this connection has marked unread. */
    private fun asksOfTheUnread(words: String, close: () -> Unit) {
        workspace()
        compose.runOnIdle { for (tab in listOf("w1", "w2")) conn.activityReadState.manual.mark(UnreadTarget("s", tab)) }
        closes()
        close()
        settle()
        assertEquals(true, says(words))
        assertEquals(emptyList<String>(), closes())
    }

    @Test fun aTabRowMarkedUnreadOnThisPhone() = asksOfTheUnread("Close notes? It is marked unread, and its shell will end.") {
        showSidebar()
        action("tab-row-w2", "Close")
    }

    @Test fun aLiftedCardOfATabMarkedUnreadOnThisPhone() = asksOfTheUnread("Close logs? Its 2 panes will end.") { liftAway("logs") }

    // What a close without a question must not lose.

    /** The number the core gave the last close; each close gets the next one. */
    private var receipt = 0L
    private fun giveReceipts() {
        ShadowVeloCore.receipt = { json -> if ("\"op\":\"close" in json) ++receipt else 0 }
    }

    /** The server holds the last close, in [scene]. */
    private fun held(scene: UiState) {
        conn.publish(scene.copy(undoCloseAvailable = true, undoCloseId = receipt, settledCloseId = receipt, confirmedCloseId = receipt))
        settle()
    }

    /** [scene] is the state now, and the screen is not drawn anew yet: [tap] was on its way. */
    private fun beforeItIsDrawn(scene: UiState, tap: () -> Boolean) = compose.runOnUiThread {
        conn.publish(scene)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(scene.status, conn.state.status)
        tap()
    }

    @Test fun aSilentCloseOfAPaneSaysWhatClosedAndLooksAtNoOtherPane() {
        workspace()
        giveReceipts()
        // Nothing is saved: Automatic. The pane beside it runs vim, and stays.
        val vimBeside = state("zsh").let { it.copy(blocks = it.blocks + ("b" to BlockInfo(title = "b", program = "vim"))) }
        for (close in listOf<() -> Unit>({ paneMenu("Close Pane") }, { palette("Close Pane") })) {
            conn.publish(vimBeside)
            settle()
            closes()
            close()
            settle()
            assertEquals(false, asked())
            assertEquals(listOf("""{"op":"close","block":"a"}"""), closes())
            held(vimBeside)
            assertEquals(true, says("Closed a"))
            assertEquals(true, says(UndoCloseCommand))
        }
    }

    @Test fun onAPhoneTheSidebarStaysForAnotherSessionAndLeavesForTheShownOne() {
        workspace()
        giveReceipts()
        fun closeSession(label: String) {
            showSidebar()
            compose.onNodeWithTag("session-menu-$label").performScrollTo().performClick()
            settle()
            compose.onNodeWithText("Close Session").performScrollTo().performClick()
            settle()
            held(state("zsh"))
        }
        closeSession("docs")
        assertEquals(true, shows("sidebar"))
        assertEquals(true, says("Closed docs"))
        closeSession("build")
        assertEquals(false, shows("sidebar"))
        assertEquals(true, says("Closed build"))
        assertEquals(listOf("""{"op":"closeSession","session":"t"}""", """{"op":"closeSession","session":"s"}"""), closes())
    }

    @Test fun withUndoCloseAtOffItClosesAtOnceWithoutANotice() {
        workspace()
        giveReceipts()
        compose.runOnIdle { app!!.settings.saveUndoCloseLasts(UndoCloseLasts.Off) }
        for ((choice, program) in listOf(ConfirmClose.Automatic to "zsh", ConfirmClose.Never to "vim")) {
            compose.runOnIdle { app!!.settings.saveConfirmClose(choice) }
            conn.publish(state(program))
            settle()
            closes()
            palette("Close Tab")
            settle()
            assertEquals(choice.name, false, asked())
            assertEquals(choice.name, listOf("""{"op":"closeWindow","session":"s","window":"w1"}"""), closes())
            held(state(program))
            assertEquals(choice.name, false, says("Closed logs"))
        }
    }

    /** Two choices that close an idle shell without a question. */
    private fun atEachSilentChoice(check: () -> Unit) {
        workspace()
        giveReceipts()
        for (choice in listOf(ConfirmClose.Never, ConfirmClose.Automatic)) {
            compose.runOnIdle { app!!.settings.saveConfirmClose(choice) }
            conn.publish(state("zsh"))
            settle()
            closes()
            check()
            settle()
            assertEquals("$choice asks nothing", false, asked())
            assertEquals("$choice closes nothing", emptyList<String>(), closes())
            held(state("zsh"))
            assertEquals("$choice says nothing", false, compose.onAllNodes(hasText("Closed ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test fun aPaneThatBecameItsTabsLastOneMeanwhileIsNotClosed() = atEachSilentChoice {
        openPalette("Close Pane")
        // Another device closes the pane beside it, and the tap comes before the palette is drawn anew.
        val close = compose.onNodeWithTag(paletteRowTag("Close Pane")).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        beforeItIsDrawn(state("zsh").let { s -> s.copy(windows = s.windows.map { if (it.id == "w1") it.copy(layout = LayoutNode(block = "a")) else it }) }, close)
    }

    @Test fun aPaneIsNotClosedOnceTheLinkIsDown() = atEachSilentChoice {
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        val close = compose.onNode(hasText("Close Pane") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        beforeItIsDrawn(state("zsh").copy(status = "reconnecting"), close)
    }

    @Test fun closeTabClosesNoneOnceItsTabIsGone() = onceItsTabIsGone("Close Tab")

    @Test fun closeOtherTabsClosesNoneOnceTheTabItKeepsIsGone() = onceItsTabIsGone(CloseOtherTabsCommand)

    /** The menu of the tab w2's row is open as another device closes that tab; then [item] is taken. */
    private fun onceItsTabIsGone(item: String) = atEachSilentChoice {
        showSidebar()
        compose.onNodeWithTag("tab-row-w2").performScrollTo().performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
        val close = compose.onNode(hasText(item) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        beforeItIsDrawn(state("zsh").let { s -> s.copy(windows = s.windows.take(1), sessions = s.sessions.map { it.copy(tabs = it.tabs!!.filter { tab -> tab.id != "w2" }) }) }, close)
    }

    @Test fun aSessionsOnlyTabThatGotAnotherBesideItMeanwhileClosesAlone() {
        workspace()
        compose.runOnIdle { app!!.settings.saveLastTabClose(LastTabClose.CloseSession) }
        showSidebar()
        val close = compose.onNodeWithTag("tab-row-x1").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Close" }.action
        closes()
        beforeItIsDrawn(state("zsh").let { s -> s.copy(sessions = s.sessions.map { if (it.id != "t") it else
            it.copy(tabs = it.tabs!! + TabInfo("x2", label = "more", program = "vim", block = "y", terminalBlocks = listOf("y"))) }) }, close)
        settle()
        assertEquals(false, asked())
        assertEquals(listOf("""{"op":"closeWindow","session":"t","window":"x1"}"""), closes())
    }

    /** The core refuses it there and says why. At Automatic the question comes first: what runs is not known without the link. */
    @Test fun aTabsCloseGoesToTheCoreOnceTheLinkIsDownAndNothingSaysThatItClosed() {
        workspace()
        val down = state("zsh").copy(status = "reconnecting")
        for ((choice, asks) in listOf(ConfirmClose.Never to false, ConfirmClose.Automatic to true)) {
            compose.runOnIdle { app!!.settings.saveConfirmClose(choice) }
            conn.publish(state("zsh"))
            settle()
            showSidebar()
            compose.onNodeWithTag("tab-row-w2").performScrollTo().performSemanticsAction(SemanticsActions.OnLongClick)
            settle()
            closes()
            beforeItIsDrawn(down, compose.onNode(hasText("Close Tab") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!)
            settle()
            assertEquals(choice.name, asks, asked())
            if (asks) {
                assertEquals(true, says("Close notes?"))
                assertEquals(emptyList<String>(), closes())
                answer("Close Tab")
            }
            assertEquals(choice.name, listOf("""{"op":"closeWindow","session":"s","window":"w2"}"""), closes())
            assertEquals(choice.name, false, compose.onAllNodes(hasText("Closed ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        }
    }

    // An open question.

    private fun atAutomatic(program: String, close: () -> Unit) {
        workspace()
        conn.publish(state(program))
        settle()
        closes()
        close()
        settle()
    }

    @Test fun aTabsQuestionStaysWhenItsProgramQuitsAndItsButtonClosesTheTabOnce() {
        atAutomatic("vim") { showSidebar(); action("tab-row-w2", "Close") }
        assertEquals(true, says("Close notes? vim is still running."))
        conn.publish(state("zsh"))
        settle()
        assertEquals(true, says("Close notes?"))
        assertEquals(emptyList<String>(), closes())
        answer("Close Tab")
        assertEquals(listOf("""{"op":"closeWindow","session":"s","window":"w2"}"""), closes())
        assertEquals(false, asked())
    }

    @Test fun aPanesQuestionStaysWhenItsProgramQuitsOrTheSettingChanges() {
        atAutomatic("vim") { paneMenu("Close Pane") }
        for (choice in ConfirmClose.entries) for (program in listOf("zsh", "vim")) {
            compose.runOnIdle { app!!.settings.saveConfirmClose(choice) }
            conn.publish(state(program))
            settle()
            assertEquals("$choice, $program", true, says("Close a? Its process will end."))
            assertEquals("$choice, $program", emptyList<String>(), closes())
        }
        answer("Close Pane")
        assertEquals(listOf("""{"op":"close","block":"a"}"""), closes())
        assertEquals(false, asked())
    }

    @Test fun aPanesAndABatchesQuestionEndWithTheLink() {
        atAutomatic("vim") { }
        for (close in listOf<() -> Unit>({ paneMenu("Close Pane") }, { paneMenu(CloseOtherPanesCommand) })) {
            conn.publish(state("vim"))
            settle()
            close()
            settle()
            assertEquals(true, asked())
            conn.publish(state("vim").copy(status = "reconnecting"))
            settle()
            assertEquals(false, asked())
            assertEquals(emptyList<String>(), closes())
        }
    }

    // A card of the overview.

    @Test fun aCardWhoseTabStartsAProgramWhileItFliesIsAskedAboutOnceItIsOutOfSight() {
        workspace()
        showOverview()
        card("logs").run { compose.runOnIdle { fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Close tab" }.action() } }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame()
        assertEquals("it still flies", false, asked())
        conn.publish(state("vim"))
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(true, says("Close logs? vim is still running, and its 2 panes will end."))
        assertEquals(emptyList<String>(), closes())
    }

    @Test fun aCardComesBackWhenItsQuestionIsCancelled() {
        workspace()
        compose.runOnIdle { app!!.settings.saveConfirmClose(ConfirmClose.Always) }
        showOverview()
        card("notes").run { compose.runOnIdle { fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Close tab" }.action() } }
        settle()
        assertEquals(true, says("Close notes?"))
        answer("Cancel")
        assertEquals(emptyList<String>(), closes())
        card("notes").assertExists()
    }

    // A second remote.

    @Test fun aCloseOnAnotherRemoteReadsThatRemoteAndGoesToItsCore() {
        lateinit var pi: HostConnection
        val first = ShadowVeloCore.starts.size
        workspace { a ->
            a.addRemote("pi", "https://pi.example.ts.net")
            pi = checkNotNull(a.connectionOf(a.saved.last()))
            a.activate("https://velo.example.ts.net")
        }
        val (veloCore, piCore) = ShadowVeloCore.starts.drop(first)
        // What runs and what is marked on the shown remote plays no part.
        conn.publish(state("vim"))
        compose.runOnIdle { for (tab in listOf("w1", "w2")) conn.activityReadState.manual.mark(UnreadTarget("s", tab)) }
        pi.publish(UiState(status = "connected", server = "pi", session = "s2", window = "y1", focused = "y",
            sessions = listOf(SessionInfo("s2", "db", listOf(
                TabInfo("y1", label = "psql", program = "zsh", block = "y", terminalBlocks = listOf("y"), atPrompt = true),
                TabInfo("y2", label = "dump", program = "zsh", block = "z", terminalBlocks = listOf("z"), atPrompt = true)))),
            windows = listOf(WindowInfo("y1", label = "psql", layout = LayoutNode(block = "y")), WindowInfo("y2", label = "dump", layout = LayoutNode(block = "z"))),
            blocks = listOf("y", "z").associateWith { BlockInfo(title = it, program = "zsh", atPrompt = true) }))
        settle()

        val session = """{"op":"closeSession","session":"s2"}"""
        val controls = listOf<Triple<String, String, () -> Unit>>(
            Triple(session, "Close Session") {
                showSidebar()
                compose.onNodeWithTag("session-menu-db").performScrollTo().performClick()
                settle()
                compose.onNodeWithText("Close Session").performScrollTo().performClick()
            },
            Triple("""{"op":"closeWindow","session":"s2","window":"y1"}""", "Close Tab") {
                showSidebar()
                rowMenu("tab-row-y1", "Close Tab")
            },
            Triple("""{"op":"closeOtherTabs","session":"s2","window":"y2"}""", CloseOtherTabsCommand) {
                showSidebar()
                rowMenu("tab-row-y2", CloseOtherTabsCommand)
            },
            Triple(session, "Close Session") {
                showOverview()
                rowMenu("strip-chip-s2", "Close Session")
            },
        )
        for ((sent, button, close) in controls) for (marked in listOf(true, false)) {
            val mark = UnreadTarget("s2", "y1")
            compose.runOnIdle { if (marked) pi.activityReadState.manual.mark(mark) else pi.activityReadState.manual.unmark(mark) }
            ShadowVeloCore.commandsByCore.clear()
            close()
            settle()
            assertEquals("$button, marked $marked", marked, asked())
            if (marked) answer(button)
            fun closed(core: Long) = ShadowVeloCore.commandsByCore[core].orEmpty().filter { "\"op\":\"close" in it }
            assertEquals("$button, marked $marked", listOf(sent), closed(piCore))
            assertEquals("$button, marked $marked", emptyList<String>(), closed(veloCore))
        }
    }

    /** The overview's card of the tab named [name]: the one that offers "Close tab". */
    private fun card(name: String) = compose.onNode(SemanticsMatcher("card of $name") { node ->
        node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.any { name in it } == true &&
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }?.any { it.label == "Close tab" } == true
    })
}
