package io.github.yhzion.velo

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * [PaneOpenNative] against its `Java_io_github_yhzion_velo_PaneOpenNative_*` `export fn` in the core
 * (`native/src/jni.zig`), and the JSON that crosses it against the rule (`native/src/rex/PaneOpen.zig`, #603), as
 * [ShortcutNativeSignatureTest] does for a home-screen shortcut. No other JVM test crosses this boundary (a JVM test
 * asks a fake's rules), and the rule reads its input by field name with unknown fields ignored: a field Kotlin names
 * differently would reach the rule as its default with no error. The types come from the compiled class (reading it
 * loads no library), the names from the sources.
 */
class PaneOpenNativeSignatureTest {
    @Test fun theExternalFunTakesAndGivesWhatItsExportedZigFunctionDoes() {
        val methods = PaneOpenNative::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) }
        assertEquals(listOf("open"), methods.map { it.name })
        val open = methods.single()
        assertEquals(listOf(String::class.java), open.parameterTypes.toList())
        assertEquals(String::class.java, open.returnType)
        val kotlin = source("src/main/java/io/github/yhzion/velo/PaneOpenNative.kt", "app/src/main/java/io/github/yhzion/velo/PaneOpenNative.kt")
        assertTrue(kotlin.contains("@JvmStatic external fun open(input: String): String?"))
        val exports = Regex("""export fn ${Regex.escape(EXPORT_PREFIX)}(\w+)\(([^)]*)\)\s*callconv\(\.c\)\s*([\w.]+)""")
            .findAll(zigSource()).toList()
        assertEquals(listOf("open"), exports.map { it.groupValues[1] })
        assertEquals("env: Env, _: c.jclass, input: c.jstring", exports.single().groupValues[2])
        assertEquals("c.jstring", exports.single().groupValues[3])
    }

    @Test fun theExportHandsItsInputToTheRuleAndTheLibraryExportsIt() {
        assertTrue(zigSource().contains("const out = pane_open.open(gpa, text) catch return null;"))
        // The library exports this class's function, and R8 keeps its name.
        val build = source("../native/build.zig", "native/build.zig")
        assertTrue(build.contains("Java_io_github_yhzion_velo_PaneOpenNative_*;"))
        val keep = source("proguard-rules.pro", "app/proguard-rules.pro")
        assertTrue(keep.contains("class io.github.yhzion.velo.PaneOpenNative {\n    native <methods>;"))
    }

    @Test fun eachStepCrossesUnderTheNameTheRuleGivesIt() {
        assertEquals(zigFields("pub const Step = enum"), OpenPaneStep.entries.map { it.wire })
    }

    @Test fun theInputCrossesWithTheFieldNamesTheRuleReads() {
        assertEquals(zigFields("const Input = struct"), PaneOpenInput.serializer().descriptor.names())
        assertEquals(zigFields("const WindowIn = struct"), PaneOpenWindow.serializer().descriptor.names())
        assertEquals(zigFields("pub const Target = struct"), PaneAddress.serializer().descriptor.names())
    }

    private fun SerialDescriptor.names() = elementNames.toList()

    /** The names of the fields (or the tags) of the Zig declaration that starts with [head], in order. */
    private fun zigFields(head: String): List<String> {
        val rule = source("../native/src/rex/PaneOpen.zig", "native/src/rex/PaneOpen.zig")
        val body = rule.substringAfter("$head {\n").substringBefore("\n};")
        return Regex("""^    (\w+)\s*[:,]""", RegexOption.MULTILINE).findAll(body).map { it.groupValues[1] }.toList()
    }

    private fun zigSource() = source("../native/src/jni.zig", "native/src/jni.zig")

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()

    private companion object {
        const val EXPORT_PREFIX = "Java_io_github_yhzion_velo_PaneOpenNative_"
    }
}
