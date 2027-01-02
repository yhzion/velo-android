package io.github.yhzion.velo.ui

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.IntSize
import io.github.yhzion.velo.AddedRemoteOffer
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.BackgroundConnection
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.KeySounds
import io.github.yhzion.velo.LicenseComponent
import io.github.yhzion.velo.OpenSourceLicenses
import io.github.yhzion.velo.PaneNotifications
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetConnection
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.TerminalFonts
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.ReportRemote
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.readNotice
import io.github.yhzion.velo.updates.ReleaseCheck
import io.github.yhzion.velo.updates.UpdateChannel
import io.github.yhzion.velo.updates.UpdateSettings
import io.github.yhzion.velo.updates.manualCheck
import io.github.yhzion.velo.RemoteServer
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/** The focused pane's text: its size in px, and the pane's size in px when it has been drawn. */
internal class PaneText(val fontPx: Float, val paneSize: IntSize?)

/**
 * What the settings read and change beyond their own pages: the preferences, the remotes, the
 * Tailscale node, the SSH keys, the terminal's fonts, Android's notifications and battery, and
 * the releases on GitHub. [AppSettingsHost] is the app's ([AppController]). A test draws the
 * pages with a fake, since the app's native core does not load on the JVM.
 */
internal interface SettingsHost {
    val settings: Settings
    /**
     * Where a page reads files, fonts, the Keystore and the network: off the main thread in the
     * app. A test runs it in place, so that the first frame it captures has what was read.
     */
    val io: CoroutineContext

    // Appearance
    val rasterizer: GlyphRasterizer
    /** The fonts the terminal can use: the bundled ones, the imported ones, the device's. Reads files: call it on [io]. */
    fun fontChoices(): List<TerminalFont>
    /** Keeps a copy of the font file at [uri] and returns its faces. Reads the file: call it on [io]. */
    fun importFont(uri: Uri): List<TerminalFont>
    /** The pane style changed the padding: every remote fits its panes to it. */
    fun pushDisplay()
    /** The terminal's font changed: the rasterizer takes it, and every remote redraws with its line height. */
    fun pushFont()
    /**
     * The terminal's font store, which keeps the fonts imported on this phone and their files: Terminal font removes
     * an imported font through it (H6). Null for a host without one, as a test's fake, which has no imported font.
     */
    val fontStore: TerminalFonts? get() = null
    /** A terminal metric changed ([key], [value]): every remote takes it. */
    fun pushSetting(key: String, value: Any)
    /** The focused pane's text, for the font size preview; null without a focused pane. */
    fun focusedPaneText(): PaneText?
    /** Whether [path] is a full path, the only form of a folder a remote starts a session in (#1335): the core's rule. */
    fun fullPath(path: String): Boolean
    /** The rail side rules (Rail position, Switch action): the core's in the app. */
    val railRules: RailRules
    /** What the app knows of the motion sensor that lets Shake move the rail, for the rules ([RailRules]): its code, or not yet known. */
    val shakeSensor: Int

    // Notifications
    val notifications: PaneNotifications
    val background: BackgroundConnection

    // Remotes
    val saved: List<Remote>
    /** The ports of [remote] forwarded to the phone. */
    fun forwards(remote: Remote): List<ForwardInfo>
    /**
     * What is left to stop of [forward] (#1421): what it is now on the connection that has it, by its own tunnel or a later
     * one, or the same one while it is restored and not open. Null when nothing is.
     */
    fun forwardNow(forward: ForwardInfo): ForwardInfo?
    /** Ends [forward] on whichever connection has it now, and restores it no more (#1421). */
    fun stopForward(forward: ForwardInfo)
    /**
     * The server whose [savedForwards] are listed under [remote] (#1421): what it says on a live connection, which an extra
     * address shares (#855), else the one its address reached last. Null on a connection whose server did not say yet.
     */
    fun forwardsServer(remote: Remote): String?
    /** The forwards the person chose to restore on [server], open now or not (#1421); null when none can be kept, as no saved remote reached it last. */
    fun savedForwards(server: String): List<SavedForward>?
    /** Why Velo could not open the saved [forward] on the connection [remote] has; null when it did or did not try. */
    fun restoreFailure(remote: Remote, forward: SavedForward): ForwardAnswer?
    /** Restore [forward] on [server] from now on, or with [on] false no more. One that is open stays open. */
    fun saveForward(server: String, forward: SavedForward, on: Boolean)
    /** Try the [forward] that is restored on [server] again now, on the connection [remote] has. */
    fun retryForward(remote: Remote, server: String, forward: SavedForward)
    /**
     * Saves a remote, with what its Advanced rows hold for an ssh login ([route], #886), in the settings opened as the [opening]th;
     * returns the label of the saved remote that already has [url], else null. A remote saved replaces [addedOffer].
     */
    fun addRemote(label: String, url: String, route: SshRouteDraft, opening: Int): String?
    /**
     * The ssh remote [addRemote] just saved, whose details Settings offer next (D4); null for none. It lives with the host and not
     * with the page: adding the remote opens its first connection, which takes the screen from the settings for a while, and the
     * offer is there when they are shown again.
     */
    val addedOffer: AddedRemoteOffer?
    /** The offer is taken or gone. */
    fun clearAddedOffer()
    fun renameRemote(id: String, label: String)
    fun removeRemote(id: String)
    /** Moves the saved remote [id] just before the remote [before], or to the end for null (#317). */
    fun moveRemote(id: String, before: String?)
    /**
     * Closes the connection of the saved remote [id] and keeps it (#630): [Remote.disconnected] reads true for it
     * from then on, until [connectRemote]. A host that overrides neither keeps its list as it is (a test's fake).
     */
    fun disconnectRemote(id: String) {}
    /** Opens the saved remote [id] again after a Disconnect (#630), without making it the remote the workspace draws. */
    fun connectRemote(id: String) {}
    // Keyboard
    /** The key sounds as the Typing group uses them (#402): the app's gate ([KeySounds], #385). */
    val typingSounds: TypingSounds

