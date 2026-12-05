package io.github.yhzion.velo.fidelity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stand-ins for the core's SSH question poll rules answer from the rows `zig build test` checks against the rules
 * (`stand_in` in `native/src/rex/SshQuestionPoll.zig`, #585), and nothing else.
 */
class SshRulesTableTest {
    @Test fun theDefaultStandInWaitsForTheStartingNodeAsTheRuleDoes() {
        // The rule: a first dial waits while the node starts, whatever the remote; an SSH login's also for the pool.
        assertTrue(SshRulesStandIn.None.firstDialWaits(sshLogin = false, nodeStarting = true, sshReady = true))
        assertTrue(SshRulesStandIn.None.firstDialWaits(sshLogin = true, nodeStarting = false, sshReady = false))
        assertFalse(SshRulesStandIn.None.firstDialWaits(sshLogin = false, nodeStarting = false, sshReady = false))
        assertTrue(SshRulesStandIn.None.dialsWhenSshReady(sshLogin = true, nodeStarting = false))
        assertFalse(SshRulesStandIn.None.dialsWhenSshReady(sshLogin = true, nodeStarting = true))
    }

    @Test fun theDefaultStandInAnswersTheTwoDialRulesForEveryInput() {
        val bools = listOf(false, true)
        for (a in bools) for (b in bools) {
            SshRulesStandIn.None.dialsWhenSshReady(a, b)
            for (c in bools) SshRulesStandIn.None.firstDialWaits(a, b, c)
        }
    }

    @Test fun eachRowOfTheZigTableIsRead() {
        // Rows counted another way than the reader finds them (it reads the lines that start with ".{"): here, by the
        // "}," that ends each. A row it skipped, or two rows of one input, would leave a stand-in short of an answer.
        val source = SshRulesTable.source().substringAfter("const stand_in = struct {")
        fun rows(table: String) = Regex("""\},$""", RegexOption.MULTILINE)
            .findAll(source.substringAfter("const $table = [_]").substringBefore("\n    };")).count()
        assertEquals(rows("polls"), SshRulesTable.polls.size)
        assertEquals(rows("first_dial_waits"), SshRulesTable.firstDialWaits.size)
        assertEquals(rows("dials_when_ssh_ready"), SshRulesTable.dialsWhenSshReady.size)
        assertEquals(rows("reconnecting_since"), SshRulesTable.reconnectingSince.size)
        assertEquals(8, SshRulesTable.firstDialWaits.size)
        assertEquals(4, SshRulesTable.dialsWhenSshReady.size)
        assertEquals(0L, SshRulesTable.polls.getValue(SshRulesTable.PollKey(listOf(42), listOf(-1L), false)))
        assertEquals(300L, SshRulesTable.polls.getValue(SshRulesTable.PollKey(emptyList(), emptyList(), true)))
    }

    @Test fun aQuestionNoRowAnswersFails() {
        // Two SSH logins that dial: the rule reads every 300 ms, but no row says so, so the stand-in does not guess.
        assertThrows(AssertionError::class.java) {
            SshRulesStandIn.None.questionPollMs(intArrayOf(10, 10), longArrayOf(-1, -1), asking = false, now = 0)
        }
        // A login that just went reconnecting: the answer is `now`, which no row gives.
        assertThrows(AssertionError::class.java) { SshRulesStandIn.None.reconnectingSince(-1, 4, 5) }
    }
}
