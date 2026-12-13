package io.github.yhzion.velo

import android.content.Context
import android.content.SharedPreferences
import android.net.InetAddresses
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.remoteHost
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.usableUrl
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal const val NeedsLogsReason = "This tailnet needs Tailscale's logs, and Velo does not send them."

/** What the "Send logs to Tailscale" switch means (#787): the words under it. */
internal const val SendLogsExplanation = "Tailscale's logs, and the tailnet's network flow logs, go to Tailscale."

/** What turning the switch on does, under the button that turns it on where the switch itself is not in sight. */
internal const val SendLogsTurnOnNote = "Velo then sends Tailscale's logs, and the tailnet's network flow logs, to Tailscale."

private fun loggingRequired(health: JsonArray?): Boolean = health?.any {
    it is JsonPrimitive && it.isString && "tailnet requires logging to be enabled" in it.content
} == true

/** What tailscale.com v1.104.4 writes to `Status.Health` when Tailnet Lock blocks this node (`health/healthmsg.LockedOut`). */
internal const val TailnetLockedOutHealth =
    "this node is locked out; it will not have connectivity until it is signed. For more info, see https://tailscale.com/s/locked-out"

/** Heading of the Tailnet Lock lockout block (#889). */
internal const val TailnetLockedOutTitle = "Tailnet Lock"

/** One-line summary of a Tailnet Lock lockout, for the Remotes row and Add Remote warning (#889). */
internal const val TailnetLockedOutSummary = "Locked out by Tailnet Lock"

/** Why a node locked out by Tailnet Lock cannot connect, and what lets it in (#889). */
internal const val TailnetLockedOutReason =
    "This device is locked out by Tailnet Lock. Sign it from a trusted device on the tailnet."

/** Shown in place of the sign command when the node's status has not reported its key yet (#889). */
internal const val TailnetLockedOutKeyUnknown = "This device's node key is not known yet."

/**
 * Trims [raw] and returns it when it is a usable node key, or "" when it is absent, blank, or an
 * all-zero `nodekey:000…` placeholder that Tailscale emits for `PeerStatus.PublicKey` before a
 * netmap populates `Self` (#902).
 */
internal fun usableNodeKey(raw: String?): String {
    val key = raw?.trim().orEmpty()
    if (key.isEmpty()) return ""
    val body = key.removePrefix("nodekey:")
    if (body != key && body.isNotEmpty() && body.all { it == '0' }) return ""
    return key
}

/**
 * The Tailscale CLI command to run on a trusted signing device so this node can join the tailnet
 * (`cmd/tailscale/cli/tailnet-lock.go:251,481`, `tailscale lock sign <node-key> [<rotation-key>]`):
 * appends [rotationKey] (`tlpub:…`) when known so later key renewals do not re-lock the node,
 * falls back to the one-argument form while [rotationKey] is blank, and returns null while
 * [nodeKey] is blank or all zeros (#889, #902). Velo never runs this command.
 */
internal fun tailnetLockSignCommand(nodeKey: String, rotationKey: String = ""): String? {
    val key = usableNodeKey(nodeKey)
    if (key.isEmpty()) return null
    val rotation = rotationKey.trim()
    return if (rotation.isEmpty()) "tailscale lock sign $key" else "tailscale lock sign $key $rotation"
}

/**
 * Adds the keys reported by `tka/status` ([lockStatusJson]: `{"node_key":"…","public_key":"…"}`)
 * to a [TailnetState.LockedOut] read (#902): prefers `tka/status`'s `node_key` when usable (falling
 * back to `state.nodeKey`, with all-zero `nodekey:000…` keys treated as unknown) and reads
 * [TailnetState.LockedOut.rotationKey] from `public_key`. When [lockStatusJson] fails (null, blank,
 * or unreadable), keeps [previous]'s rotation key while the node key is unchanged so a single
 * failed poll does not drop back to the one-argument command, and drops it if the node key changed.
 */
internal fun applyTailnetLockStatus(
    state: TailnetState,
    lockStatusJson: String?,
    previous: TailnetState.LockedOut? = null,
): TailnetState {
    if (state !is TailnetState.LockedOut) return state
    val statusKey = usableNodeKey(state.nodeKey)
    val retained = previous?.takeIf { statusKey.isNotEmpty() && it.nodeKey == statusKey }?.rotationKey.orEmpty()
    if (lockStatusJson.isNullOrBlank()) return TailnetState.LockedOut(statusKey, retained)
    val obj = parseStatusObject(lockStatusJson) ?: return TailnetState.LockedOut(statusKey, retained)
    val nodeKey = usableNodeKey(obj.string("node_key")).ifEmpty { statusKey }
    val rotationKey = obj.string("public_key")?.trim().orEmpty()
    return TailnetState.LockedOut(nodeKey, rotationKey)
}

private fun lockedOutByTailnetLock(health: JsonArray?): Boolean = health?.any {
    it is JsonPrimitive && it.isString && TailnetLockedOutHealth in it.content
} == true

/** What the app's Tailscale node is doing. */
sealed interface TailnetState {
    data object Off : TailnetState
    data object Starting : TailnetState
    data object NeedsLogs : TailnetState
    /**
     * Tailnet Lock keeps this node off the tailnet until a trusted signing device signs its [nodeKey]
     * (`Self.PublicKey` or `tka/status`'s `node_key`, "" when not known yet) with optional
     * [rotationKey] (`tka/status`'s `public_key` in `tlpub:…` form, "" when unknown) (#889, #902).
     */
    data class LockedOut(val nodeKey: String, val rotationKey: String = "") : TailnetState
    /** The node needs its owner to log in at [url] (in a browser). */
    data class NeedsLogin(val url: String) : TailnetState {
        override fun toString() = "NeedsLogin" // A registration URL is a bearer secret, even in debug builds.
    }
    /** The node was logged in since it started and needs a login again (its key expired or was removed); it has no login page yet. */
    data object LoggedOut : TailnetState
    /** On the tailnet as [name] (MagicDNS name) with [ips]. */
    data class Running(val name: String, val ips: List<String>) : TailnetState
    data class Error(val message: String) : TailnetState
}

/** A Rex server found on the tailnet: its machine [name] and the [url] to reach it. */
data class DiscoveredServer(val name: String, val url: String)

/**
 * An online tailnet peer: its machine [name] and MagicDNS [dns] name (no trailing dot), and its [ips] on the tailnet
 * (`TailscaleIPs`), as a status lists them.
 */
data class TailnetPeer(val name: String, val dns: String, val ips: List<String> = emptyList(), val uniqueHostName: Boolean = true)

