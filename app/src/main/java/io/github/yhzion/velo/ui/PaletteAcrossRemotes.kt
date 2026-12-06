package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState

/** Maximum across-remote matches appended to the command palette so one remote cannot drown local commands (#645). */
const val ACROSS_REMOTE_PALETTE_LIMIT = 40

/** Palette entry that opens the second step listing connected remotes to create a new session on (#645). */
const val NewSessionOnCommand = "New Session on ›"

internal const val NewSessionOnPrefix = "$NewSessionOnCommand "

/**
 * In-memory snapshot of one remote for across-remote palette search (#645).
 * Plain data only: building matches reads only what Velo already keeps and sends no request.
 */
data class PaletteRemote(
    val remote: Remote,
    val state: UiState,
    val active: Boolean = false,
    val connected: Boolean = state.status == "connected",
)

/** Connected remotes in sidebar order with the active remote first; disconnected remotes are excluded. */
internal fun orderedConnectedRemotes(remotes: List<PaletteRemote>): List<PaletteRemote> {
    val online = remotes.filter { it.connected && !it.remote.disconnected }
    return online.filter { it.active } + online.filterNot { it.active }
}

/** Display name of [remote] in palette labels, matching [paletteItems] and the sidebar. */
internal fun paletteRemoteLabel(remote: Remote): String = remote.label.ifEmpty { "Remote" }

private fun paletteSessionLabel(session: SessionInfo): String = session.label.ifEmpty { "Session" }

internal fun goToSessionLabel(sessionLabel: String, remoteLabel: String): String =
    "Go to Session: $sessionLabel · $remoteLabel"

internal fun goToTabLabel(tabLabel: String, remoteLabel: String): String =
    "Go to Tab: $tabLabel · $remoteLabel"

internal fun newSessionOnLabel(remoteLabel: String): String =
    "$NewSessionOnPrefix$remoteLabel"

/** Whether [this] is one of the across-remote palette actions added for typed queries (#645). */
internal fun PaletteAction.isAcrossRemotes(): Boolean =
    this is PaletteAction.GoToSession || this is PaletteAction.GoToTab || this is PaletteAction.NewSessionOn

/**
 * Builds across-remote palette items for [query] from [remotes] already in memory (#645).
 *
 * Returns an empty list while [query] is blank (leaving an empty palette unchanged) and ignores
 * remotes that are not connected. Connected remotes are walked in sidebar order with the active
 * remote first, matching [query] with the palette's case-insensitive substring rule on each label
 * and capping the result at [limit]. On the active remote, sessions and tabs already listed by the
 * active remote's own commands are skipped so no target appears twice, while tabs in the active
 * remote's other sessions remain searchable.
 */
fun acrossRemoteCommands(
    remotes: List<PaletteRemote>,
    query: String,
    limit: Int = ACROSS_REMOTE_PALETTE_LIMIT,
): List<MenuItem<PaletteAction>> {
    val needle = query.trim()
    if (needle.isEmpty() || limit <= 0) return emptyList()

    val result = ArrayList<MenuItem<PaletteAction>>(minOf(limit, 16))
    fun addIfMatches(action: PaletteAction, label: String): Boolean {
        if (label.contains(needle, ignoreCase = true)) {
            result.add(MenuItem(action, label))
            if (result.size >= limit) return true
        }
        return false
    }

    for (entry in orderedConnectedRemotes(remotes)) {
        val remoteLabel = paletteRemoteLabel(entry.remote)
        val state = entry.state
        val activeSession = if (entry.active) state.session else null
        val shownTab = if (entry.active) shownTabId(state) else null
        val activeWindowIds = if (entry.active) state.windows.mapTo(HashSet()) { it.id } else emptySet()

        for (session in state.sessions) {
            if (!entry.active) {
                val sessionLabel = paletteSessionLabel(session)
                if (addIfMatches(PaletteAction.GoToSession(entry.remote, session.id), goToSessionLabel(sessionLabel, remoteLabel))) {
                    return result
                }
            }
            val tabs = session.tabs
            if (tabs != null) {
                for (tab in tabs) {
                    if (entry.active && session.id == activeSession && (tab.id == shownTab || tab.id in activeWindowIds)) {
                        continue
                    }
                    val tabLabel = tabName(state, session.id, tab)
                    if (addIfMatches(PaletteAction.GoToTab(entry.remote, session.id, tab.id), goToTabLabel(tabLabel, remoteLabel))) {
                        return result
                    }
                }
            } else if (session.id == state.session) {
                for (window in state.windows) {
                    if (entry.active && (window.id == shownTab || window.id in activeWindowIds)) {
                        continue
                    }
                    val tabLabel = tabTitle(state, window)
                    if (addIfMatches(PaletteAction.GoToTab(entry.remote, session.id, window.id), goToTabLabel(tabLabel, remoteLabel))) {
                        return result
                    }
                }
            }
        }

        if (addIfMatches(PaletteAction.NewSessionOn(entry.remote), newSessionOnLabel(remoteLabel))) {
            return result
        }
    }
    return result
}

/**
 * Connected remotes for the second step of [NewSessionOnCommand], ordered with the active remote
 * first and filtered by [query] on each remote's display label (#645).
 */
fun newSessionOnRemotes(
    remotes: List<PaletteRemote>,
    query: String = "",
): List<MenuItem<PaletteAction.NewSessionOn>> {
    val needle = query.trim()
    return orderedConnectedRemotes(remotes).mapNotNull { entry ->
        val label = paletteRemoteLabel(entry.remote)
        if (needle.isEmpty() || label.contains(needle, ignoreCase = true)) {
            MenuItem(PaletteAction.NewSessionOn(entry.remote), label)
        } else {
            null
        }
    }
}

/**
 * Carries out an across-remote [action] (#645) via the caller's callbacks. Sends nothing when
 * [activate] reports that the target remote could not be activated as a connected remote.
 */
internal fun runAcrossRemoteAction(
    action: PaletteAction,
    activate: (Remote) -> Boolean,
    selectSession: (Remote, String) -> Unit,
    selectTab: (Remote, String, String) -> Unit,
    newSession: (Remote) -> Unit,
) {
    when (action) {
        is PaletteAction.GoToSession -> if (activate(action.remote)) selectSession(action.remote, action.session)
        is PaletteAction.GoToTab -> if (activate(action.remote)) selectTab(action.remote, action.session, action.tab)
        is PaletteAction.NewSessionOn -> if (activate(action.remote)) newSession(action.remote)
        else -> {}
    }
}
