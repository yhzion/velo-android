package io.github.yhzion.velo

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.UriHandler
import io.github.yhzion.velo.core.DefaultNetwork
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.shellBlock
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.checkJump
import io.github.yhzion.velo.core.sshHostPort
import io.github.yhzion.velo.ui.SshKept
import io.github.yhzion.velo.ui.TailnetLogin
import io.github.yhzion.velo.ui.displayName
import io.github.yhzion.velo.ui.forgetTrustedHostKey
import io.github.yhzion.velo.ui.readEndpointsFile
import io.github.yhzion.velo.ui.readSshKept
import io.github.yhzion.velo.ui.rememberedFor
import io.github.yhzion.velo.ui.displayName
import io.github.yhzion.velo.ui.NativeRailRules
import io.github.yhzion.velo.ui.NativeRailTapJudge
import io.github.yhzion.velo.ui.NativeRailShake
import io.github.yhzion.velo.ui.RailShakeSource
import io.github.yhzion.velo.ui.RailRules
import io.github.yhzion.velo.ui.RailTapJudge
import io.github.yhzion.velo.ui.PlaceMemory
import io.github.yhzion.velo.ui.ComposerTarget
import io.github.yhzion.velo.ui.OpenComposer
import io.github.yhzion.velo.ui.OpenShellUpload
import io.github.yhzion.velo.ui.ShellUploadTarget
import io.github.yhzion.velo.ui.AppearanceFade
import io.github.yhzion.velo.ui.AppearancePictures
import io.github.yhzion.velo.ui.PixelCopyAppearancePictures
import io.github.yhzion.velo.updates.UpdateSettings
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlinx.coroutines.cancel

/**
 * The app-level owner: the global [Settings], the shared [GlyphRasterizer], the [HostStore],
 * the app's Tailscale node (This Device), the SSH pool's secrets and questions, and one
 * [HostConnection] per remote saved on the phone that the user did not disconnect (#630). One remote
 * is active and drawn by the workspace. Main thread only.
 */
