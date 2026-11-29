package io.github.yhzion.velo.ui

/**
 * Sidebar remote row rules for a JVM test, which cannot load the core: the answers the test chose, never the rules
 * again (`native/src/sidebar/RemoteTap.zig` and its tests hold them). It keeps the facts each question was asked with.
 */
class FakeRemoteTapRules(
    /** What [remoteTap] gives for facts not in [taps]. */
    var tap: RemoteTap = RemoteTap.Select,
    /** What [remoteTap] gives for the facts listed. */
    var taps: Map<RemoteRowFacts, RemoteTap> = emptyMap(),
    /** What [emptyRow] gives for facts not in [empties]. */
    var empty: EmptyRow = EmptyRow.None,
    /** What [emptyRow] gives for the facts listed. */
    var empties: Map<EmptyRowFacts, EmptyRow> = emptyMap(),
) : RemoteTapRules {
    /** The facts of each [remoteTap] question, in order. */
    val tapsAsked = mutableListOf<RemoteRowFacts>()
    /** The facts of each [emptyRow] question, in order. */
    val emptiesAsked = mutableListOf<EmptyRowFacts>()

    override fun remoteTap(facts: RemoteRowFacts): RemoteTap {
        tapsAsked += facts
        return taps[facts] ?: tap
    }

    override fun emptyRow(facts: EmptyRowFacts): EmptyRow {
        emptiesAsked += facts
        return empties[facts] ?: empty
    }
}
