package io.github.yhzion.velo.ui

import android.app.Application
import android.content.ClipboardManager
import android.os.Looper
import android.text.format.DateUtils
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.*
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystem
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowTailnetNative::class], instrumentedPackages = [CorePackage])
class ConnectionReportsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController
    private val url = "https://peer.example.ts.net"
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After fun close() {
        if (::app.isInitialized) app.destroy()
        ConnectionEnds.forget(url)
        Tailnet.stop()
    }

    @Test fun detailsRecordsOnlyAnEstablishedLinkAndAboutCopiesBothReports() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        val conn = checkNotNull(app.connectionOf(remote))
        val host = AppSettingsHost(app, context)
        conn.publish(UiState(status = "connecting"))
        conn.onError("connect_failed", "example failure at /example/home", "")
        conn.publish(UiState(status = "error"))
        idle()
        var details by mutableStateOf(true)
        compose.setContent { VeloTheme(UiSize.Medium) {
            if (details) RemoteDetailsPanel(app, remote) { details = false }
            else SettingsPanel(host, {}, SettingsRoute(SettingsCategory.About))
        } }
        compose.onNodeWithContentDescription("Last connection ended, Never connected").assertExists()
        conn.publish(UiState(status = "connected", serverVersion = "1.0.2-preview.1", serverApiRevision = 37,
            controlApiRevision = 22, account = "example-account"))
        idle()
        compose.onNodeWithContentDescription("Last connection ended, No disconnect yet").assertExists()
        val before = ShadowSystem.currentTimeMillis()
        conn.onError("link_interrupted", "example-token at /example/home", "")
        conn.publish(UiState(status = "reconnecting"))
        idle()
        val end = checkNotNull(ConnectionEnds[url])
        assertTrue("Unexpected end timestamp: "+end.at, end.at in before..ShadowSystem.currentTimeMillis())
        // A later retry and a change in the node are not another disconnect.
        app.setTailnet(true)
        assertNotEquals(TailnetState.Off, Tailnet.state)
        conn.publish(UiState(status = "error"))
        idle()
        val time = DateUtils.formatDateTime(context, end.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
        compose.onNodeWithContentDescription("Last connection ended, $time, Connection interrupted, Reconnecting…").assertExists()
        compose.onNodeWithContentDescription("Built-in node at that time, Off").assertExists()
        conn.onError("password_refused", "example-account 192.0.2.42 /example/home", "example-token")
        idle()
        compose.runOnIdle { details = false }
        // Copy reads the current sidebar order, not the order or the data when About opened.
        compose.runOnIdle {
            app.addRemote("another-example", "http://192.0.2.42")
            val added = app.saved.last()
            checkNotNull(app.connectionOf(added)).publish(UiState(status = "connected", serverVersion = "1.2.3+example-token"))
            app.moveRemote(added.id, remote.id)
        }
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        for (tag in listOf("version", "debug")) {
            compose.onNodeWithTag("about-copy-$tag").performScrollTo().performClick()
            compose.runOnIdle {
                // Android 13 says what was copied itself, so the app says it nowhere else (#923).
                assertNull(ShadowToast.getTextOfLatestToast())
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
                assertEquals("Velo "+(packageInfo.versionName ?: "unknown")+" ("+packageInfo.longVersionCode+")", clip.lineSequence().first())
                assertEquals(listOf("Remote 1 · Rex Server: unknown", "Remote 2 · Rex Server: 1.0.2-preview.1"),
                    clip.lines().filter { it.startsWith("Remote ") })
                assertEquals(tag == "debug", clip.contains("Negotiated control API revision: 22"))
                assertEquals(tag == "debug", clip.contains("Last error: Password refused"))
                for (privateText in listOf("example-label", "peer.example.ts.net", "192.0.2.42", "/example/home", "example-account", "example-token")) {
                    assertFalse(clip.contains(privateText))
                }
            }
        }
    }

    @Test fun localRedialExplainsOnlyTheLinkItReplaces() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        val conn = checkNotNull(app.connectionOf(remote))
        awaitFirstDial(conn)
        conn.publish(UiState(status = "connected"))
        idle()
        conn.redial()
        conn.publish(UiState(status = "connecting"))
        conn.onError("password_refused", "inert example", "")
        conn.publish(UiState(status = "reconnecting"))
        idle()
        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, remote) {} } }
        compose.onNodeWithContentDescription("Velo started a new connection, Connecting…", substring = true).assertExists()
        assertEquals("Password refused", AppSettingsHost(app, context).reportRemotes().single().lastError?.words)

        conn.publish(UiState(status = "connected"))
        idle()
        // A transport drop was already queued before a new redial on main; it was not locally initiated.
        conn.onError("link_interrupted", "ConnectionResetByPeer", "")
        conn.publish(UiState(status = "reconnecting"))
        conn.redial()
        idle()
        compose.onNodeWithContentDescription("Connection reset by peer, Reconnecting…", substring = true).assertExists()
    }

    @Test fun copyingDebugAfterControllerRecreationKeepsOnlyActualErrors() {
        fun controller() = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        app = controller()
        app.addRemote("first-example", url)
        app.addRemote("second-example", "https://second.example.invalid")
        val (first, second) = app.saved.map { checkNotNull(app.connectionOf(it)) }
        second.onError("key_refused", "inert example", "")
        for (conn in listOf(first, second)) conn.publish(UiState(status = "connected"))
        idle()
        app.destroy() // Both connections end cleanly, but only the second has ever reported an error.
        app = controller()
        val host = AppSettingsHost(app, context)
        compose.setContent { VeloTheme(UiSize.Medium) { SettingsPanel(host, {}, SettingsRoute(SettingsCategory.About)) } }
        compose.onNodeWithTag("about-copy-debug").performScrollTo().performClick()
        compose.runOnIdle {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
            assertEquals(listOf("Last error: none recorded", "Last error: SSH key refused"),
                clip.lines().map { it.trim() }.filter { it.startsWith("Last error:") })
        }
    }
}