class AppController(
    context: Context,
    /** The rail side rules: the core's (`native/src/input/RailSide.zig`); a JVM test, which cannot load the core, passes its own. */
    val railRules: RailRules = NativeRailRules,
    /** Makes the judge of the double tap on the rail's strip: the core's (`native/src/input/DoubleTap.zig`); a JVM test passes its own. */
    val railTaps: () -> RailTapJudge = ::NativeRailTapJudge,
    /** The shake that moves the rail: the core's (`native/src/sys/shake.zig`); a JVM test passes its own. */
    val railShake: RailShakeSource = NativeRailShake,
    /** The key sounds' rule and output stream: the core's (`native/src/audio/`); a JVM test passes its own. */
    keySoundCore: KeySoundCore = NativeKeySoundCore,
    /** The order of every tab of every connected remote (#507): the core's (`native/src/rex/GlobalTabs.zig`); a JVM test passes its own. */
    val globalTabs: io.github.yhzion.velo.ui.GlobalTabRules = io.github.yhzion.velo.ui.NativeGlobalTabRules,
    /** Whether a remote's Rex server is older than the latest Stable (#620): the core's (`native/src/rex/ServerVersion.zig`); a JVM test passes its own. */
    serverVersionRules: ServerVersionRules = NativeServerVersionRules,
    /**
     * The Android device name as it is now, read wherever it is asked, which is never the main thread: the
     * system's settings, which a JVM test stands in for (#640).
     */
    private val deviceName: () -> String? = { runCatching { Global.getString(context.contentResolver, Global.DEVICE_NAME) }.getOrNull() },
    /** The reply rules of a pane notification: the core's (`native/src/rex/PaneReply.zig`); a JVM test passes its own. */
    val replyRules: ReplyRules = NativeReplyRules,
    /**
     * Whether the app's resolved appearance is dark (#1116): each core draws with the palette of that appearance's slot.
     * The app passes its own and tells every change to [appearanceChanged]; without one a controller starts in the dark.
     */
    appIsDark: Boolean = true,
    /**
     * Where an appearance switch takes its pictures of the old look from (#1116): copies of the screen's windows and their
     * panes; a JVM test passes its own.
     */
    appearancePictures: AppearancePictures = PixelCopyAppearancePictures,
) {
    internal val closeOffers = io.github.yhzion.velo.ui.CloseOffers<HostConnection>()
    /** Compose as it is open, with its draft; null while it is closed. Here, so that an activity made again shows it (#1312). */
    internal var composing by mutableStateOf<OpenComposer?>(null)
        private set
    /** Upload to Shell Folder… as it is open, with its list and its run; as [composing] (#1359). */
    internal var shellUploading by mutableStateOf<OpenShellUpload?>(null)
        private set
    /** Whether something is open that a launch waits behind ([PaneNotificationLaunches.draftOpened]). */
    internal val drafting get() = composing != null || shellUploading != null
    private val main = Handler(Looper.getMainLooper())
    // The CA export comes first, on a thread of its own, so it runs beside the rest of start-up;
    // the cores connect once it ends (#253). See [TrustedCas.coreDirs]. What waits for it only
    // queues the read of the device name there (`readDeviceName` in the `init` below), and the
    // gate the cores wait on opens on SystemCalls: off the main thread, which is busy with the
    // first frame by then (HostConnection.dial).
    private val caDir = File(context.noBackupFilesDir, "user-cas")
    private val caLink = File(context.noBackupFilesDir, "system-cas")
    private val exported = TrustedCas.start(caDir, caLink, { it.run() }, last = TrustedCas.LastExport(File(context.noBackupFilesDir, "user-cas.source")) {
        TrustedCas.storeSources(context.applicationInfo.sourceDir)
    })
    /**
     * What the cores wait for before they connect: the export above, and then the device name, read on
     * [SystemCalls] once the export ended ([readDeviceName]). So no hello names the phone before its name is
     * known, and no binder call of the start waits on the main thread (#336, #640).
     */
    private val cas = TrustedCas.Ready { it.run() }
    /** Whether the app's window holds the input focus: off while a dialog, a menu window or a system dialog is up (#809's surface key bar swaps to the in-window bar then). */
    var windowFocused by mutableStateOf(true)
    // The terminal's glyph rasterizer, made as early, with its font files read ahead on a thread of their own: the
    // first connection, made below, asks for the line height at once, and reading the fonts here took a third of the
    // main thread's time before the first frame (#336). Its font is set once the settings are read.
    internal val rasterizer = GlyphRasterizer(context.assets).also { r ->
        prefetchFonts(r) { savedFontAssets(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)) }
    }
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val fonts = TerminalFonts(context.applicationContext)
    val settings = Settings(prefs, Tailnet.controlSettings(prefs), fonts::find)
    /**
     * What the app knows of the sensor a shake is felt with, for the core's rules ([RailRules.activeAction],
     * [RailRules.unselectable]): the code [RailShakeSource.askSensor] answered, or [RailNative.SENSOR_UNKNOWN] until it
     * has. It is asked once, here, but answered on a thread of its own: the first ask in a process is a binder call to
     * the sensor service, and a cold start's main thread does not wait for it, for any rail setting.
     *
     * Nothing flickers while the answer is on its way. The core counts a sensor not yet known as one: a saved Shake is
     * shown, can be picked and moves the rail as saved, so on a device that has a sensor (most) the answer changes
     * nothing. On one without, the answer turns a saved Shake into the double tap: the rail looks the same, and the
     * Switch action row, the only thing that shows it, is in the settings, which nobody opens within the milliseconds
     * the answer takes. Counting the sensor as missing until then would instead make every device with one show a
     * saved Shake as Double tap rail first.
     */
    var shakeSensor by mutableIntStateOf(RailNative.SENSOR_UNKNOWN)
        private set
    init {
        railShake.askSensor { shakeSensor = it }
    }
    val store = HostStore(prefs).also {
        it.migrate()
        it.savedForwards.unwritten = { Toast.makeText(context, "Couldn’t save the change to the ports Velo restores", Toast.LENGTH_LONG).show() }
    }
    init {
        // The rankings the removed dials learned (#422) stay on no phone.
        context.deleteSharedPreferences("next-actions")
    }
    internal val paneAlerts = PaneAlertStore(prefs, store)
    /** What each saved remote's Rex server last said, and the latest Stable (#620). */
    val rexServers = RexServers(context.getSharedPreferences("rex_servers", Context.MODE_PRIVATE), serverVersionRules)
    /** Reads the latest Stable when Velo comes to the foreground, as often as and while Velo checks its own update. */
    val rexStable = RexStableCheck(rexServers, automatic = { UpdateSettings.automatic(context.applicationContext) })
    internal val notifications = PaneNotifications(context.applicationContext, store, replyRules)
    internal val background = BackgroundConnection(context.applicationContext)
    private val clipboardContext = context.applicationContext
    /**
     * The key sounds (#385): the stream is open only while an activity is on screen, the Key sounds setting is on, the
     * phone rings, and a key bar is on screen or a sound was tried in the settings a moment ago ([KeySounds.preview]).
     * The key bar tells it each key's strokes ([KeySounds.stroke]).
     */
    internal val keySounds = KeySounds(
        context.applicationContext, keySoundCore,
        enabled = { settings.keySounds }, sound = { settings.keySound }, volume = { settings.keySoundVolume },
    ).also { sounds -> settings.onKeySoundSetting = sounds::settingChanged }
    /** Activities on screen; when it falls to 0 the background service takes over ([updateBackground]). */
    internal var resumedActivities = 0
        set(value) {
            val left = field > 0 && value == 0
            field = value
            // Each core hears it: the rule for a link asked for while Velo was away is the core's (#559).
            if (env.onScreen != (value > 0)) {
                env.onScreen = value > 0
                setting("onScreen", env.onScreen)
            }
            updateBackground()
            // Back on the phone, the leave for the local network may have been given in the settings (#716).
            if (value > 0) for (conn in remotes.all) conn.localNetworkAllowed()
            keySounds.foreground(value > 0)
            // A question asked on screen still waits: off screen the notification says so.
            if (left) for (q in sshQuestions.waiting()) postSshNotice(q.target)
        }

    /**
     * Where a link a Rex user asked this phone to open goes (#546): the workspace on screen sets it and takes it
     * back ([io.github.yhzion.velo.ui.UrlOpens]).
     */
    internal var urlOpenTaker: ((HostConnection, io.github.yhzion.velo.ui.UrlOpenRequest) -> Unit)? = null

    /**
     * Where an action a Rex user asked of this phone goes, other than a link (#803, #804): a session of one of its remotes to show,
     * the keyboard of the terminal on screen to open or close, a tab to mark or mute, a step of the places history, a scroll of the
     * pane on screen, a tab started with a saved shell, a saved host disconnected, or the shells a tab can run, listed. The
     * workspace on screen sets it and takes it back ([io.github.yhzion.velo.ui.RemoteActions]).
     */
    internal var actionTaker: ((HostConnection, io.github.yhzion.velo.ui.ActionRequest) -> Unit)? = null

    /**
     * What a program on [conn]'s shown, focused pane copied (#650): the core decided that, and read the copy to
     * its end. The app looks once more at the switch, at the remote on screen and at Velo being resumed, then writes
     * the phone's clipboard as Velo's own Copy does. Velo writes nothing while the person is not looking at it: a copy
     * that arrives while another app or a system dialog is in front is dropped, not kept for later. Android 13 and
     * later show their own notice of it.
     */
    private fun receiveProgramCopy(conn: HostConnection, text: String) {
        if (settings.programCopy && conn === active && resumedActivities > 0) io.github.yhzion.velo.ui.copyToClipboard(clipboardContext, text)
    }

    /**
     * A link for the phone to open, from [conn]'s core. Off screen nothing opens: Android lets no app behind
     * another start a browser, and nobody would see the forward question. Nor does anything open with the
     * remote's own switch off ([io.github.yhzion.velo.ui.urlOpenStop], #557): the core answers such a request
     * itself, and the app looks once more. The same for the screen: the core hears whether Velo is on it
     * ([resumedActivities]) and hands on no request that came while it was not (#559), and the app looks at
     * this moment's state.
     */
    private fun receiveUrlOpen(conn: HostConnection, request: io.github.yhzion.velo.ui.UrlOpenRequest) {
        val taker = urlOpenTaker
        val stop = io.github.yhzion.velo.ui.urlOpenStop(enabled = conn.openLinks, onScreen = resumedActivities > 0 && taker != null)
        if (stop != null || taker == null) conn.urlOpenLink.urlOpened(request.call, stop ?: io.github.yhzion.velo.ui.UrlOpenOutcome.Away)
        else taker(conn, request)
    }

    /**
     * An action other than a link, from [conn]'s core (#803). As for a link: off screen, with no workspace to perform it in, or with
     * the remote's own switch off, the app answers it itself ([io.github.yhzion.velo.ui.actionStop]); the core hears whether Velo is
     * on the phone's screen ([resumedActivities]) and hands on no request that came while it was not.
     */
    private fun receiveAction(conn: HostConnection, request: io.github.yhzion.velo.ui.ActionRequest) {
        val taker = actionTaker
        val stop = io.github.yhzion.velo.ui.actionStop(enabled = conn.openLinks, onScreen = resumedActivities > 0 && taker != null)
        if (stop != null || taker == null) conn.actionLink.actionPerformed(request.call, stop ?: io.github.yhzion.velo.ui.ActionOutcome.Away)
        else taker(conn, request)
    }

    /** The question a Rex action asks the person (#657), shown over the workspace ([io.github.yhzion.velo.ui.ScriptPromptHost]). */
    internal var scriptPrompt by mutableStateOf<io.github.yhzion.velo.ui.HeldPrompt?>(null)
    /** The workspaces on screen that show questions. */
    internal var promptHosts = 0
    /** The open connections: one for each server the saved remotes reach (#855). */
    internal val connections: Collection<HostConnection> get() = remotes.all
    /** The remotes connected now: with more than one, a question names the remote that asks. */
    internal val connectedRemotes: Int get() = remotes.all.count { it.state.status == "connected" }

    /**
     * A question from [conn]'s core, or the end of one ([io.github.yhzion.velo.ui.promptStep]). As for a link: with
     * the remote's own switch off (#557), off screen, or with no workspace to show it in, the app declines it, and
     * the server keeps it on the other devices. The phone shows one question: another remote's is refused as busy.
     * [remote] is the name of [conn]'s remote.
     */
    private fun receivePrompt(conn: HostConnection, prompt: io.github.yhzion.velo.ui.ScriptPrompt, remote: String) {
        val held = scriptPrompt
        when (io.github.yhzion.velo.ui.promptStep(prompt, conn.promptLink, held, conn.openLinks, resumedActivities > 0, promptHosts)) {
            io.github.yhzion.velo.ui.PromptStep.Show -> scriptPrompt = io.github.yhzion.velo.ui.HeldPrompt(conn.promptLink, prompt, remote)
            io.github.yhzion.velo.ui.PromptStep.Decline -> conn.promptLink.declined(prompt.call)
            io.github.yhzion.velo.ui.PromptStep.Busy -> conn.promptLink.declined(prompt.call, busy = true)
            io.github.yhzion.velo.ui.PromptStep.Close -> scriptPrompt = null
            io.github.yhzion.velo.ui.PromptStep.Ignore -> {}
        }
    }

    /**
     * Keep the process, and the connections, alive while the app is off screen ([BackgroundConnection]). Not for the
     * connections that [destroy] ends one by one: it stopped the service before.
     */
    internal fun updateBackground() {
        if (destroyed) return
        background.update(settings.stayConnected, resumedActivities > 0, remotes.all.size, remotes.all.sumOf { it.state.forwards.size }, remotes.all.sumOf { it.forwardsRestoring })
    }
    init {
        rasterizer.font = settings.font
        rasterizer.setStyleFaces(settings.styleFaces)
    }
    /** The leave Android 17 asks before the app reaches the phone's local network (#716), read when a remote is dialed. */
    internal val localNetwork = LocalNetworkAccess(context, NativeLocalNetworkRules)
    private val env = CoreEnv(
        // System and user CAs come through AndroidCAStore ([TrustedCas]): it leaves out the system CAs
        // the user turned off, and the app may not read cacerts-added itself. The directory keeps the
        // name it had when it held the user CAs only.
        caDirs = TrustedCas.coreDirs(caDir, caLink),
        cas = cas,
        pxPerSp = pxPerSp(context.resources),
        density = context.resources.displayMetrics.density,
        rasterizer = rasterizer,
        settings = settings,
        store = store,
        fencePrefix = if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            prefs.getString("debugFencePrefix", null).orEmpty() else null,
        logSelections = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        localNetwork = localNetwork,
        isDark = appIsDark,
    )
    /** The session this phone made last, on any of the remotes, for the sidebar to show (#1332). */
    internal val madeSession get() = env.madeSession
    private val resolver = context.contentResolver
    /** Set by [destroy], read on [SystemCalls] and the main thread. */
    @Volatile private var destroyed = false
    /**
     * Reads the device name ([deviceName]) on [SystemCalls] and keeps it where a core takes it as it dials
     * ([CoreEnv.deviceName]). Every read runs there, one at a time and in the order asked, and keeps its name there
     * and then: a name read earlier never lands after one read later, whichever of the two is a change's read and
     * whichever the first one. Each core is told once the read differs from what it has (#640), on the main thread,
     * which owns the remotes. [then] runs once the name is kept.
     */
    private fun readDeviceName(then: () -> Unit = {}) = SystemCalls.submit {
        if (destroyed) return@submit
        val name = deviceName()
        val changed = env.deviceName != name
        env.deviceName = name
        if (changed) main.post { if (!destroyed) remotes.all.forEach { it.refreshClientLabel() } }
        then()
    }
    /** The device name changed ([deviceNameObserver]): it is read again. */
    private fun rereadDeviceName() = readDeviceName()
    private val deviceNameObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = rereadDeviceName()
    }
    init {
        // Both on [SystemCalls], in this order, as its calls run one at a time: the registration goes before the
        // unregistration [destroy] queues, and the export's waiter is registered from that thread. The waiter's
        // action only queues the read there, whether the export ended already or ends on a thread of its own: so no
        // read runs on the main thread or on the export's thread, and no read waits on the main thread. The first
        // read goes before any core connects, which waits on [cas]; a connection made meanwhile is told the name
        // again as it dials.
        SystemCalls.submit { resolver.registerContentObserver(Global.getUriFor(Global.DEVICE_NAME), false, deviceNameObserver) }
        SystemCalls.submit {
            exported.whenReady { readDeviceName { cas.open() } }
        }
    }

    /**
     * Android's animator duration scale (#906): the cursor's Smooth movement follows it, so every core hears the cursor
     * setting again when it changes. Read here rather than by the settings screen, since Reduce Motion reaches the panes
     * whether or not Settings is open. The remotes belong to the main thread, so the setting is re-sent there, as
     * [readDeviceName] tells them a new name.
     */
    private fun readAnimatorScale() {
        val scale = Global.getFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        if (scale == env.animatorScale) return
        env.animatorScale = scale
        main.post { if (!destroyed) remotes.all.forEach { it.pushCursorSetting() } }
    }
    private val animatorObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = readAnimatorScale()
    }
    init {
        // Both on [SystemCalls], as the device name is (#336): registering an observer on the main thread held the
        // first frame, and the first read is a binder call of its own. Until the read lands a remote is dialed with
        // the animations' default; a scale that differs re-sends the cursor setting to every remote when it arrives,
        // and the observer covers what changes after the registration.
        SystemCalls.submit {
            if (!destroyed) resolver.registerContentObserver(Global.getUriFor(Global.ANIMATOR_DURATION_SCALE), false, animatorObserver)
        }
        SystemCalls.submit { if (!destroyed) readAnimatorScale() }
    }
    private val tailnetDir = File(context.filesDir, "tailscale")
    private val sshDir = File(context.filesDir, "ssh")
    /** The SSH values' own prefs file, which no backup or device transfer takes; an earlier build's values move there once. */
    private val sshPrefs = context.getSharedPreferences(SshSecrets.PREFS, Context.MODE_PRIVATE).also { moveSshPrefs(prefs, it) }

    /**
     * The phone key, imported keys, saved passwords and trusted host keys. A change of the keys
     * (import, remove, replace) goes to the pool at once, on the thread that made it, under
     * [sshSecrets]' lock ([sshKeys]).
     */
    val sshSecrets: SshSecrets = SshSecrets(sshPrefs, KeystoreSealer(), keysChanged = { if (sshInitDone) sshKeys.giveChanged() })

    /**
     * Gives the pool the keys ([SshKeyGiver]), on threads of their own (Keystore work): keys the
     * Keystore could not open are given again on its backoff, and a change of the keys connects
     * again the ssh remotes stopped on `key_refused` ([reconnectKeyRefused]). [destroy] closes it.
     */
    private val sshKeys: SshKeyGiver = SshKeyGiver(sshSecrets, { SshNative.setIdentities(it) },
        main = object : MainQueue {
            override fun post(r: Runnable) { main.post(r) }
            override fun postDelayed(r: Runnable, ms: Long) { main.postDelayed(r, ms) }
            override fun remove(r: Runnable) = main.removeCallbacks(r)
        },
        background = { Thread(it, "ssh-keys").start() },
        clock = SystemClock::elapsedRealtime,
        changed = { reconnectKeyRefused() },
        log = { Log.w(SSH_LOG, it) },
    )
    private val sshNotices = SshQuestionNotices(context.applicationContext)

    /** The SSH pool's questions: answered from [sshSecrets], or [SshQuestions.pending] for the user. */
    val sshQuestions = SshQuestions(NativeSshPool, sshSecrets,
        notices = object : SshQuestions.Notices {
            override fun ask(question: SshQuestion) { if (resumedActivities == 0) postSshNotice(question.target) }
            override fun clear(target: String) = sshNotices.cancel(target)
        },
        log = { Log.i(SSH_LOG, it) },
        reconnect = { target -> (sshConnection(target) ?: routedConnection(target))?.reconnect() },
        through = ::needing,
        remoteOf = { target -> sshRemoteFor(target)?.url },
    )

    /** Reads the pool's questions, one at a time ([SshQuestionReader]); [destroy] shuts it. */
    private val sshReads = Executors.newSingleThreadExecutor { Thread(it, "ssh-questions").apply { isDaemon = true } }
    private val sshQuestionReader = SshQuestionReader(
        pool = NativeSshPool,
        background = { sshReads.execute(it) },
        post = { main.post(it) },
        handle = sshQuestions::handle,
        loginsNow = sshQuestions::loginsNow,
        handleOf = { live, logins -> sshQuestions.handle(live, logins) },
    )

    /** [SshNative.init] succeeded: a change of the keys goes to the pool. Set on the setup thread. */
    @Volatile private var sshInitDone = false
    /**
     * The pool's setup ([startSsh]) is done, with the keys given to it that could be opened. Main
     * thread. Compose state: the SSH details panel reads again what the pool remembers once it
     * runs ([sshPoolReady]).
     */
    private var sshReady by mutableStateOf(false)
    /** Whether the SSH pool's setup is done: from then on [sshKept] asks the pool, and a server socket can be forgotten. */
    val sshPoolReady: Boolean get() = sshReady
    /** [startSsh]'s thread runs. Main thread. */
    private var sshStarting = false
    /** When each ssh remote entered `reconnecting` ([reconnectingSince]), on [SystemClock.elapsedRealtime]. Main thread. */
    private val sshReconnectingSince = HashMap<String, Long>()

    /**
     * The login the user asked for, and whether the browser has its page: one for the process, so the start screen and
     * the settings share it, and leaving a screen or the Activity being made again does not forget a login under way.
     */
    val tailnetLogin = TailnetLogin(startNode = { setTailnet(true) })

    init {
        Tailnet.watchNetwork(context.applicationContext)
        // Before the connections are made: one made while the node starts waits for it.
        if (settings.tailnet && Tailnet.state == TailnetState.Off) startTailnet()
    }

    /**
     * The places the person visited (#634), with what Compose reads of them. The app's own, as [remotes] is: it lives
     * through every reconnect and whoever's workspace is drawn, and is saved nowhere. Before [remotes]: each
     * connection is told of it as it is made.
     */
    internal val places = PlaceMemory()

    /**
     * The ssh logins whose connection the pool is still dropping ([sshLoginClosed]), each with what runs on main once
     * it ended: a remote is not opened again before that, so the drop cannot reach its new login (#630).
     */
    private val sshClosing = HashMap<String, MutableList<() -> Unit>>()

    // A node that never ran (no login yet) is not waited for: the system network is the only way.
    private val remotes = RemoteConnections(store, extraClosed = { url -> if (isSshLocator(url)) sshLoginClosed(url) }) { url, initiallyParked, onConnectivityChanged ->
        val remote = store.remotes().first { it.url == url }
        val activityTargets = PaneAlertTargets(remote.id, paneAlerts)
        // An ssh login's first dial waits for the pool, whose setup runs on its own thread;
        // its first status may be the one it starts with, so the poll is not left to a change.
        if (isSshLocator(url)) {
            startSsh()
            sshQuestions.opened(url, sshHops(url))
            main.post { pollSshQuestions() }
        }
        HostConnection(
            url, env,
            initiallyParked = initiallyParked,
            waitForNode = firstDialWaits(url, nodeStarting(), sshReady),
            onConnectivityChanged = onConnectivityChanged,
            onStatusChanged = ::sshStatusChanged,
            onReconnect = { conn ->
                if (isSshLocator(conn.url)) {
                    sshQuestions.retry(conn.url)
                    pollSshQuestions()
                }
            },
            onForwardsChanged = ::updateBackground,
            onCloseSettled = closeOffers::settled,
            onServerSaid = { state -> rexServers.seen(remote.id, state, System.currentTimeMillis()) },
            updateActivityTargets = update@{ conn, state ->
                val targets = activityTargets.update(state.sessions, state.blocks) ?: return@update
                conn.activityReadState.manual.retain(state.sessions)
                conn.activityReadState.retainTargets(targets)
                conn.watchPanes(targets)
            },
        ).also { conn ->
            conn.placeVisits = places.visits
            conn.receivePaneReport = { c, report ->
                val label = saved.firstOrNull { it.id == remote.id }?.label ?: remote.label
                val alerts = activityTargets.receive(label, c.state.sessions, report)
                c.activityReadState.update(report.target, paneAlerts.records(remote.id, report.target))
                if (c.state.status == "connected") c.noteActivity()
                deliver(alerts, c)
            }
            conn.watchPanes(paneAlerts.forRemote(remote.id).map { sub -> sub.target }.toSet())
            conn.receiveUrlOpen = ::receiveUrlOpen
            conn.receiveAction = ::receiveAction
            conn.receiveProgramCopy = ::receiveProgramCopy
            // The name the pane alerts give this remote.
            conn.receivePrompt = { c, prompt -> receivePrompt(c, prompt, saved.firstOrNull { it.id == remote.id }?.label ?: remote.label) }
        }
    }

    init {
        // Before any sweep can run: the machines of the remotes the user disconnected are not probed (#630).
        Tailnet.quiet(remotes.saved)
    }

    private fun deliver(alerts: List<PaneAlert>, conn: HostConnection) {
        val visible = conn.visibleActivityPanes
        val foreground = resumedActivities > 0
        for (alert in alerts) {
            val sub = alert.subscription
            val enabled = paneAlerts.find(sub.remote, sub.target)?.enabled(alert.kind) ?: settings.posts(alert.kind)
            if (alert.kind == PaneAlertKind.Terminal) {
                notifications.deliverTerminal(alert, settings, enabled, conn.activityReadState.manual,
                    foreground = foreground, visible = sub.target in visible) {
                    paneAlerts.rememberRoute(sub, notifications.activeTokens())
                }
                // Terminal reports arrive individually, never as part of a status baseline.
                return
            }
            if (!foreground && settings.activityNotices && enabled) {
                // A notification that can be answered shows what the pane's screen ends with (#32). Only Rex's own terminal
                // has that text to read (#1220); for any other pane the notification goes without it, as for one unread.
                notifications.post(alert, screen = { lines ->
                    if (conn.state.shellBlock(sub.target.block)) conn.paneScreen(sub.target.session, sub.target.block, lines)
                    else main.post { lines(null) }
                }) {
                    paneAlerts.rememberRoute(alert.subscription, notifications.activeTokens())
                }
            }
        }
        if (!settings.activitySounds) return
        val sound = alerts.filter { (!foreground || it.subscription.target !in visible) && settings.plays(it.kind) &&
            (foreground || notifications.access(it.kind) == NotificationAccess.Allowed)
        }.minByOrNull { it.kind.priority } ?: return
        notifications.play(sound.kind, settings.soundFor(sound.kind), settings.activityVolume)
    }

    /** The remotes saved on the phone, in the order saved. */
    val saved: List<Remote> get() = remotes.saved
    /** The sidebar's remote rows: [saved], with the active remote the user removed ([removed]) where it was. */
    val rows: List<Remote> get() = remotes.rows
    /** The active remote after the user removed it; its row stays until they leave it. */
    val removed: Remote? get() = remotes.removed
    /** The connection the workspace draws; null when no remote is saved. */
    val active: HostConnection? get() = remotes.active
    val activeRemote: Remote? get() = remotes.activeRemote

    private val tailnetNotice = TailnetNotice(context.applicationContext, prefs)

    private val onTailnetState: (TailnetState, TailnetState) -> Unit = { was, now ->
        tailnetNotice.onState(now, settings, onScreen = resumedActivities > 0)
        remotes.all.forEach { it.refreshClientLabel() }
        val redial = redialOn(was, now)
        if (redial != Redial.None) Log.i("velo.tailnet", "redial $redial")
        when (redial) {
            Redial.All -> reconnectAll()
            Redial.Waiting -> remotes.all.forEach { it.dialIfWaiting() }
            Redial.None -> {}
        }
    }

    internal val defaultNetwork = DefaultNetwork(context.applicationContext, ::retryAfterNetworkReturn)

    /** The leave for the phone's local network was asked for (#716): a remote that waited for it dials when it is given. */
    fun localNetworkAnswered() = remotes.all.forEach { it.localNetworkAllowed() }

    init {
        TailnetNotice.stopWatching()
        Tailnet.addStateListener(onTailnetState)
        // The node outlives a controller: it may have come back while none listened.
        if (Tailnet.state is TailnetState.Running) tailnetNotice.clear()
    }

    /** Run the app's own Tailscale node (or stop it); the choice persists. Retries a node that failed. */
    fun setTailnet(on: Boolean) {
        settings.saveTailnet(on)
        // A node that closed by itself is Off already, and turning it off changes no state.
        if (!on) tailnetNotice.clear()
        if (on) {
            // A logged-out node starts again too: only a new start gives it a login page.
            if (Tailnet.state == TailnetState.Off || Tailnet.state == TailnetState.LoggedOut || Tailnet.state is TailnetState.Error) startTailnet()
        } else if (Tailnet.state != TailnetState.Off) {
            Tailnet.stop()
            reconnectAll()
        }
    }

    /**
     * The node sends its logs to Tailscale, or does not (#787); the choice persists. The node reads it when it
     * starts, so turning the switch on starts the node again, as renaming it does, and its sign-in stays; turning it
     * off changes nothing until the next start. A node that was off is switched on when the switch is turned on, as
     * by a log in: the switch is under the node's own, and turning it on means running it. Turning it off while the
     * node is off leaves it off.
     */
    fun setTailnetSendLogs(on: Boolean) {
        settings.saveTailnetSendLogs(on)
        when {
            settings.tailnet -> {
                startTailnet()
                reconnectAll()
            }
            on -> setTailnet(true)
            else -> {}
        }
    }

    /** Rename the node; a running node restarts under the new name. */
    fun setTailnetName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean == settings.tailnetName) return
        settings.saveTailnetName(clean)
        if (settings.tailnet) {
            startTailnet()
            reconnectAll()
        }
    }

    /** A changed origin needs a fresh start; never open the old node's outstanding login page. */
    fun logInToTailnet(uri: UriHandler, input: String) {
        val origin = controlOrigin(input) ?: return
        val state = Tailnet.state
        if (origin != settings.tailnetControlUrl) {
            if (settings.tailnetControlLocked || state is TailnetState.Running || state == TailnetState.Starting || state is TailnetState.LockedOut) return
            settings.tailnetControl.select(origin)
            settings.saveTailnet(true)
            tailnetLogin.start(::startTailnet)
        } else if (state is TailnetState.NeedsLogin) {
            tailnetLogin.open(uri, state.url)
        } else {
            tailnetLogin.start()
        }
    }

    /** Reopen only the page the node still has. Never select a server or start a new login from a stale tap. */
    fun reopenTailnetPage(uri: UriHandler) {
        val page = Tailnet.state as? TailnetState.NeedsLogin ?: return
        tailnetLogin.open(uri, page.url)
    }

    /** Log out through the node without changing the switch, or the logs switch. */
    fun logoutTailnet() {
        if (!settings.tailnetControlLocked) return
        Tailnet.logout(tailnetDir, settings.tailnetName, settings.tailnetControlUrl, settings.tailnet, settings.tailnetSendLogs)
        if (settings.tailnet) reconnectAll()
    }

    private fun startTailnet() = Tailnet.start(tailnetDir, settings.tailnetName, settings.tailnetControlUrl, settings.tailnetSendLogs)

    /** The connection of the row [remote]: a saved remote's, the removed active one's, or that of the saved remote through which the same server is connected (#855). */
    fun connectionOf(remote: Remote): HostConnection? = remotes.connectionOf(remote)

    /** The connection [remote] has of its own, not the one another saved remote keeps for the same server (#855): for a list with each connection once. */
    fun ownConnection(remote: Remote): HostConnection? = remotes.ownConnection(remote)

    /** The saved remote whose connection reaches the server [remote]'s address reaches, when [remote] is the extra one of the two (#855); else null. */
    fun sameServerAs(remote: Remote): Remote? = remotes.sameServerAs(remote)

    /** The connection of the saved remote [id], for an answer from a notification ([PaneReplyService]); null when it is not saved, or is disconnected (#630). */
    internal fun savedConnection(id: String): HostConnection? = saved.firstOrNull { it.id == id }?.let(::connectionOf)

    /**
     * Make the saved remote at [url] the one the workspace draws. One the user disconnected is not opened for that:
     * [connectOffer] asks instead (#630), so nothing is sent to it until the person connects it.
     */
    fun activate(url: String) {
        val remote = remoteWithUrl(saved, url)
        if (remote?.disconnected == true) {
            connectOffer = remote
            return
        }
        val before = activeRemote
        remotes.activate(url)
        // Another remote became the one drawn: the person went to it, and the place it shows is a visit when it shows (#634).
        if (activeRemote != before) places.visits.wentToRemote(hostKey(activeRemote?.url ?: url))
    }

    /** Move the saved remote [id] just before the row [before], or to the end for null (#317). No server is told. */
    fun moveRemote(id: String, before: String?) = remotes.move(id, before)

    /**
     * Save a remote on the phone and connect to it: a server found on the tailnet, a typed
     * URL or a scanned QR code. [route] is what its Advanced rows hold for an ssh login (#886),
     * kept on the phone before the remote's connection opens, as that dials by it (#887).
     * Returns the label of the saved remote that already has [url] (nothing changes, the route
     * it keeps included), else null. No server is told.
     */
    fun addRemote(label: String, url: String, route: SshRouteDraft = SshRouteDraft()): String? {
        // Kept first, and only for an address no saved remote has: the connection opens inside the add, with the pool
        // already given the kept route.
        if (remoteWithUrl(saved, url) == null) saveSshRoute(url, route)
        val taken = remotes.add(label, url)
        // It became the active remote: the person is at its place (#634).
        if (taken == null && activeRemote?.let { hostKey(it.url) == hostKey(url) } == true) places.visits.wentToRemote(hostKey(url))
        return taken
    }

    /**
     * Keep what the Advanced rows hold for the ssh login [url] (#886, [HostStore.saveSshRoute]) and give it to the
     * SSH pool, which keeps routes in memory and dials a login by the one it was last given (#887). A connection open
     * meanwhile goes on as it was; its next login takes the new route. Returns what the store does. Main thread.
     */
    fun saveSshRoute(url: String, draft: SshRouteDraft): Boolean {
        val kept = store.saveSshRoute(url, draft)
        if (kept) pushSshRoute(url)
        return kept
    }

    /** The remote just saved by an address form, while its first connection or login finishes. */
    var pairingRemoteId by mutableStateOf(prefs.getString("pairingRemoteId", null))
        private set

    fun pairRemote(label: String, url: String, route: SshRouteDraft = SshRouteDraft()): String? {
        val existing = addRemote(label, url, route)
        if (existing == null && !url.startsWith("/")) {
            setPairingRemote(remoteWithUrl(saved, url)?.id)
        }
        return existing
    }

    private fun setPairingRemote(id: String?) {
        pairingRemoteId = id
        prefs.edit().putString("pairingRemoteId", id).apply()
    }

    fun finishPairing() {
        setPairingRemote(null)
        tailnetLogin.done()
        tailnetLogin.cancel()
    }

    /**
     * The ssh remote Add Remote in Settings just saved, whose details (jump hosts, proxy) Settings offer next. It is kept here, in
     * memory, and not in the settings' page: saving the remote opens its first connection, whose screen takes the place of the
     * settings until it ends, and the settings are made again after it. It is of one remote, by its id, and of the opening of the
     * settings that added it ([AddedRemoteOffer.opening]).
     */
    var addedRemoteOffer by mutableStateOf<AddedRemoteOffer?>(null)
        private set

    /**
     * Add Remote in the settings opened as the [opening]th ([SettingsSession.generation]): saves the remote as [pairRemote] does and
     * makes the offer of its details when it is an ssh login. Every remote saved this way replaces the offer, an ssh login with its own
     * and any other address with none; an address that was saved already leaves it as it is. Gives the label of the remote that has the
     * address, else null.
     */
    fun addRemoteInSettings(label: String, url: String, route: SshRouteDraft, opening: Int): String? {
        val taken = pairRemote(label, url, route)
        if (taken == null) {
            addedRemoteOffer = if (isSshLocator(url)) remoteWithUrl(saved, url)?.let { AddedRemoteOffer(it.id, opening) } else null
        }
        return taken
    }

    fun clearAddedRemoteOffer() { addedRemoteOffer = null }

    /** Rename the saved remote [id] on this phone; a blank [label] changes nothing. No server is told. */
    fun renameRemote(id: String, label: String) = remotes.rename(id, label)

    /** Give the saved remote [id] the icon [icon] (its id) on this phone. No server is told. */
    fun setRemoteIcon(id: String, icon: String) = remotes.setIcon(id, icon)

    /**
     * Forget the remote [id]: it leaves the phone with its reconnect token and last session,
     * and its connection is destroyed. An ssh remote also forgets the host key trusted for its
     * computer when no other saved remote reaches it (#795), so the next login there shows the
     * key and waits for Trust again. No server is told.
     */
    fun removeRemote(id: String) {
        if (pairingRemoteId == id) finishPairing()
        val url = saved.firstOrNull { it.id == id }?.url
        if (id == addedRemoteOffer?.remoteId) clearAddedRemoteOffer()
        // Read before the remote goes, as its record goes with it (#886).
        val hops = if (url != null && isSshLocator(url)) sshHops(url) else emptyList()
        remotes.remove(id)
        Tailnet.quiet(remotes.saved)
        for (token in paneAlerts.postedTokens(id)) for (kind in PaneAlertKind.entries) notifications.cancel(token, kind)
        paneAlerts.removeRemote(id)
        rexServers.forget(id)
        // The remote left [saved] already, so a key kept there keeps this one's too: another remote's to the same
        // computer, and the jump host of another remote's route (#887), which goes on being logged in to for it.
        val forgotten = url?.let { forgottenHostPort(it, saved, ::sshHops) }
        if (url != null) ConnectionEnds.forget(url)
        if (url != null && isSshLocator(url)) {
            // After the connection: its core no longer dials. This frees a dial waiting on a
            // question. On a thread of its own: closing the connection and writing
            // host-endpoints.json (fsync) is disk and network work. Its route goes with the
            // remote, so the pool is told that too (#887).
            if (sshInitDone) Thread({ pushSshRoute(url); SshNative.forget(url) }, "ssh-forget").start()
            // Its saved password stays while a saved remote still uses its login: the login itself, or the jump host of a
            // saved remote's route, whose chain is asked for nothing the person answered for it already.
            sshQuestions.removed(url, hops, forgetPassword = forgetsSavedPassword(url, saved, ::sshHops))
            sshReconnectingSince.remove(url)
        }
        forgotten?.let(sshSecrets::forgetHostKey)
        // The jump hosts of its route that no saved remote reaches any more go with it as a remote of their own would
        // (#887, R74.11): the key of each computer nobody reaches any more, and the password of each hop login nobody
        // uses any more, even when another user's remote to the same computer keeps the computer's key.
        for (hop in hops) {
            forgottenHostPort(hop, saved, ::sshHops)?.let(sshSecrets::forgetHostKey)
            if (forgetsSavedPassword(hop, saved, ::sshHops)) sshQuestions.forgetPassword(hop)
        }
    }

    /**
     * The saved remote that is disconnected and was asked for (#630): its row was tapped, or the palette named it.
     * While it is set the offer to connect it is on screen ([io.github.yhzion.velo.ui.ConnectRemoteDialog]);
     * "Not now" clears it ([dismissConnectOffer]). Nothing is sent to the remote meanwhile.
     */
    var connectOffer by mutableStateOf<Remote?>(null)
        private set

    fun dismissConnectOffer() {
        connectOffer = null
    }

    /**
     * Close the connection of the saved remote [id] and keep it on this phone (#630): its row, its name and icon, its
     * reconnect token, its last session and what the phone remembers for its SSH login stay, and Velo sends nothing to
     * it until [connectRemote]. It asks nothing, as it loses nothing. An ssh remote's login under way goes with its
     * questions. Was it the remote the workspace draws, another one is, or the start screen shows. An unknown [id],
     * or a remote already disconnected, changes nothing: its login is not dropped a second time. No server is told.
     */
    fun disconnectRemote(id: String) {
        val remote = saved.firstOrNull { it.id == id && !it.disconnected } ?: return
        if (pairingRemoteId == id) finishPairing()
        if (connectOffer?.id == id) connectOffer = null
        remotes.disconnect(id)
        Tailnet.quiet(remotes.saved)
        if (isSshLocator(remote.url)) sshLoginClosed(remote.url)
        updateBackground()
    }

    /**
     * Open the saved remote [id] again after a Disconnect, with the token the phone kept for it (#630). It becomes
     * the remote the workspace draws when [makeActive] (the person chose Connect in the offer, or on the start
     * screen), or when no other remote is drawn. An unknown [id], or one that is not disconnected, changes nothing.
     * No server is told.
     */
    fun connectRemote(id: String, makeActive: Boolean = false) {
        if (connectOffer?.id == id) connectOffer = null
        val url = saved.firstOrNull { it.id == id }?.url ?: return
        val closing = sshClosing[url]
        if (closing != null) {
            // The pool is still dropping the login Disconnect closed (#630): the remote opens once that ended, so the
            // drop cannot reach the new login, and never before.
            closing += { connectRemote(id, makeActive) }
            return
        }
        remotes.connect(id, makeActive)
        Tailnet.quiet(remotes.saved)
        updateBackground()
    }

    /**
     * The connection of the ssh remote [url] was closed on purpose ([disconnectRemote]): the pool drops its login
     * under way, with the questions it asked, and its remembered socket, which the next login probes again. A list of
     * the pool's questions read before now is not that login's ([SshQuestions.disconnected]), and it installs no phone
     * key. What the phone remembers for the login stays: its trusted host key and a saved password.
     */
    private fun sshLoginClosed(url: String) {
        sshQuestions.disconnected(url, sshHops(url))
        sshReconnectingSince.remove(url)
        pollSshQuestions()
        // No pool ran when this remote's connection was made, so it holds no login of it.
        if (!sshInitDone) return
        // On a thread of its own: closing the pool's connection and writing host-endpoints.json (fsync) is disk and
        // network work. What waits for it runs on main once it ended.
        sshClosing.getOrPut(url) { mutableListOf() }
        Thread({
            try { SshNative.forget(url) } finally { main.post { sshClosing.remove(url)?.forEach { it() } } }
        }, "ssh-forget").start()
    }

    /**
     * What the phone remembers for the login of the ssh remote [url] ([io.github.yhzion.velo.ui.RemoteDetailsPanel]): the
     * host key trusted for its `host:port`, the pool's server socket and refusal, and whether a
     * password is saved. Null for a remote that is not an ssh login. Nothing is opened (no
     * Keystore work), but the pool is asked, or before it starts its file is read
     * ([rememberedFor]): call it off the main thread.
     */
    internal fun sshKept(url: String): SshKept? {
        val runs = sshInitDone
        return readSshKept(url, sshSecrets, poolRuns = runs) {
            rememberedFor(it, runs, pool = { login -> SshNative.remembered(login) }, file = { readEndpointsFile(sshDir) }, now = System.currentTimeMillis() / 1000)
        }
    }

    /**
     * Forget the host key trusted for the ssh remote [url]'s `host:port` (every login to it): the
     * next login shows the key and waits for the user's Trust, as for a host the phone never met.
     * The passwords saved for the logins to it go too (#29), so that login asks for the password.
     * A connection already logged in carries on. Prefs only: any thread.
     */
    fun forgetHostKey(url: String) = forgetTrustedHostKey(sshSecrets, url)

    /**
     * Forget the server socket the pool remembers for the ssh remote [url], and a refusal of its
     * forward: the next login probes again. The open connection stays. The pool writes
     * `host-endpoints.json` (fsync): call it off the main thread. 0, or the pool's error
     * ([SshNative.forgetSocket]); 0 when there is no pool yet, which forgets nothing (the SSH
     * details panel offers no Forget then: [SshKept.poolRuns]).
     */
    fun forgetServerSocket(url: String): Int {
        if (!isSshLocator(url) || !sshInitDone) return 0
        return SshNative.forgetSocket(url).also { if (it != 0) Log.w(SSH_LOG, "forget socket: $it") }
    }

    /** Forget the password saved for the ssh remote [url]: the next login that needs one asks for it. Main thread ([SshQuestions]). */
    fun forgetPassword(url: String) {
        if (isSshLocator(url)) sshQuestions.forgetPassword(url)
    }

    /** The notification of an SSH question was tapped: show the remote whose login waits ([SshQuestions.pending] holds the question). */
    internal fun openSshQuestion(target: String) {
        sshRemoteFor(target)?.let { activate(it.url) }
    }

    /** The app's node is starting and has run before: a first dial waits for it ([HostConnection]). */
    private fun nodeStarting() = Tailnet.state == TailnetState.Starting && settings.tailnetRan

    /**
     * Make the SSH pool, which keeps its server sockets in `files/ssh`, and give it the keys (the
     * phone key made on first use), on a thread of its own: the native library and the Keystore
     * stay off the main thread. It runs once, when the first ssh connection is made; a process
     * without ssh remotes never loads it. Meanwhile the ssh connections wait ([firstDialWaits]);
     * then they dial ([dialsWhenSshReady]). One that dials first anyway reads `ssh_not_ready`,
     * which the core retries. After an init that failed, the native side remembers it, and a dial
     * reads `ssh_unavailable` instead, which stops the core until Reconnect. A setup that throws
     * counts as failed too ([setUpSshPool]), and the app stays up.
     */
    private fun startSsh() {
        if (sshReady || sshStarting) return
        sshStarting = true
        Thread({
            val ok = setUpSsh()
            main.post {
                sshStarting = false
                sshReady = ok
                // The pool is made: every saved ssh remote's route is its own before one dials (#887).
                if (ok) for (remote in saved) if (isSshLocator(remote.url)) pushSshRoute(remote.url)
                // A failed setup does not hold the dials: the core says why it cannot connect.
                for (remote in saved) if (dialsWhenSshReady(remote.url, nodeStarting() && ok)) connectionOf(remote)?.dialIfWaiting()
                pollSshQuestions()
            }
        }, "ssh-setup").start()
    }

    /** [startSsh]'s thread: false when the pool could not be made. */
    private fun setUpSsh(): Boolean = setUpSshPool(
        init = {
            sshDir.mkdirs()
            SshNative.init(sshDir.path)
        },
        giveKeys = {
            sshInitDone = true
            sshKeys.give()
        },
        log = { Log.w(SSH_LOG, it) },
    )

    /**
     * The keys the pool offers changed ([SshKeyGiver]): each ssh remote stopped on `key_refused`
     * connects again, once ([reconnectsAfterKeysChange]); the key its host wants may be there now.
     * A remote whose Reconnect waits for the keys ([reconnect]) dials then instead. This is the
     * one way a stopped remote is redialled without a tap, and its failure is shown as the core's
     * own retries are, not as the answer to a tap ([HostConnection.reconnect], #292). Main thread.
     */
    private fun reconnectKeyRefused() {
        val conns = saved.mapNotNull(::ownConnection).distinct()
        val urls = reconnectsAfterKeysChange(conns.map { SshDialState(it.url, it.state.status, it.stoppedOn) }, sshKeys.waiting).toSet()
        for (conn in conns) if (conn.url in urls) conn.reconnect(byUser = false)
    }

    /**
     * The app came to the foreground (#801): a core that is waiting between two tries dials now, so
     * opening the app starts its tries over from the first gap as a new process's do, also while
     * [BackgroundConnection] kept the process, and its cores, alive. The core wakes only that wait:
     * a dial in progress, a connected remote, a login stopped on a failure retrying cannot fix, a
     * waiting SSH question and a stream's own wait are left as they are, and nothing is replaced or
     * cleared — a wake that comes while a dial is in progress is only remembered for the failure
     * that dial ends in ([HostConnection.wakeBetweenTries]). Main thread.
     */
    fun retryOnForeground() {
        for (conn in remotes.all) conn.wakeBetweenTries()
    }

    /** Wake only a core in retry backoff. A first dial, an SSH question or a stopped login has no wait to shorten. */
    private fun retryAfterNetworkReturn() {
        // The node that is not connected counts its 15 seconds from the network's return (#788).
        Tailnet.networkReturned()
        for (conn in remotes.all) {
            if (!conn.retryOnNetworkReturn || conn.url in sshQuestions.needsAnswer.value || conn.url in sshKeys.waiting) continue
            conn.reconnect(byUser = false)
        }
    }

    /**
     * The user's Reconnect of [conn] (the rail, the empty pane area, the palette). An ssh login
     * while a key the Keystore could not open is left out first gives the pool the keys again,
     * then dials ([SshKeyGiver.reconnect]): a key that opens now goes with this login. Main thread.
     */
    fun reconnect(conn: HostConnection) {
        if (isSshLocator(conn.url)) sshKeys.reconnect(conn.url) { conn.reconnect() } else conn.reconnect()
    }

    private fun sshConnection(target: String): HostConnection? =
        saved.firstOrNull { hostKey(it.url) == hostKey(target) }?.let(::connectionOf)

    /** The connection of the first saved remote not disconnected that is reached through the jump host [target] (#887). */
    private fun routedConnection(target: String): HostConnection? = routedThrough(target).firstNotNullOfOrNull(::connectionOf)

    /** The saved remote a login's question is for ([remoteOfLogin]): its own, or for a jump host, one reached through it, a remote with a connection open first (#887). */
    private fun sshRemoteFor(target: String): Remote? = remoteOfLogin(target, saved, ::sshHops) { ownConnection(it) != null }

    private fun postSshNotice(target: String) {
        sshRemoteFor(target)?.let { sshNotices.post(target, it.label) }
    }

    /** The jump hosts of the ssh remote [url]'s kept route (#887), as the pool names a login: none for a remote reached by its own address. */
    private fun sshHops(url: String): List<String> = store.sshRoute(url)?.jumps.orEmpty().mapNotNull { checkJump(it).url }

    /** The saved remotes whose kept route reaches them through the jump host [hop] (#887), in the order saved. */
    private fun routedThrough(hop: String): List<Remote> = saved.filter { remote -> sshHops(remote.url).any { hostKey(it) == hostKey(hop) } }

    /**
     * The saved remotes, by URL, with a connection open, whose login needs the login [target]'s (#887): the remote at that
     * address, and those reached through it as a jump host. The pool logs in to a jump host for them, and that login is theirs.
     */
    private fun needing(target: String): List<String> {
        val key = hostKey(target)
        return saved.filter { remote -> ownConnection(remote) != null && (hostKey(remote.url) == key || sshHops(remote.url).any { hostKey(it) == key }) }
            .map { it.url }
    }

    /**
     * Hand the pool the route kept for the ssh login [locator], as the store keeps it ([HostStore.sshRouteJson]; ""
     * where nothing is kept: the login by its own address). The pool keeps routes in memory only, and dials a login by
     * the route it was last given (#887): so a route kept, changed or gone is given at once ([saveSshRoute],
     * [removeRemote]), and the pool is given every saved remote's as it is made ([startSsh]), which covers all that
     * was kept while there was no pool. Nothing is written; any thread.
     */
    private fun pushSshRoute(locator: String) {
        if (!sshInitDone) return
        val json = store.sshRouteJson(locator).orEmpty()
        SshNative.setRoute(locator, json)
    }

    private fun sshStatusChanged(conn: HostConnection) {
        if (!isSshLocator(conn.url)) return
        // A try the backoff planned while the phone slept (the handler's clock stops then).
        sshKeys.tryIfDue()
        val since = reconnectingSince(sshReconnectingSince[conn.url], conn.state.status, SystemClock.elapsedRealtime())
        if (since == null) sshReconnectingSince.remove(conn.url) else sshReconnectingSince[conn.url] = since
        // Through its jump hosts, it logged in to each on the way (#887): a failure at one is no longer what stopped it.
        if (conn.connected) {
            ConnectionEnds.reached(conn.url)
            sshQuestions.connected(conn.url, sshHops(conn.url))
        }
        pollSshQuestions()
    }

    /** The delay the next read of the pool's questions was scheduled with; null when none is. */
    private var sshPollDelay: Long? = null
    private val sshPoll = object : Runnable {
        override fun run() {
            // One read after the last reason to poll ends: a question the pool dropped leaves the screen.
            sshQuestionReader.poll()
            val next = sshPollMs()
            sshPollDelay = next
            if (next != null) main.postDelayed(this, next)
        }
    }

    private fun sshPollMs(): Long? = if (!sshReady) null else questionPollMs(
        saved.mapNotNull { remote ->
            ownConnection(remote)?.let { conn ->
                SshDialState(conn.url, conn.state.status, conn.stoppedOn, conn.waitingToDial, sshReconnectingSince[conn.url])
            }
        }.distinct(),
        sshQuestions.asking,
        SystemClock.elapsedRealtime(),
    )

    /**
     * Read the pool's questions as often as [questionPollMs] says: often while an ssh remote
     * dials or a question waits, seldom while they only retry, not at all otherwise. A reason to
     * read sooner than the read already scheduled reads now. The read itself runs off the main
     * thread ([SshQuestionReader]).
     */
    private fun pollSshQuestions() {
        val wanted = sshPollMs() ?: return
        val scheduled = sshPollDelay
        if (scheduled != null && scheduled <= wanted) return
        main.removeCallbacks(sshPoll)
        sshPollDelay = wanted
        main.post(sshPoll)
    }

    internal fun inheritPaneAlerts(remote: Remote, target: PaneAddress, label: String, inherit: Boolean) {
        val conn = connectionOf(remote) ?: return
        if (remote !in saved || !target.isPresent(conn.state)) return
        if (inherit) {
            paneAlerts.find(remote.id, target)?.let { sub ->
                for (kind in PaneAlertKind.entries) if (!settings.posts(kind)) notifications.cancel(sub.token, kind)
            }
            paneAlerts.inherit(remote.id, target)
        } else paneAlerts.customize(remote.id, target, label, settings::posts)
    }

    internal fun setPaneAlert(remote: Remote, target: PaneAddress, label: String, kind: PaneAlertKind, on: Boolean) {
        val conn = connectionOf(remote) ?: return
        if (remote !in saved || !target.isPresent(conn.state)) return
        val old = paneAlerts.find(remote.id, target)
        paneAlerts.set(remote.id, target, label, kind, on)
        if (!on && old != null) notifications.cancel(old.token, kind)
    }

    /**
     * The panes [visible] of [remote] are on screen, so what their notifications said is seen:
     * they leave the shade, and the launcher's badge counts only what is still unseen. Only
     * notifications Android still shows are cancelled, so a pane on screen costs nothing.
     */
    internal fun clearSeenNotifications(remote: Remote, visible: Set<PaneAddress>) {
        val posted = notifications.activeTokens()
        if (posted.isEmpty()) return
        for (target in visible) for (token in paneAlerts.tokensFor(remote.id, target))
            if (token in posted) for (kind in PaneAlertKind.entries) notifications.cancel(token, kind)
    }

    // Terminal metrics are global. The interface appearance itself never goes to a core, only the palette of its slot does.
    fun setting(key: String, value: Any) = remotes.all.forEach { it.setting(key, value) }

    /**
     * The crossfade of a switch between Light and Dark (#1116): it holds the cores' new palette until the screen's windows
     * show a picture of the old look, so the panes and the app's surfaces change together under it.
     */
    internal val appearanceFade = AppearanceFade(appearancePictures)

    /**
     * The app's resolved appearance changed (#1116): each core draws with the palette of the appearance's slot, so every
     * core hears that slot's palette again, once [appearanceFade] has the old look's pictures up (at once without a
     * resumed screen or with animations off). A change that resolves to the same light or dark sends nothing. Main thread,
     * as [setting] is: the remotes belong to it.
     */
    internal fun appearanceChanged(appearance: AppAppearance) {
        if (appearance.isDark == env.isDark) return
        val wasDark = env.isDark
        env.isDark = appearance.isDark
        val palettes = settings.terminalPalettes
        // The colours each slot sends ([TerminalPalette.wire]): two slots that send the same (Server colors in both) change
        // no pane, and the fade waits for no pane's frame.
        val panesChange = palettes.activeFor(wasDark).colors != palettes.activeFor(appearance.isDark).colors
        appearanceFade.switched(wasDark, panesChange) { remotes.all.forEach { it.pushTerminalPalette() } }
    }

    /** Switches the rasterizer to the chosen font, then has every core redraw with its line height. */
    fun pushFont() {
        val font = settings.font
        if (rasterizer.font != font) {
            rasterizer.font = font
            prefetchFonts(rasterizer) { font.assets }
        }
        rasterizer.setStyleFaces(settings.styleFaces)
        // setFont in every native pane invalidates its glyphs even when the regular metrics are identical.
        remotes.all.forEach { it.pushLineHeight() }
    }

    /** The pane style changed the padding: every core fits its panes to it ([HostConnection.pushDisplay]). */
    fun pushDisplay() = remotes.all.forEach { it.pushDisplay() }

    /**
     * The activity's configuration changed. The manifest has the activity handle a `density`
     * change (Display size) itself, so nothing is made again: a new display size or font scale
     * reaches the terminals here. Each core draws its text and pane margins at the new scale.
     */
    fun displayChanged(resources: Resources) {
        val scale = pxPerSp(resources)
        val density = resources.displayMetrics.density
        if (scale == env.pxPerSp && density == env.density) return
        env.pxPerSp = scale
        env.density = density
        pushDisplay()
    }

    private fun pxPerSp(resources: Resources) = resources.displayMetrics.density * resources.configuration.fontScale

    internal fun openComposer(target: ComposerTarget) { composing = OpenComposer(target) }

    /** [open] is over: its draft is dropped, and so is a file still being read for it. */
    internal fun closeComposer(open: OpenComposer) {
        open.reads.cancel()
        if (composing === open) composing = null
    }

    internal fun openShellUpload(target: ShellUploadTarget) { shellUploading = OpenShellUpload(target, resolver) }

    /** [open] is over: what of its list still waits or is under way is not uploaded. */
    internal fun closeShellUpload(open: OpenShellUpload) {
        open.close()
        if (shellUploading === open) shellUploading = null
    }

    /** Closes what a launch waits behind ([drafting]). */
    internal fun closeDrafts() {
        composing?.let(::closeComposer)
        shellUploading?.let(::closeShellUpload)
    }

    fun destroy() {
        closeDrafts()
        // A switch under way tells the cores its palette before they go, and holds no picture past the controller.
        appearanceFade.settle()
        destroyed = true
        background.update(enabled = false, foreground = false, remotes = 0)
        rexServers.close()
        Tailnet.removeStateListener(onTailnetState)
        // The node runs on: a trouble it meets from now on is still told.
        tailnetNotice.watchWithoutController(settings)
        // Queued after their registrations, so they take back what was registered even when that still waited.
        SystemCalls.submit { resolver.unregisterContentObserver(deviceNameObserver) }
        SystemCalls.submit { resolver.unregisterContentObserver(animatorObserver) }
        defaultNetwork.close()
        main.removeCallbacks(sshPoll)
        // No key try of this controller runs later: the next one's pool gets its own keys.
        // No remote is opened again by a cleanup of this controller: what waited for it is dropped with the controller.
        sshClosing.clear()
        sshKeys.close()
        // Nor a read of its questions, and no list it read is given later.
        sshQuestionReader.close()
        sshReads.shutdown()
        sshPollDelay = null
        remotes.destroy()
        notifications.release()
        keySounds.release()
    }

    /** Another network: every remote dials again, except one stopped until the user's Reconnect ([HostConnection.redial]). */
    private fun reconnectAll() = remotes.all.forEach { it.redial() }

    private companion object {
        /** The app's preferences file: [Settings], [HostStore] and the saved remotes. */
        const val PREFS = "velo"
        const val SSH_LOG = "velo.ssh"
    }
}

