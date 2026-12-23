package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Test

/** Default folder (Terminal › New Sessions, #1335): none until the person types one, and the one they typed is kept. */
class SettingsNewSessionFolderTest {
    @Test fun noFolderIsTheDefault() = assertEquals("", Settings(FakePrefs()).newSessionFolder)

    @Test fun theFolderIsKeptAcrossRestartsUntilItIsEmptied() {
        val prefs = FakePrefs()
        Settings(prefs).saveNewSessionFolder("/srv/two words")
        assertEquals("/srv/two words", Settings(prefs).newSessionFolder)
        Settings(prefs).saveNewSessionFolder("")
        assertEquals("", Settings(prefs).newSessionFolder)
    }

    // Measured on Rex 1.0.1 and 1.1.0-preview.3: "/srv/app " names no folder, and the shell starts in the home folder.
    @Test fun theSpacesAKeyboardLeavesAroundThePathAreNotKept() {
        val settings = Settings(FakePrefs())
        settings.saveNewSessionFolder("  /srv/app ")
        assertEquals("/srv/app", settings.newSessionFolder)
        settings.saveNewSessionFolder("   ")
        assertEquals("", settings.newSessionFolder)
    }
}
