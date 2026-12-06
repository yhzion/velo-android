package io.github.yhzion.velo

import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.updates.foregroundCheckDue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a remote's Rex server said of itself (`server.version`) when it was last connected, and when (#620). */
@Serializable
data class ServerSeen(
    val version: String,
    val commit: String = "",
    val apiRevision: Long? = null,
    /** As `darwin_arm64`: a Mac's server is the one its Rex app runs. */
    val platform: String = "",
    /** When it said it (epoch ms). */
    val seenAt: Long = 0L,
)

/** The latest Stable in Rex's release list. */
@Serializable
data class StableRex(val version: String, val commit: String = "")

/** What the remotes list and the Details panel say of a server: [Unknown] and [Current] show nothing more. */
enum class ServerMark { Unknown, Current, Older }

/** A remote's server as the remotes list and the Details panel show it: as it is now ([live]), or as last seen. */
data class RemoteServer(val seen: ServerSeen, val live: Boolean, val stable: StableRex?, val mark: ServerMark) {
    /** Its platform is a Mac's: the Rex app there runs it and updates it. */
    val onMac: Boolean get() = seen.platform.startsWith("darwin")
}

/** The rules of `native/src/rex/ServerVersion.zig`. The app uses [NativeServerVersionRules]; a JVM test, which cannot load the core, a fake. */
interface ServerVersionRules {
    /** The latest Stable in Rex's release list [listText]; null for text that is not that list. */
    fun stable(listText: String): StableRex?
    /** Whether the server that says [serverVersion] at [serverCommit] ("" when it does not say one) is older than [stable]. */
    fun mark(serverVersion: String, serverCommit: String, stable: StableRex): ServerMark
}

private val serverJson = Json { ignoreUnknownKeys = true }

/** The core's rules through [ServerVersionNative]. */
object NativeServerVersionRules : ServerVersionRules {
    override fun stable(listText: String): StableRex? =
        ServerVersionNative.stable(listText)?.let { runCatching { serverJson.decodeFromString<StableRex>(it) }.getOrNull() }

    override fun mark(serverVersion: String, serverCommit: String, stable: StableRex): ServerMark =
        when (ServerVersionNative.verdict(serverVersion, serverCommit, stable.version, stable.commit)) {
            1 -> ServerMark.Current
            2 -> ServerMark.Older
            else -> ServerMark.Unknown
        }
}

/**
 * What the phone keeps in [prefs] of each saved remote's Rex server ([kept], by the remote's id) and of the latest
 * Stable ([stable]), and what the two say together ([server]). Its own preferences: the saved remotes' file is not
 * changed, so an older install starts with nothing kept. Main thread only; [stable] and the kept servers are
 * Compose state, so the screens that read them follow them. Velo makes one for each controller, and a controller
 * ends when Velo is left: [prefs] is what they share, so a Stable read for one is the next one's too, and the wait
 * after a read ([lastRead], [lastTried]) is the phone's. [close] when its controller ends.
 */
class RexServers(private val prefs: SharedPreferences, private val rules: ServerVersionRules) {
    private var kept by mutableStateOf(readKept())

    /** The latest Stable last read from the list; null until one was. */
    var stable: StableRex? by mutableStateOf(readStable())
        private set

    /** When the list was last read (epoch ms); 0 before. */
    val lastRead: Long get() = prefs.getLong(STABLE_READ, 0L)

    /** When a read of the list was last started, whether or not it was read (epoch ms); 0 before. */
    var lastTried: Long
        get() = prefs.getLong(STABLE_TRIED, 0L)
        set(value) = prefs.edit().putLong(STABLE_TRIED, value).apply()