    /** The rules Move Up and Move Down ask (#317): the core's; a JVM test, which cannot load it, gives its own. */
    val reorderRules: ReorderRules get() = NativeReorderRules
    /** The diagnostics panel for [remote]. */
    @Composable fun RemoteDetails(remote: Remote, onDismiss: () -> Unit)
    /** The Rex server of [remote] against the latest Stable (#620), as it is now or as last seen; null when it never said. */
    fun remoteServer(remote: Remote): RemoteServer? = null
    /** Whether [remote] is another address of a server another saved remote connects (#855), so its row says so. */
    fun sameServerAs(remote: Remote): Boolean = false
    fun reportRemotes(): List<ReportRemote> = saved.map { ReportRemote(remoteServer(it)?.seen?.version, null, null) }
    /** Velo checks its own update automatically, and reads the latest Rex Stable with it (#620). */
    val checksUpdates: Boolean get() = true
    /** When [epochMs] was, as the phone says a past time ("2 days ago"). */
    fun ago(epochMs: Long): String = agoText(epochMs)

    // This Device
    val tailnetState: TailnetState
    /** Android withholds the network from the app, so the node cannot reach the tailnet. */
    val tailnetPaused: Boolean
    /**
     * What the node's last status says of its connection while it is on, with "Can't connect" once the node has waited
     * 15 seconds (#788); null while it is off ([io.github.yhzion.velo.Tailnet.connection]). A test's fake gives none.
     */
    val tailnetConnection: TailnetConnection? get() = null
    val tailnetLogin: TailnetLogin
    fun logInToTailnet(uri: UriHandler, controlUrl: String)
    fun setTailnet(on: Boolean)
    /** The node sends its logs to Tailscale while `on` is true (#787); turning it starts the node again. */
    fun setTailnetSendLogs(on: Boolean)
    fun setTailnetName(name: String)
    fun logoutTailnet()

    // SSH key
    val sshSecrets: SshSecrets

    // Updates
    /** The latest release on [channel] and those newer than [installed]. Reads the network: call it on [io]. */
    fun channelReleases(channel: UpdateChannel, installed: Long): ReleaseCheck
    /** Release APKs are built for ARM64 only. */
    val installsReleases: Boolean

    // Open source licenses
    /** The software Velo ships, as the list shows it. */
    val licenses: List<LicenseComponent> get() = OpenSourceLicenses.all
    /** The text of the notice at [asset] in the APK. Reads the file: call it on [io]. */
    fun readNotice(asset: String): String

    // Remote and This Device icons (#318)
    /** Gives the saved remote [id] the icon [icon] (its id) on this phone. */
    fun setRemoteIcon(id: String, icon: String)
    /** Gives the sidebar's This Device row the icon [icon] (its id). */
    fun setDeviceIcon(icon: String)
}

/**
 * The app's key sounds as the Typing group uses them: every call is the gate's own ([KeySounds]), which decides what
 * is heard. The one place the settings' Try your key feel bar and its previews meet the sounds of the workspace's key bar.
 */
private class AppTypingSounds(private val sounds: KeySounds) : TypingSounds {
    override val ringerMode: Int get() = sounds.ringerMode
    override val outputSlow: Boolean get() = sounds.outputSlow
    override fun preview(preset: String, volume: String) = sounds.preview(preset, volume)
    override fun stroke(stroke: KeyStroke, barPosition: Float) = sounds.stroke(stroke, barPosition)
    override fun barShown(owner: Any, shown: Boolean) = sounds.barShown(owner, shown)
}