/**
 * [AppController]'s pool setup, on its own thread: [init] makes the pool (0, else an errno),
 * then [giveKeys] gives it the keys. False when the pool could not be made: [init] failed or
 * threw anything (not only a library that cannot load), which is logged, never let out of the
 * thread (that would end the app). Keys that cannot be given leave the pool made: logins then
 * ask for a password. Logs only class names and return codes.
 */
internal fun setUpSshPool(init: () -> Int, giveKeys: () -> Unit, log: (String) -> Unit): Boolean {
    val rc = try {
        init()
    } catch (e: Exception) {
        log("init: ${e.javaClass.simpleName}")
        return false
    } catch (e: LinkageError) {
        log("init: ${e.javaClass.simpleName}")
        return false
    }
    if (rc != 0) {
        log("init: $rc")
        return false
    }
    try {
        giveKeys()
    } catch (e: Exception) {
        log("keys: ${e.javaClass.simpleName}")
    } catch (e: LinkageError) {
        log("keys: ${e.javaClass.simpleName}")
    }
    return true
}

/** How long the keys wait after a giving left a key out ([SshKeyGiver]), by the givings in a row that did. */
private val KEY_RETRY_MS = longArrayOf(30_000, 120_000, 300_000, 600_000)

/**
 * How long after the [tries]th giving in a row that left a key out ([SshSecrets.keysMissing])
 * the pool gets the keys again: 30 s, 2 min, 5 min, then every 10 min.
 */