/** What the node is doing to reach the tailnet, from one status read (#788). */
enum class TailnetStep(val text: String) {
    /** Asking Tailscale's control server for the tailnet: the node has no network map and no login page yet. */
    Contacting("Contacting Tailscale…"),
    /** The node has its login page and waits for its owner to sign in. */
    WaitingForSignIn("Waiting for the sign-in…"),
    /** On the tailnet, looking for the relay it reaches the other devices through. */
    FindingRelay("Finding a relay…"),
    /** On the tailnet, with its relay. */
    Connected("Connected"),
}

/**
 * The relay a node reaches the other devices through: the region of its home relay, by its code as the node writes it
 * ("fra"). A direct connection has no row of its own: tailscale.com v1.104.1 never writes the node's own `CurAddr`
 * (magicsock's `UpdateStatus` gives it only its addresses and its home region), so the status cannot tell one (#788).
 */
sealed interface TailnetRelay {
    /** None yet: the node is not on the tailnet, or still finds one. */
    data object None : TailnetRelay
    /** Through Tailscale's relay of a region, by its code as the node writes it ("fra"). */
    data class Region(val region: String) : TailnetRelay
}

/** Whether UDP carries the node's packets, as far as its status says ([parseTailnetConnection]). */
enum class TailnetUdp { Works, DoesNotWork, Unknown }

/**
 * What one status read says of the node's connection, for Settings › Tailscale (#788): the [step] the node is on, the
 * [relay] in use, how many devices are [visible] (the peers that are online), whether [udp] works, and Tailscale's
 * health [warnings], sorted (the node collects them from a map, so its own order is not stable). [cantConnect] is why
 * it can't connect once it has waited ([ConnectWait]); null while it is connected or still has time.
 */
data class TailnetConnection(
    val step: TailnetStep,
    val relay: TailnetRelay,
    val visible: Int,
    val udp: TailnetUdp,
    val warnings: List<String>,
    val cantConnect: String? = null,
)

/**
 * JNI bridge to the process-wide node (native/src/sys/tailnet.zig) and to the ports an address without one is
 * tried on (native/src/net/Ports.zig). Calls block.
 */
object TailnetNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * Null when the node started, else why not ("AlreadyStarted" when one runs). The node sends its logs to Tailscale
     * while [sendLogs] is true, and so joins a tailnet that requires them (#787).
     */
    @JvmStatic external fun start(dir: String, hostname: String, controlUrl: String, logoutOnly: Boolean, sendLogs: Boolean): String?
    /** Returns once the node is closed. */
    @JvmStatic external fun stop()
    /** Null when logged out, else why not. */
    @JvmStatic external fun logout(): String?
    /** `{}` when stopped, else `{"statusError"?, "status": <tailscale status>}`. */
    @JvmStatic external fun statusJson(): String
    /** `{"node_key":"…","public_key":"…"}` from `tka/status`, or null when stopped or unreadable (#902). */
    @JvmStatic external fun lockStatusJson(): String?
    /** The body of a 200 answer to GET [url] through the node, else null. */
    @JvmStatic external fun get200(url: String, timeoutMs: Int): String?
    /**
     * The ports an address of [scheme] without a port is tried on, first to last; none for another scheme.
     * Null without memory.
     */
    @JvmStatic external fun candidatePorts(scheme: String): IntArray?
}

/**
 * The app's own tailnet node (libtailscale): one per process, shared by every core. While it is
 * Running, every core connects through it; otherwise through the system network. Its state (and
 * login) persists under the app's files directory. While Running it sweeps online peers for Rex
 * servers ([discovered]). [state] and [discovered] are main-thread Compose state.
 */
object Tailnet {
    var state by mutableStateOf<TailnetState>(TailnetState.Off)
        private set
    /**
     * [state] as it is, for a thread that is not the main one, which the Compose state is for: written with it
     * in [publish]. A dial tells the core the node's name from where it runs ([HostConnection.refreshClientLabel]).
     */
    @Volatile internal var nodeState: TailnetState = TailnetState.Off
        private set
    var discovered by mutableStateOf<List<DiscoveredServer>>(emptyList())
        private set
    /**
     * What the node's last status says of its connection while it is on, with "Can't connect" once the node has waited
     * [CONNECT_WAIT_MS] (#788, [TailnetConnection]); null while it is off. Main-thread Compose state, as [state].
     */
    var connection by mutableStateOf<TailnetConnection?>(null)
        private set
    /**
     * Hosts of disconnected remotes. Checked just before each probe, including in a sweep already under way.
     * The main thread writes; the sweeper reads.
     */
    @Volatile internal var quietMachines: Set<String> = emptySet()
        private set

    /** Main thread: the machines of the [remotes] the user disconnected are not probed until they are connected again. */
    fun quiet(remotes: List<Remote>) {
        quietMachines = remotes.mapNotNullTo(mutableSetOf()) { if (it.disconnected) remoteHost(it.url)?.let(::machineKey) else null }
    }

    /**
     * How many sweeps have ended since the node last started or stopped, whatever they found (a
     * sweep that failed counts). 0 means nothing is known yet about who is on the tailnet.
     */
    var sweepsFinished by mutableStateOf(0)
        private set
    /** A sweep is probing now. */
    var searching by mutableStateOf(false)
        private set
    /** Android withholds the network from the app (Doze, background): the node cannot reach the tailnet. */
    var paused by mutableStateOf(false)
        private set
    private var watching = false
    private var control: TailnetControlSettings? = null

    /** Reuse the store across controllers of the same Android application, never across preference files. */
    internal fun controlSettings(prefs: SharedPreferences): TailnetControlSettings {
        val existing = control
        if (existing?.prefs === prefs) return existing
        return TailnetControlSettings(prefs).also { control = it }
    }

