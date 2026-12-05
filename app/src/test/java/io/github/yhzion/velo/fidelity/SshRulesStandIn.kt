package io.github.yhzion.velo.fidelity

/**
 * What [ShadowVeloCore] answers for the core's SSH question poll rules (`native/src/rex/SshQuestionPoll.zig`, #580), as
 * the values cross JNI (`io.github.yhzion.velo.SshPollWire`). A JVM test cannot load the core, and the rules are
 * tested there (`zig build test`). Each answer is a row of [SshRulesTable], which `zig build test` checks against the
 * rule (#585); an input no row has fails the test that asked it, so a stand-in never answers what the rule does not.
 */
interface SshRulesStandIn {
    /** How long until the next read of the SSH pool's questions, in ms; 0 for no read. */
    fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long =
        SshRulesTable.answer(SshRulesTable.polls, "questionPollMs", SshRulesTable.PollKey(remotes.toList(), reconnectingSince.toList(), asking))

    fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean =
        SshRulesTable.answer(SshRulesTable.firstDialWaits, "firstDialWaits", listOf(sshLogin, nodeStarting, sshReady))

    fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean =
        SshRulesTable.answer(SshRulesTable.dialsWhenSshReady, "dialsWhenSshReady", listOf(sshLogin, nodeStarting))

    /** Below 0 for none. */
    fun reconnectingSince(previous: Long, status: Int, now: Long): Long =
        SshRulesTable.answer(SshRulesTable.reconnectingSince, "reconnectingSince", previous to status)

    /**
     * The rules as the table has them: the two dial rules for every input, and the poll and the reconnecting time for
     * the rows there (no SSH login, and one SSH login's cold start). A test with no SSH login asks only the dial rules.
     */
    object None : SshRulesStandIn
}
