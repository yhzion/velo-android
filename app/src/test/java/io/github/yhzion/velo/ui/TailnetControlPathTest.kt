package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.DiscoveredServer
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PerProcess
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ShadowSshNative
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetNative
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [RecordingNode::class, ShadowVeloCore::class, ShadowSshNative::class], instrumentedPackages = [CorePackage])
class TailnetControlPathTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private fun controller() = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
    private val prefs get() = context.getSharedPreferences("velo", Application.MODE_PRIVATE)

    // Status polls run on a real worker and post to Robolectric's paused main looper.
    private fun awaitNode(timeoutMs: Long = 8_000, done: () -> Boolean) {
        compose.waitUntil(timeoutMs) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            done()
        }
    }

    /** Until a sweep of the current node has ended. One starts by itself once a minute only, so this keeps asking (at most one runs per 5 s). */
    private fun awaitSweep() = awaitNode(15_000) { Tailnet.sweepSoon(); Tailnet.sweepsFinished > 0 }

    @Test fun loginCardReplacesPendingDefaultPageAndEveryRestartKeepsTheChosenServer() {
        val origin = "https://hs.example:9443"
        val pages = mutableListOf<String>()
        val browser = object : UriHandler { override fun openUri(uri: String) { pages += uri } }
        RecordingNode.starts.clear()
        RecordingNode.running = false
        var app = controller()
        try {
            compose.setContent {
                CompositionLocalProvider(LocalUriHandler provides browser) {
                    VeloTheme(UiSize.Medium) { StartScreen(app, onAddByQr = {}, onSettings = {}) }
                }
            }
            // Switching the node on is not consent to open its pending public login page.
            compose.runOnIdle { app.setTailnet(true) }
            awaitNode { Tailnet.state is TailnetState.NeedsLogin }
            assertEquals("", RecordingNode.starts.single().third)
            compose.onNodeWithTag("tailscale-advanced-row").performScrollTo().performClick()
            val field = compose.onNode(hasSetTextAction())
            field.performTextReplacement("http://remote.example")
            compose.onNodeWithTag("login-button").performScrollTo().performClick()
            compose.onNodeWithTag("tailscale-control-server-error").assertExists()
            assertTrue(pages.isEmpty())
            assertEquals(1, RecordingNode.starts.size)
            field.performTextReplacement("$origin/")
            compose.onNodeWithTag("login-button").performScrollTo().performClick()
            awaitNode { pages.isNotEmpty() }
            assertEquals(listOf("$origin/register/sample"), pages)
            compose.onNodeWithTag("login-reopen-button").performScrollTo().performClick()
            assertEquals(listOf("$origin/register/sample", "$origin/register/sample"), pages)
            assertEquals(2, RecordingNode.starts.size)
            val dir = context.filesDir.resolve("tailscale").path
            val name = app.settings.tailnetName
            assertEquals(Triple(dir, name, origin), RecordingNode.starts.last())

            RecordingNode.running = true
            awaitNode { app.settings.tailnetControlLocked }
            compose.runOnIdle {
                app.setTailnet(false)
                app.reopenTailnetPage(browser) // The waiting card's stale tap after switch-off.
                assertEquals(2, pages.size)
                assertFalse(app.settings.tailnet)
                app.logInToTailnet(browser, "https://other.example")
                assertFalse(app.settings.tailnet)
                app.setTailnet(true)
            }
            awaitNode { Tailnet.state is TailnetState.Running }
            compose.runOnIdle { app.setTailnetName("new-name") }
            awaitNode { Tailnet.state is TailnetState.Running }
            compose.runOnIdle {
                app.destroy()
                Tailnet.stop() // Process restart: switch preference remains on.
                app = controller()
                assertTrue(app.settings.tailnetControlLocked)
                assertEquals(origin, app.settings.tailnetControlUrl)
            }
            awaitNode { Tailnet.state is TailnetState.Running }
            RecordingNode.refuseLogout = true
            compose.runOnIdle { app.logoutTailnet() }
            awaitNode { Tailnet.state is TailnetState.Error }
            compose.runOnIdle { app.logInToTailnet(browser, "https://other.example") }
            assertTrue(app.settings.tailnetControlLocked)
            assertEquals(origin, app.settings.tailnetControlUrl)
            RecordingNode.refuseLogout = false
            compose.runOnIdle { app.logoutTailnet() }
            awaitNode { !app.settings.tailnetControlLocked && Tailnet.state is TailnetState.NeedsLogin }
            assertEquals(listOf(name, name, "new-name", "new-name", "new-name").map { Triple(dir, it, origin) }, RecordingNode.starts.drop(1))
            compose.runOnIdle { app.logInToTailnet(browser, "") }
            awaitNode { Tailnet.state is TailnetState.NeedsLogin }
            assertEquals(Triple(dir, "new-name", ""), RecordingNode.starts.last())
        } finally {
            compose.runOnIdle { app.destroy(); Tailnet.stop() }
        }
    }

    @Test fun migratedSignedInInstallKeepsItsLockAfterNeedsLoginAndColdSettingsRead() {
        prefs.edit().putBoolean("tailnetRan", true).putBoolean("tailnet", true).apply()
        assertFalse(prefs.contains("tailnetControlLocked"))
        RecordingNode.running = false
        val app = controller()
        try {
            awaitNode { Tailnet.state is TailnetState.NeedsLogin }
            assertFalse(prefs.getBoolean("tailnetRan", true))
            assertTrue(app.settings.tailnetControlLocked)
            val cold = Settings(prefs) // Fresh store, not the in-process node's cached lock.
            assertTrue(cold.tailnetControlLocked)
        } finally { app.destroy(); Tailnet.stop() }
    }

    @Test fun logoutUpdatesTheReplacementOwnerEvenWhenItSwitchedTheNodeOff() {
        val origin = "https://hs.example"
        prefs.edit().putString("tailnetControlUrl", origin).putBoolean("tailnet", true).apply()
        RecordingNode.running = true
        RecordingNode.refuseLogout = false
        val controllers = PerProcess(::controller, AppController::destroy)
        val first = Any()
        val next = Any()
        val old = controllers.acquire(first)
        val releaseLogout = CountDownLatch(1)
        RecordingNode.logoutGate = releaseLogout
        try {
            awaitNode { old.settings.tailnetControlLocked }
            old.logoutTailnet()
            controllers.release(first, forGood = true)
            val current = controllers.acquire(next)
            assertTrue(old !== current)
            assertTrue(current.settings.tailnetControlLocked)
            current.setTailnet(false) // New node generation, but still the same saved login.
            releaseLogout.countDown()
            awaitNode { !current.settings.tailnetControlLocked }
            assertFalse(Settings(prefs).tailnetControlLocked)
            assertEquals(origin, current.settings.tailnetControlUrl)
            assertEquals(TailnetState.Off, Tailnet.state)
        } finally {
            releaseLogout.countDown()
            RecordingNode.logoutGate = null
            controllers.release(first, forGood = true)
            controllers.release(next, forGood = true)
            Tailnet.stop()
        }
    }

    @Test fun aSelfHostedNodeFindsRexAtItsTailnetListenerAndADefaultNodeAsksHttpsOnly() {
        val peer = "peer.hs.example"
        val browser = object : UriHandler { override fun openUri(uri: String) {} }
        prefs.edit().putString("tailnetControlUrl", "https://hs.example").putBoolean("tailnet", true).apply()
        RecordingNode.running = true
        RecordingNode.refuseLogout = false
        RecordingNode.logoutGate = null
        RecordingNode.onlinePeer = "$peer."
        RecordingNode.gets.clear()
        val app = controller()
        try {
            // A self-hosted control server issues no HTTPS certificates: nothing answers there, Rex does at its tailnet listener.
            awaitSweep()
            assertEquals(listOf("https://$peer/llms.txt", "https://$peer:7297/llms.txt", "http://$peer:7297/llms.txt"), RecordingNode.gets.toList())
            assertEquals(listOf(DiscoveredServer("peer", "http://$peer:7297")), Tailnet.discovered)
            // Servers change by logging out, which restarts the node, then choosing one: Tailscale's own here.
            compose.runOnIdle { app.logoutTailnet() }
            awaitNode { Tailnet.state is TailnetState.NeedsLogin && !app.settings.tailnetControlLocked }
            compose.runOnIdle {
                app.logInToTailnet(browser, "")
                RecordingNode.running = true
                RecordingNode.gets.clear()
            }
            awaitSweep()
            assertEquals("", RecordingNode.starts.last().third)
            // Rex would answer at the tailnet listener here too, but it is not asked.
            assertEquals(listOf("https://$peer/llms.txt", "https://$peer:7297/llms.txt"), RecordingNode.gets.toList())
            assertEquals(emptyList<DiscoveredServer>(), Tailnet.discovered)
        } finally {
            RecordingNode.onlinePeer = null
            compose.runOnIdle { app.destroy(); Tailnet.stop() }
        }
    }

    @Test fun completionCannotUnlockAnotherOriginOrALaterLoginAtTheSameOrigin() {
        val s = Settings(prefs)
        val origin = "https://hs.example"
        val control = s.tailnetControl
        control.select(origin)
        control.signedIn()
        val previous = control.login
        control.signedOut(previous, "https://other.example")
        assertTrue(s.tailnetControlLocked)
        control.signedOut(previous, origin)
        assertFalse(s.tailnetControlLocked)
        control.signedIn()
        control.signedOut(previous, origin)
        assertTrue(s.tailnetControlLocked)
        assertTrue(Settings(prefs).tailnetControlLocked)
    }

    @Test fun settingsShowsReadOnlyHostInsteadOfPublicAdminConsoleOnlyForCustomServer() {
        val host = FakeSettingsHost(context)
        host.tailnetState = TailnetState.Running("phone", emptyList())
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
        compose.onNodeWithTag("tailscale-control-server-row").assertDoesNotExist()
        compose.onNodeWithTag("tailscale-admin-console-link").assertExists()
        compose.runOnIdle { host.settings.tailnetControl.select("https://hs.example:9443") }
        compose.onNodeWithTag("tailscale-control-server-row").assertHasNoClickAction()
        compose.onAllNodesWithText("hs.example", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithTag("tailscale-admin-console-link").assertDoesNotExist()
        compose.onNodeWithTag("tailscale-advanced-row").assertDoesNotExist()
    }
}

