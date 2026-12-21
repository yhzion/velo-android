package io.github.yhzion.velo.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.sshHostPort
import io.github.yhzion.velo.core.usableUrl
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.LabelFit
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.PopoverSurface
import io.github.yhzion.velo.ui.theme.SettingLine
import io.github.yhzion.velo.ui.theme.ShownSetting
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.shownSetting
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.RemoteServer
import io.github.yhzion.velo.ServerMark
import io.github.yhzion.velo.StableRex
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.statusColor

/*
 * "SSH details": what the phone remembers for an ssh remote's login, each with a Forget. The
 * words are the Global Constraints'; the models are pure, so the JVM tests read them.
 */

/** The panel's title for an ssh remote, and the item of its menu that opens it. */
internal const val SSH_DETAILS = "SSH details"

/** The panel's title for any other remote, and the item of its menu that opens it. */
internal const val REMOTE_DETAILS = "Details"

/** The panel's one line when its first read threw: with it the panel is no empty box with a title. */
internal const val SSH_DETAILS_UNREAD = "Velo couldn't read what this phone remembers for this remote."

/** What the panel shows instead of rows: [SSH_DETAILS_UNREAD] once the first read is [loaded] and left nothing; else null (rows, or still reading). */
internal fun sshDetailsUnread(loaded: Boolean, kept: SshKept?): String? = if (loaded && kept == null) SSH_DETAILS_UNREAD else null

/** A row's value while the phone remembers nothing of it: a host never trusted, a socket never found. */
internal const val NOT_KNOWN_YET = "Not known yet"

/**
 * The Host key row's second line while the phone keeps two different keys for the host, under two
 * cases of its name ([SshSecrets.HOST_KEYS_DIFFER], #292): neither is shown as the host's key,
 * and logins stop as "the key changed" until both are forgotten.
 */
internal const val HOST_KEYS_DIFFER_TEXT = "This phone keeps two different keys for this host. Forget them, and the next login asks you to check the key."

/**
 * The Host key row's last line while it offers Forget (#29): a saved password belongs to the host
 * whose key accepted it, so the Forget takes the passwords of every login to this `host:port`
 * with the key ([SshSecrets.forgetHostKey]), and the row says so before the user taps it.
 */
internal const val HOST_KEY_FORGET_TEXT = "Forget also removes the passwords saved for this host."

/** What the host key's Forget asks first, and the button that confirms it. */
internal const val HOST_KEY_FORGET_TITLE = "Forget host key and saved passwords?"

/**
 * What the question before the host key's Forget says of what goes ([hostPort]: the host and port its key is kept under,
 * null while that is not known): the host's key, and every password saved for it (#29). Nothing else is forgotten, and the
 * next login shows the key again and asks for the password.
 */
internal fun hostKeyForgetQuestion(hostPort: String?): String =
    "This phone stops trusting the host key of ${hostPort ?: "this host"} and erases every password saved for it. " +
        "The next login shows the key and asks for the password again."

/** The Password row's value while one is saved: sealed with the Keystore's key ([SshSecrets]). */
internal const val PASSWORD_SAVED = "Saved on this phone, encrypted"

/** The Password row's value while none is saved. */
internal const val PASSWORD_NOT_SAVED = "Not saved"

/** The label of each row's Forget button; a screen reader hears [SshDetail.forgetDescription]. */
internal const val FORGET = "Forget"

/**
 * What the phone remembers for an ssh remote, one row each: its [label], what a screen reader
 * says of its Forget button ([forgetDescription]), and the notice once it is forgotten ([notice]).
 * Only the host key's Forget asks first ([hostKeyForgetQuestion]): it erases the key and every password saved for the host;
 * the others only make the next login ask or probe again. The [tag] is the row's setting when the search goes to it.
 */
internal enum class SshDetail(val label: String, val forgetDescription: String, val notice: String, val tag: String? = null) {
    /**
     * The key trusted for the remote's `host:port`. Forgotten, the next login asks the user to check
     * it again, and to type the password: the passwords saved for the host go with its key (#29).
     */
    HostKey("Host key", "Forget host key and the passwords saved for this host", "Forgot the host key and the passwords saved for this host", "remote-details-host-key"),
    /** The pool's server socket and a refusal of its forward. Forgotten, the next login probes again. */
    ServerSocket("Server socket", "Forget server socket", "Forgot the server socket"),
    /** The saved password. Forgotten, the next login that needs one asks for it. */
    Password("Password", "Forget password", "Forgot the password"),
}

/**
 * What the notice says after [detail]'s Forget, whose result was [rc]: its [SshDetail.notice] for
 * 0, else that it did not happen, with the code ([io.github.yhzion.velo.SshNative.forgetSocket]'s;
 * the others are prefs), or without one when the Forget threw (null).
 */
internal fun forgetNotice(detail: SshDetail, rc: Int?): String = when (rc) {
    0 -> detail.notice
    null -> "Velo couldn't forget the ${detail.label.lowercase()}."
    else -> "Velo couldn't forget the ${detail.label.lowercase()} (error $rc)."
}

/**
 * What the pool remembers for a login ([io.github.yhzion.velo.SshNative.remembered]): its server
 * [socket] ("" when none), and until when its forward is refused, in unix seconds ([refusedUntil]; 0: not refused).
 */
@Serializable
internal data class RememberedSocket(val socket: String = "", @SerialName("refused_until") val refusedUntil: Long = 0L)

private val rememberedJson = Json { ignoreUnknownKeys = true }

