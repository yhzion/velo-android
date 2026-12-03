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
data class GlobalSlot(val remote: String, val session: String, val tab: String?, val group: Int)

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

/** The rules of the order. The app uses [NativeGlobalTabRules]; a JVM test, which cannot load the core, a fake. */
interface GlobalTabRules {
    /** The order of every tab [input] lists ([globalInput]). */
    fun order(input: String): GlobalOrder
    /** The feel of passing from a place of [fromGroup] to a place of [toGroup]. */
    fun feel(fromGroup: Int, toGroup: Int): PassFeel
}

/** The core's order ([io.github.yhzion.velo.GlobalTabsNative]). */
object NativeGlobalTabRules : GlobalTabRules {
    override fun order(input: String) = readGlobalOrder(io.github.yhzion.velo.GlobalTabsNative.order(input))
    override fun feel(fromGroup: Int, toGroup: Int) = PassFeel.ofCode(io.github.yhzion.velo.GlobalTabsNative.feel(fromGroup, toGroup))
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
