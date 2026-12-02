package io.github.yhzion.velo

import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Test

class PaneScalesTest {
    private val sent = mutableListOf<Triple<String, Float, Boolean>>()
    private val scales = PaneScales(mutableMapOf()) { block, scale, live -> sent += Triple(block, scale, live) }

    private fun state(
        blocks: Set<String> = emptySet(),
        sessions: List<SessionInfo> = emptyList(),
        shown: String? = sessions.firstOrNull()?.id,
    ) = UiState(session = shown, sessions = sessions, blocks = blocks.associateWith { BlockInfo() })

    private fun session(id: String, listed: Set<String>, lead: String? = null) =
        SessionInfo(id, tabs = listOf(TabInfo(id = "w-$id", block = lead, terminalBlocks = listed.toList())))

    @Test
    fun `a pinch sends its steps live and settles once at its end`() {
        scales.set("b", 1.2f, live = true)
        scales.set("b", 1.5f, live = true)
        scales.settle("b")
        scales.settle("b")
        assertEquals(listOf(Triple("b", 1.2f, true), Triple("b", 1.5f, true), Triple("b", 1.5f, false)), sent)
        assertEquals(1.5f, scales.of("b"))
    }

    @Test
    fun `a text size command is settled at once and asks no settle after it`() {
        scales.set("b", 2f, live = false)
        scales.settle("b")
        assertEquals(listOf(Triple("b", 2f, false)), sent)
    }

    @Test
    fun `a settle with no pinch before it sends nothing`() {
        scales.settle("b")
        assertEquals(emptyList<Triple<String, Float, Boolean>>(), sent)
        assertEquals(1f, scales.of("b"))
    }

    @Test
    fun `a settled size ends the pinch of that pane only`() {
        scales.set("a", 1.5f, live = true)
        scales.set("b", 1.5f, live = true)
        scales.set("a", 2f, live = false)
        scales.settle("a")
        scales.settle("b")
        assertEquals(Triple("b", 1.5f, false), sent.last())
        assertEquals(4, sent.size)
    }

    @Test
    fun `gestures that are cut off settle every pinch once`() {
        scales.set("a", 1.5f, live = true)
        scales.set("b", 2f, live = true)
        scales.set("c", 3f, live = false)
        scales.settleAll()
        scales.settleAll()
        assertEquals(setOf(Triple("a", 1.5f, false), Triple("b", 2f, false)), sent.drop(3).toSet())
        assertEquals(5, sent.size)
    }

    @Test
    fun `a closed pane forgets its scale and its pinch`() {
        scales.set("a", 1.5f, live = true)
        scales.set("b", 2f, live = true)
        scales.retain(state(blocks = setOf("b"), sessions = listOf(session("s", setOf("b")))))
        scales.settle("a")
        assertEquals(1f, scales.of("a"))
        assertEquals(2, sent.size)
        scales.settle("b")
        assertEquals(Triple("b", 2f, false), sent.last())
    }

    @Test
    fun `a pane of another session keeps its scale while that session is not shown`() {
        scales.set("a", 1.5f)
        scales.set("b", 2f)
        // The state shows a's session; b's session is listed only through its tabs.
        scales.retain(state(blocks = setOf("a"), sessions = listOf(session("a", setOf("a")), session("b", setOf("b")))))
        assertEquals(1.5f, scales.of("a"))
        assertEquals(2f, scales.of("b"))
    }

    @Test
    fun `a destroyed session's and a closed block's scales are dropped`() {
        scales.set("gone", 2f)
        scales.set("c", 3f)
        // "gone" was the only block of a session the state no longer lists; c is still listed.
        scales.retain(state(blocks = setOf("c"), sessions = listOf(session("s", setOf("c")))))
        assertEquals(1f, scales.of("gone"))
        assertEquals(3f, scales.of("c"))
        scales.retain(state(sessions = listOf(session("s", emptySet()))))
        assertEquals(1f, scales.of("c"))
    }

    @Test
    fun `a parked row keeps every scale until its tabs are known again`() {
        scales.set("a", 2f)
        // Detached: no selected session, and the sessions carry no tabs.
        scales.retain(state(blocks = emptySet(), sessions = listOf(SessionInfo("s")), shown = null))
        assertEquals(2f, scales.of("a"))
        // A selected session whose tabs are still being read: still no evidence of a close.
        scales.retain(state(blocks = emptySet(), sessions = listOf(SessionInfo("s"))))
        assertEquals(2f, scales.of("a"))
        // The tabs are known and a is not among them: now it goes.
        scales.retain(state(sessions = listOf(session("s", emptySet()))))
        assertEquals(1f, scales.of("a"))
    }

    @Test
    fun `a tab's lead block is kept when its terminal list is unknown`() {
        scales.set("lead", 2f)
        scales.retain(state(sessions = listOf(session("s", emptySet(), lead = "lead"))))
        assertEquals(2f, scales.of("lead"))
    }
}
