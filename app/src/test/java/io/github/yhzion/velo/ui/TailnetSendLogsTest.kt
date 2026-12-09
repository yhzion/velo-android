package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ConnectionFailure
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.NeedsLogsReason
import io.github.yhzion.velo.SendLogsExplanation
import io.github.yhzion.velo.SendLogsTurnOnNote
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ShadowSshNative
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The "Send logs to Tailscale" switch (#787): off until the person turns it on, kept on the phone, given to the native
 * start, and turning it starts the node again. Where the tailnet requires logs, the start screen's card, the row in
 * Settings and the pairing screen offer Turn on, and only there. The controller, the preferences and the worker are
 * the app's; only JNI is replaced ([RecordingNode]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [RecordingNode::class, ShadowVeloCore::class, ShadowSshNative::class], instrumentedPackages = [CorePackage])
class TailnetSendLogsTest {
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

    /** The status of a node the control server stopped for its logging policy, as `tailscale status --json` says it. */
    private val stoppedForLogging =
        """{"status":{"BackendState":"Stopped","Health":["The local log is misconfigured: tailnet requires logging to be enabled."]}}"""
    private val unreachable = ConnectionFailure("unreachable", "could not reach the server")

    private fun settingsPage(app: AppController) {
        val host = AppSettingsHost(app, context)
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
    }

    private fun end(app: AppController) = compose.runOnIdle { app.destroy(); Tailnet.stop() }

    /** Fails, saying [why], while a node with [tag] is on screen. */
    private fun absent(tag: String, why: String) =
        assertFalse("$why: a node with the tag $tag is on screen", compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())

    @Test fun theSwitchIsOffUntilTurnedOnAndThenKeptOnThePhone() {
        prefs.edit().putBoolean("tailnet", true).apply()
        val app = controller()
        try {
            awaitNode { RecordingNode.starts.size == 1 && Tailnet.state is TailnetState.NeedsLogin }
            // Off: the node starts as it always did, and sends nothing.
            assertFalse(app.settings.tailnetSendLogs)
            assertEquals(listOf(false), RecordingNode.sendLogsStarts.toList())

            compose.runOnIdle { app.setTailnetSendLogs(true) }
            // The choice is on the phone, for a store opened again, and reaches the start.
            assertTrue(prefs.getBoolean("tailnetSendLogs", false))
            assertTrue(Settings(prefs).tailnetSendLogs)
            awaitNode { RecordingNode.starts.size == 2 }
            assertEquals(listOf(false, true), RecordingNode.sendLogsStarts.toList())

            compose.runOnIdle { app.setTailnetSendLogs(false) }
            assertFalse(Settings(prefs).tailnetSendLogs)
            awaitNode { RecordingNode.starts.size == 3 }
            assertEquals(listOf(false, true, false), RecordingNode.sendLogsStarts.toList())
        } finally { end(app) }
    }

    @Test fun aNodeStartedAgainAfterTheAppRestartsGetsTheSavedSwitch() {
        prefs.edit().putBoolean("tailnet", true).putBoolean("tailnetSendLogs", true).apply()
        val app = controller()
        try {
            awaitNode { RecordingNode.starts.size == 1 }
            assertTrue(app.settings.tailnetSendLogs)
            assertEquals(listOf(true), RecordingNode.sendLogsStarts.toList())
        } finally { end(app) }
    }

    @Test fun aFreshInstallSendsNoLogs() {
        val app = controller()
        try {
            assertFalse(app.settings.tailnetSendLogs)
            assertFalse(Settings(prefs).tailnetSendLogs)
        } finally { end(app) }
    }

    @Test fun turningTheSwitchEitherWayStartsTheRunningNodeAgainAndKeepsItsSignIn() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.running = true
        val app = controller()
        try {
            awaitNode { Tailnet.state is TailnetState.Running && app.settings.tailnetControlLocked }
            val started = RecordingNode.starts.toList()
            // As a rename does: the node starts again at once, under the same directory, name and control server.
            compose.runOnIdle {
                app.setTailnetSendLogs(true)
                assertEquals(TailnetState.Starting, Tailnet.state)
            }
            awaitNode { RecordingNode.starts.size == 2 && Tailnet.state is TailnetState.Running }
            assertEquals(started, RecordingNode.starts.take(1).toList())
            assertEquals(started.last(), RecordingNode.starts.last())
            assertEquals(listOf(false, true), RecordingNode.sendLogsStarts.toList())

            compose.runOnIdle {
                app.setTailnetSendLogs(false)
                assertEquals(TailnetState.Starting, Tailnet.state)
            }
            awaitNode { RecordingNode.starts.size == 3 && Tailnet.state is TailnetState.Running }
            assertEquals(listOf(false, true, false), RecordingNode.sendLogsStarts.toList())
            // The sign-in stays: no logout was asked for, and the node is on the tailnet as before.
            assertFalse("logout" in RecordingNode.operations)
            assertTrue(app.settings.tailnetControlLocked)
        } finally { end(app) }
    }

    @Test fun turningTheSwitchOnSwitchesAnOffNodeOnAndStartsIt() {
        val app = controller()
        try {
            assertEquals(TailnetState.Off, Tailnet.state)
            compose.runOnIdle { app.setTailnetSendLogs(true) }
            // The switch is the node's, so turning it means running the node, as a log in does.
            assertTrue(app.settings.tailnet)
            assertTrue(prefs.getBoolean("tailnet", false))
            awaitNode { RecordingNode.starts.size == 1 && Tailnet.state is TailnetState.NeedsLogin }
            assertEquals(listOf(true), RecordingNode.sendLogsStarts.toList())
        } finally { end(app) }
    }

    @Test fun turningTheSwitchOffWhileTheNodeIsOffLeavesTheNodeOff() {
        val app = controller()
        try {
            // The switch is saved where the next start reads it, and the node stays off: only turning it on starts one.
            assertFalse(app.settings.tailnet)
            compose.runOnIdle { app.setTailnetSendLogs(false) }
            assertFalse(app.settings.tailnet)
            assertFalse(prefs.getBoolean("tailnet", false))
            assertEquals(TailnetState.Off, Tailnet.state)
            compose.runOnIdle { shadowOf(Looper.getMainLooper()).idle() }
            assertEquals(emptyList<Boolean>(), RecordingNode.sendLogsStarts.toList())
        } finally { end(app) }
    }

    @Test fun theSwitchIsOnThePageBeforeTheFirstLoginUnderTheControlServersRowAndSaysWhatItMeans() {
        val host = FakeSettingsHost(context)
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
        // Signed out, node off: the switch is there, under the sign-in action that holds the control server's row.
        assertFalse(host.settings.tailnetControlLocked)
        compose.onNodeWithTag("tailscale-send-logs-label", useUnmergedTree = true).assertTextEquals("Send logs to Tailscale")
        compose.onNodeWithTag("tailscale-send-logs-caption", useUnmergedTree = true).assertTextEquals(SendLogsExplanation)
        assertTrue(
            "the switch is under the control server's row",
            compose.onNodeWithTag("tailscale-send-logs-row").getBoundsInRoot().top >= compose.onNodeWithTag("tailscale-advanced-row").getBoundsInRoot().bottom,
        )
        assertTrue(
            "the switch is under the node's own",
            compose.onNodeWithTag("tailscale-send-logs-row").getBoundsInRoot().top >= compose.onNodeWithTag("tailscale-node-row").getBoundsInRoot().bottom,
        )
        compose.onNodeWithTag("tailscale-send-logs-row").assertIsOff()
        compose.onNodeWithTag("tailscale-send-logs-row").performClick()
        assertEquals(listOf(true), host.turns.toList())
    }

    @Test fun theSettingsRowOffersTurnOnOnlyWhileTheNodeNeedsLogs() {
        val base = FakeSettingsHost(context)
        // The page follows a state Compose reads: the fake's own `tailnetState` is a plain var, and would draw nothing anew.
        var shown by mutableStateOf<TailnetState>(TailnetState.Off)
        compose.setContent {
            val host = remember(shown) { object : SettingsHost by base { override val tailnetState = shown } }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
        val turnOn = compose.onNodeWithTag("tailscale-send-logs-turn-on")
        for (state in listOf(TailnetState.Off, TailnetState.Starting, TailnetState.NeedsLogin("https://login.example/a"), TailnetState.LoggedOut,
            TailnetState.Error("the node is stopped"), TailnetState.Running("phone", emptyList()))) {
            compose.runOnIdle { shown = state }
            absent("tailscale-send-logs-turn-on", "$state offers no Turn on")
        }
        compose.runOnIdle { shown = TailnetState.NeedsLogs }
        compose.onNodeWithTag("tailscale-needs-logs-text", useUnmergedTree = true).assertTextEquals(NeedsLogsReason)
        turnOn.performClick()
        assertEquals(listOf(true), base.turns.toList())
    }

    @Test fun turnOnInTheSettingsRowTurnsTheSwitchOnAndStartsTheNodeAgain() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = stoppedForLogging
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.NeedsLogs && RecordingNode.starts.size == 1 }
            settingsPage(app)
            compose.onNodeWithTag("tailscale-send-logs-row").assertIsOff()
            compose.onNodeWithTag("tailscale-send-logs-turn-on").performClick()
            awaitNode { RecordingNode.starts.size == 2 }
            assertTrue(app.settings.tailnetSendLogs)
            assertTrue(prefs.getBoolean("tailnetSendLogs", false))
            assertEquals(listOf(false, true), RecordingNode.sendLogsStarts.toList())
            assertEquals(RecordingNode.starts.first(), RecordingNode.starts.last())
            compose.onNodeWithTag("tailscale-send-logs-row").assertIsOn()
        } finally { RecordingNode.statusOverride = null; end(app) }
    }

    @Test fun theNeedsLogsCardOffersTurnOnOnlyThere() {
        var turnedOn = 0
        fun model(step: StartStep) = StartCardModel(
            step = step, waitingFor = null, unopened = null, connectedAs = null, found = emptyList(), note = FoundNote.None,
            searching = false, logIn = {}, reopenLoginPage = {}, tryAgain = {}, turnOnLogs = { turnedOn++ }, searchAgain = {},
            connect = {}, getRex = { true },
        )
        var current by mutableStateOf(model(StartStep.LogIn(null)))
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(size = UiSize.Medium) { StartScreenBody(current, onAddByQr = {}, onSettings = {}) }
            }
        }
        val button = compose.onNodeWithTag("tailscale-send-logs-button")
        for (step in listOf(StartStep.LogIn(null), StartStep.LogIn("https://login.example/a"), StartStep.Starting, StartStep.Failed("network error"), StartStep.Found)) {
            compose.runOnIdle { current = model(step) }
            absent("tailscale-send-logs-button", "$step offers no Turn on")
        }
        compose.runOnIdle { current = model(StartStep.NeedsLogs) }
        // The card says what is the matter and what Turn on does.
        compose.onNodeWithTag("tailscale-needs-logs-sheet-text", useUnmergedTree = true).assertTextEquals(NeedsLogsReason)
        compose.onNodeWithTag("tailscale-send-logs-note", useUnmergedTree = true).assertTextEquals(SendLogsTurnOnNote)
        button.performClick()
        assertEquals(1, turnedOn)
    }

    @Test fun turnOnOnTheStartScreensCardTurnsTheSwitchOnAndStartsTheNodeAgain() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = stoppedForLogging
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.NeedsLogs && RecordingNode.starts.size == 1 }
            // The real screen, whose card's Turn on goes to the controller (#787): its own model in the test above only
            // says the button is there in that state.
            compose.setContent { VeloTheme(size = UiSize.Medium) { StartScreen(app, onAddByQr = {}, onSettings = {}) } }
            compose.onNodeWithTag("tailscale-send-logs-button").performClick()
            assertTrue(app.settings.tailnetSendLogs)
            awaitNode { RecordingNode.starts.size == 2 }
            assertEquals(listOf(false, true), RecordingNode.sendLogsStarts.toList())
            assertEquals(RecordingNode.starts.first(), RecordingNode.starts.last())
        } finally { RecordingNode.statusOverride = null; end(app) }
    }

    @Test fun pairingOffersTurnOnWhileTheTailnetRequiresLogsAndGoesOnWhenTheNodeRuns() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = stoppedForLogging
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.NeedsLogs && RecordingNode.starts.size == 1 }
            val remote = "https://fixture.example.ts.net"
            assertNull(app.pairRemote("", remote))
            val target = checkNotNull(app.savedConnection(checkNotNull(app.pairingRemoteId)))
            target.onError(unreachable.code, unreachable.text, "")
            compose.setContent { VeloTheme(size = UiSize.Medium) { PairingConnection(app, target, app::finishPairing) } }
            // A login would be turned away again: the way out is Turn on, and it turns the switch on and restarts the node.
            compose.onNodeWithText("Log in to Tailscale").assertDoesNotExist()
            // The host is a name a tailnet reaches: only NeedsLogs keeps the login from being offered (#794).
            assertFalse(pairingOffersLogin(unreachable, TailnetState.NeedsLogs, "fixture.example.ts.net", "", false))
            compose.onNodeWithTag("pairing-send-logs-button").performClick()
            assertTrue(app.settings.tailnetSendLogs)
            awaitNode { RecordingNode.starts.size == 2 }
            assertEquals(listOf(false, true), RecordingNode.sendLogsStarts.toList())

            // The node runs with its sign-in kept: the pairing goes on by itself, as it does after a login.
            RecordingNode.running = true
            RecordingNode.statusOverride = null
            awaitNode { Tailnet.state is TailnetState.Running }
            compose.runOnIdle { target.publish(UiState(status = "connected")) }
            compose.waitForIdle()
            assertNull(app.pairingRemoteId)
            assertEquals(remote, app.active?.url)
        } finally { RecordingNode.statusOverride = null; end(app) }
    }

    @Test fun turnOnOnThePairScreenOpensTheScannedHostEvenWhenAnotherHostWasActive() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = stoppedForLogging
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.NeedsLogs && RecordingNode.starts.size == 1 }
            val remote = "https://fixture.example.ts.net"
            val other = "https://first.example.ts.net"
            // Another host is the active one: the scanned host is saved, and is not the one drawn.
            app.addRemote("First", other)
            assertNull(app.pairRemote("", remote))
            val target = checkNotNull(app.savedConnection(checkNotNull(app.pairingRemoteId)))
            target.onError(unreachable.code, unreachable.text, "")
            compose.setContent { VeloTheme(size = UiSize.Medium) { PairingConnection(app, target, app::finishPairing) } }
            compose.onNodeWithTag("pairing-send-logs-button").performClick()
            assertTrue(app.settings.tailnetSendLogs)
            awaitNode { RecordingNode.sendLogsStarts.size == 2 }
            assertEquals(listOf(false, true), RecordingNode.sendLogsStarts.toList())
            assertEquals(other, app.active?.url)

            // The node runs and the scanned host connects: Turn on was asked for on this screen to reach that host, so
            // it is opened, as after a login (#787).
            RecordingNode.running = true
            RecordingNode.statusOverride = null
            awaitNode { Tailnet.state is TailnetState.Running }
            compose.runOnIdle { target.publish(UiState(status = "connected")) }
            compose.waitForIdle()
            assertEquals(remote, app.active?.url)
            assertNull(app.pairingRemoteId)
            assertEquals(2, app.saved.size)
        } finally { RecordingNode.statusOverride = null; end(app) }
    }

    @Test fun pairingOffersNoTurnOnWhileTheTailnetRequiresNoLogs() {
        val app = controller()
        try {
            assertEquals(TailnetState.Off, Tailnet.state)
            assertNull(app.pairRemote("", "https://fixture.example.ts.net"))
            val target = checkNotNull(app.savedConnection(checkNotNull(app.pairingRemoteId)))
            target.onError(unreachable.code, unreachable.text, "")
            compose.setContent { VeloTheme(size = UiSize.Medium) { PairingConnection(app, target, app::finishPairing) } }
            compose.onNodeWithTag("pairing-send-logs-button").assertDoesNotExist()
            compose.onNodeWithText("Log in to Tailscale").assertExists()
        } finally { end(app) }
    }
}
