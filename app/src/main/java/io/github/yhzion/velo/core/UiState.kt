package io.github.yhzion.velo.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.Json

/** UI model published by the core through [CoreListener.onState]. Decoding only; no logic. */
@Immutable
@Serializable
data class UiState(
    val status: String = "idle",
    val server: String = "",
    /** Operating system account the server runs as; "" until the server says. */
    val account: String = "",
    val sessions: List<SessionInfo> = emptyList(),
    val session: String? = null,
    val windows: List<WindowInfo> = emptyList(),
    val window: String? = null,
    val focused: String? = null,
    val blocks: Map<String, BlockInfo> = emptyMap(),
    /** The remote's ports this phone forwards (#226), in the order they were made. */
    val forwards: List<ForwardInfo> = emptyList(),
    val canTransferWindow: Boolean = false,
    /** The server has `session.new_layer`: the pane menu and the palette offer New Floating Pane (#664). */
    val canNewFloating: Boolean = false,
    val canClearTerminal: Boolean = false,
    /** The server's terminals can be reset (`block_creator.list` names `reset`), so the palette offers Reset Terminal (#647). */
    val canResetTerminal: Boolean = false,
    /**
     * The server makes `com.superlogical.fs` blocks (`block_creator.list`) and runs on Linux, so an archive can go into the working directory of a shell's
     * terminal (`VeloCore.shellUpload`, #1057); false until both are known, and while not connected.
     */
    val canUploadToShellFolder: Boolean = false,
    /** True while Undo Close can ask the server for what a person closed last back (#631): the server holds it still, on this connection. */
    val undoCloseAvailable: Boolean = false,
    val undoCloseId: Long = 0,
    val settledCloseId: Long = 0,
    val confirmedCloseId: Long = 0,
    /**
     * How many balances of the core's auto-balance evened out a split that came with a ratio of its own (#859): the
     * count rises once per balance, though it moves several such splits, and each of them is told of once. The core
     * remembers such splits by session and over a link loss, and never tells of a split this phone made itself,
     * which it knows by the ids the server's answers name. The workspace shows a notice when it changes.
     */
    val balanceNoticeId: Long = 0,
    val serverVersion: String? = null,
    val controlApiRevision: Long? = null,
    /** What the server's `server.version` names besides its version (#620): its commit, its own API revision, its platform. */
    val serverCommit: String? = null,
    val serverApiRevision: Long? = null,
    val serverPlatform: String? = null,
    /**
     * The `host_id` of the machine and account the server runs as, from its `server.status` (#855): the same through
     * every address that reaches that server. Null until it says, when it names none, and while not connected.
     */
    val serverHostId: String? = null,
    /** Rex server's `instance_id`. Null while unknown; empty if the server confirmed it has none. */
    val serverInstanceId: String? = null,
) {
    /**
     * What the UI derives from this state and keeps with it ([StateMemo], #358): not on the wire. Main thread only.
     * [copy] does not carry it: a copied state, [steady]'s for one, holds other titles and derives its own.
     */
    @Transient
    internal val memo: StateMemo = StateMemo()
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        fun decode(text: String): UiState = json.decodeFromString(serializer(), text)
    }
}

/**
 * What the UI derives from one [UiState] and keeps with it (#358): every consumer of that state gets the same
 * result, a new state derives anew, and a state that is gone takes its results with it. The core keeps it and does
 * not type what it holds. Main thread only: nothing guards the slots.
 */
internal class StateMemo {
    private var slots: HashMap<Any, Any>? = null

