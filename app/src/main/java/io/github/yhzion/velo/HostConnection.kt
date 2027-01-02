package io.github.yhzion.velo

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.core.CoreListener
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.FailureReason
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.LocalEnd
import io.github.yhzion.velo.core.nodeAtEnd
import io.github.yhzion.velo.core.PaneJump
import io.github.yhzion.velo.core.PointerAnswer
import io.github.yhzion.velo.core.PointerStep
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.SavedForwards
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.core.StateAccumulator
import io.github.yhzion.velo.core.StateDelivery
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.steady
import io.github.yhzion.velo.core.PlaceVisits
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.ui.BOLD_BRIGHT_SETTING
import io.github.yhzion.velo.ui.CURSOR_SETTING
import io.github.yhzion.velo.ui.NEW_SESSION_FOLDER_SETTING
import io.github.yhzion.velo.ui.UNDO_CLOSE_SETTING
import io.github.yhzion.velo.ui.cursorSetting
import io.github.yhzion.velo.ui.SEARCH_COLORS_SETTING
import io.github.yhzion.velo.ui.searchColorsSetting
import io.github.yhzion.velo.ui.SearchFindGate
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.ui.BlockActionsAnswer
import io.github.yhzion.velo.ui.RowMenuAnswer
import io.github.yhzion.velo.ui.ComposerAttachment
import io.github.yhzion.velo.ui.ForwardAnswer
import io.github.yhzion.velo.ui.PortsAnswer
import io.github.yhzion.velo.ui.portsChanged
import io.github.yhzion.velo.ui.LoopbackLink
import io.github.yhzion.velo.ui.MadeSession
import io.github.yhzion.velo.ui.PaneCover
import io.github.yhzion.velo.ui.RemoteFileAnswer
import io.github.yhzion.velo.ui.PromptAnswer
import io.github.yhzion.velo.ui.PromptLink
import io.github.yhzion.velo.ui.ScriptPrompt
import io.github.yhzion.velo.ui.ShellUploadOutcome
import io.github.yhzion.velo.ui.TerminalLink
import io.github.yhzion.velo.ui.TerminalImage
import io.github.yhzion.velo.ui.ActionLink
import io.github.yhzion.velo.ui.ActionOutcome
import io.github.yhzion.velo.ui.ActionRequest
import io.github.yhzion.velo.ui.UrlOpenLink
import io.github.yhzion.velo.ui.UrlOpenOutcome
import io.github.yhzion.velo.ui.UrlOpenRequest
import io.github.yhzion.velo.ui.UPLOAD_LIMIT
import io.github.yhzion.velo.ui.panePaddingDp
import io.github.yhzion.velo.ui.shellUploadResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What every core of the app shares: certificates, display scale and the glyph rasterizer. The
 * display scale is the current one: the activity handles a `density` change itself, so the app
 * sets it again ([AppController.displayChanged]) and pushes it to every core ([pushSettings]).
 */
class CoreEnv(
    val caDirs: Array<String>,
    /** Pixels per sp: the core converts setting{fontSize} (sp) to px with this factor. */
    var pxPerSp: Float,
    /** Pixels per dp, for the pane padding. */
    var density: Float,
    val rasterizer: GlyphRasterizer,
    val settings: Settings,
    val store: HostStore,
    /** Null skips debug fences. Even an empty prefix opts in before dialing, so a later fence knows our sessions. */
    val fencePrefix: String? = null,
    /**
     * Debug builds log each pane focus and tab selection the app hands the core, so the
     * emulator checks can count what was asked while the remote was down.
     */
    val logSelections: Boolean = false,
    /**
     * Opens when [caDirs] hold what they should: the core reads them when it connects (#253). What waits for it
     * runs at once once it opened, on the thread that asks; until then it waits, and runs on the thread that opens
     * it. In the app that is [SystemCalls], once the device name was read too ([deviceName]).
     */
    val cas: TrustedCas.Ready = TrustedCas.Ready.opened,
    /**
     * Velo is on the phone's screen. The app sets it and tells every core (`setting{onScreen}`): a core opens no
     * link for a request that came while Velo was behind another app (#559, `UrlOpen.Gate`).
     */
    var onScreen: Boolean = false,
    /**
     * Whether a remote at an address waits for the person's leave to reach the phone's local network (#716). The
     * app sets it; a dial that waits for the leave only times out, so none goes out until it is given.
     */
    val localNetwork: LocalNetworkGate = LocalNetworkGate.Never,
    /**
     * The app's resolved appearance is dark (#1116). A core draws with the palette of that appearance's slot: the app sets
     * this before a core connects and tells every core the palette again when it changes ([AppController.appearanceChanged]).
     */
    var isDark: Boolean = true,
) {
    /**
     * The Android device name, by which a hello names the phone while its node is not running (#640). The app reads
     * it off the main thread and sets it here before a core connects; a core takes it as it dials, on any thread.
     */
    @Volatile var deviceName: String? = null
    /**
     * Android's animator duration scale (#906): 0 when animations are off, which makes the cursor's Smooth movement a
     * jump. The app reads it and keeps it current; the core knows nothing of Android settings.
     */
    @Volatile var animatorScale: Float = 1f
    /** The session this phone made last, on any of the remotes ([HostConnection.onCreated]), for the sidebar to show (#1332). */
    internal val madeSession = MadeSession()
}

/**
 * One native core connected to one remote ([url]), mirroring its published state into Compose.
 * Keeps the remote's reconnect tokens, by the address that issued each, and its last session in [CoreEnv.store].
 * The core retries by itself, so a remote that was off connects when it comes back. All methods are main-thread only.
 *
 * With [waitForNode] the first dial waits until the app's node, which is starting, runs: a
 * dial before that goes out on the system network, where a tailnet name may not resolve, and
 * the row would read "Connection failed" for the node's first seconds. An ssh login waits the
 * same way for the SSH pool's setup ([firstDialWaits]). The wait ends with [redial] (the node
 * runs), [dialIfWaiting] (it will not run, or the pool is ready) or after [NODE_WAIT_MS].
 *
 * A failure retrying cannot fix ([mayReconnectAutomatically]: the user declined an SSH question,
 * the host key changed, …) stops the core until the user's [reconnect]; [redial] leaves it stopped.
 * One more [reconnect] comes without a tap: a remote stopped on `key_refused` is reconnected once
 * when the key list the pool offers changes ([AppController.reconnectKeyRefused]).
 * [onStatusChanged] hears each new status or failure, and the end of the first dial's wait
 * ([waitingToDial]); [onReconnect] hears each [reconnect].
 */
