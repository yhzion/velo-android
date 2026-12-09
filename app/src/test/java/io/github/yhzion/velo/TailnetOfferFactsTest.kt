package io.github.yhzion.velo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The two facts the sign-in offer reads, kept across the app's processes (#794). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TailnetOfferFactsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = context.getSharedPreferences("velo", Application.MODE_PRIVATE)

    @Test fun theSuffixAndTheJoinSurviveTheNodeStopping() {
        TailnetControlSettings(prefs).sawTailnet("tailnet.example", running = true)
        val cold = TailnetControlSettings(prefs)
        assertEquals("tailnet.example", cold.magicDnsSuffix)
        assertTrue(cold.joined)

        cold.sawTailnet("", running = false)
        assertEquals("tailnet.example", cold.magicDnsSuffix)
        assertTrue("a stopped node does not undo the tailnet", TailnetControlSettings(prefs).joined)
    }

    @Test fun aPhoneThatOnlyStartedALoginHasNotJoinedATailnet() {
        val settings = TailnetControlSettings(prefs)
        settings.sawTailnet("", running = false)
        assertFalse(settings.joined)
        assertFalse(TailnetControlSettings(prefs).joined)
        assertEquals("", settings.magicDnsSuffix)
    }

    @Test fun aSignedInNodeNeverLosesTheSuffixItAlreadyHad() {
        val settings = TailnetControlSettings(prefs)
        settings.sawTailnet("hs.example", running = false)
        settings.signedIn()
        assertEquals("hs.example", settings.magicDnsSuffix)
        assertTrue(settings.joined)
    }

    @Test fun theJoinThatAKeptLoginGivesOutlivesTheLogin() {
        // An install signed in before the fact was kept has a login and no tailnetJoined.
        prefs.edit().putBoolean("tailnetControlLocked", true).commit()
        assertFalse(prefs.contains("tailnetJoined"))
        val settings = TailnetControlSettings(prefs)
        assertTrue(settings.joined)

        settings.signedOut(settings.login, settings.origin)
        assertNull(settings.login)
        assertTrue("a logout and a new process do not undo the tailnet", TailnetControlSettings(prefs).joined)
    }
}