/** What the pool's JSON [json] says; null when there is none (no pool, a failure) or it cannot be read. */
internal fun parseRemembered(json: String?): RememberedSocket? {
    if (json == null) return null
    return try {
        rememberedJson.decodeFromString<RememberedSocket>(json)
    } catch (_: IllegalArgumentException) { // SerializationException is one
        null
    }
}

/**
 * What the phone keeps for an ssh remote's login, read for the panel: the [hostPort] its host key
 * is kept under, that [hostKey] (`TYPE SHA256:…`, null when none was trusted; [SshSecrets.hostKey]), the pool's
 * [remembered] JSON (null when the pool knows nothing), whether a [password] is saved, and
 * whether the pool runs ([poolRuns]): it alone forgets a server socket, since it keeps their file.
 */
internal data class SshKept(val hostPort: String?, val hostKey: String?, val remembered: String?, val password: Boolean, val poolRuns: Boolean = true)

/** What [SshKept] was read for: the Host key row shows [kept]'s key, the key of the login [host] (a jump host's while its key is the changed one, #887). */
internal class KeptRead(val host: String, val kept: SshKept?)

/**
 * What the host key's Forget question was asked about: the remote ([remoteId], [remoteUrl]) and the host whose key it
 * forgets, with the words it showed of it ([shown]). The question forgets that host and no other, and it stands only while the
 * row it was asked on is still of that remote ([stands]) and that host.
 */
internal class HostKeyAsk(val remoteId: String, val remoteUrl: String, val host: String, val shown: String?) {
    /** Still about [remote] and about the host [keyHost], the one whose key the row forgets now. */
    fun stands(remote: Remote, keyHost: String) = remoteId == remote.id && remoteUrl == remote.url && host == keyHost
}

/**
 * What the panel reads the phone keeps for a login: [AppController.sshKept] unless a test gives another reader.
 */
internal val LocalSshKeptReader = staticCompositionLocalOf<((String) -> SshKept?)?> { null }

/**
 * [read] as the Host key row may show it now: only the rows of [keyHost], the host whose key the row shows and forgets now. A read
 * that was started for another host (a Forget's, while the changed key moved to or from a jump host) ends after the rows of the
 * current host and must not take their place.
 */
internal fun currentKeptRead(keyHost: String, read: KeptRead?): KeptRead? = read?.takeIf { it.host == keyHost }

/**
 * The question for the Forget of the Host key row of [remote], about [keyHost]'s key; null while [read] is the rows of another
 * host (the changed key just moved to or from a jump host, and the rows are read again): its words would name a key that is not
 * the one forgotten.
 */
internal fun askAboutHostKey(remote: Remote, keyHost: String, read: KeptRead?): HostKeyAsk? =
    read?.takeIf { it.host == keyHost }?.let { HostKeyAsk(remote.id, remote.url, keyHost, it.kept?.hostPort) }

/**
 * What the phone keeps for the login [url], from [secrets] (plain prefs: nothing is opened) and
 * the pool ([remembered], given [url]; [poolRuns]: whether it runs). Null for a remote that is
 * not an ssh login.
 */
internal fun readSshKept(url: String, secrets: SshSecrets, poolRuns: Boolean = true, remembered: (String) -> String?): SshKept? {
    if (!isSshLocator(url)) return null
    val hostPort = sshHostPort(url)
    return SshKept(hostPort, hostPort?.let(secrets::hostKey), remembered(url), secrets.hasPassword(url), poolRuns)
}

/**
 * Forget the host key [secrets] trusts for the login [url], under the `host:port` the pool asks
 * about ([sshHostPort]): the next login shows the key's fingerprint and waits for the user's
 * Trust, as for a host the phone never met (OpenSSH after `ssh-keygen -R`). A key kept under
 * another case of the host's name goes with it, and so do the passwords saved for every login to
 * that `host:port` (#29): OpenSSH has the user type the password again for a host whose key it
 * no longer knows. Other ports and hosts keep theirs. Prefs only: any thread.
 */
internal fun forgetTrustedHostKey(secrets: SshSecrets, url: String) {
    sshHostPort(url)?.let(secrets::forgetHostKey)
}

/** The pool's file in its state directory (`files/ssh`): each login's server socket and refusal (`endpointFile` in probe.go). */
internal const val ENDPOINTS_FILE = "host-endpoints.json"

/** The largest [ENDPOINTS_FILE] the panel reads; the pool writes a few hundred bytes a login. */
internal const val MAX_ENDPOINTS_BYTES = 1024 * 1024

/** How long the pool holds a refusal of the forward (`refusalMemory` in probe.go), in seconds. */
private const val REFUSAL_SECONDS = 24 * 60 * 60L

/** [ENDPOINTS_FILE] as the pool writes it; a map the pool left empty may read `null`. */
@Serializable
private data class EndpointFile(
    val version: Int = 0,
    @SerialName("ssh_sockets") val sshSockets: Map<String, String>? = null,
    val refused: Map<String, Long>? = null,
)

private val rememberedOut = Json { encodeDefaults = true }

/**
 * What the pool would say for the login [url] ([io.github.yhzion.velo.SshNative.remembered]'s JSON),
 * read from the text of its [file] ([ENDPOINTS_FILE]) at [now] (unix seconds); null when the
 * file holds nothing for it, or is none the pool would read (another version, not JSON). The
 * file keys a login by its canonical form, port 22 left out (`Target.String` in target.go):
 * the form a saved remote's URL already has ([usableUrl]). A refusal counts for a day, as for
 * the pool, which drops older ones when it loads the file.
 */
