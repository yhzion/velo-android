package io.github.yhzion.velo.fidelity

import java.io.File

/**
 * What [ShadowVeloCore] answers for the core's QR rule `qrCodes` (`native/src/net/QrCode.zig`, #659): the rows of
 * `stand_in.frames` there, read from that file. `zig build test` checks each row against the rule, so an answer here
 * is the rule's; a frame no row has gets no answer ([answer] fails).
 */
object QrCodesTable {
    val frames: Map<List<String>, Int> by lazy {
        val source = listOf("../native/src/net/QrCode.zig", "native/src/net/QrCode.zig").map(::File).first { it.isFile }.readText()
        val body = source.substringAfter("const stand_in = struct {").substringAfter("const frames = [_]").substringAfter("{\n")
            .substringBefore("\n    };")
        val row = Regex("""\.codes = &\.\{ ?(.*?) ?\}, \.pick = (-?\d+) \}""")
        val code = Regex(""""((?:[^"\\]|\\[rn])*)"""")
        body.lines().filter { it.trimStart().startsWith(".{") }.associate { line ->
            val m = row.find(line) ?: throw AssertionError("stand_in.frames: a row this reader cannot read: $line")
            code.findAll(m.groupValues[1]).map { it.groupValues[1].replace("\\r", "\r").replace("\\n", "\n") }.toList() to m.groupValues[2].toInt()
        }
    }

    fun answer(codes: Array<String>): Int =
        frames[codes.toList()] ?: throw AssertionError("no row of stand_in in QrCode.zig answers qrCodes${codes.toList()}")
}
