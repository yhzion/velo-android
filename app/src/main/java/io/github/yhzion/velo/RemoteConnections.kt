package io.github.yhzion.velo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.remoteRows
import io.github.yhzion.velo.core.remoteWithUrl

/** What the remote list needs of a connection: a [HostConnection] in the app, a fake in the JVM tests. */
interface RemoteLink {
    /** True once the control connection has completed bootstrap, even when its panes are parked. */
    val connected: Boolean
    /**
     * The `host_id` the server reports of itself in `server.status`: the machine and account it runs as, the same
     * through every address that reaches it (#855). Null until it says, and once the link is down.
     */
    val serverId: String? get() = null
    /** Show no session, so its panes stop streaming; it stays attached to every session. */
    fun park()
    fun unpark()
    fun invalidateComposer() {}
    fun destroy()
}

/**
 * The remotes saved on the phone, one connection each ([open] makes it) but for those the user disconnected
 * ([disconnect], #630), and the row the workspace draws. The list lives in [store] only: no server's host list is
 * read or written, and nothing a server does adds or removes a row. Main thread only.
 *
 * Two saved remotes whose addresses reach one server have one connection between them (#855): a server says which
 * machine and account it runs as, and what it said is kept with the remote ([Remote.hostId]), so from the next
 * start on the extra remote's address is not dialed and its row says it is the same server as the other. Of the
 * remotes that reach one server the first saved is the one connected, but for the one already connected while
 * another was still unknown.
 */
