package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `canResetTerminal`, the state's word on whether the server's terminals can be reset, so the palette offers it (#647). It travels with the other scalars. */
class ResetTerminalStateTest {
    private val scalars = """"status":"connected","server":"rex","account":"me","canTransferWindow":false,"canNewFloating":false,"canClearTerminal":false,"canResetTerminal":false,"undoCloseAvailable":false,"undoCloseId":0,"settledCloseId":0,"confirmedCloseId":0,"balanceNoticeId":0,"serverVersion":null,"controlApiRevision":null,"serverCommit":null,"serverApiRevision":null,"serverPlatform":null,"serverHostId":null,"session":"s","window":"w","focused":"b","forwards":[]"""
    private val collections = """"sessions":[{"id":"s","tabs":[{"id":"w"}]}],"windows":[{"id":"w"}],"blocks":{"b":{"title":"old"}}"""
    private val full = "{$scalars,$collections}"
    private val offered = scalars.replace("\"canResetTerminal\":false", "\"canResetTerminal\":true")

    @Test fun clearTravelsIndependentlyOfReset() {
        val stream = StateAccumulator { error("unexpected resync") }
        checkNotNull(stream.accept(1, true, full))
        val clearOnly = scalars.replace("\"canClearTerminal\":false", "\"canClearTerminal\":true")
        val state = checkNotNull(stream.accept(2, false, "{$clearOnly}")).state
        assertEquals(true, state.canClearTerminal)
        assertEquals(false, state.canResetTerminal)
        assertEquals(true, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).steady.canClearTerminal)
        assertEquals(false, checkNotNull(stream.accept(4, false, "{$offered}")).state.canClearTerminal)
    }

    @Test fun theFlagTravelsWithTheScalarsAndStaysThroughPatchesOfOtherGroups() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(false, checkNotNull(stream.accept(1, true, full)).state.canResetTerminal)
        // The server's creator list says its terminals can be reset.
        assertEquals(true, checkNotNull(stream.accept(2, false, "{$offered}")).state.canResetTerminal)
        // A patch of another group keeps what the scalars said, and so does the steady copy.
        assertEquals(true, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.canResetTerminal)
        assertEquals(true, checkNotNull(stream.accept(4, false, """{"blocks":{}}""")).steady.canResetTerminal)
        // A server that answered it has no such method, or a link that ended.
        assertEquals(false, checkNotNull(stream.accept(5, false, "{$scalars}")).state.canResetTerminal)
    }

    /** The scalars travel together: a group that leaves the key out cannot say whether a reset can be asked for, so none of it is kept. */
    @Test fun scalarsWithoutTheKeyAreNotACompleteGroup() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        checkNotNull(stream.accept(1, true, full))
        assertEquals(true, checkNotNull(stream.accept(2, false, "{$offered}")).state.canResetTerminal)
        // Refused as incomplete, with the patch after it; one full state is asked for.
        val older = scalars.replace("\"canResetTerminal\":false,", "")
        assertNull(stream.accept(3, false, "{$older}"))
        assertNull(stream.accept(4, false, """{"blocks":{}}"""))
        assertEquals(1, requests)
        assertEquals(false, checkNotNull(stream.accept(3, true, full)).state.canResetTerminal)
    }
}
