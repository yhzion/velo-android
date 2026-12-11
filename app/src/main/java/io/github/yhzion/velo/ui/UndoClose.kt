package io.github.yhzion.velo.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.UiState
import kotlinx.coroutines.delay

/** The words of the undo of a close, as the notice's button and the palette's command show them (#631). */
internal const val UndoCloseCommand = "Undo Close"

/** What a screen reader calls the notice's close button (#845): it hides the notice, and nothing else. */
internal const val DismissNotice = "Dismiss"

/**
 * A close a person made, for the notice that offers [UndoCloseCommand] (#631): on the remote of [conn], whose state
 * says whether the undo can still be asked for, in the words [text] names what was closed. [sentAtMillis] is when
 * the close was sent, by the phone's own steady clock, for the notice's count of the hold's remainder (#879); 0 says
 * there is no time to count from.
 */
internal class ClosedNotice<C : Any>(val conn: C, val request: Long, val text: String, val sentAtMillis: Long = 0L)

/** Dismissing the notice doesn't expire the palette action. Both still belong to one close. */
internal class CloseOffers<C : Any> {
    // Send order across remotes. Only the last entry can be offered; unresolved receipts
    // keep earlier names suspended until Core publishes the result for this batch of closes.
    private val candidates = mutableStateListOf<ClosedNotice<C>>()
    private var confirmed by mutableStateOf<ClosedNotice<C>?>(null)

