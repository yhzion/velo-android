package io.github.yhzion.velo

import io.github.yhzion.velo.ui.UndoCloseLasts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Undo Close lasts (Appearance › Interface, #793): a minute until the person picks another, and the choice is kept. */
class SettingsUndoCloseTest {
    @Test fun aMinuteIsTheDefault() = assertEquals(UndoCloseLasts.Minute, Settings(FakePrefs()).undoCloseLasts)

    @Test fun theChoiceStaysAsThePersonLeftIt() {
        val prefs = FakePrefs()
        Settings(prefs).saveUndoCloseLasts(UndoCloseLasts.Minutes5)
        assertEquals(UndoCloseLasts.Minutes5, Settings(prefs).undoCloseLasts)
        Settings(prefs).saveUndoCloseLasts(UndoCloseLasts.Off)
        assertEquals(UndoCloseLasts.Off, Settings(prefs).undoCloseLasts)
    }

    @Test fun aMissingOrUnknownSavedValueIsAMinute() {
        for (saved in listOf(null, "", "hour", "60")) assertEquals(UndoCloseLasts.Minute, UndoCloseLasts.parse(saved))
        val prefs = FakePrefs()
        prefs.edit().putString("undoCloseLasts", "hour").apply()
        assertEquals(UndoCloseLasts.Minute, Settings(prefs).undoCloseLasts)
    }

    @Test fun rexsRangeIsOffToFiveMinutesAndOnlyOffAsksForNoHold() {
        assertEquals(listOf("Off", "30 seconds", "1 minute", "2 minutes", "5 minutes"), UndoCloseLasts.entries.map { it.label })
        assertEquals(listOf(0, 30, 60, 120, 300), UndoCloseLasts.entries.map { it.secs })
        assertTrue(UndoCloseLasts.entries.single { it.secs == 0 } == UndoCloseLasts.Off)
    }

    @Test fun everyChoiceIsFoundByTheValueItSaved() {
        for (lasts in UndoCloseLasts.entries) {
            assertEquals(lasts, UndoCloseLasts.parse(lasts.saved))
            assertFalse(lasts.saved.isEmpty())
        }
    }
}
