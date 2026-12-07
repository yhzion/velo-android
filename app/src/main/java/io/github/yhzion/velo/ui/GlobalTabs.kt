package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * One order of every tab of every session of every connected remote (#507, epic #504), which the rail's window wheel
 * and the overview's row and grid all walk. The order and the feel between two places are the core's
 * (`native/src/rex/GlobalTabs.zig`); this file builds the core's input from the remotes' states and reads its answer.
 */

/**
 * A place of the order: the tab [tab] of the session [session] on the remote whose row id is [remote]
 * ([Remote.id]). A null [tab] is that session's New Tab card. [group] numbers the sessions that have places, from 0,
 * across remotes: two places of one group are tabs of one session. Groups compare only within one [GlobalOrder]
 * (with and without New Tab cards an empty session differs); a session is found again by [remote] and [session].
 */
@Serializable
data class GlobalSlot(val remote: String, val session: String, val tab: String?, val group: Int) {
    /** What tells it from places of other sessions and remotes, whose tabs may share an id (#510): the rail counts by it. */
    val key: String get() = "$remote\u0000$session\u0000$tab"
}

/** The order: every place in turn, and the index of the shown tab's place ([shown]), -1 when it has none. */
@Serializable
data class GlobalOrder(val slots: List<GlobalSlot>, val shown: Int) {
    companion object {
        /** No place at all: what the order is when the core cannot give one. */
        val Empty = GlobalOrder(emptyList(), -1)
    }
}

/** The feel of passing from one place to the next: [Tick] inside a session, [Boundary] into another session or remote. [code] is what crosses JNI. */
enum class PassFeel(val code: Int) {
    Tick(0),
    Boundary(1);

    companion object {
        /** The feel a code stands for; an unknown one is [Tick]. */
        fun ofCode(code: Int) = entries.firstOrNull { it.code == code } ?: Tick
    }
}

/**
 * What the card of a tab of another session draws (#511): its [Tile] and name alone; its panes under a cover, [Covered] —
 * they stand (none lost its screen), and either one has yet to draw the screen it holds, or the panes that came wait
 * covered in their places alone (#532); or its [Panes], in the tab's layout. [code] is what crosses JNI.
 */
enum class CardFace(val code: Int) {
    Tile(0),
    Covered(1),
    Panes(2);

    companion object {
        /** The face a code stands for; an unknown one is [Tile]. */
        fun ofCode(code: Int) = entries.firstOrNull { it.code == code } ?: Tile
    }
}

/**
 * What one look at the panes of the card of another session's tab found (#511), as the core's bits. [ready]: the panes
 * the card keeps stand — none of them lost its latest screen, and the tab has panes at all; a pane that came is waited
 * for, not held against them (#532). [drawn]: every pane the card counts has put a frame of it on the surface this card
 * gave it. [fresh]: with this look the panes became the ones to draw, so their views are made anew and their frames
 * count from now. [keeping]: the panes that stay keep what they drew, and the panes that came are covered in their
 * places alone (#532).
 */
@JvmInline
value class CardLook(val bits: Int) {
    val ready: Boolean get() = bits and 1 != 0
    val drawn: Boolean get() = bits and 2 != 0
    val fresh: Boolean get() = bits and 4 != 0
    val keeping: Boolean get() = bits and 8 != 0

    companion object {
        /** No pane stands to draw. */
        val None = CardLook(0)
    }
}

/** The rules of the order. The app uses [NativeGlobalTabRules]; a JVM test, which cannot load the core, a fake. */
interface GlobalTabRules {
    /** The order of every tab [input] lists ([globalInput]). */
    fun order(input: String): GlobalOrder
    /** The feel of passing from a place of [fromGroup] to a place of [toGroup]. */
    fun feel(fromGroup: Int, toGroup: Int): PassFeel
    /**
     * Whether the card of a tab of another session wants its panes' streams (#511): [onScreen], and either [rested]
     * there (the row, the grid or the drum stands still) or [wanted] them already.
     */
    fun cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean): Boolean
    /**
     * What that card draws: [wanted] as [cardWants] said, [ready] once every pane holds its latest screen, [drawn] once
     * every pane has put a frame of it on its surface.
     */
    fun cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean): CardFace
    /**
     * One look at that card's panes, after the look that found [was]. [allReady]: each pane of the tab holds its latest
     * screen now. [remade]: a pane that stayed was made anew since it joined the ones to draw, so the surface it had is
     * gone (#532: the card knows by the pane's generation, which the pane moves before its first frame too). [came]: a
     * pane stands in the tab's layout that the card does not count yet. [lost]: a pane the card counts had its screen at
     * the last look and has it no more. [advanced]: each pane the card counts has drawn a frame since it joined them.
     * The panes that stay keep what they drew when a pane comes: the look is [CardLook.keeping], the panes that came are
     * covered in their places alone, and no view of the others is made anew (#532).
     */
    fun cardLook(was: CardLook, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean): CardLook
}

