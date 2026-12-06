package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.DiscoveredServer
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A remote the user disconnected (#630) in the sidebar, in Settings › Remotes, in the offer and on the start screen:
 * what its row shows, what its menu offers and what the two items do. The remotes are fixed here (a [SidebarHost] of
 * a state, a [SettingsHost] that records); over the app's controller it is `RemoteDisconnectLaunchTest`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RemoteDisconnectUiTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun tab(id: String) = TabInfo(id, label = id, program = "zsh", cwd = "~/src")
    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private val nas = Remote("remote:nas", "home-nas", "https://home-nas.example.ts.net", disconnected = true)
    private val pc = Remote("remote:pc", "old-pc", "https://pc.example.ts.net")
    private val studioState = UiState(status = "connected", server = "studio-mac",
        sessions = listOf(SessionInfo("session:agents", "agents", listOf(tab("a1")))), session = "session:agents", window = "a1")

    private val disconnects = mutableListOf<Remote>()
    private val connects = mutableListOf<Remote>()
    private val selected = mutableListOf<Remote>()

    /** A remote row's tap as the core answers it (#314): a connected remote folds; one with nothing listed is selected. */
    private val taps = FakeRemoteTapRules(tap = RemoteTap.Collapse, taps = mapOf(RemoteRowFacts(false, 0, false, false) to RemoteTap.Select))

    /** Every label a remote's menu can hold. */
    private val menuLabels = setOf("New Session", "Rename…", ChangeIconCommand, MoveUpCommand, MoveDownCommand, "Details", SSH_DETAILS,
        DisconnectRemoteCommand, ConnectRemoteCommand, RemoveRemoteCommand)

    /** The sidebar with studio-mac connected and drawn, home-nas disconnected, and old-pc the removed remote. */
    private fun sidebar() {
        val hosts = listOf(
            SidebarHost(studio, studioState, ActivityReadState(), active = true, removed = false),
            // As the workspace makes the row of a saved remote that has no connection.
            SidebarHost(nas, active = false),
            SidebarHost(pc, UiState(status = "idle"), ActivityReadState(), active = false, removed = true),
        )
        compose.setContent {
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), hosts,
                            Modifier.fillMaxSize(), actions())
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = { selected += it }, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        disconnectRemote = { disconnects += it }, connectRemote = { connects += it },
    )

    @Test fun aDisconnectedRemoteIsAGreyedRowThatSaysDisconnectedAndListsNothing() {
        sidebar()

        val row = compose.onNodeWithTag("remote-row-home-nas")
        assertEquals(listOf("Remote, home-nas, Disconnected"),
            row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.toList())
        // No connection to show a dot for, nothing to fold, and no New Session under it.
        compose.onNodeWithTag("remote-dot-home-nas", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("remote-collapse-home-nas").assertDoesNotExist()
        compose.onNodeWithTag("remote-new-session-home-nas").assertDoesNotExist()
        compose.onAllNodesWithText("Session").assertCountEquals(0)
        // Greyed as the removed remote's words are, and not in the colour of a connected row's; its icon likewise.
        assertEquals(ink("remote-name-old-pc"), ink("remote-name-home-nas"))
        assertEquals(ink("remote-name-home-nas"), ink("remote-row-icon-home-nas"))
        assertNotEquals(ink("remote-name-studio-mac"), ink("remote-name-home-nas"))
        assertNotEquals(ink("remote-row-icon-studio-mac"), ink("remote-row-icon-home-nas"))
    }

    @Test fun theMenuOfADisconnectedRemoteOffersConnectAndNoNewSession() {
        sidebar()

        compose.onNodeWithTag("remote-menu-home-nas").performClick()
        compose.waitForIdle()

        assertEquals(listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "Details", "Connect", "Remove Remote…"), menuFromTheTop())
        compose.onNodeWithText("Connect").performClick()
        compose.waitForIdle()

        assertEquals(listOf(nas), connects)
        assertTrue(disconnects.isEmpty())
    }

    @Test fun theMenuOfAConnectedRemoteOffersDisconnectAfterDetails() {
        sidebar()

        compose.onNodeWithTag("remote-menu-studio-mac").performClick()
        compose.waitForIdle()

        assertEquals(listOf("New Session", "Rename…", "Change Icon…", "Move Up", "Move Down", "Details", "Disconnect", "Remove Remote…"), menuFromTheTop())
        compose.onNodeWithText("Disconnect").performClick()
        compose.waitForIdle()

        assertEquals(listOf(studio), disconnects)
        assertTrue(connects.isEmpty())
    }

    @Test fun aTapOnADisconnectedRowSelectsItAndNothingElseOfItIsAsked() {
        sidebar()

        compose.onNodeWithTag("remote-row-home-nas").performClick()
        compose.waitForIdle()

        // The workspace's select asks the app to show the remote; for a disconnected one the app answers with the offer.
        assertEquals(listOf(nas), selected)
        // The core's rule was asked of it as a remote with nothing to show: not connected, nothing listed.
        assertTrue(taps.tapsAsked.distinct().contains(RemoteRowFacts(connected = false, listed = 0, needsAnswer = false, removed = false)))
    }

    @Test fun settingsGreysADisconnectedRemoteAndItsMenuOffersConnectWhereDisconnectWas() {
        val asked = mutableListOf<String>()
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                val fake = FakeSettingsHost(context)
                object : SettingsHost by fake {
                    override var saved by mutableStateOf(listOf(nas, studio))
                    override val reorderRules = FakeReorderRules()
                    override fun disconnectRemote(id: String) { asked += "disconnect $id" }
                    override fun connectRemote(id: String) { asked += "connect $id" }
                }
            }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes))
                    }
                }
            }
        }
        compose.waitForIdle()

        // Its name and address in the disabled grey, as its sidebar row is; a connected remote's are not.
        assertEquals(ink("saved-remote-name-home-nas"), ink("saved-remote-address-home-nas"))
        assertEquals(ink("saved-remote-name-home-nas"), ink("saved-remote-icon-home-nas"))
        assertNotEquals(ink("saved-remote-name-home-nas"), ink("saved-remote-name-studio-mac"))
        assertNotEquals(ink("saved-remote-icon-home-nas"), ink("saved-remote-icon-studio-mac"))

        compose.onNodeWithTag("saved-remote-menu-home-nas").performClick()
        compose.onNodeWithTag("remote-menu-disconnect").assertDoesNotExist()
        compose.onNodeWithTag("remote-menu-new-session").assertDoesNotExist()
        assertEquals(listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "Details", "Connect", "Remove Remote…"), menuFromTheTop())
        compose.onNodeWithTag("remote-menu-connect").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("saved-remote-menu-studio-mac").performClick()
        compose.onNodeWithTag("remote-menu-connect").assertDoesNotExist()
        compose.onNodeWithTag("remote-menu-disconnect").assertExists()
        compose.onNodeWithTag("remote-menu-disconnect").performClick()
        compose.waitForIdle()

        assertEquals(listOf("connect ${nas.id}", "disconnect ${studio.id}"), asked)
    }

    @Test fun theOfferConnectsOnlyWhenConnectIsChosen() {
        val connected = mutableListOf<String>()
        var dismissed = 0
        var shown by mutableStateOf(true)
        compose.setContent {
            val layer = remember { OverlayLayer() }
            VeloTheme(UiSize.Medium) {
                OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                    if (shown) ConnectRemoteDialog(nas, connect = { connected += nas.id }, onDismiss = { dismissed++; shown = false })
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("connect-remote-title", useUnmergedTree = true).assert(hasText("“home-nas” is disconnected."))
        compose.onNodeWithTag("connect-remote-confirm").assert(hasText("Connect"))
        compose.onNodeWithTag("connect-remote-cancel").assert(hasText("Not now"))

        // Not now leaves it disconnected.
        compose.onNodeWithTag("connect-remote-cancel", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertTrue(connected.isEmpty())
        assertEquals(1, dismissed)
        compose.onNodeWithTag("connect-remote-dialog").assertDoesNotExist()

        // So does a tap beside it. (Back is the dialog window's own, which this layer does not draw.)
        shown = true
        compose.waitForIdle()
        compose.onNodeWithTag("dialog-scrim").performTouchInput { click(Offset(8f, 8f)) }
        compose.waitForIdle()
        assertTrue(connected.isEmpty())
        assertEquals(2, dismissed)

        // Connect is the one way.
        shown = true
        compose.waitForIdle()
        compose.onNodeWithTag("connect-remote-confirm", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(listOf(nas.id), connected)
        assertEquals(3, dismissed)
    }

    @Test fun theStartScreenListsADisconnectedRemoteWithAConnectThatShowsIt() {
        val connected = mutableListOf<Remote>()
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    StartScreenBody(startModel(disconnected = listOf(nas), connectSaved = { connected += it }), onAddByQr = {}, onSettings = {})
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("saved-computers-card").assertExists()
        compose.onNodeWithTag("saved-computers-title").assert(hasText("Saved computers"))
        compose.onNodeWithTag("saved-name-home-nas", useUnmergedTree = true).assert(hasText("home-nas"))
        compose.onNodeWithTag("saved-detail-home-nas", useUnmergedTree = true).assert(hasText(nas.url))
        compose.onNodeWithTag("saved-connect-home-nas").assert(hasContentDescription("Connect home-nas"))
        // The computers found on the tailnet are still offered under it.
        compose.onNodeWithTag("computer-row-new-host").assertExists()

        compose.onNodeWithTag("saved-connect-home-nas").performClick()
        compose.waitForIdle()

        assertEquals(listOf(nas), connected)
    }

    @Test fun theStartScreenHasNoSavedCardWithoutADisconnectedRemote() {
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { StartScreenBody(startModel(), onAddByQr = {}, onSettings = {}) }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("saved-computers-card").assertDoesNotExist()
        compose.onNodeWithTag("computer-row-new-host").assertExists()
    }

    private fun startModel(disconnected: List<Remote> = emptyList(), connectSaved: (Remote) -> Unit = {}) = StartCardModel(
        step = StartStep.Found, waitingFor = null, unopened = null, connectedAs = null,
        found = listOf(DiscoveredServer("new-host", "https://new-host.example.ts.net")), note = FoundNote.None, searching = false,
        logIn = {}, loginPageAgain = { null }, tryAgain = {}, searchAgain = {}, connect = {}, getRex = { true },
        disconnected = disconnected, connectSaved = connectSaved,
    )

    /** The remote menu's items, as it lists them from the top. */
    private fun menuFromTheTop(): List<String> = compose.onAllNodes(menuLabels.map { hasText(it) }.reduce { a, b -> a or b }).fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .map { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }

    /**
     * The colour the node tagged [tag] is drawn in: of its pixels, the one furthest from its background (its top-left
     * pixel), which a word's or an icon's covered pixels have.
     */
    private fun ink(tag: String): Int {
        val map = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        val ground = map[0, 0]
        var furthest = ground
        var distance = -1f
        for (y in 0 until map.height) for (x in 0 until map.width) {
            val p = map[x, y]
            val d = (p.red - ground.red) * (p.red - ground.red) + (p.green - ground.green) * (p.green - ground.green) +
                (p.blue - ground.blue) * (p.blue - ground.blue)
            if (d > distance) {
                distance = d
                furthest = p
            }
        }
        return furthest.toArgb()
    }
}