internal fun rememberedInEndpoints(file: String?, url: String, now: Long): String? {
    if (file == null) return null
    val key = usableUrl(url)?.takeIf(::isSshLocator) ?: return null
    val f = try {
        rememberedJson.decodeFromString<EndpointFile>(file)
    } catch (_: IllegalArgumentException) { // SerializationException is one
        return null
    }
    if (f.version != 1) return null
    val socket = f.sshSockets?.get(key).orEmpty()
    val until = f.refused?.get(key)?.let { it + REFUSAL_SECONDS }?.takeIf { it > now } ?: 0L
    if (socket.isEmpty() && until == 0L) return null
    return rememberedOut.encodeToString(RememberedSocket(socket, until))
}

/**
 * What the phone remembers of the login [url]'s server socket, as the pool's JSON: the [pool]'s
 * answer once it runs ([poolStarted]); until then its [file], read here ([rememberedInEndpoints]),
 * since the pool loads it only when the first ssh connection starts it (#284: the row said
 * "Not known yet" although the file had the socket).
 */
internal fun rememberedFor(url: String, poolStarted: Boolean, pool: (String) -> String?, file: () -> String?, now: Long): String? =
    if (poolStarted) pool(url) else rememberedInEndpoints(file(), url, now)

/**
 * The text of the pool's [ENDPOINTS_FILE] in [sshDir]; null when there is none, it is larger than
 * [MAX_ENDPOINTS_BYTES], or it cannot be read. Only read: the pool alone writes it (atomically,
 * by a rename), so a read sees a whole file. Disk work: off the main thread.
 */
