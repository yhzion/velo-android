package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A link a Rex user asked this phone to open (`client.url.open`, as `rex open` sends it, #546), as
 * the core hands it on once its rules let it through (`UrlOpen.handoff` in `rex/UrlOpen.zig`):
 * the server's [call], the [url], for a link to the remote's own loopback its parts
 * ([loopback]) with the pane the forward is made through ([block]), for a `file:` link the
 * [file] with the pane its download goes through, and for a `mailto:` link [mail] (#791). The
 * core answers every other request itself, so what arrives here is a link the person let Rex open.
 *
 * [rexHost] is the machine whose loopback the link names, as [io.github.yhzion.velo.core.BlockInfo.rexHost] has it:
 * that of the pane that asked (#1330). [block] can be another pane, on another machine, when the phone does not show
 * the one that asked, so its own machine says nothing of the link's.
 */
@Serializable
internal data class UrlOpenRequest(
    val call: String, val url: String, val loopback: Loopback? = null, val block: String = "",
    val file: RemoteFile? = null, val mail: Boolean = false,
    val callback: Callback? = null, val rexHost: String? = null,
) {
    @Serializable
    data class Loopback(val scheme: String, val host: String, val port: Int, val rest: String = "")

    @Serializable
    data class Callback(val port: Int, val host: String, val address: String = "", val pid: Long? = null)

    /** A file of the remote that a `file:` link names: its [path], decoded, as the remote is asked for it. */
    @Serializable
    data class RemoteFile(val path: String)

    /** The link to forward first; null for a web link, which the phone opens as written. */
    val link: LoopbackLink? get() = loopback?.let { LoopbackLink(it.scheme, it.host, it.port, it.rest) }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): UrlOpenRequest? =
            if (text.isNullOrEmpty()) null else runCatching { json.decodeFromString<UrlOpenRequest>(text) }.getOrNull()
    }
}

/** How a request ended, by the name the core's rules word for the server (`UrlOpen.Outcome`). */
internal enum class UrlOpenOutcome(val wire: String) {
    Opened("opened"),
    /** The person answered the question with Cancel. */
    Declined("declined"),
    /** Velo, or the remote the link is forwarded from, is not on the phone's screen, or left it under the question. */
    Away("away"),
    /** Another link question is on screen: it is not replaced under the person's finger. */
    Busy("busy"),
    /** The switch is off ([urlOpenStop]): the core answers such a request itself, and the app looked once more. */
    Off("off"),
    NoApp("no_app"),
    Blocked("blocked"),
    ForwardFailed("forward_failed"),
    /** The file was not downloaded, or its copy did not open; [UrlOpenLink.urlOpened]'s detail says why. */
    DownloadFailed("download_failed"),
    /** The remote has no file at the link's path, or its server cannot send it. */
    NoFile("no_file"),
}

internal fun LinkLaunch.outcome(): UrlOpenOutcome = when (this) {
    LinkLaunch.Opened -> UrlOpenOutcome.Opened
    LinkLaunch.NoApp -> UrlOpenOutcome.NoApp
    LinkLaunch.Refused -> UrlOpenOutcome.Blocked
}

/** The answer for a request whose file was opened, as [launchTerminalLink]'s is for a link; [second] is the detail, the notice's words. */
internal fun FileOpen.answer(): Pair<UrlOpenOutcome, String> = when (this) {
    is FileOpen.Launched -> how.outcome() to ""
    FileOpen.NoFile -> UrlOpenOutcome.NoFile to ""
    FileOpen.Replaced -> UrlOpenOutcome.Busy to ""
    FileOpen.Declined -> UrlOpenOutcome.Declined to ""
    is FileOpen.Failed -> UrlOpenOutcome.DownloadFailed to why
}

/**
 * Opens a file of the remote for a request of Rex, as a tap on a file link does ([RemoteFileOpener.open]):
 * the workspace gives [UrlOpens] the process's opener with the remote on screen.
 */
internal fun interface RexFileOpener {
    /**
     * Downloads the file at [path] through the pane [block] and opens the copy. [why] is the first sentence of
     * the question before an app package opens; [done] hears how the opening ended.
     */
    fun open(block: String, path: String, why: String, done: (FileOpen) -> Unit)
}

/**
 * Why the app opens nothing for a request the core handed on, before any screen takes it; null when the
 * workspace takes it. [enabled] is the remote's own switch (Links and questions from Rex, in its details): the core
 * lets no request through with it off, and the app does not lean on that alone. [onScreen]: Velo shows a
 * workspace now.
 */
internal fun urlOpenStop(enabled: Boolean, onScreen: Boolean): UrlOpenOutcome? = when {
    !enabled -> UrlOpenOutcome.Off
    !onScreen -> UrlOpenOutcome.Away
    else -> null
}

/** The remote a request came from, as [UrlOpens] uses it: [io.github.yhzion.velo.HostConnection.urlOpenLink] in the app. */
internal interface UrlOpenLink {
    /** The remote's ports forwarded to the phone now. */
    val forwards: List<ForwardInfo>

    /** The other host of the remote's server that the pane [block] runs on, as [io.github.yhzion.velo.core.BlockInfo.rexHost] says. */
    fun rexHost(block: String): String? = null

    /** Forwards the port of [link] on the machine of the pane [block]; [done] hears where the phone reaches it. */
    fun openForward(block: String, link: LoopbackLink, done: (ForwardAnswer) -> Unit)

    /** [openForward] for a link Rex asked for: the port is one of the machine [rexHost] ([UrlOpenRequest.rexHost]), whichever one [block] runs on. */
    fun openRequested(block: String, rexHost: String?, link: LoopbackLink, done: (ForwardAnswer) -> Unit)

    fun callbackReady(call: String): Boolean = false
    fun openCallback(call: String, block: String, callback: UrlOpenRequest.Callback, done: (ForwardAnswer) -> Unit) =
        done(ForwardAnswer(code = "NotConnected"))
    fun closeCallback(block: String) {}

    /** Answers the request [call]. The core sends one answer for a call and drops the rest. */
    fun urlOpened(call: String, outcome: UrlOpenOutcome, detail: String = "")

    /** Tells the person at the phone why a link did not open. */
    fun notice(text: String)
}

/**
 * Where a link came from, for a question about it: Rex on [remote] asked for it, as a tap's question says a program
 * printed it. [what] is `link` or `file`.
 */
internal fun rexAsked(remote: String, what: String = "link"): String = "Rex on $remote asked Velo to open this $what."

/** The question before a mail link a Rex user on [remote] asked for opens another app: worded as one a program printed is ([linkQuestionTitle]). */
internal const val MAIL_QUESTION_TITLE = "Open mail link?"

/** The link (cut after [LINK_QUESTION_CHARS]) and where it came from; the mail app on this phone opens it. */
internal fun mailQuestionText(uri: String, remote: String): String =
    "${cutForQuestion(uri)}\n\n${rexAsked(remote)} It opens another app on this phone."

/** The question before a file a Rex user on [remote] asked for is downloaded: worded as one a program set a link to is ([HIDDEN_FILE_TITLE]). */
internal const val FILE_QUESTION_TITLE = "Open file?"

/**
 * The file's [path] on the remote named [remote] (cut after [LINK_QUESTION_CHARS]), and what Open does. [rexHost] is
 * the machine of the pane the file is downloaded through ([machineName]).
 */
internal fun fileQuestionText(path: String, remote: String, rexHost: String? = null): String =
    "${cutForQuestion(path)}\n\n${rexAsked(remote, "file")} Velo downloads it from ${machineName(remote, rexHost)} and opens it on this phone."

/**
 * Opens the links Rex users ask one workspace for. A web link goes to the phone's app for it at once. A link
 * to the remote's loopback is forwarded first through [forwardTap], which asks the person before
 * it makes a new forward, as a tap on such a link in the terminal does. A mail link, which brings the mail app
 * to the front, asks first too (#791), and so does a file of the remote: Open runs the same download as a tap
 * on such a link, through [files].
 *
 * [question] reads the link question on screen and [ask] shows one, or takes it away with null. [fileDialog]
 * reads the workspace's own dialogs of a file: the question before an app package and a download's dialog.
 * They are questions too: a request that comes over one is answered `busy`, so that its question is not put
 * over the one the person may be about to answer, and a download that ends does not replace a question
 * ([RemoteFileOpener.ask], #791).
 */
internal class UrlOpens(
    private val question: () -> LinkQuestion?, private val ask: (LinkQuestion?) -> Unit,
    private val files: RexFileOpener,
    private val fileDialog: () -> Boolean = { false },
    private val callbackOnScreen: () -> Boolean = { true },
) {
    /** The question of the request [call], with its remote, while it waits for the person. */
    private class Waiting(val conn: UrlOpenLink, val call: String, val asked: LinkQuestion, val callback: Boolean = false)

    private var waiting: Waiting? = null
    private var openingCallback: Waiting? = null

    /**
     * Whether a question the person may be about to answer is on screen: a link's, the one before an app package,
     * or a download's dialog. A request that comes then is answered `busy`: a download that ends under its question
     * would else replace it ([RemoteFileOpener.ask]).
     */
    private fun questionOnScreen(): Boolean = question() != null || fileDialog()

    /**
     * Takes [request] from [conn], the remote named [remote]. [shown] says [conn] is the remote on
     * screen: only its ports are forwarded, its panes are where the person sees the question, and only
     * through them a file is downloaded. [launch] opens a link on the phone, as a tap on one in the terminal does.
     */
    fun take(conn: UrlOpenLink, request: UrlOpenRequest, shown: Boolean, remote: String, launch: (String) -> LinkLaunch) {
        expireStaleCallback()
        request.callback?.let { return takeCallback(conn, request, it, shown, remote, callbackOnScreen, launch) }
        request.file?.let { return takeFile(conn, request, it, shown, remote) }
        if (request.mail) return takeMail(conn, request, shown, remote, launch)
        val link = request.link ?: return conn.urlOpened(request.call, launch(request.url).outcome())
        if (!shown) return conn.urlOpened(request.call, UrlOpenOutcome.Away)
        // A question is never swapped for another while the person may be about to answer it.
        if (questionOnScreen()) return conn.urlOpened(request.call, UrlOpenOutcome.Busy)
        val asked = forwardTap(link, hidden = false, conn.forwards, remote, asked = true, rexHost = request.rexHost, declined = {
            waiting = null
            conn.urlOpened(request.call, UrlOpenOutcome.Declined)
        }) {
            waiting = null
            conn.openRequested(request.block, request.rexHost, link) { answer ->
                val failure = forwardFailure(answer, link)
                if (failure != null) {
                    conn.notice(failure)
                    conn.urlOpened(request.call, UrlOpenOutcome.ForwardFailed, failure)
                } else conn.urlOpened(request.call, launch(link.onPhone(answer.port)).outcome())
            }
        } ?: return
        waiting = Waiting(conn, request.call, asked)
        ask(asked)
    }

    private fun takeCallback(conn: UrlOpenLink, request: UrlOpenRequest, callback: UrlOpenRequest.Callback, shown: Boolean,
                             remote: String, current: () -> Boolean, launch: (String) -> LinkLaunch) {
        if (!shown || !current() || !conn.callbackReady(request.call)) return conn.urlOpened(request.call, UrlOpenOutcome.Away)
        if (questionOnScreen() || openingCallback != null) return conn.urlOpened(request.call, UrlOpenOutcome.Busy)
        val site = runCatching {
            val uri = java.net.URI(request.url)
            if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) null
            else uri.rawAuthority?.takeIf { it.isNotEmpty() && uri.rawUserInfo == null }?.let { "${uri.scheme}://$it" }
        }.getOrNull() ?: return conn.urlOpened(request.call, UrlOpenOutcome.Blocked)
        val text = "$remote asked to open this sign-in page:\n\n$site\n\nVelo will temporarily forward callback port ${callback.port}."
        lateinit var held: Waiting
        val asked = LinkQuestion("Open sign-in page?", text, confirm = "Forward and open", dismissed = {
            if (waiting === held) {
                waiting = null
                conn.urlOpened(request.call, UrlOpenOutcome.Declined)
            }
        }) open@{
            if (waiting !== held) return@open
            waiting = null
            if (!current() || !conn.callbackReady(request.call)) return@open conn.urlOpened(request.call, UrlOpenOutcome.Away)
            openingCallback = held
            conn.openCallback(request.call, request.block, callback) answer@{ answer ->
                if (openingCallback !== held) {
                    answer.block?.let(conn::closeCallback)
                    return@answer
                }
                openingCallback = null
                if (!current() || !conn.callbackReady(request.call)) {
                    answer.block?.let(conn::closeCallback)
                    return@answer conn.urlOpened(request.call, UrlOpenOutcome.Away)
                }
                if (answer.status != "ok" || answer.port != callback.port || answer.block.isNullOrEmpty()) {
                    answer.block?.let(conn::closeCallback)
                    val message = when (answer.code) {
                        "CallbackPortUnavailable" -> "Port ${callback.port} is not available on this phone."
                        "ListenerUnavailable" -> "The sign-in program is no longer listening on the remote."
                        // The core's own words: which machine it was, and that no port of it came (#1330).
                        "OtherHost" -> answer.message
                        else -> "Velo couldn't forward the sign-in port."
                    }
                    conn.notice(message)
                    return@answer conn.urlOpened(request.call, UrlOpenOutcome.ForwardFailed, message)
                }
                val outcome = launch(request.url).outcome()
                if (outcome != UrlOpenOutcome.Opened) conn.closeCallback(answer.block)
                conn.urlOpened(request.call, outcome)
            }
        }
        held = Waiting(conn, request.call, asked, callback = true)
        waiting = held
        ask(asked)
    }

    /** Uses the core's deadline and caller status rather than starting a new timer on display. */
    fun expireStaleCallback(asked: LinkQuestion? = null): Boolean {
        val held = waiting?.takeIf { it.callback } ?: openingCallback ?: return false
        if (asked != null && held.asked !== asked) return false
        if (callbackOnScreen() && held.conn.callbackReady(held.call)) return true
        expireCallback(held.asked)
        return false
    }

    /** Dismiss only this consent prompt when the activity leaves or the CLI stops waiting. */
    fun expireCallback(asked: LinkQuestion? = null) {
        val held = waiting?.takeIf { it.callback } ?: openingCallback ?: return
        if (asked != null && held.asked !== asked) return
        if (waiting === held) waiting = null
        if (openingCallback === held) openingCallback = null
        if (question() === held.asked) ask(null)
        held.conn.urlOpened(held.call, UrlOpenOutcome.Away)
    }

    /**
     * A file of the remote (#791): another app comes to the front with the copy, so the person is asked first.
     * Open runs the same download as a tap on such a link, with its question before a risky type, and how that
     * ended answers the request, as a forward's answer does after Forward.
     */
    private fun takeFile(conn: UrlOpenLink, request: UrlOpenRequest, file: UrlOpenRequest.RemoteFile, shown: Boolean, remote: String) {
        val asked = LinkQuestion(FILE_QUESTION_TITLE, fileQuestionText(file.path, remote, conn.rexHost(request.block)), dismissed = {
            waiting = null
            conn.urlOpened(request.call, UrlOpenOutcome.Declined)
        }) {
            waiting = null
            files.open(request.block, file.path, rexAsked(remote, "file")) { opened ->
                val (outcome, detail) = opened.answer()
                conn.urlOpened(request.call, outcome, detail)
            }
        }
        show(conn, request.call, shown, asked)
    }

    /** A mail link (#791): the mail app comes to the front, so the person is asked first; Open opens it as a tap on one does. */
    private fun takeMail(conn: UrlOpenLink, request: UrlOpenRequest, shown: Boolean, remote: String, launch: (String) -> LinkLaunch) {
        val asked = LinkQuestion(MAIL_QUESTION_TITLE, mailQuestionText(request.url, remote), dismissed = {
            waiting = null
            conn.urlOpened(request.call, UrlOpenOutcome.Declined)
        }) {
            waiting = null
            conn.urlOpened(request.call, launch(request.url).outcome())
        }
        show(conn, request.call, shown, asked)
    }

    /**
     * The question [asked] of the request [call] from [conn]: shown where the remote's panes are ([shown]), and
     * while no other question is on screen. Its `open` and `dismissed` end the request themselves.
     */
    private fun show(conn: UrlOpenLink, call: String, shown: Boolean, asked: LinkQuestion) {
        if (!shown) return conn.urlOpened(call, UrlOpenOutcome.Away)
        // A question is never swapped for another while the person may be about to answer it.
        if (questionOnScreen()) return conn.urlOpened(call, UrlOpenOutcome.Busy)
        waiting = Waiting(conn, call, asked)
        ask(asked)
    }

    /**
     * [conn] lost its remote: the server answered for it, and no forward can be made. The question
     * of its request goes without an answer; one the person raised with a tap stays.
     */
    fun linkLost(conn: UrlOpenLink) {
        if (openingCallback?.conn === conn) openingCallback = null
        val held = waiting ?: return
        if (held.conn !== conn) return
        waiting = null
        if (question() === held.asked) ask(null)
    }

    /**
     * The workspace leaves the screen, as when the phone turns to another remote: the question of a
     * request goes with it, and nobody can answer it now. The request is answered, since its remote is
     * still there and its caller would wait its ten seconds out, with the requests behind it.
     */
    fun left() {
        expireCallback()
        val held = waiting ?: return
        waiting = null
        if (question() === held.asked) ask(null)
        held.conn.urlOpened(held.call, UrlOpenOutcome.Away)
    }
}
