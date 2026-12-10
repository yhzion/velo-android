package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `undoCloseAvailable`, the state's word on whether Undo Close can be asked for now (#631). It travels with the other scalars. */
class UndoCloseStateTest {
    /** What the fixtures here give the scalars; every other one takes the default of its type. */
    private val given = mapOf("status" to "connected", "server" to "rex", "account" to "me", "session" to "s", "window" to "w", "focused" to "b")
    private val scalars = ScalarFixtures.scalars(given)
    private val full = ScalarFixtures.state(given + mapOf(
        "sessions" to Json.parseToJsonElement("""[{"id":"s"}]"""),
        "windows" to Json.parseToJsonElement("""[{"id":"w"}]"""),
    ))
    private val offered = ScalarFixtures.scalars(given + mapOf("undoCloseAvailable" to true, "undoCloseId" to 41L))

    @Test fun aCloseOffersTheUndoUntilTheScalarsSayOtherwise() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(false, checkNotNull(stream.accept(1, true, full)).state.undoCloseAvailable)
        assertEquals(true, checkNotNull(stream.accept(2, false, offered)).state.undoCloseAvailable)
        // A patch of another group keeps what the scalars said, and so does the steady copy.
        assertEquals(41L, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.undoCloseId)
        assertEquals(41L, checkNotNull(stream.accept(4, false, """{"blocks":{}}""")).steady.undoCloseId)
        assertEquals(0L, checkNotNull(stream.accept(5, false, scalars)).state.undoCloseId)
    }

    /** The scalars travel together: a group that leaves the key out cannot say whether an undo is offered, so none of it is kept. */
    @Test fun scalarsWithoutTheKeyAreNotACompleteGroup() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        checkNotNull(stream.accept(1, true, full))
        assertEquals(true, checkNotNull(stream.accept(2, false, offered)).state.undoCloseAvailable)
        // Refused as incomplete, with the patch after it; one full state is asked for.
        val older = ScalarFixtures.scalars(given, without = "undoCloseAvailable")
        assertNull(stream.accept(3, false, older))
        assertNull(stream.accept(4, false, """{"blocks":{}}"""))
        assertEquals(1, requests)
        assertEquals(false, checkNotNull(stream.accept(3, true, full)).state.undoCloseAvailable)
    }
}
