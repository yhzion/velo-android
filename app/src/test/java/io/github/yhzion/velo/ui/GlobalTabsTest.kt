package io.github.yhzion.velo.ui

import android.view.HapticFeedbackConstants
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** The input of the order of every tab (#507), the core's answer read back, and the haptic of each feel. */
class GlobalTabsTest {

    private val mac = Remote("r-mac", "MacBook", "https://mac")
    private val ws = Remote("r-ws", "Workstation", "https://ws")
    private val off = Remote("r-off", "Server", "https://off")

    private fun tabs(vararg ids: String, active: String? = null) = ids.map { TabInfo(it, active = it == active) }

    private val macState = UiState(
        status = "connected",
        sessions = listOf(
            SessionInfo("session:b", "brave-isle", tabs("window:b2", "window:b1", active = "window:b1")),
            SessionInfo("session:u", "unknown", null),
            SessionInfo("session:e", "empty", emptyList()),
        ),
        session = "session:b",
        window = "window:b1",
    )
    private val wsState = UiState(
        status = "connected",
        sessions = listOf(SessionInfo("session:v", "velo", tabs("window:v1"))),
        session = "session:v",
        window = "window:v1",
    )
    private val offState = UiState(status = "reconnecting", sessions = listOf(SessionInfo("session:x", "x", tabs("window:x1"))))

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.remotes() = getValue("remotes").jsonArray.map { it.jsonObject }
    private fun JsonObject.sessions() = getValue("sessions").jsonArray.map { it.jsonObject }
    private fun JsonObject.tabs() = (getValue("tabs") as? JsonArray)?.map { it.jsonPrimitive.content }

    @Test
    fun globalInputListsTheRowsInTheirOrderWithEverySessionAndTab() {
        val states = mapOf(mac to macState, ws to wsState, off to offState)
        val input = parse(globalInput(listOf(ws, off, mac), { states[it] }, activeId = "r-mac", newTabs = true))

        val remotes = input.remotes()
        assertEquals(listOf("r-ws", "r-off", "r-mac"), remotes.map { it.str("remote") })
        val m = remotes[2].sessions()
        assertEquals(listOf("session:b", "session:u", "session:e"), m.map { it.str("session") })
        // The server's tab order (sessionTabOrder), not the active tab first.
        assertEquals(listOf("window:b2", "window:b1"), m[0].tabs())
        // Unknown tabs go as null, no tabs as an empty list: the core tells the two apart.
        assertEquals(JsonNull, m[1].getValue("tabs"))
        assertEquals(emptyList<String>(), m[2].tabs())
        assertEquals(true, input.getValue("newTabs").jsonPrimitive.boolean)
    }

    @Test
    fun globalInputMarksARemoteWithoutAConnectedStateDisconnected() {
        val nothing = Remote("r-none", "None", "https://none")
        val states = mapOf(mac to macState, off to offState)
        val input = parse(globalInput(listOf(mac, off, nothing), { states[it] }, activeId = null, newTabs = false))
        val connected = input.remotes().associate { it.str("remote") to it.getValue("connected").jsonPrimitive.boolean }
        assertEquals(mapOf("r-mac" to true, "r-off" to false, "r-none" to false), connected)
        // A remote with no state lists no session; one reconnecting is not connected and still says what it knows.
        assertEquals(emptyList<JsonObject>(), input.remotes()[2].sessions())
        assertEquals(listOf("session:x"), input.remotes()[1].sessions().map { it.str("session") })
        assertEquals(false, input.getValue("newTabs").jsonPrimitive.boolean)
    }

    @Test
    fun globalInputShownIsTheActiveRemotesShownTab() {
        val states = mapOf(mac to macState, ws to wsState)
        val shown = parse(globalInput(listOf(mac, ws), { states[it] }, activeId = "r-ws", newTabs = false)).getValue("shown").jsonObject
        assertEquals(listOf("r-ws", "session:v", "window:v1"), listOf(shown.str("remote"), shown.str("session"), shown.str("tab")))

        // Before the state names a tab, shownTabId falls back to the session's active tab.
        val early = macState.copy(window = null)
        val fallback = parse(globalInput(listOf(mac), { early }, activeId = "r-mac", newTabs = false)).getValue("shown").jsonObject
        assertEquals("window:b1", fallback.str("tab"))
    }

    @Test
    fun globalInputSendsAShownSessionWithoutATab() {
        // The active remote shows an empty session: it goes with no tab, and the core gives its New Tab card (D5).
        val empty = macState.copy(session = "session:e", window = null)
        val shown = parse(globalInput(listOf(mac), { empty }, activeId = "r-mac", newTabs = true)).getValue("shown").jsonObject
        assertEquals(listOf("r-mac", "session:e"), listOf(shown.str("remote"), shown.str("session")))
        assertEquals(JsonNull, shown.getValue("tab"))
    }

    @Test
    fun theActiveRemoteStaysConnectedWhileItReconnects() {
        val states = mapOf(mac to macState.copy(status = "reconnecting"), off to offState)
        val input = parse(globalInput(listOf(mac, off), { states[it] }, activeId = "r-mac", newTabs = false))
        val connected = input.remotes().associate { it.str("remote") to it.getValue("connected").jsonPrimitive.boolean }
        // The active one keeps its slots (D5); another reconnecting remote leaves the order.
        assertEquals(mapOf("r-mac" to true, "r-off" to false), connected)
        assertEquals(listOf("window:b2", "window:b1"), input.remotes()[0].sessions()[0].tabs())
    }

    @Test
    fun globalInputHasNoShownTabWithoutOne() {
        val states = mapOf(mac to macState)
        for (input in listOf(
            globalInput(listOf(mac), { states[it] }, activeId = null, newTabs = false),
            // The active remote has no state.
            globalInput(listOf(mac), { null }, activeId = "r-mac", newTabs = false),
            // The active remote shows no session.
            globalInput(listOf(mac), { macState.copy(session = null) }, activeId = "r-mac", newTabs = false),
            // The active remote is not a row.
            globalInput(listOf(mac), { states[it] }, activeId = "r-gone", newTabs = false),
        )) assertEquals(JsonNull, parse(input).getValue("shown"))
    }

    @Test
    fun topLevelWindowsDoNotChangeTheOrder() {
        // Tabs come from sessionTabOrder, not the shown session's top-level windows. Folds and the filter are not
        // arguments at all: the sidebar keeps them, the order reads only the remote's state.
        val withWindows = macState.copy(windows = listOf(WindowInfo("window:b1")))
        assertEquals(
            globalInput(listOf(mac), { macState }, "r-mac", true),
            globalInput(listOf(mac), { withWindows }, "r-mac", true),
        )
    }

    @Test
    fun workspaceNeighborsUseTheDisplayedOrderAndScopeRepeatedIdsToTheirRemote() {
        val left = GlobalSlot("left", "session", "tab", 0)
        val first = GlobalSlot("current", "session", "first", 1)
        val last = GlobalSlot("current", "session", "tab", 1)
        val right = GlobalSlot("right", "session", "tab", 2)
        val order = GlobalOrder(listOf(left, first, last, right), 1)
        // A local reorder is already displayed while the server still reports its previous order.
        val displayed = listOf("tab", "first")
        assertEquals(PageNeighbors(last, left, first), pageNeighbors(order, "current", "session", displayed, "tab"))
        assertEquals(PageNeighbors(first, last, right), pageNeighbors(order, "current", "session", displayed, "first"))
        assertEquals(null, pageNeighbors(order, "current", "session", displayed, "gone"))
    }

    @Test
    fun theCoresAnswerReadsBack() {
        val order = readGlobalOrder(
            """{"slots":[{"remote":"r-mac","session":"session:b","tab":"window:b2","group":0},""" +
                """{"remote":"r-mac","session":"session:b","tab":null,"group":0},""" +
                """{"remote":"r-ws","session":"session:v","tab":"window:v1","group":1}],"shown":2}""",
        )
        assertEquals(
            GlobalOrder(
                listOf(
                    GlobalSlot("r-mac", "session:b", "window:b2", 0),
                    GlobalSlot("r-mac", "session:b", null, 0),
                    GlobalSlot("r-ws", "session:v", "window:v1", 1),
                ),
                2,
            ),
            order,
        )
        assertEquals(GlobalOrder.Empty, readGlobalOrder(null))
        assertEquals(GlobalOrder.Empty, readGlobalOrder("not json"))
    }

    @Test
    fun theFakeRulesKeepTheInputAndAnswerAsAsked() {
        val rules: GlobalTabRules = FakeGlobalTabRules(order = GlobalOrder(listOf(GlobalSlot("r", "s", "t", 0)), 0))
        val input = globalInput(listOf(mac), { macState }, "r-mac", false)
        assertEquals(0, rules.order(input).shown)
        assertEquals(listOf(input), (rules as FakeGlobalTabRules).inputs)
        assertEquals(PassFeel.Tick, rules.feel(2, 2))
        assertEquals(PassFeel.Boundary, rules.feel(2, 3))
    }

    @Test
    fun feelCodesAreTheCores() {
        assertEquals(PassFeel.Tick, PassFeel.ofCode(0))
        assertEquals(PassFeel.Boundary, PassFeel.ofCode(1))
        assertEquals(PassFeel.Tick, PassFeel.ofCode(7))
    }

    @Test
    fun passFeedbackOnApi34() {
        assertEquals(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, passFeedback(PassFeel.Tick, 34))
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, passFeedback(PassFeel.Boundary, 34))
        assertEquals(wheelTickFeedback(34), passFeedback(PassFeel.Tick, 34))
    }

    @Test
    fun passFeedbackOnApi33() {
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, passFeedback(PassFeel.Tick, 33))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, passFeedback(PassFeel.Boundary, 33))
        assertEquals(wheelTickFeedback(33), passFeedback(PassFeel.Tick, 33))
    }
}
