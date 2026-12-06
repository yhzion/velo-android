package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The sidebar's Add New Tab to Home Screen (#671): in a remote's `…` menu it pins a new tab on the remote, in a
 * session's beside Add to Home Screen a new tab in that session, and where the home screen pins nothing both are
 * greyed out with the reason Add to Home Screen gives. What pinning does with them is `HomeShortcutNewTabTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class NewTabShortcutMenuTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private val studioState = UiState(status = "connected", server = "studio-mac",
        sessions = listOf(SessionInfo("session:agents", "agents", listOf(TabInfo("a1", label = "a1", program = "zsh", cwd = "~")))),
        session = "session:agents", window = "a1")

    private val newTabPins = mutableListOf<Pair<Remote, String?>>()
    private val pins = mutableListOf<Pair<Remote, String>>()

    private fun sidebar(homeScreen: Boolean?) {
        val hosts = listOf(SidebarHost(studio, studioState, ActivityReadState(), active = true, removed = false))
        val taps = FakeRemoteTapRules(tap = RemoteTap.Collapse)
        compose.setContent {
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), hosts, Modifier.fillMaxSize(),
                            SidebarActions(
                                toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
                                selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
                                found = emptyList(), addFound = {},
                                selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
                                selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
                                homeScreen = homeScreen,
                                addToHomeScreen = { remote, session, _ -> pins += remote to session },
                                addNewTabToHomeScreen = { remote, session -> newTabPins += remote to session },
                            ))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theRemotesMenuPinsANewTabOnTheRemote() {
        sidebar(homeScreen = true)
        compose.onNodeWithTag("remote-menu-studio-mac").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(AddNewTabToHomeScreenCommand).assertIsEnabled().performClick()
        compose.waitForIdle()
        // No session: it opens where New Tab would.
        assertEquals(listOf(studio to null), newTabPins)
        assertTrue(pins.isEmpty())
    }

    @Test fun aSessionsMenuPinsANewTabInThatSessionBesideAddToHomeScreen() {
        sidebar(homeScreen = true)
        compose.onNodeWithTag("session-menu-agents").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(AddToHomeScreenCommand).assertIsEnabled()
        compose.onNodeWithText(AddNewTabToHomeScreenCommand).assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf(studio to "session:agents"), newTabPins)
        // Not the session's own shortcut.
        assertTrue(pins.isEmpty())
    }

    @Test fun whereTheHomeScreenPinsNothingTheRemotesItemIsGreyedOutWithTheReason() = greyedIn("remote-menu-studio-mac")

    @Test fun whereTheHomeScreenPinsNothingTheSessionsItemIsGreyedOutWithTheReason() = greyedIn("session-menu-agents")

    private fun greyedIn(menu: String) {
        sidebar(homeScreen = false)
        compose.onNodeWithTag(menu).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(AddNewTabToHomeScreenCommand).assertIsNotEnabled().performClick()
        compose.waitForIdle()
        // The reason is the item's own, as Add to Home Screen's is.
        compose.onNode(hasText(AddNewTabToHomeScreenCommand) and hasText(NoHomeShortcutNote)).assertExists()
        assertTrue(newTabPins.isEmpty())
    }

    @Test fun withoutTheCallersOfferTheMenusLeaveItOut() {
        sidebar(homeScreen = null)
        compose.onNodeWithTag("remote-menu-studio-mac").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(AddNewTabToHomeScreenCommand).assertDoesNotExist()
    }

    @Test fun theMenusListItWhereItBelongs() {
        // The remote's after New Session, offline too; a removed remote has no menu.
        assertEquals(listOf(RemoteAction.NewSession, RemoteAction.AddNewTabToHomeScreen, RemoteAction.Rename),
            remoteMenu("connected", removed = false, homeScreen = true).take(3).map { it.action })
        val offline = remoteMenu("disconnected", removed = false, disconnected = true, homeScreen = true)
        assertEquals(RemoteAction.AddNewTabToHomeScreen, offline.first().action)
        assertTrue(offline.first().enabled)
        assertTrue(remoteMenu("connected", removed = true, homeScreen = true).isEmpty())
        val greyed = remoteMenu("connected", removed = false, homeScreen = false).single { it.action == RemoteAction.AddNewTabToHomeScreen }
        assertEquals(AddNewTabToHomeScreenCommand, greyed.label)
        assertEquals(NoHomeShortcutNote, greyed.note)
        assertTrue(!greyed.enabled)
        // The session's, offline too, greyed out alike.
        val session = sessionMenu(connected = false, homeScreen = true).single { it.action == SessionAction.AddNewTabToHomeScreen }
        assertEquals(AddNewTabToHomeScreenCommand, session.label)
        assertTrue(session.enabled)
        assertEquals(NoHomeShortcutNote, sessionMenu(homeScreen = false).single { it.action == SessionAction.AddNewTabToHomeScreen }.note)
        assertTrue(sessionMenu(true).none { it.action == SessionAction.AddNewTabToHomeScreen })
    }
}
