package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `balanceNoticeId`, how many balances the core told of (#859). It travels with the other scalars. */
class BalanceNoticeStateTest {
    /** What the fixtures here give the scalars; every other one takes the default of its type. */
    private val given = mapOf("status" to "connected", "server" to "rex", "account" to "me", "session" to "s", "window" to "w", "focused" to "b")
    private val full = ScalarFixtures.state(given + mapOf(
        "sessions" to Json.parseToJsonElement("""[{"id":"s"}]"""),
        "windows" to Json.parseToJsonElement("""[{"id":"w"}]"""),
    ))
    private val told = ScalarFixtures.scalars(given + ("balanceNoticeId" to 1L))

    @Test fun aBalanceToldOfIsReadWithTheScalarsAndKeptByAPatchOfAnotherGroup() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(0L, checkNotNull(stream.accept(1, true, full)).state.balanceNoticeId)
        assertEquals(1L, checkNotNull(stream.accept(2, false, told)).state.balanceNoticeId)
        // A patch of another group keeps what the scalars said, and so does the steady copy.
        assertEquals(1L, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.balanceNoticeId)
        assertEquals(1L, checkNotNull(stream.accept(4, false, """{"blocks":{}}""")).steady.balanceNoticeId)
        val again = ScalarFixtures.scalars(given + ("balanceNoticeId" to 2L))
        assertEquals(2L, checkNotNull(stream.accept(5, false, again)).state.balanceNoticeId)
    }

    /** The scalars travel together: a group that leaves the key out cannot say how many were told of, so none of it is kept. */
    @Test fun scalarsWithoutTheKeyAreNotACompleteGroup() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        checkNotNull(stream.accept(1, true, full))
        assertEquals(1L, checkNotNull(stream.accept(2, false, told)).state.balanceNoticeId)
        // Refused as incomplete, with the patch after it; one full state is asked for.
        val older = ScalarFixtures.scalars(given, without = "balanceNoticeId")
        assertNull(stream.accept(3, false, older))
        assertNull(stream.accept(4, false, """{"blocks":{}}"""))
        assertEquals(1, requests)
        assertEquals(0L, checkNotNull(stream.accept(3, true, full)).state.balanceNoticeId)
    }
}
