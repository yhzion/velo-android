package io.github.yhzion.velo.ui

import io.github.yhzion.velo.ui.icon.TabTilePlace
import io.github.yhzion.velo.ui.icon.tileConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AddToHomeScreen
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.AddToPhotos
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.PushPin as PushPinOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.DiscoveredServer
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.R
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.MutedTabs
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.remoteLabel
import io.github.yhzion.velo.ui.theme.*
import io.github.yhzion.velo.ui.theme.MenuItem as VeloMenuItem
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * One remote row as the sidebar draws it: the remote, its connection's [state] and the reports seen
 * on it ([readState]); [removed] is the active remote the user removed. [needsAnswer]: its SSH login
 * waits for the user's answer, or for Reconnect after none came ([io.github.yhzion.velo.SshQuestions.needsAnswer]).
 * [disconnected]: the user closed its connection and kept the remote (#630). It has no connection and lists
 * nothing. [mutedTabs] keeps the tabs muted on it (#644) where it has a connection: a remote of a fixed
 * state has none, so its rows neither show nor change a mute.
 * [sameServer]: the remote is another address of a server another saved remote connects (#855). It has no
 * connection of its own: it draws that remote's state, says so, and lists nothing.
 */
internal class SidebarHost private constructor(
    val remote: Remote, private val stateNow: () -> UiState, val readState: ActivityReadState, val active: Boolean, val removed: Boolean,
    val needsAnswer: Boolean, val disconnected: Boolean, val noNetwork: Boolean, val mutedTabs: MutedTabs?, val sameServer: Boolean,
) {
    /** Read where the sidebar draws it, so that a change of another remote's state redraws the sidebar, not the workspace. */
    val state: UiState get() = stateNow()

    constructor(remote: Remote, conn: HostConnection, active: Boolean, removed: Boolean, needsAnswer: Boolean = false, noNetwork: Boolean = false) :
        this(remote, { conn.state }, conn.activityReadState, active, removed, needsAnswer, disconnected = false, noNetwork = noNetwork,
            mutedTabs = conn.store.mutedTabs, sameServer = false)

    /** A remote of a fixed [state], such as a fidelity scene draws. */
    constructor(remote: Remote, state: UiState, readState: ActivityReadState, active: Boolean, removed: Boolean, needsAnswer: Boolean = false, noNetwork: Boolean = false) :
        this(remote, { state }, readState, active, removed, needsAnswer, disconnected = false, noNetwork = noNetwork, mutedTabs = null, sameServer = false)

    /**
     * A saved remote without a connection, as the saved list says of it (#630): one the user disconnected has no
     * state and no reports, and shows "Disconnected" until they connect it again.
     */
    constructor(remote: Remote, active: Boolean) :
        this(remote, { UiState() }, ActivityReadState(), active, removed = false, needsAnswer = false, disconnected = remote.disconnected, noNetwork = false,
            mutedTabs = null, sameServer = false)

    /**
     * A saved remote that is another address of the server the saved remote [other]'s connection reaches (#855): it
     * has no connection of its own, draws that one's state (connecting until there is one), says so and lists nothing.
     */
    constructor(remote: Remote, other: HostConnection?, active: Boolean) :
        this(remote, { other?.state ?: UiState(status = "connecting") }, other?.activityReadState ?: ActivityReadState(), active, removed = false, needsAnswer = false,
            disconnected = false, noNetwork = false, mutedTabs = null, sameServer = true)
}

/**
 * Status of the local phone, shown above (not as part of) the remote list: its [name], the [line]
 * under it, the node's [state] word, and its dot ([chip]): the Tailscale page's words and colour.
 */
data class DeviceRow(val name: String, val line: String, val state: String, val chip: TailnetChip, val icon: String = Settings.DEFAULT_DEVICE_ICON) {
    /**
     * What the row says to a screen reader: its name, the line's address and the dot's word, not the
     * line's state word, so that the state is said once, in the dot's word (#134). The row says the
     * dot's word itself, so that it stays with the row half under the Filter field (#287).
     */
    val description: String get() {
        val address = if (line == state) "" else line.removeSuffix(" · $state")
        return listOfNotNull("This Device", name.takeUnless { it == "This Device" }, address.ifBlank { null }, chip.text).joinToString(", ")
    }
}

/**
 * The This Device row of the node's [state] and configurable [nodeName]
 * ([io.github.yhzion.velo.Settings.tailnetName]). Shows the trimmed [nodeName] in every state,
 * falling back to "This Device" only when blank, rather than the MagicDNS address on
 * [TailnetState.Running] (#319). Its line says the dot's word, the Tailscale page's chip
 * ([tailnetChip]), except that a running node says Running; so while Android holds the network
 * back ([paused]) both say Paused, unless the node is off. Its [icon] is the one chosen on This Device's screen
 * ([io.github.yhzion.velo.Settings.deviceIcon], #318).
 */
fun deviceRow(state: TailnetState, paused: Boolean, nodeName: String, icon: String = Settings.DEFAULT_DEVICE_ICON): DeviceRow {
    // The dot is the Tailscale page's chip, so its words and colour agree with that page in every state.
    val chip = tailnetChip(state, paused)
    val running = state as? TailnetState.Running
    val word = if (running != null && !paused) "Running" else chip.text
    val name = nodeName.trim().ifEmpty { "This Device" }
    val ip = running?.ips?.firstOrNull()
    return DeviceRow(name, if (ip.isNullOrBlank()) word else "$ip · $word", word, chip, icon)
}

/**
 * What the sidebar can ask the workspace to do. Each action acts on the unit its control sits
 * on: the app (toolbar), This Device, a remote, a session of it or a tab of that session.
 */
class SidebarActions(
    // App: the toolbar.
    val toggleSidebar: () -> Unit,
    val openSettings: () -> Unit,
    val openUpdates: () -> Unit = {},
    val openPalette: () -> Unit,
    /** Tapped the This Device row: its own screen. */
    val openDevice: () -> Unit,
    // Remote: its row, its `…` menu and the rows after the list.
    val selectRemote: (Remote) -> Unit,
    val newSession: (Remote) -> Unit,
    /** "Rename…": ask for the name it has on this phone. */
    val renameRemote: (Remote) -> Unit,
    /** "Remove Remote…": ask, then forget it on the phone. */
    val removeRemote: (Remote) -> Unit,
    /** Server diagnostics and, for SSH, what the phone remembers for its login. */
    val remoteDetails: (Remote) -> Unit,
    /** "Add Remote…": the dialog with a label, a URL and the QR scanner. */
    val addRemote: () -> Unit,
    /** Rex servers on the tailnet that are not saved yet ("Found on tailnet"). */
    val found: List<DiscoveredServer>,
    /** Tapped a found server: save it and connect. */
    val addFound: (DiscoveredServer) -> Unit,
    // Session: its header.
    /** Tapped the header of a session with no tab row to tap ([headerTap]): show that session. */
    val selectSession: (Remote, session: String) -> Unit,
    val newTab: (Remote, session: String) -> Unit,
    val renameSession: (Remote, SessionGroup) -> Unit,
    /** "Close Session": asked about first or not, as Confirm before closing says ([closeAsks]). */
    val closeSession: (Remote, SessionGroup) -> Unit,
    // Tab: its row.
    val selectTab: (Remote, TabRow) -> Unit,
    val renameTab: (Remote, TabRow) -> Unit,
    /** "Move Tab Forward" (one place toward the end of its session) or "Move Tab Backward". */
    val moveTab: (Remote, TabRow, forward: Boolean) -> Unit,
    /**
     * Close the tab, asked about first or not, as Confirm before closing says ([closeAsks]).
     * A session's last tab with Session on last tab closed at Close closes its session instead ([tabCloseTarget]).
     */
    val closeTab: (Remote, TabRow) -> Unit,
    /** "Close Other Tabs": every other tab of the row's session, asked about as [closeTab] is ([closeOtherTabsQuestion], #663). */
    val closeOtherTabs: (Remote, TabRow) -> Unit = { _, _ -> },
    /** App: the toolbar's pin, where the window can dock the sidebar. Docks it beside the panes or undocks it ([toggleSidebarDock]). */
    val toggleDock: () -> Unit = {},
    /** Remote: "Change Icon…" saved the icon [icon] (its id) for the remote on this phone ([RemoteIconDialog]). */
    val changeRemoteIcon: (Remote, icon: String) -> Unit = { _, _ -> },
    /** Session: Move Up, Move Down or a drop of its header (#316): one `session.move` in the server's order. */
    val moveSession: (Remote, SessionMove) -> Unit = { _, _ -> },
    /** Remote: Move Up, Move Down or a drop of its row (#317): the phone's order of the saved remotes. */
    val moveRemote: (Remote, RemoteMove) -> Unit = { _, _ -> },
    val transferTab: (Remote, TabRow) -> Unit = { _, _ -> },
    /**
     * Whether the remote, session and tab menus offer their home-screen items (#545, #671): Add to Home Screen in the
     * session and tab menus, Add New Tab to Home Screen in the remote and session menus. Null leaves them out, false greys
     * them out (the home screen app pins no shortcut, [NoHomeShortcutNote]).
     */
    val homeScreen: Boolean? = null,
    /** Session or tab: "Add to Home Screen" pins a shortcut to the tab [TabRow], or to the session when it is null. */
    val addToHomeScreen: (Remote, session: String, TabRow?) -> Unit = { _, _, _ -> },
    /**
     * Remote or session: "Add New Tab to Home Screen" pins a shortcut that opens a new tab in the session, or with a
     * null one where New Tab would on the remote (#671). Offered where [homeScreen] offers Add to Home Screen.
     */
    val addNewTabToHomeScreen: (Remote, session: String?) -> Unit = { _, _ -> },
    /** Remote: "Disconnect" closes its connection and keeps it on this phone ([RemoteAction.Disconnect], #630). */
    val disconnectRemote: (Remote) -> Unit = {},
    /** Remote: "Connect" opens one the user disconnected again ([RemoteAction.Connect], #630). */
    val connectRemote: (Remote) -> Unit = {},
    /** Remote: the shells and commands saved for it (#672), which a tab's New Tab with… offers; none leaves it out. */
    val tabStarts: (Remote) -> List<TabStart> = { emptyList() },
    /** Tab: New Tab with… picked [TabStart]: a new tab of the same session running it, where New Tab would start. */
    val newTabWith: (Remote, session: String, TabStart) -> Unit = { _, _, _ -> },
    /** Activity: open the tab and the pane whose ID is given, the one that reported (#642), as a notification opens a pane. */
    val selectActivity: (Remote, TabRow, block: String?) -> Unit = { remote, row, _ -> selectTab(remote, row) },
    val enterFullScreen: ((Remote, TabRow) -> Unit)? = null,
)

/** The server as Rex for Mac names a remote: `account@name`, once when the address already names the account (#641). */
fun hostName(state: UiState): String {
    val host = if (state.server.isBlank()) "Rex" else remoteLabel(state.server)
    return if (state.account.isEmpty() || host.startsWith("${state.account}@")) host else "${state.account}@$host"
}

/** The second line of a row the user disconnected (#630): its status word, as "Removed" is one. */
internal const val DISCONNECTED_NOTE = "Disconnected"

/** The second line of a remote that is another address of a server another saved remote connects (#855): Rex's words. */
internal const val SAME_SERVER_NOTE = "Same server as another remote"

/**
 * The second line of a remote row: the words of its connection's phase ([connectionPhase]) in
 * lower case, as a row's note reads, and nothing while it is connected. "Removed" stays as it
 * is, for the active remote the user removed, and so does "Disconnected" for a remote the user
 * [disconnected], whatever the state says. The core retries by itself, so a row needs no tap.
 * An SSH login that [needsAnswer] says so instead: its question is on screen, or went
 * unanswered and waits for Reconnect, which the pool reports as a cancel the user never made.
 * A remote that is the [sameServer] as another says [SAME_SERVER_NOTE] instead, whatever the state says.
 */
fun remoteRowNote(status: String, removed: Boolean, needsAnswer: Boolean = false, disconnected: Boolean = false, noNetwork: Boolean = false,
    sameServer: Boolean = false,
): String? = if (disconnected) DISCONNECTED_NOTE else if (sameServer) SAME_SERVER_NOTE else when (val phase = connectionPhase(status, removed, noNetwork)) {
    ConnectionPhase.Connected -> null
    ConnectionPhase.Removed -> phase.words
    else -> if (needsAnswer) NEEDS_ANSWER_NOTE else phase.words.lowercase()
}

/**
 * The remotes ([remotes], by id) and sessions ([sessions], by their remote's id, then the server's id) folded away in
 * the sidebar (#668). A session is its remote's: one server saved under two addresses lists the same ids on both.
 */
@Immutable
internal data class Folds(val remotes: Set<String> = emptySet(), val sessions: Map<String, Set<String>> = emptyMap()) {
    /** The folded sessions of the remote [remote], by the server's ids. */
    fun sessionsOf(remote: String): Set<String> = sessions[remote].orEmpty()

    /** These folds with the session [session] of the remote [remote] [folded] or not. */
    fun withSession(remote: String, session: String, folded: Boolean): Folds {
        val now = sessionsOf(remote).let { if (folded) it + session else it - session }
        return copy(sessions = if (now.isEmpty()) sessions - remote else sessions + (remote to now))
    }
}

/**
 * The folds of one sidebar ([Folds]). The app's outlive the sidebar (#668): the settings keep them, [save] writes each
 * change where Velo keeps it, and they forget what is gone ([SidebarFoldRules]), so that a remote or session stays
 * folded across the sidebar's closing and a restart until it is unfolded. A sidebar given none keeps its own while it
 * is open, and they forget nothing.
 */
@Stable
internal class SidebarFolds(initial: Folds = Folds(), private val save: ((Folds) -> Unit)? = null) {
    var value by mutableStateOf(initial)
        private set

    /** Whether these are kept beyond the sidebar ([save]): only those forget the remotes and sessions that are gone. */
    val lasting: Boolean get() = save != null

    /** [next] becomes the folds, and is saved when it changes anything. */
    fun set(next: Folds) {
        if (next == value) return
        value = next
        save?.invoke(next)
    }
}

/** A saved remote as the fold rule sees it (#668): its [id], and its sessions' ids, null while its list is not known. */
internal data class FoldRemote(val id: String, val sessions: List<String>?)

/**
 * The rule of the folds Velo keeps (#668, `native/src/sidebar/Folds.zig`). The app's is the core's
 * ([NativeSidebarFoldRules]); a JVM test, which cannot load the core, provides its own through [LocalSidebarFoldRules].
 */
internal interface SidebarFoldRules {
    /**
     * Of [folds], the ones that stay with the saved remotes [saved]: a remote's fold while it is saved, a session's while
     * its remote is saved and its list holds it or is not known.
     */
    fun kept(saved: List<FoldRemote>, folds: Folds): Folds
}

/** The core's fold rule ([VeloCore.keptFolds]): the folds as they are when the core answers nothing. */
internal object NativeSidebarFoldRules : SidebarFoldRules {
    override fun kept(saved: List<FoldRemote>, folds: Folds): Folds =
        VeloCore.keptFolds(foldsInput(saved, folds))?.let(::foldsOutput) ?: folds
}

internal val LocalSidebarFoldRules = staticCompositionLocalOf<SidebarFoldRules> { NativeSidebarFoldRules }

/** The core's input for [SidebarFoldRules.kept] (`sidebar/Folds.zig`): the saved remotes, then the folds. */
internal fun foldsInput(saved: List<FoldRemote>, folds: Folds): String = buildJsonObject {
    putJsonArray("remotes") {
        for (remote in saved) addJsonObject {
            put("remote", remote.id)
            val sessions = remote.sessions
            if (sessions == null) put("sessions", JsonNull) else putJsonArray("sessions") { sessions.forEach { add(it) } }
        }
    }
    putJsonObject("folded") {
        putJsonArray("remotes") { folds.remotes.forEach { add(it) } }
        putJsonArray("sessions") {
            for ((remote, sessions) in folds.sessions) for (session in sessions) addJsonObject {
                put("remote", remote)
                put("session", session)
            }
        }
    }
}.toString()

/** The folds in the core's answer ([foldsInput]); null for an answer of another shape. */
internal fun foldsOutput(text: String): Folds? = runCatching {
    val root = Json.parseToJsonElement(text).jsonObject
    val remotes = root.getValue("remotes").jsonArray.map { it.jsonPrimitive.content }.toSet()
    val sessions = root.getValue("sessions").jsonArray.map { it.jsonObject }
        .groupBy({ it.getValue("remote").jsonPrimitive.content }, { it.getValue("session").jsonPrimitive.content })
        .mapValues { it.value.toSet() }
    Folds(remotes, sessions)
}.getOrNull()

/** The eye button's choice, shared by all remotes on this device. */
@Stable
internal class SidebarActivity(initial: Boolean = false, private val save: (Boolean) -> Unit = {}) {
    private var current by mutableStateOf(initial)
    var enabled: Boolean
        get() = current
        set(value) {
            if (current == value) return
            current = value
            save(value)
        }
}

/**
 * Settings keep [activityOnly] and the folded remotes and sessions ([folds]) across restarts. Discovery,
 * the filter, menus and the swiped row ([revealed]) belong to one opening of the sidebar.
 */
@Stable
internal class SidebarState(val folds: SidebarFolds = SidebarFolds(), activity: SidebarActivity = SidebarActivity()) {
    var activityOnly by activity::enabled
    var foundExpanded by mutableStateOf(false)
    var query by mutableStateOf("")
    /** The remotes folded away, by id ([folds]). */
    var collapsed: Set<String>
        get() = folds.value.remotes
        set(value) = folds.set(folds.value.copy(remotes = value))
    var revealed by mutableStateOf<String?>(null)
    /** The session whose header's `…` menu is open: its remote's id and the server's id of it; null while none is. */
    var sessionMenu by mutableStateOf<Pair<String, String>?>(null)
    /** The remote whose row's `…` menu is open, by its id; null while none is (#317). */
    var remoteMenu by mutableStateOf<String?>(null)
}

/**
 * The sidebar's remote row rules ([RemoteTapRules]): the core's in the app. A JVM test, which cannot load the core,
 * provides its own.
 */
internal val LocalRemoteTapRules = staticCompositionLocalOf<RemoteTapRules> { NativeRemoteTapRules }

/**
 * The rule of a tab row's swipe ([TabSwipeRules], #662): the core's in the app. A JVM test, which cannot load the core,
 * provides its own.
 */
internal val LocalTabSwipeRules = staticCompositionLocalOf<TabSwipeRules> { NativeTabSwipeRules }

/** A length the Sidebar board gives, at the current size ([VeloTheme.medium]). */
private val Int.bd: Dp @Composable @ReadOnlyComposable get() = VeloTheme.medium(this.dp)

/**
 * The sidebar of Rex for Mac, as the Sidebar board draws it: a toolbar of app-level controls
 * (sidebar, the dock pin and the action capsule), then This Device, one block per saved remote
 * (its row and, when expanded, a group per session: a header and one row per tab), the collapsed discovery section
 * and "Add Remote…", above the filter. Activity replaces the regular list with reporting tabs from every remote.
 * Every part carries the board's name as its test tag.
 */
@Composable
internal fun Sidebar(
    device: DeviceRow, hosts: List<SidebarHost>, modifier: Modifier, actions: SidebarActions,
    /** The gear's dot: an update was found that the Updates page has not shown yet. */
    settingsBadge: Boolean = false,
    /** The version an update offers ("2.39.1"); null while the installed build is the newest: the toolbar's update button. */
    updateAvailable: String? = null,
    /** The pin beside the toggle ([dockSwitch]): whether the sidebar is docked beside the panes; null draws no pin. */
    docked: Boolean? = null,
    /**
     * The notices it holds under its Filter field while it covers the panes ([Workspace]): the list makes room for them.
     * Those that do not fit wait as in the pane column ([waitsIn], #240).
     */
    notices: (@Composable () -> Unit)? = null,
    state: SidebarState = remember { SidebarState() },
    /** The list of remotes and the long press that reorders its sessions (#316), which a scene may hold to lift one. */
    list: LazyListState = rememberLazyListState(),
    drag: RowDrag = remember(list) { RowDrag(list) },
    /** The session this phone made last, for the list to bring into view (#1332). */
    made: MadeSession = remember { MadeSession() },
) = VeloSurface(VeloTheme.colors.sidebar) {
    val c = VeloTheme.surface
    val context = LocalContext.current
    var activityOnly by state::activityOnly
    var query by state::query
    var collapsed by state::collapsed
    var revealed by state::revealed
    val tapRules = LocalRemoteTapRules.current
    // A remote's [UiState] is `state` where its rows are listed: this is what the sidebar keeps.
    val kept = state
    // The folds Velo keeps forget what is gone (#668): a remote no longer saved (the removed one's row is not), and a
    // session its remote, once connected, no longer lists. Until a remote connects its list is not known.
    val sidebarFolds = state.folds
    if (sidebarFolds.lasting) {
        val foldRules = LocalSidebarFoldRules.current
        val saved = hosts.filterNot { it.removed }.map { host ->
            FoldRemote(host.remote.id, host.state.takeIf { it.status == "connected" && !host.sameServer }?.sessions?.map { it.id })
        }
        LaunchedEffect(saved, foldRules) { sidebarFolds.set(foldRules.kept(saved, sidebarFolds.value)) }
    }

    // The head's height in px wherever it was last laid out, above the list or folded into it, -1 before that: the
    // column folds it by this (#209). Read here, not where the column measures: a node being measured does not measure
    // again for a change made while it measures.
    var headHeight by remember { mutableIntStateOf(-1) }
    val motion = rememberAnimatorScale()
    // Reordering sessions (#316): the rules, the long-press drag, each remote's order held after a move until the server
    // lists it so ([heldOrder]), and what a screen reader hears after a move.
    val rules = LocalReorderRules.current
    val feel = rememberFeel()
    var holds by remember { mutableStateOf(emptyMap<String, List<String>>()) }
    var said by remember { mutableStateOf<String?>(null) }
    // A row moved from its menu or by a screen reader (a [name] to say) stays in view once the order changes (#334).
    // A drag says nothing and keeps its row under the finger.
    val itemIndex = remember { ItemIndex() }
    var keeping by remember { mutableStateOf<KeptRow?>(null) }
    fun sendMove(host: SidebarHost, order: List<String>, move: SessionMove, name: String?) {
        val next = movedSessions(rules, order, move)
        if (name != null) keeping = keptRow(list, itemIndex, "s:${host.remote.id}${move.session}")
        holds = holds + (host.remote.id to next)
        actions.moveSession(host.remote, move)
        if (name != null) said = sessionMovedNote(name, next.indexOf(move.session) + 1, next.size)
    }
    // The remotes' order is the phone's (#317): it changes at once, so no order is held.
    fun sendRemoteMove(order: List<String>, move: RemoteMove, name: String?) {
        val remote = hosts.firstOrNull { it.remote.id == move.remote }?.remote ?: return
        if (name != null) keeping = keptRow(list, itemIndex, "h:${move.remote}")
        actions.moveRemote(remote, move)
        if (name != null) movedRemotes(rules, order, move).let { next -> said = sessionMovedNote(name, next.indexOf(move.remote) + 1, next.size) }
    }
    drag.bind(rules, feel, LocalViewConfiguration.current.touchSlop) { drop ->
        if (drop.group == REMOTES_GROUP) return@bind sendRemoteMove(drop.order, remoteMove(drop.order, drop.id, drop.place), null)
        hosts.firstOrNull { it.remote.id == drop.group }?.let { sendMove(it, drop.order, sessionMove(drop.order, drop.id, drop.place), null) }
    }
    // A held order gives way to the server's next list, and a refused move to the old order after a while.
    LaunchedEffect(holds) {
        if (holds.isEmpty()) return@LaunchedEffect
        delay(SESSION_ORDER_HOLD_MS)
        holds = emptyMap()
    }
    LaunchedEffect(said) {
        if (said == null) return@LaunchedEffect
        delay(SESSION_MOVED_NOTE_MS)
        said = null
    }
    val lift = drag.lift
    androidx.activity.compose.BackHandler(enabled = lift != null) { drag.cancel() }
    // Within the board's 56 of the list's top or of the Filter band, the list scrolls under a lifted header.
    val band = with(LocalDensity.current) { (searchFieldHeight + 24.bd).toPx() }
    val edge = with(LocalDensity.current) { 56.bd.toPx() }
    val speed = with(LocalDensity.current) { AutoScrollStep.bd.toPx() }
    LaunchedEffect(lift) {
        // A lift ends the wait of a row moved before it: the drag shows its own order.
        if (lift != null) keeping = null
        lift?.let { drag.hold(it, edge, speed) { list.layoutInfo.viewportEndOffset - band } }
    }
    // The moved row waits for its new order to show: a remote's at once, a session's as held or by the server's list,
    // as long as an order is held at most.
    LaunchedEffect(keeping) {
        val row = keeping ?: return@LaunchedEffect
        keepInView(list, itemIndex, row, rules, SESSION_ORDER_HOLD_MS) { list.layoutInfo.viewportEndOffset - band }
        if (keeping === row) keeping = null
    }
    // The header of a session made on this phone comes into view (#1332).
    val hold = remember { ListHold() }
    ShowMadeSession(made, hosts, list, itemIndex, rules, hold, height = with(LocalDensity.current) { 44.bd.roundToPx() }, band, animates(motion))
    // Each change of a remote's sessions: a held order the server's list now shows, or no longer can, goes. A drag goes
    // where the rules would not lift it now (Activity, the filter, the connection), or as a session is made or closed.
    LaunchedEffect(hosts, drag) {
        snapshotFlow {
            Triple(hosts.associate { h -> h.remote.id to (h.state.sessions.map { it.id } to (h.state.status == "connected" && !h.removed)) },
                state.activityOnly, state.query)
        }.collect { (live, activity, filter) ->
            val done = holds.filter { (id, held) -> heldOrder(live[id]?.first.orEmpty(), held) == null }.keys
            if (done.isNotEmpty()) holds = holds - done
            val l = drag.lift ?: return@collect
            // A lifted remote goes back where it would not lift now, or as a remote is added or removed.
            if (l.group == REMOTES_GROUP) {
                if (!rules.liftable(activity, filter.isNotBlank(), true, hosts.count { !it.removed }) ||
                    hosts.map { it.remote.id }.toSet() != l.target.order.toSet()) drag.cancel()
                return@collect
            }
            val group = live[l.group]
            if (group == null || !rules.liftable(activity, filter.isNotBlank(), group.second, group.first.size) ||
                group.first.toSet() != l.target.order.toSet()) drag.cancel()
        }
    }
    // Activity is a different list between the shared header and Filter: open at its top, where Blocked is.
    val toggled = remember { booleanArrayOf(activityOnly) }
    if (toggled[0] != activityOnly) {
        toggled[0] = activityOnly
        list.requestScrollToItem(0)
    }
    // The Filter's band: the field and the board's 12 around it. The notices go under it while the list keeps that much.
    SidebarColumn(searchFieldHeight + 24.bd, modifier.testTag("sidebar").clip(rounded(28.bd)).background(c.surface), headHeight, head = { Column(
        Modifier.onSizeChanged { headHeight = it.height }) {
        // Rex for Mac lights the eye's dot only while some tab's row draws its unread dot (a
        // finished, failed or waiting report not yet seen); seeing the last one puts it out.
        val anyUnread = hosts.any { host ->
            val connected = host.state.status == "connected"
            !host.removed && !host.sameServer && connected && sessionGroups(host.state, host.active, emptySet(), true, "") { row ->
                wantsAttention(host.readState.activity(row, true))
            }.isNotEmpty()
        }
        SidebarToolbar(updateAvailable, docked, activityOnly, anyUnread, settingsBadge, actions) {
            activityOnly = !activityOnly
        }

        DeviceHeader(device, actions.openDevice)
    } }, body = { head, folded ->
        // Whether the head was folded, and whether its row was in the list, as the list was last composed.
        val seen = remember { booleanArrayOf(folded, false) }
        // The head's row stays, empty, for the pass that unfolds the head (#239): a row that leaves the list keeps its
        // composition for reuse, head and all. Its new content type has the list compose it anew as it measures, so it
        // lets the head go then, and [SidebarHeadAndBody] composes the place above the list after.
        val headRow = folded || seen[0]
        // Each fold's row has a key of its own: a row that comes back by the key of one the list keeps for reuse is
        // composed in that one again, which takes the head anew rather than moving it there (#239).
        val folds = remember { intArrayOf(0) }
        if (folded && !seen[0]) folds[0]++
        if (seen[0] != folded) {
            // A list shown from its top shows the head from its top as the head folds into it, not the first remote. The
            // empty row the head left has no height, so the list's top may be the row after it.
            val top = list.firstVisibleItemIndex <= (if (seen[1]) 1 else 0) && list.firstVisibleItemScrollOffset == 0
            if (folded && top) list.requestScrollToItem(0)
            seen[0] = folded
        }
        seen[1] = headRow
        Box {
            LazyColumn(Modifier.fillMaxSize().listHold(hold).rowDrag(drag), state = list, contentPadding = PaddingValues(bottom = VeloTheme.sizes.field + 28.bd)) { indexed(itemIndex) {
                if (headRow) item(key = "head:${folds[0]}", contentType = if (folded) HeadRow.Head else HeadRow.Left) { if (folded) head() }
                // Activity on: Rex for Mac lists every remote's reporting tabs in one list, by priority (#247).
                // Reordering the remotes (#317): the sidebar's rows, the removed one in its place. While one is lifted every
                // remote shows its row only, in the order the drag shows; their own fold states stay.
                val remoteLift = lift?.takeIf { it.group == REMOTES_GROUP }
                val remoteOrder = hosts.map { it.remote.id }
                // Move Up and Move Down go among the saved remotes, as in Settings: the removed row is no place, and "k of n"
                // counts only those the user has. The drag passes over it, since it shows.
                val savedOrder = hosts.filter { !it.removed }.map { it.remote.id }
                val remotesLiftable = rules.liftable(activityOnly, query.isNotBlank(), true, savedOrder.size)
                val remoteRows = remoteLift?.shown?.mapNotNull { id -> hosts.firstOrNull { it.remote.id == id } } ?: hosts
                if (activityOnly) activityList(hosts, query, motion, actions)
                else for (host in remoteRows) {
                    val remote = host.remote
                    // A remote's id is its row key: distinct for every row, the removed one included.
                    val key = remote.id
                    val expanded = key !in collapsed && remoteLift == null
                    if (remoteLift?.id == key) {
                        item(key = "h:$key") { DropSlot(56.bd, Modifier.reorderItem(this, motion)) }
                        continue
                    }
                    val state = host.state
                    val connected = state.status == "connected"
                    // What it lists when unfolded, whether it is folded or not: the core's rule folds a row only over
                    // something (RemoteTap.zig).
                    val foldedSessions = sidebarFolds.value.sessionsOf(key)
                    val groups = if (host.removed || host.sameServer) emptyList() else sessionGroups(state, host.active, foldedSessions, false, query)
                    val tap = if (host.sameServer) RemoteTap.Select else tapRules.remoteTap(RemoteRowFacts(connected, groups.size, host.needsAnswer, host.removed))
                    // Folded, the rows above it are the other remotes' rows (and the head's, where it is in the list).
                    val remoteTarget = if (remotesLiftable && !host.removed) LiftTarget(REMOTES_GROUP, key, remoteOrder, { "h:$it" }, 0,
                        foldedAt = remoteOrder.indexOf(key) + (if (headRow) 1 else 0)) else null
                    item(key = "h:$key") {
                        Offer(drag, "h:$key", remoteTarget)
                        KeepComposed("h:$key") { keeping }
                        val up = if (host.removed) null else remoteStep(rules, savedOrder, key, up = true)
                        val down = if (host.removed) null else remoteStep(rules, savedOrder, key, up = false)
                        val name = remote.label.ifEmpty { "Remote" }
                        Box(if (remoteLift != null) Modifier.reorderItem(this, motion) else Modifier) {
                            RemoteHeader(host, expanded, tap, actions,
                                onMoveUp = up?.let { { sendRemoteMove(savedOrder, it, name) } },
                                onMoveDown = down?.let { { sendRemoteMove(savedOrder, it, name) } },
                                menu = kept.remoteMenu == key, onMenu = { open -> kept.remoteMenu = if (open) key else null }) { collapsed = if (key in collapsed) collapsed - key else collapsed + key }
                        }
                    }
                    if (host.removed || host.sameServer) continue
                    val emptyRow = tapRules.emptyRow(EmptyRowFacts(connected, folded = !expanded, sessions = state.sessions.size,
                        listed = groups.size, filtering = query.isNotBlank()))
                    val readState = host.readState
                    fun tabRow(row: TabRow) = item(key = "t:$key${row.session}${row.tab}") {
                        val id = "$key${row.session}${row.tab}"
                        // The session's whole order, also while a filter hides rows: a hidden neighbour is still a place.
                        val order = sessionTabOrder(state, row.session)
                        val drawn = readState.activity(row, connected)
                        val shareLink = if (connected) copyableRexSessionLink(row.session, state.serverInstanceId, row.tab) else null
                        TabRowView(row, connected, drawn, tabMessage(state, row, drawn.block), revealed == id,
                            forward = tabStep(order, row.tab, true) != null, backward = tabStep(order, row.tab, false) != null,
                            transfer = canTransferTab(state, row.session, row.tab), onTransfer = { actions.transferTab(remote, row) },
                            homeScreen = actions.homeScreen, onAddToHomeScreen = { actions.addToHomeScreen(remote, row.session, row) },
                            onCopyLink = shareLink?.let { link -> { copyToClipboard(context, link) } },
                            tabStarts = { actions.tabStarts(remote) }, onNewTabWith = { start -> actions.newTabWith(remote, row.session, start) },
                            enterFullScreen = actions.enterFullScreen?.takeIf { host.active && row.shown && connected }?.let { enter -> { enter(remote, row) } },
                            onReveal = { show -> if (show) revealed = id else if (revealed == id) revealed = null },
                            onSelect = { revealed = null; actions.selectTab(remote, row) },
                            onRename = { revealed = null; actions.renameTab(remote, row) },
                            onMarkUnread = { readState.manual.mark(UnreadTarget(row.session, row.tab)) },
                            onMarkRead = { readState.markRead(row, connected) },
                            muted = host.mutedTabs?.isMuted(remote.url, row.tab) == true,
                            onSetMuted = { mute -> host.mutedTabs?.setMuted(remote.url, row.tab, mute) },
                            onMove = { forward -> actions.moveTab(remote, row, forward) },
                            onClose = { revealed = null; actions.closeTab(remote, row) },
                            others = order.size > 1, onCloseOthers = { revealed = null; actions.closeOtherTabs(remote, row) })
                    }
                    if (expanded) {
                        // The server's order, the one held after a move until the server lists it, or the one a drag shows.
                        val serverOrder = state.sessions.map { it.id }
                        val order = heldOrder(serverOrder, holds[key]) ?: serverOrder
                        val lifted = lift?.takeIf { it.group == key }
                        val shown = lifted?.shown ?: order
                        // While a header is lifted every session of its remote shows folded; their own fold states stay.
                        val shownGroups = sessionGroups(state, host.active, if (lifted != null) foldedSessions + serverOrder else foldedSessions, false, query)
                            .let { all -> if (shown == serverOrder) all else all.sortedBy { g -> shown.indexOf(g.id).let { if (it < 0) Int.MAX_VALUE else it } } }
                        val liftable = rules.liftable(activityOnly, query.isNotBlank(), connected, serverOrder.size)
                        // The tab rows above each header, which a lift folds away.
                        var rowsAbove = 0
                        for (group in shownGroups) {
                            val itemKey = "s:$key${group.id}"
                            val target = if (liftable) LiftTarget(key, group.id, order, { "s:$key$it" }, rowsAbove) else null
                            rowsAbove += group.rows.size
                            if (lifted?.id == group.id) {
                                item(key = itemKey) { DropSlot(44.bd, Modifier.reorderItem(this, motion)) }
                                continue
                            }
                            item(key = itemKey) {
                                Offer(drag, itemKey, target)
                                KeepComposed(itemKey) { keeping }
                                val up = if (connected) sessionStep(rules, shown, group.id, up = true) else null
                                val down = if (connected) sessionStep(rules, shown, group.id, up = false) else null
                                val shareLink = if (connected) copyableRexSessionLink(group.id, state.serverInstanceId) else null
                                SessionHeader(group, connected,
                                    onTap = {
                                        when (headerTap(group)) {
                                            HeaderTap.Collapse -> sidebarFolds.set(sidebarFolds.value.withSession(key, group.id, !group.collapsed))
                                            HeaderTap.Select -> actions.selectSession(remote, group.id)
                                        }
                                    },
                                    onNewTab = { actions.newTab(remote, group.id) },
                                    onRename = { actions.renameSession(remote, group) },
                                    onClose = { actions.closeSession(remote, group) },
                                    homeScreen = actions.homeScreen, onAddToHomeScreen = { actions.addToHomeScreen(remote, group.id, null) },
                                    onAddNewTabToHomeScreen = { actions.addNewTabToHomeScreen(remote, group.id) },
                                    onCopyLink = shareLink?.let { link -> { copyToClipboard(context, link) } },
                                    onMoveUp = up?.let { { sendMove(host, shown, it, group.label) } },
                                    onMoveDown = down?.let { { sendMove(host, shown, it, group.label) } },
                                    menu = kept.sessionMenu == key to group.id, onMenu = { open -> kept.sessionMenu = if (open) key to group.id else null },
                                    modifier = if (lifted != null) Modifier.reorderItem(this, motion) else Modifier)
                            }
                            group.rows.forEach(::tabRow)
                        }
                    }
                    // An offline row says so on its own line; under it only what it still has is listed.
                    when (emptyRow) {
                        EmptyRow.NewSession -> item(key = "e:$key") {
                            NewSessionButton(remote.label.ifEmpty { "Remote" }) { actions.newSession(remote) }
                        }
                        EmptyRow.NoMatch -> item(key = "e:$key") {
                            Text("No matching tab", color = c.secondary, style = VeloTheme.type.caption,
                                modifier = Modifier.padding(start = 20.bd, top = VeloTheme.sizes.cellInset, bottom = VeloTheme.sizes.menuPadding))
                        }
                        EmptyRow.None -> Unit
                    }
                }
                if (!activityOnly) {
                    if (actions.found.isNotEmpty()) {
                        item(key = "found") {
                            FoundOnTailnetHeader(actions.found.size, kept.foundExpanded) { kept.foundExpanded = !kept.foundExpanded }
                        }
                        if (kept.foundExpanded) items(actions.found, key = { "f:" + it.url }) { server ->
                            FoundServerRow(server, Modifier.testTag("found-row-${server.name}")) { actions.addFound(server) }
                        }
                    }
                    item(key = "add") {
                        ListRow(AddRemoteCommand, actions.addRemote, Modifier.testTag("add-remote-row"), minHeight = 48.bd,
                            leading = { Icon(Icons.Default.Add, null, Modifier.size(20.bd), tint = c.text) })
                    }
                }
            } }
            // The lifted header follows the finger over the list, under the Filter band.
            lift?.takeIf { it.group == REMOTES_GROUP }?.let { l ->
                val lifted = hosts.firstOrNull { it.remote.id == l.id }?.remote
                val name = lifted?.label?.ifEmpty { "Remote" }.orEmpty()
                LiftedRow(l, 56.bd, Modifier.testTag("lifted-$name"), start = 10.bd) {
                    Icon(painterResource(remoteIconDrawable(lifted?.icon.orEmpty(), forDevice = false)), null, Modifier.size(22.bd), tint = c.text)
                    Text(name, Modifier.weight(1f), style = VeloTheme.type.bodyStrong.naturalLines(), color = c.text, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            lift?.takeIf { it.group != REMOTES_GROUP }?.let { l ->
                val label = hosts.firstOrNull { it.remote.id == l.group }?.state?.sessions?.firstOrNull { it.id == l.id }?.label?.ifEmpty { "Session" }.orEmpty()
                LiftedRow(l, 44.bd, Modifier.testTag("lifted-$label")) {
                    Text(rememberTitleText(label), Modifier.weight(1f), style = VeloTheme.type.header.naturalLines(), color = c.text, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            // Where a screen reader hears a session's new place after Move Up or Move Down: a live region that is
            // there only while it has words, since one that comes is read, words or none.
            said?.let { words ->
                Box(Modifier.testTag("sidebar-moved-note").size(1.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = words
                })
            }
            // The field lies on a band of the sidebar's own colour, the board's 12 around it: rows that
            // scroll under it do not show beside or below it. The list's bottom padding keeps its last
            // row above the band.
            SearchField(query, { query = it }, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(c.surface).padding(12.bd).testTag("sidebar-filter"), placeholder = "Filter",
                inputModifier = Modifier.testTag("sidebar-filter-input").heightIn(min = 21.bd))
        }
    }, notices = notices?.let { content ->
        {
            // On the band under the field, the board's 12 from its edges: the list above grows shorter.
            SidebarNotices(12.bd, VeloTheme.sizes.gap, content)
        }
    })
}

/**
 * The sidebar's app controls: toggle and pin lead, and the capsule of update, Activity, palette and Settings sits at the right, wrapping below when they do not share a row.
 */
@Composable
private fun SidebarToolbar(
    updateAvailable: String?, docked: Boolean?, activityOnly: Boolean, anyUnread: Boolean, settingsBadge: Boolean,
    actions: SidebarActions, toggleActivity: () -> Unit,
) {
    val gap = 8.bd
    Layout(
        content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(ImageVector.vectorResource(R.drawable.ic_toolbar_sidebar), "Toggle Sidebar", actions.toggleSidebar,
                    Modifier.testTag("sidebar-toggle"))
                if (docked != null) {
                    Spacer(Modifier.width(gap))
                    GlassIconSwitch(if (docked) Icons.Filled.PushPin else Icons.Outlined.PushPinOutline, DockSidebarSwitch, docked,
                        { actions.toggleDock() }, Modifier.testTag("sidebar-dock"))
                }
            }
            BoxWithConstraints {
                val sizes = VeloTheme.sizes
                val end = ((sizes.capsule - sizes.control) / 2).coerceAtLeast(0.dp)
                val needed = sizes.control * (if (updateAvailable != null) 4 else 3) + end * 2
                val scroll = rememberScrollState()
                // Full-size cells stay intact on a very narrow sidebar; the capsule scrolls only when it overflows it.
                GlassCapsule((if (maxWidth < needed) Modifier.horizontalScroll(scroll) else Modifier).testTag("sidebar-actions")) {
                    if (updateAvailable != null) {
                        CapsuleIcon(painterResource(R.drawable.ic_toolbar_update), "Update Velo", actions.openUpdates,
                            Modifier.testTag("update-button"), stateDescription = "Version $updateAvailable available")
                    }
                    // Rex for Mac draws eye while Activity is off and eye.fill while it is on; on, its cell is the accent (#660).
                    CapsuleIcon(painterResource(if (activityOnly) R.drawable.ic_toolbar_eye_fill else R.drawable.ic_toolbar_eye),
                        "Toggle Activity", toggleActivity, Modifier.testTag("activity-toggle"), selected = activityOnly,
                        accent = true, badge = anyUnread, stateDescription = if (activityOnly) "On" else "Off")
                    CapsuleIcon(painterResource(R.drawable.ic_toolbar_command), "Command Palette", actions.openPalette,
                        Modifier.testTag("command-palette-button"))
                    CapsuleIcon(painterResource(R.drawable.ic_toolbar_gear), "Settings", actions.openSettings, Modifier.testTag("settings-gear"),
                        badge = settingsBadge, stateDescription = if (settingsBadge) "Update available" else null,
                        badgeModifier = Modifier.testTag("update-dot"))
                }
            }
        },
        modifier = Modifier.testTag("sidebar-toolbar").fillMaxWidth().heightIn(min = 72.bd)
            .padding(start = 12.bd, end = 12.bd, top = 10.bd, bottom = 6.bd),
    ) { (leading, capsule), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val left = leading.measure(loose)
        val right = capsule.measure(loose)
        val width = constraints.maxWidth
        // Measure the groups independently: a narrow dock can wrap the whole capsule without shrinking a button.
        val rowHeight = maxOf(left.height, right.height)
        val gapPx = gap.roundToPx()
        val wraps = left.width + right.width > width
        val height = constraints.constrainHeight(if (wraps) rowHeight + gapPx + right.height else rowHeight)
        layout(width, height) {
            left.placeRelative(0, Alignment.CenterVertically.align(left.height, rowHeight))
            right.placeRelative(width - right.width, if (wraps) rowHeight + gapPx else Alignment.CenterVertically.align(right.height, height))
        }
    }
}

/**
 * The sidebar's notices, [gap] apart, centred [padding] from its sides and foot, as one node that [SidebarColumn] places: so a keyboard that opens
 * from the Filter field moves them together, and a screen reader does not read a live region again (#195). The height
 * they are given is the room above the Filter's band. Where two or more are taller, those without a control
 * ([waitsIn]) wait, the oldest first, until the rest fit or one is left (#240): the rule of the pane column's notices
 * (#192). A waiting notice is not placed, and its [NoticeWait] says so. They fit where they end above the field itself,
 * over the band's padding at most. One left that is still taller has an error notice show one line
 * ([LocalErrorNoticeLines]), the screen reader still hearing all of it, as #227 cuts a long error over the key bar; a
 * notice that still does not fit keeps its height and runs on over the band.
 */
@Composable
private fun SidebarNotices(padding: Dp, gap: Dp, content: @Composable () -> Unit) {
    // Whether the notice left alone is taller than the room: an error notice then shows one line. Its height as asked
    // stays that of its full lines, so this does not change as it shrinks.
    var short by remember { mutableStateOf(false) }
    // No modifier: a node around them would be taller than it was let be too, and Compose would centre them in it.
    Layout({ CompositionLocalProvider(LocalErrorNoticeLines provides if (short) 1 else ErrorNoticeLines, content = content) }) { measurables, constraints ->
        val side = padding.roundToPx()
        val width = (constraints.maxWidth - side * 2).coerceAtLeast(0)
        val between = gap.roundToPx()
        // With the padding under them; nothing for none.
        fun heightOf(heights: List<Int>) = if (heights.isEmpty()) 0 else heights.sum() + between * (heights.size - 1) + side
        // The room above the band, and the band's top padding: the field itself starts under that.
        val room = if (constraints.hasBoundedHeight) constraints.maxHeight + side else Constraints.Infinity
        fun fits(notices: List<Measurable>) = heightOf(notices.map { it.maxIntrinsicHeight(width) }) - side <= room
        // Only by their intrinsic heights until the notices that wait are known, since each is measured once.
        var shown = measurables
        for (m in measurables.filter { it.parentData is NoticeWait }.sortedBy { (it.parentData as NoticeWait).since }) {
            if (shown.size < 2 || fits(shown)) break
            shown = shown.filter { it !== m }
        }
        measurables.forEach { m -> (m.parentData as? NoticeWait)?.onScreen(shown.any { it === m }) }
        val tooTall = shown.size == 1 && !fits(shown)
        if (short != tooTall) short = tooTall
        val notices = shown.map { it.measure(Constraints(maxWidth = width)) }
        val height = heightOf(notices.map { it.height })
        // Their own height, even past the room: [SidebarColumn] places them by it.
        layout(constraints.maxWidth, height) {
            var y = 0
            notices.forEach {
                it.placeRelative(side + (width - it.width) / 2, y)
                y += it.height + between
            }
        }
    }
}

/**
 * The sidebar's column: its [head] (the toolbar and This Device), then its [body] (the list, the Filter field at its
 * foot) in the height left, and the [notices] at its foot, which the body makes room for while it keeps [least] beside
 * them ([sidebarBodyHeight]). Where the head would leave the body less than that, the body gets the head to show as
 * its list's first row, folded (#209, [sidebarFoldsHead]): the band then keeps its row in landscape with the keyboard
 * up, and the notices, which lie just above the band where they do not fit under it ([sidebarNoticesTop]), stay off
 * the toolbar's buttons. [headHeight] is the head's height in px wherever it was last laid out, -1 before that: the
 * first pass of a short sidebar lays the head out above the list, and the next folds it.
 *
 * The notices are the same children whichever way they lie, so a keyboard that opens from the Filter field only places
 * them again (#195): they are not composed elsewhere, which a screen reader would read again, nor over the field, which
 * Compose then leaves out of what a screen reader sees, taking the field's focus away. They are composed with the
 * column, not where it measures, so a notice that moves in from the pane column is made before the one there goes
 * ([HeardNotices]). The Filter field stays where it is in the body as the head folds, so it keeps its focus too. Only
 * a column shorter than the band, or notices taller than the room above it ([SidebarNotices] lets some wait first, #240),
 * has them over the band. The notices keep their own height: only the body is cut.
 */
@Composable
private fun SidebarColumn(least: Dp, modifier: Modifier, headHeight: Int, head: @Composable () -> Unit,
                          body: @Composable (head: @Composable () -> Unit, folded: Boolean) -> Unit, notices: (@Composable () -> Unit)?) {
    // One head, moved between its place above the list and the list's first row, so that its nodes, and a screen
    // reader's focus on one of them, stay as it folds and unfolds (#239, [SidebarHeadAndBody]).
    val current = rememberUpdatedState(head)
    val moving = remember { movableContentOf { current.value() } }
    Layout(listOf({ SidebarHeadAndBody(least, headHeight, moving, body) }, notices ?: {}), modifier) { (inner, notes), constraints ->
        val width = constraints.maxWidth
        val band = least.roundToPx()
        // The notices learn the room above the band as the height they may take ([SidebarNotices]); none where the
        // column is shorter than the band, which leaves them at its foot.
        val above = if (constraints.hasBoundedHeight) constraints.maxHeight - band else 0
        val stack = notes.map { it.measure(Constraints(maxWidth = width, maxHeight = if (above > 0) above else Constraints.Infinity)) }
        // Their own height, which may pass the room they were given.
        val stackHeight = stack.sumOf { it.measuredHeight }
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else headHeight.coerceAtLeast(0) + band + stackHeight
        // The head and the body take the height the notices leave under the band, or all of it: folded, the head asks
        // nothing of its own ([sidebarBodyHeight] with no head). The inner column folds it where it leaves the body less.
        val room = sidebarBodyHeight(height, 0, stackHeight, band)
        val column = inner.map { it.measure(Constraints(maxWidth = width, minHeight = room, maxHeight = room)) }
        val all = column + stack
        layout(constraints.constrainWidth(all.maxOfOrNull { it.width } ?: 0), constraints.constrainHeight(height)) {
            column.forEach { it.placeRelative(0, 0) }
            // Placed last, so over the body when it keeps the height under them.
            var at = sidebarNoticesTop(height, 0, stackHeight, band)
            // Compose centres a node taller than it was let be on the height it was let have: placed back to its top.
            stack.forEach { it.placeRelative(0, at - (it.height - it.measuredHeight) / 2); at += it.measuredHeight }
        }
    }
}

/**
 * The head over the body in the height [SidebarColumn] gives them, or, where the head would leave the body less than
 * the Filter's band ([least]), the body alone with the head folded into its list ([sidebarFoldsHead]). Composed where
 * it measures, so the head goes where the height of this very pass says.
 *
 * The head moves, nodes and all, only where the part that has it lets it go before the other takes it. So a folding
 * pass composes the place above the list first, and an unfolding pass the body first: the list's row then lets the head
 * go as the list measures, and the place above takes it, in the height it had ([headHeight], #239). The pass after puts
 * the head before the body again, in the order a keyboard's focus follows.
 */
@Composable
private fun SidebarHeadAndBody(least: Dp, headHeight: Int, head: @Composable () -> Unit,
                               body: @Composable (head: @Composable () -> Unit, folded: Boolean) -> Unit) {
    // Whether the last pass had the head folded.
    val last = remember { booleanArrayOf(false) }
    // Read where it measures: an unfolding pass changes it, so that the next pass puts the head first again.
    val settle = remember { mutableIntStateOf(0) }
    SubcomposeLayout { constraints ->
        settle.intValue
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val folded = headHeight >= 0 && sidebarFoldsHead(height, headHeight, least.roundToPx())
        val unfolding = last[0] && !folded
        last[0] = folded
        fun body(bodyHeight: Int) = subcompose(SidebarSlot.Body) { body(head, folded) }
            .map { it.measure(Constraints(maxWidth = width, minHeight = bodyHeight, maxHeight = bodyHeight)) }
        fun top() = subcompose(SidebarSlot.Head) { if (!folded) head() }.map { it.measure(Constraints(maxWidth = width, maxHeight = height)) }
        val top: List<Placeable>
        val inside: List<Placeable>
        if (unfolding) {
            inside = body((height - headHeight).coerceAtLeast(0))
            top = top()
            settle.intValue++
        } else {
            // The place above the list lets the head go before the list takes it, so a folding head is moved too.
            top = top()
            inside = body((height - top.sumOf { it.height }).coerceAtLeast(0))
        }
        layout(width, height) {
            var y = 0
            (top + inside).forEach { it.placeRelative(0, y); y += it.height }
        }
    }
}

/** The parts of [SidebarHeadAndBody], each composed where it measures. */
private enum class SidebarSlot { Head, Body }

/** What the list's first row holds: the folded head, or nothing in the pass the head leaves it ([SidebarHeadAndBody]). */
private enum class HeadRow { Head, Left }

/**
 * Activity's list (#247): every reporting tab of every connected remote of [hosts] in one list with no remote headers,
 * by [ActivityPriority], an empty group hidden with its title ([activityGroups]). A tab that moves to another group
 * keeps its key, so its row slides over the others to its new place on Rex for Mac's spring, and the rest close up on
 * the same curve; a new row fades in. Nothing moves while the system's animations are off ([motion]).
 */
private fun LazyListScope.activityList(hosts: List<SidebarHost>, query: String, motion: Float, actions: SidebarActions) {
    val sources = hosts.filter { !it.removed && !it.sameServer && it.state.status == "connected" }.map { host ->
        ActivitySource(host.remote.id, host.state, host.active, host.readState.entered) { host.readState.activity(it, true) }
    }
    val byId = hosts.associateBy { it.remote.id }
    val groups = activityGroups(sources, query)
    // The list keeps its first row in view as rows come and go: this row stays first, so a group that appears above
    // the others shows at the top rather than above the view.
    item(key = "activity-top") { Spacer(Modifier.height(4.bd)) }
    for (group in groups) {
        item(key = "p:${group.priority}") { ActivityGroupHeader(group.priority, Modifier.activityItem(this, motion)) }
        for (entry in group.entries) item(key = "a:${entry.key}") {
            val host = byId.getValue(entry.host)
            val row = entry.row
            ActivityRow(entry, motion, Modifier.zIndex(if (rememberLifted(entry.priority, motion)) 1f else 0f).activityItem(this, motion),
                onSelect = { actions.selectActivity(host.remote, row, entry.drawn.block) },
                onTransfer = if (canTransferTab(host.state, row.session, row.tab)) ({ actions.transferTab(host.remote, row) }) else null,
                onRename = { actions.renameTab(host.remote, row) },
                onMarkUnread = { host.readState.manual.mark(UnreadTarget(row.session, row.tab)) },
                onMarkRead = { host.readState.markRead(row, connected = true) },
                onClose = { actions.closeTab(host.remote, row) },
                // As the session list's row: the session's whole order, whatever the Activity list shows of it.
                others = sessionTabOrder(host.state, row.session).size > 1, onCloseOthers = { actions.closeOtherTabs(host.remote, row) },
                homeScreen = actions.homeScreen, onAddToHomeScreen = { actions.addToHomeScreen(host.remote, row.session, row) },
                shareLink = copyableRexSessionLink(row.session, host.state.serverInstanceId, row.tab))
        }
    }
    if (groups.isEmpty()) item(key = "e:activity") {
        Text(activityEmptyNote(query, sources.isNotEmpty()), color = VeloTheme.surface.secondary, style = VeloTheme.type.caption,
            modifier = Modifier.padding(start = 20.bd, top = VeloTheme.sizes.cellInset, bottom = VeloTheme.sizes.menuPadding))
    }
}

/** Rex for Mac's sidebar spring, measured on build 2185 (#247): a damping ratio of about 0.98 at about 28 rad/s. */
private const val ActivityDamping = 0.98f
private const val ActivityStiffness = 784f

/** How long a new row of Activity takes to fade in, and a row that leaves to fade out. */
private const val ActivityFadeInMs = 300
private const val ActivityFadeOutMs = 200

/** An item of Activity's list that moves, comes and goes as Rex for Mac's rows do; still while animations are off. */
private fun Modifier.activityItem(scope: LazyItemScope, motion: Float): Modifier = with(scope) {
    if (!animates(motion)) animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = null)
    else animateItem(fadeInSpec = tween(ActivityFadeInMs), fadeOutSpec = tween(ActivityFadeOutMs),
        placementSpec = spring(ActivityDamping, ActivityStiffness, IntOffset.VisibilityThreshold))
}

/** How long a screen reader's note of a session's new place stays, after it is said. */
private const val SESSION_MOVED_NOTE_MS = MOVED_NOTE_MS

/** How far the list scrolls a frame at most under a lifted header held at its edge, in the board's dp. */
private const val AutoScrollStep = 12

/**
 * A row of a group while one of its rows is lifted (#316): it slides to its new place on Activity's spring, still
 * while animations are off ([motion]). Nothing comes or goes while a row is lifted.
 */
private fun Modifier.reorderItem(scope: LazyItemScope, motion: Float): Modifier = with(scope) {
    animateItem(fadeInSpec = null, fadeOutSpec = null,
        placementSpec = if (animates(motion)) spring(ActivityDamping, ActivityStiffness, IntOffset.VisibilityThreshold) else null)
}

/**
 * Whether a row that moved to another group ([priority]) is still on its way: it passes over the rows between. From the
 * frame its group changes, for as long as the spring takes at the system's animation scale ([motion]).
 */
@Composable
private fun rememberLifted(priority: ActivityPriority, motion: Float): Boolean {
    var last by remember { mutableStateOf(priority) }
    var lifted by remember { mutableStateOf(false) }
    LaunchedEffect(priority) {
        if (last == priority) return@LaunchedEffect
        lifted = true
        last = priority
        if (animates(motion)) delay((ActivityLiftMs * motion).toLong())
        lifted = false
    }
    return lifted || last != priority
}

/** About as long as the spring takes to settle. */
private const val ActivityLiftMs = 450L

/**
 * The title of one of Activity's groups: small and grey, as in Rex for Mac; Blocked's has a red dot beside it. The
 * heading says the title itself, the text hidden (#287): Compose leaves out a node that a later one covers whole, so a
 * title half under the Filter field was a heading with no name. Only a merging node cut by the list's edge keeps its covered
 * parts, as a working row with its capsule is there; the title is too short for that.
 */
@Composable
private fun ActivityGroupHeader(priority: ActivityPriority, modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    Row(modifier.testTag("activity-group-${priority.title}").fillMaxWidth().heightIn(min = 36.bd)
        .semantics(mergeDescendants = true) { contentDescription = priority.title; heading() }
        .padding(start = 20.bd, end = 20.bd, top = 12.bd, bottom = 4.bd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.bd)) {
        Text(priority.title, Modifier.testTag("activity-group-title-${priority.title}").saidBy(priority.title),
            style = VeloTheme.type.caption.copy(fontWeight = FontWeight.Medium).naturalLines(), color = c.secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (priority == ActivityPriority.Blocked) Box(Modifier.size(6.bd).background(c.danger, CircleShape))
    }
}

/**
 * A session's header (Sidebar board, session-header): its label (a tap collapses or expands its
 * tabs, or selects a session that shows none: [headerTap]) with the chevron that says which, `+`
 * for a new tab in it, and a `…` menu ([sessionMenu]). The remote must be [connected] for `+` and
 * the menu's items. The header says its label itself, the label's text hidden (#279): Compose leaves out a node that a
 * later one covers whole, so a header half under the Filter field was a heading with no name.
 */
@Composable
private fun SessionHeader(
    group: SessionGroup, connected: Boolean, onTap: () -> Unit, onNewTab: () -> Unit, onRename: () -> Unit, onClose: () -> Unit,
    onMoveUp: (() -> Unit)? = null, onMoveDown: (() -> Unit)? = null,
    /** Add to Home Screen and Add New Tab to Home Screen ([sessionMenu]'s homeScreen) and what they do. */
    homeScreen: Boolean? = null, onAddToHomeScreen: () -> Unit = {}, onAddNewTabToHomeScreen: () -> Unit = {},
    onCopyLink: (() -> Unit)? = null,
    /** Whether its `…` menu is open ([SidebarState.sessionMenu]), and how to open and shut it. */
    menu: Boolean, onMenu: (Boolean) -> Unit, modifier: Modifier = Modifier,
) {
    val folds = headerTap(group) == HeaderTap.Collapse
    val label = group.label
    val button = Modifier.size(40.bd, 44.bd)
    // A screen reader moves the session as the menu does; a move past an end is left out (#316).
    val moves = listOfNotNull(
        onMoveUp?.let { move -> CustomAccessibilityAction(MoveUpCommand) { move(); true } },
        onMoveDown?.let { move -> CustomAccessibilityAction(MoveDownCommand) { move(); true } },
    )
    Row(
        modifier.testTag("session-header-$label").fillMaxWidth().height(44.bd)
            .clickable(onClickLabel = if (!folds) "Select" else if (group.collapsed) "Expand" else "Collapse", onClick = onTap)
            .semantics { contentDescription = label; heading(); if (moves.isNotEmpty()) customActions = moves }
            .padding(start = 20.bd, end = 4.bd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.bd),
    ) {
        Text(rememberTitleText(label), Modifier.weight(1f).testTag("session-name-$label").saidBy(label), style = VeloTheme.type.header.naturalLines(),
            color = VeloTheme.surface.textOnRaised, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // The chevron says what a tap on the header does; the header takes the tap.
        if (folds) Box(button.testTag("session-collapse-$label"), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.ExpandMore, null, Modifier.size(VeloTheme.sizes.iconSmall).rotate(if (group.collapsed) -90f else 0f),
                tint = VeloTheme.surface.secondary)
        }
        RowIconButton(Icons.Default.Add, newTabDescription(label), onNewTab, button.testTag("session-new-tab-$label"), enabled = connected)
        Box {
            // While its menu is open the button keeps a glass ground (SbSessionMenu).
            RowIconButton(Icons.Default.MoreHoriz, sessionMenuDescription(label), { onMenu(true) }, button.testTag("session-menu-$label")
                .then(if (menu) Modifier.background(VeloTheme.surface.glass, rounded(20.bd)) else Modifier))
            VeloMenu(menu, onDismissRequest = { onMenu(false) }) {
                for (item in sessionMenu(connected, up = onMoveUp != null, down = onMoveDown != null, homeScreen = homeScreen, copyLink = onCopyLink != null)) {
                    val close = item.action == SessionAction.Close
                    VeloMenuItem(item.label, {
                        onMenu(false)
                        when (item.action) {
                            SessionAction.Rename -> onRename()
                            SessionAction.MoveUp -> onMoveUp?.invoke()
                            SessionAction.MoveDown -> onMoveDown?.invoke()
                            SessionAction.AddToHomeScreen -> onAddToHomeScreen()
                            SessionAction.AddNewTabToHomeScreen -> onAddNewTabToHomeScreen()
                            SessionAction.CopyLink -> onCopyLink?.invoke()
                            SessionAction.Close -> onClose()
                        }
                    }, icon = when (item.action) {
                        SessionAction.Rename -> Icons.Default.Edit
                        SessionAction.MoveUp -> Icons.Default.ArrowUpward
                        SessionAction.MoveDown -> Icons.Default.ArrowDownward
                        SessionAction.AddToHomeScreen, SessionAction.AddNewTabToHomeScreen -> Icons.AutoMirrored.Filled.AddToHomeScreen
                        SessionAction.CopyLink -> Icons.Outlined.Link
                        SessionAction.Close -> Icons.Default.Close
                    }, enabled = item.enabled, destructive = close, note = item.note)
                }
            }
        }
    }
}

/**
 * A tab's row ([TabListRow]): its tile ([tabTile]), name, what its program reports and its folder,
 * and at its end what the program does now ([rowMark]). A tap selects it, a long press opens its
 * menu ([tabMenu]). The shown tab's row has an X; any other shows Rename and Close after a left swipe
 * ([TabRow.closeControl], [TabSwipeRules]) until a right swipe or a tap takes them away, and a swipe that
 * goes on past the full point closes the tab when it is let go there, Close filling the swiped area
 * meanwhile (#662). A screen reader has Rename and Close as actions of the row (Rename alone where the X closes). As in Rex for
 * Mac, the tile of a tab with an unread waiting or failed report bounces ([bouncesIcon]) and a
 * waiting program's [message] takes turns with the name ([showsTicker]).
 */
@Composable
private fun TabRowView(
    row: TabRow, connected: Boolean, activity: TabActivity, message: String?, revealed: Boolean,
    forward: Boolean, backward: Boolean, onReveal: (Boolean) -> Unit,
    transfer: Boolean, onTransfer: () -> Unit,
    onSelect: () -> Unit, onRename: () -> Unit, onMove: (forward: Boolean) -> Unit, onClose: () -> Unit,
    onMarkUnread: () -> Unit,
    onMarkRead: () -> Unit,
    muted: Boolean = false,
    onSetMuted: (Boolean) -> Unit = {},
    /** Close Other Tabs ([tabMenu]'s others: the session has another tab) and what it does. */
    others: Boolean = false, onCloseOthers: () -> Unit = {},
    /** Add to Home Screen ([tabMenu]'s homeScreen) and what it does. */
    homeScreen: Boolean? = null, onAddToHomeScreen: () -> Unit = {},
    onCopyLink: (() -> Unit)? = null,
    /** The remote's saved shells and commands, read as the menu opens, and New Tab with… one of them (#672). */
    tabStarts: () -> List<TabStart> = { emptyList() }, onNewTabWith: (TabStart) -> Unit = {},
    enterFullScreen: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    // New Tab with…: its menu lists the saved entries in the place of the tab menu.
    var picking by remember { mutableStateOf(false) }
    val threshold = with(LocalDensity.current) { 40.dp.toPx() }
    val shown by rememberUpdatedState(revealed)
    val feel = rememberFeel()
    // Felt, and closed by a swipe, only where the row swipes: the shown tab has its X, and offline there is no Close (#309).
    val swipes by rememberUpdatedState(row.closeControl == CloseControl.Swipe && connected)
    val reveal by rememberUpdatedState(onReveal)
    val closeTab by rememberUpdatedState(onClose)
    val rules by rememberUpdatedState(LocalTabSwipeRules.current)
    // Where the drag under way would leave the row, null while there is none, and how far it went in px (#662).
    var dragging by remember { mutableStateOf<TabSwipe?>(null) }
    var dragged by remember { mutableFloatStateOf(0f) }
    val showing = if (swipes) dragging ?: if (revealed) TabSwipe.Buttons else TabSwipe.Hidden else TabSwipe.Hidden
    val since = activity.since
    val age = if (connected && since != null && activity.indicator != TabIndicator.Idle) {
        val reportAge by produceState(reportAge(since, System.currentTimeMillis()), since) {
            while (true) {
                value = reportAge(since, System.currentTimeMillis())
                delay(1_000)
            }
        }
        reportAge
    } else {
        null
    }
    // One status for the row: the tile's dot, the mark at its end and the second line say it together.
    val mark = activity.indicator
    val subtitle = tabRowSubtitle(mark, age, row.folder)
    val motion = rememberAnimatorScale()
    val ticker = message?.takeIf { connected && showsTicker(activity.badge, it) }
    val type = VeloTheme.type
    val tile = tabTile(row, activity)
    val said = tabRowTileSpeech(tile, activity.icon ?: row.icon, row.name, activity.badge, mark)
    val id = row.tab
    // A screen reader renames and closes the tab from the row, not by swiping (#662). The shown tab's X is its Close already.
    val actions = if (!connected) emptyList()
        else listOfNotNull(CustomAccessibilityAction("Rename") { onRename(); true },
            CustomAccessibilityAction("Close") { onClose(); true }.takeIf { row.closeControl != CloseControl.X })
    Box {
        TabListRow(row.name, onSelect, Modifier.padding(horizontal = 8.bd).pointerInput(threshold) {
            detectHorizontalDragGestures(onDragStart = { dragged = 0f },
                onDragEnd = {
                    val place = rules.step(shown, dragged, dragged, threshold, size.width.toFloat()).place
                    dragging = null
                    if (place == TabSwipe.Close && swipes) closeTab() else reveal(place != TabSwipe.Hidden)
                },
                onDragCancel = { dragging = null }) { _, dx ->
                val step = rules.step(shown, dragged, dragged + dx, threshold, size.width.toFloat())
                dragged += dx
                if (swipes) {
                    step.feel?.let(feel)
                    dragging = step.place
                }
            }
        }.semantics { if (actions.isNotEmpty()) customActions = actions }, subtitle = subtitle, subtitleSaid = progressSaid(tile, subtitle, PercentAt.AfterState), selected = row.shown, onLongClick = { menu = true }, id = id, titleSaid = said.nameSaid,
            // The row says the tile's words, so they stay with it half under the Filter field (#238).
            tileSaid = listOfNotNull(said.description, said.state, "Muted".takeIf { muted }), drawnTitle = row.title,
            titleContent = if (ticker != null) {
                { TitleTicker(row.title, ticker, type.body.naturalLines(), VeloTheme.surface.text, motion) }
            } else null,
            tile = {
                TabTile(tile.icon, tileConfiguration(TabTilePlace.Sidebar), Modifier.offset(y = tileRowDrop(tile.panes).bd).tileRowRoom(),
                    byFace = true, panes = tile.panes, behind = tile.behind,
                    dot = tile.dot, ring = tabRowFill(row.shown), tag = "tab-tile-$id", contentDescription = null,
                    progress = tile.progress, attentionScale = if (connected && bouncesIcon(activity.badge)) motion else 0f)
            }, trailing = {
                if (muted) Icon(Icons.AutoMirrored.Filled.VolumeOff, null,
                    Modifier.size(VeloTheme.sizes.statusIcon).testTag("tab-muted-$id"), tint = VeloTheme.surface.secondary)
                // The second line says what the program does now: the marks are drawn only (#150).
                when (rowMark(mark, tile)) {
                    RowMark.Working -> WorkingDots(5.bd, 4.bd, Modifier.testTag("tab-working-$id").padding(end = 8.bd), description = null)
                    RowMark.Waiting -> Box(Modifier.padding(end = 10.bd).testTag("tab-attention-$id").size(9.bd)
                        .background(VeloTheme.surface.warning, CircleShape))
                    RowMark.Offline -> OfflineMark(description = null)
                    null -> Unit
                }
                when (row.closeControl) {
                    CloseControl.X -> RowIconButton(Icons.Default.Close, closeTabDescription(row.name), onClose,
                        Modifier.size(40.bd, 44.bd).testTag("tab-close-$id"), enabled = connected)
                    CloseControl.Swipe -> if (showing == TabSwipe.Buttons) {
                        VeloButton("Rename", onRename, tag = "tab-rename-$id")
                        VeloButton("Close", onClose, kind = ButtonKind.Destructive, tag = "tab-swipe-close-$id")
                    }
                }
            })
        if (showing == TabSwipe.Close) {
            // Past the full point Close fills the swiped area: letting go here closes the tab (#662).
            val fill = with(LocalDensity.current) { (-dragged).coerceAtLeast(0f).toDp() }
            Box(Modifier.matchParentSize().padding(horizontal = 8.bd), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.testTag("tab-swipe-fill-$id").fillMaxHeight().width(fill).clip(Capsule).background(VeloTheme.surface.danger)
                    .semantics { hideFromAccessibility() }, contentAlignment = Alignment.Center) {
                    // The words of the buttons it takes over ([VeloButton]'s), so they do not shrink as it does.
                    Text("Close", style = type.body.copy(fontWeight = FontWeight.Medium), color = VeloTheme.surface.onDanger, maxLines = 1)
                }
            }
        }
        // The remote's entries are read from the store each time a menu opens, so one saved in Settings shows the next time.
        val starts = if (menu || picking) tabStarts() else emptyList()
        VeloMenu(menu, onDismissRequest = { menu = false }) {
            enterFullScreen?.let { enter ->
                VeloMenuItem(EnterTabFullScreen, { menu = false; enter() }, icon = Icons.Default.Fullscreen)
            }
            for (item in tabMenu(connected, forward, backward, transfer, homeScreen, unread = activity.badge != null,
                muted = muted, others = others, newTabWith = starts.isNotEmpty(), copyLink = onCopyLink != null)) {
                val close = item.action == TabAction.Close || item.action == TabAction.CloseOthers
                // The list runs top to bottom, so forward points down and backward up.
                val icon = when (item.action) {
                    TabAction.NewTabWith -> Icons.Default.Add
                    TabAction.Rename -> Icons.Default.Edit
                    TabAction.MarkUnread -> Icons.Default.MarkEmailUnread
                    TabAction.MarkRead -> Icons.Default.MarkEmailRead
                    TabAction.Mute -> Icons.AutoMirrored.Filled.VolumeOff
                    TabAction.Unmute -> Icons.AutoMirrored.Filled.VolumeUp
                    TabAction.MoveForward -> Icons.Default.ArrowDownward
                    TabAction.MoveBackward -> Icons.Default.ArrowUpward
                    TabAction.Transfer -> Icons.Default.DriveFileMove
                    TabAction.AddToHomeScreen -> Icons.AutoMirrored.Filled.AddToHomeScreen
                    TabAction.CopyLink -> Icons.Outlined.Link
                    TabAction.Close, TabAction.CloseOthers -> Icons.Default.Close
                }
                val spoken = item.label.takeIf { item.action == TabAction.MarkUnread || item.action == TabAction.MarkRead }
                VeloMenuItem(item.label, {
                    menu = false
                    when (item.action) {
                        TabAction.NewTabWith -> picking = true
                        TabAction.Rename -> onRename()
                        TabAction.MarkUnread -> onMarkUnread()
                        TabAction.MarkRead -> onMarkRead()
                        TabAction.Mute -> onSetMuted(true)
                        TabAction.Unmute -> onSetMuted(false)
                        TabAction.MoveForward -> onMove(true)
                        TabAction.MoveBackward -> onMove(false)
                        TabAction.Transfer -> onTransfer()
                        TabAction.AddToHomeScreen -> onAddToHomeScreen()
                        TabAction.CopyLink -> onCopyLink?.invoke()
                        TabAction.Close -> onClose()
                        TabAction.CloseOthers -> onCloseOthers()
                    }
                }, icon = icon, enabled = item.enabled, destructive = close, note = item.note, contentDescription = spoken)
            }
        }
        VeloMenu(picking && starts.isNotEmpty(), onDismissRequest = { picking = false }) {
            for (start in starts) {
                VeloMenuItem(start.name, { picking = false; onNewTabWith(start) }, icon = Icons.Default.Add, enabled = connected, lines = 1,
                    note = tabStartNote(start, starts))
            }
        }
    }
}

/** One disclosure control; the badge describes the unsaved list and has no action of its own. */
@Composable
private fun FoundOnTailnetHeader(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val c = VeloTheme.surface
    val title = "FOUND ON TAILNET"
    val number = count.toString()
    Row(
        Modifier.testTag("found-on-tailnet-header").fillMaxWidth().heightIn(min = 48.bd.coerceAtLeast(MinTouch)).clip(Capsule)
            .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse" else "Expand", onClick = onToggle)
            .semantics {
                heading()
                contentDescription = "Found on tailnet, $count ${if (count == 1) "server" else "servers"}"
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
            .padding(horizontal = 20.bd, vertical = 4.bd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.bd),
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.bd)) {
            Text(title, Modifier.weight(1f, fill = false).saidBy(title), style = VeloTheme.type.eyebrow.naturalLines(), color = c.secondary)
            TagBadge(number, Modifier.saidBy(number))
        }
        Icon(if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null, Modifier.size(VeloTheme.sizes.iconSmall), tint = c.secondary)
    }
}

/** A Rex server found on the tailnet (Sidebar board, found-row): one tap saves it as a remote. */
@Composable
fun FoundServerRow(server: DiscoveredServer, modifier: Modifier = Modifier, onAdd: () -> Unit) {
    ListRow(server.name, onAdd, modifier, onClickLabel = "Add remote", minHeight = 48.bd,
        leading = { Icon(Icons.Default.Add, null, Modifier.size(20.bd), tint = VeloTheme.surface.text) })
}

/**
 * This Device (Sidebar board, this-device-row): the app's own tailnet node, with a line under it.
 * It has no connection and no sessions; a tap opens its own screen.
 */
@Composable
internal fun DeviceHeader(device: DeviceRow, onClick: () -> Unit) {
    val c = VeloTheme.surface
    val type = VeloTheme.type
    val line = VeloTheme.sizes.edge
    // A compact two-line control above the scrolling remote list, not a full-height list row.
    Row(Modifier.padding(horizontal = 12.bd).testTag("this-device-row").fillMaxWidth()
        .drawBehind { drawRect(c.divider, Offset(0f, size.height - line.toPx()), Size(size.width, line.toPx())) }
        .clickable(role = Role.Button, onClickLabel = "Open Tailscale settings", onClick = onClick)
        // The row says the name, the address and the dot's state; the texts and the dot are hidden from
        // accessibility, or a screen reader would say them as well (#134). Compose leaves out a node that a
        // later one covers whole: folded into the list (#209), the row half under the Filter field lost the dot (#287).
        .semantics { contentDescription = device.description }.heightIn(min = 53.bd.coerceAtLeast(MinTouch)).padding(start = 4.bd, end = 4.bd, top = 6.bd, bottom = 12.bd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.bd)) {
        Icon(painterResource(remoteIconDrawable(device.icon, forDevice = true)), null, Modifier.size(20.bd).testTag("this-device-icon"), tint = c.secondary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.bd)) {
            Text(device.name, Modifier.testTag("this-device-name").fillMaxWidth().semantics { hideFromAccessibility() }, color = c.text, style = type.header.copy(fontWeight = FontWeight.SemiBold).naturalLines(),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(device.line, Modifier.testTag("this-device-status").fillMaxWidth().semantics { hideFromAccessibility() }, color = c.secondary, style = type.caption.naturalLines(),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        StatusMark(device.chip.status, device.chip.text, Modifier.testTag("this-device-dot").saidBy(device.chip.text))
    }
}

/**
 * A remote's row (Sidebar board, remote-row): icon, label, connection dot, chevron and a `…` menu
 * ([remoteMenu]). A tap does what the core's rule says ([tap], RemoteTap.zig): it folds or unfolds what is
 * listed under the row ([onFold]), as a session's header does, or, with nothing listed, selects the remote
 * (#314). The chevron is drawn only while the row folds, to say which way; the row takes the tap. A remote that
 * is not connected is dimmed with its note ([remoteRowNote]); it can still be renamed and removed, and an ssh
 * remote shows its SSH details. One the user disconnected (#630) is greyed out as a removed one is, says
 * "Disconnected", and offers Connect in its menu in place of New Session; its tap asks whether to connect it.
 */
@Composable
private fun RemoteHeader(
    host: SidebarHost, expanded: Boolean, tap: RemoteTap, actions: SidebarActions,
    /** Move Up and Move Down (#317), in its menu and for a screen reader; null where there is no place on that side. */
    onMoveUp: (() -> Unit)? = null, onMoveDown: (() -> Unit)? = null,
    /** Whether its `…` menu is open ([SidebarState.remoteMenu]), and how to open and shut it. */
    menu: Boolean = false, onMenu: (Boolean) -> Unit = {},
    onFold: () -> Unit,
) {
    val remote = host.remote
    val status = host.state.status
    val note = remoteRowNote(status, host.removed, host.needsAnswer, disconnected = host.disconnected, noNetwork = host.noNetwork, sameServer = host.sameServer)
    val items = remoteMenu(status, host.removed, isSshLocator(remote.url), up = onMoveUp != null, down = onMoveDown != null, disconnected = host.disconnected,
        homeScreen = actions.homeScreen)
    var choosingIcon by remember { mutableStateOf(false) }
    // A screen reader moves the remote as the menu does; a move past an end is left out (#317).
    val moves = listOfNotNull(
        onMoveUp?.let { move -> CustomAccessibilityAction(MoveUpCommand) { move(); true } },
        onMoveDown?.let { move -> CustomAccessibilityAction(MoveDownCommand) { move(); true } },
    )
    val name = remote.label.ifEmpty { "Remote" }
    val c = VeloTheme.surface
    val button = Modifier.size(40.bd, 48.bd)
    // The removed row and a disconnected one (#630) are written in the disabled grey, with no connection dot.
    val greyed = host.removed || host.disconnected
    val dot = if (greyed) null else connectionMark(status, removed = false, noNetwork = host.noNetwork)
    // A remote that is the same server as another (#855) has that server's dot, and is dimmed only while it is not connected.
    val dimmed = note != null && !(host.sameServer && status == "connected")
    // The row's pill is for the tab the panes show; the active remote is marked by its icon's colour, and says so here.
    // The row says its words itself, its parts hidden, so that they stay with it half under the Filter field (#238).
    val folds = tap == RemoteTap.Collapse
    Row(Modifier.testTag("remote-row-$name").fillMaxWidth()
        .clickable(enabled = tap != RemoteTap.None, onClickLabel = if (!folds) "Select" else if (expanded) "Collapse" else "Expand") {
            when (tap) {
                RemoteTap.Collapse -> onFold()
                RemoteTap.Select -> actions.selectRemote(remote)
                RemoteTap.None -> Unit
            }
        }
        .semantics { contentDescription = remoteRowDescription(name, note, dot?.word); if (host.active) selected = true }
        .semantics { if (moves.isNotEmpty()) customActions = moves }
        .heightIn(min = 56.bd).padding(start = 18.bd, end = 4.bd, top = 4.bd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.bd)) {
        Icon(painterResource(remoteIconDrawable(remote.icon, forDevice = false)), null, Modifier.size(22.bd).testTag("remote-row-icon-$name"), tint = when {
            host.active -> c.accent
            host.disconnected -> c.disabled
            dimmed -> c.secondary
            else -> c.text
        })
        Column(Modifier.weight(1f)) {
            Text(name, Modifier.testTag("remote-name-$name").fillMaxWidth().saidBy(name), style = VeloTheme.type.bodyStrong.naturalLines(), maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = when {
                    greyed -> c.disabled
                    dimmed -> c.secondary
                    else -> c.text
                })
            if (note != null) Text(note, Modifier.saidBy(note), style = VeloTheme.type.caption.naturalLines(), color = if (greyed) c.disabled else c.secondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (dot != null) ConnectionDot(dot, Modifier.testTag("remote-dot-$name"))
        // The chevron says what a tap on the row does; the row takes the tap.
        if (folds) Box(button.testTag("remote-collapse-$name"), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.ExpandMore, null, Modifier.size(20.bd).rotate(if (expanded) 0f else -90f), tint = c.secondary)
        }
        if (items.isNotEmpty()) Box {
            // While its menu is open the button keeps a glass ground (SbRemoteMenu).
            RowIconButton(Icons.Default.MoreHoriz, remoteMenuDescription(name), { onMenu(true) }, button.testTag("remote-menu-$name")
                .then(if (menu) Modifier.background(VeloTheme.surface.glass, rounded(20.bd)) else Modifier))
            VeloMenu(menu, onDismissRequest = { onMenu(false) }) {
                for (item in items) VeloMenuItem(item.label, onClick = {
                    onMenu(false)
                    when (item.action) {
                        RemoteAction.NewSession -> actions.newSession(remote)
                        RemoteAction.Rename -> actions.renameRemote(remote)
                        RemoteAction.Details -> actions.remoteDetails(remote)
                        RemoteAction.Remove -> actions.removeRemote(remote)
                        RemoteAction.Disconnect -> actions.disconnectRemote(remote)
                        RemoteAction.Connect -> actions.connectRemote(remote)
                        RemoteAction.ChangeIcon -> choosingIcon = true
                        RemoteAction.MoveUp -> onMoveUp?.invoke()
                        RemoteAction.MoveDown -> onMoveDown?.invoke()
                        RemoteAction.AddNewTabToHomeScreen -> actions.addNewTabToHomeScreen(remote, null)
                    }
                }, glyph = remoteActionGlyph(item.action, remote), enabled = item.enabled, destructive = item.action == RemoteAction.Remove, note = item.note)
            }
        }
    }
    if (choosingIcon) RemoteIconDialog(name, remote.icon, forDevice = false, onSave = { actions.changeRemoteIcon(remote, it) },
        onDismiss = { choosingIcon = false })
}

/**
 * The New Session button under a connected remote with no session and no filter text ([EmptyRow.NewSession], #315):
 * a glass capsule as the toolbar's, left-aligned with the session names, as Rex for Mac offers. It says
 * [newSessionDescription] for the remote named [remote].
 */
@Composable
private fun NewSessionButton(remote: String, onClick: () -> Unit) {
    val c = VeloTheme.surface
    Box(Modifier.fillMaxWidth().padding(start = 20.bd, top = 4.bd, bottom = 8.bd)) {
        Row(Modifier.testTag("remote-new-session-$remote").height(44.bd).glass()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = newSessionDescription(remote) }
            .padding(start = 12.bd, end = 16.bd),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.bd)) {
            Icon(Icons.Default.Add, null, Modifier.size(18.bd), tint = c.text)
            Text("New Session", Modifier.saidBy(newSessionDescription(remote)), style = VeloTheme.type.body.copy(fontWeight = FontWeight.Medium).naturalLines(),
                color = c.text, maxLines = 1)
        }
    }
}

/** The icon of a remote menu's item; the Saved list in Settings gives its items the same. Change Icon… draws the remote's own ([remoteActionGlyph]). */
private fun remoteActionIcon(action: RemoteAction, remote: Remote) = when (action) {
    RemoteAction.NewSession -> Icons.Outlined.AddToPhotos
    RemoteAction.Rename -> Icons.Default.Edit
    RemoteAction.Details -> if (isSshLocator(remote.url)) Icons.Outlined.Key else Icons.Outlined.Info
    RemoteAction.Remove -> Icons.Default.Delete
    RemoteAction.Disconnect -> Icons.Outlined.LinkOff
    RemoteAction.Connect -> Icons.Outlined.Link
    RemoteAction.ChangeIcon -> Icons.Outlined.LaptopMac
    RemoteAction.MoveUp -> Icons.Default.ArrowUpward
    RemoteAction.MoveDown -> Icons.Default.ArrowDownward
    RemoteAction.AddNewTabToHomeScreen -> Icons.AutoMirrored.Filled.AddToHomeScreen
}

/** The glyph of a remote menu's item: Change Icon… shows [remote]'s current icon (#318). */
@Composable
internal fun remoteActionGlyph(action: RemoteAction, remote: Remote): Painter =
    if (action == RemoteAction.ChangeIcon) painterResource(remoteIconDrawable(remote.icon, forDevice = false)) else rememberVectorPainter(remoteActionIcon(action, remote))

/**
 * The connection's mark as a dot ([connectionMark]): the colour of its level and its words, the
 * same as on the rail. The removed remote's row has none. The row says the dot's words
 * ([remoteRowDescription]), so the dot is hidden from a screen reader.
 */
@Composable
private fun ConnectionDot(mark: ConnectionMark, modifier: Modifier = Modifier) {
    StatusMark(levelStatus(mark.level), mark.word, modifier.saidBy(mark.word))
}

/**
 * What a remote's row says (#238): "Remote", its [name], its [note] and its [dot]'s words. The dot's words are left out
 * where the note says them already, as "connection failed" does (#201); a note that says something else, such as an
 * SSH login's question, leaves them. The removed remote's row has no dot.
 */
internal fun remoteRowDescription(name: String, note: String?, dot: String?): String =
    listOfNotNull("Remote", name, note, dot?.takeUnless { note.equals(it, ignoreCase = true) }).joinToString(", ")
