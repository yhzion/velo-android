package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Each `external fun` of [TypingFeelNative] against its `Java_io_github_yhzion_velo_TypingFeelNative_*` `export fn` in
 * the core (`native/src/jni.zig`), as [KeySoundNativeSignatureTest] does for the key sounds: JNI passes the values by
 * position alone, so Key sounds and the slow output out of place would read each other's value with no error, and no
 * other test crosses this boundary (a JVM test asks a fake's rules). The types come from the compiled class (reading
 * it loads no library), the names from `TypingFeelNative.kt`'s source.
 */
class TypingFeelNativeSignatureTest {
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
        assertEquals(setOf("group", "tap", "tapMillis"), kotlin.keys)
        // The group's four facts in the core's order, the slow output last.
        assertEquals(listOf("haptics", "keySounds", "ringerMode", "outputSlow"), kotlin.getValue("group").names)
        assertEquals(listOf("jboolean", "jboolean", "jint", "jboolean"), kotlin.getValue("group").types)
        assertEquals(5, kotlin.getValue("tap").params.size)
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}""")
        assertEquals(exports.findAll(zigSource()).count(), zigExports().size)
    }

    @Test fun eachExportHandsItsArgumentsOnInTheOrderTheRulesTakeThem() {
        // The exports are thin: what they pass on is read here, since a JVM test cannot call them.
        val zig = zigSource()
        assertTrue(zig.contains("return typing_feel.groupCodes(haptics != 0, key_sounds != 0, ringer_mode, output_slow != 0);"))
        assertTrue(zig.contains("typing_feel.tapCodes(change, on != 0, haptics != 0, key_sounds != 0, tab_held != 0)"))
        val rules = source("../native/src/input/TypingFeel.zig", "native/src/input/TypingFeel.zig")
        assertTrue(rules.contains("pub fn groupCodes(haptics: bool, key_sounds: bool, ringer_mode: i32, output_slow: bool) i32"))
        assertTrue(rules.contains("pub fn tapCodes(change: i32, on: bool, haptics: bool, key_sounds: bool, tab_held: bool) bool"))
    }

    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/TypingFeelNative.kt", "app/src/main/java/io/github/yhzion/velo/TypingFeelNative.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = TypingFeelNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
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
        Boolean::class.javaPrimitiveType -> "jboolean"
        else -> "unexpected ${type.name}"
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    private fun zigSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_TypingFeelNative_"
    }
}
