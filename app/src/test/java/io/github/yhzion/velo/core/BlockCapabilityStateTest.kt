package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a block of the shown view says of itself (#1220): whether it draws a terminal (`terminalUi`), whether it is a
 * terminal of Rex's own creator (`terminalApi`) and why its plugin cannot run (`unavailableReason`). A core or a
 * snapshot from before says none of it, and its blocks stay the shells they were.
 */
class BlockCapabilityStateTest {
    private val given = mapOf("status" to "connected", "server" to "rex", "account" to "me", "session" to "s", "window" to "w", "focused" to "shell")

    private fun full(blocks: String) = ScalarFixtures.state(given + mapOf(
        "sessions" to Json.parseToJsonElement("""[{"id":"s","tabs":[{"id":"w","terminalBlocks":["shell","files"]}]}]"""),
        "windows" to Json.parseToJsonElement("""[{"id":"w"}]"""),
        "blocks" to Json.parseToJsonElement(blocks),
    ))

    @Test fun aBlockThatSaysNothingIsAShellThatTakesInput() {
        val state = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, full("""{"shell":{"title":"zsh"}}"""))).state
        val shell = state.blocks.getValue("shell")
        assertTrue(shell.terminalUi)
        assertTrue(shell.terminalApi)
        assertNull(shell.unavailableReason)
        assertTrue(state.shellBlock("shell"))
        assertTrue(state.takesInput("shell"))
        // A block the shown view does not describe (one of another session) keeps what every pane had before.
        assertTrue(state.shellBlock("block:elsewhere"))
        assertTrue(state.takesInput("block:elsewhere"))
    }

    @Test fun aPluginTerminalTakesInputButIsNoShell() {
        val state = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true,
            full("""{"shell":{},"files":{"title":"Files","terminalUi":true,"terminalApi":false,"unavailableReason":null}}"""))).state
        assertFalse(state.shellBlock("files"))
        assertTrue(state.takesInput("files"))
        assertTrue(state.shellBlock("shell"))
    }

    @Test fun aBlockThatDrawsNoTerminalTakesNoInput() {
        val state = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true,
            full("""{"shell":{},"audio":{"terminalUi":false,"terminalApi":false}}"""))).state
        assertFalse(state.takesInput("audio"))
        assertFalse(state.shellBlock("audio"))
    }

    /** The machine a pane runs on (#1330): the server's own when nothing is said, else the server's record of another host. */
    @Test fun aPaneOfAnotherHostNamesItAndIsAShellThatTakesInputLikeAnyOther() {
        val delivery = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true,
            full("""{"shell":{},"there":{"rexHost":"host:1"}}""")))
        for (state in listOf(delivery.state, delivery.steady)) {
            assertNull(state.blocks.getValue("shell").rexHost)
            assertEquals("host:1", state.blocks.getValue("there").rexHost)
            assertTrue(state.shellBlock("there") && state.takesInput("there"))
        }
    }

    /** The reason travels in the blocks group: a patch of the scalars keeps it, and the server's next blocks take it away. */
    @Test fun anUnavailablePluginTakesInputAgainOnceTheServerStopsSayingWhy() {
        val stream = StateAccumulator { error("unexpected resync") }
        val down = checkNotNull(stream.accept(1, true,
            full("""{"shell":{},"files":{"terminalApi":false,"unavailableReason":"The Files plugin stopped."}}""")))
        assertFalse(down.state.takesInput("files"))
        assertEquals("The Files plugin stopped.", down.state.blocks.getValue("files").unavailableReason)
        // The pane and its menu read the state without its titles: it keeps what the block says of itself.
        assertFalse(down.steady.takesInput("files"))
        assertFalse(down.steady.shellBlock("files"))
        assertFalse(checkNotNull(stream.accept(2, false, ScalarFixtures.scalars(given))).state.takesInput("files"))
        val back = checkNotNull(stream.accept(3, false, """{"blocks":{"shell":{},"files":{"terminalApi":false}}}"""))
        assertTrue(back.state.takesInput("files"))
        assertTrue(back.steady.takesInput("files"))
        assertFalse(back.state.shellBlock("files"))
    }
}
