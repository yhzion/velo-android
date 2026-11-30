package io.github.yhzion.velo

import org.junit.Assert.*
import org.junit.Test

class ShellHistoryActionsTest {
    private class Shell(val commands: List<String>) : ShellHistoryPort {
        var prompt = ShellPrompt(PaneAddress("s", "tab", "A"), 1, 1, true)
        val writes = mutableListOf<String>()
        var reads = 0
        var beforeWrite: () -> Unit = {}
        override fun current() = prompt
        override fun read(prompt: ShellPrompt, before: Long?, limit: Int): ShellHistoryPage {
            reads++
            val end = before?.toInt() ?: commands.size
            val start = (end - limit).coerceAtLeast(0)
            return ShellHistoryPage(commands.subList(start, end).asReversed(), start.takeIf { it > 0 }?.toLong())
        }
        override fun submitIfCurrent(expected: ShellPrompt, singleLineWithEnter: String): PaneWriteResult {
            beforeWrite()
            if (prompt != expected || !prompt.empty) return PaneWriteResult.Changed
            writes.add(singleLineWithEnter)
            return PaneWriteResult.Sent
        }
    }

    @Test fun pagedHistoryUsesExactStringsAndOneEnterAfterConfirmation() {
        val variants = listOf("printf a", "printf 'a'", "printf  a", "printf -- a", "printf a ", "printf a")
        val shell = Shell(List(10000) { "pwd" } + variants + listOf("bad\nline", "a\tb", "control\u001b"))
        val h = ShellHistoryActions.open(shell)!!
        val expected = variants.asReversed().distinct() + "pwd"
        assertEquals(expected, (0 until h.size).map(h::option))
        repeat(100) { h.option(0) }
        assertEquals(1, shell.reads)
        h.readOlder()
        assertEquals(expected.size, h.size)
        assertEquals(2, shell.reads)
        assertTrue(shell.writes.isEmpty())
        assertEquals(PaneWriteResult.Sent, h.confirm(1))
        assertEquals(PaneWriteResult.Changed, h.confirm(1))
        assertEquals(listOf("printf a \r"), shell.writes)
    }

    @Test fun draftPanePromptAndCancellationAllProtectTheWrite() {
        val s = Shell(listOf("pwd"))
        val opening = s.prompt
        for (changed in listOf(opening.copy(empty = false), opening.copy(epoch = 2), opening.copy(revision = 2),
            opening.copy(pane = opening.pane.copy(block = "B")))) {
            s.prompt = opening
            val h = ShellHistoryActions.open(s)!!
            s.beforeWrite = { s.prompt = changed }
            assertEquals(PaneWriteResult.Changed, h.confirm(0))
        }
        s.prompt = opening.copy(empty = false)
        assertNull(ShellHistoryActions.open(s))
        s.prompt = opening
        val h = ShellHistoryActions.open(s)!!
        h.cancel()
        assertEquals(PaneWriteResult.Changed, h.confirm(0))
        assertTrue(s.writes.isEmpty())
    }
}
