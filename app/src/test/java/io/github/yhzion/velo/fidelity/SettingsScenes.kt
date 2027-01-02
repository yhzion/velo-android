package io.github.yhzion.velo.fidelity

import android.media.AudioManager
import androidx.compose.runtime.DisposableEffect
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.TerminalFonts
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.ui.LocalSshKeptReader
import io.github.yhzion.velo.ui.RemoteDetailsPanel
import io.github.yhzion.velo.ui.SshKept
import io.github.yhzion.velo.ui.rememberSettingsSession
import io.github.yhzion.velo.AddedRemoteOffer
import io.github.yhzion.velo.FakeReplyRules
import io.github.yhzion.velo.ui.FakeTypingFeelRules
import io.github.yhzion.velo.ui.SilenceNote
import io.github.yhzion.velo.ui.RecordingTypingSounds
import io.github.yhzion.velo.ui.TryHint
import io.github.yhzion.velo.ui.TypingGroup
import io.github.yhzion.velo.ui.LocalTypingFeelRules
import io.github.yhzion.velo.ui.BoardKeyGroups
import io.github.yhzion.velo.ui.KeyBarLayout
import io.github.yhzion.velo.ui.LocalReorderRules
import io.github.yhzion.velo.ui.FakeKeyLayoutRules
import io.github.yhzion.velo.SshKeyTool
import io.github.yhzion.velo.ui.LocalKeyLayoutRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.RailPosition
import io.github.yhzion.velo.ui.RailRules
import io.github.yhzion.velo.ui.RailSwitchAction
import io.github.yhzion.velo.ui.RailUnselectable
import io.github.yhzion.velo.ui.RemoteDraft
import androidx.compose.ui.platform.LocalConfiguration
import io.github.yhzion.velo.PaneAlertKind
import org.robolectric.Shadows
import android.os.PowerManager
import android.app.Application
import android.Manifest
import io.github.yhzion.velo.ui.TapKey
import io.github.yhzion.velo.ui.SettingsOpen
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import io.github.yhzion.velo.BackgroundConnection
import io.github.yhzion.velo.FakeKeys
import io.github.yhzion.velo.FakeSealer
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.LicenseComponent
import io.github.yhzion.velo.LicenseGroup
import io.github.yhzion.velo.OpenSourceLicenses
import io.github.yhzion.velo.PaneNotifications
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.TailnetConnection
import io.github.yhzion.velo.TailnetRelay
import io.github.yhzion.velo.TailnetStep
import io.github.yhzion.velo.TailnetUdp
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.openSshPem
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.readNotice
import io.github.yhzion.velo.ui.FakeRemoteIconRules
import io.github.yhzion.velo.ui.LocalRemoteIconRules
import io.github.yhzion.velo.ui.OverviewLayout
import io.github.yhzion.velo.ui.PaneText
import io.github.yhzion.velo.ui.SettingsCategory
import io.github.yhzion.velo.ui.SettingsHost
import io.github.yhzion.velo.ui.SettingsLevel
import io.github.yhzion.velo.ui.SettingsPanel
import io.github.yhzion.velo.ui.SettingsRoute
import io.github.yhzion.velo.ui.TailnetLogin
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.FakeReorderRules
import io.github.yhzion.velo.ui.ReorderRules
import io.github.yhzion.velo.updates.AppRelease
import io.github.yhzion.velo.updates.ReleaseCheck
import io.github.yhzion.velo.updates.ChangeKind
import io.github.yhzion.velo.updates.ChangeSection
import io.github.yhzion.velo.updates.UpdateChannel
import io.github.yhzion.velo.updates.UpdateSettings
import kotlinx.coroutines.Dispatchers
import org.robolectric.RuntimeEnvironment
import kotlin.coroutines.CoroutineContext

