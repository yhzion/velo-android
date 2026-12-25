package io.github.yhzion.velo.ui

import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.LOCAL_NETWORK_STATUS
import io.github.yhzion.velo.core.PaneJump
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo

/**
 * What each unit's menu holds, and what the command palette lists, as pure functions. One
 * rule: a menu acts on the unit it sits on, so none of them holds an item of another unit. The
 * one exception is Close Other Tabs and Close Other Panes (#663), which keep the unit and close
 * the other tabs of its session or the other panes of its tab.
 */

/** One item of a menu: [enabled] false keeps it listed, greyed out; a [note] says why, under the label. */
data class MenuItem<out A>(val action: A, val label: String, val enabled: Boolean = true, val note: String? = null)

enum class RemoteAction { NewSession, AddNewTabToHomeScreen, Rename, Details, Disconnect, Connect, Remove, ChangeIcon, MoveUp, MoveDown }

/**
 * A remote row's `…` menu. A session can only be made on a connected remote; renaming, choosing
 * its icon ("Change Icon…", #318) and removing change the phone's list and need no connection.
 * Details also opens offline. For an [ssh] remote it includes what the phone remembers for its login,
 * each with a Forget. The removed remote has no menu. Move Up and Move Down (#317) change the
 * phone's order, also offline: [up] and [down] say whether there is a place on that side ([remoteStep]), and an item
 * at an end is greyed out. Disconnect closes a remote's connection and keeps it (#630); a remote the user
 * disconnected ([disconnected]) offers Connect in its place and has no New Session. [homeScreen] lists Add New Tab to
 * Home Screen after New Session ([homeScreenItem], #671).
 */
fun remoteMenu(status: String, removed: Boolean, ssh: Boolean = false, up: Boolean = false, down: Boolean = false,
    disconnected: Boolean = false, homeScreen: Boolean? = null,
): List<MenuItem<RemoteAction>> = if (removed) emptyList() else
    (if (disconnected) emptyList() else listOf(MenuItem(RemoteAction.NewSession, "New Session", enabled = status == "connected"))) +
        listOfNotNull(homeScreenItem(RemoteAction.AddNewTabToHomeScreen, homeScreen, AddNewTabToHomeScreenCommand)) +
        listOf(MenuItem(RemoteAction.Rename, "Rename…"), MenuItem(RemoteAction.ChangeIcon, ChangeIconCommand)) +
        remoteMoveItems(up, down) + remoteDetailsItem(ssh) + remoteConnectionItems(disconnected) + MenuItem(RemoteAction.Remove, RemoveRemoteCommand)

/** A saved remote's `…` menu in Settings: a remote row's ([remoteMenu]) without New Session. */
fun savedRemoteMenu(ssh: Boolean, up: Boolean = false, down: Boolean = false, disconnected: Boolean = false): List<MenuItem<RemoteAction>> =
    listOf(MenuItem(RemoteAction.Rename, "Rename…"), MenuItem(RemoteAction.ChangeIcon, ChangeIconCommand)) + remoteMoveItems(up, down) +
        remoteDetailsItem(ssh) + remoteConnectionItems(disconnected) + MenuItem(RemoteAction.Remove, RemoveRemoteCommand)

/** The remote menus' item that opens the icon dialog ([RemoteIconDialog]). */
const val ChangeIconCommand = "Change Icon…"
/** "Disconnect" closes a remote's connection and keeps it (#630); "Connect" opens one the user disconnected again. */
const val DisconnectRemoteCommand = "Disconnect"
const val ConnectRemoteCommand = "Connect"

/** Move Up and Move Down of a remote (#317), greyed out where there is no place on that side. */
private fun remoteMoveItems(up: Boolean, down: Boolean): List<MenuItem<RemoteAction>> =
    listOf(MenuItem(RemoteAction.MoveUp, MoveUpCommand, up), MenuItem(RemoteAction.MoveDown, MoveDownCommand, down))

/** "Details" for any remote, named "SSH details" for an [ssh] one. */
private fun remoteDetailsItem(ssh: Boolean) = MenuItem(RemoteAction.Details, if (ssh) SSH_DETAILS else REMOTE_DETAILS)

/** Disconnect, which closes a remote's connection and keeps it (#630), or Connect for one the user disconnected. */
private fun remoteConnectionItems(disconnected: Boolean): List<MenuItem<RemoteAction>> =
    listOf(MenuItem(if (disconnected) RemoteAction.Connect else RemoteAction.Disconnect, if (disconnected) ConnectRemoteCommand else DisconnectRemoteCommand))

enum class SessionAction { Rename, Close, MoveUp, MoveDown, AddToHomeScreen, AddNewTabToHomeScreen, CopyLink }

const val MoveUpCommand = "Move Up"
const val MoveDownCommand = "Move Down"

/** The session and tab menus' item that pins a shortcut to the unit on the home screen (#545). */
const val AddToHomeScreenCommand = "Add to Home Screen"
/** The remote and session menus' item that pins a shortcut opening a new tab there (#671). */
const val AddNewTabToHomeScreenCommand = "Add New Tab to Home Screen"
/** Why [AddToHomeScreenCommand] is greyed out: the home screen app pins no shortcut. */
const val NoHomeShortcutNote = "The home screen takes no shortcuts"

/**
 * [AddToHomeScreenCommand] (or another [label] that pins a shortcut) for a menu whose caller offers it: [homeScreen]
 * says whether the home screen app can pin a shortcut (greyed out with [NoHomeShortcutNote] where it cannot), null
 * leaves it out. It needs no connection: a shortcut names its target by ids alone.
 */
private fun <A> homeScreenItem(action: A, homeScreen: Boolean?, label: String = AddToHomeScreenCommand): MenuItem<A>? =
    homeScreen?.let { MenuItem(action, label, it, note = if (it) null else NoHomeShortcutNote) }

/**
 * A session header's `…` menu. Every item but Add to Home Screen and Add New Tab to Home Screen asks the remote, so
 * it needs its connection. The sidebar's header also moves its session one place up or down in the server's order:
 * [up] and [down] say whether there is a place on that side ([sessionStep]), and an item at an end is greyed out.
 * Without them (the overview's chips) the menu has no move. [homeScreen] lists Add to Home Screen and Add New Tab to
 * Home Screen (#671) ([homeScreenItem]); the overview's chips leave them out.
 */
