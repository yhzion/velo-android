package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.toSaved
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URISyntaxException

/**
 * A web link to the remote's own loopback, such as the `http://localhost:5173/` a development
 * server prints (#226). The remote's tunnel block connects to [remoteHost]:[port], and the phone
 * opens the link at the port it listens on ([onPhone]). [host] is the link's, with an IPv6
 * address in brackets; [rest] is its path, query and fragment as written.
 */
internal data class LoopbackLink(val scheme: String, val host: String, val port: Int, val rest: String) {
    val remoteHost: String get() = host.removePrefix("[").removeSuffix("]")

    /** The link as the person reads it, for messages. */
    val label: String get() = "$host:$port"

    /** The whole link, with its port written out, for the question that shows where it goes. */
    val url: String get() = "$scheme://$host:$port$rest"

    /**
     * The link as the phone opens it: the forward listens on the phone's `127.0.0.1:`[localPort].
     * A `localhost` name stays, so the page's origin, and the cookies and OAuth callbacks tied to
     * it, are the remote's when the port is the same.
     */
    fun onPhone(localPort: Int): String = "$scheme://${phoneHost()}:$localPort$rest"

    private fun phoneHost(): String = when {
        host == "localhost" || host.endsWith(".localhost") -> host
        host.startsWith("127.") -> "127.0.0.1"
        // [::1] and 0.0.0.0: the phone listens on IPv4 only.
        else -> "localhost"
    }
}

/** [url] as a [LoopbackLink]; null for another host, a scheme other than http(s), or no port. */
internal fun loopbackLink(url: String): LoopbackLink? {
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    val schemePort = when (scheme) {
        "http" -> 80
        "https" -> 443
        else -> return null
    }
    val host = uri.host?.lowercase() ?: return null
    if (!isLoopbackHost(host)) return null
    val port = if (uri.port == -1) schemePort else uri.port
    if (port !in 1..65535) return null
    val rest = buildString {
        append(uri.rawPath.orEmpty())
        uri.rawQuery?.let { append('?').append(it) }
        uri.rawFragment?.let { append('#').append(it) }
    }
    return LoopbackLink(scheme, host, port, rest)
}

/** The hosts the core reads as the remote's own loopback (`isLoopbackHost` in `term/Links.zig`). */
private fun isLoopbackHost(host: String): Boolean =
    host == "localhost" || host == "[::1]" || host == "0.0.0.0" ||
        (host.length > ".localhost".length && host.endsWith(".localhost")) ||
        (host.startsWith("127.") && host.all { it.isDigit() || it == '.' })

/** The core's answer to `forwardOpen`: the phone's [port], or why there is no forward. [id] names one the app ends by itself ([ForwardInfo.id]). */
@Serializable
internal data class ForwardAnswer(val status: String = "error", val port: Int = 0, val code: String = "", val message: String = "", val id: String? = null) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): ForwardAnswer =
            text?.let { runCatching { json.decodeFromString<ForwardAnswer>(it) }.getOrNull() } ?: ForwardAnswer(code = "unreadable")
    }
}

/** What the notice says when [answer] made no forward for [link]; null when it made one. */
internal fun forwardFailure(answer: ForwardAnswer, link: LoopbackLink): String? = forwardFailure(answer, link.label)

/** [forwardFailure] for the forward of the address [label]. */
internal fun forwardFailure(answer: ForwardAnswer, label: String): String? = when {
    answer.status == "ok" && answer.port in 1..65535 -> null
    answer.code == "NotConnected" -> "The remote is not connected."
    answer.message.isNotEmpty() -> answer.message
    else -> "Velo could not forward $label (${answer.code.ifEmpty { "error" }})."
}

/**
 * True when [forwards], the remote's forwards the core reports, has the one a tap on [link] would
 * use: the core keeps one forward per host and port as the link writes them (`findForward`), and per
 * machine they are on: [rexHost] is the pane's ([io.github.yhzion.velo.core.BlockInfo.rexHost]).
 */
