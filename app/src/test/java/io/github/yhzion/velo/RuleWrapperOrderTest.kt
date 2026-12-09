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
 * - Each call of an `external fun` that has two parameters of one type hands each parameter the value it is named for
 *   ([eachArgumentIsTheValueItsParameterIsNamedFor]).
 * - Each wrapper takes its own parameters in the order of the interface it implements, not of any function of that name
 *   ([eachWrapperTakesItsParametersInTheOrderOfItsInterface]), since an override may name them in another order.
 * - Each swap of two same-typed arguments is caught by those checks ([everySwapOfTwoSameTypedArgumentsIsCaught]).
 * - Each place that names an object of `external fun`s is a call this test parses, an import or the object itself, so a
 *   call written in a form the parser cannot read (`with(FloatMoveNative) { ... }`, `FloatMoveNative::gone`, a call split
 *   over two lines, an alias) fails at its file and line instead of going unread
 *   ([everyPlaceThatNamesANativeObjectIsAParsedCallOrADeclaration]).
 */
class RuleWrapperOrderTest {
    private class Param(val name: String, val type: String)
    private class Arg(val name: String?, val expr: String)
    private class Call(val file: String, val obj: String, val fn: String, val args: List<Arg>, val at: Int) {
        val key get() = "$obj.$fn"
    }
    /** A `fun`: [at] is where the word starts, and [name] is null when its head could not be read. */
    private class Decl(val at: Int, val isOverride: Boolean, val name: String?, val params: List<String>)
    /** A class, an object or an interface: its direct supertypes by name, and the span of its body. */
    private class Type(val file: String, val name: String, val supers: List<String>, val body: IntRange)