/** The core's order ([io.github.yhzion.velo.GlobalTabsNative]). */
object NativeGlobalTabRules : GlobalTabRules {
    override fun order(input: String) = readGlobalOrder(io.github.yhzion.velo.GlobalTabsNative.order(input))
    override fun feel(fromGroup: Int, toGroup: Int) = PassFeel.ofCode(io.github.yhzion.velo.GlobalTabsNative.feel(fromGroup, toGroup))
    override fun cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean) =
        io.github.yhzion.velo.GlobalTabsNative.cardWants(onScreen, rested, wanted)
    override fun cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean) =
        CardFace.ofCode(io.github.yhzion.velo.GlobalTabsNative.cardFace(wanted, ready, drawn))
    override fun cardLook(was: CardLook, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean) =
        CardLook(io.github.yhzion.velo.GlobalTabsNative.cardLook(was.bits, allReady, remade, came, lost, advanced))
}

private val orderJson = Json { ignoreUnknownKeys = true }

/** The order the core's answer [text] says; [GlobalOrder.Empty] for none (null) or one that does not read. */
internal fun readGlobalOrder(text: String?): GlobalOrder {
    if (text == null) return GlobalOrder.Empty
    return runCatching { orderJson.decodeFromString(GlobalOrder.serializer(), text) }.getOrDefault(GlobalOrder.Empty)
}

/**
 * The core's input for the order of every tab of [rows] (the sidebar's remotes, in its order). [stateOf] gives a
 * remote's state, null for one with no connection; a remote is connected when its state's status is "connected",
 * and the active remote always is (decision D5: it stays while it reconnects).
 * Sessions come from the state's list, tabs from [sessionTabOrder]: what the sidebar folds or its filter hides
 * changes nothing. A session whose tabs are not known goes with `tabs: null`. The shown place is the session and
 * tab the remote [activeId] shows ([shownTabId]); a shown session with no tab goes with `tab: null`, which the core
 * reads as its New Tab card (D5). None while that remote shows no session. [newTabs] asks for each session's New Tab card.
 */
fun globalInput(rows: List<Remote>, stateOf: (Remote) -> UiState?, activeId: String?, newTabs: Boolean): String {
    var shown: Triple<String, String, String?>? = null
    val input = buildJsonObject {
        putJsonArray("remotes") {
            for (row in rows) {
                val state = stateOf(row)
                if (row.id == activeId && state != null) {
                    // A shown session with no shown tab still goes: the core gives its New Tab card (D5).
                    val session = state.session
                    if (session != null) shown = Triple(row.id, session, shownTabId(state))
                }
                addJsonObject {
                    put("remote", row.id)
                    // The active remote stays in the order while it reconnects, as the session strip keeps it (D5).
                    put("connected", state?.status == "connected" || row.id == activeId)
                    putJsonArray("sessions") {
                        if (state != null) for (s in state.sessions) addJsonObject {
                            put("session", s.id)
                            if (s.tabs == null) put("tabs", JsonNull)
                            else putJsonArray("tabs") { sessionTabOrder(state, s.id).forEach { add(it) } }
                        }
                    }
                }
            }
        }
        val at = shown
        if (at == null) put("shown", JsonNull)
        else putJsonObject("shown") {
            put("remote", at.first)
            put("session", at.second)
            if (at.third == null) put("tab", JsonNull) else put("tab", at.third)
        }
        put("newTabs", newTabs)
    }
    return input.toString()
}

/** Whether this place and [other] are the same card: one tab, or one session's New Tab card, whatever their groups' numbers. */
internal fun GlobalSlot.isAt(other: GlobalSlot): Boolean = remote == other.remote && session == other.session && tab == other.tab

/** The place of the card [slot] names in this order; null when the order has no such card (its remote went, its tab or session closed). */
internal fun GlobalOrder.find(slot: GlobalSlot): GlobalSlot? = slots.firstOrNull { it.isAt(slot) }

