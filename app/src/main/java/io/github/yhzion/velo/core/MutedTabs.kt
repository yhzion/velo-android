package io.github.yhzion.velo.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.HostStore
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The tabs muted on the remotes a [HostStore] keeps (#644), on this phone. A tab is unmuted until the
 * person mutes it. Muting silences the notifications and sounds of every pane of the tab — the ones it
 * has and the ones it gains — above the per-pane switches, and changes neither sidebar marks nor the
 * activity list.
 *
 * A remote is a saved one, named by its id or by its URL, and a tab is its window ID alone:
 * `session.transfer_window` keeps the window ID and changes the session, so a tab that moves to another
 * session stays muted and is kept once. A remote's muted tabs leave with it ([HostStore.removeRemote]),
 * and Mute or Unmute writes nothing for a remote that is no longer saved: none is left to come back
 * when its URL is saved again.
 */
class MutedTabs(private val store: HostStore) {
    /** Bumped on each change, so a row or a menu reading the state composes again. */
    private var revision by mutableIntStateOf(0)

    private val cacheLock = Any()
    /** Each remote's muted tabs with the text they were read from, so a listed row does not decode them again. */
    private val tabsByUrl = HashMap<String, Pair<String?, Set<String>>>()

    /** Whether [tab] (a window ID) of [remote] (a saved remote's id or URL) is muted. */
    fun isMuted(remote: String, tab: String): Boolean {
        revision // Read where a row or a menu composes: a change anywhere composes it again.
        return tab in tabsOf(remote)
    }

    /** Whether an alert for [tab] (a window ID) of [remote] (a saved remote's id or URL) may post a notification or play a sound. */
    fun shouldNotify(remote: String, tab: String): Boolean = tab !in tabsOf(remote)

    /** Mute or unmute [tab] (a window ID) of [remote] (a saved remote's id or URL). */
    fun setMuted(remote: String, tab: String, muted: Boolean) {
        val url = store.findRemote(remote)?.url ?: return
        val current = tabsUnder(url)
        val next = if (muted) current + tab else current - tab
        if (next == current) return
        val text = if (next.isEmpty()) null else json.encodeToString(stringSet, next)
        store.saveMutedTabsText(url, text)
        synchronized(cacheLock) { tabsByUrl[url] = text to next }
        revision++
    }

    fun mute(remote: String, tab: String) = setMuted(remote, tab, true)

    fun unmute(remote: String, tab: String) = setMuted(remote, tab, false)

    /** The tabs muted on [remote]; none while no saved remote answers to it. */
    private fun tabsOf(remote: String): Set<String> = store.findRemote(remote)?.let { tabsUnder(it.url) } ?: emptySet()

    private fun tabsUnder(url: String): Set<String> {
        val text = store.mutedTabsText(url)
        synchronized(cacheLock) { tabsByUrl[url]?.let { if (it.first == text) return it.second } }
        val tabs = decode(text)
        synchronized(cacheLock) { tabsByUrl[url] = text to tabs }
        return tabs
    }

    private companion object {
        val json = Json
        val stringSet = SetSerializer(String.serializer())

        /** Text that is no list of window IDs leaves the remote unmuted; the next change stores the list anew. */
        fun decode(text: String?): Set<String> =
            if (text == null) emptySet() else runCatching { json.decodeFromString(stringSet, text) }.getOrDefault(emptySet())
    }
}
