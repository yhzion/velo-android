package io.github.yhzion.velo.ui

import android.view.KeyEvent
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.UiSize
import org.junit.Assert.*
import org.junit.Test

class KeyBarTest {
    @Test fun aModifierFeelsOnAndOffAndAnyOtherKeyFeelsAsAKey() {
        assertEquals(Feel.ToggleOn, barKeyFeel("Ctrl", armed = emptySet()))
        assertEquals(Feel.ToggleOff, barKeyFeel("Ctrl", armed = setOf("Ctrl")))
        // Another modifier that is on does not make this one's tap turn it off.
        assertEquals(Feel.ToggleOn, barKeyFeel("Alt", armed = setOf("Ctrl")))
        assertEquals(Feel.Key, barKeyFeel("Esc", armed = setOf("Ctrl")))
    }

    @Test fun aWordOnACapIsAtMostThreeLettersAndEveryOtherOfferedKeyIsAnIcon() {
        // Legends board, option 1: ESC, CTL and ALT are the only words, the same on every screen.
        assertEquals("ESC", keyName("Esc"))
        assertEquals("CTL", keyName("Ctrl"))
        assertEquals("ALT", keyName("Alt"))
        assertEquals(setOf("Esc", "Ctrl", "Alt"), Settings.ALL_KEYS.filter { keyIcon(it) == null }.toSet())
        // What a screen reader says does not change.
        assertEquals("Control", spokenKeyName("Ctrl"))
        assertEquals("Home", spokenKeyName("Home"))
    }

    @Test fun unknownLabelsKeepTheirCase() {
        assertEquals("a", keyName("a"))
        assertEquals("Ctrl+x", keyName("Ctrl+x"))
        assertEquals("enter", keyName("enter"))
    }

    @Test fun eachKeyHasOneSpokenNameAndAWordKeepsItsOwn() {
        for ((key, said) in listOf(
            "Ctrl" to "Control", "Esc" to "Escape", "PgUp" to "Page Up", "PgDn" to "Page Down",
            "-" to "Minus", "|" to "Pipe", "/" to "Slash", "~" to "Tilde", "BackTab" to "Shift Tab",
        )) assertEquals(key, said, spokenKeyName(key))
        for (key in listOf("Tab", "Enter", "Alt", "Shift", "Left", "Down", "Up", "Right", "Home", "End", "Space", "Backspace", "Delete", "Paste"))
            assertEquals(key, spokenKeyName(key))
        // A key saved by an older Velo that is no longer offered is said as it is written.
        assertEquals("xY", spokenKeyName("xY"))
    }

    @Test fun everyOfferedKeyIsSaidInWords() {
        for (key in Settings.ALL_KEYS) spokenKeyName(key).let { assertTrue(key, it.isNotBlank() && it.all { c -> c.isLetter() || c == ' ' }) }
    }

    @Test fun upgradesKeepTheOrderThatWasVisibleIncludingUnknownKeys() {
        assertEquals(listOf("Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right"),
            readKeyOrder("Esc,Tab,Ctrl,Left,Down,Up,Right", ordered = false))
        assertEquals(listOf("Ctrl", "xY", "Esc", "Up"), readKeyOrder("Up,xY,Ctrl,Esc", false))
        assertEquals(emptyList<String>(), readKeyOrder("", false))
    }

    @Test fun movingAcrossGroupsTogglingAndReloadingPreserveTheChosenOrder() {
        val moved = moveKey(listOf("Up", "Esc", "Ctrl", "xY"), "Esc", -1)
        assertEquals(listOf("Esc", "Up", "Ctrl", "xY"), moved)
        assertEquals(moved, readKeyOrder(moved.joinToString(","), true))
        assertEquals(listOf("Up", "Esc", "Ctrl", "xY"), moveKey(moved, "Esc", 1))
        assertEquals(moved, moveKey(moved, "Esc", -1))
        assertEquals(moved, moveKey(moved, "xY", 1))
        assertEquals(moved, moveKey(moved, "Missing", 1))
        assertEquals(listOf("Up", "Ctrl", "xY", "Esc"), toggleKey(toggleKey(moved, "Esc"), "Esc"))
        assertEquals(listOf("Esc", "Up", "Ctrl"), toggleKey(moved, "xY"))
        assertTrue(readKeyOrder("", true).isEmpty())
    }