open class HostConnection(
    val url: String,
    private val env: CoreEnv,
    initiallyParked: Boolean,
    waitForNode: Boolean = false,
    private val updateActivityTargets: (HostConnection, UiState) -> Unit = { _, _ -> },
    private val onConnectivityChanged: () -> Unit,
    private val onStatusChanged: (HostConnection) -> Unit = {},
    private val onReconnect: (HostConnection) -> Unit = {},
    /** The number of forwards changed: the background service may be needed now, or no more. */
    private val onForwardsChanged: () -> Unit = {},
    /** The server said what it runs (#620), and the state while connected and as the link goes down: on the main thread. */
    private val onServerSaid: (UiState) -> Unit = {},
    private val onCloseSettled: (HostConnection, Long, Long, Long) -> Unit = { _, _, _, _ -> },
) : CoreListener, RemoteLink, BlockStreams {
    private val main = Handler(Looper.getMainLooper())
    private var waiting = waitForNode
    /**
     * A dial waits for the CA export ([CoreEnv.cas]); later dials until then join it. Declared
     * before `init`, which dials: a later initializer would clear it after the first dial.
     */
    @Volatile private var dialQueued = false
    /**
     * The dial waits for the person's leave to reach the local network (#716): the row says so, and no dial goes out.
     * Declared before `init`, which dials, as [dialQueued] is.
     */
    private var localBlocked = false
    /**
     * The checks [dial] asked of the local network gate: only the answer to the last one dials or holds the remote
     * back (#995). Declared before `init`, which dials: a later initializer would leave the first answer unheard.
     */
    private var gateChecks = 0L
    /**
     * The calls into the core off the main thread: a dial that waited for [CoreEnv.cas] connects on the thread
     * that opened it, so it need not wait for the main thread, which is busy drawing the first frame then. And
     * [refreshClientLabel] is told from that thread and from the main thread both, and [find] runs off the
     * main thread, each under this lock, so that none tells over another and all stay apart from [destroyCore].
     */
    private val coreLock = Any()
    /** Serializes off-UI-thread search finds and drops cancelled/stale queries before they reach [find] (#911). */
    internal val searchGate = SearchFindGate()
    /** True while the first dial waits (for the node, or the SSH pool, to start): nothing dials yet. */
    val waitingToDial: Boolean get() = waiting
    /** The app's store of saved remotes ([CoreEnv.store]): the tabs muted on this remote are kept in it (#644). */
    val store: HostStore get() = env.store
    /** Receives each pane-watch report the core delivers, decoded, on the main thread ([onPaneReport]); a program's copy goes to [receiveProgramCopy]. Its owner sets it before the panes are watched. */
    internal var receivePaneReport: (HostConnection, PaneReport) -> Unit = { _, _ -> }

    internal var linkGeneration by mutableStateOf(0)
        private set

    /** The core's state. [publish] sets [steady] with it; the setter sets [connected]. */
    var state: UiState
        get() = liveState
        private set(value) {
            if (connectedNow && value.status != "connected") linkGeneration++
            liveState = value
            connectedNow = value.status == "connected"
        }
    /** Sets [state] and [steady], from the copy made off the main thread ([StateDelivery]). */
    private fun publish(value: UiState, steadyCopy: UiState, dial: Long) {
        if (connected && value.status != "connected") {
            val reason = when {
                destroyed -> LocalEnd.Closed
                failure?.code == "link_interrupted" -> ConnectionEnds.lastError(url)
                dial != connectedDial -> LocalEnd.Redial
                else -> null
            }
            ConnectionEnds.record(url, if (destroyed) "offline" else value.status, reason, state.controlApiRevision,
                nodeAtEnd(url, Tailnet.state, Tailnet.paused))
        }
        if (!connected && value.status == "connected") connectedDial = dial
        state = value
        steady = steadyCopy
    }
    private var liveState by mutableStateOf(UiState(status = if (waitForNode) "connecting" else "idle"))
    /**
     * [state] without the titles ([io.github.yhzion.velo.core.steady]): read where no title is drawn, so that
     * a new title, which comes many times a second from an agent, does not compose that screen again. Set with
     * [state] as a plain state: an equal value changes nothing, so its readers are not even looked at again.
     */
    var steady: UiState by mutableStateOf(liveState.steady())
        private set
    private var connectedNow by mutableStateOf(liveState.status == "connected")
    override val connected: Boolean get() = connectedNow
    /**
     * The `host_id` the server reports of itself in `server.status` ([UiState.serverHostId]), once the link is up:
     * what tells two addresses of one server from two servers (#855).
     */
    override val serverId: String? get() = if (connected) state.serverHostId else null
    // The local dial that established this link. Automatic retries inside the core do not change it.
    private var connectedDial = 0L
    private val errorNote = ErrorNote()
    /** The failure notice's text ([io.github.yhzion.velo.ui.ErrorNotice]); null hides it. */
    var error: String?
        get() = errorNote.text
        set(value) { errorNote.text = value }
    /** Changes when the notice starts again although its text stays ([ErrorNote.renew]). */
    val errorReports: Long get() = errorNote.reports
    /** Ends the notice shown as [text] at [reports], unless another came since ([ErrorNotice]'s timer). */
    fun expireError(text: String, reports: Long) = errorNote.expire(text, reports)
    private val balanceNote = BalanceNote()
    /**
     * The notice that auto-balance evened out a split that came with a ratio of its own (#859), while it shows: the
     * core's count of it. Null hides it.
     */
    val balanceNotice: Long? get() = balanceNote.shown
    /** Ends the notice shown for [count], unless a later one came ([io.github.yhzion.velo.ui.BalanceNoticeTimer]). */
    fun expireBalanceNotice(count: Long) = balanceNote.expire(count)

    /**
     * Why the remote is not connected: the last failure `onError` reported while it was down
     * ([keptFailure]), unless it only says that a command was refused ([connectionFailure]).
     * [error] shows it for a few seconds; this stays until the remote is connected again, so the
     * rail's popover and the empty pane area can still say it.
     */
    var failure by mutableStateOf<ConnectionFailure?>(null)
        private set

    /**
     * The failure the core stopped on ([mayReconnectAutomatically] false): only [reconnect] dials
     * again (the user's, or the one a change of the key list makes for a `key_refused` remote),
     * or a connection's success ends it ([stoppedAfter]). It lives as long as this
     * connection: a new process (a cold start, or reopening the app after backing out of it)
     * dials every remote again. Opening the app counts as the user's Reconnect, as the desktop
     * app asks again after a restart, so a changed host key is shown again (ruling P9).
     */
    var stoppedOn: String? = null
        private set

    /** A transport retry the return of a default network can help. HTTP access refusals don't stop
     * the core's ordinary backoff, but a route change isn't a reason to accelerate those either. */
    internal val retryOnNetworkReturn: Boolean get() {
        if (state.status != "error" && state.status != "reconnecting") return false
        if (!mayReconnectAutomatically(stoppedOn)) return false
        val why = failure ?: return true
        return why.code != "connect_failed" || ("(HTTP 401)" !in why.text && "(HTTP 403)" !in why.text)
    }

    /** True while it shows no session, to save the panes (see [rowsToPark]); it stays attached to them all. */
    var parked = initiallyParked
        private set

    /**
     * The places the person visited (#634), told of each navigation sent from here ([selectSession], and [op] for a
     * tab, a new tab or a new session) and of the tab, or the session, the core made for one ([onCreated]). The
     * controller sets it as it makes the connection.
     */
    internal var placeVisits: PlaceVisits? = null

    /**
     * Moves with each request of the person's that says what the remote shows ([selectSession], and [op] for one of
     * [SHOWN_OPS]): a session or a tab chosen, a new one of either, a pane shown again, focused, zoomed, unzoomed, or
     * moved, split off or brought back where the remote shows it. [placeVisits] is told of fewer, for it keeps places:
     * a focus takes the person to another pane. What an opening sends for its own step ([openingStep]) is not the person's, and does not move it. An
     * Activity row's opening ends at a move (#642), wherever the person's request was made from.
     */
    internal var navigations by mutableLongStateOf(0L)
        private set

    // True while an opening sends the step of its own, in [openingStep]: no request of the person's.
    private var inOpeningStep = false

    @Volatile private var destroyed = false
    // Owned on main. destroy() invalidates immediately but never frees a worker's handle.
    internal var composerRunning = false
        private set
    /**
     * The upload toast's text while a clipboard file ([io.github.yhzion.velo.ui.pasteClipboardFile]), a
     * palette Insert File… or Insert Photo… ([io.github.yhzion.velo.ui.insertDocument]) or an item of
     * Upload to Shell Folder… ([io.github.yhzion.velo.ui.ShellUploadQueue]) is read and sent;
     * null hides it. Main thread. It is set before [composerRunning], so it also refuses a second Paste or
     * Insert during the read.
     */
    internal var uploading: String? by mutableStateOf(null)
    /** The paste or insert that owns [uploading]; a step of any other does nothing. Main thread. */
    internal var uploadOwner: Any? = null
    /** The token of the shell-folder upload whose worker holds the core ([shellUpload]); null while none does. Main thread. */
    private var shellToken: Long? = null
    // Owned on main, as composerRunning: a download thread holds the core until it ends.
    private var downloadRunning = false
    // Owned on main, as composerRunning: threads that open, close or sweep forwards hold the core.
    private var forwardWorkers = 0
    /** Callback tunnels stay with the remote while the browser is in front; not with a composable. */
    private val callbackForwards = mutableSetOf<String>()
    /** The link ([linkGeneration]) whose detached tunnel blocks, left by this client, are swept: once for each. */
    private var sweptLink = -1
    /** The link whose sweep was answered: a forward made on it from here on is none the sweep could close. */
    private var sweepAnsweredLink = -1
    /** Makes the server's forwards again that the person chose to restore (#1421). */
    private val restorer = ForwardRestorer(
        saved = env.store.savedForwards::of,
        make = ::restoreForward,
        cancel = { ticket -> VeloCore.forwardRestorable(core, ticket, false) },
        close = ::closeForward,
        refresh = ::postStateRequest,
        later = { ms, work -> main.postDelayed(work, ms) },
        now = SystemClock::elapsedRealtime,
        changed = ::noteForwards,
    )
    private val savedForwardsWatcher = SavedForwards.Watcher { server, forward, kept ->
        if (kept) restoreForwards() else restorer.forget(server, forward)
    }.also(env.store.savedForwards::watch)
    /** The forwards being made again: the app is needed for them as for an open one, so that it is kept between the two (#1421). */
    internal val forwardsRestoring: Int get() = restorer.making(state.forwards)
    private var forwardsNoted = 0
    private var restoringNoted = 0
    /** Parking disabled the core's automatic selection; wait for a session if the list is empty. */
    private var waitingForSessions = false
    /** A session selected to restore it; the last session is not saved until the core shows it. */
    private var restoring: String? = null
    private val scales = PaneScales(mutableStateMapOf()) { block, scale, live -> VeloCore.paneScale(core, block, scale, live) }

    /**
     * Which of this remote's panes the app's own sidebar or screen covers. The workspace says
     * when a cover begins and ends, and the pane views ask it as they go and come.
     */
    val cover = PaneCover()

    // start() may deliver synchronously. Install the callback-owned baseline first.
    private val nativeState = StateAccumulator(::postStateRequest)

    private val core: Long = VeloCore.start(this, env.caDirs, env.pxPerSp)

    /**
     * Tells the core the three names its next hello may name this phone by, as each is now: the node's
     * ([Tailnet.nodeState]), the device's ([CoreEnv.deviceName]) and the model's. Which it takes is the core's rule
     * (`native/src/rex/protocol.zig`, `clientLabel`): the node's name, else the device name, else the model. Told
     * from the main thread and from a dial's thread: the names are read under [coreLock], as they are told, so of
     * two tellings the later one always tells what was read later: a node that came up while a dial waited for its
     * gate is not undone by the dial.
     */
    internal fun refreshClientLabel() {
        synchronized(coreLock) {
            if (destroyed) return
            val nodeName = (Tailnet.nodeState as? TailnetState.Running)?.name
            val model = Build.MODEL
            VeloCore.clientLabel(core, nodeName, env.deviceName, model)
        }
    }

    init {
        refreshClientLabel()
        env.fencePrefix?.let { op("fence", "prefix" to it) }
        pushSettings()
        // Bootstrap can start streams before main learns that the control link is up.
        if (parked) {
            op("park")
        } else {
            env.store.lastSession(url)?.let { VeloCore.selectSession(core, it, false) }
        }
        if (waiting) main.postDelayed({ dialIfWaiting() }, NODE_WAIT_MS) else dial()
    }

    /**
     * The dials sent to the core so far: each failure the core reports carries the count its
     * callback read ([failureDial]), so a Try Again can tell its own dial's failure from one of an
     * earlier dial that main learns of late (#545). Counted before `VeloCore.connect`: the core
     * reports a failure of the new dial only after that call starts it (`Core.connect` moves its
     * epoch). Written under [coreLock] by [dial]'s runner (the main thread, or the one that opens the gate), read by
     * the core's thread in [onError] and by main: volatile.
     */
    @Volatile var dials = 0L
        private set

    /** The [dials] count of the dial [failure] answers; meaningless while [failure] is null. Main thread. */
    var failureDial by mutableLongStateOf(0L)
        private set

    /**
     * Local network access is allowed (#716): the dial that waited for the leave goes out. A remote that did not
     * wait is left as it is.
     */
    fun localNetworkAllowed() {
        if (localBlocked) dial()
    }

    private fun dial() {
        if (destroyed) return
        // Android 17 lets no local traffic out without the leave (#716): a dial would only time out. The gate answers on
        // the main thread, at once or once it has read the phone's networks (#995); a later dial's check replaces it.
        val check = ++gateChecks
        env.localNetwork.check(url) { local -> if (!destroyed && check == gateChecks) dialChecked(local) }
    }

    private fun dialChecked(local: Boolean) {
        if (local) {
            localBlocked = true
            waiting = false
            state = state.copy(status = LOCAL_NETWORK_STATUS)
            steady = state.steady()
            // The core may still hold its link, and none is made on it while the app shows none.
            restoreForwards()
            onStatusChanged(this)
            return
        }
        localBlocked = false
        if (waiting) {
            waiting = false
            // The row read "connecting" while it waited, and the core reads it once it dials: no new
            // status tells of the wait's end, which the SSH question poll needs (#569).
            onStatusChanged(this)
        }
        // The core reads its CA directories when it opens a connection, and they are still being
        // written for a moment after start (#253). Every connection of the core follows this one.
        if (dialQueued) return
        dialQueued = true
        val asked = SystemClock.elapsedRealtime()
        // Runs at once when the gate opened already, else on the thread that opens it ([coreLock]).
        env.cas.whenReady {
            dialQueued = false
            val waited = SystemClock.elapsedRealtime() - asked
            if (waited > 0) Log.i(CAS_LOG, "a dial waited $waited ms for the CA export")
            synchronized(coreLock) {
                if (!destroyed) {
                    // In the app the device name is read before this gate opens (#640): the hello this dial sends
                    // already names the phone by it.
                    refreshClientLabel()
                    dials++
                    VeloCore.connect(core, url, env.store.tokens(url))
                }
            }
        }
    }


    /**
     * Reconnect: connect again at once, also after a failure the core stopped on. The user's
     * ([byUser]): the next failure the core reports answers the tap and renews the notice (#277).
     * The one the app makes itself, for a `key_refused` remote when the key list changes, is not
     * ([byUser] false, #292): its failure is shown as the core's own retries are.
     */
    fun reconnect(byUser: Boolean = true) {
        if (destroyed) return
        stoppedOn = stoppedAfter(stoppedOn, DialEvent.UserReconnect)
        if (byUser) errorNote.userDialed()
        onReconnect(this)
        dial()
    }

    /**
     * The app came to the foreground (#801): the core dials now if it is waiting between two tries,
     * and the tries after it start over from the first gap. The core decides: a dial in progress, a
     * connected link, a login stopped on a failure retrying cannot fix and a stream's own wait are
     * left as they are (a wake that comes while a dial is in progress is remembered for the
     * failure that dial ends in, which starts over from the first gap). It changes no epoch, so
     * nothing is replaced, and it writes no status or note, so no SSH question and no "This host
     * is waiting" notice is cleared.
     */
    fun wakeBetweenTries() {
        if (destroyed) return
        VeloCore.wake(core)
    }

    /**
     * Drop the control connection and connect again at once (another network came up), unless
     * the core stopped on a failure retrying cannot fix: that waits for the user's [reconnect]
     * (or, for `key_refused`, for a change of the key list).
     */
    fun redial() {
        if (mayReconnectAutomatically(stoppedOn)) dial()
    }

    /** Dial now if the first dial still waits for the node. */
    fun dialIfWaiting() {
        if (waiting) dial()
    }

    /**
     * Shows the session [id]. With [openWaiting] a tab of it that waits for the person is opened in place of its active
     * one: not for a link's or another opening's own step ([openingStep]), or for a place gone to.
     */
    fun selectSession(id: String, openWaiting: Boolean = !inOpeningStep) {
        if (destroyed) return
        // Told before the parked branch: nothing is asked of the remote there, yet the person chose another session,
        // which the row shows once it is parked no more.
        navigated()
        if (parked) {
            // An active but offline row may still be waiting for a stream slot. Nothing is asked of the remote, so
            // no place is gone to (#634).
            env.store.saveLastSession(url, id)
            return
        }
        placeVisits?.navigated(hostKey(url), steady, "selectSession", id, null)
        restoring = null
        waitingForSessions = false
        VeloCore.selectSession(core, id, openWaiting)
    }

    /**
     * Shows no session, so the panes stop streaming. The control connection stays, and so does
     * the attachment to every session (#505): coming back sends no attach.
     */
    override fun park() {
        if (parked || destroyed) return
        parked = true
        stopRexBlocks()
        waitingForSessions = false
        restoring = null
        op("park")
    }

    /** Shows a parked row's last session again, else the first one, as the core would pick. */
    override fun unpark() {
        if (!parked || destroyed) return
        parked = false
        waitingForSessions = true
        resumeSessionIfAvailable()
    }

    private fun resumeSessionIfAvailable() {
        if (state.sessions.isEmpty()) return
        restoring = env.store.lastSession(url)
        op("resumeSession", "session" to restoring)
        waitingForSessions = false
    }

    private fun restoreSession(id: String) {
        restoring = id
        VeloCore.selectSession(core, id, false)
    }

    /**
     * Sends what an opening shows next, a notification's or an Activity row's ([openPane]), as the opening's own
     * step: it asks for the pane the person chose, so it is no request of theirs, and [navigations] does not move.
     */
    internal fun openingStep(send: () -> Unit) {
        inOpeningStep = true
        try {
            send()
        } finally {
            inOpeningStep = false
        }
    }

    private fun navigated() {
        finishTyping?.invoke()
        if (!inOpeningStep) navigations++
    }

    /** Returns the request ID only when this command queued an undoable close, otherwise zero. */
    fun op(op: String, vararg args: Pair<String, Any?>): Long {
        if (destroyed) return 0
        if (op in SHOWN_OPS) navigated()
        // A tab, a new tab or a new session the person went to: the history of the places visited is told (#634). A new
        // tab, or a new session, is sent with a number of its own, which the core's answer names again.
        val visits = placeVisits?.takeIf { op == "selectWindow" || op == "newWindow" || op == "newSession" }
        val tag = if (visits != null && op != "selectWindow") visits.tag() else null
        visits?.navigated(hostKey(url), steady, op, args.string("session"), args.string("window"), tag)
        val json = buildJsonObject {
            put("op", op)
            if (tag != null) put("tag", tag)
            for ((k, v) in args) when (v) {
                null -> {}
                is String -> put(k, v)
                is Number -> put(k, JsonPrimitive(v))
                is Boolean -> put(k, v)
                is kotlinx.serialization.json.JsonElement -> put(k, v)
                else -> put(k, v.toString())
            }
        }
        if (env.logSelections && (op == "focus" || op == "selectWindow")) Log.d(SELECTION_LOG, "op=$op connected=$connected")
        return VeloCore.command(core, json.toString())
    }

    private fun Array<out Pair<String, Any?>>.string(key: String): String? = firstOrNull { it.first == key }?.second as? String

    fun setting(key: String, value: Any) = op("setting", "key" to key, "value" to value)

    /**
     * Whether this remote may open links from Rex: its own switch ("Links and questions from Rex"), off until
     * the person turns it on in its details (#557, where #546 had one switch for every remote). A remote the
     * store has no saved row for, as one being paired, has it off.
     */
    internal val openLinks: Boolean
        get() = env.store.openLinks(env.store.findRemote(url)?.id.orEmpty())

    /** Apply the global terminal metrics to this core. */
    fun pushSettings() {
        pushDisplay()
        setting("fontSize", env.settings.fontSize)
        pushLineHeight()
        setting("textContrast", env.settings.textContrast)
        setting(BOLD_BRIGHT_SETTING, env.settings.boldBright.saved)
        // Always sent: the empty list clears a local palette a core still holds, so the remote default returns.
        pushTerminalPalette()
        pushSearchColors()
        pushCursorSetting()
        // Off until the person turns it on for this remote: the core answers every `rex open` itself until then (#546, #557).
        setting("remoteControl", openLinks)
        // Off until the person turns it on: no program's copy reaches the phone's clipboard (#650).
        setting("programCopy", env.settings.programCopy)
        setting("autoBalanceSplits", env.settings.autoBalanceSplits)
        // How long a close is held for Undo Close (#793): a minute until the person picks another of UndoCloseLasts.
        setting(UNDO_CLOSE_SETTING, env.settings.undoCloseLasts.secs)
        // Where a session made here starts (#1335): "" until the person types a folder, one for every remote.
        setting(NEW_SESSION_FOLDER_SETTING, env.settings.newSessionFolder)
        setting("onScreen", env.onScreen)
    }

    /**
     * The palette of the slot of the app's resolved appearance ([CoreEnv.isDark], #1116): an empty list, for Server colors,
     * clears a local palette a core still holds, so the remote default returns. Each slot's look goes first, so that the
     * core knows a block that kept a look of this phone's from before, as the other appearance's (#1158).
     */
    fun pushTerminalPalette() {
        setting(TERMINAL_LOOKS_SETTING, env.settings.terminalPalettes.looksWire())
        setting(TERMINAL_PALETTE_SETTING, env.settings.terminalPalettes.activeFor(env.isDark).wire())
    }

    /**
     * The cursor's shape, Force style, thickness, corners and smooth movement (#652, #906). Sent on connect and again
     * whenever any of them changes, since the glide the core draws is the person's setting and the system's animations.
     */
    fun pushCursorSetting() = setting(CURSOR_SETTING, cursorSetting(env.settings, env.animatorScale))

    /** The four terminal search match colours from the app's dark palette (#911). */
    fun pushSearchColors() = setting(SEARCH_COLORS_SETTING, searchColorsSetting(VeloPalettes.dark.search))

    /**
     * The display's scale ([CoreEnv.pxPerSp]) and the margin around each terminal grid in px, so
     * text clears the pane's rounded corners. One setting: the core fits every pane once for both.
     */
    fun pushDisplay() = setting("display", buildJsonObject {
        put("pxPerSp", env.pxPerSp)
        put("panePaddingPx", panePaddingDp(env.settings.paneStyle) * env.density)
    })

    /**
     * The terminal's line height, the font's own scaled by the person's Line height factor (Appearance › Terminal,
     * #907), as the core's `fontLineHeight`. Sent on connect and again whenever the font changes, since the font's
     * own line height is part of the value.
     */
    fun pushLineHeight() = setting("fontLineHeight", effectiveLineHeight(env.rasterizer.lineHeight, env.settings.lineHeightScale))

    /** Capture when opening the composer, not when a picker returns. Zero is not a target. */
    fun composerTarget(session: String, block: String, requirePaste: Boolean = false): Long =
        if (destroyed || parked) 0L else VeloCore.composerTarget(core, session, block, requirePaste)

    override fun invalidateComposer() {
        if (!destroyed) VeloCore.invalidateComposer(core)
    }

    /** [sendComposer] of at most one file: [name] and [data] together, or neither. */
    fun sendComposer(session: String, block: String, text: String, name: String?, data: ByteArray?, epoch: Long, done: (ComposerFailure?) -> Unit): Boolean =
        sendComposer(session, block, text, if (name != null && data != null) listOf(ComposerAttachment(name, data)) else emptyList(), epoch, submit = false, done)

    /** Main-thread API. The [files] go one after another, each path typed once its upload is
     * done, then the [text]. With [submit], Return follows the text: in the same request on a
     * server of API revision 35 or later, and as a second request on an older one (#797). Keep
     * the data immutable until done, which runs once on main; null means confirmed. A failure can
     * be partial ([ComposerFailure.sent] files went, and [ComposerFailure.wroteNothing] is false
     * when the failed step may have written): never automatically retry it. */
    internal fun sendComposer(session: String, block: String, text: String, files: List<ComposerAttachment>, epoch: Long, submit: Boolean, done: (ComposerFailure?) -> Unit): Boolean {
        fun reject(failure: ComposerFailure): Boolean {
            done(failure)
            return false
        }
        // These checks run before the core is called: nothing of the draft has been written.
        if (epoch == 0L || destroyed || parked) return reject(ComposerFailure(TARGET_CHANGED, wroteNothing = true, targetGone = true))
        if (composerRunning) return reject(ComposerFailure("Another send is still in progress.", wroteNothing = true))
        val tooLarge = files.indexOfFirst { it.bytes.size > 8 * 1024 * 1024 }
        if (tooLarge >= 0) return reject(ComposerFailure("Choose a file of 8 MiB or less.", wroteNothing = true, failedFile = tooLarge))
        if (text.length > 65523 || text.toByteArray().size > 65523) return reject(ComposerFailure("Shorten the draft to 65,523 UTF-8 bytes or less.", wroteNothing = true))
        composerRunning = true
        val names = Array(files.size) { files[it].name }
        val data = Array(files.size) { files[it].bytes }
        val worker = Runnable {
            val code = runCatching { VeloCore.sendComposer(core, epoch, session, block, text, names, data, submit) }.getOrNull()
            main.post {
                composerRunning = false
                if (destroyed && idle()) destroyCore()
                val result = composerResult(code)
                // The core went with the connection, so no later send reaches this pane. What the
                // send wrote before that is still what its own code says.
                done(if (destroyed) ComposerFailure(TARGET_CHANGED, wroteNothing = result?.wroteNothing == true, targetGone = true,
                    sent = result?.sent ?: files.size, failedFile = result?.failedFile) else result)
            }
        }
        try {
            Thread(worker, "composer-send").start()
        } catch (_: OutOfMemoryError) {
            composerRunning = false
            return reject(ComposerFailure("Not enough memory to start the send.", wroteNothing = true))
        }
        return true
    }

    /**
     * A fresh token for the next archive to a shell folder ([shellUpload]); the core also puts its
     * count of bytes sent back to zero. Main thread. Null when the core is gone or shows no session,
     * or when the core gives no token (0).
     */
    internal fun shellUploadStart(): Long? = if (destroyed || parked) null else VeloCore.shellUploadStart(core).takeIf { it != 0L }

    /** How many bytes of the archive under way ([shellUpload]) the transport took. Main thread. */
    internal fun shellUploadSent(): Long = if (destroyed) 0L else VeloCore.shellUploadSent(core)

    /**
     * Ends the upload started under [token], and no other: the core forgets that token, so the step
     * of it that comes next publishes nothing and types no path. Main thread, and only while that
     * upload's worker holds the core ([shellUpload]); after [destroy] nothing is asked of the core.
     */
    internal fun cancelShellUpload(token: Long) {
        if (!destroyed && shellToken == token) VeloCore.shellUploadCancel(core, token)
    }

    /**
     * One archive to the shell folder of [block] (#1057): the core publishes it under [name] in that
     * pane's current shell folder, replacing nothing that is there, and types its path into the pane.
     * Main-thread API. [token] is [shellUploadStart]'s, for this archive alone. [done] runs once on
     * main with [ShellUploadOutcome.Unconfirmed] when nothing was confirmed; nothing here sends an
     * archive again by itself. As a composer send, the worker holds the core ([composerRunning]) until
     * it ends. A later [destroy] does not change an already confirmed result.
     */
    internal fun shellUpload(
        session: String, block: String, epoch: Long, token: Long, name: String, archive: ByteArray, entries: Int, size: Int,
        done: (ShellUploadOutcome) -> Unit,
    ) {
        fun refuse(code: String) = done(ShellUploadOutcome.Refused(code))
        // These checks run before the core is called: nothing of the archive has been sent.
        if (epoch == 0L || destroyed || parked) return refuse("TargetChanged")
        if (composerRunning) return refuse("Busy")
        if (archive.size > UPLOAD_LIMIT) return refuse("FileTooLarge")
        composerRunning = true
        shellToken = token
        val worker = Runnable {
            val answer = runCatching { VeloCore.shellUpload(core, epoch, session, block, token, name, archive, entries, size) }.getOrNull()
            main.post {
                composerRunning = false
                shellToken = null
                if (destroyed && idle()) destroyCore()
                done(HostConnection.shellUploadResult(answer))
            }
        }
        try {
            Thread(worker, "shell-upload").start()
        } catch (_: OutOfMemoryError) {
            composerRunning = false
            shellToken = null
            refuse("NoMemory")
        }
    }

    // Pane views keep the connection they were made with, so their teardown may arrive after
    // the row went away: a destroyed core takes nothing.
    open fun key(block: String, keyCode: Int, meta: Int, unicode: Int, action: Int, plain: Int = 0) {
        if (destroyed) return
        // Typing is a key pressed, or its repeat. A key let go was pressed before, and a modifier types nothing by itself:
        // one held through the gesture repeats and is let go while its answer is awaited.
        if (action != android.view.KeyEvent.ACTION_UP && !android.view.KeyEvent.isModifierKey(keyCode)) rowMenuCancel()
        VeloCore.key(core, block, keyCode, meta, unicode, action, plain)
    }
    private val shownPaneSizes = mutableStateMapOf<String, IntSize>()
    internal fun shownPaneSize(block: String) = shownPaneSizes[block]

    private fun measureShownPane(block: String, surface: Surface?, w: Int, h: Int) {
        if (surface != null && w > 0 && h > 0) shownPaneSizes[block] = IntSize(w, h)
        else shownPaneSizes.remove(block)
    }

    /**
     * The blocks of sessions this remote does not show that are drawn now, for every owner. The
     * core streams them while they are wanted, also while the remote is parked. [surface] and
     * [preview] draw such a block as they draw a pane of the shown session, once it is wanted;
     * nothing is taken or sized for it, whichever of the two draws it.
     */
    private val streams = StreamDemand { json -> VeloCore.demandBlocks(core, json) }

    override fun wantStreams(owner: Any, blocks: Set<SessionBlock>) {
        if (!destroyed) streams.want(owner, blocks)
    }

    override fun dropStreams(owner: Any) {
        if (!destroyed) streams.drop(owner)
    }

    /** The blocks of other sessions the core was last told to stream: what every owner wants now ([wantStreams]). */
    internal val wantedStreams: Set<SessionBlock> get() = streams.sent

    /**
     * True once the pane of [block] holds the snapshot of its stream: its latest screen has come. The card of a tab of
     * another session shows its tile until then (`ui/GlobalCards.kt`, #511). False for a block with no pane.
     */
    fun paneReady(block: String): Boolean = !destroyed && VeloCore.paneReady(core, block)

    fun surface(block: String, s: Surface?, w: Int, h: Int) {
        if (destroyed) return
        measureShownPane(block, s, w, h)
        // A pane remade after its session was away, or after a reconnect, comes back at the text
        // size it had: the core's entry starts at the base size, so a kept scale goes in first and
        // the first fit is asked for at that scale. The fit after the surface covers an entry that
        // was not there yet for the scale.
        val scale = scales.of(block)
        if (s != null && scale != 1f) VeloCore.paneScale(core, block, scale, false)
        VeloCore.paneSurface(core, block, s, w, h)
        if (s != null && scale != 1f) fit(block)
    }
    /**
     * [surface] for a pane that is drawn but not shown (the tab overview): nothing is taken and
     * no size is asked for. With the surface the pane already draws to, it and [surface] switch
     * between the two in place.
     */
    fun preview(block: String, s: Surface?, w: Int, h: Int, minimized: Boolean = false) {
        if (!minimized) shownPaneSizes.remove(block)
        if (!destroyed) VeloCore.panePreview(core, block, s, w, h, minimized)
    }
    /**
     * [surface] for a pane that is back where it was shown before: the overview closed on the
     * tab it was opened from, or its surface is back after [suspend] (the app is on the screen
     * again, or what covered the workspace is gone). No terminal is taken, and a size is asked
     * for only when the pane's fit changed. A pane that was not shown before is shown as
     * [surface] shows it.
     */
    fun resume(block: String, s: Surface?, w: Int, h: Int) {
        if (destroyed) return
        measureShownPane(block, s, w, h)
        VeloCore.paneResume(core, block, s, w, h)
    }
    /**
     * The pane's surface went away and the pane did not: the app left the screen, or its own
     * sidebar or screen covers the workspace ([cover]). [resume] brings it back.
     */
    fun suspend(block: String) {
        shownPaneSizes.remove(block)
        if (destroyed) return
        VeloCore.paneSuspend(core, block)
        // A pinch still under way when the pane goes off screen is over: its end may never come.
        // Settled after the pane has let its surface go, so no glyph is drawn again for a surface
        // that is going away (the core ends the pinch there too).
        scales.settle(block)
    }
    /** A pane's text scale (pinch, palette): 1 until it is changed, and gone with its block. */
    fun scaleOf(block: String): Float = scales.of(block)
    fun terminalFontPx(block: String?): Float =
        (env.settings.fontSize * env.pxPerSp).coerceAtLeast(4f) * (block?.let(::scaleOf) ?: 1f)

    /**
     * [live]: a pinch is still changing the scale, and [settleScale] follows at its end. Until
     * then the pane stretches the glyphs it has instead of drawing them again at every size.
     */
    fun scale(block: String, f: Float, live: Boolean = false) {
        if (destroyed) return
        scales.set(block, f.coerceIn(MIN_SCALE, MAX_SCALE), live)
    }
    /** The pinch that changed the scale of [block] has ended: the pane draws its text at that size. */
    fun settleScale(block: String) {
        if (!destroyed) scales.settle(block)
    }
    /** The gestures were cut off with fingers down: no pinch ends by itself, so all of them end here. */
    fun settleScales() {
        if (!destroyed) scales.settleAll()
    }
    /**
     * A menu's or the palette's text size command for the pane: [change] of its scale, then the
     * terminal is fitted to the new cell size, as after a pinch.
     */
    fun textSize(block: String, change: (Float) -> Float) {
        scale(block, change(scaleOf(block)))
        fit(block)
    }
    fun pan(block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
        if (!destroyed) VeloCore.panePan(core, block, dxPx, dyPx, xPx, yPx)
    }
    /**
     * A pointer's scroll over the pane, a wheel's or a trackpad's the platform reports as one: the core is told it is
     * no finger's drag, and keeps what is not a row of the history yet until the pointer scrolls on (#554). The
     * sideways part ([dxPx], 0 for a wheel that turns only up and down) moves a grid wider than the pane (#550).
     */
    fun pointerScroll(block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
        if (!destroyed) VeloCore.panePointerScroll(core, block, dxPx, dyPx, xPx, yPx)
    }
    fun copy(block: String): String = if (destroyed) "" else VeloCore.paneCopy(core, block, false)
    fun copyModeKey(block: String, key: Int, extend: Boolean): Boolean =
        !destroyed && VeloCore.paneCopyModeKey(core, block, key, extend)
    /** Selects the pane's whole kept history and screen, in copy mode or over a finger selection (the core's copy-mode A). */
    fun selectAll(block: String): Boolean = copyModeKey(block, android.view.KeyEvent.KEYCODE_A, false)
    /** A palette jump of the pane's viewport; true when it moved. Local: nothing is sent to the program. */
    fun jump(block: String, to: PaneJump): Boolean = !destroyed && VeloCore.paneJump(core, block, to.ordinal)
    fun find(block: String, needle: String, direction: Int = 0, topInsetPx: Int = 0, options: Int = 0): Long {
        // Early volatile check keeps main-thread cleanups from blocking on `coreLock` while
        // `destroyCore` joins a slow dial thread; the in-lock re-check guards against UAF (#911).
        if (destroyed) return -1L
        return synchronized(coreLock) {
            if (destroyed) -1L else VeloCore.paneFind(core, block, needle, direction, topInsetPx, options)
        }
    }
    fun viewportText(block: String): String = if (destroyed) "" else VeloCore.paneCopy(core, block, true)
    /** Select the word at pane-local pixel (x, y), or clear on a blank cell. */
    fun selectWord(block: String, x: Float, y: Float) {
        if (!destroyed) VeloCore.paneSelectWord(core, block, x, y)
    }
    /** Move the start or end handle to pane-local pixel (x, y); answers the range it left, in the shape of [selectionBounds]. */
    fun moveSelectionHandle(block: String, start: Boolean, x: Float, y: Float): IntArray? =
        if (destroyed) null else VeloCore.paneMoveSelectionHandle(core, block, start, x, y)
    /**
     * A step of a mouse's or a trackpad's selection at pane-local pixel ([x], [y]): [clicks] of the press choose a cell, a
     * word or a line, and [extend] (Shift) moves the selection's end there. The core keeps it; the program gets nothing.
     */
    fun pointerSelect(block: String, step: PointerStep, x: Float, y: Float, clicks: Int, extend: Boolean): PointerAnswer =
        PointerAnswer(if (destroyed) 0 else VeloCore.panePointerSelect(core, block, step.ordinal, x, y, clicks, extend))
    /** Visible handle anchors in pane-local pixels: start left/bottom, end right/bottom; null when none is on the surface. */
    fun selectionBounds(block: String): IntArray? = if (destroyed) null else VeloCore.paneSelectionBounds(core, block)
    /** Atomic selection-only copy: an absent range never falls back to screen contents. */
    fun selectedText(block: String): String = if (destroyed) "" else VeloCore.paneSelectedText(core, block)
    /** True when the pane has a selection: [copy] then copies it, else the whole screen. */
    fun hasSelection(block: String): Boolean = !destroyed && VeloCore.paneHasSelection(core, block)

    /** How many frames the pane's surfaces have taken; the same number again is the same picture (`ui/PaneStill.kt`). */
    fun swaps(block: String): Long = if (destroyed) -1 else VeloCore.paneSwaps(core, block)
    /** Which pane of [block] this is: the number changes when the pane of the block is made anew (`ui/GlobalCards.kt`, #532). */
    fun generation(block: String): Long = if (destroyed) -1 else VeloCore.paneGeneration(core, block)
    /** Ends the pane's selection: [copy] copies the whole screen again. */
    fun clearSelection(block: String) { if (!destroyed) VeloCore.paneClearSelection(core, block) }
    /** The keyboard's composition, drawn at the pane's cursor until committed ("" clears it). Nothing is sent. */
    fun preedit(block: String, text: String) { if (!destroyed) VeloCore.panePreedit(core, block, text) }
    /**
     * Whether the pane [after], which has the focus now, is the one the person asked for while [before] had it
     * (`HeldInput.zig`): what the keyboard still composes goes on there (#1362).
     */
    fun inputWentOn(before: String, after: String) = !destroyed && VeloCore.inputWentOn(core, before, after)
    /**
     * Where to type while this remote shows no pane: the pane before a new one the person asked for, while the core holds
     * what is typed into it for the new one. A new session is shown a moment before its first pane is known (#1362). Null
     * when nothing is held.
     */
    fun heldPane(): String? = if (destroyed) null else VeloCore.heldPane(core)
    /**
     * Sends what the keyboard composes to the pane that has the focus. Set by the view that types into this remote, and
     * called before the person goes elsewhere ([navigated]): from there on, what is typed is for where they went. Before
     * and not after, for the core may hold it for a new pane, and holds nothing more once they went elsewhere.
     */
    internal var finishTyping: (() -> Unit)? = null
    /** Text typed into the pane's terminal, as from a keyboard: sent as it is, with no command built for it. */
    open fun sendText(block: String, text: String): Boolean {
        if (destroyed) return false
        rowMenuCancel()
        return VeloCore.sendText(core, block, text)
    }
    /** True when the pane's terminal has bracketed paste on: its program takes a paste as one text and runs nothing by itself. */
    fun bracketedPaste(block: String): Boolean = !destroyed && VeloCore.paneBracketedPaste(core, block)
    /** A tap at ([x], [y]) that the pane's program takes as a left click at that cell; false, with nothing sent, when it does not take the mouse. */
    fun click(block: String, x: Float, y: Float): Boolean = !destroyed && VeloCore.paneClick(core, block, x, y)
    /** The link under the surface point ([x], [y]) of the pane: a hyperlink a program set, or a URL or path in its text. */
    internal fun linkAt(block: String, x: Float, y: Float): TerminalLink? =
        if (destroyed) null else TerminalLink.parse(VeloCore.paneLink(core, block, x, y))
    /** Underlines the link under ([x], [y]) until [unmarkLink]; false when there is none. */
    fun markLink(block: String, x: Float, y: Float): Boolean = !destroyed && VeloCore.paneMarkLink(core, block, x, y)
    fun unmarkLink(block: String) { if (!destroyed) VeloCore.paneUnmarkLink(core, block) }
    /** The images the terminal of the pane [block] holds, in the viewer's order (`ui/TerminalImages.kt`, #1274); null with no such pane. */
    fun imageList(block: String): String? = if (destroyed) null else VeloCore.paneImageList(core, block)
    /** The image the pane's last frame drew over its pixel ([x], [y]), for the viewer to open; null when none did there. */
    internal fun imageAt(block: String, x: Float, y: Float): TerminalImage? =
        if (destroyed) null else TerminalImage.parse(VeloCore.paneImageAt(core, block, x, y))
    /**
     * One image of the pane [block] as the core makes it for the viewer ([VeloCore.paneImagePixels]), or null when the terminal's
     * storage no longer holds it. Blocking, and a large copy: ask off the main thread.
     */
    fun imagePixels(block: String, id: Long, generation: Long, maxSide: Int): ByteArray? =
        if (destroyed) null else VeloCore.paneImagePixels(core, block, id, generation, maxSide)

    /**
     * Starts the one download this remote runs at a time: its cancel generation, which the
     * download's calls pass on, or null when another runs or the remote is gone. The core stays
     * until [endDownload], so the download's thread may call it; a [cancelDownload] or [destroy]
     * from now on ends it, whichever step it is at.
     */
    internal fun startDownload(): Long? {
        if (destroyed || downloadRunning) return null
        downloadRunning = true
        return VeloCore.downloadGeneration(core)
    }

    /** The download's thread no longer calls the core. Main thread. */
    internal fun endDownload() {
        downloadRunning = false
        if (destroyed && idle()) destroyCore()
    }

    /** Blocking, on the download's thread: the terminal of [block] opens [path] for download. */
    internal fun downloadBegin(block: String, path: String, ifNoneMatch: String?, generation: Long): RemoteFileAnswer =
        RemoteFileAnswer.parse(VeloCore.paneDownloadBegin(core, block, path, ifNoneMatch, generation))

    /** Blocking, on the download's thread: the file of [ticket] into the open file [fd]; see [VeloCore.downloadFetch]. */
    internal fun downloadFetch(ticket: String, fd: Int, announced: Long?, generation: Long): Long =
        VeloCore.downloadFetch(core, ticket, fd, announced ?: -1L, generation)

    /** Blocking, on the download's thread: ends the stream of [ticket], whose file the app does not need. */
    internal fun downloadRelease(ticket: String, generation: Long): Boolean = VeloCore.downloadRelease(core, ticket, generation)

    private val blockWorkers = mutableSetOf<Long>()

    internal fun rexScope(session: String): Long = if (destroyed || parked || !connected || state.session != session) 0L
        else VeloCore.blockScope(core, session, 0)

    /** Reserve before starting the thread: Stop also wins when a worker hasn't reached JNI yet. */
    internal fun runRexBlock(session: String, scope: Long, request: String, archive: ByteArray?, fd: Int, done: (String?) -> Unit): Long {
        if (scope == 0L || rexScope(session) != scope) return 0L
        val token = VeloCore.blockScope(core, session, scope)
        if (token == 0L) return 0L
        blockWorkers.add(token)
        val started = forwardWork<String?>("rex-block", null, {
            try {
                VeloCore.runBlock(core, token, session, request, archive, fd)
            } finally {
                VeloCore.stopBlock(core, token)
            }
        }, answersStartFailure = false) {
            blockWorkers.remove(token)
            done(it)
        }
        if (started) return token
        // No thread ran for the token: its reservation is given back, and the start is answered
        // once, by the 0 its caller completes itself (RexAction.start), never by [done].
        blockWorkers.remove(token)
        if (!destroyed) VeloCore.stopBlock(core, token)
        return 0L
    }

    internal fun stopRexBlock(token: Long) {
        if (!destroyed && token in blockWorkers) VeloCore.stopBlock(core, token)
    }

    private fun stopRexBlocks() {
        if (blockWorkers.isNotEmpty()) VeloCore.stopBlock(core, 0)
    }

    internal fun rexStatus(token: Long): String? = if (destroyed || token !in blockWorkers) null else VeloCore.blockStatus(core, token)

    internal fun rexStep(token: Long, generation: Long, step: String) =
        !destroyed && token in blockWorkers && VeloCore.blockStep(core, token, generation, step)

    /** Audio threads can outlive the service worker by a frame. Never call into a destroyed core. */
    internal fun rexPcm(token: Long, bytes: ByteArray, capture: Boolean): Int = if (destroyed) -1 else synchronized(coreLock) {
        if (destroyed) -1 else VeloCore.blockPcm(core, token, bytes, capture)
    }

    /** No thread but main calls the core: it may be destroyed. */
    private fun idle() = !composerRunning && !downloadRunning && forwardWorkers == 0

    /**
     * Runs [work] on a thread of its own that may call the core, then [done] on main with its
     * result, or with [failed] when it threw. The count of workers goes down either way, and a
     * core that waited for this worker alone is freed.
     * No thread could be started for it ([startWorker] threw, as a phone out of threads does):
     * [failed] still reaches [done] on main, so no caller waits for an answer that never comes,
     * unless [answersStartFailure] is false ([runRexBlock] answers its caller itself).
     */
    private fun <T> forwardWork(name: String, failed: T, work: () -> T, answersStartFailure: Boolean = true, done: (T) -> Unit): Boolean {
        forwardWorkers++
        val started = try {
            startWorker(name) {
                val result = try {
                    work()
                } catch (e: Throwable) {
                    Log.w(FORWARD_LOG, "$name failed", e)
                    failed
                }
                main.post {
                    forwardWorkers--
                    if (destroyed && idle()) destroyCore()
                    done(result)
                }
            }
            true
        } catch (_: OutOfMemoryError) {
            Log.w(FORWARD_LOG, "$name could not start")
            false
        }
        if (started) return true
        forwardWorkers--
        if (destroyed && idle()) destroyCore()
        if (answersStartFailure) main.post { done(failed) }
        return false
    }

    /** The thread a forward worker ([forwardWork]) runs on: open, as [sendText] is, for a test that makes a start fail. */
    protected open fun startWorker(name: String, body: () -> Unit) {
        Thread({ body() }, name).start()
    }

    private fun trackCallback(id: String) {
        val until = SystemClock.elapsedRealtime() + 5 * 60_000L
        callbackForwards.add(id)
        fun check() {
            if (destroyed || id !in callbackForwards) return
            if (!openLinks || !connected || SystemClock.elapsedRealtime() >= until) {
                closeForward(id)
                return
            }
            forwardWork("callback-check", false, { VeloCore.callbackForwardLive(core, id) }) { live ->
                if (destroyed || id !in callbackForwards) return@forwardWork
                if (live) main.postDelayed(::check, 1_000) else closeForward(id)
            }
        }
        main.postDelayed(::check, 1_000)
    }

    /**
     * Forwards the port of [link] to the phone for a tap on it in the terminal [block], and calls
     * [done] on main with where the phone reaches it. A forward of the same address is used again.
     */
    internal fun openForward(block: String, link: LoopbackLink, done: (ForwardAnswer) -> Unit) =
        openForward(link, done) { VeloCore.forwardOpen(core, block, link.remoteHost, link.port) }

    /** [openForward] for a link Rex asked this phone to open: its port is one of the machine [rexHost], null for the server's own (#1330). */
    private fun openRequested(block: String, rexHost: String?, link: LoopbackLink, done: (ForwardAnswer) -> Unit) =
        openForward(link, done) { VeloCore.forwardRequested(core, block, rexHost.orEmpty(), link.remoteHost, link.port) }

    private fun openForward(link: LoopbackLink, done: (ForwardAnswer) -> Unit, ask: () -> String?) {
        if (destroyed) return done(ForwardAnswer(code = "NotConnected"))
        forwardWork("forward-open", ForwardAnswer(code = "internal"), { ForwardAnswer.parse(ask()) }) { answer ->
            Log.i(FORWARD_LOG, "forward of ${link.label}: ${answer.status} ${answer.port} ${answer.code}")
            done(if (destroyed) ForwardAnswer(code = "NotConnected") else answer)
        }
    }

    private fun restoreForward(ticket: Long, server: String, forward: SavedForward, done: (ForwardAnswer) -> Unit) {
        VeloCore.forwardRestorable(core, ticket, true)
        val started = forwardWork("forward-restore", ForwardAnswer(code = "internal"), {
            ForwardAnswer.parse(VeloCore.forwardRestore(core, ticket, server, forward.rexHost.orEmpty(), forward.host, forward.port, forward.localPort))
        }) { answer ->
            Log.i(FORWARD_LOG, "restore of ${forward.listed().label}: ${answer.status} ${answer.port} ${answer.code}")
            done(answer)
        }
        // The core takes the ticket back itself as it answers.
        if (!started) VeloCore.forwardRestorable(core, ticket, false)
    }

    /** Why the saved [forward] could not be made on this connection; null when it runs or was not tried. */
    internal fun restoreFailure(forward: SavedForward): ForwardAnswer? = restorer.failure(forward)

    internal fun retryForward(server: String, forward: SavedForward) = restorer.retry(server, forward)

    /** Once this link's sweep was answered and its server said what it is. A tunnel needs a session to be in. */
    private fun restoreForwards() = restorer.update(
        state.serverHostId.takeIf { !destroyed && connected && sweepAnsweredLink == linkGeneration }, state.sessions.isNotEmpty(), state.forwards,
    )

    private fun noteForwards() {
        val open = state.forwards.size
        val restoring = forwardsRestoring
        // One that goes is no reason to keep the app, and who ends it says what is left ([destroy]).
        if (destroyed || (open == forwardsNoted && restoring == restoringNoted)) return
        forwardsNoted = open
        restoringNoted = restoring
        onForwardsChanged()
    }

    /** The dialog that asked for the ports of [block] (#799), and where each list the core reads for it again goes. On main only. */
    private class PortsFollowed(val block: String, val done: (PortsAnswer) -> Unit)

    /** The pane whose ports a dialog follows, as its last [panePorts] left it; null while no dialog asks. On main only. */
    private var portsFollowed: PortsFollowed? = null

    /**
     * Read and decode the one-shot reply on the worker; deliver only the picker model on main. From this question on
     * the core follows the pane (#799): each list it reads again on a `ports_changed` of the pane is told as a pane
     * report and goes to [done] as this answer does, until [unfollowPorts].
     */
    internal fun panePorts(block: String, done: (PortsAnswer) -> Unit) {
        if (destroyed) return done(PortsAnswer(code = "NotConnected"))
        portsFollowed = PortsFollowed(block, done)
        forwardWork("pane-ports", PortsAnswer(code = "unreadable"), { PortsAnswer.parse(VeloCore.panePorts(core, block)) }, done = done)
    }

    /**
     * The dialog that asked for a pane's ports went (#799): the core follows the pane no more, so nothing is asked of
     * the remote for it until a dialog asks again. Nothing is sent when no dialog asked.
     */
    internal fun unfollowPorts() {
        if (portsFollowed == null) return
        portsFollowed = null
        op("portsUnfollow")
    }

    /** What a person can do now with the pane [block], one of another creator than Rex's terminal (#1388): asked on a worker, [done] on main. */
    internal fun blockActions(block: String, done: (BlockActionsAnswer) -> Unit) {
        if (destroyed) return done(BlockActionsAnswer())
        forwardWork("block-actions", BlockActionsAnswer(), { BlockActionsAnswer.parse(VeloCore.blockActions(core, block)) }, done = done)
    }

    /**
     * The pane [block] takes the menu of a file row at its pixel (x, y) (#1394): the core's ticket for it, 0 when the
     * pane takes none there. Nothing is sent and nothing opens: the view asks [rowMenu] for what to show.
     */
    internal fun rowMenuAt(block: String, x: Float, y: Float): Long = if (destroyed) 0L else VeloCore.rowMenuAt(core, block, x, y)

    /**
     * Asks the pane's program for the menu of [ticket] on a worker; [done] on main with its rows. `none` when the remote
     * did not return a readable answer. The view only falls back while the ticket is current. A replaced menu or a
     * closed connection gives `stale` instead.
     */
    internal fun rowMenu(ticket: Long, done: (RowMenuAnswer) -> Unit) {
        if (destroyed) return done(RowMenuAnswer())
        forwardWork("row-menu", RowMenuAnswer(status = "none"), {
            val reply = VeloCore.rowMenu(core, ticket)
            if (reply == null && VeloCore.rowMenuCurrent(core, ticket)) RowMenuAnswer(status = "none") else RowMenuAnswer.parse(reply)
        }) { answer -> done(if (destroyed) RowMenuAnswer() else answer) }
    }

    /** Sends the [item]th row's action of the menu [ticket] once (#1394): false, with nothing sent, for a menu that is gone or a row that is none to run. */
    internal fun rowMenuRun(ticket: Long, item: Int): Boolean = !destroyed && VeloCore.rowMenuRun(core, ticket, item)

    /** Forgets the menu [ticket] (#1394): the view dismissed it, or fell back to its tools. */
    internal fun rowMenuClose(ticket: Long) {
        if (!destroyed) VeloCore.rowMenuClose(core, ticket)
    }

    /** Whether the menu [ticket] is still its pane's (#1394), also after a `none` answer, which the view closes itself. */
    internal fun rowMenuCurrent(ticket: Long): Boolean = !destroyed && VeloCore.rowMenuCurrent(core, ticket)

    /**
     * The ask for a row menu that a pane of this connection still awaits the answer to (#1394): how its view ends it. On
     * main only, and null while no pane awaits one. It ends first ([rowMenuCancel]), and its delayed answer does nothing,
     * at a gesture in any pane sharing the connection, at a key ([key]) or text typed or pasted into one, and when the
     * keys go elsewhere: the pane's window or the terminal input loses the focus.
     */
    internal var rowMenuPending: (() -> Unit)? = null

    /**
     * Ends only the ask a pane still awaits (#1394), before what ends it is handled ([rowMenuPending]). On main only.
     */
    internal fun rowMenuCancel() {
        val pending = rowMenuPending ?: return
        rowMenuPending = null
        pending()
    }

    /**
     * Receives each link a Rex user asked this phone to open (#546), decoded, on the main thread
     * ([onUrlOpen]). Its owner sets it; until then no screen takes the link.
     */
    internal var receiveUrlOpen: (HostConnection, UrlOpenRequest) -> Unit = { conn, request ->
        conn.urlOpenLink.urlOpened(request.call, UrlOpenOutcome.Away)
    }

    /** This remote as the workspace's [io.github.yhzion.velo.ui.UrlOpens] uses it. */
    internal val urlOpenLink: UrlOpenLink = object : UrlOpenLink {
        override val forwards get() = state.forwards
        override fun rexHost(block: String) = state.blocks[block]?.rexHost
        override fun openForward(block: String, link: LoopbackLink, done: (ForwardAnswer) -> Unit) = this@HostConnection.openForward(block, link, done)
        override fun openRequested(block: String, rexHost: String?, link: LoopbackLink, done: (ForwardAnswer) -> Unit) =
            this@HostConnection.openRequested(block, rexHost, link, done)
        override fun callbackReady(call: String): Boolean = !destroyed && connected && openLinks && env.onScreen && VeloCore.callbackReady(core, call)
        override fun openCallback(call: String, block: String, callback: UrlOpenRequest.Callback, done: (ForwardAnswer) -> Unit) {
            if (!callbackReady(call)) return done(ForwardAnswer(code = "Canceled"))
            forwardWork("callback-open", ForwardAnswer(code = "internal"), {
                ForwardAnswer.parse(VeloCore.callbackForward(core, call, block, callback.host, callback.port, callback.address, callback.pid ?: 0L))
            }) { answer ->
                if (destroyed) return@forwardWork done(ForwardAnswer(code = "NotConnected"))
                if (answer.status == "ok") answer.id?.let(::trackCallback)
                done(answer)
            }
        }
        override fun closeCallback(id: String) { closeForward(id) }
        // The core words the answer for the server (`UrlOpen.outcome`) and drops one for a call it holds no more.
        override fun urlOpened(call: String, outcome: UrlOpenOutcome, detail: String) {
            Log.i(FORWARD_LOG, "url open $call: ${outcome.wire}")
            op("urlOpened", "call" to call, "outcome" to outcome.wire, "detail" to detail)
        }
        override fun notice(text: String) { error = text }
    }

    // A handoff this build cannot read is not dropped: the core hears it and answers the asking client.
    override fun onUrlOpen(json: String): Boolean {
        val request = UrlOpenRequest.parse(json) ?: return false
        main.post { if (!destroyed) receiveUrlOpen(this, request) }
        return true
    }

    /**
     * Receives each action a Rex user asked this phone to perform, other than a link (#803), decoded, on the main thread
     * ([onAction]). Its owner sets it; until then the action is answered as not performed.
     */
    internal var receiveAction: (HostConnection, ActionRequest) -> Unit = { conn, request ->
        conn.actionLink.actionPerformed(request.call, ActionOutcome.Away)
    }

    /** This remote as the workspace's [RemoteActions] answers it. */
    internal val actionLink: ActionLink = object : ActionLink {
        override fun actionPerformed(call: String, outcome: ActionOutcome, detail: String, result: JsonElement?) {
            Log.i(FORWARD_LOG, "action $call: ${outcome.wire}")
            op("actionPerformed", "call" to call, "outcome" to outcome.wire, "detail" to detail, "result" to result)
        }
    }

    // The same: a handoff of another action this build cannot read is answered by the core.
    override fun onAction(json: String): Boolean {
        val request = ActionRequest.parse(json) ?: return false
        main.post { if (!destroyed) receiveAction(this, request) }
        return true
    }

    /**
     * Receives each question a Rex action asks the person (#657), and the end of one, decoded, on the main
     * thread ([onPrompt]). Its owner sets it; until then no screen shows a question.
     */
    internal var receivePrompt: (HostConnection, ScriptPrompt) -> Unit = { conn, prompt ->
        if (!prompt.ended) conn.promptLink.declined(prompt.call)
    }

    /** This remote as the question on screen uses it ([io.github.yhzion.velo.ui.ScriptPromptHost]). */
    internal val promptLink: PromptLink = object : PromptLink {
        override val live get() = !destroyed
        // The core checks the answer against the question (`Prompt.reply`) and drops one for a question that ended.
        override fun answered(call: String, answer: PromptAnswer) { op("promptAnswered", "call" to call, "answer" to answer.json()) }
        // Null leaves `busy` out: the core reads it as false.
        override fun declined(call: String, busy: Boolean) { op("promptDeclined", "call" to call, "busy" to busy.takeIf { it }) }
    }

    // A question this build cannot read is not dropped: the core hears it and answers the server itself.
    override fun onPrompt(json: String): Boolean {
        val prompt = ScriptPrompt.parse(json) ?: return false
        main.post { if (!destroyed) receivePrompt(this, prompt) }
        return true
    }

    /** Ends the forward [id] ([ForwardInfo.id]): the phone stops listening, and its tunnel block closes. */
    fun closeForward(id: String) {
        if (destroyed) return
        callbackForwards.remove(id)
        forwardWork("forward-close", Unit, { VeloCore.forwardClose(core, id) }) {}
    }

    /** What [forward] is now on this connection ([ForwardInfo.isNow]); null when it is open here no more. */
    internal fun forwardNow(forward: ForwardInfo): ForwardInfo? = state.forwards.firstOrNull { it.isNow(forward) }

    /**
     * The person stops [forward]: it ends, and is not restored any more (#1421). What it is now counts: since the person was
     * asked it can have been made again. A port that was stopped never comes back.
     */
    fun stopForward(forward: ForwardInfo) {
        if (destroyed) return
        val now = forwardNow(forward) ?: forward
        env.store.savedForwards.forget(now)
        closeForward(now.id)
    }

    /** Ends the running download, if any. Main thread. */
    fun cancelDownload() {
        if (!destroyed && downloadRunning) VeloCore.downloadCancel(core)
    }
    /**
     * Paste [text] into the pane. The core frames it for a terminal with bracketed paste. For one
     * without, it writes a text with a line break or a control character only when [confirmed],
     * and reports `paste_needs_confirm` otherwise: the terminal may have left bracketed paste
     * since [bracketedPaste] was asked.
     */
    fun paste(block: String, text: String, confirmed: Boolean): Boolean {
        if (destroyed) return false
        rowMenuCancel()
        return VeloCore.paste(core, block, text, confirmed)
    }
    /** The pane's size or text size has settled: the core fits the terminal to it. */
    fun fit(block: String) = op("fit", "block" to block)
    /** A finger went down on the pane: this device is the one in use. */
    fun touched(block: String) = op("touch", "block" to block)

    private val paneWrites = mutableMapOf<String, (PaneWriteResult, String) -> Unit>()
    private var paneWriteSerial = 0L

    /**
     * Write [text] to the terminal [block] of [session] for an answer from a notification: the
     * core reads the pane's program status first and writes only while the server still
     * reports [record] blocked with [kind] and, when given, [updatedAt] (`Core.paneWrite`).
     * Any session works, selected or not, and a parked row too. Nothing waits for a
     * connection: [done] runs once on main with the result and the core's reason. Returns
     * the write's tag for [forgetPaneWrite].
     */
    internal fun paneWrite(session: String, block: String, text: String, record: String, kind: String?, updatedAt: String?,
                  done: (PaneWriteResult, String) -> Unit): String {
        val tag = "w${++paneWriteSerial}"
        if (destroyed) {
            main.post { done(PaneWriteResult.NotSent, "the connection was closed") }
            return tag
        }
        paneWrites[tag] = done
        op("paneWrite", "tag" to tag, "session" to session, "block" to block, "text" to text, "expect" to buildJsonObject {
            put("id", record)
            kind?.let { put("kind", it) }
            updatedAt?.let { put("updatedAt", it) }
        })
        return tag
    }

    /** The caller stopped waiting for the write [tag]; its result, should it come, is dropped. */
    internal fun forgetPaneWrite(tag: String) {
        paneWrites.remove(tag)
    }

    private val paneScreens = mutableMapOf<String, (String?) -> Unit>()
    private var paneScreenSerial = 0L

    /**
     * Read the last lines of the text of the terminal [block] of [session], for the
     * notification of its prompt (`Core.paneScreen`, #32). The server has the text of every
     * terminal, so any session works, selected or not, and a pane no view shows. [done] runs
     * once on main: with the lines, or with null when they could not be read or did not come
     * within [SCREEN_WAIT_MS], so that the notification is not kept back.
     */
    internal fun paneScreen(session: String, block: String, done: (String?) -> Unit) {
        if (destroyed) {
            main.post { done(null) }
            return
        }
        val tag = "s${++paneScreenSerial}"
        paneScreens[tag] = done
        op("paneScreen", "tag" to tag, "session" to session, "block" to block)
        main.postDelayed({ paneScreens.remove(tag)?.invoke(null) }, SCREEN_WAIT_MS)
    }

    /**
     * Stops the core for good; nothing of the remote is drawn any more. The panes give their
     * surfaces back here, before the views go; the core itself is torn down on its own thread,
     * because that joins a control thread that may sit in a dial to a machine that is off.
     */
    override fun destroy() {
        if (destroyed) return
        for (block in state.blocks.keys) VeloCore.paneSurface(core, block, null, 0, 0)
        // The blocks of other sessions that are drawn are not in the state's `blocks`.
        for (wanted in streams.sent) VeloCore.paneSurface(core, wanted.block, null, 0, 0)
        invalidateComposer()
        stopRexBlocks()
        destroyed = true
        callbackForwards.clear()
        onCloseSettled(this, Long.MAX_VALUE, 0L, VeloCore.retireCloses(core))
        // One on its way counts for the app as an open one does, and the answer of neither comes any more.
        val forwarded = state.forwards.isNotEmpty() || forwardsRestoring > 0
        publish(UiState(), UiState().steady(), dials)
        env.store.savedForwards.unwatch(savedForwardsWatcher)
        // The core ends the forwards as it goes, and makes none that is on its way.
        restoreForwards()
        if (forwarded) onForwardsChanged()
        error = null
        failure = null
        // A clipboard paste that waits for focus or for its read ends here; its late steps do nothing.
        uploading = null
        uploadOwner = null
        // The core reports nothing more: a write it was checking or sending may have gone out.
        val writes = paneWrites.values.toList()
        paneWrites.clear()
        for (done in writes) main.post { done(PaneWriteResult.Unconfirmed, "the connection was closed") }
        val screens = paneScreens.values.toList()
        paneScreens.clear()
        for (done in screens) main.post { done(null) }
        // A download that waits for an answer or streams a file ends now ([endDownload]).
        if (downloadRunning) VeloCore.downloadCancel(core)
        if (idle()) destroyCore()
    }

    private fun destroyCore() = Thread({ synchronized(coreLock) { VeloCore.destroy(core) } }, "core-destroy").start()

    /**
     * How many times the focused pane, tab or session changed: each state the core publishes is
     * counted, so a focus that left a pane and came back counts twice ([io.github.yhzion.velo.ui.TapGestureInput]).
     */
    internal var focusMoves = 0L
        private set

    private fun apply(delivery: StateDelivery, dial: Long) {
        // A link the core holds, from a dial before the wait, ends the wait: it is shown as it is.
        if (localBlocked && delivery.state.status == "connected") localBlocked = false
        // Waiting for the node is connecting, and waiting for the leave to reach the local network is that wait
        // (#995), whatever the core says before its first dial: the core, which was not asked to dial, says "idle",
        // which would hide the notice and its Allow button. Those are the only states whose steady copy is made
        // here: the delivered copy has the core's status.
        val next = when {
            waiting -> delivery.state.copy(status = "connecting")
            localBlocked -> delivery.state.copy(status = LOCAL_NETWORK_STATUS)
            else -> delivery.state
        }
        scales.retain(next)
        cover.keep(next.blocks.keys)
        val wasConnected = connected
        val wasParked = parked
        val wasStatus = state.status
        val wasHostId = state.serverHostId
        val serverSaid = next.serverVersion != null && (next.serverVersion != state.serverVersion ||
            next.serverCommit != state.serverCommit || next.serverApiRevision != state.serverApiRevision || next.serverPlatform != state.serverPlatform)
        if (next.focused != state.focused || next.window != state.window || next.session != state.session) focusMoves++
        if (next.confirmedCloseId != state.confirmedCloseId || next.settledCloseId != state.settledCloseId || next.undoCloseId != state.undoCloseId) {
            onCloseSettled(this, next.settledCloseId, next.undoCloseId, next.confirmedCloseId)
        }
        // Each count the core moves to is a notice. A new core's first state says zero: no notice.
        if (next.balanceNoticeId > 0 && next.balanceNoticeId != state.balanceNoticeId) balanceNote.report(next.balanceNoticeId)
        publish(next, if (waiting || localBlocked) next.steady() else delivery.steady, dial)
        if (connected) updateActivityTargets(this, next)
        if (connected) noteActivity()
        failure = keptFailure(failure, next.status)
        if (connected) stoppedOn = stoppedAfter(stoppedOn, DialEvent.Connected)
        // While connected, and once as the link goes down: last seen is kept as when it went down.
        if (serverSaid || connected || wasConnected) onServerSaid(next)
        if (connected != wasConnected) {
            if (!connected) callbackForwards.toList().forEach(::closeForward)
            if (connected) {
                restoring = null
                // A Reconnect that went through: a later failure is no answer to it.
                errorNote.connected()
                // The core keeps the set while its link is down; said again, it is sure to hold.
                streams.resend()
                // Once per link: the forwards of an app that was stopped left their blocks, and so can a create whose
                // answer never came. A sweep that could not look is over as well, and closes nothing any more.
                if (sweptLink != linkGeneration) {
                    val link = linkGeneration
                    sweptLink = link
                    forwardWork("forward-sweep", false, { VeloCore.forwardSweep(core) }) {
                        // The answer of a link that ended says nothing of this one, whose own sweep may still run.
                        if (link == linkGeneration) {
                            sweepAnsweredLink = link
                            restoreForwards()
                        }
                    }
                }
            }
            // Publish connectivity before deciding whether this bootstrap should attach anything.
            onConnectivityChanged()
        }
        if (next.status != wasStatus) onStatusChanged(this)
        if (parked) {
            // Parked panes stop streaming, but a changed server identity still rewires one connection per server.
            if (connected && state.serverHostId != wasHostId) onConnectivityChanged()
            restoreForwards()
            return
        }
        if (connected && waitingForSessions) {
            resumeSessionIfAvailable()
        } else if (connected && !wasConnected && !wasParked) {
            sessionToRestore(env.store.lastSession(url), next.sessions.map { it.id }, next.session)?.let(::restoreSession)
        }
        val session = next.session
        if (restoring != null && (session == restoring || (connected && next.sessions.none { it.id == restoring }))) {
            restoring = null
        }
        if (session != null && restoring == null && session != env.store.lastSession(url)) {
            env.store.saveLastSession(url, session)
        }
        // Late, as the remote list may close this connection for it: the server said which machine it is (#855).
        if (connected && state.serverHostId != wasHostId) onConnectivityChanged()
        // After that: a connection that is closed as another one reaches its server has no forward to restore (#1421).
        restoreForwards()
    }

    private fun postStateRequest() {
        // Never re-enter JNI under the native host delivery lock.
        main.post { if (!destroyed) VeloCore.requestState(core) }
    }

    override fun onState(gen: Long, full: Boolean, json: String) {
        // Capture on receipt, not on main: a later local redial cannot explain an already queued drop.
        val dial = dials
        val decoded = nativeState.accept(gen, full, json) ?: return
        main.post { if (!destroyed) apply(decoded, dial) }
    }

    internal val activityReadState = io.github.yhzion.velo.ui.ActivityReadState(env.store.activityReadReceipts(url),
        io.github.yhzion.velo.ui.ManualUnread(env.store.manualUnread(url)) { env.store.saveManualUnread(url, it) },
    ) { env.store.saveActivityReadReceipts(url, it) }
    /** Notes which Activity group each tab is in now ([io.github.yhzion.velo.ui.observeActivity]): with every state and report. */
    internal fun noteActivity() = io.github.yhzion.velo.ui.observeActivity(state, activityReadState, System.currentTimeMillis())

    internal var visibleActivityPanes: Set<PaneAddress> = emptySet()
    private var watchedPanes = emptySet<PaneAddress>()

    internal fun watchPanes(targets: Set<PaneAddress>) {
        if (destroyed || targets == watchedPanes) return
        activityReadState.retainTargets(targets.toSet())
        watchedPanes = targets
        VeloCore.command(core, buildJsonObject {
            put("op", "paneWatches")
            put("panes", Json.encodeToJsonElement(targets))
        }.toString())
    }

    override fun onPaneReport(json: String) {
        programCopy(json)?.let { text ->
            main.post { if (!destroyed) receiveProgramCopy(this, text) }
            return
        }
        // A list the core read again for the pane whose ports a dialog follows (#799), decoded here as the state is.
        portsChanged(json)?.let { (block, answer) ->
            main.post { if (!destroyed) portsFollowed?.takeIf { it.block == block }?.done?.invoke(answer) }
            return
        }
        // Decoded here, on the core's thread, as the state is (StateDelivery): on the main thread it delayed what the user touched.
        val report = decodePaneReport(json) ?: return
        main.post { if (!destroyed) receivePaneReport(this, report) }
    }

    /** Receives what a program on the shown, focused pane copied ([onPaneReport], #650), on the main thread. Its owner sets it. */
    internal var receiveProgramCopy: (HostConnection, String) -> Unit = { _, _ -> }

    override fun onPaneWrite(tag: String, result: String, message: String) {
        main.post { paneWrites.remove(tag)?.invoke(PaneWriteResult.fromWire(result), message) }
    }

    override fun onPaneScreen(tag: String, text: String) {
        main.post { paneScreens.remove(tag)?.invoke(text.ifEmpty { null }) }
    }

    override fun onCreated(session: String, window: String, tag: Long) {
        // As the core tells it, before the state of the same moment is applied: the id is known when the tab shows.
        main.post {
            if (destroyed) return@post
            // Without a tab it is a session: the sidebar brings its row into view (#1332).
            if (window.isEmpty()) env.madeSession.last = MadeSession.Made(url, session)
            placeVisits?.created(tag, hostKey(url), session, window.ifEmpty { null })
        }
    }

    override fun onReconnectToken(address: String, token: String) {
        main.post { if (!destroyed) env.store.saveToken(url, address, token) }
    }

    override fun onError(code: String, message: String, fix: String, hop: String) {
        // Read on the core's thread, when the core hands the failure over: the dial it answers.
        val dial = dials
        main.post {
            if (destroyed) return@post
            // Already-connected panes keep their output. Keep the transport reason beside it
            // without raising a transient command error or stopping automatic retries.
            if (code == "link_interrupted") {
                val reason = when (message) {
                    "", "ConnectionClosed" -> "The connection closed."
                    "ConnectionResetByPeer" -> "The remote computer reset the connection."
                    "ConnectionTimedOut", "Timeout", "TimedOut" -> "The connection timed out."
                    else -> message
                }
                failure = ConnectionFailure(code, reason)
                ConnectionEnds.recordError(url, FailureReason.from(code, message), hop)
                failureDial = dial
                return@post
            }
            val text = errorText(code, message)
            errorNote.report(text)
            // The core reports a failed connect before the state that says so (`Core.release`
            // hands over the errors first), so the status here is still the attempt's own.
            val reported = connectionFailure(code, message, fix)
            failure = keptFailure(failure, state.status, reported)
            if (reported != null && failure === reported) {
                failureDial = dial
                ConnectionEnds.recordError(url, FailureReason.from(code, message), hop)
            }
            stoppedOn = stoppedAfter(stoppedOn, DialEvent.Failed(code))
            onStatusChanged(this)
        }
    }

    // May run after destroy, on a render thread the core gave up: see CoreListener.rasterizeGlyph (#178).
    override fun rasterizeGlyph(utf8: ByteArray, bold: Boolean, italic: Boolean, cellW: Int, cellH: Int, columns: Int): ByteArray? =
        env.rasterizer.rasterize(utf8, bold, italic, cellW, cellH, columns)

    companion object {
        private const val TARGET_CHANGED = "The original pane or connection changed. Check it before sending again."
        /** The logcat tag of [CoreEnv.logSelections]. */
        const val SELECTION_LOG = "velo.selection"
        /** The logcat tag of port forwards. */
        const val FORWARD_LOG = "velo.forward"
        /** A dial that waited for the CA export (#253): how long. */
        const val CAS_LOG = "velo.cas"
        /**
         * The ops by which the person says what the remote shows, as [selectSession] does: [navigations] moves at
         * each. A tab or a session chosen or made; a pane shown again, focused, zoomed or unzoomed; and a pane
         * moved, split off, floated or brought back, which the remote shows and focuses, taking the person to it.
         * Each is sent by something the person did, by no way of the app's own. Of the companion, made before any
         * connection is: a connection's own making sends ops.
         */
        private val SHOWN_OPS = setOf(
            "selectWindow", "newWindow", "newSession", "restorePane", "focus", "zoom", "unzoom",
            "movePane", "swapPanes", "moveToNewTab", "restoreInNewTab", "undoMove", "split", "newFloating", "undoClose",
        )

        /**
         * The failure that an answer of [VeloCore.sendComposer] stands for; null for "OK". A failure
         * is "<code> <files sent> <file that failed>" ([composerFailure] of the code), the file -1
         * when the failure is no one file's. No answer at all is a send that may have written.
         */
        internal fun composerResult(answer: String?): ComposerFailure? {
            val parts = answer?.split(' ')
            if (parts?.size != 3) return composerFailure(answer)
            val failure = composerFailure(parts[0]) ?: return null
            val sent = parts[1].toIntOrNull() ?: 0
            val file = parts[2].toIntOrNull()?.takeIf { it >= 0 }
            return ComposerFailure(failure.message, failure.wroteNothing, failure.targetGone, sent, file)
        }

        /**
         * The failure that a code of `Core.sendComposer` stands for; null for "OK". Only the
         * codes that `Core.sendComposer` and `protocol.composerInput` return before the step's
         * request goes to the writer count as nothing written. Every other code, and no code at
         * all, can come after a write: TargetChanged, for one, also ends the wait for a write's
         * confirmation, and Canceled stops an upload under way. TargetChangedBeforeWrite
         * is the same change found before anything was written.
         */
        internal fun composerFailure(code: String?): ComposerFailure? = when (code) {
            "OK" -> null
            // The core's target generation only grows, so this target cannot be sent to again.
            "TargetChangedBeforeWrite" -> ComposerFailure(TARGET_CHANGED, wroteNothing = true, targetGone = true)
            "TargetChanged", "Canceled" -> ComposerFailure(TARGET_CHANGED, wroteNothing = false, targetGone = true)
            "InputBusy" -> ComposerFailure("The terminal is still receiving other input.", wroteNothing = true)
            // Also when the terminal left bracketed paste before the text's write: the core then drops that write unsent.
            "PasteModeRequired" -> ComposerFailure("The terminal must have bracketed paste enabled for line breaks or tabs.", wroteNothing = true)
            "ControlCharacter" -> ComposerFailure("Remove control characters before sending.", wroteNothing = true)
            "TextTooLarge" -> ComposerFailure("Shorten the draft to 65,523 UTF-8 bytes or less.", wroteNothing = true)
            "FileTooLarge" -> ComposerFailure("Choose a file of 8 MiB or less.", wroteNothing = true)
            "BadFileName" -> ComposerFailure("Choose a file with a valid file name.", wroteNothing = true)
            "EmptyDraft" -> ComposerFailure("Add text or select a file before sending.", wroteNothing = true)
            "ServerRefused" -> ComposerFailure("The remote refused the request. Check the original pane before sending again.", wroteNothing = false)
            "Timeout" -> ComposerFailure("Confirmation timed out. Check the original pane before sending again.", wroteNothing = false)
            else -> ComposerFailure("Send not confirmed. Check the original pane before sending again.", wroteNothing = false)
        }
        /** The smallest and largest text scale of a pane. */
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 3f
        /** One step of Text Size Larger and Smaller. */
        const val TEXT_SIZE_STEP = 1.15f
        /** The longest a first dial waits for the node; a node that starts takes 2 to 5 s to run. */
        const val NODE_WAIT_MS = 10_000L
        /**
         * The longest a notification waits for its pane's last lines ([paneScreen]): two
         * requests to the server, which a tailnet answers well within it. Short enough that
         * the notification does not seem late, since it is posted without the lines after it.
         */
        const val SCREEN_WAIT_MS = 800L
    }
}

