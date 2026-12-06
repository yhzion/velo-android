package io.github.yhzion.velo

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a home-screen shortcut opens (#545): [session] of the saved remote [remote], or its [tab]; or with [newTab]
 * (#671) a new tab on [remote], in [session] or, with none, where the workspace's New Tab would open it. Ids only: the
 * address that carries them names no server ([ShortcutRules.address]), and a rename changes none of them.
 */
@Serializable
internal data class ShortcutTarget(
    val remote: String,
    /** Null only for a new tab's shortcut that names no session. */
    val session: String?,
    val tab: String? = null,
    @SerialName("new_tab") val newTab: Boolean = false,
)

/** What opening a shortcut does next (`Shortcut.Step` in `native/src/rex/Shortcut.zig`); [wire] is its name there. */
internal enum class ShortcutStep(val wire: String) {
    /** Nothing to send: the remote's next state is looked at again. */
    Wait("wait"),
    /** Show the target session. */
    SelectSession("selectSession"),
    /** Show the target tab, naming its session. */
    SelectTab("selectTab"),
    /** Open a new tab in [ShortcutOpening.session] (`newWindow` naming it, #671). */
    NewTab("newTab"),
    /** Open a new session, which comes with its first tab (`newSession`, #671). */
    NewSession("newSession"),
    /** The target is shown: the opening is over. */
    Ready("ready"),
    /** The remote is not connected, and it said why or the opening is late: Try Again. */
    Offline("offline"),
    /** The remote is connected but the target did not show in time: Try Again. */
    Stalled("stalled"),
    /** The remote is not saved on the phone: nothing to open. */
    RemoteGone("remoteGone"),
    /** The remote has no such session: its sessions are offered. */
    SessionGone("sessionGone"),
    /** The session has no such tab: its tabs, or the session itself, are offered. */
    TabGone("tabGone");

    /** The steps that wait for the remote or for the server: the opening goes on by itself. */
    val opening: Boolean get() = this == Wait || this == SelectSession || this == SelectTab || this == NewTab || this == NewSession
}

/** Another target on the same remote that a gone one offers. */
@Serializable
internal data class ShortcutChoice(val session: String, val tab: String? = null)

/**
 * What a new tab's opening asked for (#671), kept for the rest of its attempt ([ShortcutProgress.asked]): the [session]
 * a `newWindow` named and its tabs then, or for a `newSession` no session and the remote's sessions then ([before]).
 */
@Serializable
internal data class ShortcutAsked(val session: String?, val before: List<String>)

/**
 * The answer of [ShortcutRules.open]: the [step], and the [choices] of a gone target (else none). [session] is the
 * session a step names (the session to select, or to open a new tab in), and [asked] what a new tab's step asks for.
 */
internal data class ShortcutOpening(
    val step: ShortcutStep, val choices: List<ShortcutChoice> = emptyList(), val session: String? = null, val asked: ShortcutAsked? = null,
)

@Serializable
internal data class ShortcutSessionIn(val session: String, val tabs: List<String>?)

/** The input of [ShortcutRules.open], in the shape `Shortcut.open` reads. */
@Serializable
internal data class ShortcutInput(
    val target: ShortcutTarget,
    /** The ids of the remotes saved on the phone. */
    val saved: List<String>,
    val connected: Boolean,
    /** The dial whose failure the connection keeps ([HostConnection.failureDial]); null while it keeps none. */
    @SerialName("failure_dial") val failureDial: Long?,
    /** The first dial of this attempt ([ShortcutProgress.sinceDial]): a failure of an earlier one does not count. */
    @SerialName("since_dial") val sinceDial: Long,
    /** How long this attempt has waited; at [ShortcutRules.lateMs] it is late. */
    @SerialName("waited_ms") val waitedMs: Long,
    val sessions: List<ShortcutSessionIn>,
    /** The session and the tab the remote shows. */
    val session: String?,
    val tab: String?,
    /**
     * The shown session's own screen draws a tab ([UiState.windows]): a session's tabs in [sessions] may be its
     * follow's while its own screen is lost, and the rule then selects it again.
     */
    val screen: Boolean,
    /** What this attempt's new tab step asked for ([ShortcutProgress.asked], #671); null until it asked. */
    val asked: ShortcutAsked? = null,
)

/**
 * [ShortcutInput] for [target] from the saved remotes and the target remote's [state] ([connected], the dial of the
 * failure it keeps, [failureDial]), at [progress] [waitedMs] into its attempt.
 */
internal fun shortcutInput(
    target: ShortcutTarget, saved: List<Remote>, state: UiState?, connected: Boolean, failureDial: Long?,
    progress: ShortcutProgress, waitedMs: Long,
) = ShortcutInput(
    target = target, saved = saved.map { it.id }, connected = connected, failureDial = failureDial,
    sinceDial = progress.sinceDial, waitedMs = waitedMs.coerceAtLeast(0),
    sessions = state?.sessions.orEmpty().map { s -> ShortcutSessionIn(s.id, s.tabs?.map { it.id }) },
    session = state?.session, tab = state?.window, screen = state?.windows?.isNotEmpty() == true, asked = progress.asked,
)

/**
 * Where an opening is (#545): the [target] it opens now (the shortcut's, or a choice the user made for a gone one),
 * its [attempt] (each Try Again and each choice is one), when that attempt started ([startedAt], elapsed realtime),
 * and the first dial it counts a failure of ([sinceDial], [HostConnection.dials]). A new tab's attempt keeps what it
 * asked for ([asked], #671), so that it asks once. Kept through a recreated activity ([restoredIn]), with the
 * [process] it was made in.
 */
@Serializable
internal data class ShortcutProgress(
    val target: ShortcutTarget?,
    val attempt: Int,
    val startedAt: Long,
    val sinceDial: Long,
    val process: String,
    val asked: ShortcutAsked? = null,
) {
    /**
     * This progress in [process] at [now]. In the same process it goes on as it was: its target, its attempt and the
     * time it has waited. In a new one only the target and the attempt stay: a new connection dials, so its time
     * starts again and each failure it reports is its own.
     */
    fun restoredIn(process: String, now: Long): ShortcutProgress =
        if (process == this.process) this else copy(startedAt = now, sinceDial = 0, process = process)

    /**
     * The next attempt, for [next] (a choice) or the same target (Try Again), made at [now] before anything is
     * asked. One that asks for a dial gives [dials], the connection's count then: a failure of that dial counts,
     * however soon it comes, and one of an earlier dial does not, however late it comes. One that asks for none
     * (null: a choice, or a Try Again while the remote is connected) counts what the attempt before it counted: a
     * failure of the core's own redial, which carries the app's last dial, is still its answer (#555 recheck). A new
     * tab's attempt asks for its tab again.
     */
    fun nextAttempt(now: Long, dials: Long?, next: ShortcutTarget? = target): ShortcutProgress =
        copy(target = next, attempt = attempt + 1, startedAt = now, sinceDial = dials?.let { it + 1 } ?: sinceDial, asked = null)

    companion object {
        /** The first attempt at [target]: any failure the connection keeps counts, as the remote is down already. */
        fun start(target: ShortcutTarget?, now: Long, process: String) = ShortcutProgress(target, 0, now, 0, process)

        private val json = Json { ignoreUnknownKeys = true }
        fun encode(progress: ShortcutProgress): String = json.encodeToString(serializer(), progress)
        fun decode(text: String): ShortcutProgress? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/** This process, for [ShortcutProgress.process]: a new one each time the app's process starts. */
internal object ShortcutProcess {
    val id: String = java.util.UUID.randomUUID().toString()
}

/** A home-screen shortcut's rules. The app uses [NativeShortcutRules]; a JVM test, which cannot load the core, a fake. */
internal interface ShortcutRules {
    /** The address of [target]; null when one of its ids is not one an address may carry. */
    fun address(target: ShortcutTarget): String?
    /** The target [address] names; null for anything that is not such an address. */
    fun parse(address: String): ShortcutTarget?
    /** What opening a shortcut does next ([ShortcutInput]); null for input the core does not read. */
    fun open(input: ShortcutInput): ShortcutOpening?
    /** How long an opening waits for its remote and its target before it offers to try again. */
    val lateMs: Long
}

private val shortcutJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class OpeningOut(
    val step: String, val choices: List<ShortcutChoice> = emptyList(), val session: String? = null, val asked: ShortcutAsked? = null,
)

/** The core's rules (`native/src/rex/Shortcut.zig`) through [ShortcutNative]. */
internal object NativeShortcutRules : ShortcutRules {
    override fun address(target: ShortcutTarget): String? =
        if (target.newTab) ShortcutNative.newTabAddress(target.remote, target.session)
        else target.session?.let { session -> ShortcutNative.address(target.remote, session, target.tab) }

    override fun parse(address: String): ShortcutTarget? =
        ShortcutNative.parse(address)?.let { runCatching { shortcutJson.decodeFromString<ShortcutTarget>(it) }.getOrNull() }

    override fun open(input: ShortcutInput): ShortcutOpening? {
        val text = ShortcutNative.open(shortcutJson.encodeToString(ShortcutInput.serializer(), input)) ?: return null
        val out = runCatching { shortcutJson.decodeFromString<OpeningOut>(text) }.getOrNull() ?: return null
        val step = ShortcutStep.entries.firstOrNull { it.wire == out.step } ?: return null
        return ShortcutOpening(step, out.choices, out.session, out.asked)
    }

    override val lateMs: Long by lazy { ShortcutNative.lateMs().toLong() }
}

/** The labels of a shortcut: [short] under its icon, [long] where the home screen has room for more. */
internal data class ShortcutLabels(val short: String, val long: String)

/**
 * A shortcut's labels: the unit's [name] under its icon, and where it is ([remote] · [session] · [tab], as a pane
 * notification says it) where there is room. A session's shortcut has no [tab].
 */
internal fun shortcutLabels(remote: String, session: String, tab: String? = null): ShortcutLabels {
    val name = (tab ?: session).ifBlank { if (tab != null) "Tab" else "Session" }
    return ShortcutLabels(name, listOfNotNull(remote, session, tab).filter { it.isNotBlank() }.joinToString(" · "))
}

/**
 * A new tab's shortcut's labels (#671): "New tab" and where it opens under its icon (its [session], else its [remote]),
 * and "New tab" · [remote] · [session] where there is room. A shortcut with no session has no [session].
 */
internal fun newTabShortcutLabels(remote: String, session: String? = null): ShortcutLabels {
    val where = listOfNotNull(remote, session).filter { it.isNotBlank() }
    return ShortcutLabels(listOfNotNull(NEW_TAB_LABEL, where.lastOrNull()).joinToString(" · "), (listOf(NEW_TAB_LABEL) + where).joinToString(" · "))
}

/** What a new tab's shortcut is called before where it opens. */
private const val NEW_TAB_LABEL = "New tab"

/**
 * The target and labels of a shortcut that opens a new tab on [remote] (#671), in [session] or, with none, where New
 * Tab would, named by what the remote's [state] calls them. The target holds ids alone: a later rename changes no
 * pinned shortcut's way, only the labels a new pin gets.
 */
internal fun newTabShortcut(remote: Remote, session: String?, state: UiState?): Pair<ShortcutTarget, ShortcutLabels> {
    val sessionName = session?.let { id -> state?.sessions?.firstOrNull { it.id == id }?.label?.ifEmpty { null } ?: "Session" }
    return ShortcutTarget(remote.id, session, newTab = true) to newTabShortcutLabels(remote.label.ifEmpty { "Remote" }, sessionName)
}

/**
 * Home-screen shortcuts to a session or a tab (#545), Rex for Mac's Quick Terminal on Android, and to a new tab on a
 * remote (#671). A shortcut is pinned with the launcher's own dialog ([pin]); its intent starts [MainActivity] with
 * [OPEN] and the target's address as its data, which [address] reads back.
 */
internal object HomeShortcuts {
    /** The action of a shortcut's intent. */
    const val OPEN = "io.github.yhzion.velo.action.OPEN_SHORTCUT"

    /** Whether the home screen app can pin a shortcut: the menus' Add to Home Screen is greyed out where it cannot. */
    fun supported(context: Context): Boolean =
        context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

    /**
     * Asks the home screen app to pin a shortcut to [target], with its dialog: nothing is pinned until the user
     * accepts. One target has one shortcut, its address its id, so adding it again offers the same one. False when
     * nothing was asked: no home screen app that pins, or a target with an id an address cannot carry.
     */
    fun pin(context: Context, rules: ShortcutRules, target: ShortcutTarget, labels: ShortcutLabels): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        val address = rules.address(target) ?: return false
        // No FLAG_ACTIVITY_CLEAR_TASK: the running activity (singleTask) takes the intent, and its connections stay.
        val intent = Intent(context, MainActivity::class.java).setAction(OPEN).setData(Uri.parse(address))
        val info = ShortcutInfo.Builder(context, address)
            .setShortLabel(labels.short).setLongLabel(labels.long)
            .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        return manager.requestPinShortcut(info, null)
    }

    /** The address a shortcut's [intent] carries; null for any other intent, or one whose data is not an address. */
    fun address(intent: Intent?, rules: ShortcutRules): String? =
        intent?.takeIf { it.action == OPEN }?.dataString?.takeIf { rules.parse(it) != null }
}
