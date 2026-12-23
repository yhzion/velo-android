package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Whether a pane is a shell at its own prompt, and whether every pane a tab draws is one (`atPrompt`, #1333). The core
 * says it only where it is so: a program that runs, a pane nobody knows anything of and an older snapshot all say nothing.
 */
class AtPromptStateTest {
    private val given = mapOf("status" to "connected", "server" to "rex", "account" to "me", "session" to "s", "window" to "w", "focused" to "idle")

    private fun full(blocks: String, tab: String) = ScalarFixtures.state(given + mapOf(
        "sessions" to Json.parseToJsonElement("""[{"id":"s","tabs":[{"id":"w","program":"zsh"$tab},{"id":"silent","program":"zsh"}]}]"""),
        "windows" to Json.parseToJsonElement("""[{"id":"w"},{"id":"silent"}]"""),
        "blocks" to Json.parseToJsonElement(blocks),
    ))

    private fun UiState.tabs() = sessions.single().tabs!!.associate { it.id to it.atPrompt }
    private fun UiState.panes() = blocks.mapValues { it.value.atPrompt }

    @Test fun aPaneAndATabAreAtTheirPromptOnlyWhereTheCoreSaysSo() {
        val stream = StateAccumulator { error("unexpected resync") }
        val first = checkNotNull(stream.accept(1, true, full("""{"idle":{"program":"zsh","atPrompt":true},"script":{"program":"bash"}}""", ""","atPrompt":true""")))
        for (state in listOf(first.state, first.steady)) {
            assertEquals(mapOf("w" to true, "silent" to false), state.tabs())
            assertEquals(mapOf("idle" to true, "script" to false), state.panes())
        }
        // A command starts in the pane: the next state leaves the word out, and nothing of the old one stays.
        val next = checkNotNull(stream.accept(2, false, """{"sessions":[{"id":"s","tabs":[{"id":"w","program":"bash"}]}],"blocks":{"idle":{"program":"bash"}}}"""))
        assertEquals(mapOf("w" to false), next.state.tabs())
        assertEquals(mapOf("idle" to false), next.state.panes())
    }
}
