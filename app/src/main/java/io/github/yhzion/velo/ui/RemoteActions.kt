package io.github.yhzion.velo.ui

import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationGate
import io.github.yhzion.velo.core.Place
import io.github.yhzion.velo.core.hostKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * An action a Rex user asked this phone to perform, other than a link (#803), as the core hands it on once its rules let it
 * through (`Actions.handoff` in `rex/Actions.zig`): the server's [call], the [action], and for `session.select` the [session] to
 * show, by its id. The core answers every other request itself, so what arrives here is one the person let Rex ask.
 */
@Serializable
internal data class ActionRequest(val call: String, val action: String, val session: String? = null) {
    companion object {
        const val SELECT_SESSION = "session.select"
        const val SHOW_KEYBOARD = "client.keyboard.show"
        const val HIDE_KEYBOARD = "client.keyboard.hide"
        private val json = Json { ignoreUnknownKeys = true }

        /** The request in [text], or null when this build cannot read it: an action it does not know, a session.select without its session, or no call. */
        fun parse(text: String?): ActionRequest? {
            if (text.isNullOrEmpty()) return null
            val request = runCatching { json.decodeFromString<ActionRequest>(text) }.getOrNull() ?: return null
            val known = when (request.action) {
                SELECT_SESSION -> !request.session.isNullOrEmpty()
                SHOW_KEYBOARD, HIDE_KEYBOARD -> true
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
    /** Answers the request [call]. The core sends one answer for a call and drops the rest. */
    fun actionPerformed(call: String, outcome: ActionOutcome, detail: String = "")
}

/** What the workspace on screen does with a request the core handed on (#803). */
internal sealed interface ActionStep {
    /** Show the session, as a tap on it in the sidebar does. */
    data class SelectSession(val session: String) : ActionStep
    /** Open ([show]) or close the keyboard of the terminal on screen. */
    data class Keyboard(val show: Boolean) : ActionStep
    /** Nothing is done, and the answer says why. */
    data class Answer(val outcome: ActionOutcome, val detail: String) : ActionStep
}

internal const val NO_SUCH_SESSION = "Velo does not have this session on this phone."
internal const val ANOTHER_REMOTE = "Velo shows another remote now, so this remote's terminal is not on the phone's screen. Show it in Velo, then ask again."
internal const val NO_TERMINAL = "Velo shows no terminal now, or another window is in front. Show one, then ask again."
internal const val REMOTE_GONE = "Velo cannot show this remote now: it is not saved on this phone, or it is disconnected. Ask again once it is."

/**
 * What [request] asks of the workspace, from what it knows and the core does not: [sessions] are the ids of the sessions the
 * phone lists for the remote, [shown] says the remote is the one drawn, and [terminal] that its terminal takes the keyboard now
 * (a pane on screen, no overlay, the window focused). The app looks once more at the session, as it does at the switch for a
 * link. A session of any remote is shown, as the sidebar shows one of another remote; the keyboard is only of the remote drawn.
 */
internal fun actionStep(request: ActionRequest, sessions: List<String>, shown: Boolean, terminal: Boolean): ActionStep = when (request.action) {
    ActionRequest.SELECT_SESSION -> {
        val session = request.session
        if (session == null || session !in sessions) ActionStep.Answer(ActionOutcome.Failed, NO_SUCH_SESSION)
        else ActionStep.SelectSession(session)
    }
    else -> when {
        !shown -> ActionStep.Answer(ActionOutcome.Failed, ANOTHER_REMOTE)
        !terminal -> ActionStep.Answer(ActionOutcome.Failed, NO_TERMINAL)
        else -> ActionStep.Keyboard(request.action == ActionRequest.SHOW_KEYBOARD)
    }
}

/**
 * Performs, on the workspace on screen, the actions Rex users ask of this phone other than a link (#803), as [actionStep] says.
 * A session is shown as the sidebar shows one ([goToPlace]), then [sessionShown] runs, as a sidebar that covers the panes
 * closes after a tap on one; the keyboard is the one of the workspace's terminal editor ([keyboard]). Every request is
 * answered once, with what became of it.
 */
internal class RemoteActions(
    private val app: AppController,
    private val notification: PaneNotificationGate?,
    private val keyboard: (show: Boolean) -> Unit,
    private val sessionShown: () -> Unit = {},
) {
    /**
     * Takes [request] from [conn]. [shown] says [conn] is the remote drawn, and [terminal], read only for that one, that its
     * terminal takes the keyboard now.
     */
    fun take(conn: HostConnection, request: ActionRequest, shown: Boolean, terminal: () -> Boolean) {
        val link = conn.actionLink
        when (val step = actionStep(request, conn.state.sessions.map { it.id }, shown, shown && terminal())) {
            is ActionStep.SelectSession -> if (goToPlace(app, notification, Place(hostKey(conn.url), step.session))) {
                sessionShown()
                link.actionPerformed(request.call, ActionOutcome.Performed)
            } else link.actionPerformed(request.call, ActionOutcome.Failed, REMOTE_GONE)
            is ActionStep.Keyboard -> {
                keyboard(step.show)
                link.actionPerformed(request.call, ActionOutcome.Performed)
            }
            is ActionStep.Answer -> link.actionPerformed(request.call, step.outcome, step.detail)
        }
    }
}