internal fun readEndpointsFile(sshDir: File): String? = try {
    val file = File(sshDir, ENDPOINTS_FILE)
    if (!file.isFile || file.length() > MAX_ENDPOINTS_BYTES) null
    else file.readBytes().takeIf { it.size <= MAX_ENDPOINTS_BYTES }?.decodeToString()
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/**
 * [detail]'s Forget, start to end: [forget] (its result code, [forgetNotice]), then [say] with
 * the notice. A Forget that throws (a prefs or library failure) is said as a failure. [idle]
 * gives the panel's buttons back however it ends (#284: a throw left them disabled), a step of
 * [say] that fails or the panel closing included; those are not caught.
 */
internal suspend fun forgetAndSay(detail: SshDetail, forget: suspend () -> Int, say: suspend (String) -> Unit, idle: () -> Unit) {
    try {
        val rc = try {
            forget()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
        say(forgetNotice(detail, rc))
    } finally {
        idle()
    }
}

/**
 * The row that can still take the focus once the focus was asked to move to [row] after its
 * Forget: [row] while it has the focus ([focused]: the row that has it, if one does). A row the
 * focus never reached (the window lost the focus, the row was not placed) would stay a keyboard
 * stop for good, since only the focus leaving it ends that (#292).
 */
internal fun focusRowAfterMove(row: SshDetail, focused: SshDetail?): SshDetail? = row.takeIf { it == focused }

/** One line of a row's value; a [code] line (a fingerprint, a path) is monospaced. */
internal data class DetailLine(val text: String, val code: Boolean = false)

/** One row of the panel: what [detail] is now ([lines]), and whether there is anything to forget. */
internal data class SshDetailRow(val detail: SshDetail, val lines: List<DetailLine>, val canForget: Boolean)

/** What the Server socket row says while the pool reaches the server through `dial-stdio` because the host refused the forward. */
internal fun refusalLine(until: String) = "Velo reaches it through rex … dial-stdio until $until"

/**
 * The panel's rows, in their order: Host key, Server socket, Password. The host key is shown
 * as its [hostPort], its type as the host key dialog names it ([keyTypeName]) and its
 * fingerprint, or as [HOST_KEYS_DIFFER_TEXT] while two keys are kept for it; either way its last
 * line is [HOST_KEY_FORGET_TEXT], since its Forget forgets the host's passwords too (#29). The server socket is the pool's [remembered] socket, and while a refusal of the
 * forward holds at [now] (unix seconds) the time it ends, as [time] writes it. What is not kept
 * is [NOT_KNOWN_YET] (Review Focus 4) or [PASSWORD_NOT_SAVED], with no Forget. The server socket
 * has no Forget either unless it is [socketForgettable] (the pool runs): before that it is read
 * from the pool's file ([rememberedFor]), and a Forget would forget nothing.
 */
internal fun sshDetailRows(hostPort: String?, hostKey: String?, remembered: String?, password: Boolean, now: Long, time: (Long) -> String, socketForgettable: Boolean = true): List<SshDetailRow> {
    val key = hostKey?.takeIf { hostPort != null }?.let { kept ->
        val lines = if (kept == SshSecrets.HOST_KEYS_DIFFER) listOf(DetailLine("$hostPort"), DetailLine(HOST_KEYS_DIFFER_TEXT))
            else listOf(DetailLine("$hostPort · ${keyTypeName(kept.substringBefore(' '))}"), DetailLine(kept.substringAfter(' '), code = true))
        lines + DetailLine(HOST_KEY_FORGET_TEXT)
    }
    val pool = parseRemembered(remembered)
    val socket = buildList {
        if (pool != null && pool.socket.isNotEmpty()) add(DetailLine(pool.socket, code = true))
        if (pool != null && pool.refusedUntil > now) add(DetailLine(refusalLine(time(pool.refusedUntil))))
    }
    return listOf(
        SshDetailRow(SshDetail.HostKey, key ?: listOf(DetailLine(NOT_KNOWN_YET)), canForget = key != null),
        SshDetailRow(SshDetail.ServerSocket, socket.ifEmpty { listOf(DetailLine(NOT_KNOWN_YET)) }, canForget = socket.isNotEmpty() && socketForgettable),
        SshDetailRow(SshDetail.Password, listOf(DetailLine(if (password) PASSWORD_SAVED else PASSWORD_NOT_SAVED)), canForget = password),
    )
}

/** [seconds] (unix) as the phone writes a date and a time: a refusal holds for a day, so the day is said too. */
private fun dateAndTime(context: Context, seconds: Long): String =
    DateUtils.formatDateTime(context, seconds * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

/**
 * The remote's "Links and questions from Rex" (#557, where #546 had one switch for every saved remote): off
 * until the person turns it on, kept on this phone by the remote's id. This remote's core hears each change
 * alone: on, it declares its actions; off, it answers each request itself (`setting{remoteControl}`).
 */
@Composable
private fun OpenLinksRow(app: AppController, remote: Remote, divided: Boolean = true) {
    var on by remember(remote.id) { mutableStateOf(app.store.openLinks(remote.id)) }
    if (divided) GroupDivider()
    OpenLinksSwitch(on) { value ->
        on = value
        app.store.saveOpenLinks(remote.id, value)
        app.connectionOf(remote)?.setting("remoteControl", value)
    }
}

/** The "Links and questions from Rex" switch as the details draw it, with its line; the search finds it by both (#918). */
@Composable
internal fun OpenLinksSwitch(on: Boolean, onChange: (Boolean) -> Unit) =
    SwitchRow(REMOTE_OPEN_LINKS, on, onChange, subtitle = REMOTE_OPEN_LINKS_LINE, tag = "remote-details-open-links", paragraph = true)

/**
 * How long each step after a Forget waits before the next one ([RemoteDetailsPanel]). Compose
 * reports what changed in the semantics in batches about 100 ms apart: two changes this far
 * apart are two events, so a screen reader hears each one.
 */
private const val NOTICE_STEP_MS = 200L

/** The Details page's section of what the phone keeps for the login: its jump hosts, proxy and what it remembers ([SshRouteSetting], [SshDetails]). */
internal const val SECURITY_ROUTE = "Security & route"

/** The Details page's section of what Velo does on the remote's behalf: its links and questions and its New Tab with list. */
internal const val AUTOMATION = "Automation"

/** The Details page's first section: what is known of the remote's server and of how its connection last ended. */
internal const val DIAGNOSTICS = "Diagnostics"

/**
 * What the Last connection ended line says for [remote], and the built-in node at that time when one is recorded.
 */
private fun lastEnded(app: AppController, remote: Remote, state: UiState?, context: Context): Pair<List<String>, String?> {
    val end = ConnectionEnds[remote.url]
    val lines = when {
        end != null -> listOfNotNull(dateAndTime(context, end.at / 1000), end.reason?.words, end.phase.words)
        state?.status == "connected" -> listOf("No disconnect yet")
        app.rexServers.kept(remote.id) != null -> listOf("No disconnect recorded this run")
        else -> listOf("Never connected")
    }
    return lines to end?.node
}

/**
 * The details of [remote]: the running server's version and API revision, and for an ssh remote its jump hosts and proxy
 * ([SshRouteSetting]) and what the phone remembers for its login ([SshDetails]). In the settings they are a page of their own
 * ([RemoteDetailsPage]), which the page's title and Back and Escape close; anywhere else, as the sidebar's menu opens them,
 * they are a popover with a Done button.
 */
@Composable
internal fun RemoteDetailsPanel(app: AppController, remote: Remote, onDismiss: () -> Unit) {
    if (LocalSettingsSession.current != null) RemoteDetailsPage(app, remote) else RemoteDetailsPopover(app, remote, onDismiss)
}

/** Host key and Automation both wait for this read, even when an earlier one left rows or an error on screen. */
private class SshDetailsRead(val keyHost: String) {
    var loaded by mutableStateOf(false)
}

private fun isAutomationSetting(tag: String?) = tag == "remote-details-open-links" || tag == "remote-details-tab-starts"

@Composable
private fun rememberSshDetailsRead(app: AppController, remote: Remote): SshDetailsRead {
    // A changed key can be a jump host's (#887). When the pool starts the socket also gains its Forget (#292).
    val keyHost = ConnectionEnds.changedKeyHost(remote.url) ?: remote.url
    return remember(remote.id, remote.url, app.sshPoolReady, keyHost) { SshDetailsRead(keyHost) }
}

/**
 * A saved remote's page in the settings, in three groups: [DIAGNOSTICS] (the server, and how the connection last ended),
 * [SECURITY_ROUTE] for an ssh login (its jump hosts, proxy and what the phone remembers) and [AUTOMATION] (links and
 * questions from Rex, and New Tab with). The page's name and Back are the shell's.
 */
@Composable
private fun RemoteDetailsPage(app: AppController, remote: Remote) {
    val c = VeloTheme.surface
    val ssh = isSshLocator(remote.url)
    val security = if (ssh) rememberSshDetailsRead(app, remote) else null
    val request = LocalShownSetting.current
    val automation = request?.takeIf { isAutomationSetting(it.tag) }
    if (automation != null) LocalPageScroll.current?.CancelOnScrollEffect(automation)
    // A late read must not take the page back from someone already scrolling or editing it.
    val follow = if (automation == null) Modifier else Modifier.pointerInput(automation) {
        awaitPointerEventScope {
            while (true) {
                val type = awaitPointerEvent(PointerEventPass.Initial).type
                if (type == PointerEventType.Press || type == PointerEventType.Scroll) {
                    automation.shown()
                    break
                }
            }
        }
    }
    val state = app.connectionOf(remote)?.steady
    val (ended, node) = lastEnded(app, remote, state, LocalContext.current)
    Column(follow.fillMaxWidth().testTag("remote-details-content").padding(bottom = VeloTheme.space.s24)) {
        Text(if (ssh) sshLogin(remote.url) else remote.url, Modifier.fillMaxWidth().testTag("remote-details-address").padding(horizontal = VeloTheme.space.s4),
            style = VeloTheme.type.caption.copy(fontFamily = FontFamily.Monospace), color = c.secondary)
        GroupHeader(DIAGNOSTICS, Modifier.testTag("remote-details-diagnostics-header"), first = true)
        GroupCard(Modifier.testTag("remote-details-diagnostics-group")) {
            ServerDiagnostics(app.rexServers.server(remote.id, state), app.rexServers.stable, divided = false)
            ServerDetail("Last connection ended", ended)
            node?.let { ServerDetail("Built-in node at that time", listOf(it)) }
        }
        if (security != null) {
            GroupHeader(SECURITY_ROUTE, Modifier.testTag("remote-details-security-header"))
            GroupCard(Modifier.testTag("remote-details-security-group")) {
                SshRouteSetting(app, remote)
                SshDetails(app, remote, security)
            }
        }
        GroupHeader(AUTOMATION, Modifier.testTag("remote-details-automation-header"))
        val anchor = if (automation == null) Modifier else automationAnchor(automation)
        GroupCard(anchor.testTag("remote-details-automation-group")) {
            // Only a pending jump waits for this read. An existing mark keeps its original deadline.
            val jump = if (security == null || security.loaded || request?.pendingTag == null) request else null
            CompositionLocalProvider(LocalShownSetting provides jump) {
                OpenLinksRow(app, remote, divided = false)
                TabStartsEditor(app.store, remote)
            }
        }
    }
}

/**
 * Keep Automation at its original distance from the viewport top while the mark lasts.
 * A temporary clamp when the error disappears must not become the new anchor.
 */
@Composable
private fun automationAnchor(request: ShownSetting): Modifier {
    val scroll = LocalPageScroll.current?.state
    if (scroll != null && request.pendingTag == null) {
        // The anchor only applies to this placement. A newly attached group has
        // no previous position to maintain, even if the highlight is still live.
        DisposableEffect(request) { onDispose { request.shown() } }
        LaunchedEffect(request, scroll) {
            val top = request.pageOffset - scroll.value
            snapshotFlow { request.pageOffset }.collect { next ->
                if (request.tag != null && !scroll.isScrollInProgress && next - top != scroll.value) {
                    scroll.scrollTo(next - top)
                }
            }
        }
    }
    return Modifier.onGloballyPositioned { request.pageOffset = it.positionInParent().y.toInt() }
}

/** The details as the sidebar's menu opens them: a popover over the workspace, closed by Done, Back or a tap beside it. */
@Composable
private fun RemoteDetailsPopover(app: AppController, remote: Remote, onDismiss: () -> Unit) {
    val s = VeloTheme.sizes
    val ssh = isSshLocator(remote.url)
    val address = if (ssh) sshLogin(remote.url) else remote.url
    val state = app.connectionOf(remote)?.steady
    val (ended, node) = lastEnded(app, remote, state, LocalContext.current)
    OverlayHost(onDismiss) {
        PopoverSurface(Modifier.align(Alignment.Center).padding(s.overlayMargin).width(s.dialogWidth)) {
            val c = VeloTheme.surface
            Column(Modifier.verticalScroll(rememberScrollState()).padding(s.menuPadding), verticalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                Text(if (ssh) SSH_DETAILS else REMOTE_DETAILS, Modifier.semantics { heading() }, style = VeloTheme.type.overlayTitle, color = c.text)
                Text(listOf(remote.label, address).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    style = VeloTheme.type.caption, color = c.secondary)
                ServerDiagnostics(app.rexServers.server(remote.id, state), app.rexServers.stable)
                ServerDetail("Last connection ended", ended)
                node?.let { ServerDetail("Built-in node at that time", listOf(it)) }
                OpenLinksRow(app, remote)
                TabStartsEditor(app.store, remote)
                if (ssh) SshRouteSetting(app, remote)
                if (ssh) SshDetails(app, remote)
                VeloButton("Done", onDismiss)
            }
        }
    }
}

/** The name of the Details line that shows the latest Stable (#620). */
internal const val LATEST_STABLE = "Latest Stable"

/** The saved remote's switch that lets its Rex users open links on this phone and lets Rex actions ask questions, show a session and move the keyboard (#557, where #546 had one for every remote; named as #657 named it; #803 added the session and the keyboard). */
internal const val REMOTE_OPEN_LINKS = "Links and questions from Rex"
/** What the switch lets this remote do (#546, #657, #803, #804), and what still asks: the forward question of a localhost link, and the question before a file of the remote or a mail link opens (#791). */
internal const val REMOTE_OPEN_LINKS_LINE =
    "The rex open command on this remote opens web links on this phone, and Rex actions may ask questions on it, " +
        "show one of this remote's sessions on the phone, open and close the keyboard, mark or mute its tabs, " +
        "step through the places visited on this phone, scroll the pane on screen, start a tab with a saved shell, " +
        "or disconnect a saved host. " +
        "Velo asks before it forwards a localhost or sign-in callback port, and before it opens a file of this remote or a mail link."

/** When [epochMs] was, as the phone says a past time ("2 days ago"); "just now" within the last minute. */
internal fun agoText(epochMs: Long, now: Long = System.currentTimeMillis()): String =
    if (now - epochMs in 0 until DateUtils.MINUTE_IN_MILLIS) "just now"
    else DateUtils.getRelativeTimeSpanString(epochMs, now, DateUtils.MINUTE_IN_MILLIS).toString()

/**
 * The panel's lines about the remote's server (#544, #620): the Rex Server version it runs, the latest Stable it is
 * compared with ([stable]), and the server's own API revision ([io.github.yhzion.velo.ServerSeen.apiRevision], from
 * `server.version`: the welcome's is the revision Velo asked for). A remote that is not connected shows what its server
 * said when it last was, and when ([ago]). [NOT_KNOWN_YET] for what is not known. A server older than the latest Stable
 * has a caution dot and a note on how to update it on that device: no button, since Rex cannot update a server from afar. The
 * first line has no hairline over it when it is [divided] false, as at the top of a group.
 */
@Composable
internal fun ServerDiagnostics(server: RemoteServer?, stable: StableRex?, ago: (Long) -> String = { agoText(it) }, divided: Boolean = true) {
    // Shown after a " · ", said after a comma.
    val lastSeen = server?.takeIf { !it.live }?.let { "last seen ${ago(it.seen.seenAt)}" }
    fun line(value: Any?) = value?.let { listOfNotNull("$it", lastSeen) } ?: listOf(NOT_KNOWN_YET)
    val older = server?.mark == ServerMark.Older
    ServerDetail("Rex Server version", line(server?.seen?.version), if (older) "older than the latest Stable" else null, marked = older, divided = divided)
    ServerDetail(LATEST_STABLE, listOf(stable?.version ?: NOT_KNOWN_YET))
    ServerDetail("Control API revision", line(server?.seen?.apiRevision))
    if (server != null && older) UpdateNote(server)
}

/** The Rex app's own place for its bundled server: a Mac's server is updated there. */
private const val MAC_UPDATE = "This server runs with the Rex app on that Mac: update it there, in " +
    "Rex › Settings › Server › Rex Server. Programs running on it stop when it restarts."

/** How to update an older [server] on its device: in the Rex app on a Mac, else by Rex's install guide. */
@Composable
private fun UpdateNote(server: RemoteServer) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val lead = if (server.live) "A newer Rex server is out. "
        else "When this remote was last connected, its server was older than the latest Stable. "
    val text = buildAnnotatedString {
        append(lead)
        if (server.onMac) append(MAC_UPDATE)
        else {
            append("Update it on that device: ")
            withLink(LinkAnnotation.Url(RexInstallationUrl, TextLinkStyles(SpanStyle(color = c.actionText)))) { append("Rex install guide") }
            append(".")
        }
    }
    Row(Modifier.fillMaxWidth().clip(rounded(VeloTheme.radii.card)).background(c.glass)
        .padding(VeloTheme.space.s12), horizontalArrangement = Arrangement.spacedBy(s.cellInset * 3)) {
        Icon(Icons.Outlined.Info, null, Modifier.size(s.iconSmall), tint = statusColor(Status.Warning))
        Text(text, Modifier.weight(1f).testTag("server-update-note"), style = VeloTheme.type.caption, color = c.text)
    }
}

/**
 * One of [ServerDiagnostics]' lines: a name over its value's parts, shown apart by " · " and read as "name, value"
 * like a [DetailRow] (and [said] after them), and centred in its height like one. A [marked] value has a caution dot
 * before it.
 */
@Composable
private fun ServerDetail(label: String, value: List<String>, said: String? = null, marked: Boolean = false, divided: Boolean = true) {
    val s = VeloTheme.sizes
    val c = VeloTheme.surface
    if (divided) GroupDivider()
    Column(Modifier.fillMaxWidth().heightIn(min = s.row).padding(vertical = s.cellInset)
        .clearAndSetSemantics { contentDescription = (listOf(label) + value + listOfNotNull(said)).joinToString(", ") }, verticalArrangement = Arrangement.Center) {
        Text(label, style = VeloTheme.type.bodyStrong, color = c.text)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s6)) {
            if (marked) Box(Modifier.testTag("server-older-mark").size(s.mark).clip(Capsule).background(statusColor(Status.Warning)))
            Text(value.joinToString(" · "), style = VeloTheme.type.caption, color = c.secondary)
        }
    }
}

