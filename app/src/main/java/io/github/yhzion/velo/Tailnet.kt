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

private fun loggingRequired(health: JsonArray?): Boolean = health?.any {
    it is JsonPrimitive && it.isString && "tailnet requires logging to be enabled" in it.content
} == true

/** What the app's Tailscale node is doing. */
sealed interface TailnetState {
    data object Off : TailnetState
    data object Starting : TailnetState
    data object NeedsLogs : TailnetState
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

/**
 * JNI bridge to the process-wide node (native/src/sys/tailnet.zig) and to the ports an address without one is
 * tried on (native/src/net/Ports.zig). Calls block.
 */
object TailnetNative {
    init {
        System.loadLibrary("velocore")
    }

    /** Null when the node started, else why not ("AlreadyStarted" when one runs). */
    @JvmStatic external fun start(dir: String, hostname: String, controlUrl: String, logoutOnly: Boolean): String?
    /** Returns once the node is closed. */
    @JvmStatic external fun stop()
    /** Null when logged out, else why not. */
    @JvmStatic external fun logout(): String?
    /** `{}` when stopped, else `{"statusError"?, "status": <tailscale status>}`. */
    @JvmStatic external fun statusJson(): String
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
                    main.post { paused = blocked }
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

    /** [f] runs (main thread) each time the node's state changes. */
    fun addStateListener(f: (was: TailnetState, now: TailnetState) -> Unit) { stateListeners += f }
    fun removeStateListener(f: (was: TailnetState, now: TailnetState) -> Unit) { stateListeners -= f }

    /** Main thread: the node's state is [next] from now on. */
    private fun publish(next: TailnetState) {
        val was = state
        if (next == was) return
        if (next is TailnetState.Running) control?.signedIn()
        // A node that just came to run sweeps often for half a minute, until a server is found (#743).
        if (next is TailnetState.Running) {
            if (was !is TailnetState.Running) runningSinceMs = System.currentTimeMillis()
        } else runningSinceMs = 0L
        state = next
        nodeState = next
        Log.i(TAG, "state: ${tailnetLogText(next)}")
        stateListeners.toList().forEach { it(was, next) }
    }

    /** Main thread: no sweep of a node that started, stopped or left Running says anything about the tailnet now. */
    private fun forgetDiscovery() {
        discovered = emptyList()
        serverFound = false
        sweepsFinished = 0
        searching = false
    }

