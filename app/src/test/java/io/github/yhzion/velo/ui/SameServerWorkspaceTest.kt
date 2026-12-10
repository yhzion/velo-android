package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Two saved addresses of one server over the app's controller (#855), on the core's shadow: each connection's state
 * says the `host_id` its server reported, and the remote list keeps the first remote's connection. The extra remote's
 * row in the workspace's sidebar says it is the same server as the other, and the server's sessions are listed once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage],
    qualifiers = "w393dp-h894dp-420dpi")
class SameServerWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var app: AppController? = null

    @After fun stop() { app?.destroy() }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun twoSavedAddressesOfOneServerKeepTheFirstRemotesConnectionAndTheExtraRowSaysSo() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val controller = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app = controller
        controller.addRemote("Studio", "https://studio.example.ts.net")
        controller.addRemote("Studio (LAN)", "http://192.168.1.20:7297")
        val (studio, lan) = controller.saved
        val studioConn = checkNotNull(controller.ownConnection(studio))
        val lanConn = checkNotNull(controller.ownConnection(lan))
        val said = UiState(status = "connected", server = "studio", sessions = listOf(SessionInfo("s", "agents", listOf(TabInfo("a1", label = "a1", program = "zsh", block = "b1")))),
            session = "s", window = "a1", focused = "b1", windows = listOf(WindowInfo("a1", label = "a1", layout = LayoutNode(block = "b1"))),
            blocks = mapOf("b1" to BlockInfo(program = "zsh")), serverHostId = "host-1")

        // The extra address's server speaks first, as any order may come.
        lanConn.publish(said)
        studioConn.publish(said)
        settle()

        assertNull(controller.ownConnection(lan))
        assertSame(studioConn, controller.connectionOf(lan))
        assertEquals(studio.id, controller.sameServerAs(lan)?.id)
        assertNull(controller.sameServerAs(studio))
        assertEquals(listOf("host-1", "host-1"), controller.store.remotes().map { it.hostId })

        compose.setContent {
            val ctx = LocalContext.current
            // The sidebar's row rules are the core's, which a JVM test cannot load.
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(controller, checkNotNull(controller.active), remember { TerminalInputView(ctx) }, FoldInfo(), null,
                        remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()

        val row = compose.onNodeWithTag("remote-row-Studio (LAN)")
        assertEquals(listOf("Remote, Studio (LAN), ${SAME_SERVER_NOTE}, Connected", "Connected"),
            row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.toList())
        // The server's sessions are under the remote that connects it, once.
        compose.onAllNodesWithText("agents").assertCountEquals(1)
    }
}
