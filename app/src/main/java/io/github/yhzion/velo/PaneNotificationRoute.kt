package io.github.yhzion.velo

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.screenSafeDrawing
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What opening a pane from its notification sends next (`PaneOpen.Step` in `native/src/rex/PaneOpen.zig`); [wire] is its name there. */
internal enum class OpenPaneStep(val wire: String) {
    Wait("wait"), SelectSession("selectSession"), Restore("restore"), SelectWindow("selectWindow"), Unzoom("unzoom"),
    Focus("focus"), Ready("ready"), Gone("gone"),
}

/** A tab of the shown session in [PaneOpenInput]: the block it zooms, its minimized blocks and the blocks it draws. */
@Serializable
internal data class PaneOpenWindow(val id: String, val zoomed: String?, val minimized: List<String>, val blocks: List<String>)

/** The input of [PaneOpenRules.open], in the shape `PaneOpen.open` reads: [target] and the remote's state. */
@Serializable
internal data class PaneOpenInput(
    val target: PaneAddress,
    val connected: Boolean,
    /** The ids of the remote's sessions. */
    val sessions: List<String>,
    /** The session, the tab and the pane the remote shows. */
    val session: String?,
    val window: String?,
    val focused: String?,
    /** The tabs of the shown session. */
    val windows: List<PaneOpenWindow>,
)

/** [PaneOpenInput] for this pane from the remote's [state]. A tab draws its split's blocks, then its floating ones. */
internal fun PaneAddress.openInput(state: UiState) = PaneOpenInput(
    target = this, connected = state.status == "connected", sessions = state.sessions.map { it.id },
    session = state.session, window = state.window, focused = state.focused,
    windows = state.windows.map { tab ->
        PaneOpenWindow(tab.id, tab.zoomed, tab.minimizedBlocks, tab.layout?.blocks().orEmpty() + tab.floating.map { it.block })
    },
)

/** What opening this pane sends next at the remote's [state]: the core's rule. Input it cannot read ends the opening. */
internal fun PaneAddress.openStep(state: UiState, rules: PaneOpenRules): OpenPaneStep =
    rules.open(openInput(state)) ?: OpenPaneStep.Gone

/** A pane opening's rules. The app uses [NativePaneOpenRules]; a JVM test, which cannot load the core, a fake. */
internal interface PaneOpenRules {
    /** What opening a pane does next ([PaneOpenInput]); null for input the core does not read. */
    fun open(input: PaneOpenInput): OpenPaneStep?
}

private val paneOpenJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class PaneOpenOut(val step: String)

/** The text [PaneOpenNative.open] takes for [input] (`wire_samples` in `PaneOpen.zig` holds some, #603). */
internal fun paneOpenRequest(input: PaneOpenInput): String = paneOpenJson.encodeToString(PaneOpenInput.serializer(), input)

/** The step [answer], the text [PaneOpenNative.open] gives, names; null for no answer or one not of its shape. */
internal fun paneOpenStep(answer: String?): OpenPaneStep? {
    val out = answer?.let { runCatching { paneOpenJson.decodeFromString<PaneOpenOut>(it) }.getOrNull() } ?: return null
    return OpenPaneStep.entries.firstOrNull { it.wire == out.step }
}

/** The core's rule (`native/src/rex/PaneOpen.zig`) through [PaneOpenNative]. */
internal object NativePaneOpenRules : PaneOpenRules {
    override fun open(input: PaneOpenInput): OpenPaneStep? = paneOpenStep(PaneOpenNative.open(paneOpenRequest(input)))
}

/** The core's rule for an opening made where none is passed in, as an Activity row's is (#642); a JVM test provides a fake. */
internal val LocalPaneOpenRules = staticCompositionLocalOf<PaneOpenRules> { NativePaneOpenRules }

/** How long an opening has to show and focus its pane before it is given up. */
private const val OPEN_PANE_TIMEOUT_MS = 20_000L

