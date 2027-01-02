package io.github.yhzion.velo

import android.content.SharedPreferences
import io.github.yhzion.velo.core.MutedTabs
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SavedForwards
import io.github.yhzion.velo.core.SshRoute
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.checkJump
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.remoteLabel
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.route
import io.github.yhzion.velo.core.usableUrl
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/**
 * What the app remembers about the computers it reaches: the remotes saved on the phone, and
 * each one's reconnect tokens and last session (stored by URL), the shells and commands its new
 * tabs can start and whether it may open links from Rex (the "Links and questions from Rex" switch, #557) (stored by the remote's id,
 * [tabStarts], [openLinks]), how an ssh login is reached (stored by the login, [sshRoute]), and the active row. Only [SharedPreferences], so the JVM tests run
 * it on a fake.
 */
class HostStore(private val prefs: SharedPreferences) {
    /** The saved remotes, in the order saved or as the user moved them ([moveRemote]). */
    fun remotes(): List<Remote> {
        val text = prefs.getString(REMOTES, null) ?: return emptyList()
        return runCatching { json.decodeFromString(remoteList, text) }.getOrNull() ?: emptyList()
    }

    /** The saved remotes as last read, with the text they were read from. */
    private var remotesRead: Pair<String?, List<Remote>>? = null

    /**
     * The saved remote [remote] names, by its id or by its URL however it is spelled ([remoteWithUrl]);
     * null when no saved remote does, as for one that was removed. The list is read again only when
     * its text changed: the sidebar asks for every tab it lists.
     */
    internal fun findRemote(remote: String): Remote? {
        val text = prefs.getString(REMOTES, null)
        val saved = remotesRead?.takeIf { it.first == text }?.second ?: remotes().also { remotesRead = text to it }
        return saved.firstOrNull { it.id == remote } ?: remoteWithUrl(saved, remote)
    }

    /** The tabs muted on the saved remotes (#644): one for this store, so every reader and writer sees the same state. */
    val mutedTabs = MutedTabs(this)

    /** The port forwards to restore on the saved remotes (#1421): one for this store, as [mutedTabs] is. */
    val savedForwards = SavedForwards(this)

    /** Whether the saved remote [id] may open links from Rex (its "Links and questions from Rex" switch, #557): off until the person turns it on in its details. */
    fun openLinks(id: String): Boolean = prefs.getBoolean(OPEN_LINKS + id, false)

