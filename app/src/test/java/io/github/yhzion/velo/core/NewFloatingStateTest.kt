package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** `canNewFloating`, the state's word on whether the server offers New Floating Pane (#664). It travels with the other scalars. */
class NewFloatingStateTest {
    private val scalars = """"status":"connected","server":"rex","account":"me","canTransferWindow":false,"canNewFloating":false,"canClearTerminal":false,"canResetTerminal":false,"undoCloseAvailable":false,"undoCloseId":0,"settledCloseId":0,"confirmedCloseId":0,"balanceNoticeId":0,"serverVersion":null,"controlApiRevision":null,"serverCommit":null,"serverApiRevision":null,"serverPlatform":null,"serverHostId":null,"session":"s","window":"w","focused":"b","forwards":[]"""
    private val offered = scalars.replace("\"canNewFloating\":false", "\"canNewFloating\":true")
    private fun full(scalars: String) = """{$scalars,"sessions":[{"id":"s"}],"windows":[{"id":"w"}],"blocks":{}}"""

    @Test fun aFullStateSaysWhetherTheServerOffersIt() {
        val on = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, full(offered)))
        assertEquals(true, on.state.canNewFloating)
        assertEquals(true, on.steady.canNewFloating)
        assertEquals(false, checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, full(scalars))).state.canNewFloating)
    }

    @Test fun aScalarPatchTurnsItOnAndOff() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(false, checkNotNull(stream.accept(1, true, full(scalars))).state.canNewFloating)
        val on = checkNotNull(stream.accept(2, false, "{$offered}"))
        assertEquals(true, on.state.canNewFloating)
        assertEquals(true, on.steady.canNewFloating)
        // A patch of another group keeps what the scalars said.
        assertEquals(true, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).steady.canNewFloating)
        assertEquals(false, checkNotNull(stream.accept(4, false, "{$scalars}")).steady.canNewFloating)
    }
}
