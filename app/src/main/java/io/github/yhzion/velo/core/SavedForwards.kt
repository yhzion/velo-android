package io.github.yhzion.velo.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.HostStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A port forward the person chose to restore (#1421): [port] of [host] on the machine [rexHost] (null for the server's
 * own, [ForwardInfo.rexHost]), which the phone listens for on [localPort]. Nothing else of a forward is kept.
 */
@Serializable
data class SavedForward(val host: String, val port: Int, val localPort: Int, val rexHost: String? = null) {
    /** This forward as a running one of it is listed, for its name ([ForwardInfo.label]). */
    internal fun listed() = ForwardInfo("", host, port, localPort, rexHost = rexHost)

    /**
     * Whether [forward] is this one: the same port of the same machine, on the same port of the phone, which its programs
     * know it by. A sign-in's temporary forward never is.
     */
    fun isOf(forward: ForwardInfo): Boolean = forward.callbackHost == null &&
        forward.localPort == localPort && forward.port == port && forward.host == host && forward.rexHost == rexHost

    /** Whether only one of this and [other] can be kept: both lead to one port of one machine, or both take one port of the phone. */
    internal fun excludes(other: SavedForward): Boolean =
        other.localPort == localPort || (other.port == port && other.host == host && other.rexHost == rexHost)
}

/**
 * What is kept of this forward to restore it on its server; null for a sign-in's temporary forward, whose approval is for one
 * sign-in, and for a forward of a server that did not say which it is.
 */
fun ForwardInfo.toSaved(): SavedForward? = if (callbackHost == null && server != null) SavedForward(host, port, localPort, rexHost) else null

/**
 * The forwards to restore on the servers of the remotes a [HostStore] keeps, on this phone: none until the person chooses
 * one. They belong to the server itself, by what it says it is ([Remote.hostId]), and not to an address: whatever address
 * reaches it finds them, and another server that answers at its address does not. They are kept while it is the last
 * server a saved remote reached, and a server that does not say what it is has none. Main thread only.
 */
class SavedForwards(private val store: HostStore) {
    /** Hears each change twice: before it is kept ([changed]'s `kept` false), so that what is under way for it ends at once, and after. */
    fun interface Watcher {
        fun changed(server: String, forward: SavedForward, kept: Boolean)
    }

    /** Hears that a change of what is restored could not be written, here or with a removed remote: it holds until the app ends. */
    var unwritten: () -> Unit = {}
    private val watchers = LinkedHashSet<Watcher>()

    /** Bumped on each change, so a row reading the list composes again. */
    private var revision by mutableIntStateOf(0)

    /** Each server's list with the text it was read from: a connection asks for it with every state. */
    private val readByServer = HashMap<String, Pair<String, List<SavedForward>>>()

    /** The servers whose last change could not be written: the next one is, even when it says the same again. */
    private val unsaved = HashSet<String>()

    fun watch(watcher: Watcher) { watchers += watcher }
    fun unwatch(watcher: Watcher) { watchers -= watcher }

    /** The forwards to restore on [server] ([Remote.hostId]); none while that is not known. */
    fun of(server: String?): List<SavedForward> {
        revision // Read where a row composes: a change composes it again.
        if (server.isNullOrEmpty()) return emptyList()
        val text = store.savedForwardsText(server) ?: return emptyList()
        readByServer[server]?.let { if (it.first == text) return it.second }
        return decode(text).also { readByServer[server] = text to it }
    }

    /** Whether forwards can be kept for [server]: a saved remote reached it last. */
    fun keeps(server: String): Boolean = store.remotes().any { store.lastServer(it) == server }

    /** Whether [forward] is restored on its server. */
    fun restores(forward: ForwardInfo): Boolean = forward.toSaved() in of(forward.server)

    /** Restore [forward] no more on its server. */
    fun forget(forward: ForwardInfo) {
        forward.toSaved()?.let { set(forward.server, it, on = false) }
    }

    /**
     * Keep [forward] of [server] to restore it, in place of those it [SavedForward.excludes], or with [on] false forget it.
     * It is written before this returns: a port the person stopped must not come back after the app is killed right then.
     */
    fun set(server: String?, forward: SavedForward, on: Boolean) {
        if (server.isNullOrEmpty() || (on && !keeps(server))) return
        val current = of(server)
        val next = if (on) current.filterNot(forward::excludes) + forward else current - forward
        val changes = next != current
        if (!changes && server !in unsaved) return
        if (changes) watchers.forEach { it.changed(server, forward, kept = false) }
        val written = store.saveSavedForwardsText(server, if (next.isEmpty()) null else Json.encodeToString(list, next))
        if (written) unsaved -= server else unsaved += server
        revision++
        if (changes) watchers.forEach { it.changed(server, forward, kept = true) }
        if (!written) unwritten()
    }

    private companion object {
        val list = ListSerializer(SavedForward.serializer())

        /** Text that is no such list restores nothing; the next change stores the list anew. */
        fun decode(text: String): List<SavedForward> = runCatching { Json.decodeFromString(list, text) }.getOrDefault(emptyList())
    }
}