internal fun keyRetryDelayMs(tries: Int): Long = KEY_RETRY_MS[(tries - 1).coerceIn(0, KEY_RETRY_MS.lastIndex)]

/**
 * The ssh remotes to connect again when the keys the pool offers changed: those stopped on
 * `key_refused`, whose host may take a key the pool has now, except those [waiting] for the keys
 * before the user's Reconnect dials them ([SshKeyGiver.reconnect]). [SshKeyGiver] asks once per
 * change, so a remote whose host refuses the keys again stays stopped until the next change or
 * the user's Reconnect.
 */
internal fun reconnectsAfterKeysChange(remotes: List<SshDialState>, waiting: Set<String> = emptySet()): List<String> =
    remotes.filter { isSshLocator(it.url) && it.stoppedOn == "key_refused" && it.url !in waiting }.map { it.url }

/**
 * The `host:port` whose trusted host key the removal of the ssh remote [url] forgets (#795), or null
 * when the key stays. The key is kept by `host:port` and shared by every login to that computer, so
 * it goes only with the last saved remote that would land there (Rex R74.11): while [saved] holds
 * another remote to it, the next login must not ask to trust the key again. A remote reached
 * through it lands there too: while another saved remote's route names it as a jump host ([hopsOf]
 * names a remote's jump hosts as the pool names a login; #887), the chains through it go on using
 * the key, and the password saved for that login. [url] is no ssh login, or one whose `host:port`
 * no question names ([sshHostPort]), nothing is forgotten either: no key is kept under a name the
 * app cannot compute.
 */
