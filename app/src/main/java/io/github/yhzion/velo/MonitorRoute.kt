package io.github.yhzion.velo

import android.view.Window
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.MonitorDestination
import io.github.yhzion.velo.ui.ProjectMonitor
import io.github.yhzion.velo.ui.theme.ToastSurface
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal const val MonitorOpenTimeoutMs = 20_000L

internal const val MonitorOpeningNoteMs = 400L

internal enum class MonitorMiss {
    RemoteGone, Offline, SessionGone, TabGone, Timeout;

    fun text(host: String): String = when (this) {
        RemoteGone -> "That remote is no longer saved on this phone."
        Offline -> "$host is offline. Try again once it is connected."
        SessionGone -> "That session is no longer open on $host."
        TabGone -> "That tab is no longer open on $host."
        Timeout -> "$host did not show that tab in time. Try again."
    }
}

internal enum class MonitorStep(val ends: Boolean = false) {
    Wait, SelectTab, Restore, Unzoom, Focus,
    Ready(true), RemoteGone(true), Offline(true), SessionGone(true), TabGone(true),
}

// The currently attached session has a newer window list than its sidebar snapshot.
internal fun MonitorDestination.precheck(state: UiState?): MonitorMiss? {
    state ?: return MonitorMiss.RemoteGone
    if (state.status != "connected") return MonitorMiss.Offline
    val session = state.sessions.firstOrNull { it.id == sessionId } ?: return MonitorMiss.SessionGone
    val missing = if (state.session == sessionId && state.windows.isNotEmpty()) {
        state.windows.none { it.id == tabId }
    } else session.tabs?.none { it.id == tabId } == true
    return if (missing) MonitorMiss.TabGone else null
}

internal fun MonitorDestination.step(state: UiState): MonitorStep {
    if (state.status != "connected") return MonitorStep.Offline
    if (state.sessions.none { it.id == sessionId }) return MonitorStep.SessionGone
    if (state.session != sessionId) return MonitorStep.SelectTab
    if (state.windows.isEmpty()) return MonitorStep.Wait
    val tab = state.windows.firstOrNull { it.id == tabId } ?: return MonitorStep.TabGone
    if (state.window != tabId) return MonitorStep.SelectTab
    val pane = paneId ?: return MonitorStep.Ready
    if (pane in tab.minimizedBlocks) return MonitorStep.Restore
    if (!PaneAddress(sessionId, tabId, pane).isPresent(state)) return MonitorStep.Ready
    if (tab.zoomed != null && tab.zoomed != pane) return MonitorStep.Unzoom
    return if (state.focused == pane) MonitorStep.Ready else MonitorStep.Focus
}

internal data class MonitorCommand(val op: String, val args: List<Pair<String, Any?>>)

internal fun monitorCommand(destination: MonitorDestination, step: MonitorStep, state: UiState): MonitorCommand? {
    val (_, session, tab, pane) = destination
    return when (step) {
        // The core selects the session and ends on this tab, whichever of its answers comes first.
        MonitorStep.SelectTab -> MonitorCommand("selectWindow", listOf("session" to session, "window" to tab))
        MonitorStep.Restore -> pane?.let { MonitorCommand("restorePane", listOf("session" to session, "window" to tab, "block" to it, "focus" to true)) }
        MonitorStep.Unzoom -> state.windows.firstOrNull { it.id == tab }?.zoomed?.let { MonitorCommand("unzoom", listOf("block" to it)) }
        MonitorStep.Focus -> pane?.let { MonitorCommand("focus", listOf("block" to it)) }
        else -> null
    }
}

internal fun monitorMiss(end: MonitorStep?): MonitorMiss? = when (end) {
    MonitorStep.Ready -> null
    MonitorStep.RemoteGone -> MonitorMiss.RemoteGone
    MonitorStep.Offline -> MonitorMiss.Offline
    MonitorStep.SessionGone -> MonitorMiss.SessionGone
    MonitorStep.TabGone -> MonitorMiss.TabGone
    else -> MonitorMiss.Timeout
}

internal suspend fun followMonitorRoute(steps: Flow<MonitorStep>, take: (MonitorStep) -> Unit): MonitorStep? =
    withTimeoutOrNull(MonitorOpenTimeoutMs) {
        steps.first { step ->
            if (!step.ends) take(step)
            step.ends
        }
    }

internal fun monitorHostName(remote: Remote?, state: UiState?): String =
    remote?.label?.ifBlank { null } ?: state?.server?.ifBlank { null } ?: "Remote"