fun sessionMenu(connected: Boolean = true, up: Boolean? = null, down: Boolean? = null, homeScreen: Boolean? = null, copyLink: Boolean = false): List<MenuItem<SessionAction>> = listOfNotNull(
    MenuItem(SessionAction.Rename, "Rename…", connected),
    up?.let { MenuItem(SessionAction.MoveUp, MoveUpCommand, connected && it) },
    down?.let { MenuItem(SessionAction.MoveDown, MoveDownCommand, connected && it) },
    if (copyLink && connected) MenuItem(SessionAction.CopyLink, "Copy Session Link") else null,
    homeScreenItem(SessionAction.AddToHomeScreen, homeScreen),
    homeScreenItem(SessionAction.AddNewTabToHomeScreen, homeScreen, AddNewTabToHomeScreenCommand),
    MenuItem(SessionAction.Close, "Close Session", connected),
)

enum class TabAction { NewTabWith, Rename, MarkUnread, MarkRead, Mute, Unmute, MoveForward, MoveBackward, Transfer, AddToHomeScreen, CopyLink, Close, CloseOthers }

/** The tab menu's item that offers the remote's saved shells and commands ([io.github.yhzion.velo.TabStart], #672). */
const val NewTabWithCommand = "New Tab with…"

/** Whether another of [all] has [start]'s name (`npm run dev` saved once as a shell and once as a command). */
private fun tabStartNameRepeats(start: TabStart, all: List<TabStart>): Boolean = all.count { it.name == start.name } > 1

/**
 * The line under [start] in New Tab with…'s list of [all] (#672): its kind and value ("Shell · npm run dev", as Details
 * shows it) when its name repeats, else its value when that differs from the name, else nothing.
 */
fun tabStartNote(start: TabStart, all: List<TabStart>): String? =
    if (tabStartNameRepeats(start, all)) "${tabStartKindLabel(start.kind)} · ${start.value}" else start.value.takeIf { it != start.name }

/** The palette's command for [start] among [all] (#672): its name, and its kind after it when the name repeats. */
fun tabStartPaletteLabel(start: TabStart, all: List<TabStart>): String =
    "New Tab with: ${start.name}" + if (tabStartNameRepeats(start, all)) " (${tabStartKindLabel(start.kind)})" else ""

internal const val MarkUnreadCommand = "Mark as Unread"
internal const val MarkReadCommand = "Mark as Read"
internal const val MuteTabCommand = "Mute"
internal const val UnmuteTabCommand = "Unmute"

const val MoveTabForwardCommand = "Move Tab Forward"
const val MoveTabBackwardCommand = "Move Tab Backward"

/** The tab menu's item that closes every other tab of the tab's session, asked about as one close (#663). */
const val CloseOtherTabsCommand = "Close Other Tabs"
/** The pane menu's item that closes every other pane of the pane's tab, asked about as one close (#663). */
const val CloseOtherPanesCommand = "Close Other Panes"

/**
 * A tab row's long-press menu. A tab moves one place toward the end of its session's order
 * ([forward]) or toward the start ([backward]) only while there is a place on that side
 * ([tabStep]); each caller says, as no default fits all of them. [homeScreen] lists Add to
 * Home Screen ([homeScreenItem]). When [unread], Mark as Read takes the place of Mark as Unread. [muted] switches Mute to
 * Unmute (#644). [others] lists Close Other Tabs after Close Tab, greyed out when the session has no other tab; null leaves it out.
 * [newTabWith] lists New Tab with… first, for a remote with saved shells or commands (#672); without them the menu has nothing new.
 */
fun tabMenu(
    connected: Boolean, forward: Boolean, backward: Boolean, transfer: Boolean = false, homeScreen: Boolean? = null,
    unread: Boolean = false, muted: Boolean = false, others: Boolean? = null, newTabWith: Boolean = false,
    copyLink: Boolean = false,
): List<MenuItem<TabAction>> = listOfNotNull(
    if (newTabWith) MenuItem(TabAction.NewTabWith, NewTabWithCommand, connected) else null,
    MenuItem(TabAction.Rename, "Rename…", connected),
    if (unread) MenuItem(TabAction.MarkRead, MarkReadCommand) else MenuItem(TabAction.MarkUnread, MarkUnreadCommand),
    MenuItem(if (muted) TabAction.Unmute else TabAction.Mute, if (muted) UnmuteTabCommand else MuteTabCommand),
    MenuItem(TabAction.MoveForward, MoveTabForwardCommand, connected && forward),
    MenuItem(TabAction.MoveBackward, MoveTabBackwardCommand, connected && backward),
    if (transfer && connected) MenuItem(TabAction.Transfer, "Move to Session…", true) else null,
    if (copyLink && connected) MenuItem(TabAction.CopyLink, "Copy Tab Link") else null,
    homeScreenItem(TabAction.AddToHomeScreen, homeScreen),
    MenuItem(TabAction.Close, "Close Tab", connected),
    others?.let { MenuItem(TabAction.CloseOthers, CloseOtherTabsCommand, connected && it) },
)

enum class PaneSplit(val label: String, val wireName: String) : PaneAction, PaletteAction {
    Right("Split Right", "right"), Below("Split Below", "below"), Left("Split Left", "left"),
    Above("Split Above", "above"), Auto("Split Auto", "auto"),
}

/** In dp, including the divider between two equally sized children. */
internal fun automaticSplit(width: Float, height: Float, gap: Float): PaneSplit? {
    val minWidth = 96f
    val minHeight = 72f
    val right = (width - gap) / 2 >= minWidth && height >= minHeight
    val below = (height - gap) / 2 >= minHeight && width >= minWidth
    return when {
        right && (width >= height || !below) -> PaneSplit.Right
        below -> PaneSplit.Below
        else -> null
    }
}

/** What Split Auto finds beside a pane: the [side] with room for another one, or the sentence that says why there is none ([refusal]). */
internal class SplitRoom(val side: PaneSplit?, val refusal: String?)

