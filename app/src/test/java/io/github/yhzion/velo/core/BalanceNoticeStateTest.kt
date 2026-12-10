package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `balanceNoticeId`, how many balances the core told of (#859). It travels with the other scalars. */
class BalanceNoticeStateTest {
    private val scalars = """"status":"connected","server":"rex","account":"me","canTransferWindow":false,"canNewFloating":false,"canClearTerminal":false,"canResetTerminal":false,"undoCloseAvailable":false,"undoCloseId":0,"settledCloseId":0,"confirmedCloseId":0,"balanceNoticeId":0,"serverVersion":null,"controlApiRevision":null,"serverCommit":null,"serverApiRevision":null,"serverPlatform":null,"serverHostId":null,"session":"s","window":"w","focused":"b","forwards":[]"""
    private val full = """{$scalars,"sessions":[{"id":"s"}],"windows":[{"id":"w"}],"blocks":{}}"""
    private val told = scalars.replace("\"balanceNoticeId\":0", "\"balanceNoticeId\":1")

    @Test fun aBalanceToldOfIsReadWithTheScalarsAndKeptByAPatchOfAnotherGroup() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(0L, checkNotNull(stream.accept(1, true, full)).state.balanceNoticeId)
        assertEquals(1L, checkNotNull(stream.accept(2, false, "{$told}")).state.balanceNoticeId)
        // A patch of another group keeps what the scalars said, and so does the steady copy.
        assertEquals(1L, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.balanceNoticeId)
        assertEquals(1L, checkNotNull(stream.accept(4, false, """{"blocks":{}}""")).steady.balanceNoticeId)
        val again = told.replace("\"balanceNoticeId\":1", "\"balanceNoticeId\":2")
        assertEquals(2L, checkNotNull(stream.accept(5, false, "{$again}")).state.balanceNoticeId)
    }

    /** The scalars travel together: a group that leaves the key out cannot say how many were told of, so none of it is kept. */
    @Test fun scalarsWithoutTheKeyAreNotACompleteGroup() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        checkNotNull(stream.accept(1, true, full))
        assertEquals(1L, checkNotNull(stream.accept(2, false, "{$told}")).state.balanceNoticeId)
        // Refused as incomplete, with the patch after it; one full state is asked for.
        val older = scalars.replace("\"balanceNoticeId\":0,", "")
        assertNull(stream.accept(3, false, "{$older}"))
        assertNull(stream.accept(4, false, """{"blocks":{}}"""))
        assertEquals(1, requests)
        assertEquals(0L, checkNotNull(stream.accept(3, true, full)).state.balanceNoticeId)
    }
}