// A second tap on the same destination is still a new request.
internal class MonitorRequest(val destination: MonitorDestination, val host: String)

internal class MonitorNote(val text: String)

internal class MonitorOpening {
    var request by mutableStateOf<MonitorRequest?>(null)
        private set
    var note by mutableStateOf<MonitorNote?>(null)
        private set

    fun open(destination: MonitorDestination, host: String, miss: MonitorMiss?): MonitorRequest? {
        note = miss?.let { MonitorNote(it.text(host)) }
        request = if (miss == null) MonitorRequest(destination, host) else null
        return request
    }

    fun finish(request: MonitorRequest, miss: MonitorMiss?): Boolean {
        if (this.request !== request) return false
        this.request = null
        note = miss?.let { MonitorNote(it.text(request.host)) }
        return true
    }

    fun cancel() {
        request = null
        note = null
    }

    fun expire(note: MonitorNote) {
        if (this.note === note) this.note = null
    }
}

internal fun MonitorOpening.open(app: AppController, destination: MonitorDestination) {
    val remote = app.saved.firstOrNull { it.id == destination.hostId }
    val state = remote?.let(app::connectionOf)?.state
    open(destination, monitorHostName(remote, state), destination.precheck(state))
}

@Composable
internal fun RoutedProjectMonitor(app: AppController, window: Window, leaveNotification: () -> Unit, arrive: () -> Unit, close: () -> Unit) {
    // Kept with the monitor: closing it forgets any open, so a later monitor starts none.
    val opening = remember { MonitorOpening() }
    Box(Modifier.fillMaxSize()) {
        ProjectMonitor(app, window, onOpenDestination = { opening.open(app, it) }, close = {
            opening.cancel()
            close()
        })
        MonitorOpeningNote(opening)
    }
    MonitorRoute(app, opening, leaveNotification, arrive)
}

@Composable
private fun MonitorRoute(app: AppController, opening: MonitorOpening, leaveNotification: () -> Unit, arrive: () -> Unit) {
    val request = opening.request ?: return
    val leave by rememberUpdatedState(leaveNotification)
    val shown by rememberUpdatedState(arrive)
    LaunchedEffect(request) {
        val destination = request.destination
        val remote = app.saved.firstOrNull { it.id == destination.hostId }
        val conn = remote?.let(app::connectionOf)
        if (remote == null || conn == null) {
            opening.finish(request, MonitorMiss.RemoteGone)
            return@LaunchedEffect
        }
        fun activate(): Boolean {
            val before = app.active
            app.activate(remote.url)
            if (app.active !== conn) return false
            if (before != null && before !== conn) before.cover.forget()
            return true
        }
        if (conn.parked && !activate()) {
            opening.finish(request, MonitorMiss.RemoteGone)
            return@LaunchedEffect
        }
        leave()
        val end = followMonitorRoute(snapshotFlow {
            val saved = app.saved.firstOrNull { it.id == destination.hostId }
            if (saved == null || app.connectionOf(saved) !== conn) MonitorStep.RemoteGone
            else destination.step(conn.state)
        }) { step ->
            if (opening.request === request) {
                monitorCommand(destination, step, conn.state)?.let { conn.op(it.op, *it.args.toTypedArray()) }
            }
        }
        if (opening.request !== request) return@LaunchedEffect
        val miss = monitorMiss(end) ?: MonitorMiss.RemoteGone.takeUnless { activate() }
        if (opening.finish(request, miss) && miss == null) shown()
    }
}

@Composable
private fun MonitorOpeningNote(opening: MonitorOpening) {
    val request = opening.request
    val note = opening.note
    var slow by remember(request) { mutableStateOf(false) }
    if (request != null) LaunchedEffect(request) {
        delay(MonitorOpeningNoteMs)
        slow = true
    }
    val accessibility = LocalAccessibilityManager.current
    if (note != null) LaunchedEffect(note) {
        // A person who needs more time to read gets it from the accessibility setting, as for an error notice.
        delay(accessibility?.calculateRecommendedTimeoutMillis(4000L, containsText = true) ?: 4000L)
        opening.expire(note)
    }
    val text = note?.text ?: request?.takeIf { slow }?.let {
        if (it.destination.paneId != null) "Opening the pane…" else "Opening the tab…"
    } ?: return
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(VeloTheme.space.s24), contentAlignment = Alignment.BottomCenter) {
        // Made anew for each note, so a screen reader reads a repeated miss again.
        key(note ?: request) { ToastSurface(text, Modifier.widthIn(max = 440.dp)) }
    }
}