sealed interface PaneAction {
    /** Opens the list of what the pane's block can do now, by its own names (#1388). */
    data object BlockActions : PaneAction
    data object Float : PaneAction
    data object Dock : PaneAction
    data object RestoreInNewTab : PaneAction
    /** Opens a shell in a new floating pane of the tab, started where this pane is (#664). */
    data object NewFloating : PaneAction
    /** Stashes the pane: minimizes its floating layer, floating it first when it is tiled. */
    data object Minimize : PaneAction
    /** Opens the picker that asks which tab takes the pane. */
    data object MoveToTab : PaneAction
    data object MoveToNewTab : PaneAction
    data object Zoom : PaneAction
    data object Restore : PaneAction
    /** Gives every tiled pane of the tab the same area (#324); the core computes the ratios. */
    data object Balance : PaneAction
    data object MarkUnread : PaneAction
    data object MarkRead : PaneAction
    data object Mute : PaneAction
    data object Unmute : PaneAction
    data object Copy : PaneAction
    /** Puts the pane's block ID (`block:…`) on the clipboard, for telling an agent which pane to use (#665). */
    data object CopyId : PaneAction
    /** Opens the dialog that names the pane (#665). */
    data object Rename : PaneAction
    data object Paste : PaneAction
    /** Asks which of the pane's ports to forward (#633). */
    data object ForwardPort : PaneAction
    data object Compose : PaneAction
    data object TextLarger : PaneAction
    data object TextSmaller : PaneAction
    data object TextReset : PaneAction
    data object Close : PaneAction
    /** Closes every other pane of the tab, asked about as one close (#663). */
    data object CloseOthers : PaneAction
}

/**
 * Whether the pane menu's [this] works through Rex's own terminal creator alone (#1220): Compose types into a shell and
 * sends its files to the shell's host, and Forward Port… reads the ports of the shell's programs. A pane of another
 * creator ([io.github.yhzion.velo.core.BlockInfo.terminalApi]) lists neither, and a tap made as the pane changed does
 * nothing.
 */
internal val PaneAction.needsShell: Boolean get() = this == PaneAction.Compose || this == PaneAction.ForwardPort

/** Whether the pane menu's [this] needs a pane that takes input now ([io.github.yhzion.velo.core.takesInput]). */
internal val PaneAction.needsInput: Boolean get() = this == PaneAction.Paste || this == PaneAction.BlockActions

private const val DockPaneLabel = "Dock Pane in Split Layout"
private const val RestoreInNewTabLabel = "Restore Pane in New Tab"
private const val MoveToTabLabel = "Move Pane to Tab…"
private const val MoveToNewTabLabel = "Move Pane to New Tab"
/** The pane menu's item that lists what a block of another creator can do (#1388). */
const val BlockActionsCommand = "Block Actions…"
/** The pane menu's and the palette's item that copies the pane's block ID (#665). */
const val CopyPaneIdCommand = "Copy Pane ID"
/** The pane menu's and the palette's item that names the pane (#665). */
const val RenamePaneCommand = "Rename Pane…"
/** The pane menu's and the palette's item that opens a shell in a new floating pane (#664). */
const val NewFloatingPaneCommand = "New Floating Pane"

/**
 * A pane's menu (long press on it, the rail's `…`). Closing its only pane also ends the tab.
 * Without a [connected] server the items that send it a command stay listed and are disabled;
 * Mark as Unread / Mark as Read, Mute/Unmute, Copy and the text size, which this phone does alone, stay enabled. The move items follow
 * Float or Dock: [canMoveToTab] lists `Move Pane to Tab…` (its caller has a picker for it and
 * somewhere to move the pane to), and [canMoveToNewTab] lists `Move Pane to New Tab`. A floating
 * pane alone in its tab has `Restore Pane in New Tab` for that, so it is not listed twice.
 * `Float and Minimize` (`Minimize Floating Window` for a floating pane) follows Float or Dock: it is
 * enabled when the pane can be [canStash]ed, and a connected menu that cannot says why in a note.
 * `Balance Splits` follows Zoom for a tab of two or more [tiledPanes]. A [tabZoomed] tab shows one
 * tiled pane, so it cannot use it, even from the menu of a floating pane drawn over it, which
 * is not [zoomed] itself. `Forward Port…` follows Paste: it needs, as a forward does, a connected
 * server with tunnel blocks ([tunnels]). Without the connection it is disabled like the other
 * commands; a connected server that has none does not list it. [otherPanes] (the tab's other panes,
 * minimized ones too) lists Close Other Panes after the close, greyed out at 0; null leaves it out. [canRename] lists
 * `Rename Pane…` (its caller has the dialog for it), which names the pane to the server. `Copy Pane ID`
 * sends the server nothing; it is disabled without a connection only to match the items beside it (#665).
 * [canNewFloating] (the server has `session.new_layer`) lists `New Floating Pane` right after the item
 * that floats or docks the pane (Float, Dock, or Restore Pane in New Tab); a server without it has no such item at all (#664).
 * A pane that is no [shell] of Rex's own terminal creator (#1220) does not list what works through that creator alone
 * ([needsShell]); its layout items, Rename, Copy, Paste and the text size stay. After the splits it lists `Block Actions…` (#1388),
 * which a shell has no use for. Both that and Paste are greyed out while the pane is not [available] (its plugin
 * cannot run now), as it takes no input then.
 */
