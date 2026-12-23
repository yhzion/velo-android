package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTextField
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One endpoint the programs of a pane listen on, as the core lists it (`Core.panePorts`): the port, the address the
 * server saw it bound to, the loopback host of the remote a forward connects to ([target]: the bind itself, or the
 * loopback of its family for a wildcard), and the program that holds it ("" when none is named for it).
 */
@Serializable
internal data class ListeningPort(val port: Int = 0, val address: String = "", val target: String = "", val process: String = "")

/**
 * The endpoint as the link a tap on `http://<target>:<port>` would make, so that it asks the same question, which
 * shows this target, and uses the same forward. A typed port is [portLink] instead: `localhost` of the remote.
 */
internal val ListeningPort.link: LoopbackLink get() = LoopbackLink("http", if (':' in target) "[$target]" else target, port, "")

/**
 * The core's answer to `panePorts`: the [ports] (at most eight, the first in the server's order) of [total] endpoints,
 * how much of the list to trust ([status] `ok`, `partial` or `unsupported`, as `protocol.PortsAnswer` words it), or
 * why there is no list. [read] is the number the core gave this look at the pane's ports: from the app's question on
 * it follows the pane (#799) and reads the list again on each of its `ports_changed`, each told as [portsChanged]
 * reports. The answer with the greatest [read] is the newest, whichever reached the app last.
 */
@Serializable
internal data class PortsAnswer(
    val status: String = "error", val ports: List<ListeningPort> = emptyList(), val total: Int = 0, val code: String = "", val message: String = "",
    val read: Long = 0,
) {
    val choices: List<ListeningPort> get() = if (status == "ok") ports else emptyList()

    /** The endpoints the answer counts but does not list. */
    val more: Int get() = (total - ports.size).coerceAtLeast(0)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): PortsAnswer =
            text?.let { runCatching { json.decodeFromString<PortsAnswer>(it) }.getOrNull() } ?: PortsAnswer(code = "unreadable")
    }
}

@Serializable
private data class PortsChangedReport(val portsChanged: PortsChanged)

@Serializable
private data class PortsChanged(val block: String, val answer: PortsAnswer)

/**
 * The pane and the list a pane report tells for a pane the app follows (#799): the core read the list again on the
 * pane's `ports_changed`, and it is read as [PortsAnswer.parse] reads the app's own answer. Null for any other report.
 */
internal fun portsChanged(report: String): Pair<String, PortsAnswer>? {
    if (!report.startsWith("{\"portsChanged\":")) return null
    return runCatching { Json.decodeFromString<PortsChangedReport>(report).portsChanged.let { it.block to it.answer } }.getOrNull()
}

/** The dialog's title: its command's words, as a dialog's title has no ellipsis. */
internal const val ForwardPortTitle = "Forward Port"

/** What the dialog says when the server looked at every program of the pane and none listens on a port. */
internal const val NoListeningPortText = "This pane's programs listen on no port."

/** What it says when the server cannot list the ports of this pane. */
internal const val PortsUnsupportedText = "The remote cannot list ports for this pane. Enter a port number instead."

/** What it says when the list may be missing a port. */
internal const val PortsPartialText = "The port list is incomplete. Enter a port number instead."

/** Why the Port field's words are no port. */
internal const val PortRangeText = "Enter a port from 1 to 65535."

/** What the dialog says when the core lists [shown] of [total] endpoints: the ones it leaves out can be typed. */
internal fun portsCut(shown: Int, total: Int): String =
    "This pane's programs listen on $total ports. Velo lists the first $shown: to forward another, type it."

/**
 * What the dialog says above its rows and its field of [answer]: null while the remote has not answered and while it
 * lists every port, and otherwise what the answer says of the pane, or why there is no list ([portsFailure]).
 */
internal fun portsNote(answer: PortsAnswer?): String? = when {
    answer == null -> null
    answer.status == "error" -> portsFailure(answer.code)
    answer.status == "unsupported" -> PortsUnsupportedText
    answer.status != "ok" -> PortsPartialText
    answer.more > 0 -> portsCut(answer.ports.size, answer.total)
    answer.ports.isNotEmpty() -> null
    else -> NoListeningPortText
}

