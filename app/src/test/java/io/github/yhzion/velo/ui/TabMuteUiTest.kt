package io.github.yhzion.velo.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.FakeReplyRules
import io.github.yhzion.velo.ReplyAgent
import io.github.yhzion.velo.ReplyPlan
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.PaneAlert
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.PaneAlertStore
import io.github.yhzion.velo.PaneNotifications
import io.github.yhzion.velo.PaneReport
import io.github.yhzion.velo.PaneSubscription
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TabMuteUiTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val remote = Remote("remote:a", "studio", "https://studio.example.ts.net")

    /**
     * A real [HostConnection] to [remote] showing [state], as a saved remote's does: the app saves a remote before it
     * opens its connection, and the connection's [HostConnection.store] is where its tabs are muted.
     * [destroyWithComposition] ends it.
     */
    private fun connection(state: UiState): HostConnection =
        fakeConnection(RuntimeEnvironment.getApplication(), state).also { it.store.saveRemote("studio", it.url) }

    @Composable private fun destroyWithComposition(conn: HostConnection) = DisposableEffect(conn) { onDispose { conn.destroy() } }

    @Test fun sidebarTabMenuTogglesMuteShowsIconWithoutMovingTileAndSpeaksOnce() {
        val tab = TabInfo("t1", label = "Build", program = "htop", cwd = "~/src/api", block = "b1", active = true, activity = "done")
        val conn = connection(UiState(status = "connected", server = "studio",
            sessions = listOf(SessionInfo("s1", "Work", listOf(tab))), session = "s1", window = "t1"))
        conn.activityReadState.update(PaneAddress("s1", "t1", "b1"), mapOf("turn" to SeenReport("done", "2026-12-06T10:00:00Z")))
        val muted = conn.store.mutedTabs
        lateinit var view: View
        compose.setContent {
            destroyWithComposition(conn)
            view = LocalView.current
            val host = remember { SidebarHost(remote, conn, active = true, removed = false) }
            CompositionLocalProvider(
                LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                VeloTheme {
                    Box(Modifier.width(360.dp).height(600.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), listOf(host),
                            Modifier.fillMaxSize(), emptySidebarActions())
                    }
                }
            }
        }
        compose.waitForIdle()
        val tileBefore = compose.onNodeWithTag("tab-tile-t1", useUnmergedTree = true).getBoundsInRoot()
        compose.onNodeWithTag("tab-muted-t1", useUnmergedTree = true).assertDoesNotExist()

        // Long press opens tab menu with Mute.
        compose.onNodeWithTag("tab-row-t1").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        compose.waitForIdle()

        // Muted icon appears, tile (and its unread dot) did not move, speech mentions Muted once, and the tab is stored muted.
        compose.onNodeWithTag("tab-muted-t1", useUnmergedTree = true).assertExists()
        assertEquals(tileBefore, compose.onNodeWithTag("tab-tile-t1", useUnmergedTree = true).getBoundsInRoot())
        val mutedSpeech = compose.runOnIdle { Speech.saidAt(view, compose.onNodeWithTag("tab-row-t1").fetchSemanticsNode().id) }
        assertTrue("Expected Muted in $mutedSpeech", mutedSpeech.any { "Muted" in it })
        assertFalse("Muted row must not repeat speech: $mutedSpeech", Speech.saysTwice(mutedSpeech))
        assertTrue(muted.isMuted(remote.url, "t1"))
        assertEquals("""["t1"]""", conn.store.mutedTabsText(remote.url))

        // Long press now shows Unmute; tapping removes the icon and leaves nothing stored.
        compose.onNodeWithTag("tab-row-t1").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithText("Unmute").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-t1", useUnmergedTree = true).assertDoesNotExist()
        assertFalse(muted.isMuted(remote.url, "t1"))
        assertNull(conn.store.mutedTabsText(remote.url))
    }

    @Test fun aTabTheServerMovesToAnotherSessionStaysMutedInItsNewRowAndAlertsNothing() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        // A window ID is the server's, so the tab keeps it under the session it moves to (session.transfer_window).
        val tab = TabInfo("window:01a2", label = "Build", program = "htop", cwd = "~/src/api", block = "b1", active = true, activity = "done")
        fun listedIn(session: String) = UiState(status = "connected", server = "studio",
            sessions = listOf(SessionInfo(session, "Work", listOf(tab))), session = session, window = tab.id)
        val conn = connection(listedIn("s1"))
        val store = conn.store
        val saved = store.findRemote(remote.url)!!
        compose.setContent {
            destroyWithComposition(conn)
            val host = remember { SidebarHost(remote, conn, active = true, removed = false) }
            CompositionLocalProvider(
                LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                VeloTheme {
                    Box(Modifier.width(360.dp).height(600.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), listOf(host),
                            Modifier.fillMaxSize(), emptySidebarActions())
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tab-row-${tab.id}").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithText("Mute").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-${tab.id}", useUnmergedTree = true).assertExists()

        // The server lists the same window under another session: its row there is muted too, once.
        compose.runOnIdle { conn.publish(listedIn("s2")) }
        compose.waitForIdle()
        compose.onNodeWithTag("tab-row-${tab.id}").assertExists()
        compose.onNodeWithTag("tab-muted-${tab.id}", useUnmergedTree = true).assertExists()
        assertEquals("""["${tab.id}"]""", store.mutedTabsText(remote.url))
        // Its work under that session alerts nothing: not through the store, not as a notification.
        val moved = PaneAddress("s2", tab.id, "b1")
        assertTrue(PaneAlertStore(FakePrefs(), store).receive(saved.id, PaneReport(moved, id = "turn1", state = "done",
            updatedAt = "2026-12-06T10:00:00Z"), "studio · Work · Build").isEmpty())
        var posted = false
        PaneNotifications(app, store, FakeReplyRules()).post(PaneAlert(PaneSubscription("tok", saved.id, moved, "studio · Work · Build"),
            PaneAlertKind.Done, null, "Tests", "Passed"), screen = { it(null) }) { posted = true }
        assertFalse(posted)
        assertEquals(0, shadowOf(manager).allNotifications.size)

        // Listed under its first session again, it is muted as before, still the one entry.
        compose.runOnIdle { conn.publish(listedIn("s1")) }
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-${tab.id}", useUnmergedTree = true).assertExists()
        assertEquals("""["${tab.id}"]""", store.mutedTabsText(remote.url))

        // Back under the other session, its menu offers Unmute; tapping it removes the icon and the stored entry.
        compose.runOnIdle { conn.publish(listedIn("s2")) }
        compose.waitForIdle()
        compose.onNodeWithTag("tab-row-${tab.id}").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithText("Unmute").assertIsDisplayed()
        compose.onNodeWithText("Mute").assertDoesNotExist()
        compose.onNodeWithText("Unmute").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-${tab.id}", useUnmergedTree = true).assertDoesNotExist()
        assertNull(store.mutedTabsText(remote.url))
    }

    @Test fun paneMenuMutesTheWholeTabAndUpdatesOtherPanesAndSidebarImmediately() {
        val window = WindowInfo("t1", layout = LayoutNode(dir = "row", first = LayoutNode(block = "b1"), second = LayoutNode(block = "b2")))
        val tab = TabInfo("t1", label = "Build", program = "zsh", cwd = "~", block = "b1", terminalBlocks = listOf("b1", "b2"), active = true)
        val conn = connection(UiState(status = "connected", server = "studio",
            sessions = listOf(SessionInfo("s1", "Work", listOf(tab))), session = "s1", window = "t1", focused = "b1", windows = listOf(window)))
        val muted = conn.store.mutedTabs
        var activeBlock by mutableStateOf("b1")
        var menuOpen by mutableStateOf(true)
        compose.setContent {
            destroyWithComposition(conn)
            val host = remember { SidebarHost(remote, conn, active = true, removed = false) }
            CompositionLocalProvider(
                LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                VeloTheme {
                    Column(Modifier.width(360.dp).height(700.dp)) {
                        Box(Modifier.weight(1f)) {
                            Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), listOf(host),
                                Modifier.fillMaxSize(), emptySidebarActions())
                        }
                        Box {
                            PaneMenu(window, activeBlock, onDismiss = { menuOpen = false }, conn = conn,
                                onCopyMode = {}, onAutoSplit = {}, onFind = {}, onNotifications = {}, onClose = {},
                                onCloseOthers = { _, _ -> }, onCompose = { _, _ -> }, showing = { it }, expanded = menuOpen, onMoveToNewTab = {}, onForwardPort = {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-t1", useUnmergedTree = true).assertDoesNotExist()

        // Mute from pane 1's menu.
        compose.onNodeWithText("Mute").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-t1", useUnmergedTree = true).assertExists()
        assertTrue(muted.isMuted(remote.url, "t1"))

        // Opening pane 2's menu shows Unmute for the same tab; tapping it unmutes the sidebar too.
        activeBlock = "b2"
        menuOpen = true
        compose.waitForIdle()
        compose.onNodeWithText("Unmute").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tab-muted-t1", useUnmergedTree = true).assertDoesNotExist()
        assertFalse(muted.isMuted(remote.url, "t1"))
    }

    @Test fun paneNotificationsSkipsPostingForMutedTabIncludingWhileWaitingForScreen() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        val store = HostStore(app.getSharedPreferences("velo", Context.MODE_PRIVATE))
        val saved = store.saveRemote("studio", remote.url)!!
        val muted = store.mutedTabs
        val notifications = PaneNotifications(app, store, FakeReplyRules().apply {
            planAnswer = ReplyPlan.Permission(ReplyAgent.Claude)
        })

        val mutedSub = PaneSubscription("tok-muted", saved.id, PaneAddress("s1", "t1", "b1"), "studio · Work · Build")
        val loudSub = PaneSubscription("tok-loud", saved.id, PaneAddress("s1", "t2", "b2"), "studio · Work · Other")
        muted.mute(remote.url, "t1")

        // Already-muted tab posts nothing.
        var postedMuted = false
        notifications.post(PaneAlert(mutedSub, PaneAlertKind.Done, null, "Tests", "Passed"), screen = { it(null) }) { postedMuted = true }
        assertFalse(postedMuted)
        assertEquals(0, shadowOf(manager).allNotifications.size)

        // Tab muted while an answerable notification is waiting for screen lines posts nothing either.
        var deliverScreen: ((String?) -> Unit)? = null
        var postedPrompt = false
        val prompt = PaneAlert(loudSub, PaneAlertKind.Blocked, "permission", "Bash", "rm -rf build", "claude-code",
            updatedAt = "2026-12-06T10:00:00Z")
        notifications.post(prompt, screen = { deliverScreen = it }) { postedPrompt = true }
        muted.mute(remote.url, "t2")
        deliverScreen!!.invoke("Do you want to proceed?")
        assertFalse(postedPrompt)
        assertEquals(0, shadowOf(manager).allNotifications.size)

        // Unmuting lets the next notification post normally.
        muted.unmute(remote.url, "t2")
        var postedLoud = false
        notifications.post(PaneAlert(loudSub, PaneAlertKind.Done, null, "Tests", "Passed"), screen = { it(null) }) { postedLoud = true }
        assertTrue(postedLoud)
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }

    private fun emptySidebarActions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        toggleDock = {},
    )
}
