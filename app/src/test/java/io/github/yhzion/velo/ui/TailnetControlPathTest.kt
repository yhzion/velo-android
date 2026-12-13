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
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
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

    @Before fun resetRecording() = RecordingNode.reset()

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
            assertEquals(listOf(name, name, "new-name", "new-name", "new-name", "new-name").map { Triple(dir, it, origin) }, RecordingNode.starts.drop(1))
            compose.runOnIdle { app.logInToTailnet(browser, "") }
            awaitNode { Tailnet.state is TailnetState.NeedsLogin }
            assertEquals(Triple(dir, "new-name", ""), RecordingNode.starts.last())
        } finally {
            compose.runOnIdle { app.destroy(); Tailnet.stop() }
        }
    }

    @Test fun confirmedLogoutWhileOffKeepsTheSwitchOffAndCanRetryOffline() {
        val origin = "https://hs.example:9443"
        prefs.edit().putString("tailnetControlUrl", origin).putBoolean("tailnetControlLocked", true).apply()
        val dir = context.filesDir.resolve("tailscale").apply { mkdirs() }
        dir.resolve("control-origin").writeText(origin)
        val identity = dir.resolve("tailscaled.state").apply { writeText("signed-in") }
        val app = controller()
        val host = AppSettingsHost(app, context)
        RecordingNode.operations.clear()
        RecordingNode.running = true
        RecordingNode.refuseLogout = true
        try {
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            val logout = compose.onNodeWithTag("tailscale-log-out-button")
            logout.performClick()
            compose.onNodeWithText("Cancel").performClick()
            assertTrue(RecordingNode.operations.isEmpty())
            fun confirm() {
                logout.performClick()
                compose.onNodeWithText("Log out of Tailscale?").assertExists()
                compose.onAllNodesWithText("Log out").onLast().performClick()
            }
            confirm()
            awaitNode { Tailnet.state is TailnetState.Error }
            compose.onNodeWithTag("tailscale-node-caption", useUnmergedTree = true)
                .assertTextEquals("Error: Logout failed. Velo couldn't reach the control server. Check your connection and try again.")
            compose.onAllNodesWithText("/register/test-secret", substring = true, useUnmergedTree = true).assertCountEquals(0)
            assertTrue(Settings(prefs).tailnetControlLocked)
            assertFalse(app.settings.tailnet)
            assertEquals("signed-in", identity.readText())
            assertEquals(listOf(true), RecordingNode.logoutOnlyStarts.toList())
            assertEquals(listOf("start", "status", "logout", "stop"), RecordingNode.operations.toList())
            RecordingNode.operations.clear()
            RecordingNode.refuseLogout = false
            RecordingNode.startingReads = 1
            confirm()
            awaitNode { !app.settings.tailnetControlLocked }
            assertEquals(listOf("start", "status", "status", "logout", "stop"), RecordingNode.operations.toList())
            assertEquals(Triple(dir.path, app.settings.tailnetName, origin), RecordingNode.starts.last())
            assertEquals("signed-out", identity.readText())
            assertFalse(dir.resolve("tailscaled.state.before-logout").exists())
            logout.assertDoesNotExist()
            assertEquals(TailnetState.Off, Tailnet.state)
            assertFalse(Settings(prefs).tailnet)
        } finally { app.destroy(); Tailnet.stop() }
    }

    @Test fun retryAfterUnreachableControlUsesAPrivateIndependentSnapshot() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        val app = controller()
        val dir = context.filesDir.resolve("tailscale")
        val store = dir.resolve("tailscaled.state")
        val checkpoint = dir.resolve("tailscaled.state.before-logout")
        val release = CountDownLatch(1)
        try {
            RecordingNode.statusOverride = """{"statusError":"unavailable"}"""
            app.logoutTailnet()
            drainNodeWork()
            assertTrue(app.settings.tailnetControlLocked)
            assertFalse(checkpoint.exists())
            assertFalse("logout" in RecordingNode.operations)

            RecordingNode.statusOverride = null
            RecordingNode.running = true
            RecordingNode.logoutGate = release
            app.logoutTailnet()
            awaitNode { "logout" in RecordingNode.operations }
            assertEquals(store.readText(), checkpoint.readText())
            assertFalse("Android logout must not require a hard link", Files.isSameFile(store.toPath(), checkpoint.toPath()))
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(checkpoint.toPath())))
            release.countDown()
            drainNodeWork()
            assertFalse(app.settings.tailnetControlLocked)
            assertFalse(checkpoint.exists())
            assertEquals(TailnetState.Off, Tailnet.state)
        } finally { release.countDown(); app.destroy(); Tailnet.stop() }
    }

    @Test fun interruptedCopyIsDiscardedButPublishedCheckpointRestoresBeforeStart() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        val dir = context.filesDir.resolve("tailscale").apply { mkdirs() }
        val store = dir.resolve("tailscaled.state").apply { writeText("signed-in") }
        val pending = dir.resolve("tailscaled.state.before-logout.tmp").apply { writeText("partial") }
        val app = controller()
        try {
            RecordingNode.statusOverride = """{"statusError":"unavailable"}"""
            app.logoutTailnet()
            drainNodeWork()
            assertFalse(pending.exists())
            assertEquals("signed-in", store.readText())
            dir.resolve("tailscaled.state.before-logout").writeText("signed-in")
            store.writeText("signed-out") // Process ended during the destructive native call.
            RecordingNode.statusOverride = null
            RecordingNode.running = true
            app.logoutTailnet()
            drainNodeWork()
            assertFalse(app.settings.tailnetControlLocked)
            assertEquals(1, RecordingNode.operations.count { it == "logout" })
        } finally { app.destroy(); Tailnet.stop() }
    }

    @Test fun uncheckpointableStoreNeverReachesNativeLogout() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        RecordingNode.running = true
        val app = controller()
        val release = CountDownLatch(1)
        RecordingNode.statusGate = release
        try {
            app.logoutTailnet()
            awaitNode { "status" in RecordingNode.operations }
            val dir = context.filesDir.resolve("tailscale")
            val blocker = dir.resolve("tailscaled.state.before-logout.tmp").apply { mkdir() }
            release.countDown()
            drainNodeWork()
            assertFalse("logout" in RecordingNode.operations)
            assertEquals("signed-in", dir.resolve("tailscaled.state").readText())
            assertFalse(dir.resolve("tailscaled.state.before-logout").exists())
            assertTrue(app.settings.tailnetControlLocked)
            assertEquals(TailnetState.Error("Logout failed. Velo couldn't access the saved sign-in."), Tailnet.state)
            assertTrue(blocker.delete())
            app.logoutTailnet()
            drainNodeWork()
            assertFalse(app.settings.tailnetControlLocked)
        } finally { release.countDown(); app.destroy(); Tailnet.stop() }
    }

    @Test fun offlineStartDoesNotAttemptLogoutOrForgetTheSignIn() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        val app = controller()
        RecordingNode.operations.clear()
        RecordingNode.startError = RecordingNode.registrationError
        try {
            app.logoutTailnet()
            awaitNode { Tailnet.state is TailnetState.Error }
            assertEquals("Logout failed. Velo couldn't reach the control server. Check your connection and try again.", (Tailnet.state as TailnetState.Error).message)
            assertEquals(listOf("start", "stop"), RecordingNode.operations.toList())
            assertTrue(Settings(prefs).tailnetControlLocked)
            assertFalse(app.settings.tailnet)
        } finally {
            RecordingNode.startError = null
            app.destroy(); Tailnet.stop()
        }
    }

    @Test fun enabledStartingMustBecomeReadyBeforeCallingDestructiveLogout() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.running = true
        val app = controller()
        try {
            awaitNode { Tailnet.state is TailnetState.Running }
            RecordingNode.operations.clear()
            RecordingNode.startingReads = 1
            RecordingNode.statusOverride = """{"statusError":"${RecordingNode.registrationError}","status":null}"""
            app.logoutTailnet()
            awaitNode { Tailnet.state is TailnetState.Error }
            assertEquals(listOf("status", "status"), RecordingNode.operations.toList())
            assertTrue(app.settings.tailnetControlLocked)
            assertTrue(app.settings.tailnet)
            RecordingNode.statusOverride = null
            app.logoutTailnet()
            awaitNode { !app.settings.tailnetControlLocked }
        } finally { app.destroy(); Tailnet.stop() }
    }

    @Test fun unapprovedMachineCanLogOutWithoutEnablingTheNode() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        RecordingNode.statusOverride = """{"status":{"BackendState":"NeedsMachineAuth"}}"""
        val app = controller()
        try {
            app.logoutTailnet()
            awaitNode { !app.settings.tailnetControlLocked }
            assertEquals(listOf("start", "status", "logout", "stop"), RecordingNode.operations.toList())
            assertEquals(listOf(true), RecordingNode.logoutOnlyStarts.toList())
            assertEquals(TailnetState.Off, Tailnet.state)
            assertFalse(app.settings.tailnet)
        } finally { app.destroy(); Tailnet.stop() }
    }

    private fun showDeviceSettings(app: AppController) {
        val host = AppSettingsHost(app, context)
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
    }

    private fun confirmInSettings() {
        compose.onNodeWithTag("tailscale-log-out-button").performClick()
        compose.onNodeWithText("Log out of Tailscale?").assertExists()
        compose.onAllNodesWithText("Log out").onLast().performClick()
    }

    // A no-op has no native completion event. Drain already-queued work, then its UI posts,
    // without changing the switch/generation (which would cancel the very request under test).
    private fun drainNodeWork() {
        val worker = org.robolectric.util.ReflectionHelpers.getStaticField<java.util.concurrent.ExecutorService>(Tailnet::class.java, "worker")
        worker.submit {}.get(8, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test fun onlyTheLoggingPolicyStoppedNodeMaySendLogout() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        val app = controller()
        try {
            showDeviceSettings(app)
            fun stopped(health: String) = """{"status":{"BackendState":"Stopped","Health":["$health"]}}"""
            RecordingNode.statusOverride = stopped("network unavailable")
            confirmInSettings()
            drainNodeWork()
            assertEquals(listOf("start", "status", "stop"), RecordingNode.operations.toList())
            assertTrue(app.settings.tailnetControlLocked)
            compose.onNodeWithTag("tailscale-node-caption", useUnmergedTree = true)
                .assertTextContains("couldn't reach the control server", substring = true)

            RecordingNode.operations.clear()
            RecordingNode.statusOverride = stopped("The local log is misconfigured: tailnet requires logging to be enabled.")
            confirmInSettings()
            drainNodeWork()
            assertEquals(listOf("start", "status", "logout", "stop"), RecordingNode.operations.toList())
            assertEquals(TailnetState.Off, Tailnet.state)
            assertFalse(app.settings.tailnetControlLocked)
            assertFalse(app.settings.tailnet)
            compose.onNodeWithTag("tailscale-log-out-button").assertDoesNotExist()
        } finally { app.destroy(); Tailnet.stop() }
    }

    @Test fun successfulEnabledLogoutAlsoSatisfiesTheConfirmationAfterSwitchOff() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.running = true
        val app = controller()
        val release = CountDownLatch(1)
        try {
            showDeviceSettings(app)
            awaitNode { Tailnet.state is TailnetState.Running }
            RecordingNode.logoutGate = release
            confirmInSettings()
            awaitNode { "logout" in RecordingNode.operations }
            compose.onNodeWithTag("tailscale-node-row").performClick()
            assertFalse(app.settings.tailnet)
            confirmInSettings()
            release.countDown()
            drainNodeWork()
            assertEquals(listOf(false), RecordingNode.logoutOnlyStarts.toList())
            assertEquals(1, RecordingNode.operations.count { it == "logout" })
            assertFalse(Settings(prefs).tailnetControlLocked)
            assertEquals(TailnetState.Off, Tailnet.state)
            compose.onNodeWithTag("tailscale-log-out-button").assertDoesNotExist()
            compose.onNodeWithTag("tailscale-node-caption", useUnmergedTree = true).assertTextEquals(NodeOffExplanation)
        } finally { release.countDown(); app.destroy(); Tailnet.stop() }
    }

    @Test fun confirmationAfterSwitchOnSupersedesPendingOffConfirmation() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        RecordingNode.running = true
        val releaseStatus = CountDownLatch(1)
        RecordingNode.statusGate = releaseStatus
        val app = controller()
        try {
            app.logoutTailnet()
            awaitNode { "status" in RecordingNode.operations }
            app.setTailnet(true)
            app.logoutTailnet()
            app.logoutTailnet() // A duplicate in this generation, not a third attempt.
            releaseStatus.countDown()
            awaitNode { !app.settings.tailnetControlLocked && Tailnet.state is TailnetState.NeedsLogin }
            assertEquals(1, RecordingNode.operations.count { it == "logout" })
            assertTrue(app.settings.tailnet)
            assertFalse(RecordingNode.logoutOnlyStarts.last())
        } finally { releaseStatus.countDown(); app.destroy(); Tailnet.stop() }
    }

    @Test fun repeatedConfirmationWhileLogoutIsInFlightDoesNotSendAnotherCall() {
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
        RecordingNode.running = true
        val release = CountDownLatch(1)
        RecordingNode.logoutGate = release
        val app = controller()
        try {
            app.logoutTailnet()
            awaitNode { "logout" in RecordingNode.operations }
            app.logoutTailnet()
            release.countDown()
            awaitNode { !app.settings.tailnetControlLocked }
            // Queue an ordinary start as a worker barrier; the duplicate must not even start a node.
            app.setTailnet(true)
            awaitNode { Tailnet.state is TailnetState.NeedsLogin }
            assertEquals(listOf(true, false), RecordingNode.logoutOnlyStarts.toList())
            assertEquals(1, RecordingNode.operations.count { it == "logout" })
        } finally { release.countDown(); app.destroy(); Tailnet.stop() }
    }

    @Test fun aRunningNodeKeepsTheSuffixAndTheJoinTheOfferReads() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.running = true
        RecordingNode.statusOverride = """{"status":{"BackendState":"Running","Self":{"HostName":"phone"},"MagicDNSSuffix":"tailnet.example"}}"""
        val app = controller()
        try {
            awaitNode { Tailnet.state is TailnetState.Running }
            assertEquals("tailnet.example", app.settings.tailnetMagicDnsSuffix)
            assertTrue(app.settings.tailnetEverJoined)
            // Off, then a fresh store: both facts outlive the node and the process.
            compose.runOnIdle { app.setTailnet(false) }
            awaitNode { Tailnet.state is TailnetState.Off }
            val cold = Settings(prefs)
            assertEquals("tailnet.example", cold.tailnetMagicDnsSuffix)
            assertTrue(cold.tailnetEverJoined)
            assertTrue("the suffix stays while the node names none", app.settings.tailnetMagicDnsSuffix == "tailnet.example")
        } finally { app.destroy(); Tailnet.stop() }
    }

    @Test fun settingsOffersLogoutForAKeptLoginEvenWhilePausedOrFailed() {
        val host = FakeSettingsHost(context)
        host.tailnetState = TailnetState.Running("phone", emptyList())
        val pausedHost = object : SettingsHost by host { override val tailnetPaused = true }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(pausedHost) }
            }
        }
        val button = compose.onNodeWithTag("tailscale-log-out-button")
        button.assertDoesNotExist()
        compose.runOnIdle { host.settings.tailnetControl.signedIn() }
        button.assertExists()
        compose.runOnIdle { host.tailnetState = TailnetState.Error("failed") }
        button.assertExists()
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
            RecordingNode.operations.clear()
            old.logoutTailnet()
            awaitNode { "logout" in RecordingNode.operations }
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
        val operations = CopyOnWriteArrayList<String>()
        val logoutOnlyStarts = CopyOnWriteArrayList<Boolean>()
        /** The logs switch each start was given (#787). */
        val sendLogsStarts = CopyOnWriteArrayList<Boolean>()
        const val registrationError = "registration refused: https://hs.example/register/test-secret"
        private var store: File? = null
        private var lostKeys = false
        @JvmStatic @Implementation fun stop() { operations += "stop"; store = null }
        @Volatile var running = false
        @Volatile var startingReads = 0
        @Volatile var startError: String? = null
        /** Every discovery GET (`get200`) the node was asked for, in order. */
        val gets = CopyOnWriteArrayList<String>()
        /** While running, the status lists one online peer with this DNS name (with its trailing dot). */
        @Volatile var onlinePeer: String? = null
        @Volatile var refuseLogout = false
        @Volatile var logoutGate: CountDownLatch? = null
        @Volatile var statusGate: CountDownLatch? = null
        @Volatile var statusOverride: String? = null
        @Volatile var lockStatusOverride: String? = null
        fun reset() {
            starts.clear()
            gets.clear()
            onlinePeer = null
            operations.clear()
            logoutOnlyStarts.clear()
            sendLogsStarts.clear()
            store = null
            lostKeys = false
            running = false
            startingReads = 0
            startError = null
            refuseLogout = false
            logoutGate = null
            statusGate = null
            statusOverride = null
            lockStatusOverride = null
        }
        @JvmStatic @Implementation fun __staticInitializer__() {}
        @JvmStatic @Implementation fun start(dir: String, hostname: String, controlUrl: String, logoutOnly: Boolean, sendLogs: Boolean): String? {
            operations += "start"
            starts += Triple(dir, hostname, controlUrl)
            logoutOnlyStarts += logoutOnly
            sendLogsStarts += sendLogs
            if (startError == null) {
                store = File(dir, "tailscaled.state").apply {
                    parentFile!!.mkdirs()
                    if (!exists()) writeText("signed-in")
                }
                lostKeys = store!!.readText() != "signed-in"
            }
            return startError
        }
        @JvmStatic @Implementation fun logout(): String? {
            operations += "logout"
            if (logoutGate?.await(8, TimeUnit.SECONDS) == false) return "test logout timed out"
            if (lostKeys) return "no key"
            // Model FileStore's atomic replacement, including local mutation on call failure.
            val file = checkNotNull(store)
            val replacement = File(file.parentFile, "state.tmp").apply { writeText("signed-out") }
            Files.move(replacement.toPath(), file.toPath(), ATOMIC_MOVE)
            lostKeys = true
            if (refuseLogout) return registrationError
            running = false
            return null
        }
        @JvmStatic @Implementation fun statusJson(): String {
            operations += "status"
            if (store == null) return "{}"
            check(statusGate?.await(8, TimeUnit.SECONDS) != false)
            if (startingReads > 0) {
                startingReads--
                return """{"status":{"BackendState":"Starting"}}"""
            }
            statusOverride?.let { return it }
            if (running && !lostKeys) {
                val peer = onlinePeer ?: return """{"status":{"BackendState":"Running","Self":{"HostName":"phone"}}}"""
                return """{"status":{"BackendState":"Running","Self":{"HostName":"phone"},"Peer":{"peer":{"HostName":"peer","DNSName":"$peer","Online":true}}}}"""
            }
            val origin = starts.last().third.ifEmpty { "https://login.tailscale.com" }
            return """{"status":{"BackendState":"NeedsLogin","AuthURL":"$origin/register/sample"}}"""
        }
        @JvmStatic @Implementation fun lockStatusJson(): String? {
            operations += "lockStatus"
            return if (store == null) null else lockStatusOverride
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