fun paneMenu(
    floating: Boolean, zoomed: Boolean, paneCount: Int, canCompose: Boolean = true, hasTiledPane: Boolean = true, minimized: Boolean = false,
    connected: Boolean = true, canMoveToNewTab: Boolean = false, canMoveToTab: Boolean = false, canStash: Boolean = false,
    tiledPanes: Int = 0, tabZoomed: Boolean = zoomed, unread: Boolean = false, muted: Boolean = false,
    tunnels: Boolean = true, otherPanes: Int? = null, canRename: Boolean = false, canNewFloating: Boolean = false,
    shell: Boolean = true, available: Boolean = true,
): List<MenuItem<PaneAction>> = PaneSplit.entries.map { MenuItem<PaneAction>(it, it.label, connected) } + listOf<MenuItem<PaneAction>?>(
    if (shell) null else MenuItem(PaneAction.BlockActions, BlockActionsCommand, connected && available),
    when {
        !floating -> MenuItem(PaneAction.Float, "Float", connected)
        hasTiledPane -> MenuItem(PaneAction.Dock, DockPaneLabel, connected)
        else -> MenuItem(PaneAction.RestoreInNewTab, RestoreInNewTabLabel, connected)
    },
    if (canNewFloating) MenuItem(PaneAction.NewFloating, NewFloatingPaneCommand, connected) else null,
    MenuItem(
        PaneAction.Minimize, if (floating) MinimizeFloatingLabel else FloatAndMinimizeLabel, connected && canStash,
        note = if (connected && !canStash) StashBlockedNote else null,
    ),
    if (canMoveToTab) MenuItem(PaneAction.MoveToTab, MoveToTabLabel, connected) else null,
    if (canMoveToNewTab && (!floating || hasTiledPane)) MenuItem(PaneAction.MoveToNewTab, MoveToNewTabLabel, connected) else null,
    when {
        zoomed -> MenuItem(PaneAction.Restore, "Exit Full Screen", connected)
        paneCount > 1 -> MenuItem(PaneAction.Zoom, "Zoom", connected)
        else -> null
    },
    if (tiledPanes >= 2) MenuItem(PaneAction.Balance, BalanceSplitsCommand, connected && !tabZoomed) else null,
    if (unread) MenuItem(PaneAction.MarkRead, MarkReadCommand) else MenuItem(PaneAction.MarkUnread, MarkUnreadCommand),
    MenuItem(if (muted) PaneAction.Unmute else PaneAction.Mute, if (muted) UnmuteTabCommand else MuteTabCommand),
    if (canRename) MenuItem(PaneAction.Rename, RenamePaneCommand, connected) else null,
    MenuItem(PaneAction.Copy, "Copy"),
    MenuItem(PaneAction.CopyId, CopyPaneIdCommand, connected),
    MenuItem(PaneAction.Paste, "Paste", connected && available),
    if (connected && !tunnels) null else MenuItem(PaneAction.ForwardPort, ForwardPortCommand, connected && tunnels),
    MenuItem(PaneAction.Compose, "Compose…", canCompose && connected),
    MenuItem(PaneAction.TextLarger, "Text Size Larger"),
    MenuItem(PaneAction.TextSmaller, "Text Size Smaller"),
    MenuItem(PaneAction.TextReset, "Text Size Reset"),
    when {
        paneCount > 1 -> MenuItem(PaneAction.Close, "Close Pane", connected)
        paneCount == 1 && !minimized -> MenuItem(PaneAction.Close, "Close Tab", connected)
        else -> null
    },
    otherPanes?.let { MenuItem(PaneAction.CloseOthers, CloseOtherPanesCommand, connected && it > 0) },
).mapNotNull { item -> item?.takeIf { shell || !it.action.needsShell } }

/** Panes drawn in the tab, in layout order followed by floating panes. */
internal fun keyboardPaneBlocks(window: WindowInfo): List<String> {
    val zoomed = window.zoomed ?: return tabBlocks(window)
    return (listOf(zoomed) + window.floating.map { it.block }).distinct()
}

/** The pane's name uses the full tab order even when zoom hides part of the layout. */
internal fun paneLabel(panes: List<String>, block: String): String? =
    panes.indexOf(block).takeIf { it >= 0 }?.let { "Pane ${it + 1}" }

/** Dispatches layout commands, or hands the close of the menu's target to [onClose], which asks first or not (#1333). */
internal fun runPaneLayoutAction(
    action: PaneAction,
    block: String,
    send: (String, Array<out Pair<String, Any?>>) -> Unit,
    onClose: (String) -> Unit,
    onAutoSplit: (String) -> Unit,
) {
    val target = "block" to block
    when (action) {
        PaneSplit.Auto -> onAutoSplit(block)
        is PaneSplit -> send("split", arrayOf(target, "dir" to action.wireName))
        PaneAction.Float -> send("float", arrayOf(target))
        PaneAction.Dock -> send("dock", arrayOf(target))
        PaneAction.NewFloating -> send("newFloating", arrayOf(target))
        PaneAction.RestoreInNewTab -> send("restoreInNewTab", arrayOf(target))
        PaneAction.Minimize -> send("minimizePane", arrayOf(target))
        PaneAction.Zoom -> send("zoom", arrayOf(target))
        PaneAction.Restore -> send("unzoom", arrayOf(target))
        PaneAction.Close -> onClose(block)
        else -> error("Unsupported pane layout action: $action")
    }
}

/**
 * The title of the dialog that asks before [text] is pasted into a pane, or null when it is
 * pasted at once (an empty text is not pasted at all). A terminal with [bracketed] paste hands
 * the text to its program as one paste, so nothing is asked. Any other terminal takes it as
 * typed keys: every line break runs a line, and a control character is a key or starts a
 * terminal sequence. A tab is not asked about: it completes or indents and ends no line. The
 * core applies the same rule when the paste arrives (`protocol.pasteInput`). One line whose
 * only control character is the line break that ends it arrives as that line and Enter, and
 * its title says so; any other control character keeps the general title.
 */
fun pasteQuestion(text: String, bracketed: Boolean): String? {
    if (bracketed || text.none { it.isISOControl() && it != '\t' }) return null
    val body = text.removeSuffix("\n").removeSuffix("\r")
    val endsLine = body.length < text.length
    // The line break that ends the text starts no line.
    val lines = text.lines().size - if (endsLine) 1 else 0
    return when {
        lines > 1 -> "Paste $lines lines?"
        endsLine && body.none { it.isISOControl() && it != '\t' } -> "Paste this line and press Enter?"
        else -> "Paste text with control characters?"
    }
}

/** The text of the dialog that asks before a paste ([pasteQuestion]). */
const val PasteRunsLinesText = "This terminal runs each line as soon as it arrives."

/**
 * True when [text] that the keyboard commits is pasted by the rule of the menu's Paste
 * ([pasteQuestion]) instead of being typed: it holds a line break or a control character other
 * than a tab, as a text pasted from the keyboard's clipboard does. One line break alone is the
 * Enter of a keyboard that commits it as text, and is typed.
 */
fun keyboardTextIsPaste(text: String): Boolean =
    text !in KeyboardEnterTexts && text.any { it.isISOControl() && it != '\t' }

private val KeyboardEnterTexts = setOf("\n", "\r", "\r\n")

