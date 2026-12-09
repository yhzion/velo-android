package io.github.yhzion.velo.ui

import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationGate
import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.newTabWithArgs
import io.github.yhzion.velo.core.Place
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.remoteRows
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * An action a Rex user asked this phone to perform, other than a link (#803), as the core hands it on once its rules let it
 * through (`Actions.handoff` in `rex/Actions.zig`): the server's [call], the [action], and for `session.select` the [session] to
 * show, for the tab actions the [window] to mark or mute with [unread] or [muted] (null: toggle) and [named], whether the
 * request named the tab (false: the core filled the tab shown in), for `client.tab.new.shell` the [shell], for
 * `client.host.disconnect` the saved host's [host] address (empty: the remote the request came through). The core answers every
 * other request itself, so what arrives here is one the person let Rex ask.
 */
@Serializable
internal data class ActionRequest(
    val call: String,
    val action: String,
    val session: String? = null,
    val window: String? = null,
    val unread: Boolean? = null,
    val muted: Boolean? = null,
    val named: Boolean = false,
    val shell: String? = null,
    val host: String? = null,
) {
    companion object {
        const val SELECT_SESSION = "session.select"
        const val SHOW_KEYBOARD = "client.keyboard.show"
        const val HIDE_KEYBOARD = "client.keyboard.hide"
        const val TAB_UNREAD = "client.tab.unread"
        const val TAB_MUTE = "client.tab.mute"
        const val NAVIGATE_BACK = "client.navigate.back"
        const val NAVIGATE_FORWARD = "client.navigate.forward"
        const val SCROLL_TOP = "client.scroll.top"
        const val SCROLL_BOTTOM = "client.scroll.bottom"
        const val SHELLS_LIST = "client.shells.list"
        const val TAB_NEW_SHELL = "client.tab.new.shell"
        const val HOST_DISCONNECT = "client.host.disconnect"
        private val json = Json { ignoreUnknownKeys = true }

        /** The request in [text], or null when this build cannot read it: an action it does not know, one that misses what it
         *  cannot do without (a session.select without its session, a tab action without its tab, a shell without its shell), or
         *  no call. */
        fun parse(text: String?): ActionRequest? {
            if (text.isNullOrEmpty()) return null
            val request = runCatching { json.decodeFromString<ActionRequest>(text) }.getOrNull() ?: return null
            val known = when (request.action) {
                SELECT_SESSION -> !request.session.isNullOrEmpty()
                TAB_UNREAD, TAB_MUTE -> !request.window.isNullOrEmpty()
                TAB_NEW_SHELL -> !request.shell.isNullOrEmpty()
                SHOW_KEYBOARD, HIDE_KEYBOARD, NAVIGATE_BACK, NAVIGATE_FORWARD, SCROLL_TOP, SCROLL_BOTTOM, SHELLS_LIST, HOST_DISCONNECT -> true
                else -> false
            }
            return if (known) request else null
        }
    }
}

/** How an action ended, by the name the core's rules word for the server (`Actions.Outcome`). */
internal enum class ActionOutcome(val wire: String) {
    Performed("performed"),
    /** Velo is not on the phone's screen, or no workspace is on it to perform the action. */
    Away("away"),
    /** The switch is off ([actionStop]): the core answers such a request itself, and the app looked once more. */
    Off("off"),
    /** The app could not perform it; the answer's detail says why. */
    Failed("failed"),
}

/**
 * Why the app performs nothing for a request the core handed on, before any workspace takes it; null when the workspace takes
 * it. As for a link ([urlOpenStop]): [enabled] is the remote's own switch (Links and questions from Rex, in its details), which
 * the core lets no request through without, and the app does not lean on that alone. [onScreen]: Velo shows a workspace now.
 */
internal fun actionStop(enabled: Boolean, onScreen: Boolean): ActionOutcome? = when {
    !enabled -> ActionOutcome.Off
    !onScreen -> ActionOutcome.Away
    else -> null
}

/** The remote an action came from, as the workspace answers it: [HostConnection.actionLink] in the app. */
internal interface ActionLink {
    /** Answers the request [call]. The core sends one answer for a call and drops the rest. [result] is what a list answers
     *  (`client.shells.list`), which the core puts in the reply's result. */
    fun actionPerformed(call: String, outcome: ActionOutcome, detail: String = "", result: JsonElement? = null)
}

/** What the workspace on screen does with a request the core handed on (#803). */
internal sealed interface ActionStep {
    /** Show the session, as a tap on it in the sidebar does. */
    data class SelectSession(val session: String) : ActionStep
    /** Open ([show]) or close the keyboard of the terminal on screen. */
    data class Keyboard(val show: Boolean) : ActionStep
    /** The tab [window] is marked unread, read, or the other way of what the phone knows ([unread] null). */
    data class Mark(val window: String, val unread: Boolean?) : ActionStep
    /** The tab [window] is muted, unmuted, or the other way of what the phone knows ([muted] null). */
    data class Mute(val window: String, val muted: Boolean?) : ActionStep
    /** A step of the places history, to the place before ([forward] false) or after the one shown. */
    data class Places(val forward: Boolean) : ActionStep
    /** The pane on screen scrolls to its start ([top]) or back to its latest output. */
    data class Scroll(val top: Boolean) : ActionStep
    /** The shells and commands a new tab of the remote can run are answered. */
    data object ListShells : ActionStep
    /** A new tab starts with [shell], one this remote saves; a remote that is not drawn is shown first. */
    data class NewShell(val shell: String) : ActionStep
    /** The saved host at the address [host] is disconnected; empty is the remote the request came through. */
    data class Disconnect(val host: String) : ActionStep
    /** Nothing is done, and the answer says why. */
    data class Answer(val outcome: ActionOutcome, val detail: String) : ActionStep
}

internal const val NO_SUCH_SESSION = "Velo does not have this session on this phone."
internal const val NO_SUCH_TAB = "Velo does not have this tab on this phone."
internal const val NO_TAB_SHOWN = "Velo shows no tab of this remote now. Name the tab's id, or show the remote."
internal const val NO_SUCH_SHELL = "Velo has no shell or command of this remote with this name or value."
internal const val NO_SUCH_HOST = "Velo has no saved host with this address."
internal const val NO_PLACE = "Velo has no place to step to now, or a step is on its way. Ask again once the screen is still."
internal const val NO_PANE = "Velo shows no pane to scroll now. Show one, then ask again."
internal const val ANOTHER_REMOTE = "Velo shows another remote now, so this remote's terminal is not on the phone's screen. Show it in Velo, then ask again."
internal const val NO_TERMINAL = "Velo shows no terminal now, or another window is in front. Show one, then ask again."
internal const val REMOTE_GONE = "Velo cannot show this remote now: it is not saved on this phone, or it is disconnected. Ask again once it is."

/**
 * What [request] asks of the workspace, from what it knows and the core does not: [sessions] are the ids of the sessions the
 * phone lists for the remote, [tabs] the ids of its tabs, [shown] says the remote is the one drawn, and [terminal] that its
 * terminal takes the keyboard now (a pane on screen, no overlay, the window focused). The app looks once more at the session and
 * the tab, as it does at the switch for a link. A session of any remote is shown, as the sidebar shows one of another remote; a
 * tab of any remote is marked or muted by its id, but the tab shown, which the core fills in when the request names none, is the
 * tab on screen only while the phone shows this remote, so it is refused for another; the keyboard and the scroll are only of the
 * remote drawn.
 */
internal fun actionStep(request: ActionRequest, sessions: List<String>, tabs: List<String>, shown: Boolean, terminal: Boolean): ActionStep =
    when (request.action) {
        ActionRequest.SELECT_SESSION -> {
            val session = request.session
            if (session == null || session !in sessions) ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_SESSION)
            else ActionStep.SelectSession(session)
        }
        ActionRequest.TAB_UNREAD, ActionRequest.TAB_MUTE -> {
            val window = request.window
            if (window == null || window !in tabs) ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_TAB)
            else if (!request.named && !shown) ActionStep.Answer(ActionOutcome.Failed, NO_TAB_SHOWN)
            else if (request.action == ActionRequest.TAB_UNREAD) ActionStep.Mark(window, request.unread)
            else ActionStep.Mute(window, request.muted)
        }
        ActionRequest.NAVIGATE_BACK -> ActionStep.Places(forward = false)
        ActionRequest.NAVIGATE_FORWARD -> ActionStep.Places(forward = true)
        ActionRequest.SCROLL_TOP, ActionRequest.SCROLL_BOTTOM -> when {
            !shown -> ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE)
            !terminal -> ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL)
            else -> ActionStep.Scroll(request.action == ActionRequest.SCROLL_TOP)
        }
        ActionRequest.SHELLS_LIST -> ActionStep.ListShells
        ActionRequest.TAB_NEW_SHELL -> ActionStep.NewShell(checkNotNull(request.shell))
        ActionRequest.HOST_DISCONNECT -> ActionStep.Disconnect(request.host.orEmpty())
        else -> when {
            !shown -> ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE)
            !terminal -> ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL)
            else -> ActionStep.Keyboard(request.action == ActionRequest.SHOW_KEYBOARD)
        }
    }