    // A read started for another controller keeps its Stable here: this one shows it.
    private val stableKept = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == STABLE) stable = readStable()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(stableKept)
    }

    /** Its controller ended. */
    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(stableKept)
    }

    private fun readKept(): Map<String, ServerSeen> = prefs.all.mapNotNull { (key, value) ->
        if (!key.startsWith(SEEN) || value !is String) return@mapNotNull null
        runCatching { serverJson.decodeFromString<ServerSeen>(value) }.getOrNull()?.let { key.removePrefix(SEEN) to it }
    }.toMap()

    private fun readStable(): StableRex? = prefs.getString(STABLE, null)?.let { runCatching { serverJson.decodeFromString<StableRex>(it) }.getOrNull() }

    /** What the remote [remote]'s server said when it was last connected; null when it never said. */
    fun kept(remote: String): ServerSeen? = kept[remote]

    /** The remotes whose server was seen connected in this run, and not since gone. */
    private val up = mutableSetOf<String>()

    /** When each remote's server was last written to [prefs] while connected. */
    private val written = mutableMapOf<String, Long>()

    /**
     * The remote [remote]'s connection published [state] at [at]. A version it says is kept, with [at]: last seen is
     * when the link went down, so the time is kept again then. While it is up, the time is written at most once a
     * [STAMP_EVERY] (Velo can be stopped while connected), and only to [prefs]: the screens show a connected server
     * as it is now, so they are not told again.
     */
    fun seen(remote: String, state: UiState, at: Long) {
        val before = kept[remote]
        if (state.status != "connected") {
            if (up.remove(remote) && before != null) keep(remote, before.copy(seenAt = at))
            return
        }
        val version = state.serverVersion ?: return
        up += remote
        val now = ServerSeen(version, state.serverCommit.orEmpty(), state.serverApiRevision, state.serverPlatform.orEmpty(), at)
        if (before != null && before.copy(seenAt = at) == now) {
            // The same server again: a state comes many times a second.
            if (at - (written[remote] ?: before.seenAt) >= STAMP_EVERY) write(remote, now)
            return
        }
        keep(remote, now)
    }

    private fun keep(remote: String, server: ServerSeen) {
        kept = kept + (remote to server)
        write(remote, server)
    }

    private fun write(remote: String, server: ServerSeen) {
        written[remote] = server.seenAt
        prefs.edit().putString(SEEN + remote, serverJson.encodeToString(ServerSeen.serializer(), server)).apply()
    }

    /** The remote [remote] was removed: what its server said goes with it. */
    fun forget(remote: String) {
        up -= remote
        written -= remote
        if (remote !in kept && !prefs.contains(SEEN + remote)) return
        kept = kept - remote
        prefs.edit().remove(SEEN + remote).apply()
    }

    /** Keeps the Stable that the release list [listText], read at [at], names; false (and the Stable read before stays) when it names none. */
    fun keepList(listText: String, at: Long): Boolean {
        val latest = rules.stable(listText) ?: return false
        stable = latest
        prefs.edit().putString(STABLE, serverJson.encodeToString(StableRex.serializer(), latest)).putLong(STABLE_READ, at).apply()
        return true
    }

    /**
     * The remote [remote]'s server, as [state] (its connection's, null without one) says it now, else as last seen;
     * null when it never said, and while it is connected but has not said (it is not away). Without a Stable it is
     * not marked, and the rule is not asked.
     */
    fun server(remote: String, state: UiState?): RemoteServer? {
        val live = if (state?.status != "connected") null else {
            ServerSeen(state.serverVersion ?: return null, state.serverCommit.orEmpty(), state.serverApiRevision, state.serverPlatform.orEmpty())
        }
        val seen = live ?: kept[remote] ?: return null
        val latest = stable
        val mark = if (latest == null) ServerMark.Unknown else rules.mark(seen.version, seen.commit, latest)
        return RemoteServer(seen, live != null, latest, mark)
    }

    private companion object {
        const val SEEN = "seen."
        const val STABLE = "stable"
        const val STABLE_READ = "stableRead"
        const val STABLE_TRIED = "stableTried"
        const val STAMP_EVERY = 60_000L
    }
}

/**
 * Reads Rex's release list for [servers] when Velo comes to the foreground ([onForeground]), as often as Velo's own
 * automatic update check ([foregroundCheckDue]) and only while that check is on ([automatic]). [read] is one GET of
 * the list ([readStableList]). A read that fails, or a list that is not Rex's, changes nothing and shows nothing: the
 * Stable read before stays. Main thread only.
 */
class RexStableCheck(
    private val servers: RexServers,
    private val automatic: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val read: () -> String = ::readStableList,
) {
    // Not ended with its controller: a read that started keeps its Stable for the next one ([RexServers.close]).
    private val scope = MainScope()
    private var running = false

    private fun due(now: Long) = !running && foregroundCheckDue(automatic(), servers.lastRead, servers.lastTried, now)

    /** Velo came to the foreground: the list is read off the main thread if a read is due. */
    fun onForeground() {
        val now = clock()
        if (!due(now)) return
        running = true
        servers.lastTried = now
        scope.launch {
            try {
                val text = runInterruptible(Dispatchers.IO) { read() }
                servers.keepList(text, now)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("RexStable", "Reading Rex's release list failed", failure)
            } finally {
                running = false
            }
        }
    }

    /** [onForeground] on the calling thread, for tests. */
    internal fun runNow() {
        val now = clock()
        if (!due(now)) return
        servers.lastTried = now
        try {
            servers.keepList(read(), now)
        } catch (_: IOException) {
        }
    }
}

/** Rex's list of its latest Stable release. */
const val REX_STABLE_LIST = "https://blob.superlogical.com/api/releases/rex/stable"

private const val MAX_LIST_BYTES = 64 * 1024

/**
 * Blocking I/O. The text of [REX_STABLE_LIST]: one GET that sends no query, no cookie and a fixed user agent (not
 * Android's, which names the phone's model), follows no redirect, and reads at most [MAX_LIST_BYTES].
 */
fun readStableList(): String {
    val connection = URI(REX_STABLE_LIST).toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", "Velo-Update-Check")
        connection.setRequestProperty("Accept", "application/json")
        if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("Rex's release list answered ${connection.responseCode}")
        val out = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_LIST_BYTES) throw IOException("Rex's release list is too long")
            }
        }
        return out.toString(Charsets.UTF_8.name())
    } finally {
        connection.disconnect()
    }
}