internal fun hasForward(forwards: List<ForwardInfo>, link: LoopbackLink, rexHost: String? = null): Boolean =
    forwards.any { it.callbackHost == null && it.rexHost == rexHost && it.host == link.remoteHost && it.port == link.port }

/**
 * The remote's [port] typed in Forward Port… (#633), as the link a tap on `http://localhost:<port>` would make: it asks
 * the same question and uses the same forward as such a tap. A listed endpoint goes by its own bind (`ListeningPort.link`).
 */
internal fun portLink(port: Int): LoopbackLink = LoopbackLink("http", "localhost", port, "")

/** The control API revision on which a server has tunnel blocks, which every forward of a port is made through. */
internal const val TUNNELS_API_REVISION = 14L

/** Whether the remote's server can forward ports: its connection runs at a control API revision that has tunnel blocks. */
internal fun UiState.canForwardPorts(): Boolean = (controlApiRevision ?: 0L) >= TUNNELS_API_REVISION

/** The pane menu's and the palette's item that asks which of a pane's ports to forward (#633). */
internal const val ForwardPortCommand = "Forward Port…"

/** The question before a tap on [link] makes a new forward: it names the port. */
internal fun forwardQuestionTitle(link: LoopbackLink): String = "Forward port ${link.port}?"

/**
 * The link (cut after [LINK_QUESTION_CHARS]) and what a forward of its port of the remote named
 * [remote] means: any program can print such a link, and any app on the phone can use the forward.
 * With [asked] the link is one a Rex user asked for, and with [source] a port nothing printed.
 * With [rexHost] the port is on another machine of [remote] (#1330).
 */
internal fun forwardQuestionText(
    link: LoopbackLink, remote: String, asked: Boolean = false, source: ForwardPortSource? = null, rexHost: String? = null,
): String =
    "${cutForQuestion(link.url)}\n\n${forwardQuestionSource(remote, asked, source)} To open it, Velo forwards port ${link.port} of ${machineName(remote, rexHost)} to this phone. " +
        "While the forward is open, apps on this phone can reach that port of ${if (rexHost == null) remote else "that machine"}. " +
        "It ends when you stop it in Settings › Remote Hosts, or when Velo ends."

/**
 * The machine a question about a pane of the remote named [remote] means: the remote's own, or with [rexHost]
 * ([io.github.yhzion.velo.core.BlockInfo.rexHost]) another one its server relays panes of (#1330). The server's
 * record of that one is an id nobody can read, so it stays out of the words.
 */
internal fun machineName(remote: String, rexHost: String?): String = if (rexHost == null) remote else "another machine of $remote"

/** Where the port came from: the terminal's text, a Rex user's `rex open` on [remote] (#546), or Forward Port… ([source]). */
private fun forwardQuestionSource(remote: String, asked: Boolean, source: ForwardPortSource?): String = when {
    source == ForwardPortSource.Listener -> "A program in this pane listens on this port."
    source == ForwardPortSource.Typed -> "You typed this port."
    asked -> "Rex on $remote asked Velo to open this link."
    else -> "A program in the terminal printed this link."
}

/**
 * Where the port of a forward question came from when no link was tapped: a port the pane's
 * programs listen on ([Listener]), or one the person typed there ([Typed]). Both in Forward Port… (#633).
 */
internal enum class ForwardPortSource { Listener, Typed }

/**
 * What a tap on the loopback link [link] does on a remote named [remote] with [forwards]. A new
 * forward asks first, and so does a link the terminal did not show ([hidden]) whose forward
 * exists: the question comes back, and its Open runs [open]. Otherwise [open] runs at once and
 * null comes back. One question is enough for a hidden link: the forward's shows the link too.
 * With [asked] the link is one a Rex user asked for ([UrlOpens]): its question says so, and
 * [declined] hears the person dismiss it. With [source] the link is [portLink] of Forward Port…,
 * and the question says where that port came from. [rexHost] is the pane's machine ([hasForward]).
 */
