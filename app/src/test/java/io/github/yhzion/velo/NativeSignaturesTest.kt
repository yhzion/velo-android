package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Each `external fun` of every `*Native` object against its `Java_io_github_yhzion_velo_<Object>_*` `export fn` in the
 * core (`native/src/jni.zig`, `native/src/jni_rail.zig`), and each of `VeloCore`'s against its
 * `Java_io_github_yhzion_velo_core_VeloCore_*` export (#305), as [ShortcutNativeSignatureTest] does for one object
 * (#623). JNI passes the values by position alone: two parameter types swapped, or a name that no longer matches, shows
 * only at run time as a wrong value or an `UnsatisfiedLinkError`. For every object the funs' names, the parameter types
 * in order, the return types and the parameter names — the Kotlin camelCase read as snake_case, `core: Long` crossing
 * as `core: c.jlong` — are held. The objects are found in the sources, so a new one is held the day it is written
 * instead of the day someone remembers a test. The library's version script (`native/build.zig`) is held too: it must
 * export every object's prefix, since a prefix it omits makes the object's functions local symbols of `libvelocore.so`
 * and the first call dies with an `UnsatisfiedLinkError` (#524, where `EndPullNative` was). The app's keep rules are
 * held as well: every object needs its `native <methods>` rule in `proguard-rules.pro`, or R8 may rename the class's
 * and the method's names that ART builds the `Java_…` symbol from and looks up in `libvelocore.so` (#816, where four
 * objects had none). Everything is read as text: reading it loads no library.
 */
class NativeSignaturesTest {
    private data class Signature(val params: List<Pair<String, String>>, val returns: String)

    @Test fun everyExternalFunTakesAndGivesWhatItsExportedZigFunctionDoes() {
        val objects = kotlinObjects()
        assertTrue("nothing to hold: the objects found are ${objects.keys.sorted()}", objects.size >= MIN_OBJECTS)
        val problems = problems(objects, zigExports(zigSource()))
        assertTrue("the signatures that differ:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun theObjectsAreFound() {
        val objects = kotlinObjects()
        // A reader that finds none, or fewer than are written today, has lost its way and must not pass.
        assertTrue("the objects found: ${objects.keys.sorted()}", objects.size >= MIN_OBJECTS)
        // The eight that had no test of their own (#623, #419), among the ten that had.
        val seven = mapOf(
            "GlobalTabsNative" to 5, "KeyBoostNative" to 2, "KeyFeelNative" to 1, "RemoteIconNative" to 8,
            "ReorderNative" to 9, "SidebarNative" to 2, "SshNative" to 11, "TailnetNative" to 7,
        )
        for ((name, count) in seven) assertEquals("$name: its external funs are read", count, objects.getValue(name).size)
        for (name in listOf("FloatMoveNative", "KeyLayoutNative", "ShortcutNative", "ServerVersionNative", "RailNative")) {
            assertTrue("$name is found", objects.containsKey(name))
        }
        // The source's generics and nullability read as the JNI types.
        assertEquals(listOf("jfloatArray" to "tops", "jfloatArray" to "heights").map { it.second to it.first }, objects.getValue("ReorderNative").getValue("slot").params.take(2))
        assertEquals("jobjectArray", objects.getValue("SshNative").getValue("decryptKey").params.last().second)
        assertEquals("void", objects.getValue("TailnetNative").getValue("stop").returns)
        assertEquals("jstring", objects.getValue("TailnetNative").getValue("lockStatusJson").returns)
        assertEquals(emptyList<Pair<String, String>>(), objects.getValue("TailnetNative").getValue("lockStatusJson").params)
    }

    @Test fun noExternalFunIsOutsideTheHeldObjects() {
        // The objects are found by their `*Native` name, and `VeloCore` by its own: an `external fun` in an object
        // named otherwise would go unread, and the failure names it.
        assertTrue(
            "an object with external funs that is neither a `*Native` nor `VeloCore`: ${otherExternalFuns().keys}",
            otherExternalFuns().isEmpty(),
        )
    }

    @Test fun everyHeldObjectIsExportedByTheLibrarysVersionScript() {
        // A prefix the version script omits leaves the object's exports local symbols of libvelocore.so: ART looks
        // the name up, finds nothing, and the first call kills the app (`UnsatisfiedLinkError`, #524, where
        // `EndPullNative` shipped so). `EndPullNative` by name, as `ShortcutNativeSignatureTest` and
        // `PaneOpenNativeSignatureTest` hold their own; then every object the sources hold, so the next new
        // object cannot ship unexported either.
        val build = buildScript()
        assertTrue(
            "the version script does not export EndPullNative: a call would die with an UnsatisfiedLinkError (#524)",
            build.contains("Java_io_github_yhzion_velo_EndPullNative_*;"),
        )
        val missing = (kotlinObjects().keys + VELO_CORE).filter { obj ->
            !build.contains("Java_io_github_yhzion_velo_${if (obj == VELO_CORE) "core_" else ""}${obj}_*;")
        }
        assertTrue("objects the version script does not export: $missing", missing.isEmpty())
    }

    @Test fun everyExportedObjectHasItsKeepRule() {
        // R8 shrinks the dex, but ART builds an entry point's `Java_…` symbol from the class's and the method's
        // names and looks that symbol up in `libvelocore.so` (there is no `RegisterNatives`: `JNI_OnLoad` registers
        // nothing). If R8 renames a class or a method, the symbol ART looks for is not there and the first call
        // dies, so every object needs its keep rule in `proguard-rules.pro`, whatever the build's default rules
        // happen to keep today (#816, where four objects had none and survived by luck). The names are the sources',
        // so the next object written without a rule fails here the day it is written; that the version script
        // exports every one of them is `everyHeldObjectIsExportedByTheLibrarysVersionScript`'s hold above.
        val keep = proguardRules()
        val counts = (kotlinObjects().keys + VELO_CORE).associateWith { obj ->
            Regex(Regex.escape(keepRule(obj))).findAll(keep).count()
        }
        val missing = counts.filterValues { it == 0 }.keys
        val doubled = counts.filterValues { it > 1 }.keys
        assertTrue(
            if (missing.isEmpty()) "objects without their keep rule: none"
            else "objects without their keep rule in proguard-rules.pro: $missing; the test holds the exact three " +
                "lines of\n${keepRule(missing.first())}\n" +
                "(a one-line `{ native <methods>; }`, tabs or CRLF are shapes R8 accepts too — write these three)",
            missing.isEmpty(),
        )
        assertTrue("objects whose keep rule is written more than once: $doubled", doubled.isEmpty())
    }

    @Test fun theReaderHoldsWhatItReads() {
        // A fixture, so the checks above are known to be able to fail.
        val zig = """
            export fn Java_io_github_yhzion_velo_FooNative_one(_: Env, _: c.jclass, a: c.jint, b: c.jboolean) callconv(.c) c.jfloat {
            export fn Java_io_github_yhzion_velo_FooNative_two(
                _: Env,
                _: c.jclass,
            ) callconv(.c) void {
        """.trimIndent()
        val exports = zigExports(zig)
        assertEquals(setOf("FooNative"), exports.keys)
        assertEquals(Signature(listOf("a" to "jint", "b" to "jboolean"), "jfloat"), exports.getValue("FooNative").getValue("one"))
        assertEquals(Signature(emptyList(), "void"), exports.getValue("FooNative").getValue("two"))

        fun kotlin(vararg funs: Pair<String, Signature>) = mapOf("FooNative" to funs.toMap())
        val one = Signature(listOf("a" to "jint", "b" to "jboolean"), "jfloat")
        val two = Signature(emptyList(), "void")
        assertEquals(emptyList<String>(), problems(kotlin("one" to one, "two" to two), exports))
        // Two parameter types swapped, a name changed, a return changed, an export dropped, an export added.
        val swapped = one.copy(params = listOf("a" to "jboolean", "b" to "jint"))
        assertEquals(1, problems(kotlin("one" to swapped, "two" to two), exports).size)
        val renamed = one.copy(params = listOf("b" to "jint", "a" to "jboolean"))
        assertEquals(1, problems(kotlin("one" to renamed, "two" to two), exports).size)
        assertEquals(1, problems(kotlin("one" to one.copy(returns = "jint"), "two" to two), exports).size)
        assertEquals(1, problems(kotlin("one" to one, "two" to two, "three" to two), exports).size)
        assertEquals(1, problems(kotlin("one" to one), exports).size)

        // An export written out with `//` or `///` is none; one in a shape the pattern cannot read is not passed by.
        val commented = zigExports(
            """
            // export fn Java_io_github_yhzion_velo_FooNative_one(_: Env, _: c.jclass) callconv(.c) void {
            /// export fn Java_io_github_yhzion_velo_FooNative_two(_: Env, _: c.jclass) callconv(.c) void {
            export fn Java_io_github_yhzion_velo_FooNative_three(_: Env, _: c.jclass) callconv(.c) void {
            """.trimIndent(),
        )
        assertEquals(setOf("three"), commented.getValue("FooNative").keys)
        val unread = runCatching { zigExports("export fn Java_io_github_yhzion_velo_FooNative_odd(_: Env, _: c.jclass) callconv(.c) !void {") }
        assertTrue("an export in a shape the pattern does not read fails", unread.isFailure)
        // An export of an object with no external funs is a problem; `VeloCore`'s are read under its own name.
        val stray = zigExports(
            """
            export fn Java_io_github_yhzion_velo_BarNative_x(_: Env, _: c.jclass) callconv(.c) void {
            export fn Java_io_github_yhzion_velo_core_VeloCore_start(env: Env, _: c.jclass, core: c.jlong) callconv(.c) void {
            """.trimIndent(),
        )
        assertEquals(setOf("BarNative", "VeloCore"), stray.keys)
        assertEquals(2, problems(kotlin("one" to one, "two" to two), exports + stray).size)
        // `VeloCore.start` matches by name, the parameter types and names in order, and the return:
        // the Kotlin `core: Long` is the export's `core: c.jlong`, and a parameter its export spells
        // otherwise is a problem, as for a `*Native`.
        val core = mapOf("VeloCore" to mapOf("start" to Signature(listOf("core" to "jlong"), "void")))
        assertEquals(
            listOf("BarNative: export fns ([x]) and no object with external funs"),
            problems(kotlin("one" to one, "two" to two) + core, exports + stray),
        )
        assertEquals(
            2,
            problems(
                kotlin("one" to one, "two" to two) + mapOf("VeloCore" to mapOf("start" to Signature(listOf("handle" to "jlong"), "void"))),
                exports + stray,
            ).size,
        )

        // A shape of `external fun` the pattern cannot read fails the file it is in, in any spacing.
        fun read(source: String) = runCatching { readKotlin("Fixture.kt", source, mutableMapOf(), mutableMapOf()) }
        val head = "package io.github.yhzion.velo\n\nobject FooNative {\n"
        assertTrue(read(head + "    @JvmStatic external fun ok(a: Int): Int\n}").isSuccess)
        assertTrue(read(head + "    @JvmStatic external  fun   spaced(a: Int): Int\n}").isSuccess)
        assertTrue(read(head + "    @JvmStatic external fun <T> generic(a: T): Int\n}").isFailure)
        assertTrue(read(head + "    // external fun commented(a: Int): Int\n    @JvmStatic external fun ok(a: Int): Int\n}").isSuccess)
        assertTrue(read("package io.github.yhzion.velo\n\nexternal fun top(a: Int): Int\n\nobject FooNative {\n    external fun ok()\n}").isFailure)
    }

    private fun problems(kotlin: Map<String, Map<String, Signature>>, zig: Map<String, Map<String, Signature>>): List<String> {
        val problems = mutableListOf<String>()
        for (obj in (zig.keys - kotlin.keys).sorted()) problems += "$obj: export fns (${zig.getValue(obj).keys.sorted()}) and no object with external funs"
        for ((obj, funs) in kotlin) {
            val exported = zig[obj].orEmpty()
            for (name in (funs.keys - exported.keys).sorted()) problems += "$obj.$name: no export fn"
            for (name in (exported.keys - funs.keys).sorted()) problems += "$obj.$name: an export fn with no external fun"
            for ((name, k) in funs) {
                val z = exported[name] ?: continue
                val where = "$obj.$name"
                if (z.params.map { it.second } != k.params.map { it.second }) {
                    problems += "$where: the parameter types in order, zig ${z.params.map { it.second }} kotlin ${k.params.map { it.second }}"
                }
                if (z.returns != k.returns) problems += "$where: the return type, zig ${z.returns} kotlin ${k.returns}"
                val zigNames = z.params.map { it.first }
                val kotlinNames = k.params.map { RENAMED["$where.${it.first}"] ?: snakeCase(it.first) }
                if (zigNames != kotlinNames) problems += "$where: the parameter names in order, zig $zigNames kotlin $kotlinNames"
            }
        }
        return problems
    }

    /** Each held object (a `*Native`, or `VeloCore`) found in the app's sources, with its `external fun`s by name. */
    private fun kotlinObjects() = scan().first.filterValues { it.isNotEmpty() }

    /** The `external fun`s of every object, class or interface not named `*Native` or `VeloCore`, counted by its name. */
    private fun otherExternalFuns() = scan().second

    /**
     * Every `external fun` in the app's sources goes to the declaration that holds it: a `*Native` object or
     * `VeloCore` gets its signatures read, any other is counted, so that none is passed by unseen.
     */
    private fun scan(): Pair<Map<String, Map<String, Signature>>, Map<String, Int>> {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val objects = mutableMapOf<String, MutableMap<String, Signature>>()
        val others = mutableMapOf<String, Int>()
        for (file in dir.walkTopDown().filter { it.isFile && it.extension == "kt" }) readKotlin(file.name, file.readText(), objects, others)
        return objects to others
    }

    private fun readKotlin(fileName: String, source: String, objects: MutableMap<String, MutableMap<String, Signature>>, others: MutableMap<String, Int>) {
        val text = source.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        val declared = Regex("""\bexternal\s+fun\b""").findAll(text).count()
        if (declared == 0) return
        var read = 0
        val pkg = Regex("""(?m)^package ([\w.]+)""").find(text)?.groupValues?.get(1)
        val starts = Regex("""(?m)^(?:internal |private )?(?:object|class|interface) (\w+)""").findAll(text).toList()
        assertTrue("$fileName: its external funs are in a declaration", starts.isNotEmpty())
        for ((i, start) in starts.withIndex()) {
            val name = start.groupValues[1]
            val body = text.substring(start.range.last, starts.getOrNull(i + 1)?.range?.first ?: text.length)
            val found = Regex("""\bexternal\s+fun\s+(\w+)\(([^)]*)\)(?:\s*:\s*([\w<>?]+))?""").findAll(body).toList()
            read += found.size
            if (found.isEmpty()) continue
            if (!name.endsWith("Native") && name != VELO_CORE) {
                others[name] = (others[name] ?: 0) + found.size
                continue
            }
            // The exports spell the package in the JNI name: `io.github.yhzion.velo` for a `*Native`,
            // `io.github.yhzion.velo.core` for `VeloCore`.
            assertEquals("$fileName: $name is in the package its exports name", if (name == VELO_CORE) VELO_CORE_PACKAGE else PACKAGE, pkg)
            val funs = objects.getOrPut(name) { mutableMapOf() }
            for (m in found) {
                val params = m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map {
                    it.substringBefore(':').trim() to jniType(it.substringAfter(':').trim())
                }
                val returns = m.groupValues[3].ifEmpty { "Unit" }
                assertTrue("$name.${m.groupValues[1]} is declared once", funs.put(m.groupValues[1], Signature(params, jniType(returns))) == null)
            }
        }
        // A shape the pattern does not read (`external fun <T> f()`, one before any declaration) would drop out unseen.
        assertEquals("$fileName: every external fun is read", declared, read)
    }

    private fun zigExports(source: String): Map<String, Map<String, Signature>> {
        // An export written out with `//` is no export: only the lines that are code are read.
        val text = source.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        val objects = mutableMapOf<String, MutableMap<String, Signature>>()
        val export = Regex("""export fn $EXPORT_PREFIX(\w+?)_(\w+)\(([^)]*)\)\s*callconv\(\.c\)\s*([\w.]+)""")
        val matches = export.findAll(text).toList()
        // An export in a shape the pattern does not read would drop out unseen: each one is counted apart from it.
        assertEquals("every export fn is read", Regex("""export\s+fn\s+$EXPORT_PREFIX""").findAll(text).count(), matches.size)
        for (m in matches) {
            // `VeloCore`'s exports carry its package in the JNI name (`..._core_VeloCore_<fun>`); a `*Native`
            // object lives in `io.github.yhzion.velo` and the first part is the object's own name.
            val obj = if (m.groupValues[1] == "core" && m.groupValues[2].startsWith("VeloCore_")) VELO_CORE else m.groupValues[1]
            val name = if (obj == VELO_CORE) m.groupValues[2].removePrefix("VeloCore_") else m.groupValues[2]
            val params = m.groupValues[3].split(',').map(String::trim).filter(String::isNotEmpty).map {
                it.substringBefore(':').trim() to it.substringAfter(':').trim().removePrefix("c.")
            }
            assertTrue("$obj.$name takes the JNIEnv and the class first", params.size >= 2)
            // The rail's file leaves the two it never reads as `Unused`; an `object` is static, so the second is the class.
            assertTrue("$obj.$name: the JNIEnv, not ${params[0].second}", params[0].second in listOf("Env", "Unused"))
            assertTrue("$obj.$name: the class, not ${params[1].second}", params[1].second in listOf("jclass", "Unused"))
            val funs = objects.getOrPut(obj) { mutableMapOf() }
            assertTrue("$obj.$name is exported once", funs.put(name, Signature(params.drop(2), m.groupValues[4].removePrefix("c."))) == null)
        }
        return objects
    }

    /** The JNI type a Kotlin type crosses as, spelled as jni.h spells it. */
    private fun jniType(type: String): String {
        val base = type.removeSuffix("?")
        val boxed = type.endsWith("?")
        return when {
            base == "Unit" -> "void"
            base in PRIMITIVES -> if (boxed) "jobject" else PRIMITIVES.getValue(base)
            base == "String" -> "jstring"
            base == "IntArray" -> "jintArray"
            base == "FloatArray" -> "jfloatArray"
            base == "LongArray" -> "jlongArray"
            base == "ByteArray" -> "jbyteArray"
            base.startsWith("Array<") -> "jobjectArray"
            // Any other class (a listener, say) crosses as an object.
            else -> "jobject"
        }
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    /** Both export files: `jni_rail.zig` holds the rail's, the rest are in `jni.zig`. */
    private fun zigSource() = listOf(
        "../native/src/jni.zig" to "native/src/jni.zig",
        "../native/src/jni_rail.zig" to "native/src/jni_rail.zig",
    ).joinToString("\n") { (fromApp, fromRoot) -> listOf(File(fromApp), File(fromRoot)).first { it.isFile }.readText() }

    /** The library's build: its version script names every prefix the .so exports. */
    private fun buildScript() = listOf(File("../native/build.zig"), File("native/build.zig")).first { it.isFile }.readText()

    /** The app's ProGuard rules: the names the library looks up survive R8 by them. */
    private fun proguardRules() = listOf(File("proguard-rules.pro"), File("app/proguard-rules.pro")).first { it.isFile }.readText()

    /** The keep rule of one object, as `proguard-rules.pro` writes it. */
    private fun keepRule(obj: String) =
        "-keepclasseswithmembernames,includedescriptorclasses class ${if (obj == VELO_CORE) VELO_CORE_PACKAGE else PACKAGE}.$obj {\n    native <methods>;\n}"

    private companion object {
        /** The ten that had a test of their own (#545 to #620), the eight that had none (#623, #419) and `VeloCore` (#305). */
        const val MIN_OBJECTS = 19
        const val PACKAGE = "io.github.yhzion.velo"
        const val VELO_CORE = "VeloCore"
        const val VELO_CORE_PACKAGE = "io.github.yhzion.velo.core"
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_"
        val PRIMITIVES = mapOf("Int" to "jint", "Long" to "jlong", "Float" to "jfloat", "Double" to "jdouble", "Boolean" to "jboolean")

        /** Kotlin parameter names the export spells another way (`<Object>.<fun>.<name>` to the zig name). */
        val RENAMED = mapOf("GlobalTabsNative.order.json" to "input")
    }
}