internal fun forgottenHostPort(url: String, saved: List<Remote>, hopsOf: (url: String) -> List<String> = { emptyList() }): String? {
    val hostPort = sshHostPort(url) ?: return null
    fun reaches(login: String): Boolean = sshHostPort(if (login.startsWith("ssh://", ignoreCase = true)) login else "ssh://$login") == hostPort
    return hostPort.takeIf { saved.none { remote -> reaches(remote.url) || hopsOf(remote.url).any(::reaches) } }
}

/**
 * Whether removing the ssh remote [url] forgets the password saved for its login. It is kept only while a saved
 * remote still uses that login: the login itself ([saved] holds it), or a jump host of a saved remote's route
 * ([hopsOf] names a remote's jump hosts as the pool names a login; #887), whose chains through it go on using the
 * password. A password is saved per login, user included: a remote of the same computer under another name is another
 * login, and keeps the key of that computer ([forgottenHostPort]), not this password.
 */
internal fun forgetsSavedPassword(url: String, saved: List<Remote>, hopsOf: (url: String) -> List<String>): Boolean {
    val login = hostKey(url)
    return saved.none { remote -> hostKey(remote.url) == login || hopsOf(remote.url).any { hostKey(it) == login } }
}

/** The main thread's queue as [SshKeyGiver] uses it ([Handler] in the app; the JVM tests run their own). */
internal interface MainQueue {
    fun post(r: Runnable)
    fun postDelayed(r: Runnable, ms: Long)
    fun remove(r: Runnable)
}

