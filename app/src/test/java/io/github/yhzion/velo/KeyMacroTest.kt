package io.github.yhzion.velo

import android.view.KeyEvent.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class KeyMacroTest {
    private fun key(chord: String, code: Int, meta: Int, unicode: Int) =
        assertEquals(chord, listOf(MacroStep.Key(code, meta, unicode)), parseMacro("key $chord"))

    @Test fun keyNamesDoNotImplyShift() {
        key("Ctrl+B", KEYCODE_B, META_CTRL_ON, 0)
        key("B", KEYCODE_B, 0, 'b'.code)
        key("ALT+B", KEYCODE_B, META_ALT_ON, 'b'.code)
        key("Shift+b", KEYCODE_B, META_SHIFT_ON, 'B'.code)
        key("aLt+sHiFt+B", KEYCODE_B, META_SHIFT_ON or META_ALT_ON, 'B'.code)
        key("shift+CTRL+alt+B", KEYCODE_B, META_SHIFT_ON or META_CTRL_ON or META_ALT_ON, 0)
        key("9", KEYCODE_9, 0, '9'.code)
        key("Shift+2", KEYCODE_2, META_SHIFT_ON, '@'.code)
        key("Ctrl+Space", KEYCODE_SPACE, META_CTRL_ON, ' '.code)
        key("Alt+BackTab", KEYCODE_TAB, META_ALT_ON or META_SHIFT_ON, 0)
        key("Delete", KEYCODE_FORWARD_DEL, 0, 0)
        key("Backspace", KEYCODE_DEL, 0, 0)
        key("Enter", KEYCODE_ENTER, 0, 0)
    }

    @Test fun textIsLiteralAndNeverImpliesAKey() {
        val text = "  Ctrl+B; \\n key Enter 한글 🦊  "
        assertEquals(listOf(MacroStep.Text(text)), parseMacro("text $text"))
        assertEquals(listOf(MacroStep.Text(" ")), parseMacro("text  "))
    }

    @Test fun invalidSourcesAndLabelsAreRejectedInFull() {
        val steps = List(MAX_MACRO_STEPS) { "key m" }.joinToString("\n")
        assertEquals(MAX_MACRO_STEPS, parseMacro(steps)?.size)
        for (source in listOf("", "text ", "key", "key Ctrl+", "key Shift+shift+B", "key +a", "key Ctrl++b",
            "key Unknown", "key Meta+B", "key K", " key a", "key b ", "key b\n", "text valid\nbad",
            "$steps\nkey m", "text " + "a".repeat(MAX_MACRO_SOURCE_LENGTH - 4))) assertNull(source, parseMacro(source))
        for (bad in listOf("\u0000", "\u001b", "\u007f", "\u0085", "\r", "\t", "\u2028", "\u2029", "\ud800", "\udfff", "\ufffe", "\uffff")) {
            assertNull(parseMacro("text a${bad}b"))
            assertFalse(validMacroLabel("a${bad}b"))
        }
        for (label in listOf("", "  ", "a\nb", "a".repeat(MAX_MACRO_LABEL_LENGTH + 1))) assertFalse(validMacroLabel(label))
    }

    private fun restart(prefs: FakePrefs): Settings {
        prefs.flush()
        prefs.crash()
        return Settings(prefs)
    }

    @Test fun editsPersistByIdWithoutPlacingOrMovingKeys() {
        val prefs = FakePrefs()
        val s = Settings(prefs)
        val originalBar = s.keyBar
        assertTrue(s.saveMacro(null, "Prefix", "key Ctrl+B\nkey m"))
        assertEquals(originalBar, s.keyBar)
        assertNull(s.keyBarGrid)
        val id = s.macros.single().id
        s.saveKeyBar(listOf("Tab", id))
        s.saveKeyBarGrid("$id;Tab")
        val source = "text  한글; , \"\\  \nkey BackTab"
        assertTrue(s.saveMacro(id, "Renamed", source))
        assertFalse(s.saveMacro(id, "Invalid", "key +"))
        assertFalse(s.saveMacro(id, "  ", "key Enter"))
        assertFalse(s.saveMacro(newMacroId(), "Missing", "key Enter"))
        val restored = restart(prefs)
        assertEquals(listOf(KeyMacro(id, "Renamed", source)), restored.macros)
        assertEquals(listOf("Tab", id), restored.keyBar)
        assertEquals("$id;Tab", restored.keyBarGrid)
    }

    @Test fun deletingRemovesOnlyThatIdInBothLayouts() {
        val prefs = FakePrefs()
        val s = Settings(prefs)
        repeat(2) { assertTrue(s.saveMacro(null, "Same", "key Tab")) }
        val (removed, kept) = s.macros
        assertNotEquals(removed.id, kept.id)
        s.saveKeyBar(listOf(removed.id, "Enter", kept.id))
        s.saveKeyBarGrid("${removed.id},${kept.id},Tab;Enter,,${removed.id}")
        s.deleteMacro(removed.id)
        val restored = restart(prefs)
        assertEquals(listOf(kept), restored.macros)
        assertEquals(listOf("Enter", kept.id), restored.keyBar)
        assertEquals(",${kept.id},Tab;Enter,,", restored.keyBarGrid)
    }

    @Test fun deletingLastPlacedKeyRestoresDefaults() {
        val prefs = FakePrefs()
        val s = Settings(prefs)
        val defaults = s.keyBar
        assertTrue(s.saveMacro(null, "Only", "key m"))
        val id = s.macros.single().id
        s.saveKeyBar(listOf(id))
        s.saveKeyBarGrid(";$id")
        s.deleteMacro(id)
        val restored = restart(prefs)
        assertTrue(restored.macros.isEmpty())
        assertEquals(defaults, restored.keyBar)
        assertNull(restored.keyBarGrid)
    }

    @Test fun fullPackageOfMaximallyEscapedStringsSurvivesRestart() {
        val prefs = FakePrefs()
        val s = Settings(prefs)
        val source = "text " + "\\".repeat(MAX_MACRO_SOURCE_LENGTH - 5)
        val label = "\"".repeat(MAX_MACRO_LABEL_LENGTH)
        repeat(MAX_MACROS) { assertTrue(s.saveMacro(null, label, source)) }
        assertFalse(s.saveMacro(null, "Extra", "text extra"))
        assertTrue(s.saveMacro(s.macros.first().id, label, source))
        assertEquals(MAX_MACROS, s.macros.size)
        assertEquals(s.macros, restart(prefs).macros)
    }

    @Test fun corruptOrOversizedPreferencesNeverPartiallyLoad() {
        val prefs = FakePrefs()
        val good = KeyMacro(newMacroId(), "Good", "key m")
        val raw = Json.encodeToString(listOf(good))
        val badPackages = listOf(
            listOf(good, good), listOf(good, good.copy(id = "Tab")),
            listOf(good, good.copy(id = newMacroId(), source = "key +")),
            listOf(good, good.copy(id = newMacroId(), label = "")),
            List(MAX_MACROS + 1) { good.copy(id = newMacroId()) },
        ).map { Json.encodeToString(it) }
        for (invalid in badPackages + listOf("{}", raw.dropLast(1), " ".repeat(160 * 1024) + raw)) {
            prefs.edit().putString(MACROS_PREF, invalid).apply()
            assertTrue(readMacros(prefs).isEmpty())
        }
        prefs.edit().putInt(MACROS_PREF, 1).apply()
        assertTrue(readMacros(prefs).isEmpty())
    }
}
