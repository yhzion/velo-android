package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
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
import org.junit.After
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
 * Sessions folded in the workspace's sidebar stay folded (#668): after the sidebar closes and opens again, and after
 * Velo starts again over the same preferences. Which folds the remotes and sessions still there keep is the core's
 * rule (`native/src/sidebar/Folds.zig`); here [FakeSidebarFoldRules] answers, and the test checks what the sidebar asks
 * it and that the answer is what stays.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SidebarRememberedFoldsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val apps = mutableListOf<AppController>()
    private val foldRules = FakeSidebarFoldRules()

    private fun session(id: String) = SessionInfo("session:$id", id, listOf(TabInfo("window:$id", label = "$id tab", program = "zsh")))
    private val three = UiState(status = "connected", server = "velo", sessions = listOf(session("one"), session("two"), session("three")),
        session = "session:one", windows = listOf(WindowInfo("window:one", layout = LayoutNode(block = "a"))), window = "window:one", focused = "a")

    /** The app on screen and the connection its workspace draws; none between two runs. */
    private var shown by mutableStateOf<Pair<AppController, HostConnection>?>(null)
    private var composed = false

    @After fun destroy() = apps.forEach { it.destroy() }

    private fun app() = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(),
        FakeKeySoundCore(), FakeGlobalTabRules()).also { apps += it }

    /** The workspace of [app]'s active remote, its state [state]: a new composition for each app, as a new start has. */
    private fun workspace(app: AppController, state: UiState): HostConnection {
        val c = checkNotNull(app.active)
        c.publish(state)
        shown = app to c
        if (!composed) compose.setContent {
            val view: View = LocalView.current
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalSidebarFoldRules provides foldRules,
            ) { VeloTheme(UiSize.Medium) {
                shown?.let { (app, c) ->
                    key(app) {
                        Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            } }
        }
        composed = true
        settle()
        return c
    }

    /** Velo stops: its screen goes, then its controller. */
    private fun stop(app: AppController) {
        shown = null
        settle()
        app.destroy()
        apps -= app
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        settle()
    }

    /** Whether the session [label]'s header is folded: its tap unfolds it ("Expand"). */
    private fun folded(label: String): Boolean =
        compose.onNodeWithTag("session-header-$label").fetchSemanticsNode().config[SemanticsActions.OnClick].label == "Expand"

    private fun folds() = listOf("one", "two", "three").associateWith(::folded)

    @Test fun theEyeKeepsBothChoicesAcrossRestartsWithoutChangingTheFolds() {
        val first = app()
        first.addRemote("velo", "https://velo.example.ts.net")
        workspace(first, three)
        click("rail-sidebar")
        click("session-header-two")
        assertTrue(folded("two"))
        click("activity-toggle")
        stop(first)

        val second = app()
        workspace(second, three)
        click("rail-sidebar")
        compose.onNodeWithTag("activity-toggle").assertIsSelected()
        compose.onNodeWithTag("session-header-one").assertDoesNotExist()
        click("activity-toggle")
        assertTrue(folded("two"))
        stop(second)

        workspace(app(), three)
        click("rail-sidebar")
        compose.onNodeWithTag("session-header-one").assertIsDisplayed()
        assertTrue(folded("two"))
    }

    @Test fun twoFoldedSessionsStayFoldedAcrossTheSidebarsClosingAndARestart() {
        val first = app()
        first.addRemote("velo", "https://velo.example.ts.net")
        val remote = first.saved.single().id
        workspace(first, three)
        click("rail-sidebar")
        assertEquals("nothing folded at first", mapOf("one" to false, "two" to false, "three" to false), folds())
        click("session-header-one")
        click("session-header-three")
        assertEquals("one and three folded", mapOf("one" to true, "two" to false, "three" to true), folds())

        click("sidebar-toggle")
        compose.onNodeWithTag("sidebar").assertDoesNotExist()
        click("rail-sidebar")
        assertEquals("the sidebar opened again keeps them", mapOf("one" to true, "two" to false, "three" to true), folds())
        assertEquals(Folds(sessions = mapOf(remote to setOf("session:one", "session:three"))), first.settings.sidebarFolds.value)

        // Velo starts again: a new controller over the same preferences, its remote's sessions as before.
        stop(first)
        val second = app()
        assertEquals(remote, second.saved.single().id)
        workspace(second, three)
        click("rail-sidebar")
        assertEquals("after a restart", mapOf("one" to true, "two" to false, "three" to true), folds())
        // An unfold is kept too.
        click("session-header-one")
        assertEquals(Folds(sessions = mapOf(remote to setOf("session:three"))), second.settings.sidebarFolds.value)
    }

    @Test fun aSessionGoneFromItsRemotesListIsForgottenAndAListNotKnownForgetsNothing() {
        val app = app()
        app.addRemote("velo", "https://velo.example.ts.net")
        val remote = app.saved.single().id
        val c = workspace(app, three)
        click("rail-sidebar")
        click("session-header-one")
        click("session-header-two")
        assertEquals(Folds(sessions = mapOf(remote to setOf("session:one", "session:two"))), app.settings.sidebarFolds.value)
        // The core's answer when the list lacks two: one stays.
        val withoutTwo = listOf(FoldRemote(remote, listOf("session:one", "session:three")))
        foldRules.answer = { saved, folds -> if (saved == withoutTwo) Folds(sessions = mapOf(remote to setOf("session:one"))) else folds }

        // While the remote reconnects its sessions are not known: it is asked so, and nothing goes.
        c.publish(three.copy(status = "reconnecting", sessions = three.sessions - session("two")))
        settle()
        assertEquals(listOf(FoldRemote(remote, null)), foldRules.asked.last())
        assertEquals(setOf("session:one", "session:two"), app.settings.sidebarFolds.value.sessionsOf(remote))

        // Connected again without two: asked with the list it gives, and what the core keeps is what stays.
        c.publish(three.copy(sessions = three.sessions - session("two")))
        settle()
        assertEquals(withoutTwo, foldRules.asked.last())
        assertEquals(Folds(sessions = mapOf(remote to setOf("session:one"))), app.settings.sidebarFolds.value)
        assertTrue(folded("one"))
        assertFalse(folded("three"))
        // And it is what a restart reads.
        assertEquals(setOf("$remote session:one"),
            ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("velo", 0).getStringSet("foldedSessions", null))
    }

    @Test fun aRemovedRemoteIsNoLongerSavedAndItsFoldsGoWithIt() {
        val app = app()
        app.addRemote("velo", "https://velo.example.ts.net")
        app.addRemote("other", "https://other.example.ts.net")
        val drawn = checkNotNull(app.activeRemote).id
        val other = app.saved.single { it.id != drawn }.id
        workspace(app, three)
        click("rail-sidebar")
        click("session-header-two")
        app.settings.sidebarFolds.set(app.settings.sidebarFolds.value.copy(remotes = setOf(drawn, other)))
        // The core's answer once only the other remote is saved: nothing stays.
        val onlyOther = listOf(FoldRemote(other, null))
        foldRules.answer = { saved, folds -> if (saved == onlyOther) Folds() else folds }

        app.removeRemote(drawn)
        settle()
        // Its row stays, marked removed, until the user leaves it: it is no saved remote, and the other is not known yet.
        assertEquals(drawn, app.removed?.id)
        assertEquals(onlyOther, foldRules.asked.last())
        assertEquals(Folds(), app.settings.sidebarFolds.value)
    }
}
