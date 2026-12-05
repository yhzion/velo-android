package io.github.yhzion.velo.fidelity

/**
 * What [ShadowVeloCore] answers for the core's SSH question poll rules (`native/src/rex/SshQuestionPoll.zig`, #580), as
 * the values cross JNI (`io.github.yhzion.velo.SshPollWire`). A JVM test cannot load the core, and the rules are
 * tested there (`zig build test`); a stand-in answers only what its test needs, and says so.
 */
interface SshRulesStandIn {
    /** How long until the next read of the SSH pool's questions, in ms; 0 for no read. */
    fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long = 0L
    fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean = false
    fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean = false
    /** Below 0 for none. */
    fun reconnectingSince(previous: Long, status: Int, now: Long): Long = -1L

    /**
     * As the rules answer with no ssh login: a first dial waits for no pool (nor for the node, which a JVM test does not
     * start), the pool's start dials nothing, the questions are not read, and nothing is reconnecting.
     */
    object None : SshRulesStandIn
}