/**
 * The units the command palette can act on: the [saved] remotes, and of the active remote
 * whether it can be removed ([removable]), is [connected] or can be connected again
 * ([canReconnect], [ConnectionPhase.canReconnect]), and whether it shows a [session], a [tab]
 * and a focused [pane] (with the tab's [paneCount] and that pane's state).
 */
data class PaletteUnits(
    val saved: List<Remote>,
    val removable: Boolean,
    val connected: Boolean,
    val session: Boolean,
    /** Undo Close can be asked for now: the server holds what a person closed last (#631). */
    val canUndoClose: Boolean = false,
    /**
     * Undo Close belongs in the palette at all: with Undo Close lasts at Off no close is held, so the command is not
     * listed (#793). Elsewhere it is listed, greyed out while nothing is held.
     */
    val undoCloseOffered: Boolean = true,
    val tab: Boolean,
    val pane: Boolean,
    /** The server has tunnel blocks, which `Forward Port…` needs as a forward does. */
    val tunnels: Boolean = true,
    val paneCount: Int,
    val floating: Boolean,
    val zoomed: Boolean,
    val hasTiledPane: Boolean = true,
    val canReconnect: Boolean = false,
    /** The shown tab has a place on that side in its session's order ([tabStep]). */
    val tabForward: Boolean = false,
    val tabBackward: Boolean = false,
    /** The focused pane can be stashed ([canStash]). */
    val canStash: Boolean = false,
    /** What `Minimize Floating Windows` does to the shown tab ([floatingToggle]); null when it has nothing to do. */
    val floatingToggle: Boolean? = null,
    /** The directions the focused pane can move in, that is, where it has a neighbour to swap with ([paneToward]). */
    val moves: Set<PaneDirection> = emptySet(),
    /** The corner where the minimized-pane capsules are drawn now; its own move is disabled. */
    val capsuleCorner: CapsuleCorner = DefaultCapsuleCorner,
    /** The shown tab's tiled panes, which `Balance Splits` gives the same area. */
    val tiledPanes: Int = 0,
    /** The shown tab is zoomed, whichever pane has the focus. */
    val tabZoomed: Boolean = zoomed,
    /** The way back, or on, through the places the person visited (#634) is open: an entry on that side is still there, and no navigation is on its way. */
    val previousPlace: Boolean = false,
    val nextPlace: Boolean = false,
    /** Across-remote session, tab and new-session commands matched for the palette's query (#645). */
    val acrossRemotes: List<MenuItem<PaletteAction>> = emptyList(),
    /** The server has `session.new_layer` ([UiState.canNewFloating], #664). */
    val canNewFloating: Boolean = false,
    /** The active remote's saved shells and commands (#672), each a `New Tab with` command after New Tab. */
    val tabStarts: List<TabStart> = emptyList(),
    /** Whether the connected server's terminal creator lists `clear`. */
    val canClearTerminal: Boolean = false,
    /** The server's terminals can be reset, which `Reset Terminal` asks the server for. A server that cannot is not offered it (#647). */
    val canResetTerminal: Boolean = false,
    /** The connected server takes uploads to a pane's shell folder, which `Upload to Shell Folder…` needs ([UiState.canUploadToShellFolder], #1057). */
    val canUploadToShellFolder: Boolean = false,
    /**
     * The focused pane is a shell of Rex's own terminal creator ([io.github.yhzion.velo.core.shellBlock], #1220): the
     * commands that work through that creator alone ([needsShell]) are listed only then.
     */
    val shellPane: Boolean = true,
)

sealed interface PaletteAction {
    data class GoToRemote(val remote: Remote) : PaletteAction
    data object AddRemote : PaletteAction
    /** Connect the active remote again now ([ConnectionPhase.canReconnect]). */
    data object Reconnect : PaletteAction
    data object RemoveRemote : PaletteAction
    data object NewSession : PaletteAction
    data object NewTab : PaletteAction
    /** Open a shell in a new floating pane of the shown tab, started where the focused pane is (#664). */
    data object NewFloatingPane : PaletteAction
    /** A new tab in the selected session running a saved shell or command (#672). */
    data class NewTabWith(val start: TabStart) : PaletteAction
    data object RenameSession : PaletteAction
    data object RenameTab : PaletteAction
    /** Name the focused pane (#665). */
    data object RenamePane : PaletteAction
    /** Put the focused pane's block ID on the clipboard (#665). */
    data object CopyPaneId : PaletteAction
    data object MoveTabForward : PaletteAction
    data object MoveTabBackward : PaletteAction
    data object CloseTab : PaletteAction
    data object CloseSession : PaletteAction
    /** Zoom the focused pane, or restore it when it is zoomed. */
    data object Zoom : PaletteAction
    /** Give every tiled pane of the shown tab the same area (#324); the core computes the ratios. */
    data object BalanceSplits : PaletteAction
    /** Float the focused pane, or dock it when it floats. */
    data object Float : PaletteAction
    /** Stash the focused pane: minimize its floating layer, floating it first when it is tiled. */
    data object Minimize : PaletteAction
    /** Minimize every floating window of the shown tab, or show the minimized ones again ([PaletteUnits.floatingToggle]). */
    data object MinimizeAll : PaletteAction
    /** Draw the minimized-pane capsules in [corner]. */
    data class MoveCapsules(val corner: CapsuleCorner) : PaletteAction
    /** Swap the focused pane with its neighbour on that side. */
    data class MovePane(val direction: PaneDirection) : PaletteAction
    data object ClosePane : PaletteAction
    /** Ask the server for what a person closed last back, with its programs running (#631). */
    data object UndoClose : PaletteAction
    /** Upload a photo, or any file, from the document picker to the focused pane's host and type its path there (#656). */
    data object InsertPhoto : PaletteAction
    data object InsertFile : PaletteAction
    /** Send files or folders to the focused pane's shell folder and type each path there (#1057). */
    data object UploadToShellFolder : PaletteAction
    /** Move the focused pane's viewport over its local history; the program gets no key. */
    data class Jump(val to: PaneJump) : PaletteAction
    /** Open copy mode on the focused pane, as its menu's Copy mode does. */
    data object CopyMode : PaletteAction
    data object TextLarger : PaletteAction
    data object TextSmaller : PaletteAction
    data object TextReset : PaletteAction
    data object ClearTerminal : PaletteAction
    /** Asks the server to reset the focused pane's terminal, after a question (#647). */
    data object ResetTerminal : PaletteAction
    /** Asks which of the focused pane's ports to forward (#633). */
    data object ForwardPort : PaletteAction
    data object Settings : PaletteAction
    /** The entry before, or the one after, the current one among the places the person visited (#634). */
    data object PreviousPlace : PaletteAction
    data object NextPlace : PaletteAction
    /** Switch to [session] on [remote] (#645). */
    data class GoToSession(val remote: Remote, val session: String) : PaletteAction
    /** Switch to [tab] of [session] on [remote] (#645). */
    data class GoToTab(val remote: Remote, val session: String, val tab: String) : PaletteAction
    /** Create a new session on [remote] and switch to it (#645). */
    data class NewSessionOn(val remote: Remote) : PaletteAction
    /** Close the running forward [forward] of [remote] from the palette (#909). */
    data class CloseForward(val remote: Remote, val forward: ForwardInfo) : PaletteAction
    /** Close every forward the palette's Close Port Forward rows listed ([targets], #909). */
    data class CloseAllForwards(val targets: List<PaletteForward>) : PaletteAction
}