    /** Start the node as [hostname] with its state in [dir]; a running node is restarted. */
    fun start(dir: File, hostname: String, controlUrl: String) {
        val gen = generation.incrementAndGet()
        publish(TailnetState.Starting)
        forgetDiscovery()
        worker.execute {
            TailnetNative.stop()
            startStoppedNode(dir, hostname, controlUrl, gen)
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

    /** A temporary node never changes the switch preference or publishes Running. */
    fun logout(dir: File, hostname: String, controlUrl: String, enabled: Boolean) {
        val settings = checkNotNull(control)
        val login = settings.login ?: return
        if (settings.origin != controlUrl) return
        val currentGen = generation.get()
        loggingOut?.let { active ->
            if (active.generation != currentGen || active.login !== login) {
                queuedLogout = {
                    if (generation.get() == currentGen && control === settings && settings.login === login)
                        logout(dir, hostname, controlUrl, enabled)
                }
            }
            return
        }
        val gen = generation.incrementAndGet()
        loggingOut = LogoutAttempt(login, gen)
        if (enabled) publish(TailnetState.Starting)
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
                val startError = if (temporary) startForLogout(dir, hostname, controlUrl) else null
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
                    startStoppedNode(dir, hostname, controlUrl, gen)
                } else worker.schedule({
                    if (gen != generation.get()) return@schedule
                    if (closed || temporary && failed == LogoutFailure.Control) startStoppedNode(dir, hostname, controlUrl, gen)
                    else if (!temporary) readStatus(gen, controlUrl, false)
                }, STARTING_POLL_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    // Unlike a login to a new origin, logout must never clear or replace another identity's files.
    private fun startForLogout(dir: File, hostname: String, origin: String): LogoutFailure? = try {
        val marker = File(dir, "control-origin")
        val savedOrigin = if (marker.exists()) marker.readText() else ""
        if (controlOrigin(origin) != origin || savedOrigin != origin) LogoutFailure.Origin
        else {
            startPreparedNode(dir, hostname, origin, logoutOnly = true)?.let { LogoutFailure.Control }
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

    /** Worker only, after validating the origin. Both start modes use the same native setup. */
    private fun startPreparedNode(dir: File, hostname: String, origin: String, logoutOnly: Boolean): String? {
        prepareTailnetDir(dir, origin)
        restoreLogoutCheckpoint(dir)
        return TailnetNative.start(dir.path, hostname, origin, logoutOnly)
    }

    /** On the serial worker with the old node closed. Invalid saved settings fail closed. */
    private fun startStoppedNode(dir: File, hostname: String, controlUrl: String, gen: Int) {
        if (gen != generation.get()) return
        val origin = controlOrigin(controlUrl)
        val failed = if (origin == null) ControlUrlError else try {
            startPreparedNode(dir, hostname, origin, logoutOnly = false)?.let { "Could not start the node." }
        } catch (_: IOException) {
            "Could not prepare the node's state directory."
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
     * On the worker: read the status, publish it, read it again soon. [loggedInBefore] is what the
     * reads since this start have seen ([loggedInSince]); each start, stop and logout begins a new
     * chain of reads (a new [generation]) with it false.
     */
    private fun readStatus(gen: Int, controlUrl: String, loggedInBefore: Boolean) {
        if (generation.get() != gen) return
        val text = TailnetNative.statusJson()
        val next = parseTailnetStatus(text, loggedInBefore, controlUrl)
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
            if (next !is TailnetState.Running) forgetDiscovery()
        }
        // `paused` and `serverFound` are main-thread state; a stale read costs a sweep held a poll longer or
        // begun a poll early, and nothing else.
        val gap = sweepGapMs(now, youngSince, serverFound)
        if (sweepDue(next is TailnetState.Running, paused, lastSweepMs, now, gap)) sweep(gen, text)
        // While Running, often enough that the native dialer's Running evidence (5 s) stays fresh.
        val delay = if (next is TailnetState.Running) RUNNING_POLL_MS else STARTING_POLL_MS
        worker.schedule({ readStatus(gen, controlUrl, loggedIn) }, delay, TimeUnit.MILLISECONDS)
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

/**
 * [TailnetState] from [TailnetNative.statusJson]'s text. [loggedInBefore]: since the node started,
 * it has been Running or has needed a login at an address ([loggedInSince]). A node that needs a
 * login without an address is still starting at first, and logged out after that: its key expired
 * while the app ran, and a new login page comes only when the node starts again.
 */
fun parseTailnetStatus(text: String, loggedInBefore: Boolean = false, controlUrl: String = ""): TailnetState {
    val root = parseStatusObject(text)
        ?: return TailnetState.Error("unreadable node status")
    if (root.isEmpty()) return TailnetState.Off
    val status = root["status"] as? JsonObject
        ?: return TailnetState.Error("Could not read the node status.")
    val backend = status.string("BackendState") ?: ""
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
        "Stopped" -> if (loggingRequired(status["Health"] as? JsonArray)) TailnetState.NeedsLogs else TailnetState.Error("the node is stopped")
        else -> TailnetState.Starting
    }
}

/** Native errors can contain URLs too; log the transition, not the server's error text. */
internal fun tailnetLogText(state: TailnetState): String = if (state is TailnetState.Error) "Error" else state.toString()

/** [loggedInBefore] after a read that found [now]: Running, or a login at an address, shows the node was logged in. */
fun loggedInSince(loggedInBefore: Boolean, now: TailnetState): Boolean =
    loggedInBefore || now is TailnetState.Running || now is TailnetState.NeedsLogin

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
    Control("Could not reach the control server. Check your connection and try again."),
    Storage("Could not access the saved sign-in."),
    Origin("The saved node belongs to a different control server."),
    Changed("The node changed."),
}

internal fun logoutFailedState(reason: LogoutFailure) = TailnetState.Error("Log out failed: ${reason.caption}")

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
