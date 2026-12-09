package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Each `external fun` of [KeyStrokeNative] against its `Java_io_github_yhzion_velo_KeyStrokeNative_*` `export fn` in the
 * core (`native/src/jni.zig`), as [KeySoundNativeSignatureTest] does for the key sounds. JNI passes the values by
 * position alone: a moment's time and its frame's out of place would plan every press wrong with no error, and no other
 * test crosses this boundary (a JVM test asks a fake's rules). The types come from the compiled class (reading it loads
 * no library), the names from `KeyStrokeNative.kt`'s source.
 */
class KeyStrokeNativeSignatureTest {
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
        assertEquals(setOf("step", "aligns", "onset"), kotlin.keys)
        assertEquals(listOf("device", "barSurface", "shown", "now", "at", "repeatIndex", "framePeriod"), kotlin.getValue("onset").names)
        assertEquals(listOf("jstring", "jboolean", "jint", "jlong", "jlong", "jint", "jlong"), kotlin.getValue("onset").types)
        assertEquals("jlongArray", kotlin.getValue("onset").returns)
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}""")
        assertEquals(exports.findAll(zigSource()).count(), zigExports().size)
    }

    @Test fun eachExportHandsItsArgumentsOnInTheOrderTheRuleTakesThem() {
        // The exports are thin: what they pass on is read here, since a JVM test cannot call them.
        val zig = zigSource()
        assertTrue(zig.contains("key_onset.planCodes(text, bar_surface != 0, shown, now, at, repeat_index, frame_period)"))
        assertTrue(zig.contains("key_onset.delaysOf(text) != null"))
        val rule = source("../native/src/input/KeyOnset.zig", "native/src/input/KeyOnset.zig")
        assertTrue(rule.contains("pub fn planCodes(device: []const u8, bar_surface: bool, shown: i32, now: i64, at: i64, repeat_index: i32, frame_period: i64) ?[plan_len]i64"))
        // KeyShown's codes are the core's Shown's.
        val shown = Regex("""pub const Shown = enum\(u8\) \{(.*?)\n\};""", RegexOption.DOT_MATCHES_ALL).find(rule)!!.groupValues[1]
        val codes = Regex("""^\s*(\w+) = (\d+),""", RegexOption.MULTILINE).findAll(shown).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(io.github.yhzion.velo.ui.KeyShown.entries.associate { it.name.lowercase() to it.code }, codes)
        // The plan crosses as three numbers in the order KeyOnset.unpack reads them.
        assertTrue(rule.contains("return .{ p.onset, p.haptic, p.sound };"))
        assertTrue(rule.contains("pub const plan_len = 3;"))
    }

    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/KeyStrokeNative.kt", "app/src/main/java/io/github/yhzion/velo/KeyStrokeNative.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = KeyStrokeNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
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
        Long::class.javaPrimitiveType -> "jlong"
        Boolean::class.javaPrimitiveType -> "jboolean"
        LongArray::class.java -> "jlongArray"
        String::class.java -> "jstring"
        else -> "unexpected ${type.name}"
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    private fun zigSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_KeyStrokeNative_"
    }
}