class RemoteConnections<C : RemoteLink>(
    private val store: HostStore,
    /**
     * The URL of a remote whose connection was closed as the extra address of a server another saved remote
     * connects (#855): the app keeps things for an address besides its connection, an ssh login.
     */
    private val extraClosed: (url: String) -> Unit = {},
    private val open: (url: String, initiallyParked: Boolean, onConnectivityChanged: () -> Unit) -> C,
) {
    /** The saved remotes, in the order saved or as the user moved them ([move]). */
    var saved by mutableStateOf(store.remotes())
        private set
    /** The active remote the user removed: its row stays, marked "Removed", until they leave it. */
    var removed by mutableStateOf<Remote?>(null)
        private set
    /** The ids of the remotes that stood before [removed] in the list, so its row does not move. */
    private var removedBefore by mutableStateOf(emptySet<String>())
    /** The destroyed connection of [removed]: what the workspace draws until the user leaves it. */
    private var removedLink by mutableStateOf<C?>(null)
    private var activeKey by mutableStateOf<String?>(null)
    /** Connections by [hostKey] of their URL: one per saved remote that connects. */
    private val links = mutableStateMapOf<String, C>()
    /** Keys, most recently active first. A connection that drops does not change a row's priority; the user's [disconnect] does. */
    private val recency = mutableListOf<String>()

    /** The sidebar's remote rows: the saved remotes in order, with the removed active one in its place. */
    val rows: List<Remote> get() = remoteRows(saved, removed, removedBefore)
    val active: C? get() = removedLink ?: activeKey?.let { links[it] }
    val activeRemote: Remote? get() = removed ?: activeKey?.let { key -> saved.firstOrNull { hostKey(it.url) == key } }
    /** The connections of the saved remotes: a disconnected one has none, and so has the extra address of a server (#855). */
    val all: Collection<C> get() = links.values

    init {
        connectOnce()
        val last = store.activeUrl?.let(::hostKey)
        (saved.firstOrNull { hostKey(it.url) == last && !it.disconnected } ?: saved.firstOrNull { !it.disconnected })?.let { activate(it.url) }
    }

    private fun openRemote(remote: Remote) {
        // A core can finish bootstrap before its first connectivity callback reaches main.
        links[hostKey(remote.url)] = open(remote.url, links.size >= STREAMING_REMOTE_LIMIT, ::linksChanged)
    }

    /**
     * The connection of the row [remote]: a saved remote's, the removed active one's (destroyed), or, for a remote
     * that is the same server as another saved remote (#855, [sameServerAs]), that other one's.
     */
    fun connectionOf(remote: Remote): C? = when {
        remote == removed -> removedLink
        else -> links[hostKey(remote.url)] ?: sameServerAs(remote)?.let { links[hostKey(it.url)] }
    }

    /** The connection [remote] has of its own: none for one the user disconnected and for an extra address (#855). */
    fun ownConnection(remote: Remote): C? = if (remote == removed) removedLink else links[hostKey(remote.url)]

    /**
     * The saved remote whose connection reaches the server [remote]'s address reaches (#855): null unless [remote]
     * is the extra one, which has no connection of its own and says it is the same server as the other. A remote the
     * user disconnected is nobody's, whatever it reached before: it has no connection.
 */
    fun sameServerAs(remote: Remote): Remote? {
        // What the phone knows now of the remote, not what the caller's copy of it knew.
        val current = saved.firstOrNull { it.id == remote.id } ?: return null
        if (current.disconnected) return null
        val id = serverOf(current) ?: return null
        return kept()[id]?.takeIf { it != current }
    }

    /** Make the saved remote at [url] the one the workspace draws, through the connection that reaches its server. This leaves a removed row. */
    fun activate(url: String) {
        val key = linkKey(url) ?: return
        if (activeKey != key) activeKey?.let { links[it]?.invalidateComposer() }
        activeKey = key
        store.saveActive(url)
        recency.remove(key)
        recency.add(0, key)
        removed = null
        removedLink = null
        applyParking()
    }

    /**
     * Save a remote on the phone and connect to it. Returns the label of the saved remote that
     * already has [url] (nothing changes), else null. It becomes the active row only when the
     * active row has no live connection: there is none, or it is a removed one. Should its server
     * be one another saved remote connects, its connection gives way to that one's once the
     * server says so ([connectOnce]).
     */
    fun add(label: String, url: String): String? {
        remoteWithUrl(saved, url)?.let { return it.label }
        val remote = store.saveRemote(label, url) ?: return null
        saved = store.remotes()
        openRemote(remote)
        if (activeKey == null || removed != null) activate(remote.url) else applyParking()
        return null
    }

    /**
     * Rename the saved remote [id] on the phone ([HostStore.renameRemote]). Its connection and
     * its place stay; the removed row is not a saved remote and keeps its name.
     */
    fun rename(id: String, label: String) {
        store.renameRemote(id, label)
        saved = store.remotes()
    }

    /**
     * Give the saved remote [id] the icon [icon] on the phone ([HostStore.setRemoteIcon]). Its connection and its place
     * stay; the removed row is not a saved remote and keeps its icon.
     */
    fun setIcon(id: String, icon: String) {
        store.setRemoteIcon(id, icon)
        saved = store.remotes()
    }

    /**
     * Close the connection of the saved remote [id] and keep it (#630): its row, its reconnect token and its last
     * session stay, and nothing is opened for it again until [connect]. It asks nothing, as it loses nothing. Was it
     * the one the workspace draws, the remote the user worked in most recently among those left is drawn instead; once
     * no remote is connected, none is, and a removed remote's row is not kept either: there is nothing to leave to.
     * Another saved address of the server it reached is connected now, and is the one drawn when this was (#855).
     * An unknown [id], or a remote already disconnected, changes nothing. No server is told.
     */
    fun disconnect(id: String) {
        val remote = saved.firstOrNull { it.id == id && !it.disconnected } ?: return
        val key = hostKey(remote.url)
        store.setRemoteDisconnected(id, true)
        // Out of [links] first, so nothing reaches the link while it is destroyed.
        val wasActive = key == activeKey || store.activeUrl?.let(::hostKey) == key
        links.remove(key)?.destroy()
        saved = store.remotes()
        recency.remove(key)
        connectOnce()
        when {
            links.isEmpty() -> nothingDrawn()
            // The remote that reaches the server this one did is drawn, so the person stays at that server (#855).
            wasActive -> (remote.hostId.takeIf { it.isNotEmpty() }?.let { id -> kept()[id] }?.takeIf { hostKey(it.url) in links }
                ?: recency.firstOrNull { it in links }?.let { next -> saved.first { hostKey(it.url) == next } }
                ?: saved.first { !it.disconnected }).let { activate(it.url) }
        }
        applyParking()
    }

    /**
     * Open the saved remote [id] again after [disconnect], as a saved remote is opened at a start: with the token the
     * phone kept for it, so the server lists its sessions again. Its address is asked again: what it reached last
     * is forgotten, and it is the extra address of a server (#855) only if the server it reaches says so again. It
     * becomes the one the workspace draws when [makeActive] (the user came from its row, a shortcut or a
     * notification), or when no other remote is drawn: there is none, or it is a removed one. An unknown [id], or one
     * that is not disconnected, changes nothing. No server is told.
     */
    fun connect(id: String, makeActive: Boolean = false) {
        val remote = saved.firstOrNull { it.id == id && it.disconnected } ?: return
        store.setRemoteDisconnected(id, false)
        store.setRemoteHostId(id, "")
        saved = store.remotes()
        connectOnce()
        if (makeActive || activeKey == null || removed != null) activate(remote.url) else applyParking()
    }

    /** Nothing is drawn and no removed row is kept: no remote is left with a connection, whichever went last. */
    private fun nothingDrawn() {
        activeKey = null
        removed = null
        removedLink = null
        store.saveActive(null)
    }

    /**
     * Forget the remote [id]: it leaves the phone with its reconnect token and last session,
     * and its connection is destroyed. The active one keeps its row ([removed]) until the user
     * leaves it. Once no remote is connected there is nothing to leave to: no row is kept and none
     * is active, whichever remote went last. Another saved address of the server it reached is
     * connected now (#855). No server is told.
     */
    fun remove(id: String) {
        val at = saved.indexOfFirst { it.id == id }
        if (at < 0) return
        val remote = saved[at]
        val key = hostKey(remote.url)
        val wasStoredActive = store.activeUrl?.let(::hostKey) == key
        val before = saved.take(at).map { it.id }.toSet()
        // Destroyed first: a token or session it still reports is not saved again.
        val link = links.remove(key)
        link?.destroy()
        store.removeRemote(id)
        saved = store.remotes()
        recency.remove(key)
        connectOnce()
        if (key == activeKey || wasStoredActive) store.saveActive(null)
        if (links.isEmpty()) {
            activeKey = null
            removed = null
            removedLink = null
        } else if (key == activeKey) {
            removed = remote
            removedBefore = before
            removedLink = link
        }
        if (links.isNotEmpty() && key != activeKey && wasStoredActive) {
            val current = activeKey?.let { active -> saved.firstOrNull { !it.disconnected && hostKey(it.url) == active } }
            val target = current ?: saved.firstOrNull { !it.disconnected && hostKey(it.url) in links }
            if (target != null) store.saveActive(target.url) else store.saveActive(null)
        }
        if (links.isEmpty()) store.saveActive(null)
        applyParking()
    }

    /**
     * Move the saved remote [id] just before the row [before] of [rows], or to the end when [before] is null (#317):
     * the sidebar's order, the removed row's place included. The saved list ([HostStore.moveRemote]) takes the new
     * order; the removed row stays where it shows, so the rows it had before it are the ones it has now. The removed row
     * itself does not move. Connections, tokens and last sessions stay. The order ranks the remotes never active for
     * streaming ([applyParking]), so the rank follows the move at once rather than at the next reconnect. No server is told.
     */
    fun move(id: String, before: String?) {
        val shown = rows
        val moving = shown.firstOrNull { it.id == id && it != removed } ?: return
        if (before == id || (before != null && shown.none { it.id == before })) return
        val rest = shown - moving
        val at = before?.let { b -> rest.indexOfFirst { it.id == b } } ?: rest.size
        val next = rest.take(at) + moving + rest.drop(at)
        if (next == shown) return
        val kept = removed?.takeIf { it in shown }
        val savedNext = next.filter { it != kept }
        store.moveRemote(id, savedNext.getOrNull(savedNext.indexOf(moving) + 1)?.id)
        saved = store.remotes()
        if (kept != null) removedBefore = next.takeWhile { it != kept }.map { it.id }.toSet()
        applyParking()
    }

    fun destroy() {
        links.values.forEach { it.destroy() }
        links.clear()
    }

    /**
     * Keep one connection per server (#855). What the server of a live connection says it is, is kept with its
     * remote ([HostStore.setRemoteHostId]), so the next start dials one address of it. Of the saved remotes that
     * reach one server ([kept]) only the one connected is opened; an extra one has no connection of its own, and the
     * one it had while its server was still unknown is closed ([closeExtra]). No server is told.
     */
    private fun connectOnce() {
        var learned = false
        for (remote in saved) {
            val said = links[hostKey(remote.url)]?.serverId ?: continue
            if (said != remote.hostId) {
                store.setRemoteHostId(remote.id, said)
                learned = true
            }
        }
        if (learned) saved = store.remotes()
        val kept = kept()
        for (remote in saved) {
            if (remote.disconnected) continue
            val id = serverOf(remote)
            if (id != null && kept[id] != remote) closeExtra(remote) else if (hostKey(remote.url) !in links) openRemote(remote)
        }
    }

    /**
     * [remote] is the extra address of a server another saved remote connects: its connection is closed, and what
     * it drew is drawn through that other remote's, which reaches the same server.
     */
    private fun closeExtra(remote: Remote) {
        val key = hostKey(remote.url)
        if (key !in links) return
        val wasActive = key == activeKey
        links.remove(key)?.destroy()
        recency.remove(key)
        extraClosed(remote.url)
        if (wasActive) activate(remote.url)
    }

    /** A connection came up or went down, or its server said which machine it is: one connection per server (#855), then the parking that follows. */
    private fun linksChanged() {
        connectOnce()
        applyParking()
    }

    /**
     * The key of the connection that reaches the server at [url]: the remote's own, or the one of the saved remote
     * through which that server is connected ([sameServerAs]). Null when none is open.
     */
    private fun linkKey(url: String): String? {
        val key = hostKey(url)
        if (key in links) return key
        val remote = saved.firstOrNull { hostKey(it.url) == key } ?: return null
        return sameServerAs(remote)?.let { hostKey(it.url) }?.takeIf { it in links }
    }

    /**
     * What the server at [remote]'s address is, as far as the phone knows: what its live connection's server says
     * ([RemoteLink.serverId]), else what the server said the last time it was reached ([Remote.hostId]). Null when
     * none ever did.
     */
    private fun serverOf(remote: Remote): String? = links[hostKey(remote.url)]?.serverId ?: remote.hostId.ifEmpty { null }

    /**
     * Of the saved remotes the user did not disconnect, for each server they reach the one whose connection is
     * kept (#855), by what the server said it is: the remote whose connection is up, else the first saved once none
     * is up.
     */
    private fun kept(): Map<String, Remote> {
        val one = HashMap<String, Remote>()
        for (remote in saved) {
            if (remote.disconnected) continue
            val id = serverOf(remote) ?: continue
            val holder = one[id]
            if (holder == null || rank(remote) > rank(holder)) one[id] = remote
        }
        return one
    }

    /** How far [remote]'s own connection got: 2 up, 1 open, 0 none. */
    private fun rank(remote: Remote): Int = links[hostKey(remote.url)]?.let { if (it.connected) 2 else 1 } ?: 0

    /** Park displaced cores before a promoted core can attach, including cores still dialing. A disconnected remote has no link to rank, nor an extra address (#855). */
    private fun applyParking() {
        val order = recency + saved.filter { !it.disconnected }.map { hostKey(it.url) }.filter { it !in recency && it in links }
        val (connected, offline) = order.partition { links[it]?.connected == true }
        val parked = rowsToPark(connected + offline)
        for (key in parked) links.getValue(key).park()
        for (key in connected) if (key !in parked) links.getValue(key).unpark()
    }
}