    /**
     * Keep whether the saved remote [id] may open links from Rex ([openLinks], #557). An unknown [id] changes nothing;
     * no server is told.
     */
    fun saveOpenLinks(id: String, on: Boolean) {
        if (remotes().none { it.id == id }) return
        prefs.edit().putBoolean(OPEN_LINKS + id, on).apply()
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
     * Keep [hostId] as the server the remote [id]'s address reached: the `host_id` its `server.status` reports, the
     * machine and account it runs as ([Remote.hostId], #855); "" forgets it until the server is asked again. Its place,
     * name, icon, URL and flag stay. An unknown [id], or one that already keeps [hostId], changes nothing; no server is told.
     */
    fun setRemoteHostId(id: String, hostId: String) {
        val saved = remotes()
        val before = saved.firstOrNull { it.id == id && it.hostId != hostId } ?: return
        val next = saved.map { if (it.id == id) it.copy(hostId = hostId) else it }
        val edit = prefs.edit().putString(REMOTES, json.encodeToString(remoteList, next))
        if (hostId.isEmpty()) return edit.putString(LAST_SERVER + id, before.hostId).apply()
        val server = lastServer(before)
        edit.remove(LAST_SERVER + id).forgetForwards(server, next)
        // Written before this returns, as in [removeRemote], when forwards may go: the address can reach their server again (#1421).
        if (server == hostId || savedForwards.of(server).isEmpty()) edit.apply() else if (!edit.commit()) savedForwards.unwritten()
    }

    /** The server [remote]'s address reached last, also while it is asked again which one that is ([setRemoteHostId]); "" when none ever said. */
    internal fun lastServer(remote: Remote): String = remote.hostId.ifEmpty { prefs.getString(LAST_SERVER + remote.id, null).orEmpty() }

    /** The forwards to restore on [server] (#1421) go once it is the last one that none of [remotes] reached. */
    private fun SharedPreferences.Editor.forgetForwards(server: String, remotes: List<Remote>) =
        if (remotes.none { lastServer(it) == server }) remove(SAVED_FORWARDS + server) else this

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

    /**
     * Forget the remote [id]: it, its reconnect token, its last session, its shells and commands, and how its ssh login was reached.
     * Other remotes stay, and so does a hop of theirs that names the removed remote's login: a hop is kept by its login, not by the remote.
     */
    fun removeRemote(id: String) {
        val saved = remotes()
        val gone = saved.firstOrNull { it.id == id } ?: return
        val restores = savedForwards.of(lastServer(gone)).isNotEmpty()
        val edit = prefs.edit()
            .putString(REMOTES, json.encodeToString(remoteList, saved - gone))
            .remove(TOKEN + key(gone.url))
            .remove(SESSION + key(gone.url))
            .remove(ACTIVITY_READ + key(gone.url))
            .remove(MANUAL_UNREAD + key(gone.url))
            .remove(MUTED_TABS + key(gone.url))
            .forgetForwards(lastServer(gone), saved - gone)
            .remove(LAST_SERVER + gone.id)
            .remove(OPEN_LINKS + gone.id)
            .remove(TAB_STARTS + gone.id)
        // Its login's record goes with it, as the host key trusted for that login does (#795): the person was told it is removed from this phone.
        sshRouteKey(gone.url)?.let { edit.remove(SSH_ROUTE + it) }
        // Written before this returns: a remote removed right before the app is killed would open its forwards again (#1421).
        if (!edit.commit() && restores) savedForwards.unwritten()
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

    /**
     * How the ssh login [url] is reached, what its Advanced rows keep ([SshRoute], #886): null for an address that is not an ssh
     * login, and for a login nothing is kept for. Kept by the login's canonical form ([usableUrl]), as the SSH pool's own file
     * names it: two spellings of one address read one record, and a renamed remote leaves it; removing the remote takes it
     * ([removeRemote]).
     */
    fun sshRoute(url: String): SshRoute? = sshRouteJson(url)?.let { text ->
        runCatching { json.decodeFromString(SshRoute.serializer(), text) }.getOrNull()
    }

    /**
     * The record kept for the ssh login [url] (#886) as the SSH pool takes a route ([SshNative.setRoute], #887): the text it
     * is kept in, the form [sshRoute] reads. Null for an address that is not an ssh login, and for a login nothing is kept for.
     */
    fun sshRouteJson(url: String): String? = sshRouteKey(url)?.let { key -> prefs.getString(SSH_ROUTE + key, null) }

    /**
     * Keep what the Advanced rows hold for the ssh login [url] (#886): [draft]'s jump hosts, in their order, and its proxy, once each
     * is one the locator rules take ([SshRouteDraft.route]). The proxy's password is never kept: no saved form has a field for it.
     * A route with no jump host and no proxy is forgotten, as a login reached by its own address needs no record, and forgetting one
     * that has none changes nothing. Returns whether the draft was kept as it stood: false for an address that is not an ssh login,
     * or a hop that is no login or is the login itself, or a proxy field that is refused, which keeps what was kept before.
     */
    fun saveSshRoute(url: String, draft: SshRouteDraft): Boolean {
        val key = sshRouteKey(url) ?: return false
        val route = draft.route() ?: return false
        // A hop that is the login itself is no route to it: the rows refuse it, and so does the store.
        if (route.jumps.any { checkJump(it).url == key }) return false
        if (route.isEmpty()) {
            if (!prefs.contains(SSH_ROUTE + key)) return true
            prefs.edit().remove(SSH_ROUTE + key).apply()
        } else {
            prefs.edit().putString(SSH_ROUTE + key, json.encodeToString(SshRoute.serializer(), route)).apply()
        }
        return true
    }

    /** The key an ssh login's record is kept under: the login in its canonical form. Null for any other address. */
    private fun sshRouteKey(url: String): String? = usableUrl(url)?.takeIf(::isSshLocator)

    /** The reconnect token the server at [url] itself issued: [token] with the remote's own address. */
    fun token(url: String): String? = token(url, ownAddress(url))
    fun saveToken(url: String, token: String?) = saveToken(url, ownAddress(url), token)

    /**
     * The reconnect token the server at [address] issued to the remote [url]: null when it issued none. A remote
     * whose address names no port is tried on more than one (`native/src/net/Reach.zig`), and what one server
     * issued is sent to that address alone. A token of a version that kept one is the token of the remote's own
     * address, the only one then.
     */
    fun token(url: String, address: String): String? =
        keptTokens(url)[address]?.jsonPrimitive?.contentOrNull

    /** Keep [token] as the one the server at [address] issued to the remote [url]; null forgets it. */
    fun saveToken(url: String, address: String, token: String?) {
        val tokens = keptTokens(url).toMutableMap()
        if (token == null) tokens.remove(address) else tokens[address] = JsonPrimitive(token)
        prefs.edit().putString(TOKEN + key(url), json.encodeToString(JsonObject.serializer(), JsonObject(tokens))).apply()
    }

    /**
     * The reconnect tokens of the remote [url] as the core takes them (`VeloCore.connect`): a JSON object of the
     * address that issued each. Null when it has none.
     */
    fun tokens(url: String): String? {
        if (prefs.getString(TOKEN + key(url), null) == null) return null
        return json.encodeToString(JsonObject.serializer(), keptTokens(url))
    }

    /**
     * The tokens kept for the remote [url], by the address that issued each: none, or those a JSON object holds,
     * or the one a version that kept holds for the remote's own address, the only one then.
     */
    private fun keptTokens(url: String): JsonObject {
        val kept = prefs.getString(TOKEN + key(url), null) ?: return JsonObject(emptyMap())
        return runCatching { json.parseToJsonElement(kept).jsonObject }
            .getOrElse { JsonObject(mapOf(ownAddress(url) to JsonPrimitive(kept))) }
    }

    internal fun activityReadReceipts(url: String): String? = prefs.getString(ACTIVITY_READ + key(url), null)
    internal fun saveActivityReadReceipts(url: String, value: String) =
        prefs.edit().putString(ACTIVITY_READ + key(url), value).apply()

    internal fun manualUnread(url: String): String? = prefs.getString(MANUAL_UNREAD + key(url), null)
    internal fun saveManualUnread(url: String, value: String) = prefs.edit().putString(MANUAL_UNREAD + key(url), value).apply()

    internal fun mutedTabsText(url: String): String? = prefs.getString(MUTED_TABS + key(url), null)
    internal fun saveMutedTabsText(url: String, value: String?) = prefs.edit().putString(MUTED_TABS + key(url), value).apply()

    internal fun savedForwardsText(server: String): String? = prefs.getString(SAVED_FORWARDS + server, null)
    /** Written before this returns, unlike the rest; false when it could not be ([io.github.yhzion.velo.core.SavedForwards.set]). */
    internal fun saveSavedForwardsText(server: String, value: String?): Boolean = prefs.edit().putString(SAVED_FORWARDS + server, value).commit()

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
        if (prefs.contains(REMOTES) && old.isEmpty() && !prefs.contains(REMOTE_CONTROL)) return
        val edit = prefs.edit()
        if (!prefs.contains(REMOTES)) {
            // An address an earlier version saved named the server's one port: it is saved as then, without a typed `:443`.
            val url = (prefs.getString(HOME, null) ?: prefs.getString(OLD_URL, null))?.let(::earlierHostKey)
            val remotes = url?.let { listOf(Remote(id = "remote:${UUID.randomUUID()}", label = remoteLabel(it), url = hostKey(it))) } ?: emptyList()
            edit.putString(REMOTES, json.encodeToString(remoteList, remotes))
            val token = prefs.getString(OLD_TOKEN, null)
            if (url != null && token != null && token(url) == null) edit.putString(TOKEN + key(url), token)
        }
        for (k in old) edit.remove(k)
        edit.apply()
        // The one switch of #546 became one for each saved remote (#557): the remotes saved while
        // it was on keep it on, the rest stay off, and the switch itself is gone for good. The
        // saved list is written above, so this reads it as the update leaves it.
        if (prefs.contains(REMOTE_CONTROL)) {
            val on = prefs.getBoolean(REMOTE_CONTROL, false)
            val edit2 = prefs.edit().remove(REMOTE_CONTROL)
            if (on) for (remote in remotes()) edit2.putBoolean(OPEN_LINKS + remote.id, true)
            edit2.apply()
        }
    }

    private fun writeRemotes(remotes: List<Remote>) = prefs.edit().putString(REMOTES, json.encodeToString(remoteList, remotes)).apply()

    private companion object {
        const val REMOTES = "remotes"
        const val TOKEN = "token:"
        const val ACTIVITY_READ = "activityRead:"
        const val MANUAL_UNREAD = "manualUnread:"
        const val MUTED_TABS = "mutedTabs:"
        const val SAVED_FORWARDS = "savedForwards:"
        const val LAST_SERVER = "lastServer:"
        const val SESSION = "session:"
        const val TAB_STARTS = "tabStarts:"
        const val SSH_ROUTE = "sshRoute:"
        /** The one switch of #546, read only until it became one for each remote (#557). */
        const val REMOTE_CONTROL = "remoteControl"
        const val OPEN_LINKS = "openLinks:"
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

        /** The remote's own address, as the core dials it first: the locator, trimmed. */
        fun ownAddress(url: String): String = url.trim()

        /** [hostKey] as versions before #632 made it, which left a typed `:443` out of an `https` address. */
        private fun earlierHostKey(url: String): String = hostKey(url).let { if (it.startsWith("https://") && it.endsWith(":443")) it.dropLast(4) else it }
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