/** What the dialog says when the remote's ports could not be read: the pane is gone, the server is too old, or nothing answered. */
internal fun portsFailure(code: String): String = when (code) {
    "not_found", "UnknownBlock" -> "This pane is gone."
    "NotConnected" -> "The remote is not connected."
    "revision_too_low", "method_not_found" -> "This remote's Rex server is too old to list ports."
    else -> "The remote did not answer."
}

/**
 * The line under a port in the dialog: its program, then the address it is bound to when that is not
 * the remote's own `127.0.0.1`. Null when the server named neither.
 */
internal fun portNote(port: ListeningPort): String? =
    listOf(port.process, port.address.takeIf { it != "127.0.0.1" }).filterNotNull().filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }

/**
 * The port the Port field holds: its words trimmed, when every one of them is a digit and together they
 * name a port of 1 to 65535. Anything else is no port: the field keeps it as it was typed or pasted, and
 * Forward stays off.
 */
internal fun typedPort(typed: String): Int? {
    val words = typed.trim()
    if (words.isEmpty() || words.any { it !in '0'..'9' }) return null
    return words.toIntOrNull()?.takeIf { it in 1..65535 }
}

/**
 * What the Forward Port picker and its question act on: the [link] of their remote they opened on (a count their
 * owner keeps of the links the remote lost), and the pane's [session] and [block]. The remote is the one whose
 * workspace owns them, which keeps them per connection. Nothing retargets them: a pane focused since, another tab
 * or session, is not theirs.
 */
internal data class ForwardTarget(val link: Int, val session: String, val block: String)

/**
 * Whether [this] can still be worked on, with the remote on the link [link] now and showing [state]: connected on
 * the same link, the session still the one shown, and the pane still in one of its tabs. A forward is made through
 * a pane the remote shows, so when any of this goes the picker and its question end.
 */
internal fun ForwardTarget.isCurrent(link: Int, state: UiState): Boolean =
    this.link == link && state.status == "connected" && state.session == session && state.windows.any { block in tabBlocks(it) }

/**
 * The stand-in of the Forward Port picker where a link question is looked for ([linkQuestionOnScreen]): it has no
 * words of its own and is never shown.
 */
internal val PickerOwnsInteraction = LinkQuestion(ForwardPortTitle, "", open = {})

/**
 * The link question on screen, for `UrlOpens`: [question], or the Forward Port picker while it owns the
 * interaction. The picker stands in as a question does, so that a Rex link request meanwhile is answered Busy
 * (`UrlOpens.take`): it opens no second dialog, and its caller is not left without an answer.
 */
internal fun linkQuestionOnScreen(question: LinkQuestion?, picker: ForwardTarget?): LinkQuestion? =
    question ?: if (picker != null) PickerOwnsInteraction else null

/**
 * Carries a port chosen in the Forward Port picker to its page, as a tapped `localhost` link goes
 * ([forwardTap]). Each step first asks the `current` given with the choice whether the pane, its session
 * and the link are still the picker's, and does nothing when they are not: before the question is asked,
 * when the person answers it, and before the page opens. The question is shown through [question] and
 * [ask] as every link question is; [asked] names the one on screen, for its owner to end.
 */