/**
 * Why a composer send was not confirmed. The first [sent] files went, and their paths are in
 * the pane; [failedFile] is the file whose step failed, null when the failure is no one file's
 * (the text, the pane, another send). [wroteNothing]: the failed step wrote nothing, so the rest
 * of the draft (its other files and the text) reached nothing and can be sent again. Otherwise
 * part of it may be there, and a second send could type that part twice. [targetGone]: the pane
 * the draft was opened for can no longer be sent to.
 */
class ComposerFailure(
    val message: String, val wroteNothing: Boolean, val targetGone: Boolean = false, val sent: Int = 0, val failedFile: Int? = null,
)

/**
 * A connection failure as `onError` reported it: [code], the [text] the app shows
 * ([errorText]), and [fix], a one-line command that fixes it ("" when none; the SSH pool's).
 */
data class ConnectionFailure(val code: String, val text: String, val fix: String = "")

/**
 * The connection failure kept once the status is [status] ([HostConnection.failure]): the one
 * [reported] by `onError` while the remote is not connected, else the one [kept] before. A
 * connected status ends it. An error reported while connected is a command's, not the
 * connection's: the notice alone shows it.
 */
internal fun <T> keptFailure(kept: T?, status: String, reported: T? = null): T? =
    if (status == "connected") null else reported ?: kept

