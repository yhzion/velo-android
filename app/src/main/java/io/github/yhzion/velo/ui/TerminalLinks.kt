package io.github.yhzion.velo.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.yhzion.velo.HostConnection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The link under a finger, as the core reads it ([HostConnection.linkAt]): an OSC 8 hyperlink a
 * program set, else a URL or a path in the text there. [kind] is `url`, `localhost` (an http URL to
 * the remote's own loopback) or `file` (a path or `file:` URL on the remote). A path's [line] and
 * [col] are 0 when it has none. [set] says a program set the link, and [shown] that the text on
 * its cells is its target; a link read from the text always shows it.
 */
@Serializable
internal data class TerminalLink(
    val kind: String,
    val target: String,
    val line: Int = 0,
    val col: Int = 0,
    val set: Boolean = false,
    val shown: Boolean = true,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): TerminalLink? =
            if (text.isNullOrEmpty()) null else runCatching { json.decodeFromString<TerminalLink>(text) }.getOrNull()
    }
}

/** What a tap on a link does. */
internal sealed interface LinkTap {
    /** A web or mail link: it opens at once, as on the desktop. */
    data class Open(val uri: String) : LinkTap

    /** A link that launches another app ([scheme], such as ssh): any program can print one, so the app asks first. */
    data class Ask(val uri: String, val scheme: String) : LinkTap

    /** A path or `file:` URL: the app downloads the remote's file and opens the copy ([RemoteFileOpener]). */
    data class File(val target: String) : LinkTap

    /**
     * A web link to the remote's loopback: the app forwards its port to the phone and opens it
     * there. It asks before it makes a new forward ([forwardTap]).
     */
    data class Forward(val link: LoopbackLink) : LinkTap

    /**
     * A hyperlink a program set under text that is not its target, also under blank cells: the
     * person could not read where it goes, so the app shows the target and asks before [then]
     * (an [Open] or a [File]). A [Forward] is asked about as [forwardTap] says.
     */
    data class Hidden(val then: LinkTap) : LinkTap

    /** The file this tap opens, also after its question. */
    val file: File? get() = when (this) {
        is File -> this
        is Hidden -> then as? File
        else -> null
    }
}

/** The taps on a `rex://` link, which Velo takes itself: it opens the link, or it says that it does not ([rexTap]). */
internal sealed interface RexTap : LinkTap {
    /** A link Velo opens: a tab, or a page of Settings ([RexLink]). */
    data class Rex(val link: RexLink) : RexTap

    /** A link Velo opens nowhere, such as a pairing link's: [notice] says so where the workspace shows its notices. */
    data class Refused(val notice: String) : RexTap
}

/**
 * The schemes that open without a question. Every other scheme launches some other app, but `rex`, which Velo opens
 * itself ([rexTap]).
 */
private val directSchemes = setOf("http", "https", "mailto")

/** What the app does with a tap on [link]; null leaves the tap to the pane (focus, keyboard). */
internal fun linkTap(link: TerminalLink): LinkTap? {
    val tap = shownLinkTap(link)
    // [LinkTap.Ask] shows the target in its own question.
    return if (link.set && !link.shown && tap != null && tap !is LinkTap.Ask) LinkTap.Hidden(tap) else tap
}

/** What a tap on [link] does when the person can read its target. */
private fun shownLinkTap(link: TerminalLink): LinkTap? {
    if (link.kind == "file") return LinkTap.File(link.target)
    if (link.kind == "localhost") return loopbackLink(link.target)?.let(LinkTap::Forward)
    if (link.kind != "url") return null
    val colon = link.target.indexOf(':')
    if (colon <= 0) return null
    val scheme = link.target.substring(0, colon).lowercase()
    // A program can set a pairing link with blanks around it, as the core still reads one: the question would show its token.
    if (scheme == "rex" || scheme.trim() == "rex" && isPairingLink(link.target)) return rexTap(link.target)
    return if (scheme in directSchemes) LinkTap.Open(link.target) else LinkTap.Ask(link.target, scheme)
}

/** The notice for a `rex://` link Velo does not open: it says what Velo does open. A pairing link has words of its own ([PairingLinkRefused]). */
internal const val REX_LINK_REFUSED = "Velo opens a rex link only to a session, a tab or a Settings page."

/**
 * What a tap on a `rex://` link does ([RexLink]): Velo opens the link itself, as Rex's clients do, and asks no app
 * for it. A link of a form Velo does not open, a pairing link's or an unknown path's, opens nowhere.
 */
internal fun rexTap(uri: String): RexTap =
    rexLink(uri)?.let(RexTap::Rex) ?: RexTap.Refused(if (isPairingLink(uri)) PairingLinkRefused else REX_LINK_REFUSED)

/**
 * Where the workspace sends a tap on a `rex://` link: one Velo opens goes to [settings], or to [tab] with the window
 * id the link names, which opens as a home-screen shortcut's tab does (#860). One Velo does not open says so on the
 * connection's notice, and nothing is launched.
 */
internal fun openRexTap(conn: HostConnection, tap: RexTap, settings: (RexLink.Settings) -> Unit,
                        session: (RexLink.Session) -> Unit, tab: (String) -> Unit) {
    when (tap) {
        is RexTap.Rex -> when (val link = tap.link) {
            is RexLink.Settings -> settings(link)
            is RexLink.Session -> session(link)
            is RexLink.Tab -> tab(link.window)
        }
        is RexTap.Refused -> conn.error = tap.notice
    }
}

