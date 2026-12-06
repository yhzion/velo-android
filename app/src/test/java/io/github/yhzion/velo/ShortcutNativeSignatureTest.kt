package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Each `external fun` of [ShortcutNative] against its `Java_io_github_yhzion_velo_ShortcutNative_*` `export fn` in the
 * core (`native/src/jni.zig`), as [KeyStrokeNativeSignatureTest] does for the key strokes (#545). JNI passes the values
 * by position alone: a session id where the remote's goes would make every address wrong with no error, and no other
 * JVM test crosses this boundary (a JVM test asks a fake's rules). The types come from the compiled class (reading it
 * loads no library), the names from `ShortcutNative.kt`'s source.
 */
class ShortcutNativeSignatureTest {
    private data class Signature(val params: List<Pair<String, String>>, val returns: String) {
        val types get() = params.map { it.second }
        val names get() = params.map { it.first }
    }

    @Test fun eachExternalFunTakesAndGivesWhatItsExportedZigFunctionDoes() {
        val zig = zigExports()
        val kotlin = kotlinExternals()
        assertEquals("the same functions on both sides", zig.keys.sorted(), kotlin.keys.sorted())
        for ((name, k) in kotlin) {
            val z = zig.getValue(name)
            assertEquals("$name: the parameter types in order", z.types, k.types)
            assertEquals("$name: the return type", z.returns, k.returns)
            assertEquals("$name: the parameter names in order", z.names, k.names.map(::snakeCase))
        }
    }

    @Test fun everyFunctionIsRead() {
        val kotlin = kotlinExternals()
        assertEquals(setOf("address", "newTabAddress", "parse", "open", "lateMs"), kotlin.keys)
        assertEquals(listOf("remote", "session", "tab"), kotlin.getValue("address").names)
        assertEquals(listOf("remote", "session"), kotlin.getValue("newTabAddress").names)
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}""")
        assertEquals(exports.findAll(zigSource()).count(), zigExports().size)
    }

    @Test fun eachExportHandsItsArgumentsOnInTheOrderTheRuleTakesThem() {
        // The exports are thin: what they pass on is read here, since a JVM test cannot call them.
        val zig = zigSource()
        assertTrue(zig.contains("shortcut.address(gpa, .{ .remote = r, .session = s, .tab = t })"))
        assertTrue(zig.contains("shortcut.address(gpa, .{ .remote = r, .session = s, .new_tab = true })"))
        assertTrue(zig.contains("const target = shortcut.parse(text) orelse return null;"))
        assertTrue(zig.contains("shortcut.open(gpa, text)"))
        assertTrue(zig.contains("return @intCast(shortcut.late_ms);"))
        val rule = source("../native/src/rex/Shortcut.zig", "native/src/rex/Shortcut.zig")
        // The target the address names crosses with the field names ShortcutTarget reads (#671 adds new_tab).
        val target = Regex("""pub const Target = struct \{(.*?)\n\};""", RegexOption.DOT_MATCHES_ALL).find(rule)!!.groupValues[1]
        assertEquals(listOf("remote: []const u8", "session: ?[]const u8 = null", "tab: ?[]const u8 = null", "new_tab: bool = false"),
            Regex("""^ {4}(\w+: [^\n]*),$""", RegexOption.MULTILINE).findAll(target).map { it.groupValues[1] }.toList())
        // The library exports this class's functions.
        val build = source("../native/build.zig", "native/build.zig")
        assertTrue(build.contains("Java_io_github_yhzion_velo_ShortcutNative_*;"))
    }

    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/ShortcutNative.kt", "app/src/main/java/io/github/yhzion/velo/ShortcutNative.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = ShortcutNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
        assertEquals("each native method is declared once in the source", methods.map { it.name }.sorted(), names.keys.sorted())
        return methods.associate { m ->
            val paramNames = names.getValue(m.name)
            assertEquals("${m.name}: the source's parameters", m.parameterTypes.size, paramNames.size)
            m.name to Signature(paramNames.zip(m.parameterTypes.map(::jniType)), jniType(m.returnType))
        }
    }

    private fun zigExports(): Map<String, Signature> =
        Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}(\w+)\(([^)]*)\)\s*callconv\(\.c\)\s*([\w.]+)""").findAll(zigSource()).associate { m ->
            val params = m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map {
                it.substringBefore(':').trim() to it.substringAfter(':').trim().removePrefix("c.")
            }
            assertTrue("${m.groupValues[1]} takes the JNIEnv and the class first", params.size >= 2)
            m.groupValues[1] to Signature(params.drop(2), m.groupValues[3].removePrefix("c."))
        }

    /** The JNI type a JVM type crosses as, spelled as jni.h spells it. */
    private fun jniType(type: Class<*>) = when (type) {
        Int::class.javaPrimitiveType -> "jint"
        String::class.java -> "jstring"
        else -> "unexpected ${type.name}"
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    private fun zigSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_ShortcutNative_"
    }
}