/**
 * What an `onError` report of [code], [message] and [fix] gives [keptFailure] as the reason the
 * remote is down, or null for `not_connected`. That code says that the core refused a command
 * while the connection was down, not why it is down, so the reason kept before stays.
 */
internal fun connectionFailure(code: String, message: String, fix: String): ConnectionFailure? =
    if (code == "not_connected") null else ConnectionFailure(code, errorText(code, message), fix)

/**
 * A connection's failure notice ([io.github.yhzion.velo.ui.ErrorNotice]), shown for a while after each
 * new text. The core's own retries report the same text again and keep the notice as it is. The
 * user's Reconnect [renew]s it: when it fails as the last retry did, its failure is shown anew
 * instead of going at the old deadline (#277).
 */
internal class ErrorNote {
    var text by mutableStateOf<String?>(null)
    /**
     * Changes when the notice starts again: a renewal. The notice's timer and the notice itself
     * ([io.github.yhzion.velo.ui.ErrorNotice], #280) are keyed by it.
     */
    var reports by mutableLongStateOf(0L)
        private set

    fun renew(value: String) {
        text = value
        reports++
    }

    /** The next failure reported answers the user's Reconnect ([report]). */
    private var answersUser = false

    /** The user tapped Reconnect: the failure that answers it renews the notice. */
    fun userDialed() {
        answersUser = true
    }

