package io.github.yhzion.velo

import android.content.SharedPreferences
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.remoteLabel
import io.github.yhzion.velo.core.remoteWithUrl
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * What the app remembers about the computers it reaches: the remotes saved on the phone, and
 * each one's reconnect token and last session (stored by URL), the shells and commands its new
 * tabs can start (stored by the remote's id, [tabStarts]), and the active row. Only
 * [SharedPreferences], so the JVM tests run it on a fake.
 */
class HostStore(private val prefs: SharedPreferences) {
    /** The saved remotes, in the order saved or as the user moved them ([moveRemote]). */
    fun remotes(): List<Remote> {
        val text = prefs.getString(REMOTES, null) ?: return emptyList()
        return runCatching { json.decodeFromString(remoteList, text) }.getOrNull() ?: emptyList()
    }

    /**
     * Save a remote at [url] (kept in its usable spelling, [hostKey]) under [label], or under the
     * machine name when [label] is blank. Null when a saved remote already has the URL.
     */
    fun saveRemote(label: String, url: String): Remote? {
        val saved = remotes()
        if (remoteWithUrl(saved, url) != null) return null
        val remote = Remote(id = "remote:${UUID.randomUUID()}", label = label.trim().ifEmpty { remoteLabel(url) }, url = hostKey(url))
        writeRemotes(saved + remote)
        return remote
    }

    /**
     * Give the remote [id] the name [label] on this phone. Its place, its URL and what is stored
     * by the URL stay. A blank [label] or an unknown [id] changes nothing; no server is told.
     */
    fun renameRemote(id: String, label: String) {
        val name = label.trim()
        val saved = remotes()
        if (name.isEmpty() || saved.none { it.id == id }) return
        writeRemotes(saved.map { if (it.id == id) it.copy(label = name) else it })
    }

    /**
     * Give the remote [id] the icon [icon] (an id of `native/src/sidebar/RemoteIcon.zig`) on this phone. Its place, name
     * and URL stay. An unknown [id] changes nothing; no server is told.
     */
    fun setRemoteIcon(id: String, icon: String) {
        val saved = remotes()
        if (saved.none { it.id == id }) return
        writeRemotes(saved.map { if (it.id == id) it.copy(icon = icon) else it })
    }

    /**
     * Disconnect the remote [id] on this phone, or connect it again ([disconnected] false) (#630). Only the saved
     * list's flag changes: its place, name, icon and URL stay, and so does what is stored by the URL (its reconnect
     * token, last session and reports seen), and what the phone remembers for its SSH login. Velo opens no connection
     * to a disconnected remote until it is connected again. An unknown [id] changes nothing; no server is told.
     */
    fun setRemoteDisconnected(id: String, disconnected: Boolean) {
        val saved = remotes()
        if (saved.none { it.id == id && it.disconnected != disconnected }) return
        writeRemotes(saved.map { if (it.id == id) it.copy(disconnected = disconnected) else it })
    }

    /**
     * Move the remote [id] just before the remote [before], or to the end when [before] is null (#317). Only the saved
     * list's order changes: what is stored by the URL (its reconnect token, last session and reports seen) stays. An
     * unknown [id] or [before], or [before] the same remote, changes nothing; no server is told.
     */
    fun moveRemote(id: String, before: String?) {
        val saved = remotes()
        val moving = saved.firstOrNull { it.id == id } ?: return
        if (before == id || (before != null && saved.none { it.id == before })) return
        val rest = saved - moving
        val at = before?.let { b -> rest.indexOfFirst { it.id == b } } ?: rest.size
        val next = rest.take(at) + moving + rest.drop(at)
        if (next != saved) writeRemotes(next)
    }

    /** Forget the remote [id]: it, its reconnect token, its last session and its shells and commands. Other remotes stay. */
    fun removeRemote(id: String) {
        val saved = remotes()
        val gone = saved.firstOrNull { it.id == id } ?: return
        prefs.edit()
            .putString(REMOTES, json.encodeToString(remoteList, saved - gone))
            .remove(TOKEN + key(gone.url))
            .remove(SESSION + key(gone.url))
            .remove(ACTIVITY_READ + key(gone.url))
            .remove(MANUAL_UNREAD + key(gone.url))
            .remove(TAB_STARTS + gone.id)
            .apply()
    }

    /**
     * The shells and commands a new tab of the remote [id] can run (#672), in the order the person keeps them: what
     * New Tab with… offers. Kept on this phone by the remote's id, so a rename or a moved URL keeps them.
     */
    fun tabStarts(id: String): List<TabStart> {
        val text = prefs.getString(TAB_STARTS + id, null) ?: return emptyList()
        return runCatching { json.decodeFromString(tabStartList, text) }.getOrNull() ?: emptyList()
    }

    /**
     * Add [start] at the end of the remote [id]'s list ([tabStarts]), its name and value trimmed, a blank name
     * becoming the value. A blank value, or an unknown [id], changes nothing. The same shell or command twice is kept
     * once. Returns whether it was added.
     */
    fun addTabStart(id: String, start: TabStart): Boolean {
        val value = start.value.trim()
        if (value.isEmpty() || remotes().none { it.id == id }) return false
        val entry = TabStart(start.name.trim().ifEmpty { value }, start.kind, value)
        val list = tabStarts(id)
        if (list.any { it.kind == entry.kind && it.value == entry.value }) return false
        writeTabStarts(id, list + entry)
        return true
    }

    /** Remove the entry at [index] of the remote [id]'s list ([tabStarts]); an index out of the list changes nothing. */
    fun removeTabStart(id: String, index: Int) {
        val list = tabStarts(id)
        if (index !in list.indices) return
        writeTabStarts(id, list.filterIndexed { i, _ -> i != index })
    }

    /** Move the entry at [index] of the remote [id]'s list one place up or down; at an end it stays. */
    fun moveTabStart(id: String, index: Int, up: Boolean) {
        val list = tabStarts(id)
        val to = if (up) index - 1 else index + 1
        if (index !in list.indices || to !in list.indices) return
        writeTabStarts(id, list.toMutableList().apply { add(to, removeAt(index)) })
    }

    private fun writeTabStarts(id: String, list: List<TabStart>) =
        prefs.edit().apply { if (list.isEmpty()) remove(TAB_STARTS + id) else putString(TAB_STARTS + id, json.encodeToString(tabStartList, list)) }.apply()

    fun token(url: String): String? = prefs.getString(TOKEN + key(url), null)
    fun saveToken(url: String, token: String?) = prefs.edit().putString(TOKEN + key(url), token).apply()

    internal fun activityReadReceipts(url: String): String? = prefs.getString(ACTIVITY_READ + key(url), null)
    internal fun saveActivityReadReceipts(url: String, value: String) =
        prefs.edit().putString(ACTIVITY_READ + key(url), value).apply()

    internal fun manualUnread(url: String): String? = prefs.getString(MANUAL_UNREAD + key(url), null)
    internal fun saveManualUnread(url: String, value: String) = prefs.edit().putString(MANUAL_UNREAD + key(url), value).apply()

    fun lastSession(url: String): String? = prefs.getString(SESSION + key(url), null)
    fun saveLastSession(url: String, id: String?) = prefs.edit().putString(SESSION + key(url), id).apply()

    /** The URL of the row the user last worked in. */
    val activeUrl: String? get() = prefs.getString(ACTIVE, null)
    fun saveActive(url: String?) = prefs.edit().putString(ACTIVE, url).apply()

    /**
     * Once: the paired server of earlier versions becomes the first saved remote, with its
     * reconnect token. That is the home (`home`, its token already stored by URL) or, older,
     * `url` with `token`. The home's host list (`hosts`, `hostsHash`) is no longer kept.
     */
    fun migrate() {
        val old = OLD_KEYS.filter(prefs::contains)
        if (prefs.contains(REMOTES) && old.isEmpty()) return
        val edit = prefs.edit()
        if (!prefs.contains(REMOTES)) {
            val url = prefs.getString(HOME, null) ?: prefs.getString(OLD_URL, null)
            val remotes = url?.let { listOf(Remote(id = "remote:${UUID.randomUUID()}", label = remoteLabel(it), url = hostKey(it))) } ?: emptyList()
            edit.putString(REMOTES, json.encodeToString(remoteList, remotes))
            val token = prefs.getString(OLD_TOKEN, null)
            if (url != null && token != null && token(url) == null) edit.putString(TOKEN + key(url), token)
        }
        for (k in old) edit.remove(k)
        edit.apply()
    }

    private fun writeRemotes(remotes: List<Remote>) = prefs.edit().putString(REMOTES, json.encodeToString(remoteList, remotes)).apply()

    private companion object {
        const val REMOTES = "remotes"
        const val TOKEN = "token:"
        const val ACTIVITY_READ = "activityRead:"
        const val MANUAL_UNREAD = "manualUnread:"
        const val SESSION = "session:"
        const val TAB_STARTS = "tabStarts:"
        const val ACTIVE = "active"
        const val HOME = "home"
        const val OLD_URL = "url"
        const val OLD_TOKEN = "token"
        /** Keys of earlier versions: the home, its debug override and host list, and the first pairing. */
        val OLD_KEYS = listOf(HOME, "homeUrlOverride", "hosts", "hostsHash", OLD_URL, OLD_TOKEN)

        val json = Json { ignoreUnknownKeys = true }
        val remoteList = ListSerializer(Remote.serializer())
        val tabStartList = ListSerializer(TabStart.serializer())

        /** One machine, one key, however the URL is spelled. */
        fun key(url: String) = hostKey(url)
    }
}

/**
 * What a new tab of a remote can run in place of its default shell (#672): a [kind] of entry, its [value] (a shell such
 * as `fish` or `wsl.exe`, or a command line such as `npm run dev`), and the [name] New Tab with… shows for it.
 */
@Serializable
data class TabStart(val name: String, val kind: Kind, val value: String) {
    enum class Kind { Shell, Command }
}

/**
 * The arguments of the `newWindow` intent that opens a tab of [session] (null: the selected one) running [start]: its
 * value as `shell` or as `command`, which the core sends as the block's options (`protocol.parseIntent`).
 */
fun newTabWithArgs(session: String?, start: TabStart): Array<Pair<String, Any?>> =
    arrayOf("session" to session, (if (start.kind == TabStart.Kind.Shell) "shell" else "command") to start.value)

/**
 * The session to select once a host is connected: the one saved for it, when the host still
 * has it and the core is not already on it. Null leaves the core's choice alone.
 */
fun sessionToRestore(saved: String?, sessions: List<String>, current: String?): String? =
    saved?.takeIf { it != current && it in sessions }

internal const val STREAMING_REMOTE_LIMIT = 4

/** Rows beyond the stream limit, with connected rows ranked before those still dialing. */
fun rowsToPark(order: List<String>, limit: Int = STREAMING_REMOTE_LIMIT): Set<String> = order.drop(limit).toSet()