/**
 * Gives the SSH pool the keys to offer, in order ([SshSecrets.identityPems] to [setIdentities],
 * [SshNative.setIdentities] in the app): Keystore work, so never on the main thread. Under the
 * secrets' lock: a key imported meanwhile reaches the pool after this list, not before.
 *
 * Keys the Keystore could not open now ([SshSecrets.keysMissing]) are given again after
 * [keyRetryDelayMs], not on every dial: the try is planned on [main] and due on [clock]
 * (`elapsedRealtime`, which runs on in deep sleep, when the handler's clock stops), so a dial
 * after the due time tries at once ([tryIfDue]). The user's Reconnect gives the keys first
 * ([reconnect]). A change of the keys gives them too, without counting as a try of the backoff
 * ([giveChanged]). [changed] runs on [main] when the pool took keys other than those it had: an
 * import, a remove, a replace, or a key that opened at last (the first keys are a change from
 * none). A giving the pool refused (the keys stay as they were) is no change.
 *
 * [close] (the controller is destroyed) stops it for good: no try, change or dial of it runs
 * later, and no list it read reaches the pool, which is one per process and may already belong
 * to the next controller. Nothing of a key stays here but a digest of the list; [log] gets codes
 * and class names only.
 */
internal class SshKeyGiver(
    private val secrets: SshSecrets,
    private val setIdentities: (Array<String>) -> Int,
    private val main: MainQueue,
    private val background: (Runnable) -> Unit,
    private val clock: () -> Long,
    private val changed: () -> Unit,
    private val log: (String) -> Unit,
) {
    /** [close] was called: nothing of this giver runs any more. */
    @Volatile var closed = false
        private set
    /** The pool got keys from this giver once ([give] ran after the pool's init). */
    @Volatile private var started = false
    /** When the planned try is due, on [clock]; null when none is. */
    @Volatile private var dueAt: Long? = null
    /** The givings in a row that left a key out. Under the secrets' lock. */
    private var tries = 0
    /** The digest of the keys the pool has ([digestOf]). Under the secrets' lock. */
    private var given = digestOf(emptyList())
    /** The planned try, posted on [main]. */
    private val retry = Runnable { tryIfDue() }

    /** The remotes whose user's Reconnect waits for the keys ([reconnect]). Main thread. */
    val waiting: Set<String> get() = waitingFor
    private val waitingFor = HashSet<String>()

    /** The pool lacks a key the Keystore could not open when it last got the keys. */
    val keysMissing: Boolean get() = started && !closed && secrets.keysMissing

    /**
     * The keys changed (an import, a remove, a replace): the pool gets them now. That is no try of
     * the backoff (#292: three imports while a key was missing put the next try 10 min away). While
     * a key is still missing the planned try stays where it is; a change that finds one missing for
     * the first time plans the first try.
     */
    fun giveChanged() = give(aTry = false)

    /** The pool gets the keys, as a try of the backoff: the pool's setup, the planned try, the user's Reconnect. */
    fun give() = give(aTry = true)

    private fun give(aTry: Boolean) {
        if (closed) return
        synchronized(secrets) {
            if (closed) return
            started = true
            val taken = try {
                val pems = secrets.identityPems()
                // The pool is the process's: a giver closed meanwhile does not set it.
                val rc = synchronized(POOL) { if (closed) return else setIdentities(pems.toTypedArray()) }
                identitiesLog(rc)?.let(log)
                // A key left out (1000+N) leaves the others set; any other failure, the keys as they were.
                if (rc == 0 || rc > SSH_KEY_LEFT_OUT) digestOf(pems) else null
            } catch (e: Exception) {
                // Keystore or key trouble: logins go without the keys and ask for a password.
                log("keys: ${e.javaClass.simpleName}")
                null
            } catch (e: LinkageError) {
                log("keys: ${e.javaClass.simpleName}")
                null
            }
            // What the backoff plans now ([replan] false: the planned try stays as it is).
            val replan: Boolean
            val delay: Long?
            if (!secrets.keysMissing) {
                tries = 0
                delay = null
                replan = true
            } else if (aTry || tries == 0 || dueAt == null) {
                // A try counts; so does the first giving that finds a key missing. A change of the
                // keys while the planned try is already on its way (no due time) plans one again.
                if (aTry || tries == 0) tries++
                delay = keyRetryDelayMs(tries)
                replan = true
            } else {
                delay = null
                replan = false
            }
            if (replan) dueAt = delay?.let { clock() + it }
            val change = taken != null && !taken.contentEquals(given)
            if (taken != null) given = taken
            // Posted under the lock, so in the order of the givings.
            main.post {
                if (closed) return@post
                if (replan) {
                    main.remove(retry)
                    if (delay != null) main.postDelayed(retry, delay)
                }
                if (change) changed()
            }
        }
    }

    /**
     * The planned try, if it is due on [clock]: on [background]. Main thread: the planned try
     * itself, and every status change of an ssh remote (a dial after a deep sleep, when the
     * planned try did not run in time). A try already made moved the due time on.
     */
    fun tryIfDue() {
        val due = dueAt ?: return
        if (closed || clock() < due) return
        dueAt = null
        background(Runnable { give() })
    }

    /**
     * The user's Reconnect of the ssh remote [url] ([dial]): while a key is missing, the pool
     * gets the keys first, on [background], and [dial] runs on [main] after them (a dial first
     * would log in without the key). The key change does not dial it as well ([waiting]).
     * Otherwise [dial] runs at once. However the giving ends, the remote stops waiting and its
     * dial runs: a login without the keys asks for a password. Main thread.
     */
    fun reconnect(url: String, dial: () -> Unit) {
        // A tap while the keys are on their way: that giving and dial serve it (one try counted, one
        // dial). Asked first: another giving may have opened the missing key meanwhile, and the
        // tap would dial at once, with the dial that waits still to come (#292).
        if (url in waitingFor) return
        if (!keysMissing) return dial()
        waitingFor += url
        background(Runnable {
            try {
                give()
            } finally {
                // Also when the giving threw (only an Error leaves it): a remote left in the
                // waiting set would ignore every later Reconnect (#292).
                main.post {
                    waitingFor -= url
                    if (!closed) dial()
                }
            }
        })
    }

    /** Stop for good ([AppController.destroy]); main thread. */
    fun close() {
        closed = true
        dueAt = null
        main.remove(retry)
    }

    private companion object {
        /** One pool per process: two givers (one closing) never set it at once. */
        val POOL = Any()
    }
}