/** The staged SSH read still runs on Dispatchers.IO. Wait for the security rows before timing a mark or taking a picture. */
internal fun ComposeTestRule.awaitHostKeyRow() {
    val row = hasText("Host key") and hasAnyAncestor(hasTestTag("remote-details-security-group"))
    waitUntil(5_000) { onAllNodes(row, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    waitForIdle()
}

/**
 * Settings with real preferences, fonts, notifications and SSH keys (with the test sealer and key tool).
 * Only Remote Details needs an [AppController]. The other pages run their reads in place ([io]).
 */
internal class FakeSettingsHost(val context: Context) : SettingsHost {
    override val settings = Settings(context.getSharedPreferences("fidelity-settings", Context.MODE_PRIVATE))
    override val io: CoroutineContext = Dispatchers.Unconfined
    override val rasterizer = GlyphRasterizer(context.assets)
    var fonts: List<TerminalFont> = TerminalFont.bundled
    override var fontStore: TerminalFonts? = null
    override fun fontChoices() = fonts
    override fun importFont(uri: Uri) = emptyList<TerminalFont>()
    override fun pushDisplay() {}
    override fun pushFont() {}
    override fun pushSetting(key: String, value: Any) {}
    override fun focusedPaneText(): PaneText? = null
    override fun fullPath(path: String) = fullPathStandIn(path)
    override var railRules: RailRules = FakeRailRules()
    /** The key layout rules a scene gives the Keyboard page in place of the core's ([io.github.yhzion.velo.ui.LocalKeyLayoutRules]). */
    var keyLayoutRules = FakeKeyLayoutRules(groups = BoardKeyGroups)
    /** The key sounds the Keyboard page's Typing group gets: they record, and the phone rings unless a scene says otherwise. */
    override val typingSounds = RecordingTypingSounds(AudioManager.RINGER_MODE_NORMAL)
    override var shakeSensor = 1
    override val notifications = PaneNotifications(context, HostStore(context.getSharedPreferences("fidelity-settings", Context.MODE_PRIVATE)), FakeReplyRules())
    override val background = BackgroundConnection(context)
    override var saved: List<Remote> = emptyList()
    override fun forwards(remote: Remote) = emptyList<ForwardInfo>()
    override fun forwardNow(forward: ForwardInfo): ForwardInfo? = null
    override fun stopForward(forward: ForwardInfo) {}
    override fun forwardsServer(remote: Remote): String? = null
    override fun savedForwards(server: String): List<SavedForward>? = null
    override fun restoreFailure(remote: Remote, forward: SavedForward): ForwardAnswer? = null
    override fun saveForward(server: String, forward: SavedForward, on: Boolean) {}
    override fun retryForward(remote: Remote, server: String, forward: SavedForward) {}
    override fun addRemote(label: String, url: String, route: SshRouteDraft, opening: Int): String? = null
    override var addedOffer: AddedRemoteOffer? by mutableStateOf(null)
    override fun clearAddedOffer() { addedOffer = null }
    override fun renameRemote(id: String, label: String) {}
    override fun removeRemote(id: String) {}
    override fun moveRemote(id: String, before: String?) {}
    override val reorderRules: ReorderRules = FakeReorderRules()
    // The page needs the controller's stores, not a live connection. Only reading the SSH record is staged.
    var readSsh: (String) -> SshKept? = { url ->
        SshKept("${Uri.parse(url).host}:22", "ssh-ed25519 SHA256:example", null, password = false)
    }
    @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) {
        val app = remember {
            AppController(context.applicationContext, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        }
        DisposableEffect(app) { onDispose { app.destroy() } }
        CompositionLocalProvider(LocalSshKeptReader provides readSsh) {
            RemoteDetailsPanel(app, remote, onDismiss)
        }
    }
    override var tailnetState: TailnetState = TailnetState.Off
    override val tailnetPaused = false
    /** What the node shows of its connection (#788); the board sample's node is on the tailnet. */
    override var tailnetConnection: TailnetConnection? = null
    override val tailnetLogin = TailnetLogin(startNode = {})
    override fun logInToTailnet(uri: androidx.compose.ui.platform.UriHandler, controlUrl: String) {}
    override fun setTailnet(on: Boolean) {}
    override fun setTailnetSendLogs(on: Boolean) { turns += on }
    /** What [setTailnetSendLogs] was asked for, in order. */
    val turns = mutableListOf<Boolean>()
    override fun setTailnetName(name: String) {}
    override fun logoutTailnet() {}
    /** The key tool: the test one, whose phone key is the SetSsh block's. */
    val keyTool = BoardKeys()
    override val sshSecrets = SshSecrets(context.getSharedPreferences("fidelity-ssh", Context.MODE_PRIVATE), FakeSealer(), keyTool)
    var releases: List<AppRelease> = emptyList()
    /** What else happens while the page checks. */
    var onCheck: () -> Unit = {}
    override fun channelReleases(channel: UpdateChannel, installed: Long) =
        ReleaseCheck(releases.firstOrNull(), releases.filter { it.versionCode > installed }).also { onCheck() }
    override val installsReleases = true
    override var licenses: List<LicenseComponent> = OpenSourceLicenses.all
    /** Texts in place of the APK's notices, by their asset path. */
    var notices: Map<String, String> = emptyMap()
    private val assets = context.assets
    override fun readNotice(asset: String) = notices[asset] ?: readNotice(asset, assets::open)
    override fun setRemoteIcon(id: String, icon: String) { saved = saved.map { if (it.id == id) it.copy(icon = icon) else it } }
    override fun setDeviceIcon(icon: String) = settings.saveDeviceIcon(icon)
}

/** The boards' list of licenses (SetLicenses block). */
private val SampleLicenses = listOf(
    LicenseComponent("velo", "Velo", "2.10.0", "MIT", LicenseGroup.Velo, null, emptyList()),
    LicenseComponent("notice", "NOTICE", "Full notice for this build", "Text", LicenseGroup.Velo, null, emptyList()),
    LicenseComponent("ghostty", "Ghostty (libghostty-vt)", "1.1.0", "MIT", LicenseGroup.TerminalCore, null, emptyList()),
    LicenseComponent("simdutf", "simdutf", "9.0.0", "Apache-2.0 / MIT", LicenseGroup.TerminalCore, null, emptyList()),
    LicenseComponent("highway", "Google Highway", "1.2.0", "Apache-2.0", LicenseGroup.TerminalCore, null, emptyList()),
    LicenseComponent("uucode", "uucode and Unicode data", "0.2.0", "MIT, Unicode", LicenseGroup.TerminalCore, null, emptyList()),
    LicenseComponent("tailscale", "Tailscale", "tailscale.com 1.104.1", "BSD-3-Clause", LicenseGroup.Networking, null, emptyList()),
    LicenseComponent("libtailscale", "libtailscale", "dacde75", "BSD-3-Clause", LicenseGroup.Networking, null, emptyList()),
    LicenseComponent("go-modules", "Go modules", "34 modules", "Various", LicenseGroup.Networking, null, emptyList()),
    LicenseComponent("androidx", "AndroidX and Jetpack Compose", "Release runtime", "Apache-2.0", LicenseGroup.Android, null, emptyList()),
    LicenseComponent("kotlin", "Kotlin and kotlinx", "2.4.21", "Apache-2.0", LicenseGroup.Android, null, emptyList()),
    LicenseComponent("zxing", "ZXing Core", "3.5.4", "Apache-2.0", LicenseGroup.Android, null, emptyList()),
    LicenseComponent("jetbrains-mono", "JetBrains Mono", "2.304", "OFL-1.1", LicenseGroup.Fonts, null, emptyList()),
    LicenseComponent("fira-code", "Fira Code", "6.2", "OFL-1.1", LicenseGroup.Fonts, null, emptyList()),
    LicenseComponent("d2coding", "D2Coding Ligature", "1.4.0", "OFL-1.1", LicenseGroup.Fonts, null, emptyList()),
    LicenseComponent("noto-emoji", "Noto Emoji", "2.051", "OFL-1.1", LicenseGroup.Fonts, null, emptyList()),
)

/** The boards' license text of Ghostty, cut short as the SetLicense block cuts it. */
private val SampleGhosttyLicense = """MIT License

Copyright (c) 2024 Mitchell Hashimoto, Ghostty contributors

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND …"""

/** The boards' sample release, newer than any installed build. */
private val SampleRelease = AppRelease(
    tag = "v2.10.1", versionCode = Long.MAX_VALUE / 2, channel = UpdateChannel.Stable,
    apkUrl = "https://example.invalid/velo.apk", sha256 = "", notesUrl = "https://github.com/yhzion/velo-android/releases",
    changes = listOf(
        ChangeSection(ChangeKind.Added, listOf(
            "Tabs show the program’s own logo.",
            "A tab with split panes stacks its icon, one layer per pane.",
            "Settings use two columns on an unfolded screen.",
        )),
        ChangeSection(ChangeKind.Changed, listOf("A calmer start animation, shown once per launch.")),
        ChangeSection(ChangeKind.Fixed, listOf("The key bar no longer jumps when the keyboard opens.")),
    ),
)

/** Two warnings as tailscale.com v1.104.1 writes them (health/warnings.go): no relay was reached, and an unstable version. */
internal const val NoRelayWarning = "Tailscale could not connect to any relay server. Check your Internet connection."
internal const val UnstableVersionWarning =
    "This is an unstable version of Tailscale meant for testing and development purposes. Please report any issues to Tailscale."

/** A node on the tailnet that finds no relay, 15 seconds on (#788): the part says why, and lists the other warning. */
internal val CantConnect = TailnetConnection(
    step = TailnetStep.FindingRelay, relay = TailnetRelay.None, visible = 2, udp = TailnetUdp.Unknown,
    warnings = listOf(NoRelayWarning, UnstableVersionWarning), cantConnect = NoRelayWarning,
)

/** The boards' sample data: the remotes, the node, the switches as the boards draw them, and a release found but not yet seen. */
private fun FakeSettingsHost.boardSample(context: Context) {
    saved = listOf(
        // ssh, so that its menu holds SSH details as the open board's does: the app offers them on ssh remotes only.
        Remote("studio-mac", "studio-mac", "ssh://me@studio-mac.example.ts.net"),
        Remote("build-server", "build-server", "ssh://dev@build-server.example.ts.net"),
    )
    tailnetState = TailnetState.Running("velo-phone", listOf("100.101.12.7", "fd7a:115c:a1e0::4501:c07"))
    // The board predates the Connection part (#788): the app draws it for a node that is on, so the canvas follows it.
    tailnetConnection = TailnetConnection(TailnetStep.Connected, TailnetRelay.Region("fra"), visible = 2, udp = TailnetUdp.Works, warnings = emptyList())
    settings.saveTailnet(true)
    settings.tailnetControl.signedIn()
    settings.saveTailnetName("velo-phone")
    settings.saveHaptics(true)
    settings.saveKeySounds(true)
    settings.saveTapGestures(true)
    settings.saveDoubleTapKey(TapKey.Tab)
    settings.saveTripleTapKey(TapKey.Enter)
    settings.saveKeyBar(listOf("/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Backspace"))
    settings.saveOverviewLayout(OverviewLayout.Grid)
    releases = listOf(SampleRelease)
    UpdateSettings.record(context, UpdateSettings.channel(context), System.currentTimeMillis(), SampleRelease)
}

/** The rail in Dynamic, moved by [action], as the rail's boards set it. */
private fun FakeSettingsHost.railDynamic(action: RailSwitchAction) {
    settings.saveRailPosition(RailPosition.Dynamic)
    settings.saveRailSwitchAction(action)
}

/** Each typing state belongs on the Key feel & sounds page, including its breadcrumb on the wide sheet. */
@Composable
private fun TypingScene(group: TypingGroup, prepare: Settings.() -> Unit = {}) {
    SettingsScene(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), typing = group) { settings.prepare() }
}

/** Use the boards' size for ordinary captures. Large-type tests exercise the same scenes. */
internal val LocalSettingsSceneSize = staticCompositionLocalOf { UiSize.Medium }

/** The settings at [route] as the app draws them, over the black the boards put around the sheet. */
@Composable
private fun SettingsScene(
    route: SettingsRoute, query: String = "", typing: TypingGroup? = null, prepare: FakeSettingsHost.() -> Unit = {},
) {
    val context = LocalContext.current
    val host = remember { FakeSettingsHost(context).apply { boardSample(context); prepare() } }
    val layer = remember { OverlayLayer() }
    val session = rememberSettingsSession(route)
    remember(session) { session.query = query }
    val rules = remember { if (typing == null) FakeTypingFeelRules() else FakeTypingFeelRules(typing) }
    VeloTheme(LocalSettingsSceneSize.current) {
        CompositionLocalProvider(
            LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
            LocalTypingFeelRules provides rules, LocalKeyLayoutRules provides host.keyLayoutRules,
            LocalReorderRules provides FakeReorderRules(),
        ) {
            OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                SettingsPanel(host, onClose = {}, start = route, session = session)
            }
        }
    }
}