internal fun forwardTap(
    link: LoopbackLink, hidden: Boolean, forwards: List<ForwardInfo>, remote: String, asked: Boolean = false,
    source: ForwardPortSource? = null, rexHost: String? = null, declined: () -> Unit = {},
    open: () -> Unit,
): LinkQuestion? {
    if (source == ForwardPortSource.Typed || !hasForward(forwards, link, rexHost))
        return LinkQuestion(forwardQuestionTitle(link), forwardQuestionText(link, remote, asked, source, rexHost), confirm = "Forward", dismissed = declined, open = open)
    if (hidden) return LinkTap.Open(link.url).let { LinkQuestion(hiddenLinkTitle(it), hiddenLinkText(it), open = open) }
    open()
    return null
}

/**
 * [forward] as a list of the remote's [forwards] names it, and what stops it: its address, and the phone's port as
 * well where another one would read the same: the same port of two other machines (#1330), or of one on two ports of
 * the phone, of which one is restored and not open (#1421).
 */
internal fun forwardLabel(forward: ForwardInfo, forwards: List<ForwardInfo>): String =
    if (forwards.none { it.localPort != forward.localPort && it.label == forward.label }) forward.label
    else "${forward.label} (phone port ${forward.localPort})"

/** The line under a forward in the remote's list: where the phone reaches it, and what it relays. */
internal fun forwardDetail(forward: ForwardInfo): String {
    val host = forward.callbackHost ?: "127.0.0.1"
    val address = "${if (':' in host) "[$host]" else host}:${forward.localPort}"
    if (forward.gone) return "Stopped working at $address: the remote closed it. Forward the port again to use it."
    val at = "${if (forward.callbackHost == null) "On this phone" else "Temporary sign-in"} at $address"
    return when (forward.connections) {
        0 -> at
        1 -> "$at · 1 connection"
        else -> "$at · ${forward.connections} connections"
    }
}

/**
 * One forward as a remote's list in Settings shows it (#1421): [running], the one the core holds, or a [saved] one that is
 * not open now. [saved] is what the switch keeps of it on [server], the server it is of; null when nothing can be kept for that.
 * [restores] says whether it is restored, and [retry] whether the row offers to try that again.
 */
internal data class ForwardRow(
    val label: String, val detail: String, val running: ForwardInfo?, val server: String?, val saved: SavedForward?, val restores: Boolean, val retry: Boolean,
)

/**
 * The rows of a remote's [forwards], and of the forwards that [saved] has of its [server] and that none of them is, with why
 * one could not be made ([failure]). An open one is a matter of the server it is of, whatever the remote's address reaches now.
 * [saved] is null for a server that nothing can be kept for.
 */
internal fun forwardRows(
    forwards: List<ForwardInfo>, server: String?, saved: (String) -> List<SavedForward>?, failure: (SavedForward) -> ForwardAnswer?,
): List<ForwardRow> {
    val waiting = server?.let(saved).orEmpty().filter { kept -> forwards.none { it.server == server && kept.isOf(it) } }
    val listed = forwards + waiting.map { it.listed() }
    val running = forwards.map { forward ->
        val there = forward.server?.let(saved)
        val kept = if (there == null) null else forward.toSaved()
        val restores = kept != null && kept in there.orEmpty()
        ForwardRow(
            forwardLabel(forward, listed), forwardDetail(forward), forward, forward.server, kept,
            restores, retry = restores && forward.gone && kept?.let(failure) != null,
        )
    }
    return running + waiting.map { kept ->
        val why = failure(kept)?.let { forwardFailure(it, kept.listed().label) }
        val detail = if (why != null) "Not open at 127.0.0.1:${kept.localPort}. $why"
        else "Not open now. Velo opens it at 127.0.0.1:${kept.localPort} once the remote is connected and has a session."
        // The same port of two other machines reads the same, also on one port of the phone: only one of them has it.
        val label = forwardLabel(kept.listed(), listed).let { if (running.any { open -> open.label == it }) "$it (not open)" else it }
        ForwardRow(label, detail, null, server, kept, restores = true, retry = why != null)
    }
}