    @Test fun addingKeysPlacesSlashFirstAndBackspaceLastWithoutReorderingOtherKeys() {
        val bar = listOf("Up", "Esc")
        val ends = toggleKey(toggleKey(bar, "Backspace"), "/")
        assertEquals(listOf("/", "Up", "Esc", "Backspace"), ends)
        assertEquals(listOf("/", "Up", "Esc", "Tab", "Backspace"), toggleKey(ends, "Tab"))
        val custom = moveKey(ends, "Backspace", -1)
        assertEquals(custom + "Tab", toggleKey(custom, "Tab"))
        assertEquals("/", Settings.DEFAULT_KEY_BAR.substringBefore(','))
        assertEquals("Backspace", Settings.DEFAULT_KEY_BAR.substringAfterLast(','))
    }

    @Test fun everyCapTakesTheSameShareOfTheBar() {
        // The unfolded Fold8 upright, in dp: a pane column of 753, 741 inside the strip's 6 on each side; 36 for a key, a word set larger 39, 6 between two caps.
        val need = listOf(36, 39, 36, 36, 36, 36, 36, 36, 36)
        val caps = keyCaps(need, floor = 36, gap = 6, available = 741)
        // 693 for nine caps: 77 each, nothing left over, in one row.
        assertEquals(KeyCaps(List(9) { 77 }, 6), caps)
        // Pixels the share cannot split go to the first caps.
        assertEquals(listOf(78, 78, 77, 77, 77, 77, 77, 77, 77), keyCaps(need, floor = 36, gap = 6, available = 743).widths)
        // One key takes the whole bar.
        assertEquals(listOf(300), keyCaps(listOf(40), floor = 36, gap = 6, available = 300).widths)
        assertTrue(keyCaps(emptyList(), floor = 36, gap = 6, available = 100).widths.isEmpty())
    }

    @Test fun aCapOfTheLeastWidthStillTakesOneRow() {
        val need = List(9) { 36 }
        // Nine caps of 36 and eight gaps of 6: 372.
        assertEquals(KeyCaps(List(9) { 36 }, 6), keyCaps(need, floor = 36, gap = 6, available = 372))
        // A word set larger needs 39 with its room: every cap is as wide, and the bar keeps one row while they fit, not a pixel less.
        val word = listOf(36, 39) + List(7) { 36 }
        assertEquals(KeyCaps(List(9) { 39 }, 6), keyCaps(word, floor = 36, gap = 6, available = 9 * 39 + 8 * 6))
        assertTrue(keyCaps(word, floor = 36, gap = 6, available = 9 * 39 + 8 * 6 - 1).scrolls)
    }

    @Test fun theTwoRowGridSharesTheBarInColumnsOfOneWidth() {
        // The bar phone upright (393 wide): the strip is 325, 313 inside it. The board's grid has six columns (#380).
        val need = listOf(36, 39, 36, 36, 36, 36, 36, 36, 36, 36, 36)
        val caps = keyCaps(need, floor = 36, gap = 6, available = 313, columns = 6, rows = 2)
        // 283 for six caps: 47 each and one pixel over, which goes to the first.
        assertEquals(KeyCaps(listOf(48) + List(5) { 47 }, 6, rows = 2), caps)
        assertEquals(6, caps.columns)
        assertFalse(caps.scrolls)
        // An empty grid draws no caps.
        assertTrue(keyCaps(emptyList(), floor = 36, gap = 6, available = 313, columns = 0, rows = 2).widths.isEmpty())
    }

