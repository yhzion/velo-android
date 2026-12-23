package io.github.yhzion.velo.fidelity

import java.io.File

/**
 * What [ShadowVeloCore] answers for the core's rule `hostLinks` (`native/src/rex/HostLinks.zig`, #1328): the rows of
 * `stand_in.messages` there, read from that file. `zig build test` checks each row against the rule, so an answer here
 * is the rule's; a message no row has gets no answer ([answer] fails).
 */
object HostLinksTable {
    val messages: Map<String, List<Int>> by lazy {
        val source = listOf("../native/src/rex/HostLinks.zig", "native/src/rex/HostLinks.zig").map(::File).first { it.isFile }.readText()
        val body = source.substringAfter("const stand_in = struct {").substringAfter("const messages = [_]").substringAfter("{\n")
            .substringBefore("\n    };")
        val row = Regex("""\.message = "([^"]*)", \.found = &\.\{ ?(.*?) ?\} \}""")
        body.lines().filter { it.trimStart().startsWith(".{") }.associate { line ->
            val m = row.find(line) ?: throw AssertionError("stand_in.messages: a row this reader cannot read: $line")
            m.groupValues[1].replace("\\n", "\n") to m.groupValues[2].split(", ").map(String::toInt)
        }
    }

    fun answer(message: String): IntArray =
        messages[message]?.toIntArray() ?: throw AssertionError("no row of stand_in in HostLinks.zig answers hostLinks($message)")
}