/**
 * "SSH details" of the ssh remote [remote], from its menu in the sidebar or in Settings: what the
 * phone remembers for its login ([sshDetailRows]), each with a Forget: the host key's asks first
 * ([hostKeyForgetQuestion], bound to the remote and the host it was asked about, [HostKeyAsk]). What
 * touches the pool or the prefs runs off the main thread; the password goes through
 * [io.github.yhzion.velo.SshQuestions], which lives on the main thread and only edits the prefs there
 * (their write to disk is Android's own, off the main thread).
 *
 * After a Forget the rows are read again and the row takes the focus its Forget had (the Forget
 * may be gone, and a disabled button loses the focus), so a screen reader says what the row holds
 * now. Then the notice under the rows says what was forgotten, or that it could not be
 * ([forgetNotice]). The notice is a polite live region that is always there, empty between
 * notices: a screen reader is told when what it says changes, not when a node appears. It is
 * emptied when a Forget starts, so the same words again are a change again, and it is set after
 * the focus move, whose reading would cut it short. A Forget that throws says so, and the buttons
 * come back however it ends ([forgetAndSay]).
 *
 * Measured with accessibility events on an Android 17 emulator (#284): at rest the empty notice
 * is a polite live region with no words and no focus, reported only in subtree changes; after a
 * Forget the row's focus event comes first and the notice's content-description change (with its
 * words) about 0.4 s later, and the notice empties 4 s after that.
 *
 * A row has no action of its own, so it is no keyboard stop: only the row of the last Forget can
 * take the focus, from that Forget until the focus leaves it ([DetailRow]), or at once when the
 * focus never reached it ([focusRowAfterMove]).
 */
