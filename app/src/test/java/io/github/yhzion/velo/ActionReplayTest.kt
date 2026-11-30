package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Paired, chronological scoring for a single person's independently labelled opportunities.
 * No terminal strings, event log or research instrumentation are collected by the application. */
class ActionReplayTest {
    private class Totals {
        var intended = 0
        var covered = 0
        var baselineFirst = 0
        var personalFirst = 0
        var personalThree = 0
        var noAction = 0
        var unwanted = 0
        override fun toString() = "intended=$intended covered=$covered staticFirst=$baselineFirst " +
            "personalFirst=$personalFirst personalThree=$personalThree noAction=$noAction unwanted=$unwanted"
    }

    private fun replay(rows: Sequence<String>): Totals {
        val ranks = ActionRanks(FakePrefs())
        val totals = Totals()
        rows.filter { it.isNotBlank() && !it.startsWith('#') }.forEachIndexed { i, row ->
            val cols = row.split('\t')
            require(cols.size == 4) { "Expected four closed-vocabulary fields on row ${i + 1}" }
            val mode = cols[0]
            val agent = TabAgent.valueOf(cols[1])
            val stage = cols[2].takeUnless { it == "Abstain" }?.let(WorkStage::valueOf)
            val intent = cols[3].takeUnless { it == "Other" || it == "None" }?.let(AgentCommand::valueOf)
            when (mode) {
                "Learn" -> ranks.learn(agent, requireNotNull(stage), requireNotNull(intent))
                "Score" -> {
                    val options = stage?.let { ranks.rank(agent, it) }.orEmpty()
                    if (cols[3] == "None") {
                        totals.noAction++
                        if (options.isNotEmpty()) totals.unwanted++
                    } else {
                        totals.intended++
                        if (intent != null && intent in options) {
                            totals.covered++
                            if (stage?.prior?.firstOrNull() == intent) totals.baselineFirst++
                            if (options.first() == intent) totals.personalFirst++
                            if (intent in options.take(3)) totals.personalThree++
                        }
                    }
                }
                else -> error("Unknown row type on row ${i + 1}")
            }
        }
        return totals
    }

    @Test fun pairedReplay() {
        val input = System.getenv("VELO_NEXT_ACTION_REPLAY")
        if (input != null) {
            File(input).useLines { println("Next-action replay: " + replay(it)) }
        } else {
            val result = replay(sequenceOf("Learn\tClaude\tFailed\tFix", "Score\tClaude\tFailed\tFix",
                "Score\tClaude\tFixed\tRerun", "Score\tClaude\tAbstain\tOther", "Score\tClaude\tFailed\tNone"))
            assertEquals(3, result.intended)
            assertEquals(2, result.covered)
            assertEquals(1, result.baselineFirst)
            assertEquals(2, result.personalFirst)
            assertEquals(2, result.personalThree)
            assertEquals(1, result.unwanted)
        }
    }
}