/**
 * Whether the palette's [this] works through Rex's own terminal creator alone (#1220): the inserts and the upload go
 * to a shell's host and type there, Clear and Reset are that creator's methods, Forward Port… reads a shell's ports,
 * and the prompt jumps follow the marks a shell sets. Scroll to Top and Scroll to Bottom move over what the phone
 * keeps of any pane, so they are not among them.
 */
internal val PaletteAction.needsShell: Boolean get() = when (this) {
    PaletteAction.InsertPhoto, PaletteAction.InsertFile, PaletteAction.UploadToShellFolder, PaletteAction.ClearTerminal,
    PaletteAction.ResetTerminal, PaletteAction.ForwardPort -> true
    is PaletteAction.Jump -> to == PaneJump.PromptPrevious || to == PaneJump.PromptNext
    else -> false
}

const val AddRemoteCommand = "Add Remote…"
const val RemoveRemoteCommand = "Remove Remote…"
const val RenameSessionCommand = "Rename Session…"
const val RenameTabCommand = "Rename Tab…"
/** Rex for iOS's names for the same commands. */
const val InsertPhotoCommand = "Insert Photo…"
const val InsertFileCommand = "Insert File…"
/** The palette's item that sends files and folders to the focused pane's shell folder (#1057). */
const val UploadToShellFolderCommand = "Upload to Shell Folder…"
/** The type an insert command asks the document picker for: an image for Insert Photo…, any document for Insert File…; null for any other command. */
internal fun insertMime(action: PaletteAction): String? = when (action) {
    PaletteAction.InsertPhoto -> "image/*"
    PaletteAction.InsertFile -> "*/*"
    else -> null
}
/** Rex for macOS's names for the same commands (`client.prompt.previous`, `client.prompt.next`, `client.scroll.top`, `client.scroll.bottom`). */
fun jumpLabel(to: PaneJump): String = when (to) {
    PaneJump.PromptPrevious -> "Jump to Previous Prompt"
    PaneJump.PromptNext -> "Jump to Next Prompt"
    PaneJump.Top -> "Scroll to Top"
    PaneJump.Bottom -> "Scroll to Bottom"
}
/** Rex for macOS's name for the same command (`pane.balance`). */
const val BalanceSplitsCommand = "Balance Splits"
const val ClearTerminalCommand = "Clear Terminal"
/** The server's own title for the action behind `com.superlogical.terminal.reset` (`block_creator.list`): the command this item sends. */
const val ResetTerminalCommand = "Reset Terminal"
/** What Reset Terminal asks before it clears the screen and the scrollback of a terminal whose program goes on running (#647). */
const val ResetTerminalTitle = "Reset Terminal?"
const val ResetTerminalText = "The screen and the scrollback are cleared and the terminal's modes are put back. A program that is running keeps running."
const val ResetTerminalConfirm = "Reset"

/**
 * The palette's commands on the remotes and on the active remote's session, tab and pane.
 * A command whose unit is not there is disabled. A lone pane hides the command to enter full screen.
 * The text size is the phone's own, as in the pane's menu: it needs a pane and no connection. The jumps over
 * a pane's history are local too, as are the two places (#634): each is enabled only where the history of the
 * places visited has such an entry. `Forward Port…` follows the text size: like a pane's split
 * commands it needs a connected remote, and one whose server has tunnel blocks ([PaletteUnits.tunnels]):
 * a connected remote whose server has none does not list it. Clear Terminal and Reset Terminal
 * are each listed only if the server's terminal creator advertises the corresponding method, and
 * `Upload to Shell Folder…` only where the server takes shell-folder uploads ([PaletteUnits.canUploadToShellFolder]).
 * A focused pane that is no shell of Rex's own terminal creator ([PaletteUnits.shellPane], #1220) has none of the
 * commands that work through that creator alone ([needsShell]).
 */
