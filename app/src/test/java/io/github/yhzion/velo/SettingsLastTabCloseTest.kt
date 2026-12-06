package io.github.yhzion.velo

import io.github.yhzion.velo.ui.LastTabClose
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLastTabCloseTest {
    @Test fun keepingTheSessionIsTheDefault() = assertEquals(LastTabClose.KeepSession, Settings(FakePrefs()).lastTabClose)

    @Test fun theChoiceIsKeptAcrossRestarts() {
        val prefs = FakePrefs()
        Settings(prefs).saveLastTabClose(LastTabClose.CloseSession)
        assertEquals(LastTabClose.CloseSession, Settings(prefs).lastTabClose)
        Settings(prefs).saveLastTabClose(LastTabClose.KeepSession)
        assertEquals(LastTabClose.KeepSession, Settings(prefs).lastTabClose)
    }

    @Test fun anUnknownSavedValueKeepsTheSession() {
        val prefs = FakePrefs()
        prefs.edit().putString("lastTabClose", "ask").apply()
        assertEquals(LastTabClose.KeepSession, Settings(prefs).lastTabClose)
    }
}
