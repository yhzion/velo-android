package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * The JSON that crosses [PaneOpenNative], character for character (#603). `wire_samples` in `native/src/rex/PaneOpen.zig`
 * holds inputs as this app encodes them, each with the answer the rule gives, and `zig build test` checks each one
 * against the rule; this test reads the same rows from that file, as [io.github.yhzion.velo.fidelity.SshRulesTable]
 * does (#585). So an input field Kotlin leaves out or spells otherwise, which the rule would read as its default with
 * no error, fails here, and so does an answer this app cannot read.
 */
class PaneOpenWireTest {
    private val target = PaneAddress("s\"1", "탭\"b2", "오른\"쪽")
    private val tab = PaneOpenWindow("탭\"b2", zoomed = null, minimized = emptyList(), blocks = listOf("왼쪽", "오른\"쪽"))

    /** The inputs of the rows in order, with the step each answer names. */
    private val samples = listOf(
        // Shown session, its tab not shown yet; nulls and empty lists cross as such.
        PaneOpenInput(target, connected = true, sessions = listOf("s\"1", "세션-2"), session = "s\"1", window = null,
            focused = null, windows = listOf(tab, PaneOpenWindow("other", zoomed = "x", minimized = listOf("y"), blocks = emptyList())))
            to OpenPaneStep.SelectWindow,
        PaneOpenInput(target, connected = true, sessions = listOf("s\"1"), session = "s\"1", window = "탭\"b2",
            focused = "왼쪽", windows = listOf(tab.copy(zoomed = "왼쪽"))) to OpenPaneStep.Unzoom,
        PaneOpenInput(target, connected = false, sessions = emptyList(), session = null, window = null, focused = null,
            windows = emptyList()) to OpenPaneStep.Wait,
    )

    @Test fun eachInputIsEncodedAsTheRuleReadsIt() {
        val rows = rows()
        assertEquals("a row for each sample", samples.size, rows.size)
        for ((i, sample) in samples.withIndex()) assertEquals("row $i", rows[i].first, paneOpenRequest(sample.first))
    }

    @Test fun eachAnswerTheRuleGivesIsRead() {
        for ((i, sample) in samples.withIndex()) assertEquals("row $i", sample.second, paneOpenStep(rows()[i].second))
        for (step in OpenPaneStep.entries) assertEquals(step, paneOpenStep("""{"step":"${step.wire}"}"""))
    }

    @Test fun anAnswerThatIsNoneOrNotOfItsShapeIsNoStep() {
        assertNull(paneOpenStep(null))
        assertNull(paneOpenStep("not json"))
        assertNull(paneOpenStep("""{"step":"later"}"""))
        assertNull(paneOpenStep("""{"next":"ready"}"""))
    }

    /** The rows of `wire_samples`: each input and answer, the lines of a Zig multiline string literal. */
    private fun rows(): List<Pair<String, String>> {
        val rule = listOf("../native/src/rex/PaneOpen.zig", "native/src/rex/PaneOpen.zig").map(::File).first { it.isFile }.readText()
        val table = rule.substringAfter("pub const wire_samples = [_]WireSample{\n").substringBefore("\n};")
        val literal = """\n\s*\\\\(.*)\n"""
        return Regex("""\.input =$literal\s*,\s*\.answer =$literal""").findAll(table).map { it.groupValues[1] to it.groupValues[2] }.toList()
    }
}
