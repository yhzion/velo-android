package io.github.yhzion.velo

import io.github.yhzion.velo.core.*
import io.github.yhzion.velo.ui.TabAgent
import org.junit.Assert.*
import org.junit.Test

class NextActionsTest {
    private val addr = PaneAddress("s", "tab", "p")
    private val prefs = FakePrefs()
    private val actions = NextActions(ActionRanks(prefs))
    private val r = ActionRecord("", "done", null, "2026-11-30T14:00:05Z", "claude", 77, "Tests: 2 failed.")
    private val failed = ActionScreen(3, 4, r, "private/sentinel\nTests: 2 failed.\n❯")
    private val fixed = failed.copy(record = r.copy(message = "Fixed the failing tests."), tail = "Tests: 2 failed.\nFixed the failing tests.\n❯")
    private fun open(screen: ActionScreen, remote: String = "hostA"): ActionPreview? {
        var result: ActionPreview? = null
        actions.open(remote, addr, { it(screen) }) { result = it }
        return result
    }
    private fun order(s: ActionScreen) = open(s)!!.options.map { it.command }
    private fun pick(s: ActionScreen, action: AgentCommand, result: PaneWriteResult = PaneWriteResult.Sent) {
        val p = open(s)!!
        actions.confirm(p, p.options.indexOfFirst { it.command == action }, addr, { option, ack ->
            assertEquals(action.input + "\r", option.input)
            ack(result); ack(result)
        }) {}
    }

    @Test fun checkingAvailabilityCannotReplaceOrConfirmTheUsersOpenMenu() {
        val selected = requireNotNull(open(failed))
        val peek = requireNotNull(actions.preview("hostA", addr, fixed))
        assertEquals(DialAvailability.Actions, PaneMenu.Terminal(peek).availability())
        assertEquals(DialAvailability.Empty, actions.preview("hostA", addr, fixed.copy(tail = "No matching stage."))
            ?.let(PaneMenu::Terminal).availability())
        actions.confirm(peek, 0, addr, { _, _ -> fail("A passive handle wrote to the terminal") }) {
            assertEquals(PaneWriteResult.Changed, it)
        }
        var writes = 0
        actions.confirm(selected, 0, addr, { _, ack -> writes++; ack(PaneWriteResult.Sent) }) {
            assertEquals(PaneWriteResult.Sent, it)
        }
        assertEquals(1, writes)
    }

    @Test fun chronologicalReplayComparesStaticAndPersonalRanksOnTheSameChoices() {
        val heldOut = listOf(failed to AgentCommand.Fix, fixed to AgentCommand.Rerun)
        repeat(3) { turn ->
            pick(failed.copy(record = failed.record.copy(updatedAt = "failure-$turn")), AgentCommand.Fix)
            pick(fixed.copy(record = fixed.record.copy(updatedAt = "fix-$turn")), AgentCommand.Rerun)
        }
        assertEquals(1, heldOut.count { (s, cmd) -> open(s)!!.stage!!.prior.first() == cmd })
        assertEquals(2, heldOut.count { (s, cmd) -> order(s).first() == cmd })
        assertEquals(3, prefs.all["Claude.Failed.Fix"])
        assertEquals(3, prefs.all["Claude.Fixed.Rerun"])
        assertEquals(AgentCommand.Explain, ActionRanks(FakePrefs()).rank(TabAgent.Claude, WorkStage.Failed).first())
        assertEquals(AgentCommand.Explain, ActionRanks(prefs).rank(TabAgent.Codex, WorkStage.Failed).first())
        prefs.flush(); prefs.crash()
        assertEquals(AgentCommand.Fix, ActionRanks(prefs).rank(TabAgent.Claude, WorkStage.Failed).first())
        assertTrue(prefs.all.all { (key, value) -> key.matches(Regex("[A-Za-z]+\\.[A-Za-z]+\\.[A-Za-z]+")) && value is Int })
        actions.resetLearning()
        assertTrue(prefs.all.isEmpty())
        assertEquals(AgentCommand.Explain, order(failed).first())
    }

