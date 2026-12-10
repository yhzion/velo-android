package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `canResetTerminal`, the state's word on whether the server's terminals can be reset, so the palette offers it (#647). It travels with the other scalars. */
class ResetTerminalStateTest {
    /** What the fixtures here give the scalars; every other one takes the default of its type. */
    private val given = mapOf("status" to "connected", "server" to "rex", "account" to "me", "session" to "s", "window" to "w", "focused" to "b")
    private val scalars = ScalarFixtures.scalars(given)
    private val full = ScalarFixtures.state(given + mapOf(
        "sessions" to Json.parseToJsonElement("""[{"id":"s","tabs":[{"id":"w"}]}]"""),
        "windows" to Json.parseToJsonElement("""[{"id":"w"}]"""),
        "blocks" to Json.parseToJsonElement("""{"b":{"title":"old"}}"""),
    ))
    private val offered = ScalarFixtures.scalars(given + ("canResetTerminal" to true))

    @Test fun clearTravelsIndependentlyOfReset() {
        val stream = StateAccumulator { error("unexpected resync") }
        checkNotNull(stream.accept(1, true, full))
        val clearOnly = ScalarFixtures.scalars(given + ("canClearTerminal" to true))
        val state = checkNotNull(stream.accept(2, false, clearOnly)).state
        assertEquals(true, state.canClearTerminal)
        assertEquals(false, state.canResetTerminal)
        assertEquals(true, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).steady.canClearTerminal)
        assertEquals(false, checkNotNull(stream.accept(4, false, offered)).state.canClearTerminal)
    }

    @Test fun theFlagTravelsWithTheScalarsAndStaysThroughPatchesOfOtherGroups() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(false, checkNotNull(stream.accept(1, true, full)).state.canResetTerminal)
        // The server's creator list says its terminals can be reset.
        assertEquals(true, checkNotNull(stream.accept(2, false, offered)).state.canResetTerminal)
        // A patch of another group keeps what the scalars said, and so does the steady copy.
        assertEquals(true, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.canResetTerminal)
        assertEquals(true, checkNotNull(stream.accept(4, false, """{"blocks":{}}""")).steady.canResetTerminal)
        // A server that answered it has no such method, or a link that ended.
        assertEquals(false, checkNotNull(stream.accept(5, false, scalars)).state.canResetTerminal)
    }

    /** The scalars travel together: a group that leaves the key out cannot say whether a reset can be asked for, so none of it is kept. */
    @Test fun scalarsWithoutTheKeyAreNotACompleteGroup() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        checkNotNull(stream.accept(1, true, full))
        assertEquals(true, checkNotNull(stream.accept(2, false, offered)).state.canResetTerminal)
        // Refused as incomplete, with the patch after it; one full state is asked for.
        val older = ScalarFixtures.scalars(given, without = "canResetTerminal")
        assertNull(stream.accept(3, false, older))
        assertNull(stream.accept(4, false, """{"blocks":{}}"""))
        assertEquals(1, requests)
        assertEquals(false, checkNotNull(stream.accept(3, true, full)).state.canResetTerminal)
    }
}
