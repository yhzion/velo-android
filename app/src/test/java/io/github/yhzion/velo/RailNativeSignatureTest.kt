package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Each `external fun` of [RailNative] against its `Java_io_github_yhzion_velo_RailNative_*` `export fn` in the core
 * (`native/src/jni_rail.zig`, `native/src/jni.zig`). JNI passes the values by position alone, so a parameter out of
 * place on either side reads another's value with no error. The types come from the compiled class (reading it loads no
 * library: the class is not initialised), the names from `RailNative.kt`'s source. `zig build test` checks the Zig
 * function reads each argument from its own place; this test checks the Kotlin declaration puts it there.
 */
class RailNativeSignatureTest {
    /** One side's parameters, in order, and what it gives back. */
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
        // The parsers below find all of them, the 13 values of tapStep among them, and miss none of either file.
        val kotlin = kotlinExternals()
        assertEquals(14, kotlin.size)
        assertEquals(13, kotlin.getValue("tapStep").params.size)
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}""")
        assertEquals(exports.findAll(zigSource()).count(), zigExports().size)
    }

    /** `RailNative`'s native methods: JNI types from the compiled class, names from the source, by function name. */
    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/RailNative.kt", "app/src/main/java/io/github/yhzion/velo/RailNative.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = RailNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
        assertEquals("each native method is declared once in the source", methods.map { it.name }.sorted(), names.keys.sorted())
        return methods.associate { m ->
            val paramNames = names.getValue(m.name)
            assertEquals("${m.name}: the source's parameters", m.parameterTypes.size, paramNames.size)
            m.name to Signature(paramNames.zip(m.parameterTypes.map(::jniType)), jniType(m.returnType))
        }
    }

    /** The core's exported RailNative functions, past the two JNI parameters (`JNIEnv*`, `jclass`), by function name. */
    private fun zigExports(): Map<String, Signature> {
        return Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}(\w+)\(([^)]*)\)\s*callconv\(\.c\)\s*([\w.]+)""").findAll(zigSource()).associate { m ->
            val params = m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map {
                it.substringBefore(':').trim() to it.substringAfter(':').trim().removePrefix("c.")
            }
            assertTrue("${m.groupValues[1]} takes the JNIEnv and the class first", params.size >= 2)
            m.groupValues[1] to Signature(params.drop(2), m.groupValues[3].removePrefix("c."))
        }
    }

    /** The JNI type a JVM type crosses as, spelled as the core spells it. */
    private fun jniType(type: Class<*>) = when (type) {
        Int::class.javaPrimitiveType -> "jint"
        Long::class.javaPrimitiveType -> "jlong"
        Float::class.javaPrimitiveType -> "jfloat"
        Boolean::class.javaPrimitiveType -> "jboolean"
        Void.TYPE -> "void"
        else -> "jobject"
    }

    /** A Kotlin parameter's name as the core spells it: `doubleTapSlopPx` is `double_tap_slop_px`. */
    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    /** The two Zig files that export RailNative's functions. */
    private fun zigSource() =
        source("../native/src/jni_rail.zig", "native/src/jni_rail.zig") + "\n" + source("../native/src/jni.zig", "native/src/jni.zig")

    /** A file from the app module's directory (Gradle's) or the repository's. */
    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_RailNative_"
    }
}
