package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** [steady]: the state a screen that draws no title reads, so that a new title does not compose it again. */
class SteadyStateTest {
    private fun state(title: String, activity: String = "working", status: String = "", summary: String = "") = UiState(
        status = "connected",
        session = "s",
        window = "w",
        sessions = listOf(SessionInfo("s", "work", listOf(TabInfo("w", label = "build", block = "b", title = title,
            activity = activity, statusTitle = status, statusSummary = summary)))),
        windows = listOf(WindowInfo("w", layout = LayoutNode(block = "b"))),
        blocks = mapOf("b" to BlockInfo(title = title, program = "claude", activity = activity, statusTitle = status,
            statusSummary = summary)),
    )

    @Test fun aNewTitleOrReportTextLeavesItAsItWas() {
        val before = state("⠂ Building").steady()
        assertEquals(before, state("⠐ Building").steady())
        assertEquals(before, state("⠂ Building", status = "Tests", summary = "3 of 9").steady())
    }

    @Test fun whatTheWorkspaceDrawsStays() {
        val steady = state("⠂ Building").steady()
        assertEquals("", steady.blocks.getValue("b").title)
        assertEquals("", steady.sessions.single().tabs!!.single().title)
        assertEquals("claude", steady.blocks.getValue("b").program)
        assertEquals("build", steady.sessions.single().tabs!!.single().label)
        assertEquals(state("x").windows, steady.windows)
        assertEquals("w", steady.window)
    }

    @Test fun anActivityChangesIt() {
        assertNotEquals(state("x", activity = "working").steady(), state("x", activity = "idle").steady())
    }

    private val scalars = """"status":"connected","server":"rex","url":"wss://rex","account":"me","hosts":[],"hostsHash":"","canTransferWindow":false,"canNewFloating":false,"canClearTerminal":false,"canResetTerminal":false,"undoCloseAvailable":false,"undoCloseId":0,"settledCloseId":0,"confirmedCloseId":0,"balanceNoticeId":0,"serverVersion":null,"controlApiRevision":null,"serverCommit":null,"serverApiRevision":null,"serverPlatform":null,"serverHostId":null,"session":"s","window":"w","focused":"b","forwards":[]"""
    private fun delivery(title: String) = """{$scalars,"sessions":[{"id":"s","tabs":[{"id":"w","title":"$title"}]}],"windows":[{"id":"w"}],"blocks":{"b":{"title":"$title"}}}"""

    @Test fun aDeliveryCarriesTheSteadyCopyOfItsState() {
        val stream = StateAccumulator { error("unexpected resync") }
        val full = checkNotNull(stream.accept(1, true, delivery("⠂ Building")))
        assertEquals(full.state.steady(), full.steady)
        assertEquals("", full.steady.blocks.getValue("b").title)
        assertEquals("", full.steady.sessions.single().tabs!!.single().title)
        assertEquals("⠂ Building", full.state.blocks.getValue("b").title)

        val patched = checkNotNull(stream.accept(2, false, """{"blocks":{"b":{"title":"⠐ Building"}},"sessions":[{"id":"s","tabs":[{"id":"w","title":"⠐ Building"}]}]}"""))
        assertEquals("⠐ Building", patched.state.blocks.getValue("b").title)
        // The copy is made from the state the patch decoded into, not kept from the full.
        assertEquals(patched.state.steady(), patched.steady)
        assertEquals(full.steady, patched.steady)
    }

    @Test fun aSessionWhoseTabsAreUnknownStaysUnknown() {
        val unknown = UiState(sessions = listOf(SessionInfo("s", "work", tabs = null)))
        assertEquals(unknown, unknown.steady())
    }
}