    /**
     * A failure the core reported: the notice says it. Only the one that answers the user's
     * Reconnect [renew]s it; a retry of the core's own, or a reconnect the app made itself (a
     * change of the key list, #292), leaves a notice that says the same as it is.
     */
    fun report(value: String) {
        if (answersUser) renew(value) else text = value
        answersUser = false
    }

    /** The remote connected: the notice goes, and a later failure is no answer to a Reconnect that went through. */
    fun connected() {
        answersUser = false
        text = null
    }

    /** The notice shown as [seenText] at [seenReports] is over: clear it unless something came since. */
    fun expire(seenText: String, seenReports: Long) {
        if (text == seenText && reports == seenReports) text = null
    }
}

/**
 * The notice of auto-balance (#859), which the core counts each time it evens out a split that came with a ratio of
 * its own ([UiState.balanceNoticeId]). Each count is shown anew ([io.github.yhzion.velo.ui.BalanceNotice] is keyed by
 * it) and leaves by its time ([io.github.yhzion.velo.ui.BalanceNoticeTimer]).
 */
internal class BalanceNote {
    /** The count shown; null hides the notice. */
    var shown by mutableStateOf<Long?>(null)
        private set

    fun report(count: Long) { shown = count }

    /** The notice shown for [count] is over: clear it unless a later one came. */
    fun expire(count: Long) {
        if (shown == count) shown = null
    }
}

