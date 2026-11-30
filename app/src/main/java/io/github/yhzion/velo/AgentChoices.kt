package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent
import kotlinx.serialization.json.*

internal data class FormOption(val label: String, val value: String = label, val detail: String = "")
internal data class FormQuestion(val id: String, val text: String, val options: List<FormOption>, val multiple: Boolean = false)
internal class AgentForm(val requestId: JsonPrimitive, val questions: List<FormQuestion>, val scope: String,
                         private val encode: (List<List<String>>) -> JsonObject) {
    fun response(selection: List<Set<Int>>): JsonObject? {
        if (selection.size != questions.size) return null
        val values = questions.mapIndexed { i, q ->
            val chosen = selection[i]
            if (chosen.isEmpty() || (!q.multiple && chosen.size != 1) || chosen.any { it !in q.options.indices }) return null
            q.options.filterIndexed { index, _ -> index in chosen }.map { it.value }
        }
        return encode(values)
    }
}

/** Only a transport that owns the request may supply a frame. Never call this with terminal text.
 * The SDK callback ID is supplied by its caller, since canUseTool returns through a callback.
 * Readiness, request cancellation and current channel membership must be checked again at reply. */
internal interface AgentStrategy {
    fun structured(frame: JsonObject): AgentForm?
    fun terminal(screen: ActionScreen): List<ActionOption>? = null
    fun stage(screen: ActionScreen): WorkStage? = null
}

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.text(key: String) = requireNotNull(string(key)).also { require(it.isNotBlank()) }
private fun JsonObject.objects(key: String) = getValue(key).jsonArray.map { it.jsonObject }
private fun JsonObject.flag(key: String, default: Boolean = false): Boolean =
    if (key in this) getValue(key).jsonPrimitive.let { require(!it.isString); requireNotNull(it.booleanOrNull) } else default
private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
private fun obj(vararg fields: Pair<String, JsonElement>) = JsonObject(mapOf(*fields))
private fun str(s: String) = JsonPrimitive(s)
private fun JsonObject.requestId() = getValue("id").jsonPrimitive.also {
    require(it !== JsonNull && (it.isString && it.content.isNotBlank() || !it.isString && it.longOrNull != null))
}

private fun labeled(o: JsonObject): FormOption {
    val label = o.text("label")
    return FormOption(label, detail = listOfNotNull(o.string("description"), o.string("preview")).joinToString("\n"))
}

private fun selectForm(f: JsonObject, omp: Boolean): AgentForm? {
    if (f.string("type") != "extension_ui_request" || f.string("method") != "select") return null
    val id = str(f.text("id"))
    val details = if (omp && "optionDetails" in f) f.objects("optionDetails") else null
    val labels = f.getValue("options").jsonArray
    require(details == null || details.size == labels.size)
    val opts = labels.mapIndexed { i, l ->
        val label = l.jsonPrimitive.also { require(it.isString) }.content
        FormOption(label, detail = details?.get(i)?.string("description").orEmpty())
    }
    return AgentForm(id, listOf(FormQuestion("choice", f.text("title"), opts)), "") { a ->
        obj("type" to str("extension_ui_response"), "id" to id, "value" to str(a.single().single()))
    }
}

// The two terminal components have different borders, indentation, cursor and footer. Only
// accept a short complete list whose exact layout was captured. Extra rows, descriptions,
// pagination indicators, truncation or wrapping leave the original terminal in control.
private fun cursorOptions(title: String, rows: List<String>, pointer: String, plain: String): List<ActionOption>? {
    if (rows.size !in 2..5) return null
    val cursor = rows.indexOfFirst { it.startsWith(pointer) }
    if (cursor < 0 || rows.count { it.startsWith(pointer) } != 1) return null
    val labels = rows.map { row ->
        val label = when {
            row.startsWith(pointer) -> row.removePrefix(pointer)
            row.startsWith(plain) -> row.removePrefix(plain)
            else -> return null
        }
        if (label.isBlank() || label != label.trim() || label.any(Char::isISOControl) ||
            label.endsWith("…") || label.endsWith("...") || label.startsWith("(") || label.length > 64) return null
        label
    }
    if (labels.distinct().size != labels.size) return null
    return labels.mapIndexed { index, label ->
        val steps = index - cursor
        val arrow = if (steps < 0) "\u001b[A" else "\u001b[B"
        ActionOption(label, "$title\n$label", arrow.repeat(kotlin.math.abs(steps)) + "\r")
    }
}