fun paletteItems(u: PaletteUnits): List<MenuItem<PaletteAction>> {
    val session = u.connected && u.session
    val tab = session && u.tab
    val pane = tab && u.pane
    val shownPane = u.session && u.tab && u.pane
    val unitItems = u.saved.map { MenuItem<PaletteAction>(PaletteAction.GoToRemote(it), "Go to Remote: ${it.label.ifEmpty { "Remote" }}") } + listOf<MenuItem<PaletteAction>>(
        MenuItem(PaletteAction.AddRemote, AddRemoteCommand),
        MenuItem(PaletteAction.RemoveRemote, RemoveRemoteCommand, u.removable),
        MenuItem(PaletteAction.Reconnect, "Reconnect", u.canReconnect),
        MenuItem(PaletteAction.NewSession, "New Session", u.connected),
        MenuItem(PaletteAction.NewTab, "New Tab", session),
    ) + u.tabStarts.map { MenuItem<PaletteAction>(PaletteAction.NewTabWith(it), tabStartPaletteLabel(it, u.tabStarts), session) } + listOf<MenuItem<PaletteAction>>(
        MenuItem(PaletteAction.RenameSession, RenameSessionCommand, session),
        MenuItem(PaletteAction.RenameTab, RenameTabCommand, tab),
        MenuItem(PaletteAction.MoveTabForward, MoveTabForwardCommand, tab && u.tabForward),
        MenuItem(PaletteAction.MoveTabBackward, MoveTabBackwardCommand, tab && u.tabBackward),
        MenuItem(PaletteAction.CloseTab, "Close Tab", tab),
        MenuItem(PaletteAction.CloseSession, "Close Session", session),
    ) + PaneSplit.entries.map { MenuItem<PaletteAction>(it, it.label, pane) } + listOf<MenuItem<PaletteAction>?>(
        if (u.zoomed || u.paneCount != 1) {
            MenuItem(PaletteAction.Zoom, if (u.zoomed) "Exit Full Screen" else "Zoom Pane", pane && (u.zoomed || u.paneCount > 1))
        } else null,
        if (u.tiledPanes >= 2) MenuItem(PaletteAction.BalanceSplits, BalanceSplitsCommand, tab && !u.tabZoomed) else null,
        MenuItem(
            PaletteAction.Float,
            when {
                !u.floating -> "Float Pane"
                u.hasTiledPane -> DockPaneLabel
                else -> RestoreInNewTabLabel
            },
            pane,
        ),
        if (u.canNewFloating) MenuItem(PaletteAction.NewFloatingPane, NewFloatingPaneCommand, tab) else null,
        MenuItem(
            PaletteAction.Minimize, if (u.floating) MinimizeFloatingLabel else FloatAndMinimizeLabel, pane && u.canStash,
            note = if (pane && !u.canStash) StashBlockedNote else null,
        ),
        MenuItem(PaletteAction.MinimizeAll, MinimizeAllFloatingLabel, tab && u.floatingToggle != null),
        // The corner moves come after the pane moves: "move" and Enter runs the first enabled match, a pane move (#220).
        // They come after the jumps too: "top" and "bottom" are the ends of the history before they are corners (#543).
    ).filterNotNull() + PaneDirection.entries.map { MenuItem<PaletteAction>(PaletteAction.MovePane(it), it.label, pane && it in u.moves) } +
        PaneJump.entries.map { MenuItem<PaletteAction>(PaletteAction.Jump(it), jumpLabel(it), shownPane) } +
        listOf(MenuItem(PaletteAction.PreviousPlace, "Previous place", u.previousPlace), MenuItem(PaletteAction.NextPlace, "Next place", u.nextPlace)) +
        CapsuleCorner.entries.map { MenuItem<PaletteAction>(PaletteAction.MoveCapsules(it), moveCornerLabel(it), it != u.capsuleCorner) } + listOf<MenuItem<PaletteAction>?>(
        if (u.paneCount != 1) MenuItem(PaletteAction.ClosePane, "Close Pane", pane && u.paneCount > 1) else null,
        if (u.undoCloseOffered) MenuItem(PaletteAction.UndoClose, UndoCloseCommand, u.canUndoClose) else null,
        MenuItem(PaletteAction.CopyMode, "Copy Mode", pane),
        MenuItem(PaletteAction.InsertPhoto, InsertPhotoCommand, pane),
        MenuItem(PaletteAction.InsertFile, InsertFileCommand, pane),
        if (u.canUploadToShellFolder) MenuItem(PaletteAction.UploadToShellFolder, UploadToShellFolderCommand, pane) else null,
        MenuItem(PaletteAction.RenamePane, RenamePaneCommand, pane),
        MenuItem(PaletteAction.CopyPaneId, CopyPaneIdCommand, pane),
        MenuItem(PaletteAction.TextLarger, "Text Size Larger", shownPane),
        MenuItem(PaletteAction.TextSmaller, "Text Size Smaller", shownPane),
        MenuItem(PaletteAction.TextReset, "Text Size Reset", shownPane),
        if (u.canClearTerminal) MenuItem(PaletteAction.ClearTerminal, ClearTerminalCommand, pane) else null,
        if (u.canResetTerminal) MenuItem(PaletteAction.ResetTerminal, ResetTerminalCommand, pane) else null,
        if (u.connected && !u.tunnels) null else MenuItem(PaletteAction.ForwardPort, ForwardPortCommand, pane && u.tunnels),
        MenuItem(PaletteAction.Settings, "Settings…"),
    ).filterNotNull()
    return (if (u.shellPane) unitItems else unitItems.filter { !it.action.needsShell }) + u.acrossRemotes
}

/**
 * A palette command that moves the focus to [block], with the line its row says of its resume candidate
 * ([resumeLine]), if any (#800).
 */
data class FocusPaneCommand(val label: String, val block: String, val description: String? = null)

/**
 * The palette's `Focus Pane` commands: one for every pane the shown tab [window] of [state] draws
 * ([keyboardPaneBlocks]: a zoomed tab draws only the zoomed pane and the floating ones), but the
 * [focused] one. Each is named as the minimap's picker names it (#172): the pane's label ([paneLabel], its
 * number in the whole tab, which the pane menu shows as its target), then its row's name ([zoomPaneName]),
 * and its description is the line that row says of what resumes (#800).
 */
fun focusPaneCommands(window: WindowInfo, state: UiState, focused: String?): List<FocusPaneCommand> {
    val tabPanes = tabBlocks(window)
    return keyboardPaneBlocks(window).filter { it != focused }.mapNotNull { block ->
        paneCommandLabel("Focus Pane", tabPanes, block, state, window)?.let {
            FocusPaneCommand(it, block, paneResumeLine(state, window, block))
        }
    }
}

/**
 * A palette command that makes [block] the full screen pane in place of the one that is (#157), with the line its
 * row says of its resume candidate ([resumeLine]), if any (#800).
 */
data class FullScreenPaneCommand(val label: String, val block: String, val description: String? = null)

/**
 * The palette's `Full Screen Pane` commands while the shown tab [window] is zoomed: one for every other pane of the
 * tab, tiled or floating, in the order the minimap's picker has them ([tabBlocks]), named as the `Focus Pane` ones
 * are. They are the picker's taps for a keyboard: the zoom hides the tiled panes, so no `Focus Pane` reaches them.
 */
