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
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.ShadowTailnetNative
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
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
        // Not taken: an action this build does not know, a session.select without its session, no call, or no JSON.
        assertNull(ActionRequest.parse("""{"call":"7","action":"session.rename","label":"x"}"""))
        assertNull(ActionRequest.parse("""{"call":"7","action":"session.select"}"""))
        assertNull(ActionRequest.parse("""{"call":"7","action":"session.select","session":""}"""))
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
        // Any remote's session is shown, as the sidebar shows one of another remote.
        assertEquals(ActionStep.SelectSession("session:b"), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION, "session:b"), sessions, shown = false, terminal = false))
        assertEquals(ActionStep.SelectSession("session:a"), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION, "session:a"), sessions, shown = true, terminal = true))
        // One the phone does not list shows nothing.
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_SESSION), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION, "session:c"), sessions, shown = true, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_SESSION), actionStep(ActionRequest("1", ActionRequest.SELECT_SESSION), sessions, shown = true, terminal = true))
        // The keyboard is the drawn remote's alone, and only of a terminal that can take it.
        val show = ActionRequest("2", ActionRequest.SHOW_KEYBOARD)
        val hide = ActionRequest("3", ActionRequest.HIDE_KEYBOARD)
        assertEquals(ActionStep.Keyboard(true), actionStep(show, sessions, shown = true, terminal = true))
        assertEquals(ActionStep.Keyboard(false), actionStep(hide, sessions, shown = true, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE), actionStep(show, sessions, shown = false, terminal = true))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE), actionStep(hide, sessions, shown = false, terminal = false))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL), actionStep(show, sessions, shown = true, terminal = false))
        assertEquals(ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL), actionStep(hide, sessions, shown = true, terminal = false))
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
}