/** A SHA-256 of the keys [pems] in their order: it tells one list from another and keeps nothing of a key. */
private fun digestOf(pems: List<String>): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    for (pem in pems) {
        val bytes = pem.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
        bytes.fill(0)
    }
    return digest.digest()
}

/** The panes to watch of one session: only its id and, once its tabs are known, each tab's id and terminal blocks. */
internal data class SessionPanes(val id: String, val tabsKnown: Boolean, val tabs: List<Pair<String, List<String>>>)

/** The panes to watch of a remote's sessions. Titles and reports change many times a second; this does not. */
internal data class PaneStructure(val sessions: List<SessionPanes>)

/**
 * The panes a remote's session list watches, as the structure alone says them, so a title change does not rebuild them.
 * The blocks of [foreign] are left out (#1220): a pane of another creator than Rex's terminal is drawn as a terminal,
 * but reports nothing of its programs to watch.
 */
internal fun paneStructure(sessions: List<SessionInfo>, foreign: Set<String> = emptySet()): PaneStructure =
    PaneStructure(sessions.map { s -> SessionPanes(s.id, s.tabs != null, s.tabs.orEmpty().map { t -> t.id to t.terminalBlocks.watched(foreign) }) })

/** These blocks without those of [foreign]; the same list while there is none. */
private fun List<String>.watched(foreign: Set<String>): List<String> = if (foreign.isEmpty()) this else filter { it !in foreign }

