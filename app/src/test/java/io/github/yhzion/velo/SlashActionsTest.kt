package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent
import org.junit.Assert.*
import org.junit.Test

class SlashActionsTest {
    private val pane = PaneAddress("session", "tab", "block")
    private val record = ActionRecord("r", "done", null, "now", "claude", 42, "")
    // Rows and keyboard behavior from Claude Code 2.1.332 and Codex 0.172.0.
    private val claude = ActionScreen(1, 7, record,
        "────\n❯ /\n────\n  ❯ /loop        Repeat a prompt\n    /add-dir     Add a working directory\n    /help        Show help and available commands\n    ↓ 100 more")
    private val codex = ActionScreen(1, 9, record.copy(agent = "codex"),
        "› /status      show current session configuration and token usage\n  /statusline  configure the status line\n\n› /sta\nGPT-6.2-Astra xhigh · Context 10% used · master")

    @Test fun onlyLiveDialectRowsMayCompleteTheExistingEditor() {
        val options = SlashActions.options(TabAgent.Claude, claude)
        assertEquals(listOf(SlashCommand.AddDir, SlashCommand.Help), options.map { it.slash })
        assertEquals(listOf("\u001b[B\t", "\u001b[B\u001b[B\r"), options.map { it.input })
        assertEquals("\r", SlashActions.options(TabAgent.Codex, codex).single().input)
        assertTrue(SlashActions.options(TabAgent.Codex, claude).isEmpty())
        assertTrue(SlashActions.options(TabAgent.Claude, claude.copy(tail = "> " + claude.tail.replace("\n", "\n> "))).isEmpty())
        assertTrue(SlashActions.options(TabAgent.Claude, claude.copy(tail = claude.tail.replace("❯ /", "❯ /tmp/"))).isEmpty())
        assertTrue(SlashActions.options(TabAgent.Codex, codex.copy(record = record.copy(state = "working"))).isEmpty())
        assertTrue(SlashActions.options(TabAgent.Claude, claude.copy(tail = claude.tail.replace("Show help and available commands", "Show hints…"))).none { it.slash == SlashCommand.Help })
    }

    @Test fun aNarrowClaudeMenuResolvesOnlyACapturedDescriptionMatchingTheVisibleWords() {
        val input = "────\n❯ /he\n────\n  ❯ /help       Show help and\n                available com…\n    /doctor     Health-check …\n    ↓ 8 more"
        val choice = SlashActions.options(TabAgent.Claude, claude.copy(tail = input)).single()
        assertEquals("/help\nShow help and available commands", choice.detail)
        assertEquals("\r", choice.input)
        assertTrue(SlashActions.options(TabAgent.Claude, claude.copy(tail = input.replace("available com", "upload sample"))).isEmpty())
    }

    @Test fun ranksAfterConfirmedExecutionAndNeverLearnsFromAnArgumentDraft() {
        val prefs = FakePrefs()
        val actions = NextActions(ActionRanks(prefs))
        fun show(version: Long): ActionPreview? {
            var menu: ActionPreview? = null
            actions.open("host", pane, { it(claude.copy(revision = version)) }) { menu = it }
            return menu
        }
        val first = show(7)!!
        actions.confirm(first, 0, pane, { _, ack -> ack(PaneWriteResult.Sent) }) {}
        assertTrue(prefs.all.isEmpty())
        assertNull(show(7))
        val next = show(8)!!
        actions.confirm(next, 1, pane, { _, ack -> repeat(2) { ack(PaneWriteResult.Sent) } }) {}
        assertEquals("Open help", show(9)!!.options.first().title)
        assertEquals(mapOf("Claude.Slash.Help" to 1), prefs.all)
    }
}