/**
 * Opens [target], a pane of [conn]'s remote, as its notification and its Activity row do (#603, #642): asks the
 * core's rule ([rules]) what to send next at each state of the remote, sends that one thing, and asks again only
 * when the state changes, until the pane is shown and focused, is gone or [OPEN_PANE_TIMEOUT_MS] passed. So a restore
 * is sent once its session is shown and a focus once its tab is: nothing outruns the state. Returns how it ended:
 * [OpenPaneStep.Ready], [OpenPaneStep.Gone] (its session, tab or pane is not there any more), or null at the time's
 * end, and null as well once [stayed] says false: the opening is not wanted any more, and nothing more is sent for
 * the pane. [stayed] is read with each step, before anything would be sent for it. What is sent here is the opening's
 * own step ([HostConnection.openingStep]), no request of the person's.
 */
internal suspend fun openPane(
    target: PaneAddress, conn: HostConnection, rules: PaneOpenRules, stayed: () -> Boolean = { true },
): OpenPaneStep? =
    withTimeoutOrNull(OPEN_PANE_TIMEOUT_MS) {
        snapshotFlow { stayed() to target.openStep(conn.state, rules) }.first { (staying, step) ->
            if (!staying) return@first true
            when (step) {
                OpenPaneStep.Ready, OpenPaneStep.Gone -> return@first true
                OpenPaneStep.SelectSession -> conn.openingStep { conn.selectSession(target.session) }
                OpenPaneStep.Restore -> conn.openingStep {
                    conn.op("restorePane", "session" to target.session, "window" to target.window, "block" to target.block)
                }
                OpenPaneStep.SelectWindow -> conn.openingStep {
                    conn.op("selectWindow", "session" to target.session, "window" to target.window)
                }
                OpenPaneStep.Unzoom -> conn.openingStep {
                    conn.state.windows.firstOrNull { it.id == target.window }?.zoomed?.let { conn.op("unzoom", "block" to it) }
                }
                OpenPaneStep.Focus -> conn.openingStep { conn.op("focus", "block" to target.block) }
                OpenPaneStep.Wait -> Unit
            }
            false
        }.let { (staying, step) -> step.takeIf { staying } }
    }

/** What [PaneNotificationLaunches.token] names ([MainActivity]'s `launchTarget`), decided where the intent was read and kept with it. */
internal enum class LaunchKind(/** What the person opened, as a dialog it waits behind calls it (#1311). */ val said: String) {
    /** A pane notification's token. */
    Pane("notification"),
    /** A home-screen shortcut's address (#545). */
    Shortcut("shortcut"),
    /** The window id a `rex://tab/<window id>` link names (#860). */
    RexTab("link"),
    /** A Rex session or tab share URL (#1055). */
    RexSession("link"),
}

/**
 * Keep the current workspace (including its document picker) until the composer, or the dialog of an upload to a
 * shell's folder (#1311), closes. A home-screen shortcut's
 * address (#545) and the window id of a `rex://tab` link (#860) wait the same way; which of them [token] is
 * ([kind]) is decided where the intent was read and kept with it, so a token is never taken for an address later.
 */
internal class PaneNotificationLaunches {
    var token by mutableStateOf<String?>(null)
        private set
    /** What [token] is; [LaunchKind.Pane] while there is none. */
    var kind by mutableStateOf(LaunchKind.Pane)
        private set
    var generation by mutableIntStateOf(0)
        private set
    var pending by mutableStateOf<String?>(null)
        private set
    /** What [pending] is. */
    var pendingKind = LaunchKind.Pane
        private set
    private var composing = false

    /**
     * Shows [token], of its [kind], at once, as a restored activity does: no new workspace.
     * A recreated activity gives the [generation] it saved too: the gate's saved state is found under it (#555).
     */
    fun restore(token: String?, kind: LaunchKind, generation: Int = this.generation) {
        this.token = token
        this.kind = if (token != null) kind else LaunchKind.Pane
        this.generation = generation
    }