    @Test fun eachArgumentIsTheValueItsParameterIsNamedFor() {
        val problems = checkedCalls().flatMap { call -> violations(call).map { "${call.file}: ${call.key}: $it" } }
        assertEquals("every argument is the value of its parameter's name:\n" + problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test fun eachWrapperTakesItsParametersInTheOrderOfItsInterface() {
        val problems = mutableListOf<String>()
        var compared = 0
        for (call in checkedCalls()) {
            val d = decls(call.file).lastOrNull { it.at < call.at } ?: continue
            if (!d.isOverride) continue
            val name = d.name ?: continue // told by the test of the forms
            if (d.params.size < 2) continue
            compared++
            val owner = types.filter { it.file == call.file && d.at in it.body }.minByOrNull { it.body.last - it.body.first }
            if (owner == null) { problems += "${call.file}: override fun $name is in no class or object"; continue }
            val unread = mutableListOf<String>()
            val inherited = inheritedFunctions(owner, name, unread)
            if (inherited.none { it == d.params }) {
                problems += "${call.file}: ${owner.name}.$name(${d.params.joinToString()}) is not the order of its supertypes ${owner.supers}, which have ${inherited.ifEmpty { "no $name" }}"
                // A supertype that is in none of the sources (AutoCloseable) matters only when the function was not found without it.
                problems += unread
            }
        }
        assertEquals("overrides compared: a wrapper was added or removed, so change OVERRIDES to the new number", OVERRIDES, compared)
        assertEquals("an override names its parameters in another order than the interface it implements:\n" + problems.joinToString("\n"), emptyList<String>(), problems)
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
        assertEquals("swaps tried: a call was added or removed, so change SWAPS to the new number", SWAPS, swaps)
        assertEquals("a swap no check notices:\n" + missed.joinToString("\n"), emptyList<String>(), missed)
    }

    @Test fun everyFunctionWithTwoParametersOfOneTypeIsCalledAndRead() {
        assertEquals("calls read: a call was added or removed, so change CALLS to the new number", CALLS, checkedCalls().size)
        val read = checkedCalls().map { it.key }.toSet()
        val wanted = externals.filter { (key, params) -> key !in NOT_WRAPPED && params.groupBy { it.type }.any { it.value.size > 1 } }.keys
        assertEquals("a function the wrappers hand arguments to, with none read", emptySet<String>(), wanted - read)
        assertEquals("a function read that is not one of the wanted", emptySet<String>(), read - wanted)
        assertTrue("the floating pane's rules are read", read.containsAll(listOf("FloatMoveNative.gone", "FloatMoveNative.drag", "FloatResizeNative.drag")))
    }

    @Test fun everyPlaceThatNamesANativeObjectIsAParsedCallOrADeclaration() {
        val places = sources.flatMap { (file, text) -> unaccounted(file, text) }
        assertEquals("a place that names an object of external funs in a form this test does not read:\n" + places.joinToString("\n"), emptyList<String>(), places)
        assertEquals("objects of external funs: one was added or removed, so change OBJECTS to the new number", OBJECTS, owners.size)
    }

    @Test fun theFormsTheParsersDoNotReadAreCaught() {
        // What the parsers cannot read must fail where it is, and the forms they can read must pass.
        val unread = """
            fun a() = with(FloatMoveNative) { gone(was, slop, travel) }
            fun b() = FloatMoveNative
                .gone(was, slop, travel)
            import io.github.yhzion.velo.FloatMoveNative as Native
            fun c() = FloatMoveNative::gone
            fun d() = x.FloatMoveNative.gone(was, slop, travel)
            import io.github.yhzion.velo.FloatMoveNative.gone
            import io.github.yhzion.velo.FloatMoveNative.*
            fun e() = gone(was, slop, travel)
        """.trimIndent()
        assertEquals(listOf(1, 2, 4, 5, 6, 7, 8), unaccounted("sample.kt", unread).map { it.substringAfter("sample.kt:").substringBefore(':').toInt() })
        val read = """
            package a
            import io.github.yhzion.velo.FloatMoveNative
            object FloatMoveNative {
            fun e() = FloatMoveNative.gone(was, travel, slop) + FloatMoveNative.NO_PLACE
            fun f() = io.github.yhzion.velo.FloatMoveNative.gone(was, travel, slop)
        """.trimIndent()
        assertEquals(emptyList<String>(), unaccounted("sample.kt", read))
        // Every form of a function's head is read, with its modifiers: one that is not would skip its order check.
        val heads = declsOf("""
            interface I { fun one(a: Int, b: Int) }
            class W : I {
                override fun one(a: Int, b: Int) = 1
                override suspend fun two(a: Int, b: Int) = 1
                override inline fun three(a: Int, b: Int) = 1
                @Suppress("x") override operator fun get(a: Int, b: Int) = 1
                private fun <T> four(a: T, b: T) = 1
                fun String.five(a: Int, b: Int) = 1
                internal fun <T : Any> List<T>.six(a: Int, vararg b: Int) = 1
                override fun seven(
                    a: Int,
                    b: Int,
                ) = 1
            }
        """.trimIndent())
        assertEquals(listOf("one", "one", "two", "three", "get", "four", "five", "six", "seven"), heads.map { it.name })
        assertEquals(listOf(false, true, true, true, true, false, false, false, true), heads.map { it.isOverride })
        assertEquals(listOf("a", "b"), heads.last().params)
        assertEquals(listOf("a", "b"), heads[7].params)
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
            val ok = if (exact != null) exact.any { squash(arg.expr) == squash(it) } else carries(arg.expr, param.name)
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
        return Call(call.file, call.obj, call.fn, args, call.at)
    }

    /** The parameter names of each function of that name that the supertypes of [type] declare, all the way up. */
    private fun inheritedFunctions(type: Type, name: String, problems: MutableList<String>): List<List<String>> {
        val out = mutableListOf<List<String>>()
        val seen = mutableSetOf<Type>()
        val queue = ArrayDeque(type.supers.map { it to type })
        while (queue.isNotEmpty()) {
            val (superName, from) = queue.removeFirst()
            val found = types.filter { it.name == superName }
            if (found.isEmpty()) { problems += "${from.file}: ${from.name} has the supertype $superName, which is in none of the sources"; continue }
            for (t in found) {
                if (!seen.add(t)) continue
                decls(t.file).filter { it.at in t.body && it.name == name }.mapTo(out) { it.params }
                t.supers.forEach { queue += it to t }
            }
        }
        return out
    }

    // Reading the sources.

    private val sources: Map<String, String> by lazy {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate {
            it.relativeTo(root).path to runCatching { stripComments(it.readText()) }.getOrElse { e -> error("${it.name}: $e") }
        }
    }

    private val declsByFile = mutableMapOf<String, List<Decl>>()
    private fun decls(file: String): List<Decl> = declsByFile.getOrPut(file) { declsOf(sources.getValue(file)) }

    /** Every `fun` of the text, in order: a head this cannot read has a null name. */
    private fun declsOf(text: String): List<Decl> = Regex("""\bfun\b""").findAll(text).mapNotNull { m ->
        if (Regex("""\G\s*interface\b""").matchAt(text, m.range.last + 1) != null) return@mapNotNull null // `fun interface`
        val head = Regex("""\G\s*(?:<[^()]*?>\s*)?(?:[\w<>?,.*\s]*?\.)?(\w+)\s*\(""").matchAt(text, m.range.last + 1)
        val modifiers = Regex("""((?:(?:@\w+(?:\([^)]*\))?|override|suspend|inline|operator|infix|tailrec|private|internal|public|protected|open|final|abstract|external|actual|expect)\s+)*)$""")
            .find(text.substring(maxOf(0, m.range.first - 200), m.range.first))?.value.orEmpty()
        val isOverride = Regex("""\boverride\b""").containsMatchIn(modifiers)
        if (head == null) return@mapNotNull Decl(m.range.first, isOverride, null, emptyList())
        val open = head.range.last
        val params = splitTop(text.substring(open + 1, closing(text, open))).map { it.substringBefore(':').trim().substringAfterLast(' ') }
        Decl(m.range.first, isOverride, head.groupValues[1], params)
    }.toList()

    /** Each class, object and interface of the sources. */
    private val types: List<Type> by lazy { sources.flatMap { (file, text) -> typesOf(file, text) } }

    private fun typesOf(file: String, text: String): List<Type> = Regex("""\b(?:interface|class|object)\b[ \t]*(\w+)?""").findAll(text).mapNotNull { m ->
        if (m.range.first >= 2 && text.startsWith("::", m.range.first - 2)) return@mapNotNull null // `Foo::class`
        var i = m.range.last + 1
        var depth = 0
        var angle = 0
        var colon = -1
        while (i < text.length) {
            val c = text[i]
            if (c == '(') depth++ else if (c == ')') depth--
            // `class X<T : B> : I`: the colon inside the brackets is the bound's.
            if (depth == 0 && c == '<') angle++ else if (depth == 0 && c == '>' && text[i - 1] != '-' && angle > 0) angle--
            if (depth == 0 && angle == 0 && c == ':' && colon < 0 && !text.startsWith("::", i)) colon = i
            if (depth == 0 && c == '{') break
            if (depth == 0 && c == '\n') {
                val before = text.substring(0, i).trimEnd().lastOrNull()
                val after = text.substring(i).trimStart().firstOrNull()
                if (before != ':' && before != ',' && after != ':' && after != ',') break
            }
            i++
        }
        val header = text.substring(m.range.last + 1, minOf(i, text.length))
        val supers = if (colon < 0) emptyList() else splitSupers(text.substring(colon + 1, minOf(i, text.length)))
        val body = if (i < text.length && text[i] == '{') i..closing(text, i) else IntRange.EMPTY
        if (body.isEmpty() && header.isBlank()) return@mapNotNull null
        Type(file, m.groupValues[1].ifEmpty { "<anonymous>" }, supers, body)
    }.filter { !it.body.isEmpty() }.toList()

    /** The names of the supertypes in the text after a type's colon: `A, B<C, D>(x), E by f` is A, B and E. */
    private fun splitSupers(text: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        text.forEachIndexed { i, c ->
            when (c) { '(', '<', '[' -> depth++; ')', '>', ']' -> depth--; ',' -> if (depth == 0) { parts += text.substring(start, i); start = i + 1 } }
        }
        parts += text.substring(start)
        return parts.mapNotNull { Regex("""[A-Za-z_][\w.]*""").find(it)?.value?.substringAfterLast('.') }
    }

    /** Each `external fun` as `Object.function`, with the parameters it takes in order. */
    private val externals: Map<String, List<Param>> by lazy {
        val out = linkedMapOf<String, List<Param>>()
        for ((file, text) in sources) {
            val objects = Regex("""\bobject (\w+)""").findAll(text).toList()
            for (m in Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text)) {
                val owner = objects.lastOrNull { it.range.first < m.range.first }?.groupValues?.get(1) ?: error("$file: an external fun in no object")
                out["$owner.${m.groupValues[1]}"] = splitTop(m.groupValues[2]).map { Param(it.substringBefore(':').trim(), it.substringAfter(':').trim()) }
            }
        }
        out
    }

    private val owners: Set<String> by lazy { externals.keys.map { it.substringBefore('.') }.toSet() }

    /** Every call of an `external fun` of the text, as written `Object.function(...)` (with the package of the app before it or not). */
    private fun nativeCalls(file: String, text: String): List<Pair<Call, Int>> = CALL.findAll(text).mapNotNull { m ->
        val key = "${m.groupValues[1]}.${m.groupValues[2]}"
        val params = externals[key] ?: return@mapNotNull null
        val args = splitTop(text.substring(m.range.last + 1, closing(text, m.range.last))).map { raw ->
            val named = Regex("""^(\w+)\s*=(?!=)\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(raw)
            if (named != null) Arg(named.groupValues[1], named.groupValues[2].trim()) else Arg(null, raw)
        }
        check(params.isNotEmpty() || args.isEmpty()) { "$file: $key takes no argument" }
        Call(file, m.groupValues[1], m.groupValues[2], args, m.range.first) to m.groups[1]!!.range.first
    }.toList()

    /** Every call of an `external fun` with two parameters of one type. */
    private fun checkedCalls(): List<Call> = checkedCalls
    private val checkedCalls: List<Call> by lazy {
        sources.flatMap { (file, text) -> nativeCalls(file, text).map { it.first } }
            .filter { call -> externals.getValue(call.key).groupBy { it.type }.any { it.value.size > 1 } }
    }

    /**
     * The places in [text] that name an object of `external fun`s and are none of: a call [nativeCalls] parses, a
     * constant of the object (`FloatMoveNative.NO_PLACE`), the object's own declaration, or an import without an alias.
     * Each is told as `file:line: the line`.
     */
    private fun unaccounted(file: String, text: String): List<String> {
        val parsed = nativeCalls(file, text).map { it.second }.toSet()
        val places = mutableListOf<String>()
        for (name in owners) for (m in Regex("""\b${Regex.escape(name)}\b""").findAll(text)) {
            val at = m.range.first
            val lineStart = text.lastIndexOf('\n', at) + 1
            val line = text.substring(lineStart, text.indexOf('\n', at).let { if (it < 0) text.length else it })
            val rest = text.substring(m.range.last + 1)
            val ok = at in parsed ||
                Regex("""^\s*object\s+$name\b""").containsMatchIn(line) ||
                // An import that ends with the object: `import a.b.Owner.member` leaves a call with no object in it, and `as` renames it.
                Regex("""^\s*import\s+[\w.]*\b$name\s*$""").containsMatchIn(line) ||
                Regex("""^\.[A-Z][A-Z0-9_]*\b(?!\()""").containsMatchIn(rest)
            if (!ok) places += "$file:${text.substring(0, at).count { it == '\n' } + 1}: ${line.trim()}"
        }
        return places.sortedBy { it.substringAfter(':').substringBefore(':').toInt() }
    }

    /** The index of the bracket that closes the one at [open]. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                '"' -> i = endOfString(text, i)
                '\'' -> i = endOfChar(text, i)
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
                '\'' -> i = endOfChar(text, i)
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) { out += text.substring(start, i); start = i + 1 }
            }
            i++
        }
        out += text.substring(start)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The index of the last character of the character literal that starts at [start] (`'('`, `'\''`), or [start] when it is no literal. */
    private fun endOfChar(text: String, start: Int): Int = when {
        text.startsWith("\\", start + 1) -> text.indexOf('\'', start + 3).let { if (it < 0) start else it }
        text.startsWith("'", start + 2) -> start + 2
        else -> start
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
                c == '\'' -> { val end = endOfChar(text, i); out.append(text, i, end + 1); i = end + 1 }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private companion object {
        val PATH = Regex("""[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*""")

        /** `Object.function(`, not after a dot, with the app's package before it or not. */
        val CALL = Regex("""(?<![\w.])(?:io\.github\.yhzion\.velo\.(?:core\.)?)?(\w+)\.(\w+)\(""")

        /**
         * What there is now, exactly: a number that differs means the files are no longer read as they were, or a call,
         * a wrapper or an object was added or removed, and then the one who did changes the number with it.
         */
        const val CALLS = 93
        const val SWAPS = 349
        const val OBJECTS = 22
        const val OVERRIDES = 56

        /**
         * Where a wrapper hands on a value under another name than the parameter's: what the argument is, as written (a
         * parameter that one call gives a name and another a constant has both).
         * An argument not here is the value its parameter is named for (`travel`, `from.row` for `fromRow`).
         */
        val RENAMED = mapOf(
            "EndPullNative.wheel:felt" to listOf("pastEnd"),
            "EndPullNative.wheel:threshold" to listOf("WheelEndPull"),
            "EndPullNative.wheel:rearm" to listOf("WheelEndRearm"),
            "EndPullNative.row:felt" to listOf("endFelt"),
            "EndPullNative.row:threshold" to listOf("rowEndPull"),
            "PaneReplyNative.plan:input" to listOf("planRequest(kind, reason, agent, choices, updatedAt)"),
            "PaneReplyNative.buttons:input" to listOf("planBody(it)"),
            "PaneReplyNative.wear:input" to listOf("planBody(it)"),
            "PaneReplyNative.keys:input" to listOf("keysRequest(plan, action, text)"),
            "PaneReplyNative.check:input" to listOf("checkRequest(seen, reason, updatedAt)"),
            "VeloCore.firstDialWaits:sshLogin" to listOf("isSshLocator(url)"),
            "VeloCore.dialsWhenSshReady:sshLogin" to listOf("isSshLocator(url)"),
            "KeySoundNative.tick:nowMs" to listOf("nowMillis"),
            "KeySoundNative.tickAt:nowMs" to listOf("nowMillis"),
            "KeyLayoutNative.gridMove:grid" to listOf("saved"),
            "KeyLayoutNative.gridPlace:grid" to listOf("saved"),
            "KeyLayoutNative.gridToggle:grid" to listOf("saved"),
            "KeyLayoutNative.gridRemove:grid" to listOf("saved"),
            "KeyLayoutNative.gridStep:grid" to listOf("saved"),
            "KeyLayoutNative.gridStep:direction" to listOf("move.code"),
            "KeyStrokeNative.onset:now" to listOf("nowNanos"),
            "KeyStrokeNative.onset:at" to listOf("atNanos"),
            "KeyStrokeNative.onset:framePeriod" to listOf("framePeriodNanos"),
            "RailNative.tapStep:kind" to listOf("touch.code"),
            "RemoteIconNative.gridRow:index" to listOf("it"),
            "RemoteIconNative.gridColumn:index" to listOf("it"),
            "ReorderNative.slot:tops" to listOf("FloatArray(rows.size) { rows[it].top }"),
            "ReorderNative.slot:heights" to listOf("FloatArray(rows.size) { rows[it].height }"),
            "ReorderNative.within:tops" to listOf("FloatArray(rows.size) { rows[it].top }"),
            "ReorderNative.within:heights" to listOf("FloatArray(rows.size) { rows[it].height }"),
            "SshNative.installKeyForLogin:locator" to listOf("target"),
            "TailnetNative.start:controlUrl" to listOf("origin"),
            "VeloCore.key:metaState" to listOf("meta"),
            "VeloCore.paneSurface:surface" to listOf("s", "null"),
            "VeloCore.paneSurface:widthPx" to listOf("w", "0"),
            "VeloCore.paneSurface:heightPx" to listOf("h", "0"),
            "VeloCore.panePreview:surface" to listOf("s"),
            "VeloCore.panePreview:widthPx" to listOf("w"),
            "VeloCore.panePreview:heightPx" to listOf("h"),
            "VeloCore.paneResume:surface" to listOf("s"),
            "VeloCore.paneResume:widthPx" to listOf("w"),
            "VeloCore.paneResume:heightPx" to listOf("h"),
            "VeloCore.forwardOpen:host" to listOf("link.remoteHost"),
        )

        /** Functions with two parameters of one type that no wrapper calls. */
        val NOT_WRAPPED = emptySet<String>()
    }
}
