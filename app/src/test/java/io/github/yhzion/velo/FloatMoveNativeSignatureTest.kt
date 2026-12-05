package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Each `external fun` of [FloatMoveNative] against its `Java_io_github_yhzion_velo_FloatMoveNative_*` `export fn` in
 * the core (`native/src/jni.zig`), as [ShortcutNativeSignatureTest] does for the shortcuts (#567). JNI passes the
 * values by position alone: a size where the travel goes would move a floating pane wrongly with no error, and no
 * other JVM test crosses this boundary (a JVM test asks a fake's rules). The types come from the compiled class
 * (reading it loads no library), the names from `FloatMoveNative.kt`'s source.
 */
class FloatMoveNativeSignatureTest {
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
        assertEquals(setOf("gone", "drag", "place", "step", "settle", "floated", "torn", "give", "under"), kotlin.keys)
        assertEquals(listOf("was", "travel", "slop"), kotlin.getValue("gone").names)
        assertEquals(listOf("origin", "size", "travel", "extent", "reach", "went", "mirrored"), kotlin.getValue("drag").names)
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}""")
        assertEquals(exports.findAll(zigSource()).count(), zigExports().size)
    }

    @Test fun eachExportHandsItsArgumentsOnInTheOrderTheRuleTakesThem() {
        // The exports are thin: what they pass on is read here, since a JVM test cannot call them.
        val zig = zigSource()
        assertTrue(zig.contains("float_move.gone(was != 0, travel, slop)"))
        assertTrue(zig.contains("float_move.drag(origin, size, travel, extent, reach, went != 0, mirrored != 0)"))
        assertTrue(zig.contains("float_move.placeOnScreen(position, size, mirrored != 0) orelse return no_place;"))
        assertTrue(zig.contains("float_move.stepOnScreen(position, size, to_far != 0, mirrored != 0)"))
        assertTrue(zig.contains("float_move.settle(position, size)"))
        assertTrue(zig.contains("const no_place: c.jint = ${FloatMoveNative.NO_PLACE};"))
        // The tear-off's (#573).
        assertTrue(zig.contains("@floatCast(float_move.floated_size)"))
        assertTrue(zig.contains("float_move.torn(was != 0, dx, dy, density)"))
        assertTrue(zig.contains("float_move.give(along, across, limit)"))
        assertTrue(zig.contains("float_move.under(finger, extent, size, along, inset, mirrored != 0)"))
        val rule = source("../native/src/rex/FloatMove.zig", "native/src/rex/FloatMove.zig")
        // The rules take them in the same order, and a place's code is what the app names it by (floatPlaceSaid).
        assertTrue(rule.contains("pub fn gone(was: bool, travel: f64, slop: f64) bool"))
        assertTrue(rule.contains("pub fn drag(origin: f64, size: f64, travel: f64, extent: f64, reach: f64, went: bool, mirrored: bool) f64"))
        assertTrue(rule.contains("pub fn placeOnScreen(position: f64, size: f64, mirrored: bool) ?Place"))
        assertTrue(rule.contains("pub fn stepOnScreen(position: f64, size: f64, to_far: bool, mirrored: bool) f64"))
        assertTrue(rule.contains("pub fn settle(position: f64, size: f64) f64"))
        assertTrue(rule.contains("pub fn torn(was: bool, dx: f64, dy: f64, density: f64) bool"))
        assertTrue(rule.contains("pub fn give(along: f64, across: f64, limit: f64) f64"))
        assertTrue(rule.contains("pub fn under(finger: f64, extent: f64, size: f64, along: f64, inset: f64, mirrored: bool) f64"))
        assertTrue(rule.contains("pub const floated_size: f64 = floated[2];"))
        assertTrue(rule.contains("    start = 0,\n    centre = 1,\n    end = 2,"))
        // The library exports this class's functions, and R8 keeps their names.
        val build = source("../native/build.zig", "native/build.zig")
        assertTrue(build.contains("Java_io_github_yhzion_velo_FloatMoveNative_*;"))
        val keep = source("proguard-rules.pro", "app/proguard-rules.pro")
        assertTrue(keep.contains("class io.github.yhzion.velo.FloatMoveNative {\n    native <methods>;"))
    }

    @Test fun aPulledPaneResistsAsACardOfTheOverviewDoes() {
        // The give of a pane that has not come off (#573) is the rule's (`FloatMove.give`), and a card of the overview
        // held back is the app's (`resisted`, OverviewMotion.kt): one feel, written twice. A change of either alone
        // would part them with no error.
        val rule = source("../native/src/rex/FloatMove.zig", "native/src/rex/FloatMove.zig")
        val motion = source("src/main/java/io/github/yhzion/velo/ui/OverviewMotion.kt", "app/src/main/java/io/github/yhzion/velo/ui/OverviewMotion.kt")
        val zig = Regex("""pub const resistance: f64 = ([0-9.]+);""").findAll(rule).map { it.groupValues[1] }.toList()
        val kotlin = Regex("""private const val RESISTANCE = ([0-9.]+)f\n""").findAll(motion).map { it.groupValues[1] }.toList()
        assertEquals("the rule's share, declared once", 1, zig.size)
        assertEquals("the same share of the pull at first", kotlin, zig)
        // The same curve: less and less, and never the limit.
        assertTrue(rule.contains("const way = limit * (1 - 1 / (pull * resistance / limit + 1));"))
        assertTrue(motion.contains("limit * (1f - 1f / (pull * RESISTANCE / limit + 1f))"))
    }

    private fun kotlinExternals(): Map<String, Signature> {
        val text = source("src/main/java/io/github/yhzion/velo/FloatMoveNative.kt", "app/src/main/java/io/github/yhzion/velo/FloatMoveNative.kt")
        val names = Regex("""external fun (\w+)\(([^)]*)\)""").findAll(text).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').map(String::trim).filter(String::isNotEmpty).map { it.substringBefore(':').trim() }
        }
        val methods = FloatMoveNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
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
        Float::class.javaPrimitiveType -> "jfloat"
        Boolean::class.javaPrimitiveType -> "jboolean"
        else -> "unexpected ${type.name}"
    }

    private fun snakeCase(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()

    private fun zigSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_FloatMoveNative_"
    }
}