    /** The opening is over: nothing to show. */
    fun clear() {
        token = null
        kind = LaunchKind.Pane
    }

    fun open(token: String, kind: LaunchKind = LaunchKind.Pane) {
        if (composing) {
            pending = token
            pendingKind = kind
        } else {
            restore(token, kind, generation + 1)
        }
    }

    fun draftOpened() { composing = true }

    fun draftClosed() {
        composing = false
        pending?.let { open(it, pendingKind) }
        pending = null
        pendingKind = LaunchKind.Pane
    }

    /**
     * What the activity's `onSaveInstanceState` keeps of the launches into [out]: the target shown and the one waiting
     * behind a draft, each with its kind, the [generation], and the launch the activity's intent brought ([received]).
     */
    fun saveTo(out: Bundle, received: String?) {
        out.putString(TOKEN, token)
        out.putString(KIND, kind.name)
        out.putString(WAITING, pending)
        out.putString(WAITING_KIND, pendingKind.name)
        out.putInt(GENERATION, generation)
        out.putString(RECEIVED, received)
    }

    /**
     * What the activity's `onCreate` shows: the launch its intent brings ([received], of its [receivedKind]), over what
     * the activity before it kept ([saved], [saveTo]). A restored task may be launched
     * by a new notification or shortcut, which opens; an intent the previous activity already took is not opened again,
     * and what it left shows as it was. The generation is restored too: the screens are keyed by it, and a gate's saved
     * state with them (#555). With a draft still open ([drafting], #1312), what was shown under it shows again, and a
     * launch, new or already waiting, waits behind it. A draft that went with the process holds nothing back.
     */
    fun restoreFrom(saved: Bundle?, received: String?, receivedKind: LaunchKind, drafting: Boolean = false) {
        val generation = saved?.getInt(GENERATION) ?: 0
        val brought = received?.takeIf { it != saved?.getString(RECEIVED) }
        val waiting = saved?.getString(WAITING)
        if (drafting) {
            restore(saved?.getString(TOKEN), savedKind(saved, KIND), generation)
            draftOpened()
            if (brought != null) open(brought, receivedKind) else if (waiting != null) open(waiting, savedKind(saved, WAITING_KIND))
        } else if (brought != null) restore(brought, receivedKind, generation + 1)
        else if (waiting != null) restore(waiting, savedKind(saved, WAITING_KIND), generation)
        else restore(saved?.getString(TOKEN), savedKind(saved, KIND), generation)
    }

    /** The kind a restored state kept under [key]; none kept (a launch that ended) is a pane notification's. */
    private fun savedKind(saved: Bundle?, key: String): LaunchKind =
        saved?.getString(key)?.let { name -> LaunchKind.entries.firstOrNull { it.name == name } } ?: LaunchKind.Pane

    private companion object {
        const val TOKEN = "paneNotification"
        const val KIND = "paneNotificationKind"
        const val WAITING = "waitingPaneNotification"
        const val WAITING_KIND = "waitingPaneNotificationKind"
        const val GENERATION = "paneNotificationGeneration"
        const val RECEIVED = "receivedPaneNotification"
    }
}

/** Why a pane notification's opening ended without its pane (#1314). */
internal enum class PaneOpenFailure {
    /** Its session, tab or pane is not there any more, or its remote is not on the phone. */
    Gone,
    /** The remote is not connected. */
    Offline,
    /** The remote is connected, and the pane did not show in time. */
    Late,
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

    // After opening, Workspace keeps its input cleanup but paints a notice if the pane goes away.
    // The window also needs that decision, without recomposing for unrelated pane updates.
    val showWorkspaceNotice by derivedStateOf { !canUsePane() }
}