    fun closed(owner: C, request: Long, text: String, sentAtMillis: Long = 0L): ClosedNotice<C>? {
        if (request == 0L) return null
        return ClosedNotice(owner, request, text, sentAtMillis).also(candidates::add)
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
 * name, its tab's (the last pane of a tab closes the tab), or the session's label, each bare as a move's notice
 * names a pane (#846); what has no name is named by what it is. Close Other Tabs or Panes (#663) that closes one
 * tab or pane is named as that close; one that closes more is null, and no undo is offered for it: Undo Close would
 * bring back only the last of them.
 */
internal fun closedNoticeText(state: UiState, target: CloseTarget): String? = when (target) {
    is CloseTarget.Pane -> closedPane(state, target.block)
    is CloseTarget.LastPane -> closedTab(state, target.session, target.tab)
    is CloseTarget.Tab -> closedTab(state, target.session, target.tab)
    is CloseTarget.Session -> "Closed ${named(state.sessions.firstOrNull { it.id == target.session }?.label, "session")}"
    is CloseTarget.OtherTabs -> otherTabs(state, target.session, target.tab)?.singleOrNull()?.let { closedTab(state, it.session, it.tab) }
    is CloseTarget.OtherPanes -> state.windows.firstOrNull { it.id == target.tab }
        ?.let { otherPanes(it, target.block) }?.singleOrNull()?.let { closedPane(state, it) }
}

private fun closedPane(state: UiState, block: String) = "Closed ${named(paneName(state.blocks[block]), "pane")}"

private fun closedTab(state: UiState, session: String, tab: String) = "Closed ${named(tabOf(state, session, tab)?.name)}"

/** [name] as a person knows the thing, or [unnamed] where it has none. */
private fun named(name: String?, unnamed: String = "tab"): String = name?.takeIf { it.isNotEmpty() } ?: unnamed

/**
 * The notice after a person closed something (#631), "Closed name" with Undo Close, in the shape of a move's notice
 * ([NoticeRow]). It shows once the remote's state says the server holds what was closed ([UiState.undoCloseId]) and
 * [UndoCloseNoticeTimer] keeps it. Undo Close asks for it back once, on the remote it was closed on, and hides the
 * notice. Its close button ([DismissNotice]) hides the notice alone (#845): the server still holds the close, so the
 * palette's Undo Close and the chord bring it back. It moves between the pane column and the sidebar that covers the
 * panes (#662): a node made where [heard] knows the notice shows already is no live region, so a screen reader reads
 * it once (#195).
 */
@Composable
internal fun UndoCloseNotice(
    offers: CloseOffers<HostConnection>, notice: ClosedNotice<HostConnection>?, heard: HeardNotices?, modifier: Modifier = Modifier,
    onDismiss: (ClosedNotice<HostConnection>) -> Unit, holdSecs: Int = 0,
) {
    if (notice == null || !undoCloseShows(offers, notice)) return
    // The hold's remainder, counted from when the close was sent (#879): a ring that drains around the close button
    // as the hold runs out. It adds the row nothing, which the narrow sidebar has no width to spare, and the spoken
    // words name the hold once — a live region that moved every second would be read each second. The state, not the
    // ring, ends the notice ([UndoCloseNoticeTimer]); a setting changed after the close may leave them disagreeing.
    var nowMillis by remember(notice) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(notice, holdSecs) {
        if (holdSecs <= 0 || notice.sentAtMillis == 0L) return@LaunchedEffect
        while (true) {
            delay(1000)
            val now = SystemClock.elapsedRealtime()
            nowMillis = now
            val left = remainingHoldSeconds(notice.sentAtMillis, now, holdSecs) ?: break
            if (left <= 0) break
        }
    }
    val remaining = remainingHoldSeconds(notice.sentAtMillis, nowMillis, holdSecs)
    val ring = if (remaining != null && holdSecs > 0) {
        { remaining / holdSecs.toFloat() }
    } else null
    val spoken = if (remaining != null) "${notice.text}. Undo Close for $holdSecs seconds" else null
    NoticeRow(modifier, notice.text, UndoCloseCommand, live = liveNotice(heard, notice), onDismiss = { onDismiss(notice) },
        ring = ring, spoken = spoken) {
        if (notice.conn.connected) offers.undo(notice, notice.conn.state.undoCloseId) { c, id -> c.op("undoClose", "request" to id) }
    }
}

/**
 * The seconds a notice's hold still has, from [sentAtMillis], when the close was sent, and [holdSecs], the hold the
 * phone asked for with it (#793): what the notice counts beside its words. Null where there is nothing to count: the
 * notice was made without a time, or Undo Close lasts is off. Clamped at both ends, so a clock or a setting that
 * drifted never reads a count past the hold or under nothing.
 */
internal fun remainingHoldSeconds(sentAtMillis: Long, nowMillis: Long, holdSecs: Int): Int? {
    if (sentAtMillis == 0L || holdSecs <= 0) return null
    val gone = ((nowMillis - sentAtMillis) / 1000L).coerceAtLeast(0L).toInt()
    return (holdSecs - gone).coerceIn(0, holdSecs)
}

/**
 * How long [notice] stays, apart from where [UndoCloseNotice] draws it, so that a move between the pane column and the
 * sidebar does not start its wait again (#662). If the matching state does not arrive within [LandWaitMillis], it is
 * dismissed unseen. Once shown it stays as long as the server keeps the close (#793): until the state says nothing
 * is held any more (the hold ended, or the undo was asked for elsewhere), or until the next close, which replaces
 * [notice]. It has no time of its own, so the accessibility timeout is not asked: that lengthens a notice that leaves
 * by itself, and this one leaves when its Undo Close would answer nothing.
 */
@Composable
internal fun UndoCloseNoticeTimer(offers: CloseOffers<HostConnection>, notice: ClosedNotice<HostConnection>?, dismiss: (ClosedNotice<HostConnection>) -> Unit) {
    if (notice == null) return
    var held by remember(notice) { mutableStateOf(false) }
    val available = undoCloseShows(offers, notice)
    // Keyed by whether the close is still offered too: the effect starts again when that turns, and dismisses then.
    LaunchedEffect(notice, available) {
        if (available) {
            held = true
        } else {
            if (!held) delay(LandWaitMillis)
            dismiss(notice)
        }
    }
}

/** Whether the notice of [notice] shows: its remote is connected and offers that close back. */
private fun undoCloseShows(offers: CloseOffers<HostConnection>, notice: ClosedNotice<HostConnection>) =
    notice.conn.connected && offers.offered(notice.conn, notice.conn.steady.undoCloseId) === notice