/** The two pages a horizontal workspace gesture can reveal, fixed until the fingers lift. */
internal data class PageNeighbors(val origin: GlobalSlot, val previous: GlobalSlot?, val next: GlobalSlot?) {
    fun toward(step: Int): GlobalSlot? = when (step) {
        -1 -> previous
        1 -> next
        else -> null
    }

    fun isLocal(slot: GlobalSlot) = slot.remote == origin.remote && slot.session == origin.session
}

/** Use the workspace's displayed tabs inside its session and the wheel's tab-only order at its ends. */
internal fun pageNeighbors(order: GlobalOrder, remote: String?, session: String?, tabs: List<String>, anchor: String?): PageNeighbors? {
    val at = tabs.indexOf(anchor)
    if (session == null || at < 0) return null
    val places = orderPlaces(order, remote, session, tabs.size)
    fun local(tab: String) = GlobalSlot(remote.orEmpty(), session, tab, places.group)
    return PageNeighbors(local(tabs[at]),
        tabs.getOrNull(at - 1)?.let(::local) ?: places.before.lastOrNull(),
        tabs.getOrNull(at + 1)?.let(::local) ?: places.after.firstOrNull())
}

/**
 * The overview's row of every tab (#508), around the shown session's own places: the session [session] on the remote
 * [remote], whose tabs and New Tab card the row draws itself, as it did, at the places 0 until [own]. The cards of the
 * sessions before it in the order are [before], at the places below 0 (the last of them at -1); those after it are
 * [after], from [own] on. [group] is the shown session's in the order. A row whose order does not hold the shown
 * session has no other cards.
 */
internal data class OrderPlaces(
    val remote: String?, val session: String?, val group: Int, val before: List<GlobalSlot>, val own: Int, val after: List<GlobalSlot>,
) {
    /** The first and the last place of the row. */
    val first: Int get() = -before.size
    val last: Int get() = own - 1 + after.size

    /** The card of another session at the place [index]; null at a place of the shown session, and past the row's ends. */
    fun other(index: Int): GlobalSlot? = if (index < 0) before.getOrNull(index + before.size) else after.getOrNull(index - own)

    /** The place of the card [slot] names among the other sessions' cards; null when the row has no such card. */
    fun indexOf(slot: GlobalSlot): Int? {
        before.indexOfFirst { it.isAt(slot) }.takeIf { it >= 0 }?.let { return it - before.size }
        return after.indexOfFirst { it.isAt(slot) }.takeIf { it >= 0 }?.let { it + own }
    }

    /**
     * The sessions of the row for its geometry ([RowGroups]), [gap] px between two of them; null for a row of the shown
     * session alone, which is laid out as before.
     */
    fun groups(gap: Float): RowGroups? =
        if (before.isEmpty() && after.isEmpty()) null else RowGroups(runs(before), own, runs(after), gap)

    /** How many cards each session of [slots] has, in their order. */
    private fun runs(slots: List<GlobalSlot>): List<Int> {
        val sizes = mutableListOf<Int>()
        var last: GlobalSlot? = null
        for (slot in slots) {
            if (last != null && last.group == slot.group) sizes[sizes.lastIndex]++ else sizes += 1
            last = slot
        }
        return sizes
    }

    companion object {
        /** The shown session's [own] places and no other card. */
        fun alone(own: Int, remote: String? = null, session: String? = null) = OrderPlaces(remote, session, 0, emptyList(), own, emptyList())
    }
}

/**
 * The row's places for [order] around the session [session] of the remote [remote], which has [own] places of its own
 * (its tabs as the row draws them, and its New Tab card): the order's cards before that session's and after them. An
 * order without that session (not listed yet, its tabs not known, no order at all) gives the session's places alone.
 */
internal fun orderPlaces(order: GlobalOrder, remote: String?, session: String?, own: Int): OrderPlaces {
    val from = order.slots.indexOfFirst { it.remote == remote && it.session == session }
    if (remote == null || session == null || from < 0) return OrderPlaces.alone(own, remote, session)
    val to = order.slots.indexOfLast { it.remote == remote && it.session == session }
    return OrderPlaces(remote, session, order.slots[from].group, order.slots.subList(0, from).toList(), own,
        order.slots.subList(to + 1, order.slots.size).toList())
}