    /** Follow whether Android blocks the app's network ([paused]). Once per process. */
    fun watchNetwork(context: Context) {
        if (watching) return
        watching = true
        // Off the main thread: the app's controller asks for it before the first frame, and it is a call to
        // system_server ([SystemCalls], #336).
        SystemCalls.submit {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@submit
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    main.post {
                        // Held back no more: to the node the network just returned (#788).
                        if (paused && !blocked) networkReturned()
                        paused = blocked
                    }
                }
                override fun onLost(network: Network) {
                    main.post { paused = false }
                }
            })
        }
    }

    private val main = Handler(Looper.getMainLooper())
    /** Every native call runs here, one at a time: start, stop and restart never overlap. */
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "tailnet") }
    /** Discovery GETs run here, so a slow peer does not hold status reads. */
    private val sweeper = Executors.newSingleThreadExecutor { Thread(it, "tailnet-sweep") }
    /** Bumped by start and stop: status reads of an older run stop and are not published. */
    private val generation = AtomicInteger()
    /**
     * The control server the node of the current [generation] runs with ("" is Tailscale's own).
     * Worker thread only: [startStoppedNode] sets it and [sweep] reads it, since what a sweep
     * asks for a peer depends on it ([rexOn]).
     */
    private var nodeControlUrl = ""
    private val stateListeners = mutableListOf<(was: TailnetState, now: TailnetState) -> Unit>()
    @Volatile private var lastSweepMs = 0L
    /**
     * When the node last arrived at Running, 0 while it is not. The main thread writes it in [publish]; the worker
     * reads it to know whether the node is young ([sweepGapMs]), where a 0 under a status that says Running is
     * read as an arrival on that read (#743): the publish that records it may not have run yet.
     */
    @Volatile private var runningSinceMs = 0L
    /** Whether the last sweep found a Rex server; written with [discovered], reset by [forgetDiscovery], read by the worker. */
    @Volatile private var serverFound = false
    /** A sweep is probing; set by the thread that starts one (compareAndSet), cleared when it ends. */
    private val sweeping = AtomicBoolean(false)

    /**
     * The clock [connectWait] measures the node's 15 seconds with: the wall clock, as the node's sweeps read it.
     * A test moves it (TailnetConnectionTest).
     */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis
    /** Main thread only. */
    private val connectWait = ConnectWait { clock() }
    /** What the last status said of the connection, before "Can't connect" is added; null while the node is off. Main thread. */
    private var lastConnection: TailnetConnection? = null
    private val connectTick = Runnable { updateCantConnect() }

    /** [f] runs (main thread) each time the node's state changes. */
    fun addStateListener(f: (was: TailnetState, now: TailnetState) -> Unit) { stateListeners += f }
    fun removeStateListener(f: (was: TailnetState, now: TailnetState) -> Unit) { stateListeners -= f }

    /** Main thread: the node's state is [next] from now on. */
    private fun publish(next: TailnetState) {
        val was = state
        if (next == was) return
        // A first login that comes back locked out still signed in to the tailnet (#889): keep Log out and the
        // control-server lock rule working while persisting neither the lockout fact nor the node key.
        if (next is TailnetState.Running || next is TailnetState.LockedOut) control?.signedIn()
        // A node that just came to run sweeps often for half a minute, until a server is found (#743).
        if (next is TailnetState.Running) {
            if (was !is TailnetState.Running) runningSinceMs = System.currentTimeMillis()
        } else runningSinceMs = 0L
        state = next
        nodeState = next
        Log.i(TAG, "state: ${tailnetLogText(next)}")
        // Off means the node is closed: nothing waits to connect, and its last connection is not its any more (#788).
        if (next == TailnetState.Off) { connectWait.stop(); showConnection(null) }
        stateListeners.toList().forEach { it(was, next) }
    }

    /**
     * Main thread: the node's last status said [raw] of its connection; null when the node is off or gave no status.
     * The 15 seconds follow the step ([ConnectWait.follow]), and "Can't connect" is added or asked for.
     */
    private fun showConnection(raw: TailnetConnection?) {
        lastConnection = raw
        connectWait.follow(raw?.step)
        updateCantConnect()
    }

    /**
     * Main thread: [connection] with "Can't connect" once the node has waited long enough. The poll publishes only
     * a status that changed, so when the last one alone does not show it yet, the time is asked for at the deadline.
     */
    private fun updateCantConnect() {
        main.removeCallbacks(connectTick)
        val raw = lastConnection
        val shown = raw?.copy(cantConnect = connectWait.cantConnect(raw, state))
        if (shown != connection) connection = shown
        val left = connectWait.leftMs()
        if (left > 0) main.postDelayed(connectTick, left)
    }

    /** Main thread: the phone's network is back, so a node that is not connected counts its 15 seconds from now (#788). */
    fun networkReturned() {
        connectWait.networkReturned()
        updateCantConnect()
    }

    /** Main thread: the node starts over: its 15 seconds count from now, and what the node before it showed is gone (#788). */
    private fun nodeRestarts() {
        connectWait.start()
        showConnection(null)
    }

    /** Main thread: no sweep of a node that started, stopped or left Running says anything about the tailnet now. */
    private fun forgetDiscovery() {
        discovered = emptyList()
        serverFound = false
        sweepsFinished = 0
        searching = false
    }

    /**
     * Start the node as [hostname] with its state in [dir], sending its logs to Tailscale or not ([sendLogs], the
     * "Send logs to Tailscale" switch, #787); a running node is restarted.
     */
    fun start(dir: File, hostname: String, controlUrl: String, sendLogs: Boolean = false) {
        val gen = generation.incrementAndGet()
        publish(TailnetState.Starting)
        nodeRestarts()
        forgetDiscovery()
        worker.execute {
            TailnetNative.stop()
            startStoppedNode(dir, hostname, controlUrl, sendLogs, gen)
        }
    }

    /** Close the node; connections go back to the system network. The login stays. */
    fun stop() {
        generation.incrementAndGet()
        publish(TailnetState.Off)
        forgetDiscovery()
        worker.execute { TailnetNative.stop() }
    }

    private data class LogoutAttempt(val login: Any, val generation: Int)
    private var loggingOut: LogoutAttempt? = null
    private var queuedLogout: (() -> Unit)? = null

    /** Main thread, after applying the previous result. Replay only a still-owned confirmation. */
    private fun finishLogout() {
        loggingOut = null
        val next = queuedLogout
        queuedLogout = null
        next?.invoke()
    }

    /**
     * A temporary node never changes the switch preference or publishes Running. The node, temporary or not, sends
     * its logs to Tailscale as the person chose ([sendLogs]).
     */
    fun logout(dir: File, hostname: String, controlUrl: String, enabled: Boolean, sendLogs: Boolean) {
        val settings = checkNotNull(control)
        val login = settings.login ?: return
        if (settings.origin != controlUrl) return
        val currentGen = generation.get()
        loggingOut?.let { active ->
            if (active.generation != currentGen || active.login !== login) {
                queuedLogout = {
                    if (generation.get() == currentGen && control === settings && settings.login === login)
                        logout(dir, hostname, controlUrl, enabled, sendLogs)
                }
            }
            return
        }
        val gen = generation.incrementAndGet()
        loggingOut = LogoutAttempt(login, gen)
        if (enabled) { publish(TailnetState.Starting); nodeRestarts() }
        forgetDiscovery()
        worker.execute {
            if (gen != generation.get()) {
                main.post { finishLogout() }
                return@execute
            }
            val status = if (enabled) TailnetNative.statusJson() else "{}"
            val temporary = status == "{}"
            var closed = false
            val failed = try {
                val startError = if (temporary) startForLogout(dir, hostname, controlUrl, sendLogs) else null
                when {
                    startError != null -> startError
                    !logoutReady(gen, if (temporary) TailnetNative.statusJson() else status) -> LogoutFailure.Control
                    gen != generation.get() -> LogoutFailure.Changed
                    else -> {
                        saveLogoutCheckpoint(dir)
                        val error = try { TailnetNative.logout() } finally {
                            TailnetNative.stop()
                            closed = true
                        }
                        if (error == null) {
                            Files.delete(logoutCheckpoint(dir).toPath())
                            null
                        } else {
                            restoreLogoutCheckpoint(dir)
                            LogoutFailure.Control
                        }
                    }
                }
            } catch (_: IOException) {
                LogoutFailure.Storage
            } finally {
                if (temporary && !closed) TailnetNative.stop()
            }
            main.post {
                // Switch changes do not undo server success, but an old answer never owns a new login.
                if (failed == null) settings.signedOut(login, controlUrl)
                if (gen == generation.get()) {
                    if (failed != null) publish(logoutFailedState(failed))
                    else if (!enabled) publish(TailnetState.Off)
                }
                finishLogout()
            }
            if (enabled && gen == generation.get()) {
                if (failed == null) {
                    // Closed above: the enabled node needs a new login page.
                    startStoppedNode(dir, hostname, controlUrl, sendLogs, gen)
                } else worker.schedule({
                    if (gen != generation.get()) return@schedule
                    if (closed || temporary && failed == LogoutFailure.Control) startStoppedNode(dir, hostname, controlUrl, sendLogs, gen)
                    else if (!temporary) readStatus(gen, controlUrl, false)
                }, STARTING_POLL_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    // Unlike a login to a new origin, logout must never clear or replace another identity's files.
    private fun startForLogout(dir: File, hostname: String, origin: String, sendLogs: Boolean): LogoutFailure? = try {
        val marker = File(dir, "control-origin")
        val savedOrigin = if (marker.exists()) marker.readText() else ""
        if (controlOrigin(origin) != origin || savedOrigin != origin) LogoutFailure.Origin
        else {
            startPreparedNode(dir, hostname, origin, logoutOnly = true, sendLogs)?.let { LogoutFailure.Control }
        }
    } catch (_: IOException) {
        LogoutFailure.Storage
    }

    private fun logoutReady(gen: Int, firstStatus: String): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var text = firstStatus
        while (gen == generation.get()) {
            val status = (parseStatusObject(text)?.get("status") as? JsonObject) ?: return false
            when (status.string("BackendState")) {
                "Running", "NeedsMachineAuth" -> return true // Both have received an uncached map.
                // This policy stop is imposed by a received network map, unlike a plain stop.
                "Stopped" -> return loggingRequired(status["Health"] as? JsonArray)
                "Starting", "NoState" -> Unit
                "NeedsLogin" -> if (!status.string("AuthURL").isNullOrEmpty()) return false
                else -> return false
            }
            if (System.nanoTime() >= deadline) return false
            Thread.sleep(250)
            text = TailnetNative.statusJson()
        }
        return false
    }

    /** Worker only, after validating the origin. Both start modes use the same native setup, and the same logs switch. */
    private fun startPreparedNode(dir: File, hostname: String, origin: String, logoutOnly: Boolean, sendLogs: Boolean): String? {
        prepareTailnetDir(dir, origin)
        restoreLogoutCheckpoint(dir)
        return TailnetNative.start(dir.path, hostname, origin, logoutOnly, sendLogs)
    }

    /** On the serial worker with the old node closed. Invalid saved settings fail closed. */
    private fun startStoppedNode(dir: File, hostname: String, controlUrl: String, sendLogs: Boolean, gen: Int) {
        if (gen != generation.get()) return
        val origin = controlOrigin(controlUrl)
        val failed = if (origin == null) ControlUrlError else try {
            startPreparedNode(dir, hostname, origin, logoutOnly = false, sendLogs)?.let { "Velo couldn't start the node." }
        } catch (_: IOException) {
            "Velo couldn't prepare the node's state directory."
        }
        if (failed != null) main.post { if (generation.get() == gen) publish(TailnetState.Error(failed)) }
        else {
            nodeControlUrl = origin!!
            readStatus(gen, origin, loggedInBefore = false)
        }
    }

    /** Sweep the tailnet for Rex servers now (the sidebar opened), unless one ran in the last few seconds. */
    fun sweepSoon() {
        if (!sweepDue(state is TailnetState.Running, paused, lastSweepMs, System.currentTimeMillis(), MIN_SWEEP_GAP_MS)) return
        val gen = generation.get()
        worker.execute { sweep(gen, TailnetNative.statusJson()) }
    }

    /**
     * On the worker: read the status, publish it with what it says of the connection (#788), read it again soon.
     * [loggedInBefore] is what the reads since this start have seen ([loggedInSince]); each start, stop and logout
     * begins a new chain of reads (a new [generation]) with it false.
     */
    private fun readStatus(gen: Int, controlUrl: String, loggedInBefore: Boolean, lastLocked: TailnetState.LockedOut? = null) {
        if (generation.get() != gen) return
        val text = TailnetNative.statusJson()
        val read = readTailnetStatus(text, loggedInBefore, controlUrl)
        val raw = read.state
        val next = if (raw is TailnetState.LockedOut) applyTailnetLockStatus(raw, TailnetNative.lockStatusJson(), lastLocked) else raw
        val nextLocked = next as? TailnetState.LockedOut
        val suffix = parseMagicDnsSuffix(text)
        val loggedIn = loggedInSince(loggedInBefore, next)
        // The gap is decided before the publish below can run, so it does not depend on whether the main thread
        // has got there yet: a node that reports Running on the first read of a restart is young on that read,
        // where reading `runningSinceMs` after the post could find 0 and hold the first sweep a poll (#743).
        val now = System.currentTimeMillis()
        val youngSince = if (runningSinceMs > 0L) runningSinceMs else if (next is TailnetState.Running) now else 0L
        main.post {
            if (generation.get() != gen) return@post
            control?.sawTailnet(suffix, next is TailnetState.Running)
            publish(next)
            showConnection(read.connection)
            if (next !is TailnetState.Running) forgetDiscovery()
        }
        // `paused` and `serverFound` are main-thread state; a stale read costs a sweep held a poll longer or
        // begun a poll early, and nothing else.
        val gap = sweepGapMs(now, youngSince, serverFound)
        if (sweepDue(next is TailnetState.Running, paused, lastSweepMs, now, gap)) sweep(gen, text)
        // While Running, often enough that the native dialer's Running evidence (5 s) stays fresh.
        val delay = if (next is TailnetState.Running) RUNNING_POLL_MS else STARTING_POLL_MS
        worker.schedule({ readStatus(gen, controlUrl, loggedIn, nextLocked) }, delay, TimeUnit.MILLISECONDS)
    }

    /**
     * Probe the online peers of [statusText] for Rex servers ([rexOn]), off the worker.
     * Every probe is a GET through the node ([TailnetNative.get200]).
     */
    private fun sweep(gen: Int, statusText: String) {
        if (!sweeping.compareAndSet(false, true)) return
        lastSweepMs = System.currentTimeMillis()
        main.post { if (generation.get() == gen) searching = true }
        val peers = parsePeers(statusText)
        val controlUrl = nodeControlUrl
        sweeper.execute {
            try {
                // 443 first; 7297 only when 443 did not answer with Rex's protocol reference.
                val ports = TailnetNative.candidatePorts("https")?.toList().orEmpty()
                val found = peers.mapNotNull { peer ->
                    // Asked of each peer as it is probed, not when the sweep was planned: a remote disconnected meanwhile (#630).
                    if (!probed(peer, quietMachines)) return@mapNotNull null
                    rexOn(peer, ports, PROBE_TIMEOUT_MS, controlUrl) { url, timeout -> TailnetNative.get200(url, timeout) }
                }
                Log.i(TAG, "sweep: ${peers.size} online peers, Rex on ${found.map { it.name }}")
                // One sweep at a time, and a sweep of an older node (generation) never publishes. Nor does one
                // whose node has left Running while it probed: its answer says nothing about the tailnet now,
                // where a stale `serverFound` would hold the young node's frequent sweeps back (#743).
                main.post {
                    if (generation.get() == gen && state is TailnetState.Running) {
                        discovered = found
                        serverFound = found.isNotEmpty()
                    }
                }
            } finally {
                sweeping.set(false)
                // Also after a failed sweep: it ended, and "looking" must not last for ever. A sweep
                // that ends after the node left Running says nothing about the tailnet any more.
                main.post {
                    if (generation.get() == gen) {
                        searching = false
                        if (state is TailnetState.Running) sweepsFinished++
                    }
                }
            }
        }
    }

    private const val TAG = "velo.tailnet"
    private const val STARTING_POLL_MS = 2_000L
    private const val RUNNING_POLL_MS = 3_000L
    private const val MIN_SWEEP_GAP_MS = 5_000L
    private const val PROBE_TIMEOUT_MS = 4_000
}

private val statusJson = Json { ignoreUnknownKeys = true }

private fun parseStatusObject(text: String) = runCatching { statusJson.parseToJsonElement(text) as? JsonObject }.getOrNull()

private fun nodeStore(dir: File) = File(dir, "tailscaled.state")
private fun logoutCheckpoint(dir: File) = File(dir, "tailscaled.state.before-logout")
private fun pendingCheckpoint(dir: File) = File(dir, "tailscaled.state.before-logout.tmp").toPath()

/** Open one complete FileStore revision (tsnet replaces it by rename). Do not rely on hard
 * links being permitted for an Android app. Only publish a fully written private snapshot. */
private fun saveLogoutCheckpoint(dir: File) {
    val checkpoint = logoutCheckpoint(dir).toPath()
    if (!Files.notExists(checkpoint)) throw IOException("Unrecovered logout checkpoint")
    val tmp = pendingCheckpoint(dir)
    Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    try {
        nodeStore(dir).inputStream().use { input ->
            tmp.toFile().outputStream().use { output ->
                if (input.copyTo(output) == 0L) throw IOException("Empty node store")
                output.fd.sync()
            }
        }
        Files.move(tmp, checkpoint, ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(tmp)
    }
}

/** Only with the node closed and the origin checked. Also recovers an interrupted local call. */
private fun restoreLogoutCheckpoint(dir: File) {
    Files.deleteIfExists(pendingCheckpoint(dir)) // An interrupted copy is never a checkpoint.
    val checkpoint = logoutCheckpoint(dir).toPath()
    if (Files.notExists(checkpoint)) return
    Files.move(checkpoint, nodeStore(dir).toPath(), ATOMIC_MOVE)
    // A legacy hard-link checkpoint may still name the same inode after rename.
    Files.deleteIfExists(checkpoint)
}

/** One status read: the node's [state], and what the same status says of its [connection] (null without a status). */
internal data class TailnetRead(val state: TailnetState, val connection: TailnetConnection?)

/**
 * [TailnetState] from [TailnetNative.statusJson]'s text. [loggedInBefore]: since the node started,
 * it has been Running or has needed a login at an address ([loggedInSince]). A node that needs a
 * login without an address is still starting at first, and logged out after that: its key expired
 * while the app ran, and a new login page comes only when the node starts again.
 */
fun parseTailnetStatus(text: String, loggedInBefore: Boolean = false, controlUrl: String = ""): TailnetState =
    readTailnetStatus(text, loggedInBefore, controlUrl).state

/** [parseTailnetStatus] and [parseTailnetConnection] of one status text, parsed once. */
internal fun readTailnetStatus(text: String, loggedInBefore: Boolean = false, controlUrl: String = ""): TailnetRead {
    val root = parseStatusObject(text) ?: return TailnetRead(TailnetState.Error("unreadable node status"), null)
    if (root.isEmpty()) return TailnetRead(TailnetState.Off, null)
    val status = root["status"] as? JsonObject ?: return TailnetRead(TailnetState.Error("Velo couldn't read the node status."), null)
    return TailnetRead(tailnetStateOf(status, loggedInBefore, controlUrl), parseTailnetConnection(status))
}

private fun tailnetStateOf(status: JsonObject, loggedInBefore: Boolean, controlUrl: String): TailnetState {
    val backend = status.string("BackendState") ?: ""
    val health = status["Health"] as? JsonArray
    // A tailnet that requires logging stops the node before it stays on the netmap poll (#787, #889):
    // NeedsLogs must take precedence over LockedOut while Stopped so Turn on stays reachable.
    if (backend == "Stopped" && loggingRequired(health)) return TailnetState.NeedsLogs
    if (lockedOutByTailnetLock(health)) {
        val key = usableNodeKey((status["Self"] as? JsonObject)?.string("PublicKey"))
        return TailnetState.LockedOut(key)
    }
    val authUrl = status.string("AuthURL") ?: ""
    return when (backend) {
        "Running" -> {
            val self = status["Self"] as? JsonObject
            val name = self?.string("DNSName")?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: self?.string("HostName") ?: ""
            val ips = (status["TailscaleIPs"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            TailnetState.Running(name, ips)
        }
        "NeedsLogin" -> when {
            authUrl.isNotEmpty() && !trustedLoginPage(authUrl, controlUrl) -> TailnetState.Error("The control server returned an untrusted login address.")
            authUrl.isNotEmpty() -> TailnetState.NeedsLogin(authUrl)
            loggedInBefore -> TailnetState.LoggedOut
            else -> TailnetState.Starting
        }
        "NeedsMachineAuth" -> TailnetState.Error("waiting for the tailnet admin to approve this device")
        "Stopped" -> TailnetState.Error("the node is stopped")
        else -> TailnetState.Starting
    }
}

/** Native errors can contain URLs too; log the transition, not the server's error text. */
internal fun tailnetLogText(state: TailnetState): String = if (state is TailnetState.Error) "Error" else state.toString()

/** [loggedInBefore] after a read that found [now]: Running, or a login at an address, shows the node was logged in. */
fun loggedInSince(loggedInBefore: Boolean, now: TailnetState): Boolean =
    loggedInBefore || now is TailnetState.Running || now is TailnetState.NeedsLogin

/**
 * The step a node is on, from its status (#788): `BackendState`, `AuthURL`, and the node's own `Online` and `Relay`.
 * A node that runs is in contact with Tailscale's control server while it has its map poll open (`Self.Online`); out
 * of contact, whatever relay it had, it is contacting Tailscale again. In contact, it finds its [region]'s relay
 * until the node has one it reaches ([relayUnreachable] tells [parseTailnetConnection] when its health says it could
 * not), and is connected from then on: a home region alone is not a relay in use, as tailscale picks one before it
 * connects. A node that was given a login page waits for the sign-in. Everything else is contacting Tailscale.
 */
fun tailnetStep(backend: String, authUrl: String, online: Boolean?, region: String?): TailnetStep = when {
    backend == "Running" -> when {
        online != true -> TailnetStep.Contacting
        region.isNullOrEmpty() -> TailnetStep.FindingRelay
        else -> TailnetStep.Connected
    }
    backend == "NeedsLogin" && authUrl.isNotEmpty() -> TailnetStep.WaitingForSignIn
    else -> TailnetStep.Contacting
}

/**
 * The starts of the health warnings tailscale.com v1.104.1 writes when it has no relay it can reach: no home relay
 * (health/warnings.go, `noDERPHomeWarnable`), one it could not connect to (`noDERPConnectionWarnable`), one it has
 * not heard from for too long (`derpTimeoutWarnable`).
 */
private val RelayWarnings = listOf("Tailscale could not connect to ", "Tailscale hasn't heard from the")

/** Whether one of the node's [warnings] says its relay cannot be reached ([parseTailnetConnection]). */
internal fun relayUnreachable(warnings: List<String>): Boolean = warnings.any { w -> RelayWarnings.any { w.startsWith(it) } }

/** What tailscale.com v1.104.1 writes when it could not bind its UDP socket (health/warnings.go, `noUDP4BindWarnable`). */
internal const val NoUdpWarning = "Tailscale couldn't listen for incoming UDP connections."

/**
 * [TailnetConnection] from the `status` object of [TailnetNative.statusJson]'s text (#788). The relay in use is the
 * node's own region ([TailnetRelay.Region]): v1.104.1 writes no `Self.CurAddr` (magicsock's `UpdateStatus` gives the
 * node only its addresses and that region), and the region is the node's home, picked before it connects, so a node
 * whose health says it could not reach its relay ([relayUnreachable]) is still finding one. The status holds no
 * netcheck report (ipnstate.Status leaves the network info out), so whether UDP works is read from what only UDP gives
 * the node ([tailnetUdp]).
 */
fun parseTailnetConnection(status: JsonObject): TailnetConnection {
    val self = status["Self"] as? JsonObject
    val peers = (status["Peer"] as? JsonObject)?.values?.mapNotNull { it as? JsonObject }.orEmpty()
    // Tailscale collects the warnings from a Go map, so their order changes from one read to the next; sorted, the
    // reason says the same thing on every read, and a reader hears the same order (#788, the first round's review).
    val warnings = strings(status["Health"]).filter { it.isNotBlank() }.sorted()
    val region = self?.string("Relay")?.takeIf(String::isNotEmpty)
    val step = when (val fromState = tailnetStep(status.string("BackendState") ?: "", status.string("AuthURL") ?: "", bool(self?.get("Online")), region)) {
        TailnetStep.Connected -> if (relayUnreachable(warnings)) TailnetStep.FindingRelay else fromState
        else -> fromState
    }
    return TailnetConnection(
        step = step,
        relay = region?.let(TailnetRelay::Region) ?: TailnetRelay.None,
        // Every peer that is online, shared-to nodes too: what the status shows of the tailnet.
        visible = peers.count { bool(it["Online"]) == true },
        udp = tailnetUdp(
            reachedTailscale = step == TailnetStep.Connected || step == TailnetStep.FindingRelay,
            ownAddresses = strings(self?.get("Addrs")),
            overUdp = peers.any { p -> !p.string("CurAddr").isNullOrEmpty() || !p.string("PeerRelay").isNullOrEmpty() },
            warnings = warnings,
        ),
        warnings = warnings,
    )
}

/**
 * Whether UDP works, from what only UDP gives the node (#788): tailscale.com puts the addresses a STUN server or a
 * port mapping gave it among its own before the local ones (`determineEndpoints`, in wgengine/magicsock), and a local
 * address is private ([isPublicAddress]); a peer the node reaches at a direct address or a peer relay shows the same
 * ([overUdp]). A node that reached Tailscale ([reachedTailscale]) and lists its [ownAddresses] without any of that has
 * had no answer over UDP, as one that says it could not listen for UDP ([NoUdpWarning]). Before that, nothing was
 * looked for.
 */
internal fun tailnetUdp(reachedTailscale: Boolean, ownAddresses: List<String>, overUdp: Boolean, warnings: List<String>): TailnetUdp = when {
    ownAddresses.any(::isPublicAddress) || overUdp -> TailnetUdp.Works
    NoUdpWarning in warnings || reachedTailscale && ownAddresses.isNotEmpty() -> TailnetUdp.DoesNotWork
    else -> TailnetUdp.Unknown
}

/**
 * Whether [endpoint], an address of the node as its status writes it ("192.0.2.10:41641", "[2001:db8::9]:41641"), is
 * a public IPv4 one ([tailnetUdp]): not private, shared with a carrier's other customers, local, or an address the
 * phone holds without any STUN answer. An IPv6 address never counts, public or not: Velo gives the node the phone's
 * own IPv6 address as one of its interfaces (`outboundInterfaces` in native/tailscale/android.go), and the status puts
 * it among the node's addresses whatever STUN answers, so a global one says nothing of UDP (#788, the first round's
 * review). An IPv4 one of the phone's own is the same: the CLAT address of IPv6-only cellular (192.0.0.0/24, RFC
 * 7335) and a VPN app's benchmarking range (198.18.0.0/15) are local too (#788, the second round's review).
 */
internal fun isPublicAddress(endpoint: String): Boolean {
    val inBrackets = endpoint.substringAfter("[", "").substringBefore("]")
    val host = (if (inBrackets.isNotEmpty()) inBrackets else if (endpoint.count { it == ':' } > 1) endpoint else endpoint.substringBeforeLast(':'))
        .substringBefore('%')
    val v4 = if (host.startsWith("::ffff:", ignoreCase = true)) host.substringAfter("::ffff:") else if (':' !in host) host else null
    return v4 != null && isPublicV4(v4)
}

private fun isPublicV4(text: String): Boolean {
    val n = text.split('.')
    if (n.size != 4 || n.any { it.toIntOrNull()?.let { v -> v in 0..255 } != true }) return false
    val a = n[0].toInt()
    val b = n[1].toInt()
    val c = n[2].toInt()
    return !(a == 10 || a == 0 || a == 127 || a >= 224 || a == 172 && b in 16..31 || a == 192 && (b == 168 || b == 0 && c == 0) ||
        a == 169 && b == 254 || a == 100 && b in 64..127 || a == 198 && b in 18..19)
}

/** The strings of a status's [value], as a list gives them; nothing else counts. */
private fun strings(value: JsonElement?): List<String> =
    (value as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { it.isString }?.content }.orEmpty()

private fun bool(value: JsonElement?): Boolean? = (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/** How long a node that is on has to connect before it says it can't (#788). */
const val CONNECT_WAIT_MS = 15_000L

/**
 * The 15 seconds a node that is on gets before it says it can't connect (#788). They count from the node's last start
 * ([start]), from the network's return ([networkReturned]), and again from the moment a connected node is no longer
 * ([follow]). [clock] gives the time in ms, so a test moves it.
 */
internal class ConnectWait(private val clock: () -> Long) {
    /** When the node began to wait; 0 while it is off or connected. */
    var sinceMs = 0L
        private set

    /** The node started: it waits from now, also after it was connected. */
    fun start() { sinceMs = clock() }

    /** The node is off, or connected: nothing waits. */
    fun stop() { sinceMs = 0L }

    /** The network returned: a node that waits counts from now. */
    fun networkReturned() { if (sinceMs != 0L) sinceMs = clock() }

    /**
     * The node is on [step]: a connected one stops waiting, and one that stopped being connected begins again. A node
     * that waits keeps its place when its step changes, as one that gave no status (null) does.
     */
    fun follow(step: TailnetStep?) {
        if (step == TailnetStep.Connected) stop() else if (sinceMs == 0L && step != null) start()
    }

    /** How long until the node says it can't connect: 0 once it should, and below 0 while nothing waits. */
    fun leftMs(): Long = if (sinceMs == 0L) -1L else maxOf(0L, sinceMs + CONNECT_WAIT_MS - clock())

    /**
     * Why the node in [connection], in [state], can't connect ([cantConnectReason]) once its time is up; null while
     * it is connected or off, and while it still has time.
     */
    fun cantConnect(connection: TailnetConnection, state: TailnetState): String? =
        if (connection.step == TailnetStep.Connected || leftMs() != 0L) null else cantConnectReason(connection, state)
}

/**
 * Why a node that waits can't connect (#788): in a tailnet that needs logs, Velo's own sentence (Tailscale's warning
 * there names a command line, and a phone has none); else Tailscale's first health warning; else what the state says:
 * an error's message, why the tailnet needs logs, or the step the node is on.
 */
fun cantConnectReason(connection: TailnetConnection, state: TailnetState): String = when {
    state == TailnetState.NeedsLogs -> NeedsLogsReason
    state is TailnetState.LockedOut -> TailnetLockedOutReason
    connection.warnings.isNotEmpty() -> connection.warnings.first()
    state is TailnetState.Error -> state.message
    else -> connection.step.text.trimEnd('…')
}

/**
 * The MagicDNS suffix of the tailnet that a status ([TailnetNative.statusJson] or `tailscale status --json`)
 * names, without its dots; "" when it names none. A self-hosted control server names its own (#794).
 */
fun parseMagicDnsSuffix(text: String): String {
    val root = parseStatusObject(text) ?: return ""
    val status = root["status"] as? JsonObject ?: root
    val current = (status["CurrentTailnet"] as? JsonObject)?.string("MagicDNSSuffix")
    return (status.string("MagicDNSSuffix") ?: current ?: "").trim('.').lowercase()
}

/**
 * Whether a tailnet reaches [host]: a name under `ts.net` or under the tailnet whose MagicDNS [suffix] the node
 * last reported, or, on a phone that has been on a tailnet ([everJoined]), an address of 100.64.0.0/10, the
 * space a tailnet numbers its nodes in. Another VPN such as NetBird or ZeroTier hands out its own names and
 * addresses, which joining a tailnet does not reach (#794).
 */
fun tailnetReaches(host: String?, suffix: String, everJoined: Boolean): Boolean {
    val name = host?.trimEnd('.')?.lowercase() ?: return false
    if (name.isEmpty()) return false
    if (name.endsWith(".ts.net")) return true
    val tailnet = suffix.trim('.').lowercase()
    if (tailnet.isNotEmpty() && name.endsWith(".$tailnet")) return true
    return everJoined && sharedAddress(name)
}

/** Whether [host] is an address of 100.64.0.0/10 (RFC 6598), from 100.64.0.0 to 100.127.255.255. */
private fun sharedAddress(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val numbers = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
        part.toInt()
    }
    return numbers[0] == 100 && numbers[1] in 64..127
}

/** The online peers with a MagicDNS name in a status ([TailnetNative.statusJson] or `tailscale status --json`). */
fun parsePeers(text: String): List<TailnetPeer> {
    val root = runCatching { statusJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return emptyList()
    val status = root["status"] as? JsonObject ?: root
    val peers = status["Peer"] as? JsonObject ?: return emptyList()
    // HostName is a fallback, not the (uniquified) MagicDNS name. Count all peers,
    // including offline ones, so going offline cannot transfer their alias to another peer.
    val names = mutableSetOf<String>()
    val ambiguous = mutableSetOf<String>()
    for (value in peers.values) {
        val peer = value as? JsonObject ?: continue
        val host = peer.string("HostName")?.let(::machineKey)
        val dns = peer.string("DNSName")?.let(::machineKey)
        val short = dns?.substringBefore('.')
        fun record(key: String?) { if (!key.isNullOrEmpty() && !names.add(key)) ambiguous += key }
        record(dns)
        if (short != dns) record(short)
        if (host != dns && host != short) record(host)
    }
    return peers.values.mapNotNull { p ->
        val peer = p as? JsonObject ?: return@mapNotNull null
        if ((peer["Online"] as? JsonPrimitive)?.booleanOrNull != true) return@mapNotNull null
        val dns = peer.string("DNSName")?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val ips = (peer["TailscaleIPs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val name = peer.string("HostName")?.takeIf { it.isNotEmpty() } ?: dns.substringBefore('.')
        TailnetPeer(name, dns, ips, uniqueHostName = machineKey(name) !in ambiguous)
    }.sortedBy { it.name.lowercase() }
}

/** A Rex server answers `GET /llms.txt` with its protocol reference, which names Rex. */
fun isRexLlmsTxt(body: String): Boolean = body.contains("Rex")

/** A logout failure stays visible even after its temporary node has closed. */
internal enum class LogoutFailure(val caption: String) {
    Control("Velo couldn't reach the control server. Check your connection and try again."),
    Storage("Velo couldn't access the saved sign-in."),
    Origin("The saved node belongs to a different control server."),
    Changed("The node changed."),
}

internal fun logoutFailedState(reason: LogoutFailure) = TailnetState.Error("Logout failed. ${reason.caption}")

/**
 * 7297: the port Tailscale Serve publishes a Rex server on by default, the second one an address without a port is
 * tried on (`TailnetNative.candidatePorts`), and the port of Rex's tailnet listener
 * (`rex server run --extra-listen tailnet://:7297`), which serves plain HTTP.
 */
private const val REX_TAILNET_PORT = 7297

/**
 * Whether the node's control server is one its owner runs (Headscale), not Tailscale's own: the
 * selected control origin is not empty ([controlOrigin] leaves tsnet's default for an empty one).
 * The sweep ([rexOn]) and the start screen's hint (`tailnetServerHint`) read the same signal.
 */
fun isSelfHostedControl(controlUrl: String): Boolean = controlUrl.isNotEmpty()

/**
 * The Rex server on [peer], if one of its addresses answers within [budgetMs], all of them together: each is
 * asked in turn for `/llms.txt` ([get200]: the body of a 200 answer, else null, after waiting at most the time it
 * is given), and the first that answers with Rex's protocol reference is the server. Over HTTPS first, on the
 * core's [ports] (`TailnetNative.candidatePorts`): the first port is the one the address has without naming any; a
 * later one is named in the server's url, as an address that names a port is used as it is. Last, and only on a
 * self-hosted control server ([isSelfHostedControl] of [controlUrl]), `http://<name>` on port [REX_TAILNET_PORT]:
 * that server issues no HTTPS certificates, so a peer there cannot serve `https://<name>`, and Rex's tailnet
 * listener serves plain HTTP instead. An address that says nothing is waited for at most half the budget while
 * another follows, as the core waits for an address (`native/src/net/Reach.zig`); the last one gets what is left.
 * A peer that answers nothing on every address takes one budget, as on one before. [elapsed] is the clock, in ms.
 */
internal fun rexOn(
    peer: TailnetPeer,
    ports: List<Int>,
    budgetMs: Int,
    controlUrl: String = "",
    elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
    get200: (url: String, timeoutMs: Int) -> String?,
): DiscoveredServer? {
    val addresses = ports.mapIndexed { index, port -> if (index == 0) "https://${peer.dns}" else "https://${peer.dns}:$port" } +
        (if (isSelfHostedControl(controlUrl)) listOf("http://${peer.dns}:$REX_TAILNET_PORT") else emptyList())
    val start = elapsed()
    for ((index, url) in addresses.withIndex()) {
        val left = budgetMs - (elapsed() - start)
        if (left <= 0) break
        val wait = if (index + 1 < addresses.size) minOf(left, budgetMs / 2L) else left
        val body = get200("$url/llms.txt", wait.toInt()) ?: continue
        if (isRexLlmsTxt(body)) return DiscoveredServer(peer.name, url)
    }
    return null
}

/**
 * Whether to sweep now: only on a Running node whose network Android does not withhold
 * ([paused]), and at least [gapMs] after the last sweep began.
 */
fun sweepDue(running: Boolean, paused: Boolean, lastSweepMs: Long, nowMs: Long, gapMs: Long): Boolean =
    running && !paused && nowMs - lastSweepMs >= gapMs

private const val SWEEP_GAP_MS = 60_000L
private const val YOUNG_NODE_MS = 30_000L
private const val YOUNG_GAP_MS = 5_000L

/**
 * The gap [sweepDue] is given: [SWEEP_GAP_MS] as a rule. For [YOUNG_NODE_MS] after the node arrived at Running
 * ([runningSinceMs], 0 when it is not Running), while no sweep has found a Rex server yet, it is [YOUNG_GAP_MS].
 * The node's first handshake with a peer takes seconds after it starts (#743), so the first sweep probes peers it
 * cannot reach yet; without this, the servers showed a minute late.
 */
fun sweepGapMs(nowMs: Long, runningSinceMs: Long, serverFound: Boolean): Long =
    if (!serverFound && runningSinceMs > 0 && nowMs - runningSinceMs < YOUNG_NODE_MS) YOUNG_GAP_MS else SWEEP_GAP_MS

/** What the connections do when the node's state changes ([redialOn]). */
enum class Redial { None, Waiting, All }

/**
 * The node arrived at Running: every connection dials again, through it ([Redial.All]). It
 * stopped starting without coming to run (a login is needed, it failed, it was switched off):
 * the connections that waited for it dial on the system network ([Redial.Waiting]). Anything
 * else changes nothing: a core whose link ended retries by itself.
 */
fun redialOn(was: TailnetState, now: TailnetState): Redial = when {
    now is TailnetState.Running -> if (was is TailnetState.Running) Redial.None else Redial.All
    was == TailnetState.Starting && now != TailnetState.Starting -> Redial.Waiting
    else -> Redial.None
}

/**
 * The servers that are not a [saved] remote yet, however a URL is spelled: "Found on tailnet". An `https` address
 * that names no port and the same address with `:443` typed, which stays in a saved one (#632), are one machine here.
 */
fun notYetRows(found: List<DiscoveredServer>, saved: List<Remote>): List<DiscoveredServer> {
    fun key(url: String): String {
        val address = usableUrl(url) ?: url
        return hostKey(if (address.startsWith("https://")) usableUrl("$address:443") ?: address else address)
    }
    val savedKeys = saved.map { key(it.url) }.toSet()
    return found.filter { key(it.url) !in savedKeys }
}

/** One comparison key for a DNS name or literal address. Parsing IPv6 numerically never does DNS. */
private fun machineKey(host: String): String {
    val bare = host.removeSurrounding("[", "]").trimEnd('.').lowercase()
    return if (':' in bare && InetAddresses.isNumericAddress(bare)) InetAddresses.parseNumericAddress(bare).hostAddress ?: bare else bare
}

internal fun probed(peer: TailnetPeer, quietMachines: Set<String>): Boolean {
    if (quietMachines.isEmpty()) return true
    fun quiet(name: String) = machineKey(name) in quietMachines
    return !quiet(peer.dns) && !quiet(peer.dns.substringBefore('.')) && !(peer.uniqueHostName && quiet(peer.name)) && peer.ips.none(::quiet)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