/** Every settings screen of the canvas (page "4 설정"), by its screen id. */
internal val SettingsScenes: Map<String, @Composable () -> Unit> = linkedMapOf(
    "settings-home" to { SettingsScene(SettingsRoute()) },
    "settings-search" to { SettingsScene(SettingsRoute(), query = "cursor") },
    "settings-interface" to { SettingsScene(SettingsRoute(SettingsCategory.Workspace)) },
    "settings-customize-tabs" to { SettingsScene(SettingsRoute(SettingsCategory.Workspace, SettingsLevel.CustomizeTabs)) },
    "settings-customize-panes" to { SettingsScene(SettingsRoute(SettingsCategory.Workspace, SettingsLevel.CustomizePanes)) },
    // The rail's boards (#297, #298): the rail on the right, Dynamic with its Switch action, its menu open, and the
    // menu on a device without a motion sensor, where Shake is listed but dimmed with the reason under it.
    "settings-rail-right" to { SettingsScene(SettingsRoute(SettingsCategory.Workspace)) { settings.saveRailPosition(RailPosition.Right) } },
    "settings-rail-dynamic" to { SettingsScene(SettingsRoute(SettingsCategory.Workspace)) { railDynamic(RailSwitchAction.DoubleTapRail) } },
    "settings-rail-menu" to {
        // MenuSpeechTest opens the menu itself.
        val open = SettingsOpen(railSwitchActionMenu = !LocalMenusShut.current)
        SettingsScene(SettingsRoute(SettingsCategory.Workspace, open = open)) { railDynamic(RailSwitchAction.DoubleTapRail) }
    },
    "settings-rail-no-sensor" to {
        val open = SettingsOpen(railSwitchActionMenu = !LocalMenusShut.current)
        SettingsScene(SettingsRoute(SettingsCategory.Workspace, open = open)) {
            railDynamic(RailSwitchAction.LongPressSidebar)
            // The core's answers without a sensor, as the test chose them: a saved Shake shows as the double tap, and
            // Shake cannot be picked for the missing sensor.
            railRules = FakeRailRules(shown = mapOf(RailSwitchAction.Shake to RailSwitchAction.DoubleTapRail),
                unselectable = mapOf(RailSwitchAction.Shake to RailUnselectable.NoMotionSensor))
            shakeSensor = 0
        }
    },
    "settings-terminal" to { SettingsScene(SettingsRoute(SettingsCategory.Terminal)) },
    "settings-terminal-palette" to { SettingsScene(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)) },
    "settings-cursor" to { SettingsScene(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Cursor)) },
    "settings-font" to {
        SettingsScene(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font)) {
            fonts = SampleFonts
            fontStore = TerminalFonts(context)
        }
    },
    "settings-keyboard" to { SettingsScene(SettingsRoute(SettingsCategory.Keyboard)) },
    "settings-keybar" to { SettingsScene(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar)) },
    "settings-macros" to { SettingsScene(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.Macros)) },
    "settings-keyfeel" to { SettingsScene(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel)) },
    "settings-tap-gestures" to { SettingsScene(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.TapGestures)) },
    // The key bar's editor (#382, key bar canvas): the one row to edit, on a screen whose bar has two rows (board
    // SetClosedKeyboard). The lifted key and the remove zone are drawn by a touch (KeyBarEditorTest, the device).
    "settings-keyboard-one-row" to {
        SettingsScene(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, open = SettingsOpen(keyBarLayout = KeyBarLayout.OneRow))) {
            keyLayoutRules = FakeKeyLayoutRules(grid = true, groups = BoardKeyGroups)
            // The board's twelve keys.
            settings.saveKeyBar(listOf("/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Enter", "Shift", "Space", "Backspace"))
        }
    },
    // The Typing group in each of its states (#402, key bar canvas: SetTypingSound, SetTypingVibrate, SetTypingMute,
    // SetTypingSoundsOff, SetTypingOff). What a state dims and says is the
    // core's rule (TypingFeel.zig); its answer for the board's state is written out here.
    "settings-typing-sound" to { TypingScene(TypingGroup(volumeDimmed = false, feelDimmed = false, note = SilenceNote.None, hint = TryHint.Press)) },
    "settings-typing-vibrate" to { TypingScene(TypingGroup(volumeDimmed = false, feelDimmed = false, note = SilenceNote.Vibrate, hint = TryHint.Vibrate)) },
    "settings-typing-mute" to { TypingScene(TypingGroup(volumeDimmed = false, feelDimmed = false, note = SilenceNote.Muted, hint = TryHint.Muted)) },
    // No board draws it: the note and the line of an output too slow for key sounds (#385), for the scans.
    "settings-typing-paused" to { TypingScene(TypingGroup(volumeDimmed = false, feelDimmed = false, note = SilenceNote.Paused, hint = TryHint.Paused)) },
    "settings-typing-sounds-off" to {
        TypingScene(TypingGroup(volumeDimmed = true, feelDimmed = false, note = SilenceNote.None, hint = TryHint.Press)) { saveKeySounds(false) }
    },
    "settings-typing-off" to {
        TypingScene(TypingGroup(volumeDimmed = true, feelDimmed = true, note = SilenceNote.None, hint = TryHint.OnlyMove)) {
            saveHaptics(false)
            saveKeySounds(false)
        }
    },
    "settings-notif" to { SettingsScene(SettingsRoute(SettingsCategory.Notifications)) { boardNotifications() } },
    // The kinds of alert on their own page (#921), in the board's state: nothing holds a switch back, so no line says why one would.
    "settings-alerts" to { SettingsScene(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes)) { boardNotifications() } },
    // The alert choices stay saved but cannot play while activity sounds are off.
    "settings-alert-types" to {
        SettingsScene(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes)) {
            boardNotifications()
            settings.saveActivitySounds(false)
        }
    },
    "settings-remote-details" to {
        SettingsScene(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = "studio-mac"))
    },
    "settings-remotes" to {
        // Only the unfolded board draws studio-mac's menu open; MenuSpeechTest opens it itself.
        val wide = LocalConfiguration.current.screenWidthDp >= 600 && !LocalMenusShut.current
        SettingsScene(SettingsRoute(SettingsCategory.Remotes, open = SettingsOpen(remoteMenu = if (wide) "studio-mac" else null))) { sshSecrets.publicLine() }
    },
    "settings-add-remote" to {
        val draft = RemoteDraft("Studio Mac", "ssh://dev@studio-mac.example.ts.net")
        SettingsScene(SettingsRoute(SettingsCategory.Remotes, open = SettingsOpen(addingRemote = draft))) { sshSecrets.publicLine() }
    },
    "settings-tailscale" to { SettingsScene(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device)) },
    // No board draws a node that can't connect (#788): the Connection part says why, for the scans.
    "settings-tailscale-cant-connect" to {
        SettingsScene(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device)) { tailnetConnection = CantConnect }
    },
    "settings-ssh" to {
        SettingsScene(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey)) {
            sshSecrets.publicLine()
            sshSecrets.importKey(BoardImportedKey, null)
        }
    },
    "settings-about" to { SettingsScene(SettingsRoute(SettingsCategory.About)) },
    // The board keeps General's dot on the Updates page, which marks the release it shows as seen: a later
    // check found a newer build than the page shows, so the dot stays.
    "settings-updates" to {
        SettingsScene(SettingsRoute(SettingsCategory.About, SettingsLevel.Updates)) {
            onCheck = {
                // After the page's check started: the page's own record is older, so this one stays.
                Thread.sleep(2)
                val context = RuntimeEnvironment.getApplication()
                UpdateSettings.record(context, UpdateSettings.channel(context), System.currentTimeMillis(),
                    SampleRelease.copy(versionCode = SampleRelease.versionCode + 1))
            }
        }
    },
    "settings-licenses" to { SettingsScene(SettingsRoute(SettingsCategory.About, SettingsLevel.Licenses)) { licenses = SampleLicenses } },
    "settings-license" to {
        SettingsScene(SettingsRoute(SettingsCategory.About, SettingsLevel.License, "ghostty")) {
            notices = mapOf("notices/third-party/native/ghostty-MIT.txt" to SampleGhosttyLicense)
        }
    },
)