    /** What [key] derives, made once per state by [derive] and then the same instance. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getOrPut(key: Any, derive: () -> T): T {
        val held = (slots?.get(key)) as T?
        if (held != null) return held
        return derive().also { value -> (slots ?: HashMap<Any, Any>(32).also { slots = it })[key] = value }
    }
}

/**
 * This state without what programs change many times a second: the titles of tabs and panes, and
 * the titles and summaries of their reports. An agent sets its title several times a second while it
 * works. A screen that draws none of these reads this state ([io.github.yhzion.velo.HostConnection.steady])
 * and is not composed again for each new title.
 */
fun UiState.steady(): UiState = copy(
    sessions = sessions.map { s -> s.tabs?.let { tabs -> s.copy(tabs = tabs.map(TabInfo::untitled)) } ?: s },
    blocks = blocks.mapValues { (_, b) -> b.copy(title = "", statusTitle = "", statusSummary = "") },
)

private fun TabInfo.untitled() = copy(title = "", statusTitle = "", statusSummary = "")

/**
 * A state the core delivered, and its [steady] copy, made together on the thread that decoded them (the
 * core's callback thread): making the copy on the main thread would cost a copy of every tab and
 * block for each delivery, although it equals the last one whenever only a title changed.
 */
internal class StateDelivery(val state: UiState) {
    val steady: UiState = state.steady()
}

/** Confined to the native serialized onState callback (not to the main thread). */
internal class StateAccumulator(private val postFullRequest: () -> Unit) {
    private var generation = 0L
    private var snapshot: UiState? = null
    private var awaitingFull = false

    fun accept(gen: Long, full: Boolean, text: String): StateDelivery? {
        if (gen <= generation || (!full && (awaitingFull || snapshot == null || gen != generation + 1))) {
            return reject()
        }
        val next = try {
            wireJson.decodeFromString(StateDecoder(if (full) null else snapshot), text)
        } catch (_: IllegalArgumentException) { // Includes SerializationException and invalid group membership.
            return reject()
        }
        snapshot = next
        generation = gen
        awaitingFull = false
        return StateDelivery(next)
    }

    private fun reject(): StateDelivery? {
        if (!awaitingFull) {
            awaitingFull = true
            postFullRequest()
        }
        return null
    }
}

private val wireJson = Json { ignoreUnknownKeys = true }

/** Decode the flat native groups directly into their final lists/maps. No JSON tree or
 * serialization of the previous state. A null base requires a complete replacement. */
private class StateDecoder(private val base: UiState?) : DeserializationStrategy<UiState> {
    override val descriptor get() = UiState.serializer().descriptor