/**
 * The blocks [blocks] (the shown session's) says are no terminal of Rex's own creator ([BlockInfo.terminalApi], #1220);
 * the empty set, made once, while there is none. A block of another session is not described there, and stays watched
 * as before.
 */
internal fun foreignBlocks(blocks: Map<String, BlockInfo>): Set<String> {
    var found: HashSet<String>? = null
    for ((id, info) in blocks) if (!info.terminalApi) (found ?: HashSet<String>().also { found = it }).add(id)
    return found ?: emptySet()
}

/** Per connection. Only sessions with unknown tabs may borrow names and addresses from an older state. */
internal class PaneAlertTargets(private val remoteId: String, private val store: PaneAlertStore) {
    private var structure: PaneStructure? = null
    private var latestSessions = emptyList<SessionInfo>()
    private var latestBlocks = emptyMap<String, BlockInfo>()
    private var foreign = emptySet<String>()
    private data class TabName(val session: String, val title: String)
    private val remembered = mutableMapOf<PaneAddress, TabName>()

    /**
     * Null means the watch list need not be updated. A title-only update still replaces the last known names. The panes
     * [blocks] says are of another creator than Rex's terminal ([foreignBlocks], #1220) are not watched, nor kept by an
     * explicit subscription: none of them reports what a subscription waits for.
     */
    fun update(sessions: List<SessionInfo>, blocks: Map<String, BlockInfo> = emptyMap()): Set<PaneAddress>? {
        val previous = latestSessions
        latestSessions = sessions
        // The blocks change with every title: they are looked through only when they are new, and count only by those they leave out.
        val known = if (blocks === latestBlocks) foreign else foreignBlocks(blocks)
        latestBlocks = blocks
        if (sessions === previous && known == foreign && structure != null) return null
        foreign = known
        val next = paneStructure(sessions, known)
        if (structure == next) return null
        structure = next

        val unknown = sessions.filter { it.tabs == null }.mapTo(mutableSetOf()) { it.id }
        remembered.keys.removeAll { it.session !in unknown || it.block in known }
        for (session in previous) {
            if (session.id !in unknown) continue
            for (tab in session.tabs.orEmpty()) {
                val watched = tab.terminalBlocks.watched(known)
                if (watched.isEmpty()) continue
                val name = TabName(session.label, tab.displayName(session.id))
                for (block in watched) remembered[PaneAddress(session.id, tab.id, block)] = name
            }
        }
        val targets = buildSet {
            addAll(remembered.keys)
            for (session in sessions) for (tab in session.tabs.orEmpty()) {
                for (block in tab.terminalBlocks.watched(known)) add(PaneAddress(session.id, tab.id, block))
            }
            for (sub in store.forRemote(remoteId)) if (sub.target.block !in known) add(sub.target)
        }
        store.retainTargets(remoteId, targets)
        return targets
    }

    fun receive(remoteLabel: String, sessions: List<SessionInfo>, report: PaneReport): List<PaneAlert> {
        val label = label(remoteLabel, sessions, report.target)
        // The core can resolve a terminal report before Android receives the same view.
        val activityLabel = label ?: remoteLabel.takeIf { report.terminal != null }
        val alerts = store.receive(remoteId, report, activityLabel)
        // A batch belongs to one pane. Explicit subscriptions keep their saved label in the store,
        // but their notifications, like automatic ones, should show the current location.
        return if (label != null && alerts.isNotEmpty() && alerts.first().location != label) {
            alerts.map { it.copy(location = label) }
        } else alerts
    }

    private fun label(remote: String, sessions: List<SessionInfo>, target: PaneAddress): String? {
        val session = sessions.firstOrNull { it.id == target.session } ?: return null
        val tabs = session.tabs
        val name = if (tabs == null) remembered[target] ?: return null else {
            val tab = tabs.firstOrNull { it.id == target.window } ?: return null
            if (target.block !in tab.terminalBlocks) return null
            TabName(session.label, tab.displayName(session.id))
        }
        return listOf(remote, session.label.ifBlank { name.session }, name.title).filter { it.isNotBlank() }.joinToString(" · ")
    }
}

/**
 * The details of the ssh remote [remoteId] that Add Remote in the settings opened as the [opening]th ([SettingsSession.generation]) just
 * saved, which Settings offer where it was added ([AppController.addedRemoteOffer]). Only the settings of that opening are made again at
 * it: a link that came after it is the newer request.
 */
class AddedRemoteOffer(val remoteId: String, val opening: Int)
