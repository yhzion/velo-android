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
    /** The address as a running forward of it is listed ([ForwardInfo.label]). */
    val label: String get() = ForwardInfo("", host, port, localPort, rexHost = rexHost).label

    /** Whether [forward] is this one running, on whatever port of the phone. A sign-in's temporary forward never is. */
    fun isOf(forward: ForwardInfo): Boolean =
        forward.callbackHost == null && forward.host == host && forward.port == port && forward.rexHost == rexHost

    internal fun sameTarget(other: SavedForward): Boolean = other.host == host && other.port == port && other.rexHost == rexHost
}

/** What is kept of this forward to restore it; null for a sign-in's temporary forward, whose approval is for one sign-in. */
fun ForwardInfo.toSaved(): SavedForward? = if (callbackHost == null) SavedForward(host, port, localPort, rexHost) else null

/**
 * The forwards to restore on the remotes a [HostStore] keeps, on this phone: none until the person chooses one. They leave
 * with their remote ([HostStore.removeRemote]), and nothing is written for a remote that is no longer saved. Main thread only.
 */
class SavedForwards(private val store: HostStore) {
    /** Bumped on each change, so a row reading the list composes again. */
    private var revision by mutableIntStateOf(0)

    /** Each remote's list with the text it was read from: a connection asks for it with every state. */
    private val readByUrl = HashMap<String, Pair<String, List<SavedForward>>>()

    /** The forwards to restore on [remote] (a saved remote's id or URL). */
    fun of(remote: String): List<SavedForward> {
        revision // Read where a row composes: a change composes it again.
        val url = store.findRemote(remote)?.url ?: return emptyList()
        val text = store.savedForwardsText(url) ?: return emptyList()
        readByUrl[url]?.let { if (it.first == text) return it.second }
        return decode(text).also { readByUrl[url] = text to it }
    }

    /** Keep [forward] of [remote] to restore it, in place of one of the same target, or with [on] false forget that one. */
    fun set(remote: String, forward: SavedForward, on: Boolean) {
        val url = store.findRemote(remote)?.url ?: return
        val current = of(remote)
        val others = current.filterNot(forward::sameTarget)
        val next = if (on) others + forward else others
        if (next == current) return
        store.saveSavedForwardsText(url, if (next.isEmpty()) null else json.encodeToString(list, next))
        revision++
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val list = ListSerializer(SavedForward.serializer())

        /** Text that is no such list restores nothing; the next change stores the list anew. */
        fun decode(text: String): List<SavedForward> = runCatching { json.decodeFromString(list, text) }.getOrDefault(emptyList())
    }
}
