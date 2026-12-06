package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
internal class ClosedNotice<C : Any>(val conn: C, val text: String)

/** Dismissing the notice doesn't expire the palette action. Both still belong to one close. */
internal class CloseOffers<C : Any> {
    private var latest by mutableStateOf<ClosedNotice<C>?>(null)
    var notice by mutableStateOf<ClosedNotice<C>?>(null)
        private set

    fun closed(owner: C, text: String) {
        latest = ClosedNotice(owner, text)
        notice = latest
    }

    fun offered(owner: C, available: Boolean) = latest?.takeIf { available && it.conn === owner }

    fun dismiss(shown: ClosedNotice<C>) {
        if (notice === shown) notice = null
    }

    fun undo(offer: ClosedNotice<C>, available: Boolean, send: (C) -> Unit) {
        if (offer !== latest || !available) return
        latest = null
        dismiss(offer)
        send(offer.conn)
    }
}

/**
 * What the notice says about [target], from [state] as it was when the close was sent and still named it: the pane's
 * name, its tab's (the last pane of a tab closes the tab), or the session's label.
 */
internal fun closedNoticeText(state: UiState, target: CloseTarget): String = when (target) {
    is CloseTarget.Pane -> "Closed “${named(paneName(state.blocks[target.block]), "pane")}”."
    is CloseTarget.LastPane -> closedTab(state, target.session, target.tab)
    is CloseTarget.Tab -> closedTab(state, target.session, target.tab)
    is CloseTarget.Session -> "Closed session “${named(state.sessions.firstOrNull { it.id == target.session }?.label, "Session")}”."
}

private fun closedTab(state: UiState, session: String, tab: String) = "Closed “${named(tabOf(state, session, tab)?.name)}”."

/** [name] as a person knows the thing, or [unnamed] where it has none. */
private fun named(name: String?, unnamed: String = "tab"): String = name?.takeIf { it.isNotEmpty() } ?: unnamed

/**
 * The notice after a person closed something (#631), "Closed “name”." with Undo Close, in the shape of a move's
 * notice ([NoticeRow]). It shows once the remote's state says the server holds what was closed
 * ([UiState.undoCloseAvailable]); if the state does not say so within [LandWaitMillis], the close was not made and
 * nothing is shown. It then stays [UndoNoticeMillis] (longer with the accessibility timeout setting), until the state
 * says nothing is held any more (the hold ended, or the undo was asked for elsewhere), or until the next close, which
 * replaces [notice]. Undo Close asks for it back once, on the remote it was closed on, and hides the notice.
 */
@Composable
internal fun UndoCloseNotice(offers: CloseOffers<HostConnection>, modifier: Modifier = Modifier) {
    val notice = offers.notice ?: return
    var held by remember(notice) { mutableStateOf(false) }
    val available = notice.conn.connected && notice.conn.steady.undoCloseAvailable
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice, available) {
        if (available) {
            held = true
            delay(accessibility?.calculateRecommendedTimeoutMillis(UndoNoticeMillis, containsIcons = false, containsText = true, containsControls = true) ?: UndoNoticeMillis)
        } else if (!held) {
            delay(LandWaitMillis)
        }
        offers.dismiss(notice)
    }
    if (!available) return
    NoticeRow(modifier, notice.text, UndoCloseCommand) {
        offers.undo(notice, notice.conn.connected && notice.conn.state.undoCloseAvailable) { it.op("undoClose") }
    }
}
