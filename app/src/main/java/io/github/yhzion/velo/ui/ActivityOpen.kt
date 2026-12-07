package io.github.yhzion.velo.ui

import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.OpenPaneStep
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.PaneOpenRules
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.openPane
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Opens what choosing a row in Activity asks (#642), one opening at a time: a row chosen while another's is under way
 * ends that one, so two never pull the remote two ways. The person going anywhere else ends it too: the opening ends
 * as soon as the person asks its remote to show something else ([HostConnection.navigations]), wherever that is
 * asked from, and when the remote is left for another ([leave]). The openings run in [scope], which outlives the taps.
 */
internal class ActivityOpener(private val scope: CoroutineScope, private val rules: PaneOpenRules) {
    private var opening: Job? = null
    /** The connection the opening under way is on. */
    private var openingOn: HostConnection? = null

    /**
     * Ends the opening under way, if any: the person went elsewhere, so nothing more is sent for the row. What the
     * remote already did for it stays, as it does for a notification's opening that is left.
     */
    fun leave() {
        opening?.cancel()
        opening = null
        openingOn = null
    }

    /** Ends the opening under way on [conn], if any: the workspace left that remote for another, or went. */
    fun leave(conn: HostConnection) {
        if (openingOn === conn) leave()
    }

    /**
     * Opens the row of tab [tab] in [session] on [conn]: the pane that reports now, else [drawnBlock], the pane the
     * row was drawn with, while it is still in that tab. The pane opens by the core's rule ([openPane]), one step at
     * a time as a notification's opening does, until the person asks the remote for anything else. A pane that is
     * gone, by now or while it opened, leaves the tab to be selected alone, as choosing a tab's row does. Returns
     * whether this leaves what [conn] shows, for the pane a notification opened is left then.
     */
    fun open(conn: HostConnection, session: String, tab: String, drawnBlock: String?): Boolean {
        val state = conn.state
        val pane = activityOpenPane(state, conn.activityReadState, session, tab, drawnBlock)
        val selectTab = { conn.op("selectWindow", "session" to session, "window" to tab) }
        // Read before anything is sent: a request of the person's from here on ends the opening.
        val from = conn.navigations
        leave()
        if (pane == null) selectTab()
        else {
            openingOn = conn
            opening = scope.launch {
                if (openPane(pane, conn, rules) { conn.navigations == from } == OpenPaneStep.Gone) selectTab()
            }
        }
        return state.session != session || state.window != tab || (pane != null && state.focused != pane.block)
    }
}

/**
 * The pane the Activity row of tab [tab] in [session] opens, or null when the tab is selected alone: the pane that
 * reports in [readState] now, else [drawnBlock], the pane the row was drawn with, and only while it is still in that
 * tab. So a tab whose reporting pane changed since the list was drawn opens the pane that reports now, and one whose
 * pane went since opens its tab.
 */
internal fun activityOpenPane(
    state: UiState, readState: ActivityReadState, session: String, tab: String, drawnBlock: String?,
): PaneAddress? {
    val liveRow = tabOf(state, session, tab) ?: return null
    val block = readState.activity(liveRow, connected = true).block ?: drawnBlock ?: return null
    return PaneAddress(session, tab, block).takeIf { it.inTab(state) }
}

/**
 * Whether the pane is still in its tab, minimized or not. A tab of the shown session is read from what it draws and
 * minimizes ([UiState.windows]); until it lists either, and for another session's tab, from the blocks the session's
 * tabs list for it.
 */
private fun PaneAddress.inTab(state: UiState): Boolean {
    val shown = if (session == state.session) state.windows.firstOrNull { it.id == window } else null
    if (shown != null && (tabBlocks(shown).isNotEmpty() || shown.minimizedBlocks.isNotEmpty())) {
        return block in tabBlocks(shown) || block in shown.minimizedBlocks
    }
    val listed = state.sessions.firstOrNull { it.id == session }?.tabs?.firstOrNull { it.id == window } ?: return false
    return block in listed.terminalBlocks + listOfNotNull(listed.block) + listed.layout?.blocks().orEmpty() +
        listed.floating.map { it.block }
}