/**
 * Performs, on the workspace on screen, the actions Rex users ask of this phone other than a link (#803, #804), as [actionStep]
 * says. A session is shown as the sidebar shows one ([goToPlace]), then [sessionShown] runs, as a sidebar that covers the panes
 * closes after a tap on one; the keyboard is the one of the workspace's terminal editor ([keyboard]); a place is stepped
 * ([stepPlace]) and the pane on screen scrolled ([scroll]) as the palette's commands do; a tab is marked ([mark]) or muted
 * ([muteTab]) as the tab menu's items do; a tab is started with a saved shell, a remote that is not drawn shown first, as New
 * Tab with… is at the sidebar; a saved host is disconnected as Disconnect at the phone does, the host the request came through
 * answered before its connection closes. Every request is answered once, with what became of it.
 */
internal class RemoteActions(
    private val app: AppController,
    private val notification: PaneNotificationGate?,
    private val keyboard: (show: Boolean) -> Unit,
    private val sessionShown: () -> Unit = {},
    private val stepPlace: (forward: Boolean) -> Boolean = { false },
    private val scroll: (top: Boolean) -> Boolean = { false },
) {
    /**
     * Takes [request] from [conn]. [shown] says [conn] is the remote drawn, and [terminal], read only for that one, that its
     * terminal takes the keyboard now.
     */
    fun take(conn: HostConnection, request: ActionRequest, shown: Boolean, terminal: () -> Boolean) {
        val link = conn.actionLink
        val tabs = conn.state.sessions.flatMap { it.tabs.orEmpty() }.map { it.id } + conn.state.windows.map { it.id }
        when (val step = actionStep(request, conn.state.sessions.map { it.id }, tabs, shown, shown && terminal())) {
            is ActionStep.SelectSession -> if (goToPlace(app, notification, Place(hostKey(conn.url), step.session))) {
                sessionShown()
                link.actionPerformed(request.call, ActionOutcome.Performed)
            } else link.actionPerformed(request.call, ActionOutcome.Failed, REMOTE_GONE)
            is ActionStep.Keyboard -> {
                keyboard(step.show)
                link.actionPerformed(request.call, ActionOutcome.Performed)
            }
            is ActionStep.Mark -> {
                markTab(conn, step.window, step.unread)
                link.actionPerformed(request.call, ActionOutcome.Performed)
            }
            is ActionStep.Mute -> {
                muteTab(conn, step.window, step.muted)
                link.actionPerformed(request.call, ActionOutcome.Performed)
            }
            is ActionStep.Places -> if (stepPlace(step.forward)) link.actionPerformed(request.call, ActionOutcome.Performed)
            else link.actionPerformed(request.call, ActionOutcome.Failed, NO_PLACE)
            is ActionStep.Scroll -> if (scroll(step.top)) link.actionPerformed(request.call, ActionOutcome.Performed)
            else link.actionPerformed(request.call, ActionOutcome.Failed, NO_PANE)
            is ActionStep.ListShells -> link.actionPerformed(request.call, ActionOutcome.Performed,
                result = answerJson.parseToJsonElement(shellsAnswer(starts(conn))))
            is ActionStep.NewShell -> {
                val start = starts(conn).firstOrNull { it.value == step.shell } ?: starts(conn).singleOrNull { it.name == step.shell }
                if (start == null) link.actionPerformed(request.call, ActionOutcome.Failed, NO_SUCH_SHELL)
                else {
                    // A remote that is not drawn is shown first, as New Tab with… is at the sidebar (#804). As every
                    // activation of another remote there does, the pane a notification opened is left first; the
                    // activation wakes a parked connection and keeps the connection the request came through, and
                    // nothing is answered before the tab is asked of it.
                    if (!shown) {
                        notification?.leave?.invoke()
                        app.activate(conn.url)
                    }
                    conn.op("newWindow", *newTabWithArgs(null, start))
                    link.actionPerformed(request.call, ActionOutcome.Performed)
                }
            }
            is ActionStep.Disconnect -> {
                val asking = savedRemote(conn)
                val target = if (step.host.isEmpty()) asking else app.saved.firstOrNull { hostKey(it.url) == hostKey(step.host) }
                if (target == null) link.actionPerformed(request.call, ActionOutcome.Failed, NO_SUCH_HOST)
                else {
                    // The answer rides the connection it closes: the remote the request came through hears before it goes.
                    if (target == asking) link.actionPerformed(request.call, ActionOutcome.Performed)
                    app.disconnectRemote(target.id)
                    if (target != asking) link.actionPerformed(request.call, ActionOutcome.Performed)
                }
            }
            is ActionStep.Answer -> link.actionPerformed(request.call, step.outcome, step.detail)
        }
    }

    /** The saved remote of [conn], whose shells the phone keeps and whose Disconnect answers the request that came through it. */
    private fun savedRemote(conn: HostConnection) = app.saved.firstOrNull { hostKey(it.url) == hostKey(conn.url) }

    /** The shells and commands a new tab of [conn]'s remote can run (#672), as New Tab with… offers them. */
    private fun starts(conn: HostConnection): List<TabStart> = savedRemote(conn)?.let { app.store.tabStarts(it.id) }.orEmpty()

    /** The sidebar's row of the tab [window] of [conn], to mark it as the tab menu does; null when [conn] lists none. */
    private fun tabRow(conn: HostConnection, window: String): TabRow? {
        for (session in conn.state.sessions) for (tab in session.tabs.orEmpty()) if (tab.id == window) return tab.actionRow(session.id)
        return null
    }

    /**
     * Marks the tab [window] of [conn] as the tab menu's Mark as Unread and Mark as Read do: unread, read, or, when
     * [unread] is null, the other way of what the phone knows (an unseen badge is unread, as the tab menu reads it).
     */
    private fun markTab(conn: HostConnection, window: String, unread: Boolean?) {
        val row = tabRow(conn, window) ?: return
        val connected = conn.state.status == "connected"
        when (unread) {
            true -> conn.activityReadState.manual.mark(UnreadTarget(row.session, row.tab))
            false -> conn.activityReadState.markRead(row, connected)
            null -> if (conn.activityReadState.activity(row, connected).badge != null) conn.activityReadState.markRead(row, connected)
            else conn.activityReadState.manual.mark(UnreadTarget(row.session, row.tab))
        }
    }

    /** Mutes or unmutes the tab [window] of [conn] as the tab menu's items do; null [muted] takes the mute's other way. */
    private fun muteTab(conn: HostConnection, window: String, muted: Boolean?) {
        val mutedTabs = conn.store.mutedTabs
        mutedTabs.setMuted(conn.url, window, muted ?: !mutedTabs.isMuted(conn.url, window))
    }
}

/** What `client.shells.list` is answered with: the entries of the remote's saved list, as New Tab with… names them. */
@Serializable
private data class ShellsAnswer(val shells: List<ShellAnswer>)

/** One shell, or command, a new tab can run: its name, its kind (`shell` or `command`) and its value. */
@Serializable
private data class ShellAnswer(val name: String, val kind: String, val value: String)

private val answerJson = Json

/** The [starts] as the reply's result holds them. */
internal fun shellsAnswer(starts: List<TabStart>): String = answerJson.encodeToString(
    ShellsAnswer.serializer(),
    ShellsAnswer(starts.map { ShellAnswer(it.name, it.kind.name.lowercase(), it.value) }),
)