    @Test fun abstainsOnQuotedStreamingDraftOrStaleContext() {
        for (s in listOf(failed.copy(tail = "> Tests: 2 failed.\n❯"), failed.copy(tail = "Tests: 2 failed.\n❯ printf"),
            failed.copy(tail = "Tests: 2 failed.\nAll tests passed.\n❯"), failed.copy(record = r.copy(state = "working")),
            failed.copy(record = r.copy(agent = "less")), failed.copy(epoch = 0))) assertNull(open(s))
        var late: ((ActionScreen?) -> Unit)? = null
        actions.open("host", addr, { late = it }) { fail("A stale read published") }
        actions.cancel()
        late!!(failed)
        val pending = open(failed)!!
        actions.confirm(pending, 0, addr.copy(block = "q"), { _, _ -> fail() }) { assertEquals(PaneWriteResult.Changed, it) }
        pick(failed, AgentCommand.Fix, PaneWriteResult.Unconfirmed)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun questionPreservesListedOptionsAndOriginalWireAndDoesNotTrain() {
        val record = r.copy(state = "blocked", kind = "question", message = "answer: Color? (파랑 · Green)")
        val q = failed.copy(record = record, tail = "Color?\n❯ 1. 파랑\n2. Green\n3. Type something.\n4. Chat about this\nEnter to select · ↑/↓ to navigate · Esc to cancel")
        val p = open(q)!!
        assertEquals(listOf("파랑", "Green"), p.options.map { it.title })
        assertNull(open(q.copy(tail = "> " + q.tail)))
        assertNull(open(q.copy(tail = q.tail + "\nold transcript")))
        val current = open(q)!!
        assertTrue(current.answerInTerminal)
        assertEquals("2", current.options[1].input)
        val second = q.copy(record = record.copy(updatedAt = "new-question"))
        val next = open(second)!!
        val writes = mutableListOf<String>()
        fun tryAnswer(handle: ActionPreview, expected: PaneWriteResult) {
            actions.confirm(handle, 1, addr, { option, ack -> writes += option.input; ack(PaneWriteResult.Sent) }) {
                assertEquals(expected, it)
            }
        }
        tryAnswer(current, PaneWriteResult.Changed)
        tryAnswer(next, PaneWriteResult.NotSent)
        tryAnswer(next, PaneWriteResult.Changed)
        tryAnswer(open(second)!!, PaneWriteResult.NotSent)
        assertTrue(writes.isEmpty())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun focusRequiresTheActiveWindowAndUnambiguousPane() {
        val split = LayoutNode(first = LayoutNode("p"), second = LayoutNode("q"))
        val state = UiState(status = "connected", session = "s", window = "tab", windows = listOf(WindowInfo("tab", layout = split)),
            blocks = mapOf("p" to BlockInfo(), "q" to BlockInfo()))
        assertNull(actionAddress(state))
        assertEquals(addr, actionAddress(state.copy(focused = "p")))
        assertNull(actionAddress(state.copy(focused = "wrong")))
        assertNull(actionAddress(state.copy(status = "reconnecting", focused = "p")))
        assertEquals(addr, actionAddress(state.copy(windows = listOf(WindowInfo("tab", layout = LayoutNode("p"))))))
    }

    @Test fun realClaudeLayoutRequiresTheLastReplyAndAnEmptyEditor() {
        val text = "❯ earlier message\n● Tests: 2 failed.\n✻ Crunched for 3s · done 10:20 PM\n────\n❯ \n────\n⏸ manual mode on · ? for shortcuts"
        val s = failed.copy(tail = text, record = r.copy(message = ""))
        assertEquals(AgentCommand.Explain, order(s).first())
        assertNull(open(s.copy(tail = text.replace("❯ ", "❯ unfinished"))))
        assertNull(open(s.copy(tail = text.replace("● Tests", "> ● Tests"))))
        assertNull(open(s.copy(tail = text.replace("✻ Crunched", "● Here's a newer result.\n✻ Crunched"))))
        pick(s, AgentCommand.Explain)
        assertNull(open(s))
        assertEquals(1, prefs.all["Claude.Failed.Explain"])
    }
}
