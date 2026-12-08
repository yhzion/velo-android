package io.github.yhzion.velo

import org.junit.Assert.*
import org.junit.Test
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.TabAgent

/**
 * The reply rules as the app reaches them (`native/src/rex/PaneReply.zig`, through [ReplyRules]): a fake answers each
 * call with a fixed value and records what it was asked, so this reads the plumbing and the words a notification builds
 * around an answer. The rule's own cases are the core's tests. `claudeChoices` stays Kotlin and keeps its cases here.
 */
class PaneReplyTest {
    private val at = "2026-11-21T09:00:00.000Z"
    private val rules = FakeReplyRules()

    @Test fun claudeChoicesReadTheListedChoicesOnly() {
        assertEquals(listOf("Red", "Green", "Blue"), claudeChoices("answer: Which color do you prefer? (Red · Green · Blue)"))
        assertEquals(listOf("빨강", "초록 (진한)", "파랑"), claudeChoices("answer: 무엇을 고를까요? (빨강 · 초록 (진한) · 파랑)"))
        assertEquals(listOf("Yes", "No"), claudeChoices("  answer: Ship (the release) now? (Yes · No)  "))
        // Shortened by Claude, no parentheses, one choice, an empty choice, another form, nothing.
        assertNull(claudeChoices("answer: Which color do you prefer? (Red · Green · Bl…"))
        assertNull(claudeChoices("answer: Which color do you prefer… (Red · Green · Blue)"))
        assertNull(claudeChoices("answer: Which color do you prefer?"))
        assertNull(claudeChoices("answer: Proceed? (Yes)"))
        assertNull(claudeChoices("answer: Proceed? (Yes ·  · No)"))
        assertNull(claudeChoices("answer:(Yes · No)"))
        assertNull(claudeChoices("approve Bash: touch /tmp/a.txt"))
        assertNull(claudeChoices("input needed"))
        assertNull(claudeChoices(null))
        assertNull(claudeChoices("answer: Many? (1 · 2 · 3 · 4 · 5 · 6 · 7 · 8 · 9)"))
    }

    @Test fun eachRuleIsTheRulesAnswer() {
        val question = ReplyPlan.Question(listOf("A", "B"))
        rules.planAnswer = question
        rules.buttonsAnswer = listOf(ReplyButton(ReplyAction.Answer, "Answer", false, choices = listOf("A", "B")))
        rules.wearAnswer = listOf(ReplyButton(ReplyAction.Answer, "A", false, choice = "A"))
        rules.keysAnswer = ReplyKeys(listOf("2"), "B")
        rules.checkAnswer = ReplyCheck.Same
        rules.cleanAnswer = "a b"

        assertEquals(question, replyPlan(rules, PaneAlertKind.Blocked, "question", TabAgent.Claude, listOf("A", "B"), at))
        assertEquals(listOf(listOf<Any?>(PaneAlertKind.Blocked, "question", TabAgent.Claude, listOf("A", "B"), at)), rules.asked)
        assertEquals(rules.buttonsAnswer, replyButtons(rules, question))
        assertEquals(rules.wearAnswer, wearButtons(rules, question))
        assertEquals(ReplyKeys(listOf("2"), "B"), replyKeys(rules, question, ReplyAction.Answer, "B"))
        assertEquals(ReplyCheck.Same, replyCheck(rules, SeenReport("blocked", at, "question"), "question", at))
        assertEquals("a b", cleanAnswer(rules, "a\nb"))
    }

    @Test fun aPromptWithoutAPlanIsNotAnswered() {
        val sub = PaneSubscription("token", "hostA", PaneAddress("s", "w", "b"), "Build")
        val permission = PaneAlert(sub, PaneAlertKind.Blocked, "permission", "Bash", "rm -rf build", "claude", updatedAt = at)

        assertNull(paneNoteText(rules, permission).text.takeIf { it.startsWith(REPORTED_LABEL) })
        assertFalse(asksScreen(rules, permission))
        rules.planAnswer = ReplyPlan.Permission(ReplyAgent.Claude)
        assertTrue(paneNoteText(rules, permission).text.startsWith(REPORTED_LABEL))
        assertTrue(asksScreen(rules, permission))
        // The screen lines are shown under the label for a prompt that can be answered.
        assertTrue(paneNoteText(rules, permission, "1. Yes").expanded.contains("$SCREEN_LABEL\n1. Yes"))
    }

    @Test fun paneWriteResultsMatchExactWireValuesAndFailClosed() {
        assertEquals(PaneWriteResult.Sent, PaneWriteResult.fromWire("sent"))
        assertEquals(PaneWriteResult.Changed, PaneWriteResult.fromWire("changed"))
        assertEquals(PaneWriteResult.NotSent, PaneWriteResult.fromWire("not_sent"))
        assertEquals(PaneWriteResult.Unconfirmed, PaneWriteResult.fromWire("unconfirmed"))
        for (unknown in listOf("?", "", "Sent", "sent ")) {
            assertEquals(PaneWriteResult.Unconfirmed, PaneWriteResult.fromWire(unknown))
        }
    }

    @Test fun eachPromptHasItsOwnIdentity() {
        val answer = ReplyPlan.Question(listOf("A", "B"))
        rules.planAnswer = answer
        val sub = PaneSubscription("token", "hostA", PaneAddress("s", "w", "b"), "Build")
        val alert = PaneAlert(sub, PaneAlertKind.Blocked, "question", message = "answer: Pick? (A · B)", agent = "claude", record = "claude", updatedAt = at)
        val target = ReplyTarget.of(alert, "Question needs an answer")
        assertEquals(listOf("A", "B"), target.choices)
        assertEquals(answer, target.plan(rules))
        assertEquals(PaneAlertKind.Blocked, rules.asked.single()[0])
        assertEquals(TabAgent.Claude, rules.asked.single()[2])
        assertEquals("token", target.tag)
        assertEquals(PaneAlertKind.Blocked.ordinal, target.id)
        assertNotEquals(target.prompt, ReplyTarget.of(alert.copy(updatedAt = "2026-11-21T09:00:05Z"), "").prompt)
        assertNotEquals(target.prompt, ReplyTarget.of(alert.copy(reason = "permission"), "").prompt)
        assertEquals(target.prompt, ReplyTarget.of(alert, "other title").prompt)
    }

    @Test fun aReplyForARemoteWithoutAConnectionSaysWhetherItIsDisconnectedOrGone() {
        val studio = Remote("remote:studio", "Studio", "https://studio.example.com")
        // Saved, but the user disconnected it (#630): nothing is written, and the words say how to go on.
        assertEquals("Not sent: the remote is disconnected. Open Velo to connect it.", replyWithoutConnection(listOf(studio.copy(disconnected = true)), studio.id))
        // Removed from the phone meanwhile: as before.
        assertEquals("Not sent: the remote is no longer saved on this phone.", replyWithoutConnection(listOf(studio), "remote:gone"))
        assertEquals("Not sent: the remote is no longer saved on this phone.", replyWithoutConnection(emptyList(), studio.id))
    }
}
