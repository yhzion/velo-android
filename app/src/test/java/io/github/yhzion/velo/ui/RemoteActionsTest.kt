package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.PaneNotificationGate
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.ShadowTailnetNative
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The actions Rex users ask of this phone other than a link (#803): `session.select` shows a session as a tap on it in the sidebar
 * does, and `client.keyboard.show` and `client.keyboard.hide` open and close the keyboard of the terminal on screen. The rules
 * that let a request through are the core's (`rex/Actions.zig`, tested with `zig build test`); here: what the app does with what
 * the core hands on, and the answer it gives.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowTailnetNative::class], instrumentedPackages = [CorePackage])
class RemoteActionsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController
    private val url = "http://192.0.2.61"
    private val otherUrl = "http://192.0.2.62"
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After fun close() {
        if (::app.isInitialized) app.destroy()
        ConnectionEnds.forget(url)
        ConnectionEnds.forget(otherUrl)
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        ShadowVeloCore.jumpMoves = true
    }

    /** The answers the app gave cores, as the ops name them. */
    private fun answers() = ShadowVeloCore.commands.filter { "\"op\":\"actionPerformed\"" in it }
    private fun answered(call: String, outcome: ActionOutcome, detail: String = "") = assertTrue(answers().any {
        "\"call\":\"$call\"" in it && "\"outcome\":\"${outcome.wire}\"" in it && "\"detail\":\"$detail\"" in it
    })

    /** A remote's state with two sessions, the first shown with the terminal `one`. */
    private fun state(server: String, sessions: List<SessionInfo>) = UiState(
        status = "connected", server = server, sessions = sessions, session = sessions.first().id, window = "w", focused = "one",
        windows = listOf(WindowInfo("w", layout = LayoutNode(block = "one"))), blocks = mapOf("one" to BlockInfo(program = "zsh")),
    )

    @Test fun aRequestIsReadFromTheCoreAndOneThisBuildDoesNotKnowIsNotTaken() {
        assertEquals(ActionRequest("7", ActionRequest.SELECT_SESSION, "session:a"),
            ActionRequest.parse("""{"call":"7","action":"session.select","session":"session:a"}"""))
        assertEquals(ActionRequest("8", ActionRequest.SHOW_KEYBOARD), ActionRequest.parse("""{"call":"8","action":"client.keyboard.show"}"""))
        assertEquals(ActionRequest("9", ActionRequest.HIDE_KEYBOARD), ActionRequest.parse("""{"call":"9","action":"client.keyboard.hide"}"""))
        assertEquals(ActionRequest("10", ActionRequest.TAB_UNREAD, window = "w", unread = true),
            ActionRequest.parse("""{"call":"10","action":"client.tab.unread","window":"w","unread":true}"""))
        assertEquals(ActionRequest("10", ActionRequest.TAB_UNREAD, window = "w", unread = true, named = true),
            ActionRequest.parse("""{"call":"10","action":"client.tab.unread","window":"w","unread":true,"named":true}"""))
        assertEquals(ActionRequest("11", ActionRequest.TAB_MUTE, window = "w"),
            ActionRequest.parse("""{"call":"11","action":"client.tab.mute","window":"w"}"""))
        assertEquals(ActionRequest("12", ActionRequest.NAVIGATE_FORWARD), ActionRequest.parse("""{"call":"12","action":"client.navigate.forward"}"""))
        assertEquals(ActionRequest("13", ActionRequest.SCROLL_BOTTOM), ActionRequest.parse("""{"call":"13","action":"client.scroll.bottom"}"""))
        assertEquals(ActionRequest("14", ActionRequest.SHELLS_LIST), ActionRequest.parse("""{"call":"14","action":"client.shells.list"}"""))
        assertEquals(ActionRequest("15", ActionRequest.TAB_NEW_SHELL, shell = "npm run dev"),
            ActionRequest.parse("""{"call":"15","action":"client.tab.new.shell","shell":"npm run dev"}"""))
        assertEquals(ActionRequest("16", ActionRequest.HOST_DISCONNECT, host = ""), ActionRequest.parse("""{"call":"16","action":"client.host.disconnect","host":""}"""))
        // Not taken: an action this build does not know, a session.select without its session, a tab action without its
        // tab, a shell without its shell, no call, or no JSON.
        assertNull(ActionRequest.parse("""{"call":"7","action":"session.rename","label":"x"}"""))
        assertNull(ActionRequest.parse("""{"call":"7","action":"session.select"}"""))
        assertNull(ActionRequest.parse("""{"call":"7","action":"session.select","session":""}"""))
        assertNull(ActionRequest.parse("""{"call":"7","action":"client.tab.unread"}"""))
        assertNull(ActionRequest.parse("""{"call":"7","action":"client.tab.new.shell"}"""))
        assertNull(ActionRequest.parse("""{"action":"client.keyboard.show"}"""))
        assertNull(ActionRequest.parse("""{"call":7,"action":"client.keyboard.show"}"""))
        assertNull(ActionRequest.parse("{"))
        assertNull(ActionRequest.parse(""))
        assertNull(ActionRequest.parse(null))

        // The listener tells the core so (`CoreListener.onAction` returns false), and the core answers the caller.
        val conn = fakeConnection(context, UiState())
        assertFalse(conn.onAction("""{"call":"7","action":"session.rename"}"""))
        assertTrue(conn.onAction("""{"call":"8","action":"client.keyboard.show"}"""))
        // Until a workspace takes it, the action is answered as not performed.
        idle()
        assertEquals(listOf("""{"op":"actionPerformed","call":"8","outcome":"away","detail":""}"""), answers())
    }

    @Test fun theAppAnswersARequestItselfOffScreenOrWithTheRemoteSSwitchOff() {
        // As for a link ([urlOpenStop]): with the switch off, off screen, and nothing with both on.
        assertEquals(ActionOutcome.Off, actionStop(enabled = false, onScreen = true))
        assertEquals(ActionOutcome.Off, actionStop(enabled = false, onScreen = false))
        assertEquals(ActionOutcome.Away, actionStop(enabled = true, onScreen = false))
        assertNull(actionStop(enabled = true, onScreen = true))
        assertEquals(ActionOutcome.entries.map { it.wire }, listOf("performed", "away", "off", "failed"))
    }

    @Test fun aRequestNamesItsSessionAmongTheRemoteSAndOnlyTheDrawnRemoteSTerminalTakesTheKeyboard() {
        val sessions = listOf("session:a", "session:b")
        val tabs = listOf("w", "w2")
        // Any remote's session is shown, as the sidebar shows one of another remote.
        assertEquals(ActionStep.SelectSession("session:b"), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION, "session:b"), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.SelectSession("session:a"), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION, "session:a"), sessions, tabs, shown = true, terminal = true))
        // One the phone does not list shows nothing.
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_SESSION), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION, "session:c"), sessions, tabs, shown = true, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_SESSION), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION), sessions, tabs, shown = true, terminal = true))
        // A tab the remote lists is marked or muted, whatever the remote drawn is, by its id; one it does not list is not.
        assertEquals(ActionStep.Mark("w", true), actionStep(ActionRequest("1", ActionRequest.TAB_UNREAD, window = "w", unread = true, named = true), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Mark("w2", null), actionStep(ActionRequest("1", ActionRequest.TAB_UNREAD, window = "w2", named = true), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Mute("w", false), actionStep(ActionRequest("1", ActionRequest.TAB_MUTE, window = "w", muted = false, named = true), sessions, tabs, shown = true, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_TAB), actionStep(ActionRequest("1", ActionRequest.TAB_MUTE, window = "w3", named = true), sessions, tabs, shown = true, terminal = true))
        // The tab the request leaves unnamed is the tab shown, the tab on screen only while the phone shows this remote
        // (#804): refused for another, taken for the one drawn. A named tab is taken on any remote.
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_TAB_SHOWN), actionStep(ActionRequest("1", ActionRequest.TAB_MUTE, window = "w"), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Mute("w", null), actionStep(ActionRequest("1", ActionRequest.TAB_MUTE, window = "w", named = true), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Mark("w", null), actionStep(ActionRequest("1", ActionRequest.TAB_UNREAD, window = "w"), sessions, tabs, shown = true, terminal = true))
        // The keyboard is the drawn remote's alone, and only of a terminal that can take it.
        val show = ActionRequest("2", ActionRequest.SHOW_KEYBOARD)
        val hide = ActionRequest("3", ActionRequest.HIDE_KEYBOARD)
        assertEquals(ActionStep.Keyboard(true), actionStep(show, sessions, tabs, shown = true, terminal = true))
        assertEquals(ActionStep.Keyboard(false), actionStep(hide, sessions, tabs, shown = true, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE), actionStep(show, sessions, tabs, shown = false, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE), actionStep(hide, sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL), actionStep(show, sessions, tabs, shown = true, terminal = false))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL), actionStep(hide, sessions, tabs, shown = true, terminal = false))
        // The scroll of the pane on screen is the drawn remote's alone, as the keyboard is.
        assertEquals(ActionStep.Scroll(true), actionStep(ActionRequest("4", ActionRequest.SCROLL_TOP), sessions, tabs, shown = true, terminal = true))
        assertEquals(ActionStep.Scroll(false), actionStep(ActionRequest("4", ActionRequest.SCROLL_BOTTOM), sessions, tabs, shown = true, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE), actionStep(ActionRequest("4", ActionRequest.SCROLL_TOP), sessions, tabs, shown = false, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL), actionStep(ActionRequest("4", ActionRequest.SCROLL_BOTTOM), sessions, tabs, shown = true, terminal = false))
        // The places step either way, the shells are answered, and a host is named or the asking one is meant.
        assertEquals(ActionStep.Places(false), actionStep(ActionRequest("5", ActionRequest.NAVIGATE_BACK), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Places(true), actionStep(ActionRequest("5", ActionRequest.NAVIGATE_FORWARD), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.ListShells, actionStep(ActionRequest("6", ActionRequest.SHELLS_LIST), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.NewShell("fish"), actionStep(ActionRequest("6", ActionRequest.TAB_NEW_SHELL, shell = "fish"), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Disconnect(""), actionStep(ActionRequest("7", ActionRequest.HOST_DISCONNECT), sessions, tabs, shown = false, terminal = false))
        assertEquals(ActionStep.Disconnect("http://192.0.2.9"), actionStep(ActionRequest("7", ActionRequest.HOST_DISCONNECT, host = "http://192.0.2.9"), sessions, tabs, shown = false, terminal = false))
    }

    @Test fun shellsAnswerCarriesTheSavedEntries() {
        assertEquals("""{"shells":[{"name":"dev","kind":"command","value":"npm run dev"}]}""",
            shellsAnswer(listOf(TabStart("dev", TabStart.Kind.Command, "npm run dev"))))
        assertEquals("""{"shells":[{"name":"fish","kind":"shell","value":"fish"}]}""",
            shellsAnswer(listOf(TabStart("fish", TabStart.Kind.Shell, "fish"))))
        assertEquals("""{"shells":[]}""", shellsAnswer(emptyList()))
    }

    @Test fun aRequestToSelectASessionShowsItAsTheSidebarDoesAndAnswersPerformed() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"), SessionInfo("session:b", "b"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"), SessionInfo("session:q", "q"))))
        idle()
        assertEquals(remote.id, app.activeRemote?.id)
        val settingsOpen = mutableStateOf(false)
        try {
            compose.setContent {
                val ctx = LocalContext.current
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, conn, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = settingsOpen.value, onSettings = {}, onTailscale = {})
                    }
                }
            }
            compose.waitForIdle()
            // Off screen (no Activity is resumed) nothing is performed: the app answers the request itself.
            conn.receiveAction(conn, ActionRequest("call:0", ActionRequest.SELECT_SESSION, "session:b"))
            idle()
            answered("call:0", ActionOutcome.Away)
            assertTrue(ShadowVeloCore.selected.isEmpty())

            // Velo is on the phone's screen. A session of the remote drawn: shown, and answered performed.
            app.resumedActivities++
            conn.receiveAction(conn, ActionRequest("call:1", ActionRequest.SELECT_SESSION, "session:b"))
            idle()
            assertEquals(listOf("session:b"), ShadowVeloCore.selected)
            answered("call:1", ActionOutcome.Performed)
            // One the phone does not list is answered, and shows nothing.
            conn.receiveAction(conn, ActionRequest("call:2", ActionRequest.SELECT_SESSION, "session:nope"))
            idle()
            assertEquals(listOf("session:b"), ShadowVeloCore.selected)
            answered("call:2", ActionOutcome.Failed, NO_SUCH_SESSION)
            // With the remote's switch off the app answers too, as the core does: nothing is performed.
            app.store.saveOpenLinks(remote.id, false)
            conn.receiveAction(conn, ActionRequest("call:3", ActionRequest.SELECT_SESSION, "session:a"))
            idle()
            assertEquals(listOf("session:b"), ShadowVeloCore.selected)
            answered("call:3", ActionOutcome.Off)
            assertEquals(4, answers().size)
        } finally {
            app.resumedActivities--
            conn.destroy()
            otherConn.destroy()
        }
    }

    @Test fun aSessionOfAnotherRemoteIsShownByMakingThatRemoteTheOneDrawn() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"), SessionInfo("session:q", "q"))))
        idle()
        // What the workspace on screen registers: it draws the first remote.
        app.actionTaker = { c, request -> RemoteActions(app, null, keyboard = {}).take(c, request, shown = c === conn, terminal = { true }) }
        app.resumedActivities++
        try {
            // As a tap on that remote's session in the sidebar: the remote becomes the one drawn, then its session shows.
            otherConn.receiveAction(otherConn, ActionRequest("call:1", ActionRequest.SELECT_SESSION, "session:q"))
            idle()
            assertEquals(other.id, app.activeRemote?.id)
            assertEquals(listOf("session:q"), ShadowVeloCore.selected)
            answered("call:1", ActionOutcome.Performed)
            // A connection the phone holds no saved remote for, as one being paired: nothing can be shown, and the caller hears why.
            val stranger = fakeConnection(context, UiState(sessions = listOf(SessionInfo("session:s")), session = "session:s"))
            idle()
            try {
                RemoteActions(app, null, keyboard = {}).take(stranger, ActionRequest("call:2", ActionRequest.SELECT_SESSION, "session:s"), shown = true, terminal = { true })
                assertEquals(listOf("session:q"), ShadowVeloCore.selected)
                answered("call:2", ActionOutcome.Failed, REMOTE_GONE)
            } finally { stranger.destroy() }
        } finally {
            app.actionTaker = null
            app.resumedActivities--
            conn.destroy()
            otherConn.destroy()
        }
    }

    @Test fun theKeyboardActionsOpenAndCloseTheKeyboardOfTheTerminalOnScreen() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"))))
        idle()
        lateinit var input: TerminalInputView
        try {
            // The palette opens below: the rules it and the key bar read are fakes, as no core is built here.
            compose.setContent {
                val view: View = LocalView.current
                CompositionLocalProvider(
                    LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                    LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(),
                    LocalHapticOutput provides RecordingHapticOutput(), LocalTypingFeelRules provides BoardTypingRules,
                ) { VeloTheme(UiSize.Medium) {
                    Workspace(app, conn, remember { TerminalInputView(view.context).also { input = it } }, FoldInfo(), null,
                        remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                } }
            }
            compose.waitForIdle()
            val ime = context.getSystemService(InputMethodManager::class.java)
            fun keyboardUp() = shadowOf(ime).isSoftInputVisible
            assertFalse(keyboardUp())
            // Off screen nothing is performed: the app answers the request itself, and the keyboard is left as it is.
            conn.receiveAction(conn, ActionRequest("call:1", ActionRequest.SHOW_KEYBOARD))
            idle()
            compose.waitForIdle()
            assertFalse(keyboardUp())
            answered("call:1", ActionOutcome.Away)

            // Velo is on the phone's screen. Show Keyboard opens the keyboard of the terminal on screen.
            app.resumedActivities++
            conn.receiveAction(conn, ActionRequest("call:2", ActionRequest.SHOW_KEYBOARD))
            idle()
            compose.waitForIdle()
            assertTrue(keyboardUp())
            answered("call:2", ActionOutcome.Performed)
            // Hide Keyboard closes it.
            conn.receiveAction(conn, ActionRequest("call:3", ActionRequest.HIDE_KEYBOARD))
            idle()
            compose.waitForIdle()
            assertFalse(keyboardUp())
            answered("call:3", ActionOutcome.Performed)
            // A request of a remote that is not the one drawn opens no keyboard of its own: this remote's stays closed.
            ShadowVeloCore.commands.clear()
            otherConn.receiveAction(otherConn, ActionRequest("call:4", ActionRequest.SHOW_KEYBOARD))
            idle()
            compose.waitForIdle()
            assertFalse(keyboardUp())
            assertEquals(1, answers().size)
            answered("call:4", ActionOutcome.Failed, ANOTHER_REMOTE)
            // An overlay of the workspace, the palette, takes the keys and the keyboard: the terminal on screen cannot take one
            // now, so a request is answered, not performed.
            compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
            compose.waitForIdle()
            ShadowVeloCore.commands.clear()
            conn.receiveAction(conn, ActionRequest("call:5", ActionRequest.SHOW_KEYBOARD))
            idle()
            compose.waitForIdle()
            assertEquals(1, answers().size)
            answered("call:5", ActionOutcome.Failed, NO_TERMINAL)
            // With Velo off the phone's screen the app answers itself again.
            ShadowVeloCore.commands.clear()
            app.resumedActivities--
            conn.receiveAction(conn, ActionRequest("call:6", ActionRequest.SHOW_KEYBOARD))
            idle()
            assertEquals(1, answers().size)
            answered("call:6", ActionOutcome.Away)
        } finally {
            app.resumedActivities = 0
            conn.destroy()
            otherConn.destroy()
        }
    }

    /**
     * Each request the core hands on runs the command it names, once, as the tab menu, the palette and Disconnect run
     * them (#804): a tab of the remote is marked or muted on the phone, a shell answers with the saved list, a tab
     * starts with a saved shell, and a step of the places history and a scroll of the pane on screen go to the
     * workspace.
     */
    @Test fun aRequestRunsTheCommandItNamesOnceAndAListIsAnswered() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.store.saveOpenLinks(remote.id, true)
        app.store.addTabStart(remote.id, TabStart("dev", TabStart.Kind.Command, "npm run dev"))
        app.store.addTabStart(remote.id, TabStart("dev", TabStart.Kind.Shell, "fish"))
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        conn.publish(state("one", listOf(
            SessionInfo("session:a", "a", tabs = listOf(TabInfo("w"))),
            SessionInfo("session:b", "b"))))
        idle()
        val steps = mutableListOf<Boolean>()
        val scrolls = mutableListOf<Boolean>()
        // What the scroll answers, in the order asked, as the workspace's does (#804): whether a pane of the remote drawn
        // is there — true also when the pane is already at the end it asked for and does not move, false when none is.
        val paneAnswers = ArrayDeque(listOf(true, true, false))
        val actions = RemoteActions(app, null, keyboard = {},
            stepPlace = { forward -> steps.add(forward); true },
            scroll = { top -> scrolls.add(top); paneAnswers.removeFirst() })
        fun take(request: ActionRequest) = actions.take(conn, request, shown = true, terminal = { true })
        try {
            // A tab of the remote is marked unread on this phone, once, as the tab menu's item marks it.
            take(ActionRequest("call:1", ActionRequest.TAB_UNREAD, window = "w", unread = true))
            idle()
            answered("call:1", ActionOutcome.Performed)
            val row = checkNotNull(conn.state.sessions.first().tabs?.single()).actionRow("session:a")
            assertEquals(TabIndicator.Unread, conn.activityReadState.activity(row, true).badge)
            // Marked read, the mark is gone; left out, it toggles to unread again.
            take(ActionRequest("call:2", ActionRequest.TAB_UNREAD, window = "w", unread = false))
            idle()
            assertNull(conn.activityReadState.activity(row, true).badge)
            take(ActionRequest("call:3", ActionRequest.TAB_UNREAD, window = "w"))
            idle()
            assertEquals(TabIndicator.Unread, conn.activityReadState.activity(row, true).badge)
            // A tab is muted as the tab menu's item mutes it; left out, it toggles.
            take(ActionRequest("call:4", ActionRequest.TAB_MUTE, window = "w", muted = true))
            idle()
            assertTrue(app.store.mutedTabs.isMuted(conn.url, "w"))
            take(ActionRequest("call:5", ActionRequest.TAB_MUTE, window = "w"))
            idle()
            assertFalse(app.store.mutedTabs.isMuted(conn.url, "w"))
            answered("call:5", ActionOutcome.Performed)
            // A tab the remote does not list is answered, and nothing is muted.
            take(ActionRequest("call:6", ActionRequest.TAB_MUTE, window = "nope", muted = true))
            idle()
            answered("call:6", ActionOutcome.Failed, NO_SUCH_TAB)
            // A step of the places history and a scroll go to the workspace once. A scroll of a pane there is performed
            // whether the pane moved or not; one of no pane is failed with where to show one.
            take(ActionRequest("call:7", ActionRequest.NAVIGATE_BACK))
            take(ActionRequest("call:7b", ActionRequest.NAVIGATE_FORWARD))
            take(ActionRequest("call:8", ActionRequest.SCROLL_TOP))
            take(ActionRequest("call:8b", ActionRequest.SCROLL_BOTTOM))
            take(ActionRequest("call:8c", ActionRequest.SCROLL_TOP))
            idle()
            assertEquals(listOf(false, true), steps)
            assertEquals(listOf(true, false, true), scrolls)
            answered("call:7", ActionOutcome.Performed)
            answered("call:8", ActionOutcome.Performed)
            answered("call:8b", ActionOutcome.Performed)
            answered("call:8c", ActionOutcome.Failed, NO_PANE)
            // The shells are answered with the remote's saved list, in the reply's result.
            take(ActionRequest("call:9", ActionRequest.SHELLS_LIST))
            idle()
            assertTrue(answers().any {
                "\"call\":\"call:9\"" in it && "\"outcome\":\"performed\"" in it &&
                    "\"result\":{\"shells\":[{\"name\":\"dev\",\"kind\":\"command\",\"value\":\"npm run dev\"}," +
                    "{\"name\":\"dev\",\"kind\":\"shell\",\"value\":\"fish\"}]}" in it
            })
            // A tab starts with a saved shell, named by its value; one that is not saved is answered, and none starts.
            take(ActionRequest("call:10", ActionRequest.TAB_NEW_SHELL, shell = "fish"))
            idle()
            assertTrue(ShadowVeloCore.commands.any { it.contains("\"op\":\"newWindow\"") && it.contains("\"shell\":\"fish\"") })
            answered("call:10", ActionOutcome.Performed)
            ShadowVeloCore.commands.clear()
            take(ActionRequest("call:11", ActionRequest.TAB_NEW_SHELL, shell = "zsh"))
            idle()
            assertEquals(0, ShadowVeloCore.commands.count { it.contains("\"op\":\"newWindow\"") })
            answered("call:11", ActionOutcome.Failed, NO_SUCH_SHELL)
        } finally {
            conn.destroy()
        }
    }

    /** Disconnect does what Disconnect does at the phone: the host is disconnected and stays saved (#804). */
    @Test fun aSavedHostIsDisconnectedByItsAddressAndTheAskingOneHearsBeforeItGoes() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"))))
        idle()
        val actions = RemoteActions(app, null, keyboard = {})
        fun take(request: ActionRequest) = actions.take(conn, request, shown = true, terminal = { true })
        try {
            // Another saved host, named by the address it is saved with.
            take(ActionRequest("call:1", ActionRequest.HOST_DISCONNECT, host = otherUrl))
            idle()
            assertTrue(app.saved.last().disconnected)
            answered("call:1", ActionOutcome.Performed)
            // An address no saved host has is answered, and nothing is disconnected.
            take(ActionRequest("call:2", ActionRequest.HOST_DISCONNECT, host = "http://192.0.2.99"))
            idle()
            answered("call:2", ActionOutcome.Failed, NO_SUCH_HOST)
            assertFalse(app.saved.first().disconnected)
            // None named is the remote the request came through: it is answered before its connection closes.
            take(ActionRequest("call:3", ActionRequest.HOST_DISCONNECT))
            idle()
            assertTrue(app.saved.first().disconnected)
            answered("call:3", ActionOutcome.Performed)
        } finally {
            conn.destroy()
            otherConn.destroy()
        }
    }

    /**
     * The workspace's scroll answers whether a pane of the remote drawn is there, not whether the pane moved (#804): a pane
     * already at the end the request asks for stays where it is and the caller still hears performed, as the keyboard's
     * answer to a key that moves nothing is (#833).
     */
    @Test fun aScrollOfThePaneOnScreenIsPerformedWhetherThePaneMovedOrNot() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"))))
        idle()
        try {
            compose.setContent {
                val view: View = LocalView.current
                CompositionLocalProvider(
                    LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                    LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(),
                    LocalHapticOutput provides RecordingHapticOutput(), LocalTypingFeelRules provides BoardTypingRules,
                ) { VeloTheme(UiSize.Medium) {
                    Workspace(app, conn, remember { TerminalInputView(view.context) }, FoldInfo(), null,
                        remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                } }
            }
            compose.waitForIdle()
            app.resumedActivities++
            // The pane on screen is at the end the request asks for: the core's jump moves nothing (`jumpMoves` false),
            // and the answer is performed all the same, the jump asked of the pane.
            ShadowVeloCore.jumpMoves = false
            ShadowVeloCore.events.clear()
            conn.receiveAction(conn, ActionRequest("call:1", ActionRequest.SCROLL_BOTTOM))
            idle()
            compose.waitForIdle()
            answered("call:1", ActionOutcome.Performed)
            assertTrue(ShadowVeloCore.events.any { it == "jump one 3" })
            // Of a remote that is not drawn there is no pane to scroll, as before.
            ShadowVeloCore.commands.clear()
            otherConn.receiveAction(otherConn, ActionRequest("call:2", ActionRequest.SCROLL_BOTTOM))
            idle()
            compose.waitForIdle()
            assertEquals(1, ShadowVeloCore.commands.size)
            answered("call:2", ActionOutcome.Failed, ANOTHER_REMOTE)
        } finally {
            app.resumedActivities--
            conn.destroy()
            otherConn.destroy()
        }
    }

    /** New Tab with… starts a tab of a remote that is not drawn by showing it first, as it does at the sidebar (#804): the
     *  tab is asked of the connection the activation leaves, and nothing is answered before it is asked for. */
    @Test fun aNewTabOfARemoteThatIsNotDrawnShowsTheRemoteFirstAndThenStartsTheTab() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        app.store.addTabStart(other.id, TabStart("fish", TabStart.Kind.Shell, "fish"))
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"))))
        idle()
        assertEquals(remote.id, app.activeRemote?.id)
        val actions = RemoteActions(app, null, keyboard = {})
        try {
            // The other remote is not drawn: it is shown first, then its tab starts with the saved shell.
            actions.take(otherConn, ActionRequest("call:1", ActionRequest.TAB_NEW_SHELL, shell = "fish"), shown = false, terminal = { true })
            idle()
            assertEquals(other.id, app.activeRemote?.id)
            val newWindowAt = ShadowVeloCore.commands.indexOfFirst { it.contains("\"op\":\"newWindow\"") && it.contains("\"shell\":\"fish\"") }
            val answerAt = ShadowVeloCore.commands.indexOfFirst { it.contains("\"op\":\"actionPerformed\"") && it.contains("\"call\":\"call:1\"") }
            assertTrue(newWindowAt in 0 until answerAt)
            answered("call:1", ActionOutcome.Performed)
            // A shell the remote saves none of is answered, and no tab starts.
            ShadowVeloCore.commands.clear()
            actions.take(otherConn, ActionRequest("call:2", ActionRequest.TAB_NEW_SHELL, shell = "zsh"), shown = true, terminal = { true })
            idle()
            assertEquals(0, ShadowVeloCore.commands.count { it.contains("\"op\":\"newWindow\"") })
            assertEquals(other.id, app.activeRemote?.id)
            answered("call:2", ActionOutcome.Failed, NO_SUCH_SHELL)
        } finally {
            conn.destroy()
            otherConn.destroy()
        }
    }

    /** A new tab of a remote that is not drawn leaves the pane a notification opened first, as the sidebar's row of
     *  another remote does before it activates it (#804): the gate hears the leave while the drawn remote is still drawn,
     *  and the remote already drawn keeps its pane. */
    @Test fun aNewTabOfARemoteThatIsNotDrawnLeavesThePaneANotificationOpenedFirst() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        app.store.addTabStart(remote.id, TabStart("fish", TabStart.Kind.Shell, "fish"))
        app.store.addTabStart(other.id, TabStart("fish", TabStart.Kind.Shell, "fish"))
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a"))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p"))))
        idle()
        assertEquals(remote.id, app.activeRemote?.id)
        var leaves = 0
        var leftWhileTheOtherWasDrawn = false
        val gate = PaneNotificationGate(opened = true, opening = false, targetIsOpen = { true }, leave = {
            leaves += 1
            leftWhileTheOtherWasDrawn = app.activeRemote?.id == remote.id
        })
        val actions = RemoteActions(app, gate, keyboard = {})
        try {
            // The request came through the remote that is not drawn: its pane-notification gate is left before the
            // remote is made the one drawn, then the tab starts and the caller hears performed.
            actions.take(otherConn, ActionRequest("call:1", ActionRequest.TAB_NEW_SHELL, shell = "fish"), shown = false, terminal = { true })
            idle()
            assertEquals(1, leaves)
            assertTrue(leftWhileTheOtherWasDrawn)
            assertEquals(other.id, app.activeRemote?.id)
            answered("call:1", ActionOutcome.Performed)
            // The remote drawn is the one on screen: its pane is not left, and the tab starts all the same.
            actions.take(conn, ActionRequest("call:2", ActionRequest.TAB_NEW_SHELL, shell = "fish"), shown = true, terminal = { true })
            idle()
            assertEquals(1, leaves)
            assertEquals(2, ShadowVeloCore.commands.count { it.contains("\"op\":\"newWindow\"") && it.contains("\"shell\":\"fish\"") })
        } finally {
            conn.destroy()
            otherConn.destroy()
        }
    }

    /** The tab a request leaves unnamed is the tab shown, the tab on screen only while the phone shows this remote (#804):
     *  the app refuses it for a remote it does not show, and a named tab is marked on any remote as it is today. */
    @Test fun anUnnamedTabIsRefusedForARemoteThePhoneDoesNotShowAndANamedOneIsTaken() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        app.addRemote("another-label", otherUrl)
        val other = app.saved.last()
        app.store.saveOpenLinks(remote.id, true)
        app.store.saveOpenLinks(other.id, true)
        idle()
        val conn = checkNotNull(app.connectionOf(remote))
        val otherConn = checkNotNull(app.connectionOf(other))
        conn.publish(state("one", listOf(SessionInfo("session:a", "a", tabs = listOf(TabInfo("w"))))))
        otherConn.publish(state("two", listOf(SessionInfo("session:p", "p", tabs = listOf(TabInfo("w2"))))))
        idle()
        assertEquals(remote.id, app.activeRemote?.id)
        val actions = RemoteActions(app, null, keyboard = {})
        try {
            // The request came through a remote the phone does not show, and names no tab: the core filled the tab shown
            // in, which is no tab on screen. Failed, and nothing is muted.
            actions.take(conn, ActionRequest("call:1", ActionRequest.TAB_MUTE, window = "w"), shown = false, terminal = { true })
            idle()
            answered("call:1", ActionOutcome.Failed, NO_TAB_SHOWN)
            assertFalse(app.store.mutedTabs.isMuted(conn.url, "w"))
            // The tab named by its id is muted on the same remote, not drawn, as it is today.
            actions.take(conn, ActionRequest("call:2", ActionRequest.TAB_MUTE, window = "w", named = true), shown = false, terminal = { true })
            idle()
            answered("call:2", ActionOutcome.Performed)
            assertTrue(app.store.mutedTabs.isMuted(conn.url, "w"))
            // Of the remote drawn the unnamed tab is the tab on screen: it is taken, and the mute toggles back off.
            actions.take(conn, ActionRequest("call:3", ActionRequest.TAB_MUTE, window = "w"), shown = true, terminal = { true })
            idle()
            answered("call:3", ActionOutcome.Performed)
            assertFalse(app.store.mutedTabs.isMuted(conn.url, "w"))
        } finally {
            conn.destroy()
            otherConn.destroy()
        }
    }
}