internal class ForwardPortFlow(
    private val link: UrlOpenLink,
    private val remote: () -> String,
    private val question: () -> LinkQuestion?,
    private val ask: (LinkQuestion?) -> Unit,
    private val launch: (String) -> Unit,
) {
    /** The question waiting for the person, and what it is for. */
    class Asked(val target: ForwardTarget, val question: LinkQuestion)

    var asked: Asked? = null
        private set

    fun choose(target: ForwardTarget, port: LoopbackLink, typed: Boolean, current: () -> Boolean) {
        // Before the work.
        if (!current()) return
        forwardTap(
            port, hidden = false, forwards = link.forwards, remote = remote(), source = if (typed) ForwardPortSource.Typed else ForwardPortSource.Listener,
            rexHost = link.rexHost(target.block), declined = { asked = null },
        ) {
            // On confirmation, or at once when a forward of the endpoint exists already.
            asked = null
            if (!current()) return@forwardTap
            link.openForward(target.block, port) { answer ->
                // Before the page opens: a forward that answered after its pane went opens nothing.
                if (!current()) return@openForward
                val failure = forwardFailure(answer, port)
                if (failure != null) link.notice(failure) else launch(port.onPhone(answer.port))
            }
        }?.let { asked = Asked(target, it); ask(it) }
    }

    /** Ends the question that waits, when what it is for has gone. Another question on screen stays. */
    fun abandon() {
        val held = asked ?: return
        asked = null
        if (question() === held.question) ask(null)
    }
}

/**
 * "Forward Port" (#633) for the pane of [target]: one row for each endpoint its programs listen on, read
 * from the remote when the dialog opens ([ports], `HostConnection.panePorts`), and a field for a port that
 * is not listed. While the dialog is open the list follows the pane (#799): the core reads it again on
 * each of its `ports_changed` and it arrives where the first answer did, and the dialog shows the newest.
 * A row, or the field with its Forward, hands its link to [onForward], which sends it the way of a tapped
 * loopback link; nothing is done unless [current] says the pane, its session and the link are still the
 * picker's. What is typed or pasted into the field stays as it came: Forward runs only when it names a
 * port ([typedPort]). [unfollow] ends the following when the dialog goes, so that nothing is asked of the
 * remote for a pane whose ports nobody looks at.
 */
@Composable
internal fun ForwardPortDialog(
    target: ForwardTarget, ports: (block: String, done: (PortsAnswer) -> Unit) -> Unit, current: () -> Boolean, onDismiss: () -> Unit,
    onForward: (port: LoopbackLink, typed: Boolean) -> Unit, unfollow: () -> Unit,
) {
    // Null until the remote answered: the rows and what is said of them follow the answer.
    var answer by remember(target) { mutableStateOf<PortsAnswer?>(null) }
    var typed by retain(target) { mutableStateOf("") }
    val field = remember { FocusRequester() }
    // Before the work: the pane, its session and the link are still the picker's, or the picker closes without asking.
    LaunchedEffect(target) {
        if (!current()) onDismiss() else ports(target.block) { result ->
            if (current()) {
                if (result.code in setOf("not_found", "UnknownBlock", "NotConnected")) onDismiss()
                // The answer of the question, then each list the core read again for the open dialog: a list read
                // before the one shown brings nothing, whichever of the two reached the app last.
                else if (result.read >= (answer?.read ?: 0)) answer = result
            }
        }
    }
    DisposableEffect(target) { onDispose { unfollow() } }
    // With no port to pick, the field is the way on: it takes the keys then, as a dialog's field does on open.
    LaunchedEffect(answer) { if (answer?.choices?.isEmpty() == true) field.requestFocus() }
    val port = typedPort(typed)
    VeloDialog(ForwardPortTitle, onDismiss, confirmText = "Forward", onConfirm = { port?.let { onForward(portLink(it), true) } },
        confirmEnabled = port != null, focusCancel = true, text = portsNote(answer), modifier = Modifier.testTag("forward-port-dialog"),
        tagPrefix = "forward-port", scrimTag = "dialog-scrim") {
        for (listening in answer?.choices.orEmpty()) {
            MenuItem(listening.port.toString(), { onForward(listening.link, false) }, note = portNote(listening),
                modifier = Modifier.testTag("forward-port-row-${listening.target}-${listening.port}"))
        }
        VeloTextField(typed, { typed = it }, Modifier.fillMaxWidth().focusRequester(field), label = "Port",
            error = if (typed.isNotBlank() && port == null) PortRangeText else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { port?.let { onForward(portLink(it), true) } }), tagPrefix = "forward-port-port")
    }
}