@Composable
internal fun paneNotificationGate(
    app: AppController, token: String, leave: () -> Unit,
    /** What to send next at each state of the remote: the core's rule. */
    rules: PaneOpenRules = NativePaneOpenRules,
    /** Try Again's dial: the app's, as a shortcut's ([homeShortcutGate]); a test records it. */
    reconnect: (HostConnection) -> Unit = app::reconnect,
): PaneNotificationGate {
    val sub = remember(token) { app.paneAlerts.byToken(token) }
    val remote = app.saved.firstOrNull { it.id == sub?.remote }
    val conn = remote?.let(app::connectionOf)
    var opened by remember(token) { mutableStateOf(false) }
    var failure by remember(token) { mutableStateOf<PaneOpenFailure?>(null) }
    // Counts the tries: Try Again starts the opening anew.
    var attempt by remember(token) { mutableIntStateOf(0) }
    LaunchedEffect(token, conn, attempt) {
        if (conn == null || sub == null) return@LaunchedEffect
        app.activate(remote.url)
        val target = sub.target
        val result = openPane(target, conn, rules)
        opened = result == OpenPaneStep.Ready && target.isOpen(conn.state)
        failure = when {
            opened -> null
            result == OpenPaneStep.Gone -> PaneOpenFailure.Gone
            conn.connected -> PaneOpenFailure.Late
            else -> PaneOpenFailure.Offline
        }
    }
    val opening = failure == null && !opened && conn != null && sub != null
    val ended = failure
    return PaneNotificationGate(opened, opening,
        targetIsOpen = { conn != null && sub != null && app.active === conn && sub.target.isOpen(conn.state) },
        leave = leave,
        // A pane that is gone, and one that went after it opened, keep the plain words ([PaneNotificationNotice]).
        notice = if (conn == null || ended == null || ended == PaneOpenFailure.Gone) null else {
            {
                PaneOpenFailedNotice(ended, remote.label.ifEmpty { "Remote" }, conn.failure?.text, leave) {
                    failure = null
                    attempt++
                    // As a shortcut's Try Again: a remote that is not connected is dialed too.
                    if (!conn.connected) reconnect(conn)
                }
            }
        })
}

/** What the notice says for an opening that can be tried again (#1314), in the shortcut's words ([shortcutNoticeText]). */
internal fun paneOpenFailedText(failure: PaneOpenFailure, remote: String): String =
    if (failure == PaneOpenFailure.Offline) "$remote is not reachable." else "The original pane did not open in time."

/** The notice of an opening that ended for [failure] and may work now (#1314): why, Try Again, and the way out. */
@Composable
private fun PaneOpenFailedNotice(failure: PaneOpenFailure, remote: String, reason: String?, leave: () -> Unit, onRetry: () -> Unit) {
    BackHandler(onBack = leave)
    val c = VeloTheme.surface
    LaunchNotice("pane-open-notice") {
        Text(paneOpenFailedText(failure, remote), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c.text, textAlign = TextAlign.Center)
        if (failure == PaneOpenFailure.Offline && reason != null)
            Text(reason, color = c.secondary, style = VeloTheme.type.caption, textAlign = TextAlign.Center)
        VeloButton("Try Again", onRetry, kind = ButtonKind.Primary, tag = "pane-open-retry")
        VeloButton("Return to workspace", leave, tag = "pane-open-leave")
    }
}

@Composable
internal fun PaneNotificationNotice(gate: PaneNotificationGate) {
    gate.notice?.let { it(); return }
    BackHandler(onBack = gate.leave)
    // Spaced as a dialog's words and buttons are.
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.screenSafeDrawing).padding(VeloTheme.sizes.overlayPadding),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.overlayPadding, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (gate.opening) "Opening the original pane…" else "The original pane is unavailable.",
            // A screen reader hears that the opening ended.
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = VeloTheme.surface.text)
        VeloButton(if (gate.opening) "Cancel" else "Return to workspace", gate.leave)
    }
}