/** Substitute only for JNI: the controller, disk prefs, worker, state polling, form and login opener are real. */
@Implements(TailnetNative::class)
class RecordingNode {
    companion object {
        val starts = CopyOnWriteArrayList<Triple<String, String, String>>()
        /** Every discovery GET (`get200`) the node was asked for, in order. */
        val gets = CopyOnWriteArrayList<String>()
        @Volatile var running = false
        /** While running, the status lists one online peer with this DNS name (with its trailing dot). */
        @Volatile var onlinePeer: String? = null
        @Volatile var refuseLogout = false
        @Volatile var logoutGate: CountDownLatch? = null
        @JvmStatic @Implementation fun __staticInitializer__() {}
        @JvmStatic @Implementation fun start(dir: String, hostname: String, controlUrl: String): String? {
            starts += Triple(dir, hostname, controlUrl)
            return null
        }
        @JvmStatic @Implementation fun logout(): String? {
            if (logoutGate?.await(8, TimeUnit.SECONDS) == false) return "test logout timed out"
            if (refuseLogout) return "offline"
            running = false
            return null
        }
        @JvmStatic @Implementation fun statusJson(): String {
            if (running) {
                val peer = onlinePeer ?: return """{"status":{"BackendState":"Running","Self":{"HostName":"phone"}}}"""
                return """{"status":{"BackendState":"Running","Self":{"HostName":"phone"},"Peer":{"peer":{"HostName":"peer","DNSName":"$peer","Online":true}}}}"""
            }
            val origin = starts.last().third.ifEmpty { "https://login.tailscale.com" }
            return """{"status":{"BackendState":"NeedsLogin","AuthURL":"$origin/register/sample"}}"""
        }
        /** Nothing serves HTTPS; Rex answers at its tailnet listener, plain HTTP on port 7297. */
        @JvmStatic @Implementation fun get200(url: String, timeoutMs: Int): String? {
            gets += url
            return if (url.startsWith("http://") && url.endsWith(":7297/llms.txt")) "# Rex\n" else null
        }
        /** The core's port list: 443, then 7297. */
        @JvmStatic @Implementation fun candidatePorts(scheme: String): IntArray? = intArrayOf(443, 7297)
    }
}