    @Test fun belowTheLeastCapABarScrollsWithEveryCapAtTheWidestNeed() {
        val need = listOf(36, 39, 36, 36, 36, 36, 36, 36, 36)
        val caps = keyCaps(need, floor = 36, gap = 6, available = 371)
        assertEquals(KeyCaps(List(9) { 39 }, 6, scrolls = true), caps)
        assertTrue(caps.widths.sum() + 6 * 8 > 371)
        // A grid too wide for its bar keeps the least width too, in both rows, which scroll as one block.
        val grid = keyCaps(need, floor = 36, gap = 6, available = 7 * 39 + 6 * 6 - 1, columns = 7, rows = 2)
        assertEquals(KeyCaps(List(7) { 39 }, 6, rows = 2, scrolls = true), grid)
        // One key alone scrolls too.
        assertEquals(KeyCaps(listOf(39), 6, scrolls = true), keyCaps(listOf(39), floor = 36, gap = 6, available = 30))
    }

    @Test fun theOneRowFitIsJudgedInWholePixelsAsTheBarDrawsIt() {
        // Medium at 420 dpi: a gap of 2 × 8 px and the least cap 95 px.
        val m = keyBarMetrics(UiSize.Medium, 2.625f)
        assertEquals(KeyBarMetrics(gap = 16, floor = 95), m)
        // Nine least caps and eight gaps inside a gap on each side: 9 × 95 + 10 × 16 = 1015 px.
        val need = List(9) { 95 }
        assertTrue(keyBarOneRowFits(need, 1015, m))
        assertFalse(keyBarOneRowFits(need, 1014, m))
        // A legend narrower than the least cap counts as the least; a wider one widens every cap, with no room taken back.
        assertTrue(keyBarOneRowFits(List(9) { 60 }, 1015, m))
        assertFalse(keyBarOneRowFits(listOf(96) + List(8) { 60 }, 1015, m))
    }

    @Test fun theWorkspaceBarIsThePaneColumnsWidth() {
        // The bar phone upright at Medium in the default style: 393 less 8 on each side, the rail's 60 and a gap of 8 beside it.
        val m = workspaceMargins(UiSize.Medium, compactStyle = false, compactWindow = true, density = 2.625f)
        for (d in listOf(m.gap, m.outerY, m.outerX)) assertEquals(8f, d.value, 0.001f)
        assertEquals(393f - 2 * 8f - 60f - 8f, workspaceKeyBarWidth(393f, UiSize.Medium, m.outerX.value, m.gap.value), 0.01f)
        // An open sidebar beside the panes takes its width and a gap more.
        assertEquals(1088f - 2 * 8f - 60f - 8f - 272f - 8f,
            workspaceKeyBarWidth(1088f, UiSize.Medium, m.outerX.value, m.gap.value, sidebarBesideDp = 272f), 0.01f)
        // The compact style keeps whole pixels round the row: 4, and 2 at the sides of a window that is not compact.
        val c = workspaceMargins(UiSize.Medium, compactStyle = true, compactWindow = false, density = 2.625f)
        assertEquals(4 / 2.625f, c.outerY.value, 0.001f)
        assertEquals(2 / 2.625f, c.outerX.value, 0.001f)
        assertEquals(c.outerY, workspaceMargins(UiSize.Medium, compactStyle = true, compactWindow = true, density = 2.625f).outerX)
    }

    @Test fun eachKeyIsNamedForTestsAsTheBoardNamesIt() {
        assertEquals(listOf("key-slash", "key-ctrl", "key-esc", "key-tab", "key-left", "key-down", "key-up", "key-right", "key-backspace"),
            Settings.DEFAULT_KEY_BAR.split(',').map(::keyTestTag))
        assertEquals(listOf("key-backtab", "key-delete", "key-pgup", "key-pgdn", "key-paste"),
            listOf("BackTab", "Delete", "PgUp", "PgDn", "Paste").map(::keyTestTag))
    }

    // #219: Shift+Tab, Delete and Paste.

    @Test fun shiftTabIsTabWithShiftAndDeleteIsForwardDelete() {
        assertEquals(KeyEvent.KEYCODE_TAB, KEY_CODES["BackTab"])
        assertEquals(KeyEvent.KEYCODE_FORWARD_DEL, KEY_CODES["Delete"])
        // Paste sends no key: the clipboard goes instead.
        assertNull(KEY_CODES[PasteKey])
        assertEquals("Paste", PasteKey)
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        assertEquals(shift, keyMeta("BackTab"))
        for (key in KEY_CODES.keys - "BackTab") assertEquals(key, 0, keyMeta(key))
    }