/** The board's fonts: the bundled ones, two of the device's and one imported (canvas SetFont block). */
private val SampleFonts = listOf(
    TerminalFont.JETBRAINS, TerminalFont.FIRA_CODE, TerminalFont.CASCADIA_CODE,
    TerminalFont.D2CODING.copy(label = "D2Coding Ligature"),
    TerminalFont("sarasa-term-k-velo", "Sarasa Term K Velo", true, hangul = true),
    TerminalFont("device:Droid Sans Mono", "Droid Sans Mono", true),
    TerminalFont("device:Noto Sans Mono", "Noto Sans Mono", true),
    TerminalFont("import:${"ab12".repeat(16)}:Iosevka Term", "Iosevka Term", true),
)

/** The SetNotifications block's state: notifications allowed, the battery unrestricted, Work started quiet. */
private fun FakeSettingsHost.boardNotifications() {
    Shadows.shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    Shadows.shadowOf(context.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(context.packageName, true)
    with(settings) {
        saveActivityNotices(true)
        saveActivitySounds(true)
        saveActivityVolume(1f)
        saveStayConnected(true)
        for (kind in PaneAlertKind.entries) {
            val on = kind != PaneAlertKind.Working
            savePosts(kind, on)
            savePlays(kind, on)
            saveSound(kind, kind.defaultSound)
        }
    }
}

/** The test key tool, but the phone key it makes is about as long as the one the SetSsh block shows. */
internal class BoardKeys(val fake: FakeKeys = FakeKeys()) : SshKeyTool by fake {
    override fun generate(comment: String): Pair<String, String> = fake.generate(comment).first to BoardPhoneKey
}

// The board's public key line, so the fingerprints the app shows are the board's too.
private const val BoardPhoneKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIK7v1Qm3xR9tY2b velo-phone"

/**
 * The SetSsh block's imported key: an rsa key without a comment. The board draws its digest, so new bytes show as a
 * fidelity difference (docs/fidelity.md).
 */
private val BoardImportedKey = openSshPem("ssh-rsa", ByteArray(32) { (it * 7).toByte() }).first