/**
 * The SSH pool's failure codes (`native/tailscale/rexssh/errors.go`) and the core's own for ssh
 * (`no_user`, `ssh_unavailable`, `ssh_not_ready`): their message is a whole sentence for the user.
 * A `login_refused` sentence (also reported as `closed_before_login` while the core tries again)
 * can have a second line, the host's own words under "HOST says:", cleaned to one line by the pool.
 */
private val sshSentenceCodes = setOf(
    "malformed", "no_user", "unreachable", "not_ssh", "closed_before_login", "password_refused",
    "key_refused", "host_key_changed", "declined", "not_installed", "ssh_unavailable", "ssh_not_ready",
    "no_common_algorithm", "login_refused", "answer_stalled",
)

/**
 * What the owner of someone else's Rex server must do to let this tailnet member in. A server's tailnet node lets in
 * only the Tailscale user who signed it in, unless it allows tailnet members (`rex server tailscale on --help`), and it
 * answers every request of a caller it does not let in with 403 (llms.txt "Endpoints"). A server added by its address
 * then fails with HTTP 403 (#72); the start screen's "no computer" card says the first command in its share step.
 */
internal const val MemberAccessHint =
    "If the computer is someone else's, its owner must run `rex server tailscale on --allow-tailnet-members`, " +
        "or start the server with `--tailscale-allow-tailnet-members`."

