package io.github.yhzion.velo.ui

import android.app.Application
import android.content.ClipboardManager
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipboardManager as ComposeClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import android.view.View
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ConnectionFailure
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.ShadowSshNative
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetConnection
import io.github.yhzion.velo.TailnetRelay
import io.github.yhzion.velo.TailnetStep
import io.github.yhzion.velo.TailnetUdp
import io.github.yhzion.velo.TailnetLockedOutHealth
import io.github.yhzion.velo.TailnetLockedOutKeyUnknown
import io.github.yhzion.velo.TailnetLockedOutReason
import io.github.yhzion.velo.TailnetLockedOutSummary
import io.github.yhzion.velo.TailnetLockedOutTitle
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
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
 * Tailnet Lock lockout UI and wiring (#889, #902): Settings › Remotes › Tailscale, the start and
 * pairing sign-in cards, and Add Remote's one-line warning that opens the same lockout block. Each
 * surface shows `tailscale lock sign <node-key> <rotation-key>` when both keys are known, falls
 * back to `tailscale lock sign <node-key>` when the rotation key is unknown or unreadable (or says
 * the node key is not known yet when empty), offers a Copy command button, and persists neither the
 * lockout nor the keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [RecordingNode::class, ShadowVeloCore::class, ShadowSshNative::class], instrumentedPackages = [CorePackage])
class TailnetLockTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = context.getSharedPreferences("velo", Application.MODE_PRIVATE)
    private fun controller() = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())

    private val nodeKey = "nodekey:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val rotationKey = "tlpub:fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
    private val expectedCommand = "tailscale lock sign $nodeKey"
    private val expectedTwoArgCommand = "tailscale lock sign $nodeKey $rotationKey"
    private val lockStatusWithRotation = """{"node_key":"$nodeKey","public_key":"$rotationKey"}"""
    private val lockedStatus = """{"status":{"BackendState":"Running","TailscaleIPs":["100.64.0.9"],"Health":["$TailnetLockedOutHealth"],""" +
        """"Self":{"HostName":"velo-phone","DNSName":"velo-phone.tailnet.example.","PublicKey":"$nodeKey"}}}"""
    private val signedStatus = """{"status":{"BackendState":"Running","TailscaleIPs":["100.64.0.9"],"Health":[],""" +
        """"Self":{"HostName":"velo-phone","DNSName":"velo-phone.tailnet.example.","PublicKey":"$nodeKey"}}}"""

    /** Compose clipboard double recording every copied string. */
    private class RecordingClipboard : ComposeClipboardManager {
        var copied: AnnotatedString? = null
        override fun setText(annotatedString: AnnotatedString) { copied = annotatedString }
        override fun getText(): AnnotatedString? = copied
    }

    @Before fun resetRecording() = RecordingNode.reset()

    private fun awaitNode(timeoutMs: Long = 8_000, done: () -> Boolean) {
        compose.waitUntil(timeoutMs) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            done()
        }
    }

    private fun end(app: AppController) = compose.runOnIdle { app.destroy(); Tailnet.stop() }

    private fun absent(tag: String, why: String) =
        assertFalse("$why: a node with tag $tag is on screen", compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())

    @Test fun settingsShowsTheLockoutBlockCommandAndCopiesToTheClipboard() {
        val base = FakeSettingsHost(context)
        val clipboard = RecordingClipboard()
        var shown by mutableStateOf<TailnetState>(TailnetState.Off)
        compose.setContent {
            val host = remember(shown) { object : SettingsHost by base { override val tailnetState = shown } }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalClipboardManager provides clipboard) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
        // Only LockedOut shows the Tailnet Lock block.
        for (state in listOf(
            TailnetState.Off, TailnetState.Starting, TailnetState.NeedsLogs,
            TailnetState.NeedsLogin("https://login.example/a"), TailnetState.LoggedOut,
            TailnetState.Error("waiting for the tailnet admin to approve this device"),
            TailnetState.Running("phone", emptyList()),
        )) {
            compose.runOnIdle { shown = state }
            absent("tailscale-locked-out", "$state must not show the lockout block")
        }

        compose.runOnIdle { shown = TailnetState.LockedOut(nodeKey) }
        compose.onNode(hasParent(hasTestTag("tailscale-state-chip")) and hasText("Locked out"), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tailscale-locked-out-title", useUnmergedTree = true).assertTextEquals(TailnetLockedOutTitle)
        compose.onNodeWithTag("tailscale-locked-out-text", useUnmergedTree = true).assertTextEquals(TailnetLockedOutReason)
        compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedCommand)
        absent("login-button", "a locked-out node offers no sign-in button")

        assertNull(clipboard.copied)
        compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
        assertEquals(expectedCommand, clipboard.copied?.text)

        // With the rotation key known, the block shows the two-argument CLI command and copies the whole line.
        compose.runOnIdle { shown = TailnetState.LockedOut(nodeKey, rotationKey) }
        compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)
        compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
        assertEquals(expectedTwoArgCommand, clipboard.copied?.text)
    }

    @Test fun settingsShowsKeyNotKnownYetAndNoBrokenCommandWhenTheKeyIsEmpty() {
        val base = FakeSettingsHost(context)
        val clipboard = RecordingClipboard()
        val host = object : SettingsHost by base { override val tailnetState: TailnetState = TailnetState.LockedOut("") }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalClipboardManager provides clipboard) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
        compose.onNodeWithTag("tailscale-locked-out-title", useUnmergedTree = true).assertTextEquals(TailnetLockedOutTitle)
        compose.onNodeWithTag("tailscale-locked-out-text", useUnmergedTree = true).assertTextEquals(TailnetLockedOutReason)
        compose.onNodeWithTag("tailscale-locked-out-key-unknown", useUnmergedTree = true).assertTextEquals(TailnetLockedOutKeyUnknown)
        absent("tailscale-locked-out-command", "an empty key must not render a broken sign command")
        absent("tailscale-locked-out-copy", "an empty key must not offer Copy command")
        compose.onNodeWithText("tailscale lock sign", substring = true).assertDoesNotExist()
    }

    @Test fun signInSheetShowsTheLockoutBlockInsteadOfTheSignInButton() {
        val clipboard = RecordingClipboard()
        fun model(step: StartStep) = StartCardModel(
            step = step, waitingFor = null, unopened = null, connectedAs = null, found = emptyList(), note = FoundNote.None,
            searching = false, logIn = {}, reopenLoginPage = {}, tryAgain = {}, searchAgain = {}, connect = {}, getRex = { true },
        )
        var current by mutableStateOf(model(StartStep.LogIn(null)))
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalClipboardManager provides clipboard) {
                VeloTheme(UiSize.Medium) { StartScreenBody(current, onAddByQr = {}, onSettings = {}) }
            }
        }
        compose.onNodeWithTag("login-button").assertExists()
        absent("tailscale-locked-out", "LogIn shows the sign-in button, not the lockout block")

        compose.runOnIdle { current = model(StartStep.LockedOut(nodeKey)) }
        absent("login-button", "LockedOut replaces the sign-in button")
        compose.onNodeWithTag("tailscale-locked-out-title", useUnmergedTree = true).assertTextEquals(TailnetLockedOutTitle)
        compose.onNodeWithTag("tailscale-locked-out-text", useUnmergedTree = true).assertTextEquals(TailnetLockedOutReason)
        compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedCommand)
        compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
        assertEquals(expectedCommand, clipboard.copied?.text)

        compose.runOnIdle { current = model(StartStep.LockedOut(nodeKey, rotationKey)) }
        compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)
        compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
        assertEquals(expectedTwoArgCommand, clipboard.copied?.text)

        // Empty key on the sign-in sheet says the key is not known yet and renders no broken command.
        compose.runOnIdle { current = model(StartStep.LockedOut("")) }
        absent("login-button", "LockedOut with an empty key still replaces the sign-in button")
        compose.onNodeWithTag("tailscale-locked-out-key-unknown", useUnmergedTree = true).assertTextEquals(TailnetLockedOutKeyUnknown)
        absent("tailscale-locked-out-command", "an empty key renders no broken command")
        absent("tailscale-locked-out-copy", "an empty key offers no Copy command")
    }

    @Test fun addRemoteShowsTheOneLineWarningOnlyForALockedNodeAndOpensTheLockoutBlock() {
        val clipboard = RecordingClipboard()
        var tailnetState by mutableStateOf<TailnetState>(TailnetState.Running("phone", listOf("100.64.0.9")))
        compose.setContent {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                VeloTheme(UiSize.Medium) {
                    AddRemoteDialog(
                        add = { _, _, _ -> null },
                        onDismiss = {},
                        address = "https://studio.example.ts.net",
                        saved = emptyList(),
                        tailnetState = tailnetState,
                    )
                }
            }
        }
        for (state in listOf(
            TailnetState.Running("phone", listOf("100.64.0.9")),
            TailnetState.Off,
            TailnetState.Starting,
            TailnetState.NeedsLogs,
            TailnetState.NeedsLogin("https://login.example/a"),
            TailnetState.LoggedOut,
            TailnetState.Error("waiting for the tailnet admin to approve this device"),
        )) {
            compose.runOnIdle { tailnetState = state }
            absent("add-remote-locked-out-warning", "$state must not show the lockout warning in Add Remote")
        }

        compose.runOnIdle { tailnetState = TailnetState.LockedOut(nodeKey) }
        val warning = compose.onNodeWithTag("add-remote-locked-out-warning")
        warning.assertExists()
        compose.onNodeWithText(TailnetLockedOutSummary).assertExists()
        // The warning sits above the dialog's Label and Address fields.
        assertTrue(
            "the warning sits above the Label row",
            warning.getBoundsInRoot().bottom <= compose.onNodeWithTag("add-remote-label-field").getBoundsInRoot().top,
        )
        // Collapsed until tapped.
        absent("add-remote-locked-out", "the lockout block opens only when the warning is tapped")

        warning.performClick()
        compose.onNodeWithTag("add-remote-locked-out-title", useUnmergedTree = true).assertTextEquals(TailnetLockedOutTitle)
        compose.onNodeWithTag("add-remote-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedCommand)
        compose.onNodeWithTag("add-remote-locked-out-copy").performClick()
        assertEquals(expectedCommand, clipboard.copied?.text)

        // With the rotation key known, Add Remote's expanded block shows and copies the two-argument command.
        compose.runOnIdle { tailnetState = TailnetState.LockedOut(nodeKey, rotationKey) }
        compose.onNodeWithTag("add-remote-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)
        compose.onNodeWithTag("add-remote-locked-out-copy").performClick()
        assertEquals(expectedTwoArgCommand, clipboard.copied?.text)

        // Empty node key inside Add Remote shows the "not known yet" sentence with no broken command.
        compose.runOnIdle { tailnetState = TailnetState.LockedOut("") }
        compose.onNodeWithTag("add-remote-locked-out-key-unknown", useUnmergedTree = true).assertTextEquals(TailnetLockedOutKeyUnknown)
        absent("add-remote-locked-out-command", "an empty key renders no broken command in Add Remote")
        absent("add-remote-locked-out-copy", "an empty key offers no Copy command in Add Remote")
        // When the node unlocks, the warning and expanded block both disappear.
        compose.runOnIdle { tailnetState = TailnetState.Running("phone", listOf("100.64.0.9")) }
        absent("add-remote-locked-out-warning", "unlocked node hides the warning")
        absent("add-remote-locked-out", "unlocked node hides the expanded block")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun settingsAndAddRemoteLockoutBlocksSayNothingTwiceToAScreenReader() {
        val otherWarning = "This is an unstable version of Tailscale meant for testing and development purposes."
        val lockedConnection = TailnetConnection(
            step = TailnetStep.Contacting,
            relay = TailnetRelay.None,
            visible = 0,
            udp = TailnetUdp.Unknown,
            warnings = listOf(TailnetLockedOutHealth, otherWarning),
            cantConnect = TailnetLockedOutReason,
        )
        val base = FakeSettingsHost(context).apply {
            settings.saveTailnet(true)
            tailnetConnection = lockedConnection
        }
        val host = object : SettingsHost by base { override val tailnetState: TailnetState = TailnetState.LockedOut(nodeKey) }
        var mode by mutableStateOf("settings")
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                androidx.compose.foundation.layout.Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    VeloTheme(UiSize.Medium) {
                        if (mode == "settings") DeviceSettings(host)
                        else AddRemoteDialog(add = { _, _, _ -> null }, onDismiss = {}, saved = emptyList(), tailnetState = TailnetState.LockedOut(nodeKey))
                    }
                }
            }
        }
        fun checkSpeech(label: String) {
            compose.waitForIdle()
            val stops = compose.runOnIdle { Speech.focusableNodes(view).filter { it.second.isNotEmpty() } }
            for ((info, parts) in stops) {
                assertFalse("$label: ${info.viewIdResourceName} said twice: $parts", Speech.saysTwice(parts))
            }
            for ((a, b) in stops.zipWithNext()) {
                assertFalse(
                    "$label: repeated between ${a.first.viewIdResourceName}(${a.second}) and ${b.first.viewIdResourceName}(${b.second})",
                    Speech.repeatsNeighbour(a.second, b.second),
                )
            }
        }
        checkSpeech("settings")
        // Raw Tailnet Lock health text is filtered out of Connection while the lockout block says it; other warnings stay.
        compose.onNodeWithText(TailnetLockedOutHealth).assertDoesNotExist()
        compose.onNodeWithTag("tailscale-connection-warning-1", useUnmergedTree = true).assertTextEquals(otherWarning)
        compose.runOnIdle { mode = "add-remote" }
        checkSpeech("add-remote-collapsed")
        compose.onNodeWithTag("add-remote-locked-out-warning").performClick()
        checkSpeech("add-remote-expanded")
    }

    @Test fun lockedNodeMovesToRunningOnceSignedCopiesThroughAndroidClipboardAndPersistsNeitherLockNorKey() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = lockedStatus
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey) }
            // The sign-in itself is recorded so Log out and the control-server lock rule keep working,
            // while neither the lockout state nor the node key is persisted.
            assertTrue(app.settings.tailnetControlLocked)
            assertFalse(prefs.getBoolean("tailnetRan", false))
            assertFalse(prefs.all.values.any { nodeKey in it.toString() })
            assertFalse(prefs.all.keys.any { "lockedout" in it.lowercase() || "nodekey" in it.lowercase() })

            val host = AppSettingsHost(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedCommand)
            compose.onNodeWithTag("tailscale-log-out-button").assertExists()
            compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
            val androidClipboard = context.getSystemService(ClipboardManager::class.java)
            assertEquals(expectedCommand, androidClipboard?.primaryClip?.getItemAt(0)?.text?.toString())

            // Once signed on a trusted device, the next poll moves the node to Running and clears the block.
            RecordingNode.statusOverride = signedStatus
            awaitNode { Tailnet.state is TailnetState.Running }
            absent("tailscale-locked-out", "signed node no longer shows the lockout block")
        } finally {
            RecordingNode.statusOverride = null
            end(app)
        }
    }

    @Test fun lockedNodeReadsRotationKeyFromLockStatusAndCopiesTwoArgCommandWithoutPersistingIt() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = lockedStatus
        RecordingNode.lockStatusOverride = lockStatusWithRotation
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey, rotationKey) }
            assertTrue("lockStatusJson must be read while locked out", "lockStatus" in RecordingNode.operations)
            assertFalse(prefs.all.values.any { rotationKey in it.toString() })
            assertFalse(prefs.all.values.any { nodeKey in it.toString() })

            val host = AppSettingsHost(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)
            compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
            val androidClipboard = context.getSystemService(ClipboardManager::class.java)
            assertEquals(expectedTwoArgCommand, androidClipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        } finally {
            RecordingNode.statusOverride = null
            RecordingNode.lockStatusOverride = null
            end(app)
        }
    }

    @Test fun failedLockStatusReadFallsBackToOneArgumentWithoutShowingAnError() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = lockedStatus
        RecordingNode.lockStatusOverride = null
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey, "") && "lockStatus" in RecordingNode.operations }
            val host = AppSettingsHost(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            // Falls back cleanly to the one-argument command with no Error state or error caption.
            compose.onNode(hasParent(hasTestTag("tailscale-state-chip")) and hasText("Locked out"), useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedCommand)
            compose.onNodeWithText("Error", substring = true).assertDoesNotExist()
            compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
            val androidClipboard = context.getSystemService(ClipboardManager::class.java)
            assertEquals(expectedCommand, androidClipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        } finally {
            RecordingNode.statusOverride = null
            RecordingNode.lockStatusOverride = null
            end(app)
        }
    }

    @Test fun runningNodeNeverReadsTailnetLockStatus() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = signedStatus
        RecordingNode.lockStatusOverride = lockStatusWithRotation
        val app = controller()
        try {
            awaitNode { Tailnet.state is TailnetState.Running }
            assertFalse("lockStatusJson must only be read while LockedOut", "lockStatus" in RecordingNode.operations)
        } finally {
            RecordingNode.statusOverride = null
            RecordingNode.lockStatusOverride = null
            end(app)
        }
    }

    @Test fun allZeroSelfPublicKeyUsesLockStatusNodeKeyOrShowsKeyNotKnownYet() {
        val zeroKey = "nodekey:" + "0".repeat(64)
        val zeroSelfStatus = """{"status":{"BackendState":"Running","TailscaleIPs":["100.64.0.9"],"Health":["$TailnetLockedOutHealth"],""" +
            """"Self":{"HostName":"velo-phone","DNSName":"velo-phone.tailnet.example.","PublicKey":"$zeroKey"}}}"""
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = zeroSelfStatus
        RecordingNode.lockStatusOverride = """{"node_key":"","public_key":"$rotationKey"}"""
        val app = controller()
        try {
            // Neither Self.PublicKey (all zeros) nor tka/status has a real node key -> "not known yet" and no command.
            awaitNode { Tailnet.state == TailnetState.LockedOut("", rotationKey) }
            val host = AppSettingsHost(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            compose.onNodeWithTag("tailscale-locked-out-key-unknown", useUnmergedTree = true).assertTextEquals(TailnetLockedOutKeyUnknown)
            absent("tailscale-locked-out-command", "all-zero node key must not render a broken command")
            absent("tailscale-locked-out-copy", "all-zero node key must not offer Copy command")

            // Once tka/status reports the real node key, it replaces the all-zero Self.PublicKey.
            RecordingNode.lockStatusOverride = lockStatusWithRotation
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey, rotationKey) }
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)
        } finally {
            RecordingNode.statusOverride = null
            RecordingNode.lockStatusOverride = null
            end(app)
        }
    }

    @Test fun transientFailedLockStatusReadKeepsRotationKeyAndDropsItWhenNodeKeyChanges() {
        val rotatedNodeKey = "nodekey:1111111111111111111111111111111111111111111111111111111111111111"
        val rotatedStatus = """{"status":{"BackendState":"Running","TailscaleIPs":["100.64.0.9"],"Health":["$TailnetLockedOutHealth"],""" +
            """"Self":{"HostName":"velo-phone","DNSName":"velo-phone.tailnet.example.","PublicKey":"$rotatedNodeKey"}}}"""
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = lockedStatus
        RecordingNode.lockStatusOverride = lockStatusWithRotation
        val app = controller()
        try {
            // 1. Good read populates both keys.
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey, rotationKey) }
            val host = AppSettingsHost(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)

            // 2. Transient failed read on the next poll with the same node key keeps the rotation key.
            val readsBeforeFail = RecordingNode.operations.count { it == "lockStatus" }
            RecordingNode.lockStatusOverride = null
            fun drainWorker() {
                val worker = org.robolectric.util.ReflectionHelpers.getStaticField<java.util.concurrent.ExecutorService>(Tailnet::class.java, "worker")
                worker.submit {}.get(8, java.util.concurrent.TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                compose.waitForIdle()
            }
            awaitNode { RecordingNode.operations.count { it == "lockStatus" } > readsBeforeFail }
            drainWorker()
            assertEquals(TailnetState.LockedOut(nodeKey, rotationKey), Tailnet.state)
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)

            // 3. Subsequent good read continues cleanly with both keys.
            val readsBeforeGood = RecordingNode.operations.count { it == "lockStatus" }
            RecordingNode.lockStatusOverride = lockStatusWithRotation
            awaitNode { RecordingNode.operations.count { it == "lockStatus" } > readsBeforeGood }
            drainWorker()
            assertEquals(TailnetState.LockedOut(nodeKey, rotationKey), Tailnet.state)
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)

            // 4. Failed read after the node key changes drops the stale rotation key.
            RecordingNode.statusOverride = rotatedStatus
            RecordingNode.lockStatusOverride = null
            awaitNode { Tailnet.state == TailnetState.LockedOut(rotatedNodeKey, "") }
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals("tailscale lock sign $rotatedNodeKey")
        } finally {
            RecordingNode.statusOverride = null
            RecordingNode.lockStatusOverride = null
            end(app)
        }
    }

    @Test fun firstLoginThatReturnsLockedOffersLogOutAndKeepsTheControlServerLocked() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = lockedStatus
        val app = controller()
        try {
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey) }
            assertTrue(app.settings.tailnetControlLocked)
            assertTrue(prefs.getBoolean("tailnetControlLocked", false))

            val host = AppSettingsHost(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    VeloTheme(UiSize.Medium) { DeviceSettings(host) }
                }
            }
            compose.onNodeWithTag("tailscale-log-out-button").assertExists()

            // Turning the node off while still signed in (locked out) must not open the control server picker
            // or let logInToTailnet switch origins without logging out first.
            compose.runOnIdle { app.setTailnet(false) }
            awaitNode { Tailnet.state == TailnetState.Off }
            absent("tailscale-advanced-row", "switching off a locked signed-in node must not reopen control server selection")
            val browser = object : UriHandler { override fun openUri(uri: String) {} }
            compose.runOnIdle { app.logInToTailnet(browser, "https://other.example") }
            assertEquals("", app.settings.tailnetControlUrl)

            // Log out works on the locked node and unlocks control server selection again.
            compose.runOnIdle { app.logoutTailnet() }
            awaitNode { !app.settings.tailnetControlLocked }
            assertTrue("logout" in RecordingNode.operations)
        } finally {
            RecordingNode.statusOverride = null
            end(app)
        }
    }

    @Test fun settingsConnectionPartFiltersRawLockoutWarningOnlyWhileLockedOut() {
        val otherWarning = "This is an unstable version of Tailscale meant for testing and development purposes."
        val conn = TailnetConnection(
            step = TailnetStep.Connected,
            relay = TailnetRelay.Region("fra"),
            visible = 0,
            udp = TailnetUdp.Works,
            warnings = listOf(TailnetLockedOutHealth, otherWarning),
        )
        val base = FakeSettingsHost(context).apply {
            settings.saveTailnet(true)
            tailnetConnection = conn
        }
        var shown by mutableStateOf<TailnetState>(TailnetState.LockedOut(nodeKey))
        compose.setContent {
            val host = remember(shown) { object : SettingsHost by base { override val tailnetState = shown } }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { DeviceSettings(host) }
            }
        }
        compose.onNodeWithTag("tailscale-locked-out").assertExists()
        absent("tailscale-connection-warning-0", "raw Tailnet Lock health warning must not repeat under Connection")
        compose.onNodeWithText(TailnetLockedOutHealth).assertDoesNotExist()
        compose.onNodeWithTag("tailscale-connection-warning-1", useUnmergedTree = true).assertTextEquals(otherWarning)

        // When NeedsLogs takes precedence over LockedOut (no lockout block shown), the raw health warning stays visible.
        compose.runOnIdle { shown = TailnetState.NeedsLogs }
        absent("tailscale-locked-out", "NeedsLogs shows Turn on rather than the lockout block")
        compose.onNodeWithTag("tailscale-connection-warning-0", useUnmergedTree = true).assertTextEquals(TailnetLockedOutHealth)
    }

    @Test fun pairingShowsTheLockoutBlockInsteadOfSignInAndFinishesWhenConnected() {
        prefs.edit().putBoolean("tailnet", true).apply()
        RecordingNode.statusOverride = lockedStatus
        RecordingNode.lockStatusOverride = lockStatusWithRotation
        val app = controller()
        val clipboard = RecordingClipboard()
        try {
            awaitNode { Tailnet.state == TailnetState.LockedOut(nodeKey, rotationKey) }
            val remote = "https://fixture.example.ts.net"
            assertNull(app.pairRemote("", remote))
            val target = checkNotNull(app.savedConnection(checkNotNull(app.pairingRemoteId)))
            val unreachable = ConnectionFailure("unreachable", "could not reach the server")
            target.onError(unreachable.code, unreachable.text, "")
            assertFalse(pairingOffersLogin(unreachable, TailnetState.LockedOut(nodeKey, rotationKey), "fixture.example.ts.net", "", false))

            compose.setContent {
                CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                    VeloTheme(UiSize.Medium) { PairingConnection(app, target, app::finishPairing) }
                }
            }
            compose.onNodeWithText("Log in to Tailscale").assertDoesNotExist()
            compose.onNodeWithTag("tailscale-locked-out-command", useUnmergedTree = true).assertTextEquals(expectedTwoArgCommand)
            compose.onNodeWithTag("tailscale-locked-out-copy").performClick()
            assertEquals(expectedTwoArgCommand, clipboard.copied?.text)

            RecordingNode.statusOverride = signedStatus
            awaitNode { Tailnet.state is TailnetState.Running }
            compose.runOnIdle { target.publish(UiState(status = "connected")) }
            compose.waitForIdle()
            assertNull(app.pairingRemoteId)
        } finally {
            RecordingNode.statusOverride = null
            RecordingNode.lockStatusOverride = null
            end(app)
        }
    }
}
