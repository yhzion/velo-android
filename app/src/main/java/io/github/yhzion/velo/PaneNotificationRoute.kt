package io.github.yhzion.velo

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.screenSafeDrawing
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal enum class OpenPaneStep { Wait, SelectSession, Restore, SelectWindow, Unzoom, Focus, Ready, Gone }

internal fun PaneAddress.openStep(state: UiState): OpenPaneStep {
    if (state.status != "connected") return OpenPaneStep.Wait
    if (state.sessions.none { it.id == session }) return OpenPaneStep.Gone
    if (state.session != session) return OpenPaneStep.SelectSession
    // The shown session without its tabs is selected again, as a home-screen shortcut's Try Again does: the core
    // asks for them unless they are on their way (its attach answer, a view request, a reconnect's), and asks
    // nothing then (#558, #600). The step stays the same while they come, so it is taken once.
    if (state.windows.isEmpty()) return OpenPaneStep.SelectSession
    val tab = state.windows.firstOrNull { it.id == window } ?: return OpenPaneStep.Gone
    if (block in tab.minimizedBlocks) return OpenPaneStep.Restore
    if (!isPresent(state)) return OpenPaneStep.Gone
    if (state.window != window) return OpenPaneStep.SelectWindow
    val zoom = tab.zoomed
    if (zoom != null && zoom != block) return OpenPaneStep.Unzoom
    return if (state.focused == block) OpenPaneStep.Ready else OpenPaneStep.Focus
}

/**
 * Keep the current workspace (including its document picker) until the composer closes. A home-screen shortcut's
 * address (#545) waits the same way; whether [token] is one ([shortcut]) is decided where the intent was read and
 * kept with it, so a token is never taken for an address later.
 */
internal class PaneNotificationLaunches {
    var token by mutableStateOf<String?>(null)
        private set
    /** [token] is a home-screen shortcut's address, not a pane notification's token. */
    var shortcut by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set
    var pending by mutableStateOf<String?>(null)
        private set
    /** [pending] is a home-screen shortcut's address. */
    var pendingShortcut = false
        private set
    private var composing = false

    /**
     * Shows [token] (a shortcut's address when [shortcut]) at once, as a restored activity does: no new workspace.
     * A recreated activity gives the [generation] it saved too: the gate's saved state is found under it (#555).
     */
    fun restore(token: String?, shortcut: Boolean, generation: Int = this.generation) {
        this.token = token
        this.shortcut = token != null && shortcut
        this.generation = generation
    }

    /** The opening is over: nothing to show. */
    fun clear() {
        token = null
        shortcut = false
    }

    fun open(token: String, shortcut: Boolean = false) {
        if (composing) {
            pending = token
            pendingShortcut = shortcut
        } else {
            restore(token, shortcut, generation + 1)
        }
    }

    fun draftOpened() { composing = true }

    fun draftClosed() {
        composing = false
        pending?.let { open(it, pendingShortcut) }
        pending = null
        pendingShortcut = false
    }

    /**
     * What the activity's `onSaveInstanceState` keeps of the launches into [out]: the target shown, or the one waiting
     * behind a draft, with its kind and the [generation], and the launch the activity's intent brought ([received]).
     */
    fun saveTo(out: Bundle, received: String?) {
        val waiting = pending
        out.putString(TOKEN, waiting ?: token)
        out.putBoolean(SHORTCUT, if (waiting != null) pendingShortcut else shortcut)
        out.putInt(GENERATION, generation)
        out.putString(RECEIVED, received)
    }

    /**
     * What the activity's `onCreate` shows: the launch its intent brings ([received], a shortcut's address when
     * [receivedShortcut]), over what the activity before it kept ([saved], [saveTo]). A restored task may be launched
     * by a new notification or shortcut, which opens; an intent the previous activity already took is not opened again,
     * and what it left shows as it was. The generation is restored too: the screens are keyed by it, and a gate's saved
     * state with them (#555).
     */
    fun restoreFrom(saved: Bundle?, received: String?, receivedShortcut: Boolean) {
        val generation = saved?.getInt(GENERATION) ?: 0
        if (received != null && received != saved?.getString(RECEIVED)) restore(received, receivedShortcut, generation + 1)
        else restore(saved?.getString(TOKEN), saved?.getBoolean(SHORTCUT) == true, generation)
    }

    private companion object {
        const val TOKEN = "paneNotification"
        const val SHORTCUT = "paneNotificationShortcut"
        const val GENERATION = "paneNotificationGeneration"
        const val RECEIVED = "receivedPaneNotification"
    }
}

internal class PaneNotificationGate(
    val opened: Boolean,
    val opening: Boolean,
    private val targetIsOpen: () -> Boolean,
    val leave: () -> Unit,
    /** What the notice shows in place of the pane's words: a home-screen shortcut's ([homeShortcutGate], #545). */
    val notice: (@Composable () -> Unit)? = null,
) {
    fun canUsePane() = opened && targetIsOpen()
}

@Composable
internal fun paneNotificationGate(app: AppController, token: String, leave: () -> Unit): PaneNotificationGate {
    val sub = remember(token) { app.paneAlerts.byToken(token) }
    val remote = app.saved.firstOrNull { it.id == sub?.remote }
    val conn = remote?.let(app::connectionOf)
    var opened by remember(token) { mutableStateOf(false) }
    var failed by remember(token) { mutableStateOf(false) }
    LaunchedEffect(token, conn) {
        if (conn == null || sub == null) return@LaunchedEffect
        app.activate(remote.url)
        val target = sub.target
        val result = withTimeoutOrNull(20_000) {
            snapshotFlow { target.openStep(conn.state) }.first { step ->
                when (step) {
                    OpenPaneStep.Ready, OpenPaneStep.Gone -> return@first true
                    OpenPaneStep.SelectSession -> conn.selectSession(target.session)
                    OpenPaneStep.Restore -> conn.op("restorePane", "session" to target.session,
                        "window" to target.window, "block" to target.block)
                    OpenPaneStep.SelectWindow -> conn.op("selectWindow", "session" to target.session, "window" to target.window)
                    OpenPaneStep.Unzoom -> conn.state.windows.firstOrNull { it.id == target.window }?.zoomed?.let {
                        conn.op("unzoom", "block" to it)
                    }
                    OpenPaneStep.Focus -> conn.op("focus", "block" to target.block)
                    OpenPaneStep.Wait -> Unit
                }
                false
            }
        }
        opened = result == OpenPaneStep.Ready && target.isOpen(conn.state)
        failed = !opened
    }
    return PaneNotificationGate(opened, !failed && !opened && conn != null && sub != null,
        targetIsOpen = { conn != null && sub != null && app.active === conn && sub.target.isOpen(conn.state) },
        leave = leave)
}

@Composable
internal fun PaneNotificationNotice(gate: PaneNotificationGate) {
    gate.notice?.let { it(); return }
    BackHandler(onBack = gate.leave)
    // Spaced as a dialog's words and buttons are.
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.screenSafeDrawing).padding(VeloTheme.sizes.overlayPadding),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.overlayPadding, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (gate.opening) "Opening the original pane…" else "The original pane is unavailable.", color = VeloTheme.surface.text)
        VeloButton(if (gate.opening) "Cancel" else "Return to workspace", gate.leave)
    }
}
