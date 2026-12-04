package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A link a Rex user asked this phone to open (`client.url.open`, as `rex open` sends it, #546), as
 * the core hands it on once its rules let it through (`UrlOpen.handoff` in `rex/UrlOpen.zig`):
 * the server's [call], the [url], and for a link to the remote's own loopback its parts
 * ([loopback]) with the pane the forward is made through ([block]). The core answers every other
 * request itself, so what arrives here is an http or https link the person let Rex open.
 */
@Serializable
internal data class UrlOpenRequest(val call: String, val url: String, val loopback: Loopback? = null, val block: String = "") {
    @Serializable
    data class Loopback(val scheme: String, val host: String, val port: Int, val rest: String = "")

    /** The link to forward first; null for a web link, which the browser opens as written. */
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
    /** The person answered the forward question with Cancel. */
    Declined("declined"),
    /** Velo, or the remote the link is forwarded from, is not on the phone's screen. */
    Away("away"),
    /** Another link question is on screen: it is not replaced under the person's finger. */
    Busy("busy"),
    NoApp("no_app"),
    Blocked("blocked"),
    ForwardFailed("forward_failed"),
}

internal fun LinkLaunch.outcome(): UrlOpenOutcome = when (this) {
    LinkLaunch.Opened -> UrlOpenOutcome.Opened
    LinkLaunch.NoApp -> UrlOpenOutcome.NoApp
    LinkLaunch.Refused -> UrlOpenOutcome.Blocked
}

/** The remote a request came from, as [UrlOpens] uses it: [io.github.yhzion.velo.HostConnection.urlOpenLink] in the app. */
internal interface UrlOpenLink {
    /** The remote's ports forwarded to the phone now. */
    val forwards: List<ForwardInfo>

    /** Forwards the port of [link] through the pane [block]; [done] hears where the phone reaches it. */
    fun openForward(block: String, link: LoopbackLink, done: (ForwardAnswer) -> Unit)

    /** Answers the request [call]. The core sends one answer for a call and drops the rest. */
    fun urlOpened(call: String, outcome: UrlOpenOutcome, detail: String = "")

    /** Tells the person at the phone why a link did not open. */
    fun notice(text: String)
}

/**
 * Opens the links Rex users ask one workspace for. A web link goes to the browser at once. A link
 * to the remote's loopback is forwarded first through [forwardTap], which asks the person before
 * it makes a new forward, as a tap on such a link in the terminal does.
 *
 * [question] reads the link question on screen and [ask] shows one, or takes it away with null.
 */
internal class UrlOpens(private val question: () -> LinkQuestion?, private val ask: (LinkQuestion?) -> Unit) {
    /** The question of a request, with its remote, while it waits for the person. */
    private var waiting: Pair<UrlOpenLink, LinkQuestion>? = null

    /**
     * Takes [request] from [conn], the remote named [remote]. [shown] says [conn] is the remote on
     * screen: only its ports are forwarded, and its panes are where the person sees the question.
     * [launch] opens a link in the phone's browser.
     */
    fun take(conn: UrlOpenLink, request: UrlOpenRequest, shown: Boolean, remote: String, launch: (String) -> LinkLaunch) {
        val link = request.link ?: return conn.urlOpened(request.call, launch(request.url).outcome())
        if (!shown) return conn.urlOpened(request.call, UrlOpenOutcome.Away)
        // A question is never swapped for another while the person may be about to answer it.
        if (question() != null) return conn.urlOpened(request.call, UrlOpenOutcome.Busy)
        val asked = forwardTap(link, hidden = false, conn.forwards, remote, asked = true, declined = {
            waiting = null
            conn.urlOpened(request.call, UrlOpenOutcome.Declined)
        }) {
            waiting = null
            conn.openForward(request.block, link) { answer ->
                val failure = forwardFailure(answer, link)
                if (failure != null) {
                    conn.notice(failure)
                    conn.urlOpened(request.call, UrlOpenOutcome.ForwardFailed, failure)
                } else conn.urlOpened(request.call, launch(link.onPhone(answer.port)).outcome())
            }
        } ?: return
        waiting = conn to asked
        ask(asked)
    }

    /**
     * [conn] lost its remote: the server answered for it, and no forward can be made. The question
     * of its request goes without an answer; one the person raised with a tap stays.
     */
    fun linkLost(conn: UrlOpenLink) {
        val (asker, asked) = waiting ?: return
        if (asker !== conn) return
        waiting = null
        if (question() === asked) ask(null)
    }
}
