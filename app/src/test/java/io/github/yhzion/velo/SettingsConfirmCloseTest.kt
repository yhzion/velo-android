package io.github.yhzion.velo

import io.github.yhzion.velo.ui.ConfirmClose
import org.junit.Assert.assertEquals
import org.junit.Test

/** Confirm before closing (Settings › Interface, #1333): Automatic, as in Rex, until the person picks another, and the choice is kept. */
class SettingsConfirmCloseTest {
    @Test fun automaticIsTheDefault() = assertEquals(ConfirmClose.Automatic, Settings(FakePrefs()).confirmClose)

    @Test fun theChoiceStaysAsThePersonLeftIt() {
        val prefs = FakePrefs()
        for (choice in ConfirmClose.entries) {
            Settings(prefs).saveConfirmClose(choice)
            assertEquals(choice, Settings(prefs).confirmClose)
        }
    }

    @Test fun aMissingOrUnknownSavedValueIsAutomatic() {
        for (saved in listOf(null, "", "ask", "Never")) assertEquals(ConfirmClose.Automatic, ConfirmClose.parse(saved))
        val prefs = FakePrefs()
        prefs.edit().putString("confirmClose", "sometimes").apply()
        assertEquals(ConfirmClose.Automatic, Settings(prefs).confirmClose)
    }

    @Test fun theChoicesAreRexsInRexsOrder() {
        assertEquals(listOf("Never", "Automatic", "Always"), ConfirmClose.entries.map { it.label })
        assertEquals(listOf("never", "automatic", "always"), ConfirmClose.entries.map { it.saved })
    }
}