@Composable
private fun SshDetails(app: AppController, remote: Remote, attempt: SshDetailsRead = rememberSshDetailsRead(app, remote)) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = VeloTheme.surface
    // Of this remote: a panel given another remote starts from nothing, not from the last one's rows.
    var read by remember(remote.id, remote.url) { mutableStateOf<KeptRead?>(null) }
    val keyHost = attempt.keyHost
    val kept = currentKeptRead(keyHost, read)?.kept

    /** What the phone keeps now, read off the main thread; null when it cannot be read (the rows stay as they were). The host key is [host]'s; the rest the remote's own. */
    val keptOf = LocalSshKeptReader.current ?: app::sshKept
    // Back on the main thread, where the caller writes the panel's state with what it read: the composition's dispatcher
    // alone does not promise that (a Compose test with the rule's UnconfinedTestDispatcher resumed the caller on the IO
    // worker, and the frame its state change woke ran there, #1256).
    suspend fun readKept(host: String): KeptRead? = withContext(Dispatchers.Main.immediate) {
        withContext(Dispatchers.IO) {
            try {
                val own = keptOf(remote.url)
                val key = if (host == remote.url) own else keptOf(host)
                KeptRead(host, if (key === own) own else own?.copy(hostPort = key?.hostPort, hostKey = key?.hostKey))
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
        }
    }
    // The host the row shows now, for a read that ends later: it is kept only if it is of that host.
    val currentKeyHost by rememberUpdatedState(keyHost)
    // The rows as the last read of the current host gives them; a read of another host leaves them as they are.
    fun show(now: KeptRead?): Boolean {
        val current = currentKeptRead(currentKeyHost, now) ?: return false
        read = current
        return true
    }
    val loaded = attempt.loaded
    // Only a refresh of a usable row can yield a new Host key jump to manual scrolling.
    // A first read or a new jump host still owes the caller its own result.
    val request = LocalShownSetting.current
    if (!loaded && kept != null && request != null && request.pendingTag == SshDetail.HostKey.tag) {
        LocalPageScroll.current?.CancelOnScrollEffect(request)
    }
    LaunchedEffect(attempt) {
        // Keep the rows in place during the read so Automation below them does not jump.
        // On failure only a previous read of this same host can still supply its rows.
        if (!show(readKept(keyHost)) && read?.host != currentKeyHost) read = null
        attempt.loaded = true
    }
    var forgetting by remember(remote.id, remote.url) { mutableStateOf(false) }
    // The host key's Forget, waiting for its question's answer ([hostKeyForgetQuestion]): of the remote and the host it was asked about.
    var asking by remember(remote.id, remote.url) { mutableStateOf<HostKeyAsk?>(null) }
    // The question stands only while it is about what the row forgets now: another remote or host (the changed key moved to or from a jump host) closes it.
    val question = asking?.takeIf { it.stands(remote, keyHost) }
    if (asking != null && question == null) SideEffect { asking = null }
    // The last notice, numbered, so each one gets its own time on screen; null: the notice is empty.
    var notice by remember(remote.id, remote.url) { mutableStateOf<Pair<Int, String>?>(null) }
    var notices by remember(remote.id, remote.url) { mutableIntStateOf(0) }
    val rowFocus = remember { SshDetail.entries.associateWith { FocusRequester() } }
    // The row of the last Forget, which alone can take the focus until the focus leaves it.
    var focusRow by remember(remote.id, remote.url) { mutableStateOf<SshDetail?>(null) }
    // The row that has the focus now; read by the Forget's steps only, so it recomposes nothing.
    val focused = remember { arrayOfNulls<SshDetail>(1) }

    /** Forget [detail]; the host key's is [host]'s, the one its question named. */
    fun forget(detail: SshDetail, host: String) {
        if (forgetting) return
        forgetting = true
        notice = null
        focusRow = null
        scope.launch {
            forgetAndSay(detail, forget = {
                when (detail) {
                    SshDetail.HostKey -> withContext(Dispatchers.IO) { app.forgetHostKey(host) }.let { 0 }
                    SshDetail.ServerSocket -> withContext(Dispatchers.IO) { app.forgetServerSocket(remote.url) }
                    SshDetail.Password -> app.forgetPassword(remote.url).let { 0 }
                }
            }, say = { words ->
                // The rows of the host the row shows by now, which is not [host] when the changed key moved meanwhile.
                val shown = show(readKept(currentKeyHost))
                // Set a step before the move: the row can take the focus once it is composed so.
                focusRow = detail
                delay(NOTICE_STEP_MS)
                if (shown) try {
                    rowFocus.getValue(detail).requestFocus()
                } catch (_: IllegalStateException) {
                    // The row is not on screen (the panel is closing): there is no focus to move.
                }
                delay(NOTICE_STEP_MS)
                // By now the move has happened, or it never will.
                if (focusRow == detail) focusRow = focusRowAfterMove(detail, focused[0])
                notice = ++notices to words
            }, idle = { forgetting = false })
        }
    }

    // As long as the app's other notices stay ([ErrorNoticeTimer]), longer with the accessibility setting.
    val accessibility = LocalAccessibilityManager.current
    notice?.let { shown ->
        LaunchedEffect(shown) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(4000L, containsText = true) ?: 4000L)
            if (notice == shown) notice = null
        }
    }

    val rows = kept?.let { k ->
        sshDetailRows(k.hostPort, k.hostKey, k.remembered, k.password, System.currentTimeMillis() / 1000, time = { dateAndTime(context, it) }, socketForgettable = k.poolRuns)
    }
    sshDetailsUnread(loaded, kept)?.let {
        Text(it, Modifier.shownSetting(SshDetail.HostKey.tag), style = VeloTheme.type.body, color = c.text)
    }
    @Composable
    fun Rows() {
        for (row in rows.orEmpty()) {
            GroupDivider()
            // The host key's Forget waits until the row is of the host it would forget: after the changed key moves to or from a jump host, the rows are read again first.
            val forgettable = !forgetting && (row.detail != SshDetail.HostKey || askAboutHostKey(remote, keyHost, read) != null)
            DetailRow(row, rowFocus.getValue(row.detail), takesFocus = focusRow == row.detail,
                onFocus = { has ->
                    if (has) focused[0] = row.detail else if (focused[0] == row.detail) focused[0] = null
                    if (!has && focusRow == row.detail) focusRow = null
                }, forgetEnabled = forgettable) {
                if (row.detail == SshDetail.HostKey) asking = askAboutHostKey(remote, keyHost, read) else forget(row.detail, keyHost)
            }
        }
    }
    CompositionLocalProvider(LocalShownSetting provides request.takeIf { loaded || it?.pendingTag == null }) {
        if (LocalSettingsSession.current == null) Rows() else {
            // Across a change of host reserve only the space above Automation. The old
            // address, fingerprint and Forget action must disappear with the old host.
            var height by remember(remote.id, remote.url) { mutableIntStateOf(0) }
            val space = if (!loaded && kept == null) height else 0
            Column(Modifier.heightIn(min = with(LocalDensity.current) { space.toDp() })
                .onSizeChanged { if (loaded) height = it.height }) { Rows() }
        }
    }
    question?.let { ask ->
        VeloDialog(HOST_KEY_FORGET_TITLE, onDismissRequest = { asking = null }, text = hostKeyForgetQuestion(ask.shown),
            confirmText = FORGET, destructive = true, tagPrefix = "forget-host-key", onConfirm = {
                asking = null
                forget(SshDetail.HostKey, ask.host)
            })
    }
    // Always there, a line high, so the Done button does not move when a notice comes. A screen
    // reader hears its content description: Compose reports a change of it with the words
    // (CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION), and a change of a Text's text without them.
    val words = notice?.second.orEmpty()
    Text(words, Modifier.fillMaxWidth().clearAndSetSemantics {
        liveRegion = LiveRegionMode.Polite
        if (words.isNotEmpty()) contentDescription = words
    }, style = VeloTheme.type.body, color = c.text)
}