/**
 * What the app shows for an `onError` report: an SSH sentence as it is, else `code: message`, with the code said once
 * where the server's message begins with it (#1388). A connection the server
 * refused with 403 adds [MemberAccessHint] on a line of its own: that is what a tailnet member who is not the
 * server's owner gets (`Core.runConnection` names the status).
 */
internal fun errorText(code: String, message: String): String = when {
    code in sshSentenceCodes -> message
    code == "connect_failed" && message.endsWith("(HTTP 403)") -> "$code: $message\n$MemberAccessHint"
    else -> "$code: ${message.removePrefix("$code: ")}"
}

/**
 * The failures retrying cannot fix (`permanent_failures` in `native/src/rex/Core.zig`): the core
 * stops on them until the user reconnects (a `key_refused` remote also when the key list changes,
 * once), since trying again would ask the user again, pile up refused logins or probe for nothing.
 * A host that left an answer without a reply (`answer_stalled`, #786) is one: another login would
 * send the answer, and a second push or link with it.
 */
private val stoppingFailures = setOf(
    "declined", "host_key_changed", "password_refused", "key_refused", "not_installed", "malformed", "no_user", "ssh_unavailable",
    "no_common_algorithm", "login_refused", "answer_stalled",
)

/**
 * Whether a remote stopped on [code] ([HostConnection.stoppedOn]) may be connected again
 * without the user (a tailnet change, [AppController]'s redial): not when the core stopped on
 * a failure retrying cannot fix. A new process dials it again all the same: opening the app
 * counts as the user's Reconnect (ruling P9).
 */
