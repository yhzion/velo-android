package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent

/**
 * The reply rules as a JVM test's stand-in, for a test that cannot load the core: each answer is a fixed value the
 * test sets, never a second copy of the rule (the rule's own cases are the core's tests, `native/src/rex/PaneReply.zig`).
 */
internal class FakeReplyRules : ReplyRules {
    /** The plan every [plan] answers, and what it was asked. */
    var planAnswer: ReplyPlan? = null
    val asked = mutableListOf<List<Any?>>()

    var buttonsAnswer: List<ReplyButton> = emptyList()
    var wearAnswer: List<ReplyButton> = emptyList()
    var keysAnswer: ReplyKeys? = null
    var checkAnswer: ReplyCheck = ReplyCheck.Unknown
    var cleanAnswer = "cleaned"

    override fun plan(kind: PaneAlertKind, reason: String?, agent: TabAgent?, choices: List<String>?, updatedAt: String?): ReplyPlan? {
        asked += listOf(kind, reason, agent, choices, updatedAt)
        return planAnswer
    }

    override fun buttons(plan: ReplyPlan?): List<ReplyButton> = buttonsAnswer
    override fun wear(plan: ReplyPlan?): List<ReplyButton> = wearAnswer
    override fun keys(plan: ReplyPlan, action: ReplyAction, text: String?): ReplyKeys? = keysAnswer
    override fun check(seen: SeenReport?, reason: String?, updatedAt: String?): ReplyCheck = checkAnswer
    override fun clean(text: String): String = cleanAnswer
}