/** The settings of the app's own [AppController]. It keeps [context]'s application context, never an activity. */
internal class AppSettingsHost(private val app: AppController, context: Context) : SettingsHost {
    private val appContext: Context = context.applicationContext
    override val settings get() = app.settings
    override val io: CoroutineContext = Dispatchers.IO
    override val rasterizer get() = app.rasterizer
    override fun fontChoices() = app.fonts.available()
    override fun importFont(uri: Uri) = app.fonts.importFile(uri)
    override fun pushDisplay() = app.pushDisplay()
    override fun pushFont() = app.pushFont()
    override val fontStore get() = app.fonts
    override fun pushSetting(key: String, value: Any) = app.setting(key, value)
    override fun focusedPaneText(): PaneText? {
        val conn = app.active ?: return null
        val block = conn.state.focused ?: return null
        return PaneText(conn.terminalFontPx(block), conn.shownPaneSize(block))
    }
    override fun fullPath(path: String) = VeloCore.fullPath(path)
    override val railRules get() = app.railRules
    override val shakeSensor get() = app.shakeSensor
    override val notifications get() = app.notifications
    override val background get() = app.background
    override val saved get() = app.saved
    override fun forwards(remote: Remote) = app.connectionOf(remote)?.state?.forwards.orEmpty()
    override fun forwardNow(forward: ForwardInfo) =
        app.connections.firstNotNullOfOrNull { it.forwardNow(forward) } ?: forward.takeIf(app.store.savedForwards::restores)
    override fun stopForward(forward: ForwardInfo) {
        app.store.savedForwards.forget(forward)
        app.connections.filter { it.forwardNow(forward) != null }.forEach { it.stopForward(forward) }
    }
    override fun forwardsServer(remote: Remote): String? {
        val conn = app.connectionOf(remote)?.takeIf { it.connected }
        return (if (conn != null) conn.serverId.orEmpty() else app.store.lastServer(remote)).ifEmpty { null }
    }
    override fun savedForwards(server: String) = app.store.savedForwards.run { if (keeps(server)) of(server) else null }
    override fun restoreFailure(remote: Remote, forward: SavedForward) = app.connectionOf(remote)?.restoreFailure(forward)
    override fun saveForward(server: String, forward: SavedForward, on: Boolean) = app.store.savedForwards.set(server, forward, on)
    override fun retryForward(remote: Remote, server: String, forward: SavedForward) { app.connectionOf(remote)?.retryForward(server, forward) }
    override fun addRemote(label: String, url: String, route: SshRouteDraft, opening: Int): String? = app.addRemoteInSettings(label, url, route, opening)
    override val addedOffer get() = app.addedRemoteOffer
    override fun clearAddedOffer() = app.clearAddedRemoteOffer()
    override fun renameRemote(id: String, label: String) = app.renameRemote(id, label)
    override fun removeRemote(id: String) = app.removeRemote(id)
    override fun moveRemote(id: String, before: String?) = app.moveRemote(id, before)
    override fun disconnectRemote(id: String) = app.disconnectRemote(id)
    override fun connectRemote(id: String) = app.connectRemote(id)
    override val typingSounds: TypingSounds = AppTypingSounds(app.keySounds)
    @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) = RemoteDetailsPanel(app, remote, onDismiss)
    override fun remoteServer(remote: Remote) = app.rexServers.server(remote.id, app.connectionOf(remote)?.steady)
    override fun sameServerAs(remote: Remote) = app.sameServerAs(remote) != null
    override fun reportRemotes() = saved.map { remote ->
        val conn = app.connectionOf(remote)
        val end = ConnectionEnds[remote.url]
        val state = conn?.steady
        val version = state?.serverVersion ?: app.rexServers.kept(remote.id)?.version
        ReportRemote(version, state?.controlApiRevision ?: end?.negotiatedRevision, ConnectionEnds.lastError(remote.url))
    }
    override val checksUpdates get() = UpdateSettings.automatic(appContext)
    override val tailnetState get() = Tailnet.state
    override val tailnetPaused get() = Tailnet.paused
    override val tailnetConnection get() = Tailnet.connection
    override val tailnetLogin get() = app.tailnetLogin
    override fun logInToTailnet(uri: UriHandler, controlUrl: String) = app.logInToTailnet(uri, controlUrl)
    override fun setTailnet(on: Boolean) = app.setTailnet(on)
    override fun setTailnetSendLogs(on: Boolean) = app.setTailnetSendLogs(on)
    override fun setTailnetName(name: String) = app.setTailnetName(name)
    override fun logoutTailnet() = app.logoutTailnet()
    override val sshSecrets get() = app.sshSecrets
    override fun channelReleases(channel: UpdateChannel, installed: Long) = manualCheck(appContext, channel, installed)
    override val installsReleases get() = "arm64-v8a" in android.os.Build.SUPPORTED_ABIS
    override fun readNotice(asset: String) = readNotice(asset, appContext.assets::open)
    override fun setRemoteIcon(id: String, icon: String) = app.setRemoteIcon(id, icon)
    override fun setDeviceIcon(icon: String) = app.settings.saveDeviceIcon(icon)
}
