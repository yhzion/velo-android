package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** `canNewFloating`, the state's word on whether the server offers New Floating Pane (#664). It travels with the other scalars. */
class NewFloatingStateTest {
    /** What the fixtures here give the scalars; every other one takes the default of its type. */
    private val given = mapOf("status" to "connected", "server" to "rex", "account" to "me", "session" to "s", "window" to "w", "focused" to "b")
    private val offered = given + ("canNewFloating" to true)
    private fun full(values: Map<String, Any?>) = ScalarFixtures.state(values + mapOf(
        "sessions" to Json.parseToJsonElement("""[{"id":"s"}]"""),
        "windows" to Json.parseToJsonElement("""[{"id":"w"}]"""),
    ))

    @Test fun aFullStateSaysWhetherTheServerOffersIt() {
        val on = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, full(offered)))
        assertEquals(true, on.state.canNewFloating)
        assertEquals(true, on.steady.canNewFloating)
        assertEquals(false, checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, full(given))).state.canNewFloating)
    }

    @Test fun aScalarPatchTurnsItOnAndOff() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(false, checkNotNull(stream.accept(1, true, full(given))).state.canNewFloating)
        val on = checkNotNull(stream.accept(2, false, ScalarFixtures.scalars(offered)))
        assertEquals(true, on.state.canNewFloating)
        assertEquals(true, on.steady.canNewFloating)
        // A patch of another group keeps what the scalars said.
        assertEquals(true, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).steady.canNewFloating)
        assertEquals(false, checkNotNull(stream.accept(4, false, ScalarFixtures.scalars(given))).steady.canNewFloating)
    }
}