fun fullScreenPaneCommands(window: WindowInfo, state: UiState): List<FullScreenPaneCommand> {
    val zoomed = window.zoomed ?: return emptyList()
    val tabPanes = tabBlocks(window)
    if (zoomed !in tabPanes) return emptyList()
    return tabPanes.filter { it != zoomed }.mapNotNull { block ->
        paneCommandLabel("Full Screen Pane", tabPanes, block, state, window)?.let {
            FullScreenPaneCommand(it, block, paneResumeLine(state, window, block))
        }
    }
}

/**
 * "[verb]: Pane n · name", the name the minimap's picker gives [block] of [window] ([zoomPaneName]): one line,
 * and the pane's label from the server only when nothing else names it. Null for a pane not in [tabPanes].
 */
private fun paneCommandLabel(verb: String, tabPanes: List<String>, block: String, state: UiState, window: WindowInfo): String? {
    val label = paneLabel(tabPanes, block) ?: return null
    return "$verb: $label · ${zoomPaneName(state, window, block)}"
}

/** The line [block]'s row of [window] says of its resume record, or null while it has none (#800). */
private fun paneResumeLine(state: UiState, window: WindowInfo, block: String): String? =
    window.paneRow(state, state.session.orEmpty(), block).resumeLine()

/** How a remote's connection reads: the colour and the glyph of its mark. */
enum class ConnectionLevel { Up, Busy, Down }

/**
 * Where a remote's connection is, in the one wording of every surface that shows it: the
 * sidebar's dot and second line, the rail's mark, the empty pane area and the capsule over
 * paused panes. [words] name it, [level] colours it, and [canReconnect] says whether
 * "Reconnect" is offered. It is offered where the core waits to retry by itself, and tries
 * again at once. A first attempt that is under way has nothing to restart.
 */
enum class ConnectionPhase(val words: String, val level: ConnectionLevel, val canReconnect: Boolean) {
    Connected("Connected", ConnectionLevel.Up, canReconnect = false),
    Connecting("Connecting…", ConnectionLevel.Busy, canReconnect = false),
    Reconnecting("Reconnecting…", ConnectionLevel.Busy, canReconnect = true),
    Failed("Connection failed", ConnectionLevel.Down, canReconnect = true),
    Offline("Offline", ConnectionLevel.Down, canReconnect = true),
    NoNetwork("No network", ConnectionLevel.Down, canReconnect = false),
    /** The remote is on the phone's local network and Android's leave for it is not given (#716): the empty pane area offers to ask. */
    LocalNetwork("Local network access is off", ConnectionLevel.Down, canReconnect = false),
    /** The active remote the user removed: its connection is gone. */
    Removed("Removed", ConnectionLevel.Down, canReconnect = false),
}

/**
 * The phase of a connection whose core reports [status]. `idle` is the status before the core's
 * first report, so it is the first attempt too. A status this app does not know is Offline:
 * it is not taken for a working connection. The [removed] remote is Removed whatever it says.
 */
fun connectionPhase(status: String, removed: Boolean, noNetwork: Boolean = false): ConnectionPhase = when {
    removed -> ConnectionPhase.Removed
    status == "connected" -> ConnectionPhase.Connected
    noNetwork -> ConnectionPhase.NoNetwork
    status == LOCAL_NETWORK_STATUS -> ConnectionPhase.LocalNetwork
    status == "connecting" || status == "idle" -> ConnectionPhase.Connecting
    status == "reconnecting" -> ConnectionPhase.Reconnecting
    status == "error" -> ConnectionPhase.Failed
    else -> ConnectionPhase.Offline
}

/** A connection's mark: its [level], the [word] for it, and whether "Reconnect" is offered. */
data class ConnectionMark(val level: ConnectionLevel, val word: String, val canReconnect: Boolean)

/**
 * The mark for a remote's connection [status] ([connectionPhase]). The rail draws it, and so do
 * the capsule over paused panes and the sidebar's dot, so all three read alike.
 */
fun connectionMark(status: String, removed: Boolean, noNetwork: Boolean = false): ConnectionMark =
    connectionPhase(status, removed, noNetwork).let { ConnectionMark(it.level, it.words, it.canReconnect) }

/**
 * Whether the panes take no input because their connection [status] is down. A key typed then
 * would be dropped without a word, or reach the shell in part after the reconnect. Every
 * status but `connected` pauses, also one this app does not know.
 */
fun paneInputPaused(status: String): Boolean = status != "connected"

/**
 * The tab the workspace draws: the one the state names, else the first. The state may name no
 * tab yet, or one that has just closed.
 */
fun shownWindow(state: UiState): WindowInfo? = state.windows.firstOrNull { it.id == state.window } ?: state.windows.firstOrNull()

/**
 * The first pane of the tab the workspace draws ([shownWindow]), docked or floating
 * ([tabBlocks]): what [panesPaused] calls the shown tab's first pane. Null without a tab or a pane.
 */
fun shownFirstPane(state: UiState): String? = shownWindow(state)?.let(::tabBlocks)?.firstOrNull()

/**
 * The pane of the state's tab that takes the keys: the one with the focus, else the first drawn. None while the state
 * names no tab, or one it does not have yet.
 */
internal fun keyedPane(state: UiState): String? {
    val panes = state.windows.firstOrNull { it.id == state.window }?.let(::keyboardPaneBlocks).orEmpty()
    return state.focused?.takeIf { it in panes } ?: panes.firstOrNull()
}

/**
 * The block the terminal input (the soft keyboard, the key bar, a hardware keyboard) sends to:
 * [pane], the pane the workspace on screen takes input for, when it has one. There is none
 * while the sidebar covers the panes ([panesHidden]): no key goes to a pane the user does not
 * see. There is none while the input is [paused] ([paneInputPaused]) either.
 */
fun inputTarget(panesHidden: Boolean, paused: Boolean, pane: String?): String? =
    if (panesHidden || paused) null else pane

/**
 * Whether panes are on screen while their input is [paused] ([paneInputPaused]): the shown tab
 * has a [firstPane] and the sidebar does not cover it ([panesHidden]). A key of a
 * hardware keyboard then goes nowhere (`hardwareKeyRoute`).
 */
fun panesPaused(panesHidden: Boolean, paused: Boolean, firstPane: String?): Boolean =
    paused && !panesHidden && firstPane != null