    override fun deserialize(decoder: Decoder): UiState = decoder.decodeStructure(descriptor) {
        var status = base?.status
        var server = base?.server
        var account = base?.account
        var canTransferWindow = base?.canTransferWindow
        var canNewFloating = base?.canNewFloating
        var canClearTerminal = base?.canClearTerminal
        var canResetTerminal = base?.canResetTerminal
        var canUploadToShellFolder = base?.canUploadToShellFolder
        var undoCloseAvailable = base?.undoCloseAvailable
        var undoCloseId = base?.undoCloseId
        var settledCloseId = base?.settledCloseId
        var confirmedCloseId = base?.confirmedCloseId
        var balanceNoticeId = base?.balanceNoticeId
        var serverVersion = base?.serverVersion
        var controlApiRevision = base?.controlApiRevision
        var serverCommit = base?.serverCommit
        var serverApiRevision = base?.serverApiRevision
        var serverPlatform = base?.serverPlatform
        var serverHostId = base?.serverHostId
        var serverInstanceId = base?.serverInstanceId
        var session = base?.session
        var window = base?.window
        var focused = base?.focused
        var sessions = base?.sessions
        var windows = base?.windows
        var blocks = base?.blocks
        var forwards = base?.forwards
        var seen = 0
        while (true) {
            val i = decodeElementIndex(descriptor)
            if (i == CompositeDecoder.DECODE_DONE) break
            val bit = 1 shl i
            require(seen and bit == 0) { "Duplicate state field" }
            seen = seen or bit
            when (descriptor.getElementName(i)) {
                "status" -> status = decodeStringElement(descriptor, i)
                "server" -> server = decodeStringElement(descriptor, i)
                "account" -> account = decodeStringElement(descriptor, i)
                "canTransferWindow" -> canTransferWindow = decodeBooleanElement(descriptor, i)
                "canNewFloating" -> canNewFloating = decodeBooleanElement(descriptor, i)
                "canClearTerminal" -> canClearTerminal = decodeBooleanElement(descriptor, i)
                "canResetTerminal" -> canResetTerminal = decodeBooleanElement(descriptor, i)
                "canUploadToShellFolder" -> canUploadToShellFolder = decodeBooleanElement(descriptor, i)
                "undoCloseAvailable" -> undoCloseAvailable = decodeBooleanElement(descriptor, i)
                "undoCloseId" -> undoCloseId = decodeLongElement(descriptor, i)
                "settledCloseId" -> settledCloseId = decodeLongElement(descriptor, i)
                "confirmedCloseId" -> confirmedCloseId = decodeLongElement(descriptor, i)
                "balanceNoticeId" -> balanceNoticeId = decodeLongElement(descriptor, i)
                "serverVersion" -> serverVersion = decodeSerializableElement(descriptor, i, idSerializer)
                "controlApiRevision" -> controlApiRevision = decodeSerializableElement(descriptor, i, revisionSerializer)
                "serverCommit" -> serverCommit = decodeSerializableElement(descriptor, i, idSerializer)
                "serverApiRevision" -> serverApiRevision = decodeSerializableElement(descriptor, i, revisionSerializer)
                "serverPlatform" -> serverPlatform = decodeSerializableElement(descriptor, i, idSerializer)
                "serverHostId" -> serverHostId = decodeSerializableElement(descriptor, i, idSerializer)
                "serverInstanceId" -> serverInstanceId = decodeSerializableElement(descriptor, i, idSerializer)
                "session" -> session = decodeSerializableElement(descriptor, i, idSerializer)
                "window" -> window = decodeSerializableElement(descriptor, i, idSerializer)
                "focused" -> focused = decodeSerializableElement(descriptor, i, idSerializer)
                "sessions" -> sessions = decodeSerializableElement(descriptor, i, sessionsSerializer)
                "windows" -> windows = decodeSerializableElement(descriptor, i, windowsSerializer)
                "blocks" -> blocks = decodeSerializableElement(descriptor, i, blocksSerializer)
                "forwards" -> forwards = decodeSerializableElement(descriptor, i, forwardsSerializer)
                else -> throw SerializationException("Unmapped state field: " + descriptor.getElementName(i))
            }
        }
        // Members of the scalar group travel together. In particular, explicit null ids
        // replace old selections; if the group is absent the old ids survive unchanged.
        val scalars = seen and scalarMask
        require(seen != 0 && (scalars == 0 || scalars == scalarMask)) { "Incomplete state group" }
        if (base == null) require(seen == fullMask) { "Incomplete full state" }
        UiState(status = requireNotNull(status), server = requireNotNull(server),
            account = requireNotNull(account), session = session, window = window, focused = focused,
            canTransferWindow = requireNotNull(canTransferWindow),
            canNewFloating = requireNotNull(canNewFloating),
            canClearTerminal = requireNotNull(canClearTerminal),
            canResetTerminal = requireNotNull(canResetTerminal),
            canUploadToShellFolder = requireNotNull(canUploadToShellFolder),
            undoCloseAvailable = requireNotNull(undoCloseAvailable),
            undoCloseId = requireNotNull(undoCloseId),
            settledCloseId = requireNotNull(settledCloseId),
            confirmedCloseId = requireNotNull(confirmedCloseId),
            balanceNoticeId = requireNotNull(balanceNoticeId),
            serverVersion = serverVersion, controlApiRevision = controlApiRevision,
            serverCommit = serverCommit, serverApiRevision = serverApiRevision, serverPlatform = serverPlatform,
            serverHostId = serverHostId,
            serverInstanceId = serverInstanceId,
            sessions = requireNotNull(sessions), windows = requireNotNull(windows), blocks = requireNotNull(blocks),
            forwards = requireNotNull(forwards))
    }

