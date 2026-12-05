package io.github.yhzion.velo.fidelity

import java.io.File

/**
 * The answers of the core's SSH question poll rules that a JVM test may stand in for, as the values cross JNI: the
 * rows of `stand_in` in `native/src/rex/SshQuestionPoll.zig`, read from that file (#585). `zig build test` checks each
 * row against the rule, so an answer here is the rule's; an input no row has gets no answer ([answer] fails).
 */
object SshRulesTable {
    data class PollKey(val remotes: List<Int>, val since: List<Long>, val asking: Boolean)

    /** questionPollMs, at any `now`. */
    val polls: Map<PollKey, Long> by lazy {
        rows("polls", Regex("""\.remotes = &\.\{([^}]*)\}, \.since = &\.\{([^}]*)\}, \.asking = (true|false), \.ms = (\d+) \}""")).associate { m ->
            PollKey(numbers(m.groupValues[1]).map(String::toInt), numbers(m.groupValues[2]).map(String::toLong), m.groupValues[3].toBooleanStrict()) to
                m.groupValues[4].toLong()
        }
    }

    /** firstDialWaits(sshLogin, nodeStarting, sshReady), for every input. */
    val firstDialWaits: Map<List<Boolean>, Boolean> by lazy { boolRows("first_dial_waits", 4) }

    /** dialsWhenSshReady(sshLogin, nodeStarting), for every input. */
    val dialsWhenSshReady: Map<List<Boolean>, Boolean> by lazy { boolRows("dials_when_ssh_ready", 3) }

    /** reconnectingSince(previous, status) at any `now`; below 0 for none. */
    val reconnectingSince: Map<Pair<Long, Int>, Long> by lazy {
        rows("reconnecting_since", Regex("""\{ (-?\d+), (\d+), (-?\d+) \}""")).associate { m ->
            (m.groupValues[1].toLong() to m.groupValues[2].toInt()) to m.groupValues[3].toLong()
        }
    }

    /** The row of [table] for [input], or a failure: the stand-in cannot answer for the core what no row checks. */
    fun <K, V> answer(table: Map<K, V>, rule: String, input: Any): V =
        @Suppress("UNCHECKED_CAST") (table[input as K] ?: throw AssertionError("no row of stand_in in SshQuestionPoll.zig answers $rule$input"))

    fun source(): String = listOf("../native/src/rex/SshQuestionPoll.zig", "native/src/rex/SshQuestionPoll.zig")
        .map(::File).first { it.isFile }.readText()

    /** The lines of `stand_in.[table]` that match [row], one row to each. */
    private fun rows(table: String, row: Regex): List<MatchResult> {
        val body = source().substringAfter("const stand_in = struct {").substringAfter("const $table = [_]").substringAfter("{\n")
            .substringBefore("\n    };")
        return body.lines().filter { it.trimStart().startsWith(".{") }.map { line ->
            row.find(line) ?: throw AssertionError("stand_in.$table: a row this reader cannot read: $line")
        }
    }

    private fun boolRows(table: String, width: Int): Map<List<Boolean>, Boolean> =
        rows(table, Regex("""\{ ([a-z, ]+) \}""")).associate { m ->
            val values = m.groupValues[1].split(", ").map(String::toBooleanStrict)
            check(values.size == width) { "stand_in.$table: $width values a row" }
            values.dropLast(1) to values.last()
        }

    private fun numbers(list: String) = list.split(',').map(String::trim).filter(String::isNotEmpty)
}