private object PiStrategy : AgentStrategy {
    override fun terminal(screen: ActionScreen): List<ActionOption>? {
        val r = screen.record
        if (r.kind != "question" || r.message.isBlank()) return null
        val lines = screen.tail.lines().map(String::trimEnd)
        val title = lines.indexOfLast { it == " " + r.message }
        if (title < 2 || lines[title - 1].isNotEmpty() || !border(lines[title - 2]) ||
            lines.getOrNull(title + 1) != "") return null
        val options = lines.drop(title + 2).takeWhile(String::isNotEmpty)
        val footer = title + 3 + options.size
        val endOfHints = when (lines.getOrNull(footer)) {
            " ↑↓ navigate  enter select  escape/ctrl+c cancel" -> footer + 1
            " ↑↓ navigate  enter select" -> {
                if (lines.getOrNull(footer + 1) != " escape/ctrl+c cancel") return null
                footer + 2
            }
            else -> return null
        }
        if (lines.getOrNull(endOfHints) != "" || !border(lines.getOrNull(endOfHints + 1).orEmpty())) return null
        // Pi draws two status rows after its closing border. A more recent editor or another
        // selector below this one means it came from a transcript.
        val status = lines.drop(endOfHints + 2).filter(String::isNotBlank)
        if (status.size != 2 || !Regex("""^\s*\d+(?:\.\d+)?%/.*""").matches(status.last())) return null
        return cursorOptions(r.message, options, " → ", "   ")
    }
    private fun border(line: String) = line.length >= 4 && line.all { it == '─' }

    override fun structured(frame: JsonObject) = selectForm(frame, false)
}

private object OmpStrategy : AgentStrategy {
    override fun terminal(screen: ActionScreen): List<ActionOption>? {
        val r = screen.record
        if (r.kind != "question" || r.message.isBlank()) return null
        val rows = screen.tail.lines().map(String::trimEnd).dropLastWhile(String::isEmpty)
        val header = "╭─ " + r.message + " "
        val start = rows.indexOfLast { it.startsWith(header) && it.endsWith("╮") &&
            it.removePrefix(header).dropLast(1).matches(Regex("─+")) }
        if (start < 0 || !rows.last().matches(Regex("╰─+╯"))) return null
        val body = mutableListOf<String>()
        for (row in rows.subList(start + 1, rows.lastIndex)) {
            if (!row.startsWith("│") || !row.endsWith("│")) return null
            body += row.drop(1).dropLast(1).trimEnd()
        }
        val footer = " ↑/↓ navigate  󰌑 select  󱊷 cancel"
        if (body.take(2) != listOf("", "") || body.takeLast(3) != listOf("", footer, "")) return null
        return cursorOptions(r.message, body.drop(2).dropLast(3), "   ", "    ")
    }

    override fun structured(frame: JsonObject): AgentForm? {
        if (frame.string("method") != "ask") return selectForm(frame, true)
        if (frame.string("type") != "extension_ui_request") return null
        val id = str(frame.text("id"))
        val qs = frame.objects("questions").map { q ->
            FormQuestion(q.text("id"), q.text("question"), q.objects("options").map(::labeled), q.flag("multi"))
        }
        return AgentForm(id, qs, "") { a ->
            obj("type" to str("extension_ui_response"), "id" to id, "answers" to JsonArray(qs.mapIndexed { i, q ->
                obj("id" to str(q.id), "selectedOptions" to strings(a[i]))
            }))
        }
    }
}

private val failed = Regex("""(?:Tests?: [1-9]\d* failed(?:, \d+ passed)?\.?|(?:The )?[Tt]est (?:run|suite) failed\.?)""")
private val fixed = Regex("""(?:Applied the fix|Fixed the failing tests|Patched the failing tests)(?:\.|\. Ready to (?:test|review)\.)""")

// The last substantive line must be the agent's own current status message, immediately above an
// empty input prompt. A quoted block, draft, working state or newer intervening output abstains.
private fun readyStage(screen: ActionScreen, prompt: String): WorkStage? {
    val r = screen.record
    if (r.state !in setOf("idle", "done", "error") || r.kind != null) return null
    val lines = screen.tail.lineSequence().map { it.trim() }.filter(String::isNotEmpty).toList()
    if (lines.size < 2 || lines.last() != prompt || lines[lines.lastIndex - 1] != r.message) return null
    return classifyStage(r.message, r.state)
}

private fun classifyStage(text: String, state: String): WorkStage? = when {
    failed.matches(text) -> WorkStage.Failed
    fixed.matches(text) && state != "error" -> WorkStage.Fixed
    else -> null
}

