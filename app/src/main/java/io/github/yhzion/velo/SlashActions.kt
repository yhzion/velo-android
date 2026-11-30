package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent
import kotlin.math.abs

/** Names are matched against the foreground CLI's own visible menu. An arrow refers to
 * a row in that exact snapshot, including intervening rows Velo does not recommend. */
internal enum class SlashCommand(val spelling: String, val label: String, val argument: Boolean = false) {
    Help("/help", "Open help"), Status("/status", "Show session status"),
    Model("/model", "Choose a model"), Presets("/presets", "Open presets"),
    Keymap("/keymap", "Edit keyboard shortcuts"), Theme("/theme", "Choose a theme"),
    Artifacts("/artifacts", "Browse artifacts"), AddDir("/add-dir", "Add a working directory", true),
    SideQuestion("/btw", "Draft a side question", true)
}

internal object SlashActions {
    private val prefix = Regex("""/[a-z0-9-]{0,32}""")
    private val menuRow = Regex("""^( *)([❯›] )?(/[a-z0-9-]+) {2,}(.+)$""")
    private val claude = setOf(SlashCommand.Help, SlashCommand.Artifacts, SlashCommand.AddDir, SlashCommand.Theme, SlashCommand.SideQuestion)
    private val codex = setOf(SlashCommand.Status, SlashCommand.Model, SlashCommand.Presets, SlashCommand.Keymap)
    private data class Row(val command: String, val detail: String, val selected: Boolean)
    private fun divider(line: String) = line.length >= 4 && line.all { it == '─' }

    fun options(agent: TabAgent, screen: ActionScreen): List<ActionOption> {
        if (screen.record.state !in setOf("idle", "done", "error") || screen.record.kind != null) return emptyList()
        val lines = screen.tail.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val marker = when (agent) { TabAgent.Claude -> "❯"; TabAgent.Codex -> "›"; else -> return emptyList() }
        fun typed(line: String) = if (line.startsWith(marker) && line.drop(1).firstOrNull()?.isWhitespace() == true)
            line.drop(1).trimStart().takeIf(prefix::matches) else null
        val editor = lines.indexOfLast { typed(it) != null }
        if (editor < 1) return emptyList()
        val input = typed(lines[editor]) ?: return emptyList()
        val allowed: Set<SlashCommand>
        val menu: List<String>
        if (agent == TabAgent.Claude) {
            if (!divider(lines[editor-1]) || !divider(lines.getOrNull(editor+1).orEmpty())) return emptyList()
            menu = lines.drop(editor+2).dropLastWhile { it.trim().matches(Regex("""↓ \d+ more""")) }
            allowed = claude
        } else {
            val footer = lines.drop(editor+1)
            if (footer.isEmpty() || footer.size > 2 || !footer.first().trim().contains(" · Context ") ||
                footer.drop(1).any { !it.contains("f2 to view") && !it.contains("? for shortcuts") }) return emptyList()
            var first = editor
            while (first > 0 && menuRow.matches(lines[first-1])) first--
            menu = lines.subList(first, editor)
            allowed = codex
        }
        val rows = mutableListOf<Row>()
        var descriptionIndent = 0
        for (line in menu) {
            val m = menuRow.matchEntire(line)
            if (m == null) {
                if (agent != TabAgent.Claude || rows.isEmpty() || line.takeWhile { it == ' ' }.length < descriptionIndent) return emptyList()
                rows[rows.lastIndex] = rows.last().copy(detail = rows.last().detail + " " + line.trim())
            } else {
                descriptionIndent = m.groups[4]!!.range.first
                val mark = m.groupValues[2]
                if (mark.isNotEmpty() && mark != "$marker ") return emptyList()
                rows += Row(m.groupValues[3], m.groupValues[4], mark.isNotEmpty())
            }
        }
        if (rows.size !in 1..32 || rows.count { it.selected } != 1 || rows.map { it.command }.distinct().size != rows.size) return emptyList()
        val cursor = rows.indexOfFirst { it.selected }
        return rows.mapIndexedNotNull { index, row ->
            val command = allowed.find { it.spelling == row.command && it.spelling.startsWith(input) } ?: return@mapIndexedNotNull null
            val detail = if (row.detail.endsWith("…")) {
                // Both the command token and the visible description must agree with the
                // full string captured from the same CLI. Never expand an unknown option.
                val canonical = when (command) {
                    SlashCommand.Help -> "Show help and available commands"
                    SlashCommand.AddDir -> "Add a working directory"
                    SlashCommand.Status -> "show current session configuration and token usage"
                    SlashCommand.Theme -> "Change the theme"
                    SlashCommand.Model -> "choose what model and reasoning effort to use"
                    else -> return@mapIndexedNotNull null
                }
                val visible = row.detail.dropLast(1)
                if (visible.length < 4 || !canonical.startsWith(visible)) return@mapIndexedNotNull null
                canonical
            } else row.detail.takeUnless { it.endsWith("...") } ?: return@mapIndexedNotNull null
            val arrow = if (index < cursor) "\u001b[A" else "\u001b[B"
            val hint = if (command.argument) "\nType the required argument in the terminal." else ""
            ActionOption(command.label, command.spelling + "\n" + detail + hint,
                arrow.repeat(abs(index-cursor)) + if (command.argument) "\t" else "\r", slash = command)
        }
    }
}