/**
 * Lets one tap open a link, then none for [windowMs] after the last tap: the second tap of a
 * double tap would open the link again before the other app has covered Velo.
 */
internal class LinkTapGate(private val windowMs: Long) {
    private var last: Long? = null

    /** True when the tap at [atMs] may open its link. */
    fun take(atMs: Long): Boolean {
        val previous = last
        last = atMs
        return previous == null || atMs - previous >= windowMs
    }
}

/** How much of a link the question shows. */
internal const val LINK_QUESTION_CHARS = 200

/** The question before a link that launches another app opens: it names the link's scheme. */
internal fun linkQuestionTitle(ask: LinkTap.Ask): String = "Open ${ask.scheme} link?"

/** The link (cut after [LINK_QUESTION_CHARS]) and why the app asks. */
internal fun linkQuestionText(ask: LinkTap.Ask): String =
    "${cutForQuestion(ask.uri)}\n\nA program in the terminal printed this link. It opens another app on this phone."

internal fun cutForQuestion(target: String): String =
    if (target.length > LINK_QUESTION_CHARS) target.take(LINK_QUESTION_CHARS) + "…" else target

private const val HIDDEN_LINK_WHY = "A program in the terminal printed this link under other text."

/** The question before a web or mail link opens that a program set under other text ([LinkTap.Hidden]). */
internal fun hiddenLinkTitle(open: LinkTap.Open): String = "Open ${open.uri.substringBefore(':').lowercase()} link?"

/** The link's target (cut after [LINK_QUESTION_CHARS]), which the terminal did not show, and where it opens. */
internal fun hiddenLinkText(open: LinkTap.Open): String {
    val web = open.uri.substringBefore(':').lowercase().startsWith("http")
    return "${cutForQuestion(open.uri)}\n\n$HIDDEN_LINK_WHY ${if (web) "It opens in the browser." else "It opens another app on this phone."}"
}

/** The question before a file opens whose link a program set under other text. */
internal const val HIDDEN_FILE_TITLE = "Open file?"

/**
 * The file's [path] on the remote named [remote] (cut after [LINK_QUESTION_CHARS]), and what Open does. [rexHost] is
 * the machine of the pane that shows the link ([machineName]).
 */
internal fun hiddenFileText(path: String, remote: String, rexHost: String? = null): String =
    "${cutForQuestion(path)}\n\n$HIDDEN_LINK_WHY Velo downloads the file from ${machineName(remote, rexHost)} and opens it on this phone."

/**
 * A question about a link from a pane, waiting for the person: [title] and [text] as
 * [linkQuestionTitle] and its kin word them, and [open], which runs when the person takes
 * [confirm]. Dismissed, the tap did nothing; [dismissed] hears it, for a link a Rex user asked
 * for ([UrlOpens]), whose request waits for the answer.
 */
internal class LinkQuestion(val title: String, val text: String, val confirm: String = "Open", val dismissed: () -> Unit = {}, val open: () -> Unit)

/** How a try to open a link in another app ended ([launchLink]). */
internal enum class LinkLaunch { Opened, NoApp, Refused }

/** What the person reads of a try to open [uri]; null once it is open. */
internal fun LinkLaunch.notice(uri: String): String? = when (this) {
    LinkLaunch.Opened -> null
    LinkLaunch.NoApp -> "No app on this phone opens ${linkScheme(uri)} links."
    LinkLaunch.Refused -> "This phone did not let Velo open the link."
}

private fun linkScheme(uri: String) = uri.substringBefore(':').lowercase()

/**
 * Opens [uri] in the app this phone uses for it, as a browser opens a link: only an app that takes
 * links from browsers (`CATEGORY_BROWSABLE`) gets it. A link no such app opens is told on [conn]'s notice.
 */
internal fun openTerminalLink(context: Context, conn: HostConnection, uri: String) {
    launchTerminalLink(context, conn, uri)
}

/** [openTerminalLink], and how it ended: a link a Rex user asked for answers with it ([UrlOpens]). */
internal fun launchTerminalLink(context: Context, conn: HostConnection, uri: String, privateLink: Boolean = false): LinkLaunch =
    launchLink(context, uri, privateLink).also { launch -> launch.notice(uri)?.let { conn.error = it } }

/**
 * Opens [uri] as [openTerminalLink] does, without a word to the person. The log names its scheme alone, and of a
 * [privateLink] not what Android says when it refuses, which may quote it.
 */
internal fun launchLink(context: Context, uri: String, privateLink: Boolean): LinkLaunch {
    val scheme = linkScheme(uri)
    // Android compares a scheme letter by letter: no app takes "HTTPS://".
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri).normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE)
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
        Log.i("velo.link", "opened a $scheme link")
        return LinkLaunch.Opened
    } catch (_: ActivityNotFoundException) {
        Log.i("velo.link", "no app opens $scheme links")
        return LinkLaunch.NoApp
    } catch (e: SecurityException) {
        if (privateLink) Log.w("velo.link", "the $scheme link was refused") else Log.w("velo.link", "the $scheme link was refused", e)
        return LinkLaunch.Refused
    }
}

/**
 * Where a pane sends a tap on a link it opens ([linkTap]): the workspace opens it, or asks first.
 * The pane's block comes with it, and what the tap does when the link is no file after all.
 */
internal fun interface LinkTaps {
    fun tap(conn: HostConnection, block: String, tap: LinkTap, notAFile: () -> Unit)
}

internal val LocalLinkTaps = staticCompositionLocalOf { LinkTaps { _, _, _, _ -> } }