private object ClaudeStrategy : AgentStrategy {
    override fun stage(screen: ActionScreen): WorkStage? {
        readyStage(screen, "❯")?.let { return it }
        // Claude Code's done report usually has no message. Its completed reply, the blank
        // editor between the two rules, and the mode footer are independently visible.
        if (screen.record.state != "done" || screen.record.kind != null) return null
        val lines = screen.tail.lines().map(String::trim).filter(String::isNotEmpty)
        val prompt = lines.indexOfLast { it == "❯" }
        fun divider(i: Int) = lines.getOrNull(i)?.let { it.length >= 4 && it.all { c -> c == '─' } } == true
        if (prompt < 2 || !divider(prompt - 1) || !divider(prompt + 1)) return null
        val footer = lines.drop(prompt + 2)
        if (footer.size > 1 || footer.any { !it.matches(Regex("""[^\n]*\? for shortcuts(?:\s+[◐◑◒◓] (?:low|medium|high|max) · /effort)?""")) }) return null
        val reply = lines.take(prompt - 1).dropLastWhile {
            it.matches(Regex("""[✻✽✶✳✢·] [^·]+ for [^·]+ · done .+"""))
        }.lastOrNull() ?: return null
        if (!reply.startsWith("● ")) return null
        val text = reply.removePrefix("● ")
        if (screen.record.message.isNotEmpty() && text != screen.record.message) return null
        return classifyStage(text, screen.record.state)
    }

    override fun structured(frame: JsonObject): AgentForm? {
        if (frame.string("toolName") != "AskUserQuestion") return null
        val input = frame.getValue("input").jsonObject
        val qs = input.objects("questions").map { q ->
            val text = q.text("question")
            FormQuestion(text, text, q.objects("options").map(::labeled), q.flag("multiSelect"))
        }
        val id = frame.requestId()
        return AgentForm(id, qs, "") { a ->
            val answers = JsonObject(qs.mapIndexed { i, q ->
                q.id to if (q.multiple) strings(a[i]) else str(a[i].single())
            }.toMap())
            obj("behavior" to str("allow"), "updatedInput" to JsonObject(input + ("answers" to answers)))
        }
    }

    override fun terminal(screen: ActionScreen): List<ActionOption>? {
        val r = screen.record
        if (r.kind != "question") return null
        val choices = claudeChoices(r.message) ?: return null
        if (choices.distinct().size != choices.size || choices.any { cleanAnswer(it) != it }) return null
        val suffix = choices.joinToString(" · ", " (", ")")
        val question = r.message.removePrefix("answer: ").removeSuffix(suffix)
        if (!r.message.endsWith(suffix) || question.isBlank()) return null
        val lines = screen.tail.lines().map(String::trim).filter(String::isNotEmpty)
        val index = lines.indexOfLast { it == question }
        if (index < 0) return null
        val original = screen.tail.lines()
        val menu = original.drop(original.indexOfLast { it.trim() == question } + 1)
            .filter(String::isNotBlank)
        if (menu.lastOrNull()?.trim() != "Enter to select · ↑/↓ to navigate · Esc to cancel") return null
        val labels = choices + listOf("Type something.", "Chat about this")
        val details = mutableListOf<MutableList<String>>()
        var pointers = 0
        for (line in menu.dropLast(1)) {
            val text = line.trim()
            if (text.all { it == '─' }) continue
            val n = details.size
            if (n < labels.size && text.removePrefix("❯ ") == "${n + 1}. ${labels[n]}") {
                if (text.startsWith("❯ ")) pointers++
                details.add(mutableListOf(labels[n]))
            } else if (line.startsWith("    ") && n in 1..choices.size && !Regex("""(?:❯ )?\d+\..*""").matches(text)) {
                details.last().add(text)
            } else return null
        }
        if (details.size != labels.size || pointers != 1) return null
        val plan = replyPlan(PaneAlertKind.Blocked, r.kind, r.agent, choices, r.updatedAt) ?: return null
        return choices.mapIndexed { i, label ->
            val key = replyKeys(plan, ReplyAction.Answer, label)?.writes?.singleOrNull() ?: return null
            ActionOption(label, question + "\n" + details[i].joinToString("\n"), key)
        }
    }
}

private object CodexStrategy : AgentStrategy {
    override fun stage(screen: ActionScreen) = readyStage(screen, "›")
    override fun structured(frame: JsonObject): AgentForm? {
        if (frame.string("method") != "item/tool/requestUserInput") return null
        val p = frame.getValue("params").jsonObject
        if (!p.flag("isBlocking", true)) return null
        p.text("threadId"); p.text("turnId"); p.text("itemId")
        val qs = p.objects("questions").map { q ->
            if (q.flag("isSecret")) return null
            FormQuestion(q.text("id"), q.text("question"), q.objects("options").map(::labeled))
        }
        val id = frame.requestId()
        return AgentForm(id, qs, "") { a ->
            obj("id" to id, "result" to obj("answers" to JsonObject(qs.mapIndexed { i, q -> q.id to obj("answers" to strings(a[i])) }.toMap())))
        }
    }

