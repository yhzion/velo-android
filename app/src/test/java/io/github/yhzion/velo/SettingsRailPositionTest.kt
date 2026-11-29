package io.github.yhzion.velo

import io.github.yhzion.velo.ui.RailFlip
import io.github.yhzion.velo.ui.RailPosition
import io.github.yhzion.velo.ui.RailSwitchAction
import io.github.yhzion.velo.ui.RailTouch
import io.github.yhzion.velo.ui.RailUnselectable
import io.github.yhzion.velo.ui.railActionOfCode
import io.github.yhzion.velo.ui.unpackRailFlip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rail settings' saved values and their codes (#298). The rules that read them are the core's, tested by
 * `zig build test` (`native/src/input/RailSide.zig`).
 */
class SettingsRailPositionTest {
    @Test fun theDefaultsAreTheRightRailAndADoubleTapAndAreNeverWritten() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        assertEquals(RailPosition.Right, settings.railPosition)
        assertEquals(RailSwitchAction.DoubleTapRail, settings.railSwitchAction)
        assertFalse(settings.railOnLeft)
        assertFalse(prefs.contains("railPosition") || prefs.contains("railSwitchAction") || prefs.contains("railOnLeft"))
    }

    @Test fun parseReadsEachSavedPositionAndFallsBackToTheRight() {
        assertEquals(RailPosition.Left, RailPosition.parse("left"))
        assertEquals(RailPosition.Right, RailPosition.parse("right"))
        assertEquals(RailPosition.Dynamic, RailPosition.parse("dynamic"))
        assertEquals(RailPosition.Right, RailPosition.parse(null))
        assertEquals(RailPosition.Right, RailPosition.parse("middle"))
    }

    @Test fun parseReadsEachSavedActionAndFallsBackToTheDoubleTap() {
        assertEquals(RailSwitchAction.DoubleTapRail, RailSwitchAction.parse("double-tap-rail"))
        assertEquals(RailSwitchAction.LongPressSidebar, RailSwitchAction.parse("long-press-sidebar"))
        assertEquals(RailSwitchAction.Shake, RailSwitchAction.parse("shake"))
        assertEquals(RailSwitchAction.DoubleTapRail, RailSwitchAction.parse(null))
        assertEquals(RailSwitchAction.DoubleTapRail, RailSwitchAction.parse("swipe"))
    }

    @Test fun theOptionsAreInTheApprovedOrderWithTheirNames() {
        assertEquals(listOf("left" to "Left", "right" to "Right", "dynamic" to "Dynamic"), RailPosition.entries.map { it.saved to it.label })
        assertEquals(listOf("double-tap-rail" to "Double tap rail", "long-press-sidebar" to "Long press sidebar button", "shake" to "Shake"),
            RailSwitchAction.entries.map { it.saved to it.label })
    }

    @Test fun eachCodeIsTheCoresAndReadsBack() {
        val zig = coreSource()
        for (p in RailPosition.entries) {
            assertTrue("Position.${p.zigName} = ${p.code} in RailSide.zig", Regex("""\b${p.zigName} = ${p.code},""").containsMatchIn(zig.section("Position")))
            assertEquals(p, RailPosition.ofCode(p.code))
        }
        for (a in RailSwitchAction.entries) {
            assertTrue("Action.${a.zigName} = ${a.code} in RailSide.zig", Regex("""\b${a.zigName} = ${a.code},""").containsMatchIn(zig.section("Action")))
            assertEquals(a, RailSwitchAction.ofCode(a.code))
        }
        for (u in RailUnselectable.entries) {
            assertTrue("Unselectable.${u.zigName} = ${u.code} in RailSide.zig", Regex("""\b${u.zigName} = ${u.code},""").containsMatchIn(zig.section("Unselectable")))
            assertEquals(u, RailUnselectable.ofCode(u.code))
        }
        // No value is the core's alone: each enum has as many values here as in RailSide.zig.
        assertEquals("Position values", RailPosition.entries.size, zig.section("Position").valueCount())
        assertEquals("Action values", RailSwitchAction.entries.size, zig.section("Action").valueCount())
        assertEquals("Unselectable values", RailUnselectable.entries.size, zig.section("Unselectable").valueCount())
    }

    @Test fun anUnknownCodeIsTheDefault() {
        for (code in listOf(-1, 3, 255, 1 shl 20)) {
            assertEquals(RailPosition.Right, RailPosition.ofCode(code))
            assertEquals(RailSwitchAction.DoubleTapRail, RailSwitchAction.ofCode(code))
            assertEquals(RailUnselectable.None, RailUnselectable.ofCode(code))
        }
        assertEquals(RailFlip(RailPosition.Right, onLeft = true), unpackRailFlip(0x1FF))
    }

    @Test fun aPackedFlipIsReadAsTheCorePacksIt() {
        val zig = coreSource()
        // The bits are the core's (Flipped.pack, no_action in RailSide.zig).
        assertTrue("Flipped.position_mask", zig.contains("pub const position_mask: i32 = 0x${RailNative.FLIP_POSITION_MASK.toString(16).uppercase()};"))
        assertTrue("Flipped.left_bit", zig.contains("pub const left_bit: i32 = 0x${RailNative.FLIP_LEFT_BIT.toString(16)};"))
        assertTrue("no_action", zig.contains("pub const no_action: i32 = ${RailNative.NO_ACTION};"))
        // The packed values RailSide.zig's tests give.
        assertEquals(RailFlip(RailPosition.Left, onLeft = false), unpackRailFlip(0))
        assertEquals(RailFlip(RailPosition.Left, onLeft = true), unpackRailFlip(0x100))
        assertEquals(RailFlip(RailPosition.Right, onLeft = false), unpackRailFlip(1))
        assertEquals(RailFlip(RailPosition.Dynamic, onLeft = true), unpackRailFlip(0x102))
        for (p in RailPosition.entries) for (left in listOf(false, true))
            assertEquals(RailFlip(p, left), unpackRailFlip(p.code or if (left) RailNative.FLIP_LEFT_BIT else 0))
    }

    @Test fun theSensorNotKnownYetIsTheCoresCode() {
        assertTrue("Sensor.unknown_code", coreSource().contains("pub const unknown_code: i32 = ${RailNative.SENSOR_UNKNOWN};"))
    }

    @Test fun eachTouchKindIsTheCoresCode() {
        val zig = listOf("../native/src/input/DoubleTap.zig", "native/src/input/DoubleTap.zig").map(::File).first { it.isFile }.readText()
        val kinds = zig.substring(zig.indexOf("pub const ChangeKind = enum(i32) {")).substringBefore("\n};")
        for (t in RailTouch.entries) assertTrue("ChangeKind.${t.name.lowercase()} = ${t.code}", Regex("""\b${t.name.lowercase()} = ${t.code},""").containsMatchIn(kinds))
        assertEquals("ChangeKind values", RailTouch.entries.size, kinds.valueCount())
    }

    @Test fun noActionIsNullAndEachActionCodeIsItsAction() {
        assertNull(railActionOfCode(RailNative.NO_ACTION))
        for (a in RailSwitchAction.entries) assertEquals(a, railActionOfCode(a.code))
    }

    @Test fun eachChoiceHoldsNowAndAtTheNextLaunch() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveRailPosition(RailPosition.Dynamic)
        settings.saveRailSwitchAction(RailSwitchAction.LongPressSidebar)
        settings.saveRailOnLeft(true)
        assertEquals("dynamic", prefs.getString("railPosition", null))
        assertEquals("long-press-sidebar", prefs.getString("railSwitchAction", null))
        assertTrue(prefs.getBoolean("railOnLeft", false))
        val next = Settings(prefs)
        assertEquals(RailPosition.Dynamic, next.railPosition)
        assertEquals(RailSwitchAction.LongPressSidebar, next.railSwitchAction)
        assertTrue(next.railOnLeft)
    }

    @Test fun aFixedPositionInBetweenKeepsTheActionAndTheSideOfDynamic() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveRailPosition(RailPosition.Dynamic)
        settings.saveRailSwitchAction(RailSwitchAction.Shake)
        settings.saveRailOnLeft(true)
        for (fixed in listOf(RailPosition.Left, RailPosition.Right, RailPosition.Dynamic)) {
            settings.saveRailPosition(fixed)
            val next = Settings(prefs)
            assertEquals(fixed, next.railPosition)
            assertEquals(RailSwitchAction.Shake, next.railSwitchAction)
            assertTrue(next.railOnLeft)
        }
    }

    private val RailPosition.zigName get() = name.lowercase()
    private val RailSwitchAction.zigName get() = name.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase()
    private val RailUnselectable.zigName get() = name.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase()

    /** How many `name = N,` values an enum's text holds. */
    private fun String.valueCount() = Regex("""(?m)^\s+\w+ = \d+,""").findAll(this).count()

    /** The values of `pub const <name> = enum(u8) { ... }` in the core's source, up to its first function. */
    private fun String.section(name: String): String {
        val start = indexOf("pub const $name = enum(u8) {")
        assertTrue("enum $name in RailSide.zig", start >= 0)
        val end = indexOf("\n};", start)
        return substring(start, end).substringBefore("pub fn ")
    }

    /** RailSide.zig, from the app module's directory (Gradle's) or the repository's. */
    private fun coreSource(): String =
        listOf("../native/src/input/RailSide.zig", "native/src/input/RailSide.zig").map(::File).first { it.isFile }.readText()
}
