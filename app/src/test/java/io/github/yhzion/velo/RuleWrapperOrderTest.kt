package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The order in which the Kotlin rule wrappers hand their arguments to the core (#608). JNI passes the values by
 * position alone, so a wrapper that swaps two arguments of one type (`gone(was, slop, travel)` for `gone(was, travel,
 * slop)`) compiles, passes the signature tests (they hold [FloatMoveNative] against `jni.zig`, not the wrapper against
 * [FloatMoveNative]) and passes the JVM tests of the panes (those ask a fake's rules). A JVM test cannot call the real
 * rules: libvelocore is an Android library. So the wrappers' source is read, as the signature tests read `jni.zig`:
 *
 * - Each call of an `external fun` that has two parameters of one type hands the value that parameter is named for
 *   to each place ([eachArgumentIsTheValueItsParameterIsNamedFor]).
 * - Each wrapper takes its own parameters in the order of the interface it implements
 *   ([eachWrapperTakesItsParametersInTheOrderOfItsInterface]), since an override may name them in another order.
 * - Each swap of two same-typed arguments is caught by those checks ([everySwapOfTwoSameTypedArgumentsIsCaught]).
 */
class RuleWrapperOrderTest {
    private class Param(val name: String, val type: String)
    private class Arg(val name: String?, val expr: String)
    private class Call(val file: String, val obj: String, val fn: String, val args: List<Arg>, val declaration: Declaration?) {
        val key get() = "$obj.$fn"
    }
    private class Declaration(val isOverride: Boolean, val name: String, val params: List<String>)

    @Test fun eachArgumentIsTheValueItsParameterIsNamedFor() {
        val problems = checkedCalls().flatMap { call -> violations(call).map { "${call.file}: ${call.key}: $it" } }
        assertEquals("every argument is the value of its parameter's name:\n" + problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test fun eachWrapperTakesItsParametersInTheOrderOfItsInterface() {
        val interfaces = interfaceFunctions()
        val problems = mutableListOf<String>()
        var compared = 0
        for (call in checkedCalls()) {
            val d = call.declaration ?: continue
            if (!d.isOverride || d.params.size < 2) continue
            compared++
            if (interfaces[d.name].orEmpty().none { it == d.params }) {
                problems += "${call.file}: override fun ${d.name}(${d.params.joinToString()}) is not an interface's, which has ${interfaces[d.name]}"
            }
        }
        assertTrue("the wrappers are found ($compared overrides compared)", compared >= 50)
        assertEquals("an override names its parameters in another order than its interface:\n" + problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test fun everySwapOfTwoSameTypedArgumentsIsCaught() {
        var swaps = 0
        val missed = mutableListOf<String>()
        for (call in checkedCalls()) {
            // A call that is wrong already is told by the first test, and a swap would put it right.
            if (violations(call).isNotEmpty()) continue
            val params = externals.getValue(call.key)
            for (i in params.indices) for (j in i + 1 until params.size) {
                if (params[i].type != params[j].type) continue
                val swapped = swap(call, i, j) ?: continue
                swaps++
                if (violations(swapped).isEmpty()) missed += "${call.file}: ${call.key}: ${params[i].name} and ${params[j].name}"
            }
        }
        assertTrue("the calls are found ($swaps swaps tried)", swaps >= 259)
        assertEquals("a swap no check notices:\n" + missed.joinToString("\n"), emptyList<String>(), missed)
    }

    @Test fun everyFunctionWithTwoParametersOfOneTypeIsCalledAndRead() {
        // The calls are found in the files, not listed here: fewer than there are now means the files are no longer read.
        assertTrue("the calls are found (${checkedCalls().size})", checkedCalls().size >= 62)
        val read = checkedCalls().map { it.key }.toSet()
        val wanted = externals.filter { (key, params) -> key !in NOT_WRAPPED && params.groupBy { it.type }.any { it.value.size > 1 } }.keys
        assertEquals("a function the wrappers hand arguments to, with none read", emptySet<String>(), wanted - read)
        assertEquals("a function read that is not one of the wanted", emptySet<String>(), read - wanted)
        assertTrue("the floating pane's rules are read", read.containsAll(listOf("FloatMoveNative.gone", "FloatMoveNative.drag", "FloatResizeNative.drag")))
    }

    // What is checked.

    /** The rule an argument is read against: it names the parameter it goes to, for each place where one swapped would go on silently. */
    private fun violations(call: Call): List<String> {
        val params = externals.getValue(call.key)
        if (call.args.size != params.size) return listOf("${call.args.size} arguments for ${params.size} parameters")
        val out = mutableListOf<String>()
        call.args.forEachIndexed { index, arg ->
            val param = if (arg.name != null) params.firstOrNull { it.name == arg.name } ?: run { out += "no parameter ${arg.name}"; return@forEachIndexed } else params[index]
            val exact = RENAMED["${call.key}:${param.name}"]
            val ok = if (exact != null) squash(arg.expr) == squash(exact) else carries(arg.expr, param.name)
            if (!ok) out += "${param.name} is given `${arg.expr}`"
        }
        return out
    }

    /** Whether the expression is made of the value named [param]: `travel`, `from.row` for `fromRow`, `position.code` for `position`. */
    private fun carries(expr: String, param: String): Boolean = PATH.findAll(expr).any { match ->
        val segments = match.value.split('.')
        param == segments.first() || param == segments.last() || param == segments.first() + segments.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) }
    }

    private fun squash(text: String) = text.replace(Regex("\\s+"), " ").trim()

    /** The call with the arguments of the parameters [i] and [j] turned around; null when they are the same text. */
    private fun swap(call: Call, i: Int, j: Int): Call? {
        val params = externals.getValue(call.key)
        val named = call.args.all { it.name != null }
        val args = call.args.toMutableList()
        val first = if (named) args.indexOfFirst { it.name == params[i].name } else i
        val second = if (named) args.indexOfFirst { it.name == params[j].name } else j
        if (first < 0 || second < 0 || args[first].expr == args[second].expr) return null
        val a = args[first]
        val b = args[second]
        // A turned argument keeps its place for a positional one, and its name for a named one (the compiler holds a name).
        args[first] = Arg(a.name, b.expr)
        args[second] = Arg(b.name, a.expr)
        return Call(call.file, call.obj, call.fn, args, call.declaration)
    }

    // Reading the sources.

    private val sources: Map<String, String> by lazy {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(root).path to runCatching { stripComments(it.readText()) }.getOrElse { e -> error("${it.name}: $e") } }
    }

    /** Each `external fun` as `Object.function`, with the parameters it takes in order. */
    private val externals: Map<String, List<Param>> by lazy {
        val out = linkedMapOf<String, List<Param>>()
        for ((file, text) in sources) {
            val objects = Regex("""\bobject (\w+)""").findAll(text).toList()
            for (m in Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text)) {
                val owner = objects.lastOrNull { it.range.first < m.range.first }?.groupValues?.get(1) ?: error("$file: an external fun in no object")
                val key = "$owner.${m.groupValues[1]}"
                if (owner == "VeloCore" && m.groupValues[1] !in RULES_ON_THE_CORE) continue
                out[key] = splitTop(m.groupValues[2]).map { Param(it.substringBefore(':').trim(), it.substringAfter(':').trim()) }
            }
        }
        out
    }

    /** Every call of an `external fun` with two parameters of one type, outside the function's own declaration. */
    private fun checkedCalls(): List<Call> = checkedCalls
    private val checkedCalls: List<Call> by lazy {
        val out = mutableListOf<Call>()
        for ((file, text) in sources) {
            for (m in Regex("""(?<![\w.])(?:io\.github\.yhzion\.velo\.)?(\w+)\.(\w+)\(""").findAll(text)) {
                val key = "${m.groupValues[1]}.${m.groupValues[2]}"
                val params = externals[key] ?: continue
                if (params.groupBy { it.type }.none { it.value.size > 1 }) continue
                val args = splitTop(text.substring(m.range.last + 1, closing(text, m.range.last))).map { raw ->
                    val named = Regex("""^(\w+)\s*=(?!=)\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(raw)
                    if (named != null) Arg(named.groupValues[1], named.groupValues[2].trim()) else Arg(null, raw)
                }
                out += Call(file, m.groupValues[1], m.groupValues[2], args, declarationBefore(text, m.range.first))
            }
        }
        out
    }

    /** The `fun` the text at [at] is in: the nearest one before it. */
    private fun declarationBefore(text: String, at: Int): Declaration? {
        val fn = Regex("""(override\s+)?fun (\w+)\(""").findAll(text.substring(0, at)).lastOrNull() ?: return null
        val open = fn.range.last
        val params = splitTop(text.substring(open + 1, closing(text, open))).map { it.substringBefore(':').trim() }
        return Declaration(fn.groupValues[1].isNotEmpty(), fn.groupValues[2], params)
    }

    /** The parameter names of each `fun` an interface declares, by function name. */
    private fun interfaceFunctions(): Map<String, List<List<String>>> {
        val out = mutableMapOf<String, MutableList<List<String>>>()
        for (text in sources.values) {
            for (m in Regex("""^[ \t]+(?!override|private|internal|public|protected)fun (\w+)\(""", RegexOption.MULTILINE).findAll(text)) {
                val open = m.range.last
                out.getOrPut(m.groupValues[1]) { mutableListOf() } += splitTop(text.substring(open + 1, closing(text, open))).map { it.substringBefore(':').trim() }
            }
        }
        return out
    }

    /** The index of the bracket that closes the one at [open]. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                '"' -> i = endOfString(text, i)
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (--depth == 0) return i
            }
            i++
        }
        error("no closing bracket for the one at $open")
    }

    /** The parts of [text] a comma between brackets does not split. */
    private fun splitTop(text: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '"' -> i = endOfString(text, i)
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) { out += text.substring(start, i); start = i + 1 }
            }
            i++
        }
        out += text.substring(start)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The index of the last character of the string literal that starts at [start]. */
    private fun endOfString(text: String, start: Int): Int {
        if (text.startsWith("\"\"\"", start)) return text.indexOf("\"\"\"", start + 3).let { if (it < 0) text.length - 1 else it + 2 }
        var i = start + 1
        while (i < text.length && text[i] != '"') {
            when {
                text[i] == '\\' -> i += 2
                // A template's expression may hold strings of its own.
                text.startsWith("\${", i) -> {
                    var depth = 1
                    i += 2
                    while (depth > 0 && i < text.length) {
                        when (text[i]) {
                            '"' -> i = endOfString(text, i)
                            '{' -> depth++
                            '}' -> depth--
                        }
                        i++
                    }
                }
                else -> i++
            }
        }
        return i
    }

    /** The text with its comments left out, and its string and character literals kept. */
    private fun stripComments(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                text.startsWith("//", i) -> while (i < text.length && text[i] != '\n') i++
                text.startsWith("/*", i) -> {
                    var depth = 0
                    do {
                        when {
                            text.startsWith("/*", i) -> { depth++; i += 2 }
                            text.startsWith("*/", i) -> { depth--; i += 2 }
                            else -> i++
                        }
                    } while (depth > 0 && i < text.length)
                    out.append(' ')
                }
                c == '"' -> { val end = endOfString(text, i); out.append(text, i, end + 1); i = end + 1 }
                c == '\'' -> { val end = if (text[i + 1] == '\\') text.indexOf('\'', i + 3) else i + 2; out.append(text, i, end + 1); i = end + 1 }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private companion object {
        val PATH = Regex("""[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*""")

        /** The core's SSH question poll rules (#580), the only functions of `VeloCore` a wrapper stands before. */
        val RULES_ON_THE_CORE = setOf("questionPollMs", "firstDialWaits", "dialsWhenSshReady", "reconnectingSince")

        /**
         * Where a wrapper hands on a value under another name than the parameter's: what the argument is, as written.
         * An argument not here is the value its parameter is named for (`travel`, `from.row` for `fromRow`).
         */
        val RENAMED = mapOf(
            "VeloCore.firstDialWaits:sshLogin" to "isSshLocator(url)",
            "VeloCore.dialsWhenSshReady:sshLogin" to "isSshLocator(url)",
            "KeySoundNative.tick:nowMs" to "nowMillis",
            "KeySoundNative.tickAt:nowMs" to "nowMillis",
            "KeyLayoutNative.gridMove:grid" to "saved",
            "KeyLayoutNative.gridPlace:grid" to "saved",
            "KeyLayoutNative.gridToggle:grid" to "saved",
            "KeyLayoutNative.gridRemove:grid" to "saved",
            "KeyLayoutNative.gridStep:grid" to "saved",
            "KeyLayoutNative.gridStep:direction" to "move.code",
            "KeyStrokeNative.onset:now" to "nowNanos",
            "KeyStrokeNative.onset:at" to "atNanos",
            "KeyStrokeNative.onset:framePeriod" to "framePeriodNanos",
            "RailNative.tapStep:kind" to "touch.code",
            "RemoteIconNative.gridRow:index" to "it",
            "RemoteIconNative.gridColumn:index" to "it",
            "ReorderNative.slot:tops" to "FloatArray(rows.size) { rows[it].top }",
            "ReorderNative.slot:heights" to "FloatArray(rows.size) { rows[it].height }",
            "ReorderNative.within:tops" to "FloatArray(rows.size) { rows[it].top }",
            "ReorderNative.within:heights" to "FloatArray(rows.size) { rows[it].height }",
            "SshNative.installKey:locator" to "target",
        )

        /** Functions with two parameters of one type that no wrapper calls. */
        val NOT_WRAPPED = emptySet<String>()
    }
}