    override fun terminal(screen: ActionScreen): List<ActionOption>? {
        if (screen.record.kind != "permission") return null
        val header = "Would you like to run the following command?"
        val lines = screen.tail.lines().map(String::trim).filter(String::isNotEmpty)
        val start = lines.indexOfLast { it == header }
        if (start < 0 || lines.last() != "Press enter to confirm or esc to cancel") return null
        val menu = lines.subList(start + 1, lines.lastIndex)
        val first = menu.indexOfFirst { it.removePrefix("› ").startsWith("1. ") }
        if (first < 1 || menu.take(first).none { it.startsWith("$ ") && it.length > 2 }) return null
        if (menu.take(first).any { "[…" in it || "[..." in it }) return null
        val options = mutableListOf<String>()
        val startOfOption = Regex("""(?:› )?\d+\. .+""")
        for (line in menu.drop(first)) {
            if (startOfOption.matches(line)) options.add(line)
            else if (options.isNotEmpty() && !options.last().endsWith(")")) {
                options[options.lastIndex] += " $line"
            } else return null
        }
        if (options.count { it.startsWith("› ") } != 1 || options.size !in 2..3) return null
        val scope = (listOf(header) + menu.take(first)).joinToString("\n")
        val plan = ReplyPlan.Permission(ReplyAgent.Codex)
        val approved = replyKeys(plan, ReplyAction.Approve, null)!!.writes.single()
        val denied = replyKeys(plan, ReplyAction.Deny, null)!!.writes.single()
        return options.mapIndexed { index, line ->
            val prefix = "${index + 1}. "
            val numbered = line.removePrefix("› ")
            if (!numbered.startsWith(prefix)) return null
            val label = numbered.removePrefix(prefix)
            val wire = when {
                index == 0 && label == "Yes, proceed (y)" -> approved
                index == options.lastIndex && label == "No, and tell Codex what to do differently (esc)" -> denied
                index == 1 && options.size == 3 && label.startsWith("Yes, and don't ask again for commands that start with ") && label.endsWith(" (p)") -> "p"
                else -> return null
            }
            ActionOption(label, "$scope\n$label", wire)
        }
    }
}

/** Retain every literal parameter, including unrecognized structured fields. The dial
 * already displays the tool title. Commands must be readable without JSON escaping. */
private fun permissionScope(tool: JsonObject): String {
    fun value(v: JsonElement) = if (v is JsonPrimitive && v.isString) v.content else v.toString()
    fun label(key: String) = when (key) {
        "workingDirectory" -> "Working directory"
        "toolCallId" -> "Tool call ID"
        else -> key.replaceFirstChar { it.uppercase() }
    }
    return buildList {
        for ((key, field) in tool.entries.sortedBy { if (it.key == "rawInput") 0 else 1 }) {
            if (key == "title") continue
            if (key == "rawInput" && field is JsonObject && field.isNotEmpty()) {
                for ((name, param) in field) add(label(name) + " · " + value(param))
            } else add(label(key) + " · " + value(field))
        }
    }.joinToString("\n")
}

private object AntigravityStrategy : AgentStrategy {
    override fun structured(frame: JsonObject): AgentForm? {
        if (frame.string("jsonrpc") != "2.0" || frame.string("method") != "session/request_permission") return null
        val p = frame.getValue("params").jsonObject
        p.text("sessionId")
        val tool = p.getValue("toolCall").jsonObject
        val opts = p.objects("options").map { o ->
            val kind = o.text("kind")
            require(kind in setOf("allow_once", "allow_always", "reject_once", "reject_always"))
            FormOption(o.text("name"), o.text("optionId"), kind)
        }
        val id = frame.requestId()
        return AgentForm(id, listOf(FormQuestion(tool.text("toolCallId"), tool.text("title"), opts)), permissionScope(tool)) { a ->
            obj("jsonrpc" to str("2.0"), "id" to id, "result" to obj("outcome" to
                obj("outcome" to str("selected"), "optionId" to str(a.single().single()))))
        }
    }
}

internal object AgentChoices {
    val strategies: Map<TabAgent, AgentStrategy> = mapOf(TabAgent.Omp to OmpStrategy, TabAgent.Pi to PiStrategy,
        TabAgent.Codex to CodexStrategy, TabAgent.Claude to ClaudeStrategy, TabAgent.Antigravity to AntigravityStrategy)

    fun decode(agent: TabAgent, frame: JsonObject): AgentForm? = runCatching { strategies[agent]?.structured(frame) }
        .getOrNull()?.takeIf { form ->
            form.questions.isNotEmpty() && form.questions.map { it.id }.distinct().size == form.questions.size &&
                form.questions.all { q -> q.options.isNotEmpty() && q.options.all { it.label.isNotBlank() } &&
                    q.options.map { it.value }.distinct().size == q.options.size && q.options.map { it.label }.distinct().size == q.options.size }
        }
}
