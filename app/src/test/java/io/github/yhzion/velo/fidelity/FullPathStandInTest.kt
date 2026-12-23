package io.github.yhzion.velo.fidelity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** [fullPathStandIn] answers as the core's rule does, for every row of `full_paths` that `zig build test` checks the rule with (#1335). */
class FullPathStandInTest {
    @Test fun itAnswersEachRowOfTheRulesOwnTest() {
        val source = listOf("../native/src/rex/test_model.zig", "native/src/rex/test_model.zig").map(::File).first { it.isFile }.readText()
        val lines = source.substringAfter("const full_paths = [_]").substringAfter("{\n").substringBefore("\n};").lines()
        val row = Regex("""^\s*\.\{ \.path = "(.*)", \.full = (true|false) },$""")
        val rows = lines.map { line ->
            val m = row.find(line) ?: throw AssertionError("a row this reader cannot read: $line")
            unescaped(m.groupValues[1]) to m.groupValues[2].toBooleanStrict()
        }
        // Both answers are among them, or the reader has lost its way.
        assertTrue("$rows", rows.count { it.second } >= 5 && rows.count { !it.second } >= 10)
        for ((path, full) in rows) assertEquals(path, full, fullPathStandIn(path))
    }

    /** A Zig string literal's text, for the escapes the rows use. */
    private fun unescaped(literal: String): String = Regex("""\\(x[0-9a-f]{2}|.)""").replace(literal) { m ->
        val escape = m.groupValues[1]
        Regex.escapeReplacement(when {
            escape.length == 3 -> escape.drop(1).toInt(16).toChar().toString()
            escape == "n" -> "\n"
            escape == "t" -> "\t"
            escape == "\\" || escape == "\"" -> escape
            else -> throw AssertionError("an escape this reader does not know: \\$escape")
        })
    }
}