    companion object {
        private val idSerializer = String.serializer().nullable
        private val revisionSerializer = Long.serializer().nullable
        private val sessionsSerializer = ListSerializer(SessionInfo.serializer())
        private val windowsSerializer = ListSerializer(WindowInfo.serializer())
        private val blocksSerializer = MapSerializer(String.serializer(), BlockInfo.serializer())
        private val forwardsSerializer = ListSerializer(ForwardInfo.serializer())
        private val fields = UiState.serializer().descriptor
        private val fullMask = (1 shl fields.elementsCount) - 1
        private val scalarMask = listOf("status", "server", "account", "session", "window", "focused", "forwards", "canTransferWindow", "canNewFloating",
            "canClearTerminal",
            "canResetTerminal",
            "canUploadToShellFolder",
            "undoCloseAvailable",
            "undoCloseId",
            "settledCloseId",
            "confirmedCloseId",
            "balanceNoticeId",
            "serverVersion", "controlApiRevision", "serverCommit", "serverApiRevision", "serverPlatform", "serverHostId", "serverInstanceId")
            .fold(0) { mask, name -> mask or (1 shl fields.getElementIndex(name)) }
    }
}

/**
 * A port of the remote that the phone forwards (#226): [host]:[port] on the remote, reached on
 * the phone at `127.0.0.1:`[localPort] through the tunnel block [block]. [connections] counts the
 * connections it relays now. [rexHost] is the other machine of the remote that the port is on, as
 * [BlockInfo.rexHost] names it; null for the server's own (#1330). [gone] says that block is gone on the
 * remote: the forward relays nothing until it is made again (#1421). [server] is the server whose port it is, by what
 * that says it is ([UiState.serverHostId]); null when it did not say.
 */
@Immutable
@Serializable
data class ForwardInfo(
    val block: String, val host: String, val port: Int, val localPort: Int, val connections: Int = 0, val callbackHost: String? = null,
    val rexHost: String? = null, val gone: Boolean = false, val server: String? = null,
) {
    /** The address as a link writes it, with an IPv6 host in brackets; one of another machine says so. */
    val label: String get() = (if (':' in host) "[$host]:$port" else "$host:$port") + if (rexHost == null) "" else " on another machine"

    /**
     * Whether this is what [earlier] is now: its own tunnel, or the one that was made again for it since (#1421). Its server
     * can have said only since then which one it is.
     */
    fun isNow(earlier: ForwardInfo): Boolean =
        host == earlier.host && port == earlier.port && localPort == earlier.localPort && rexHost == earlier.rexHost && callbackHost == earlier.callbackHost &&
            if (block == earlier.block) earlier.server == null || server == earlier.server
            else server != null && server == earlier.server && callbackHost == null
}

/**
 * A session of the server. [tabs] are its tabs in order. Null means they are not known: that
 * session's view has not arrived, the request for it failed, or the connection is parked. An
 * empty list is a session that really has no tabs.
 */
@Immutable
@Serializable
data class SessionInfo(val id: String, val label: String = "", val tabs: List<TabInfo>? = null)

/**
 * A tab of any session, as the sidebar lists it. [panes] counts the panes it draws and [active]
 * marks the tab its session shows. [minimized] is true when it also has a pane in a minimized
 * layer: not drawn, not in [panes], never the lead block, and still running. [block] is its lead block (the focused pane, else the first; null
 * when unknown), and [title], [program], [cwd], [activity] and [since] describe that block as the same
 * fields of [BlockInfo] do ([program] is "" while the core has not learned it).
 */
@Immutable
@Serializable
data class TabInfo(
    val id: String,
    val label: String = "",
    val icon: String? = null,
    val panes: Int = 1,
    val terminalBlocks: List<String> = emptyList(),
    val active: Boolean = false,
    val minimized: Boolean = false,
    val block: String? = null,
    val title: String = "",
    val program: String = "",
    val cwd: String = "",
    val activity: String = "idle",
    val since: Long? = null,
    val statusTitle: String = "",
    val kind: String? = null,
    val reportedIdle: Boolean = false,
    val titleIsLabel: Boolean = false,
    val statusSummary: String = "",
    /** How far a working or blocked program says it is, 0 to 100 (OSC 7501); null when it did not say. */
    val progress: Int? = null,
    /**
     * The programs of the panes it draws other than [block], as [icon] names that one's, in layout order; null for one
     * the core does not know. Empty for a tab of one pane (#226).
     */
    val others: List<String?> = emptyList(),
    /**
     * How the tab places its panes, as [WindowInfo.layout], [WindowInfo.zoomed],
     * [WindowInfo.floating] and [WindowInfo.floatingLayouts] say it for a tab of the shown session. The core writes them for the
     * tabs of the other sessions only (#506): a tab of the shown session is read from
     * [UiState.windows].
     */
    val layout: LayoutNode? = null,
    val zoomed: String? = null,
    val floating: List<FloatingLayer> = emptyList(),
    val floatingLayouts: List<FloatingLayout> = emptyList(),
    /** The name someone gave the lead block, as [BlockInfo.givenName] says it (#665). */
    val givenName: String = "",
    /** The pane's resume candidate, as [BlockInfo.resume] names it (#800). */
    val resume: String = "",
    /** Only an explicitly trusted choice is eligible. Older snapshots carry the name alone. */
    val resumeEligible: Boolean = false,
    /** Exact catalog ID from the core. An older snapshot or an unknown program has none. */
    val glyph: String? = null,
    /** One ID per [others] slot, including nulls, in layout order. */
    val otherGlyphs: List<String?> = emptyList(),
    /** Every pane it draws is a shell at its own prompt ([BlockInfo.atPrompt], #1333). Its minimized panes are [minimized]'s to tell. */
    val atPrompt: Boolean = false,
)

@Immutable
@Serializable
data class WindowInfo(
    val id: String,
    val label: String = "",
    val icon: String? = null,
    val layout: LayoutNode? = null,
    val zoomed: String? = null,
    /** True when the tab has a pane in a minimized layer: it is in neither [layout] nor [floating], and still runs. */
    val minimized: Boolean = false,
    val floating: List<FloatingLayer> = emptyList(),
    val minimizedBlocks: List<String> = emptyList(),
    /** [minimizedBlocks] grouped by minimized layer, in layer stack order; one entry per stashed layer. */
    val minimizedLayers: List<List<String>> = emptyList(),
    /** The floating layers of [floating] that hold a split, with their layout (#572); a layer of one pane has none. */
    val floatingLayouts: List<FloatingLayout> = emptyList(),
    /** Exact catalog ID from the core. An older snapshot or an unknown program has none. */
    val glyph: String? = null,
)

/** Either a leaf (`block`) or a binary split (`dir` row|column, `ratio` = share of `first`). */
@Immutable
@Serializable
data class LayoutNode(
    val block: String? = null,
    val dir: String? = null,
    val ratio: Float = 0.5f,
    val first: LayoutNode? = null,
    val second: LayoutNode? = null,
) {
    fun blocks(): List<String> =
        if (block != null) listOf(block) else (first?.blocks().orEmpty() + second?.blocks().orEmpty())
}

/**
 * A floating pane: fractions of the pane area. [layer] is the id of its layer, "" when the server gave none: the panes
 * of one layer move together (#567). [box] is that layer's own `[x, y, w, h]`; null when it is this pane's box (a layer
 * of one pane).
 */
@Immutable
@Serializable
data class FloatingLayer(
    val block: String, val x: Float = 0.1f, val y: Float = 0.1f, val w: Float = 0.5f, val h: Float = 0.5f,
    val layer: String = "", val box: List<Float>? = null,
)

/** A floating layer with a split (#572): its [layer] id and its [layout], as [WindowInfo.layout] is the tiled one's. */
@Immutable
@Serializable
data class FloatingLayout(val layer: String, val layout: LayoutNode)

/**
 * `program` and `cwd` describe the terminal's foreground process ("" when unknown).
 * `activity` is what its program last reported: idle, done, working, error or blocked.
 * `since` is when that report arrived at the server, as Unix milliseconds.
 */
@Immutable
@Serializable
data class BlockInfo(
    val title: String = "",
    val icon: String? = null,
    val program: String = "",
    val cwd: String = "",
    val activity: String = "idle",
    val since: Long? = null,
    val statusTitle: String = "",
    val kind: String? = null,
    val reportedIdle: Boolean = false,
    val titleIsLabel: Boolean = false,
    val statusSummary: String = "",
    /** How far a working or blocked program says it is, 0 to 100 (OSC 7501); null when it did not say. */
    val progress: Int? = null,
    /**
     * The name someone gave the block (`Rename Pane…`, `rex split --label`, another client's rename): its label when
     * that is not Rex's default "shell" or an ID-made "Block 89abcdef"; "" for none (#665). [title] stays what the
     * terminal reports.
     */
    val givenName: String = "",
    /** Program name of the server's chosen resume record, or "" without one. No arguments or environment (#800). */
    val resume: String = "",
    /** Only an explicitly trusted choice is eligible. Older snapshots carry the name alone. */
    val resumeEligible: Boolean = false,
    /** Exact catalog ID from the core. An older snapshot or an unknown program has none. */
    val glyph: String? = null,
    /**
     * The block draws a terminal this phone renders (#1220): Rex's own shell, or a block of another creator whose
     * `ui` names a terminal. False for one that draws none (audio, an unknown kind), which gets no stream and takes
     * no keys. A core or a snapshot from before it says nothing, and every block was a shell then.
     */
    val terminalUi: Boolean = true,
    /**
     * The block is a terminal of Rex's own creator, `com.superlogical.terminal` (#1220): its title, size, typed input,
     * Compose, uploads, clearing and resetting, port forwards and pane notifications are that creator's methods. A
     * terminal of another creator draws and takes keys and pastes through the server's generic events, and has methods
     * of its own, such as its size (#1388). True when nothing is said, as for [terminalUi].
     */
    val terminalApi: Boolean = true,
    /**
     * What the server says of a plugin block that cannot run now (#1220), in its own words; null while it is
     * available, and for every block the server says nothing of. The pane keeps its place and takes no input.
     */
    val unavailableReason: String? = null,
    /**
     * Its own shell is in front, at its prompt: closing the pane ends no program (#1333). A script is none, though its
     * [program] is a shell's name too. False also while nobody knows, and for a core or a snapshot from before it.
     */
    val atPrompt: Boolean = false,
    /**
     * The machine the pane runs on (#1330): null for the server's own, else another host the server relays the pane
     * of, by the server's record of it. A port forward of the pane, or an upload to it, is made there. The record is
     * no name for the person ([io.github.yhzion.velo.ui.machineName]). A server below control API revision 48 does not
     * say it, so there a pane of another host reads as one of the server's own.
     */
    val rexHost: String? = null,
)

/**
 * Whether [block] takes the methods of Rex's own terminal creator ([BlockInfo.terminalApi], #1220). A block this state
 * does not describe (one of a session not shown) is taken for a shell, as every pane was before, so that a feature
 * that reaches such a pane keeps doing what it did.
 */
fun UiState.shellBlock(block: String): Boolean = blocks[block]?.terminalApi != false

/**
 * Whether [block] takes keys and pastes now (#1220): it draws a terminal ([BlockInfo.terminalUi]) and the server does
 * not say it is unavailable ([BlockInfo.unavailableReason]). A block this state does not describe takes them, as
 * [shellBlock] says of it.
 */
fun UiState.takesInput(block: String): Boolean = blocks[block]?.let { it.terminalUi && it.unavailableReason == null } ?: true
