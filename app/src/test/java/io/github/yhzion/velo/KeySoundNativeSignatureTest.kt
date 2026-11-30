package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Each `external fun` of [KeySoundNative] against its `Java_io_github_yhzion_velo_KeySoundNative_*` `export fn` in the
 * core (`native/src/jni.zig`), as [RailNativeSignatureTest] does for the rail: JNI passes the values by position alone,
 * so a bar position and an elapsed time out of place would read each other's value with no error. The types come from
 * the compiled class (reading it loads no library), the names from `KeySoundNative.kt`'s source.
 *
 * And the codes that cross: each [KeyVoice] against the core's `Voice` (`native/src/audio/KeySynth.zig`), the states
 * and the report's indexes against `native/src/audio/KeyStream.zig`.
 */
class KeySoundNativeSignatureTest {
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
        assertEquals(8, kotlin.size)
        assertEquals(3, kotlin.getValue("repeatTick").params.size)
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}""")
        assertEquals(exports.findAll(zigSource()).count(), zigExports().size)
    }

    @Test fun eachKeyVoiceHasTheCodeOfTheCoresVoice() {
        // `    base = 0,` and the rest, inside `pub const Voice = enum(u8) {`.
        val body = source("../native/src/audio/KeySynth.zig", "native/src/audio/KeySynth.zig")
            .substringAfter("pub const Voice = enum(u8) {").substringBefore("pub const all")
        val core = Regex("""^\s*(\w+) = (\d+),""", RegexOption.MULTILINE).findAll(body).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals("the core's voices", 11, core.size)
        val names = mapOf(
            KeyVoice.Base to "base", KeyVoice.Navigation to "nav", KeyVoice.Escape to "esc", KeyVoice.ModifierDown to "mod_down",
            KeyVoice.ModifierLatch to "mod_latch", KeyVoice.ModifierUnlatch to "mod_unlatch", KeyVoice.Space to "space",
            KeyVoice.Enter to "enter", KeyVoice.Release to "release",
        )
        assertEquals("every KeyVoice is named here", KeyVoice.entries.toSet(), names.keys)
        for ((voice, name) in names) assertEquals("$voice is the core's $name", core.getValue(name), voice.code)
        // The two the app never asks for by code: the core picks between them for a repeat tick.
        assertEquals(setOf("tick_a", "tick_b"), core.keys - names.values.toSet())
    }

    @Test fun theStatesAndTheReportsIndexesAreTheCores() {
        val stream = source("../native/src/audio/KeyStream.zig", "native/src/audio/KeyStream.zig")
        val states = stream.substringAfter("pub const State = enum(u8) {").substringBefore("};")
        val codes = Regex("""^\s*(\w+) = (\d+),""", RegexOption.MULTILINE).findAll(states).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(mapOf("closed" to KeySoundNative.STATE_CLOSED, "open" to KeySoundNative.STATE_OPEN, "failed" to KeySoundNative.STATE_FAILED), codes)

        // The report crosses as its fields in order.
        val fields = Regex("""^\s{4}(\w+): (?:State|i32) = """, RegexOption.MULTILINE)
            .findAll(stream.substringAfter("pub const Report = struct {").substringBefore("pub const int_count")).map { it.groupValues[1] }.toList()
        val indexes = listOf(
            "state" to KeySoundNative.REPORT_STATE, "sample_rate" to KeySoundNative.REPORT_SAMPLE_RATE, "channels" to KeySoundNative.REPORT_CHANNELS,
            "frames_per_burst" to KeySoundNative.REPORT_FRAMES_PER_BURST, "buffer_frames" to KeySoundNative.REPORT_BUFFER_FRAMES,
            "buffer_capacity_frames" to KeySoundNative.REPORT_BUFFER_CAPACITY_FRAMES, "performance_mode" to KeySoundNative.REPORT_PERFORMANCE_MODE,
            "xruns" to KeySoundNative.REPORT_XRUNS, "latency_us" to KeySoundNative.REPORT_LATENCY_MICROS,
        )
        assertEquals(fields, indexes.map { it.first })
        assertEquals(fields.indices.toList(), indexes.map { it.second })
        assertTrue(Regex("""pub const no_latency: i32 = ${KeySoundNative.NO_LATENCY};""").containsMatchIn(stream))

        val gate = source("../native/src/audio/KeyGate.zig", "native/src/audio/KeyGate.zig")
        assertTrue(Regex("""pub const ringer_unknown: i32 = ${KeySoundNative.RINGER_UNKNOWN};""").containsMatchIn(gate))
        assertTrue(Regex("""pub const ringer_normal: i32 = ${android.media.AudioManager.RINGER_MODE_NORMAL};""").containsMatchIn(gate))
    }

    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/KeySoundNative.kt", "app/src/main/java/io/github/yhzion/velo/KeySoundNative.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = KeySoundNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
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
        Float::class.javaPrimitiveType -> "jfloat"
        Boolean::class.javaPrimitiveType -> "jboolean"
        Void.TYPE -> "void"
        IntArray::class.java -> "jintArray"
        else -> "unexpected ${type.name}"
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    private fun zigSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_KeySoundNative_"
    }
}
