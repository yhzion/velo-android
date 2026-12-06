package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.UiState
import kotlinx.coroutines.delay

/** The words of the undo of a close, as the notice's button and the palette's command show them (#631). */
internal const val UndoCloseCommand = "Undo Close"

/**
 * A close a person made, for the notice that offers [UndoCloseCommand] (#631): on the remote of [conn], whose state
 * says whether the undo can still be asked for, in the words [text] names what was closed.
 */
internal class ClosedNotice<C : Any>(val conn: C, val request: Long, val text: String)

/** Dismissing the notice doesn't expire the palette action. Both still belong to one close. */
internal class CloseOffers<C : Any> {
    // Send order across remotes. Only the last entry can be offered; unresolved receipts
    // keep earlier names suspended until Core publishes the result for this batch of closes.
    private val candidates = mutableStateListOf<ClosedNotice<C>>()
    private var confirmed by mutableStateOf<ClosedNotice<C>?>(null)

    fun closed(owner: C, request: Long, text: String): ClosedNotice<C>? {
        if (request == 0L) return null
        return ClosedNotice(owner, request, text).also(candidates::add)
    }

    fun settled(owner: C, through: Long, held: Long, succeeded: Long) {
        // Retire every older app-wide offer before dropping expired/disconnected local receipts.
        // The snapshot that first tells us B succeeded may already say B can no longer be undone.
        val winner = candidates.indexOfFirst { it.conn === owner && it.request == succeeded }
        if (winner >= 0) {
            confirmed = candidates[winner]
            if (winner > 0) candidates.removeRange(0, winner)
        }
        candidates.removeAll { it.conn === owner && it.request <= through && it.request != held }
        if (confirmed?.conn === owner && confirmed !in candidates) confirmed = null
    }

    fun offered(owner: C, request: Long) = confirmed?.takeIf {
        it === candidates.lastOrNull() && it.conn === owner && it.request == request
    }

    fun undo(offer: ClosedNotice<C>, request: Long, send: (C, Long) -> Unit) {
        if (offered(offer.conn, request) !== offer) return
        candidates.clear()
        confirmed = null
        send(offer.conn, request)
    }

}

/**
 * What the notice says about [target], from [state] as it was when the close was sent and still named it: the pane's
 * name, its tab's (the last pane of a tab closes the tab), or the session's label. Close Other Tabs or Panes (#663)
 * that closes one tab or pane is named as that close; one that closes more is null, and no undo is offered for it:
 * Undo Close would bring back only the last of them.
 */
internal fun closedNoticeText(state: UiState, target: CloseTarget): String? = when (target) {
    is CloseTarget.Pane -> closedPane(state, target.block)
    is CloseTarget.LastPane -> closedTab(state, target.session, target.tab)
    is CloseTarget.Tab -> closedTab(state, target.session, target.tab)
    is CloseTarget.Session -> "Closed session “${named(state.sessions.firstOrNull { it.id == target.session }?.label, "Session")}”."
    is CloseTarget.OtherTabs -> otherTabs(state, target.session, target.tab)?.singleOrNull()?.let { closedTab(state, it.session, it.tab) }
    is CloseTarget.OtherPanes -> state.windows.firstOrNull { it.id == target.tab }
        ?.let { otherPanes(it, target.block) }?.singleOrNull()?.let { closedPane(state, it) }
}

private fun closedPane(state: UiState, block: String) = "Closed “${named(paneName(state.blocks[block]), "pane")}”."

private fun closedTab(state: UiState, session: String, tab: String) = "Closed “${named(tabOf(state, session, tab)?.name)}”."

/** [name] as a person knows the thing, or [unnamed] where it has none. */
private fun named(name: String?, unnamed: String = "tab"): String = name?.takeIf { it.isNotEmpty() } ?: unnamed

/**
 * The notice after a person closed something (#631), "Closed “name”." with Undo Close, in the shape of a move's
 * notice ([NoticeRow]). It shows once the remote's state says the server holds what was closed
 * ([UiState.undoCloseId]) and [UndoCloseNoticeTimer] keeps it. Undo Close asks for it back once, on the remote it was
 * closed on, and hides the notice. It moves between the pane column and the sidebar that covers the panes (#662): a
 * node made where [heard] knows the notice shows already is no live region, so a screen reader reads it once (#195).
 */
@Composable
internal fun UndoCloseNotice(offers: CloseOffers<HostConnection>, notice: ClosedNotice<HostConnection>?, heard: HeardNotices?, modifier: Modifier = Modifier) {
    if (notice == null || !undoCloseShows(offers, notice)) return
    NoticeRow(modifier, notice.text, UndoCloseCommand, live = liveNotice(heard, notice)) {
        if (notice.conn.connected) offers.undo(notice, notice.conn.state.undoCloseId) { c, id -> c.op("undoClose", "request" to id) }
    }
}

/**
 * How long [notice] stays, apart from where [UndoCloseNotice] draws it, so that a move between the pane column and the
 * sidebar does not start its time again (#662). If the matching state does not arrive within [LandWaitMillis], it is
 * dismissed unseen. Once shown it stays [UndoNoticeMillis] (longer with the accessibility timeout setting), until the
 * state says nothing is held any more (the hold ended, or the undo was asked for elsewhere), or until the next close,
 * which replaces [notice].
 */
@Composable
internal fun UndoCloseNoticeTimer(offers: CloseOffers<HostConnection>, notice: ClosedNotice<HostConnection>?, dismiss: (ClosedNotice<HostConnection>) -> Unit) {
    if (notice == null) return
    var held by remember(notice) { mutableStateOf(false) }
    val available = undoCloseShows(offers, notice)
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice, available) {
        if (available) {
            held = true
            delay(accessibility?.calculateRecommendedTimeoutMillis(UndoNoticeMillis, containsIcons = false, containsText = true, containsControls = true) ?: UndoNoticeMillis)
        } else if (!held) {
            delay(LandWaitMillis)
        }
        dismiss(notice)
    }
}

/** Whether the notice of [notice] shows: its remote is connected and offers that close back. */
private fun undoCloseShows(offers: CloseOffers<HostConnection>, notice: ClosedNotice<HostConnection>) =
    notice.conn.connected && offers.offered(notice.conn, notice.conn.steady.undoCloseId) === notice
