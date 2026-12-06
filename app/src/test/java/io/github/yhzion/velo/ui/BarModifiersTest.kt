package io.github.yhzion.velo.ui

import io.github.yhzion.velo.ui.theme.KeyTouch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The key bar's modifiers as a bar keeps them (#654, [BarModifiers]): the bar holds and draws what the core answers, a
 * tap is judged at the times its finger landed and left, and the finger's leaving is told as what that tap does. The
 * rule itself is the core's (`ModifierLock.zig`); [FakeModifierLockRules] gives the answers the test chose.
 */
class BarModifiersTest {
    private val ctrl = setOf("Ctrl")
    private var now = 1_000L

    @Test fun theStateIsReadAsTheCorePacksIt() {
        // Ctrl locked, Shift armed, and a first tap on Shift at 1234 ms: the value `ModifierLock.zig`'s own test packs.
        val state = ModifierState(2L or (1L shl 4) or (3L shl 6) or (1234L shl 8))
        assertEquals(setOf("Ctrl", "Shift"), state.latched)
        assertEquals(ctrl, state.locked)
        assertEquals(setOf("Alt"), ModifierState(1L shl 2).latched)
        assertEquals(emptySet<String>(), ModifierState(1L shl 2).locked)
        // A hold code no hold has is nothing, as the core reads it.
        assertEquals(emptySet<String>(), ModifierState(3L).latched)
        assertEquals(emptySet<String>(), ModifierState.None.latched)
    }

    @Test fun aTapIsJudgedAtTheTimesItsFingerLandedAndLeft() {
        val rules = FakeModifierLockRules()
        val mods = BarModifiers(rules, { now }, 300)
        assertFalse("an idle Ctrl lands unlatched", mods.touched("Ctrl", KeyTouch.Down))
        now += 80
        assertFalse("the tap arms Ctrl: its finger's leaving is the latch", mods.touched("Ctrl", KeyTouch.Up))
        // The main thread was busy between the finger's leaving and the bar's send.
        now += 400
        mods.state = mods.tapped("Ctrl")
        assertEquals(listOf(1_000L, 1_000L), rules.asked.map { it.downMillis })
        assertEquals(listOf(1_080L, 1_080L), rules.asked.map { it.upMillis })
        assertEquals(listOf(300L, 300L), rules.asked.map { it.doubleTapMillis })
        assertEquals(ctrl, mods.latched)
        // A click with no finger (a screen reader's) lands and leaves as it comes.
        mods.state = mods.tapped("Ctrl")
        assertEquals(1_480L to 1_480L, rules.asked.last().let { it.downMillis to it.upMillis })
        assertEquals(emptySet<String>(), mods.latched)
        // A touch taken away leaves no landing behind: the next click is timed as it comes.
        mods.touched("Ctrl", KeyTouch.Down)
        mods.touched("Ctrl", KeyTouch.Cancel)
        now += 500
        mods.state = mods.tapped("Ctrl")
        assertEquals(1_980L to 1_980L, rules.asked.last().let { it.downMillis to it.upMillis })
    }

    @Test fun aTapThatLocksIsHeardAsTheLatchAndOneThatUnlocksAsTheRelease() {
        val armed = modifierState(armed = ctrl)
        val locked = modifierState(locked = ctrl)
        val rules = FakeModifierLockRules(mapOf((armed to "Ctrl") to locked, (locked to "Ctrl") to ModifierState.None))
        val mods = BarModifiers(rules, { now }, 300)
        mods.state = armed
        assertTrue("an armed Ctrl lands latched", mods.touched("Ctrl", KeyTouch.Down))
        assertFalse("the second tap locks it: a latch, not a release", mods.touched("Ctrl", KeyTouch.Up))
        mods.state = mods.tapped("Ctrl")
        assertEquals(ctrl, mods.locked)
        assertEquals(ctrl, mods.latched)
        assertTrue("the tap on a locked Ctrl lets it go", mods.touched("Ctrl", KeyTouch.Up))
        // A key that is no modifier is never latched, and asks nothing.
        val asked = rules.asked.size
        assertFalse(mods.touched("Tab", KeyTouch.Up))
        assertEquals(asked, rules.asked.size)
    }

    @Test fun aUsedKeyKeepsWhatTheCoreKeeps() {
        val rules = FakeModifierLockRules()
        val mods = BarModifiers(rules, { now }, 300)
        val both = modifierState(armed = setOf("Shift"), locked = ctrl)
        mods.state = both
        mods.used()
        assertEquals(listOf(both), rules.usedFrom)
        assertEquals(ctrl, mods.latched)
        assertEquals(ctrl, mods.locked)
        mods.only(setOf("Alt"))
        assertEquals(emptySet<String>(), mods.latched)
    }
}
