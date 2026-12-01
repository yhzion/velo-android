package io.github.yhzion.velo

import io.github.yhzion.velo.ui.BarDrop
import io.github.yhzion.velo.ui.GridCell
import io.github.yhzion.velo.ui.GridMove
import io.github.yhzion.velo.ui.KeyCapGroup
import io.github.yhzion.velo.ui.KeyGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The key bar's saved layouts (#379): `keyBar` as it always was, `keyBarGrid` and `twoRowWidth`, and the codes that
 * cross to the core. The rules that read and edit them are the core's, tested by `zig build test`
 * (`native/src/input/KeyLayout.zig`).
 */
class SettingsKeyBarGridTest {
    @Test fun noGridAndNoWidthAreSavedUntilWritten() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        assertNull(settings.keyBarGrid)
        assertNull(settings.twoRowWidth)
        assertFalse(prefs.contains("keyBarGrid") || prefs.contains("twoRowWidth"))
    }

    @Test fun theGridAndTheWidthReadBackAfterARestart() {
        val prefs = FakePrefs()
        val grid = "Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right"
        Settings(prefs).apply {
            saveKeyBarGrid(grid)
            saveTwoRowWidth(325f)
            assertEquals(grid, keyBarGrid)
            assertEquals(325f, twoRowWidth)
        }
        prefs.flush()
        prefs.crash()
        Settings(prefs).apply {
            assertEquals(grid, keyBarGrid)
            assertEquals(325f, twoRowWidth)
        }
    }

    @Test fun splitOneRowAgainClearsTheGrid() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveKeyBarGrid("A,B;C,")
        settings.saveKeyBarGrid(null)
        assertNull(settings.keyBarGrid)
        assertFalse(prefs.contains("keyBarGrid"))
        assertNull(Settings(prefs).keyBarGrid)
    }

    @Test fun anEmptyGridIsKeptApartFromNoGrid() {
        // Every key removed from the two rows is a saved grid with no column, not the derived one.
        val prefs = FakePrefs()
        Settings(prefs).saveKeyBarGrid(";")
        assertEquals(";", Settings(prefs).keyBarGrid)
    }

    @Test fun theOneRowKeepsWorkingBesideTheGrid() {
        val prefs = FakePrefs()
        // An existing user's bar, saved before the order was kept: read in group order, as always.
        prefs.edit().putString("keyBar", "Up,Ctrl,Tab").commit()
        val settings = Settings(prefs)
        assertEquals(listOf("Ctrl", "Tab", "Up"), settings.keyBar)
        settings.saveKeyBarGrid("Up;Tab")
        assertEquals(listOf("Ctrl", "Tab", "Up"), Settings(prefs).keyBar)
        settings.saveKeyBar(listOf("Up", "Ctrl"))
        assertEquals("Up;Tab", Settings(prefs).keyBarGrid)
        assertEquals(listOf("Up", "Ctrl"), Settings(prefs).keyBar)
    }

    @Test fun theRemovedDialsLeaveBothSavedLayouts() {
        // A dial key left on the bar would type its name (#422): it goes, and a grid column it alone held closes up.
        val prefs = FakePrefs()
        prefs.edit().putString("keyBar", "Ctrl,Dial.Next.1,Up").putBoolean("keyBarOrdered", true)
            .putString("keyBarGrid", "Dial.Scroll.1,Esc,Dial.Tabs.1;Dial.Next.1,Tab,").commit()
        assertEquals(listOf("Ctrl", "Up"), Settings(prefs).keyBar)
        prefs.flush()
        prefs.crash()
        val settings = Settings(prefs)
        assertEquals(listOf("Ctrl", "Up"), settings.keyBar)
        assertEquals("Esc;Tab", settings.keyBarGrid)
    }

    @Test fun aBarOfDialsAloneGoesBackToTheDefault() {
        val prefs = FakePrefs()
        prefs.edit().putString("keyBar", "Dial.Next.1,Dial.Sessions.1").putBoolean("keyBarOrdered", true)
            .putString("keyBarGrid", "Dial.Next.1;").commit()
        val settings = Settings(prefs)
        assertEquals(Settings.DEFAULT_KEY_BAR.split(','), settings.keyBar)
        assertEquals(";", settings.keyBarGrid)
    }

    @Test fun anUnchangedWidthIsNotWrittenAgain() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveTwoRowWidth(325f)
        prefs.edit().remove("twoRowWidth").commit()
        settings.saveTwoRowWidth(325f)
        assertFalse(prefs.contains("twoRowWidth"))
        settings.saveTwoRowWidth(412f)
        assertEquals(412f, prefs.getFloat("twoRowWidth", 0f))
    }

    @Test fun theWidthIsWrittenOnlyWhenItMovesByADpOrMore() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveTwoRowWidth(325f)
        prefs.edit().remove("twoRowWidth").commit()
        // Less than 1 dp: a rounding of the same bar, not written.
        settings.saveTwoRowWidth(325.5f)
        settings.saveTwoRowWidth(324.2f)
        assertFalse(prefs.contains("twoRowWidth"))
        assertEquals(325f, settings.twoRowWidth)
        settings.saveTwoRowWidth(326f)
        assertEquals(326f, prefs.getFloat("twoRowWidth", 0f))
    }

    @Test fun eachCodeIsTheCoresAndReadsBack() {
        val zig = coreSource()
        for (g in KeyCapGroup.entries) {
            assertTrue("Group.${g.zigName} = ${g.code} in KeyLayout.zig", Regex("""\b${g.zigName} = ${g.code},""").containsMatchIn(zig.section("Group")))
            assertEquals(g, KeyCapGroup.ofCode(g.code))
        }
        for (m in GridMove.entries) {
            assertTrue("Direction.${m.zigName} = ${m.code} in KeyLayout.zig", Regex("""\b${m.zigName} = ${m.code},""").containsMatchIn(zig.section("Direction")))
        }
        // No value is the core's alone.
        assertEquals("Group values", KeyCapGroup.entries.size, zig.section("Group").valueCount())
        assertEquals("Direction values", GridMove.entries.size, zig.section("Direction").valueCount())
        assertEquals(KeyCapGroup.Base, KeyCapGroup.ofCode(-1))
        assertEquals(KeyCapGroup.Base, KeyCapGroup.ofCode(4))
    }

    @Test fun aPackedDropUnpacksAsTheCorePacksIt() {
        // The values of `test "packDrop"` in KeyLayout.zig.
        assertEquals(BarDrop.Off, BarDrop.unpack(-1))
        assertEquals(BarDrop.OnCell(GridCell(1, 7)), BarDrop.unpack(0x1_0007))
        assertEquals(BarDrop.Extra(0), BarDrop.unpack(0x100_0000))
        assertEquals(BarDrop.Extra(1), BarDrop.unpack(0x101_0000))
    }

    @Test fun aGridReadsItsCellsByRowAndColumn() {
        val grid = KeyGrid(3, listOf("A", null, "C", "D", "E", null))
        assertEquals("C", grid.at(GridCell(0, 2)))
        assertNull(grid.at(GridCell(0, 1)))
        assertEquals("E", grid.at(GridCell(1, 1)))
        assertNull(grid.at(GridCell(1, 3)))
        assertNull(grid.at(GridCell(2, 0)))
        assertEquals(listOf("D", "E", null), grid.row(1))
    }

    private fun String.valueCount() = Regex("""(?m)^\s+\w+ = \d+,""").findAll(this).count()

    /** The values of `pub const <name> = enum(u8) { ... }` in the core's source, up to its first function. */
    private fun String.section(name: String): String {
        val start = indexOf("pub const $name = enum(u8) {")
        assertTrue("enum $name in KeyLayout.zig", start >= 0)
        val end = indexOf("\n};", start)
        return substring(start, end).substringBefore("pub fn ")
    }

    /** KeyLayout.zig, from the app module's directory (Gradle's) or the repository's. */
    private fun coreSource(): String =
        listOf("../native/src/input/KeyLayout.zig", "native/src/input/KeyLayout.zig").map(::File).first { it.isFile }.readText()
}
