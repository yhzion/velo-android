package io.github.yhzion.velo.ui

import io.github.yhzion.velo.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The key groups are listed twice: the core's `group` (`native/src/input/KeyLayout.zig`), which colours the caps, and
 * [keyGroup] here, which sorts the Keyboard settings' list and reads a row an older release saved, where the core is
 * not loaded. A JVM test cannot ask the core, so this reads its lists from the source and holds the two together.
 */
class KeyGroupAgreementTest {
    private val zig = listOf("../native/src/input/KeyLayout.zig", "native/src/input/KeyLayout.zig").map(::File).first { it.isFile }.readText()

    /** The names in the core's list `const <name> = [_][]const u8{ ... };`. */
    private fun coreList(name: String): Set<String> {
        val body = Regex("""const $name = \[_]\[]const u8\{([^}]*)\};""").find(zig)?.groupValues?.get(1) ?: error("no list $name in KeyLayout.zig")
        return Regex("\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toSet()
    }

    @Test fun theCoresListsAreTheSettingsLists() {
        val modifiers = coreList("modifiers")
        val navigation = coreList("navigation")
        assertTrue(modifiers.isNotEmpty() && navigation.isNotEmpty())
        assertEquals("the keys a tap arms are the core's modifiers", StickyKeys, modifiers)
        // Every key the app offers, each of the core's, and one it does not know.
        for (key in Settings.ALL_KEYS + modifiers + navigation + "F13") {
            val want = when (key) {
                in modifiers -> KeyGroup.Modifiers
                in navigation -> KeyGroup.Navigation
                in FUNCTION_KEY_CODES -> KeyGroup.Function // A picker group with ordinary base caps.
                else -> KeyGroup.Editing
            }
            assertEquals(key, want, keyGroup(key))
        }
    }

    @Test fun theCodesOfTheCapGroupsAreTheCores() {
        // `pub const Group = enum(u8) { escape = 0, base = 1, modifier = 2, navigation = 3 }`, as KeyCapGroup's codes.
        for (group in KeyCapGroup.entries) {
            assertTrue("${group.name} = ${group.code}", Regex("""\b${group.name.lowercase()} = ${group.code},""").containsMatchIn(zig))
        }
    }
}
