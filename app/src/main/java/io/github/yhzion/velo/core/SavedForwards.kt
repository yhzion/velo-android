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
    fun isOf(forward: ForwardInfo): Boolean = forward.toSaved() == this

    /** Whether [other] leads to the same port of the same machine, on whatever port of the phone: only one of them is kept. */
    internal fun sameTarget(other: SavedForward): Boolean = other.host == host && other.port == port && other.rexHost == rexHost
}

/** What is kept of this forward to restore it; null for a sign-in's temporary forward, whose approval is for one sign-in. */
fun ForwardInfo.toSaved(): SavedForward? = if (callbackHost == null) SavedForward(host, port, localPort, rexHost) else null

/**
 * The forwards to restore on the servers of the remotes a [HostStore] keeps, on this phone: none until the person chooses
 * one. They belong to the server itself, by what it says it is ([Remote.hostId]), and not to an address: whatever address
 * reaches it finds them, and another server that answers at its address does not. They are kept while a saved remote
 * reaches that server, and a server that does not say what it is has none. Main thread only.
 */
class SavedForwards(private val store: HostStore) {
    /** Bumped on each change, so a row reading the list composes again. */
    private var revision by mutableIntStateOf(0)

    /** Each server's list with the text it was read from: a connection asks for it with every state. */
    private val readByServer = HashMap<String, Pair<String, List<SavedForward>>>()

    /** The forwards to restore on [server] ([Remote.hostId]); none while that is not known. */
    fun of(server: String?): List<SavedForward> {
        revision // Read where a row composes: a change composes it again.
        if (server.isNullOrEmpty()) return emptyList()
        val text = store.savedForwardsText(server) ?: return emptyList()
        readByServer[server]?.let { if (it.first == text) return it.second }
        return decode(text).also { readByServer[server] = text to it }
    }

    /**
     * Keep [forward] of [server] to restore it, in place of one of the same target, or with [on] false forget it. It is
     * written before this returns: a port the person stopped must not come back after the app is killed right then.
     */
    fun set(server: String?, forward: SavedForward, on: Boolean) {
        if (server.isNullOrEmpty() || store.remotes().none { it.hostId == server }) return
        val current = of(server)
        val next = if (on) current.filterNot(forward::sameTarget) + forward else current - forward
        if (next == current) return
        store.saveSavedForwardsText(server, if (next.isEmpty()) null else Json.encodeToString(list, next))
        revision++
    }

    private companion object {
        val list = ListSerializer(SavedForward.serializer())

        /** Text that is no such list restores nothing; the next change stores the list anew. */
        fun decode(text: String): List<SavedForward> = runCatching { Json.decodeFromString(list, text) }.getOrDefault(emptyList())
    }
}
