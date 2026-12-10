package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.Status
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A saved remote that is another address of a server another saved remote connects (#855): its sidebar row says
 * "Same server as the other host", lists nothing of its own and selects that server when tapped; Settings › Remotes
 * says the same under its address. The remotes are fixed here, as the workspace makes their rows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SameServerRowTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun tab(id: String) = TabInfo(id, label = id, program = "zsh", cwd = "~/src")
    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net", hostId = "host-1")
    private val lan = Remote("remote:lan", "studio-mac (LAN)", "http://192.168.1.20:7297", hostId = "host-1")
    private val studioState = UiState(status = "connected", server = "studio-mac",
        sessions = listOf(SessionInfo("session:agents", "agents", listOf(tab("a1")))), session = "session:agents", window = "a1")

    private val conns = mutableListOf<HostConnection>()
    private val selected = mutableListOf<Remote>()

    @After fun clear() { conns.forEach { it.destroy() } }

    /** Every tap folds, as a connected remote's with something listed does: an extra address's row must not ask. */
    private val taps = FakeRemoteTapRules(tap = RemoteTap.Collapse)

    /** The sidebar with studio-mac connected and drawn, and studio-mac (LAN) another address of its server. */
    private fun sidebar() {
        val other = fakeConnection(ApplicationProvider.getApplicationContext(), studioState).also { conns += it }
        val hosts = listOf(
            SidebarHost(studio, studioState, ActivityReadState(), active = true, removed = false),
            // As the workspace makes the row of a saved remote that is the same server as another.
            SidebarHost(lan, other, active = false),
        )
        compose.setContent {
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), hosts,
                            Modifier.fillMaxSize(),
                            SidebarActions(toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
                                selectRemote = { selected += it }, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
                                found = emptyList(), addFound = {},
                                selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
                                selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> }))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun said(tag: String) =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.toList()

    @Test fun anExtraAddressSaysItIsTheSameServerAsTheOtherHostAndListsNothingOfItsOwn() {
        sidebar()

        val name = "studio-mac (LAN)"
        // The server's dot is shown for it, as that is the server the row is.
        // The row says the dot's words too, as every remote row does; the dot itself is hidden from a screen reader.
        assertEquals(listOf("Remote, $name, $SAME_SERVER_NOTE, Connected", "Connected"), said("remote-row-$name"))
        compose.onNodeWithTag("remote-dot-$name", useUnmergedTree = true).assertExists()
        // Nothing is listed under it: the sessions are under the remote that connects the server, once each.
        compose.onNodeWithTag("remote-collapse-$name").assertDoesNotExist()
        compose.onAllNodesWithText("agents").assertCountEquals(1)
        compose.onAllNodesWithText("a1").assertCountEquals(1)
        assertTrue(taps.tapsAsked.none { it.listed == 0 && it.connected })
    }

    @Test fun aTapOnAnExtraAddressSelectsThatRemote() {
        sidebar()

        compose.onNodeWithTag("remote-row-studio-mac (LAN)").performClick()
        compose.waitForIdle()

        // The workspace's select asks the app to show the remote, which shows the server through the other remote.
        assertEquals(listOf(lan), selected)
    }

    @Test fun settingsSaysUnderAnExtraAddressThatItIsTheSameServerAsTheOtherHost() {
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                val fake = FakeSettingsHost(context).also { it.saved = listOf(studio, lan) }
                object : SettingsHost by fake {
                    override fun sameServerAs(remote: Remote) = remote.id == lan.id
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

        compose.onNodeWithTag("saved-remote-same-server-studio-mac (LAN)", useUnmergedTree = true).assertTextEquals(SAME_SERVER_NOTE)
        // The remote that connects the server says nothing of the kind.
        compose.onAllNodesWithTag("saved-remote-same-server-studio-mac", useUnmergedTree = true).assertCountEquals(0)
    }
}