    @Test fun anArmedCtrlOrAltJoinsShiftTabAndAnArmedShiftChangesNothing() {
        // What the workspace sends: the key's own meta, with the armed modifiers added ([TerminalInputView.sendKey]).
        fun sent(armed: Set<String>) = keyMeta("BackTab") or stickyMeta(armed)
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        assertEquals(shift, sent(emptySet()))
        assertEquals(shift, sent(setOf("Shift")))
        assertEquals(shift or ctrl, sent(setOf("Ctrl")))
        assertEquals(shift or alt, sent(setOf("Alt")))
        assertEquals(shift or ctrl or alt, sent(setOf("Ctrl", "Alt", "Shift")))
    }

    @Test fun theNewKeysAreEditingAndPagesStayNavigation() {
        for (key in listOf("BackTab", "Delete", "Paste")) assertEquals(key, KeyGroup.Editing, keyGroup(key))
        for (key in listOf("PgUp", "PgDn")) assertEquals(key, KeyGroup.Navigation, keyGroup(key))
    }

    @Test fun deletionRepeatsAndShiftTabPasteAndPagesDoNot() {
        assertTrue("Delete" in REPEAT_KEYS)
        assertTrue("Backspace" in REPEAT_KEYS)
        for (key in listOf("BackTab", "Paste", "PgUp", "PgDn", "Tab", "Enter")) assertFalse(key, key in REPEAT_KEYS)
    }

    @Test fun theNewKeysAreOfferedButNotOnANewBar() {
        for (key in listOf("BackTab", "Delete", "Paste", "PgUp", "PgDn")) assertTrue(key, key in Settings.ALL_KEYS)
        assertEquals("/,Ctrl,Esc,Tab,Left,Down,Up,Right,Backspace", Settings.DEFAULT_KEY_BAR)
        // A bar saved before stays as it was: none of them is added.
        assertEquals(listOf("Ctrl", "Esc"), readKeyOrder("Ctrl,Esc", ordered = true))
    }

    @Test fun aPickedNewKeyGoesBeforeABackspaceAtTheEnd() {
        val bar = Settings.DEFAULT_KEY_BAR.split(',')
        for (key in listOf("BackTab", "Delete", "Paste")) {
            val picked = toggleKey(bar, key)
            assertEquals(key, bar.dropLast(1) + key + "Backspace", picked)
            assertEquals(key, bar, toggleKey(picked, key))
        }
        // Without Backspace at the end, the key goes last.
        assertEquals(listOf("Up", "Delete"), toggleKey(listOf("Up"), "Delete"))
        assertEquals(listOf("Up", "Backspace", "Esc", "Paste"), toggleKey(listOf("Up", "Backspace", "Esc"), "Paste"))
    }

    /** #213: Space is typed, an Editing key sent by its keycode, so an armed Ctrl, Alt or Shift goes with it. */
    @Test fun spaceIsAnEditingKeySentByItsKeycodeThatDoesNotRepeat() {
        assertTrue("Space" in Settings.ALL_KEYS)
        assertEquals(KeyGroup.Editing, keyGroup("Space"))
        assertEquals(android.view.KeyEvent.KEYCODE_SPACE, KEY_CODES["Space"])
        // Sent with its character, or the core would type nothing for it without Ctrl or Alt.
        assertEquals(' '.code, barKeyChar(KEY_CODES.getValue("Space")))
        for (key in KEY_CODES.keys - "Space") assertEquals(key, 0, barKeyChar(KEY_CODES.getValue(key)))
        assertFalse("a held Space types one space", "Space" in REPEAT_KEYS)
        assertEquals("SPACE", keyName("Space"))
        assertEquals("Space", spokenKeyName("Space"))
        assertEquals("key-space", keyTestTag("Space"))
        assertEquals("space", keyTagId("Space"))
        assertEquals(listOf("/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Space", "Backspace"),
            toggleKey(Settings.DEFAULT_KEY_BAR.split(','), "Space"))
        // A saved bar has no Space until it is picked.
        assertFalse("Space" in Settings.DEFAULT_KEY_BAR.split(','))
    }
}