/**
 * One row: what is remembered, read as one item, and its Forget when there is something to
 * forget. A screen reader reaches the row as one item; the keyboard does not stop on it, since
 * it has no action. Only while [takesFocus] (after its Forget) can it take the focus ([focus])
 * its Forget had; [onFocus] says when it gets the focus (true) and when the focus leaves it again.
 *
 * Compose has no "focusable, but not a Tab stop" (HTML's `tabindex="-1"`), so the row stays a
 * focus target that can take the focus only while [takesFocus] (`canFocus`); Tab passes it at
 * every other time.
 */
@Composable
internal fun DetailRow(row: SshDetailRow, focus: FocusRequester, takesFocus: Boolean, onFocus: (Boolean) -> Unit, forgetEnabled: Boolean, onForget: () -> Unit) {
    val s = VeloTheme.sizes
    val c = VeloTheme.surface
    // Not read while composing: a change recomposes nothing.
    var focused by remember { mutableStateOf(false) }
    SettingLine(
        Modifier.fillMaxWidth().shownSetting(row.detail.tag).heightIn(min = s.row),
        gap = s.rowGap, fit = LabelFit.WholeWords,
        label = {
            Column(Modifier.fillMaxWidth().focusRequester(focus).focusProperties { canFocus = takesFocus }
                .onFocusChanged {
                    if (focused != it.isFocused) onFocus(it.isFocused)
                    focused = it.isFocused
                }
                .focusable().padding(vertical = s.cellInset).semantics(mergeDescendants = true) {}) {
                Text(row.detail.label, style = VeloTheme.type.bodyStrong, color = c.text)
                for (line in row.lines) {
                    val style = if (line.code) VeloTheme.type.caption.copy(fontFamily = FontFamily.Monospace) else VeloTheme.type.caption
                    Text(line.text, style = style, color = c.secondary)
                }
            }
        },
        value = {
            if (row.canForget) VeloButton(FORGET, onForget, enabled = forgetEnabled, contentDescription = row.detail.forgetDescription)
        },
    )
}
