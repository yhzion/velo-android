package io.github.yhzion.velo

import io.github.yhzion.velo.core.VeloCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * The SSH question poll's functions of [VeloCore] against their `Java_io_github_yhzion_velo_core_VeloCore_*` `export fn`
 * in the core (`native/src/jni.zig`), and the values [SshPollWire] writes against the ones the rule reads
 * (`SshQuestionPoll.wire` in `native/src/rex/SshQuestionPoll.zig`, #580). JNI passes the values by position alone, and
 * a bit the two sides read apart would make the poll wrong with no error; no other JVM test crosses this boundary
 * (a JVM test asks [io.github.yhzion.velo.fidelity.ShadowVeloCore]). The types come from the compiled class (reading
 * it loads no library), the names from the sources.
 */
class SshQuestionPollSignatureTest {
    private data class Signature(val params: List<Pair<String, String>>, val returns: String) {
        val types get() = params.map { it.second }
        val names get() = params.map { it.first }
    }

    @Test fun eachExternalFunTakesAndGivesWhatItsExportedZigFunctionDoes() {
        val zig = zigExports()
        val kotlin = kotlinExternals()
        assertEquals("the same functions on both sides", RULES.sorted(), zig.keys.sorted())
        assertEquals(RULES.sorted(), kotlin.keys.sorted())
        for ((name, k) in kotlin) {
            val z = zig.getValue(name)
            assertEquals("$name: the parameter types in order", z.types, k.types)
            assertEquals("$name: the return type", z.returns, k.returns)
            assertEquals("$name: the parameter names in order", z.names, k.names.map(::snakeCase))
        }
    }

    @Test fun eachExportHandsItsArgumentsOnInTheOrderTheRuleTakesThem() {
        // The exports are thin: what they pass on is read here, since a JVM test cannot call them.
        val zig = jniSource()
        assertTrue(zig.contains("poll.add(ssh_poll.wire.remote(b, s), now);"))
        assertTrue(zig.contains("return ssh_poll.wire.pollCode(poll.ms(asking != 0));"))
        assertTrue(zig.contains("ssh_poll.firstDialWaits(ssh_login != 0, node_starting != 0, ssh_ready != 0)"))
        assertTrue(zig.contains("ssh_poll.dialsWhenSshReady(ssh_login != 0, node_starting != 0)"))
        assertTrue(zig.contains("ssh_poll.wire.timeCode(ssh_poll.reconnectingSince(ssh_poll.wire.time(previous), ssh_poll.wire.status(status), now))"))
        // Each remote of the arrays is read, the bits from the first and the time from the second.
        assertTrue(zig.contains("GetIntArrayRegion.?(env, remotes, @intCast(at), @intCast(k), bits[0..k].ptr);"))
        assertTrue(zig.contains("GetLongArrayRegion.?(env, reconnecting_since, @intCast(at), @intCast(k), since[0..k].ptr);"))
        // The library exports VeloCore's functions, and R8 keeps them.
        assertTrue(source("../native/build.zig", "native/build.zig").contains("Java_io_github_yhzion_velo_core_VeloCore_*;"))
        assertTrue(source("proguard-rules.pro", "app/proguard-rules.pro")
            .contains("-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.core.VeloCore {\n    native <methods>;\n}"))
    }

    @Test fun aRemoteCrossesWithTheBitsTheRuleReads() {
        val rule = ruleSource()
        val bits = Regex("""pub const (\w+)_bit: i32 = 1 << (\d+);""").findAll(rule).associate { it.groupValues[1] to (1 shl it.groupValues[2].toInt()) }
        assertEquals(mapOf("ssh" to SshPollWire.SSH, "stopped" to SshPollWire.STOPPED, "waiting" to SshPollWire.WAITING), bits)
        assertTrue(rule.contains("pub const status_bits: i32 = 0b111;"))
        assertEquals(0, SshPollWire.SSH and 0b111)
        assertTrue(rule.contains("pub const no_time: i64 = ${SshPollWire.NO_TIME};"))
        assertTrue(rule.contains("pub const no_poll: i64 = ${SshPollWire.NO_POLL};"))
    }

    @Test fun eachStatusCrossesAsTheCodeTheRuleReads() {
        val body = ruleSource().substringAfter("pub const Status = enum(u3) {").substringBefore("};")
        val codes = Regex("""^\s*(\w+) = (\d+),""", RegexOption.MULTILINE).findAll(body).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(setOf("other", "idle", "connecting", "connected", "reconnecting"), codes.keys)
        for ((name, code) in codes) if (name != "other") assertEquals(name, code, SshPollWire.status(name))
        // The core's "error", and any status the rule does not name, read as other.
        val other = codes.getValue("other")
        assertEquals(other, SshPollWire.status("error"))
        assertEquals(other, SshPollWire.status("parked"))
        assertEquals(other, SshPollWire.status(""))
    }

    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/core/VeloCore.kt", "app/src/main/java/io/github/yhzion/velo/core/VeloCore.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).filter { it.groupValues[1] in RULES }.associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = VeloCore::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) && it.name in RULES }
        assertEquals("each rule is declared once in the source", methods.map { it.name }.sorted(), names.keys.sorted())
        return methods.associate { m ->
            val paramNames = names.getValue(m.name)
            assertEquals("${m.name}: the source's parameters", m.parameterTypes.size, paramNames.size)
            m.name to Signature(paramNames.zip(m.parameterTypes.map(::jniType)), jniType(m.returnType))
        }
    }

    private fun zigExports(): Map<String, Signature> =
        Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}(\w+)\(([^)]*)\)\s*callconv\(\.c\)\s*([\w.]+)""").findAll(jniSource())
            .filter { it.groupValues[1] in RULES }.associate { m ->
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
        IntArray::class.java -> "jintArray"
        LongArray::class.java -> "jlongArray"
        else -> "unexpected ${type.name}"
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    private fun jniSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun ruleSource() = source("../native/src/rex/SshQuestionPoll.zig", "native/src/rex/SshQuestionPoll.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_core_VeloCore_"
        val RULES = setOf("questionPollMs", "firstDialWaits", "dialsWhenSshReady", "reconnectingSince")
    }
}