fun mayReconnectAutomatically(code: String?): Boolean = code !in stoppingFailures

/** What happens to a remote's connection, as far as its stop is concerned ([stoppedAfter]). */
sealed interface DialEvent {
    /** `onError` reported [code]: a connection failure, or a command refused while down. */
    data class Failed(val code: String) : DialEvent
    /** The remote connected. */
    data object Connected : DialEvent
    /** The user tapped Reconnect. */
    data object UserReconnect : DialEvent
}

/**
 * The failure a remote is stopped on ([HostConnection.stoppedOn]) after [event]: a failure
 * retrying cannot fix stops it; any other report (a transient failure, a command refused while
 * down) leaves the stop as it was; a connection or the user's Reconnect ends it.
 */
internal fun stoppedAfter(stoppedOn: String?, event: DialEvent): String? = when (event) {
    is DialEvent.Failed -> if (mayReconnectAutomatically(event.code)) stoppedOn else event.code
    DialEvent.Connected, DialEvent.UserReconnect -> null
}

/** The text of the core's report of a program's copy (`{"copy":…}`, #650); null for every other report. */
internal fun programCopy(report: String): String? {
    if (!report.startsWith("{\"copy\":")) return null
    return runCatching { Json.parseToJsonElement(report).jsonObject["copy"]?.jsonPrimitive?.content }.getOrNull()
}
