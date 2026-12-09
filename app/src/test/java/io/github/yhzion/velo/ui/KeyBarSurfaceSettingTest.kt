package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.provider.Settings as AndroidSettings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whether the key bar draws on its surface of its own (#809): the phone's own default is the LG Velvet's
 * alone, the Keyboard settings' switch stands over it, and the debugging flag stands over both while it is
 * set. The switch is saved only when the person chooses, so a changed default still reaches them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyBarSurfaceSettingTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun theVelvetDrawsItsBarOnTheSurfaceByDefaultAndNoOtherPhoneDoes() {
        assertTrue(surfaceKeyBarOn(flag = null, user = null, device = "caymanlm"))
        for (device in listOf("generic", "", "q7q", "CAYMANLM", "caymanlm ", "panther")) {
            assertFalse("$device draws no surface bar by default", surfaceKeyBarOn(null, null, device))
        }
    }

    @Test
    fun theKeyboardSwitchStandsOverThePhonesDefault() {
        // Off by default, turned on: on. On by default, turned off: off.
        assertTrue(surfaceKeyBarOn(null, user = true, device = "generic"))
        assertFalse(surfaceKeyBarOn(null, user = false, device = "caymanlm"))
        assertTrue(surfaceKeyBarOn(null, user = true, device = "caymanlm"))
        assertFalse(surfaceKeyBarOn(null, user = false, device = "generic"))
    }

    @Test
    fun theDebuggingFlagWinsWhileItIsSetAndFallsAwayWhenItIsNot() {
        // adb can put the flag with no rebuild: while it stands, neither the switch nor the phone decides.
        assertTrue(surfaceKeyBarOn(flag = 1, user = false, device = "generic"))
        assertFalse(surfaceKeyBarOn(flag = 0, user = true, device = "caymanlm"))
        // Gone again, they do.
        assertTrue(surfaceKeyBarOn(null, true, "generic"))
        assertTrue(surfaceKeyBarOn(null, null, "caymanlm"))
    }

    @Test
    fun theFlagIsReadFromTheGlobalSettingsOrNotAtAll() {
        assertNull(surfaceKeyBarFlag(context))
        AndroidSettings.Global.putString(context.contentResolver, SurfaceKeyBarSetting, "1")
        assertEquals(1, surfaceKeyBarFlag(context))
        AndroidSettings.Global.putString(context.contentResolver, SurfaceKeyBarSetting, "0")
        assertEquals(0, surfaceKeyBarFlag(context))
        AndroidSettings.Global.putString(context.contentResolver, SurfaceKeyBarSetting, "open sesame")
        assertNull(surfaceKeyBarFlag(context))
        AndroidSettings.Global.putString(context.contentResolver, SurfaceKeyBarSetting, "1")
        assertEquals(true, surfaceKeyBarEnabled(context))
        AndroidSettings.Global.putString(context.contentResolver, SurfaceKeyBarSetting, null)
    }

    @Test
    fun theSwitchIsSavedOnlyWhenThePersonChoosesAndIsReadBack() {
        val prefs = context.getSharedPreferences("key-bar-surface-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val s = io.github.yhzion.velo.Settings(prefs)
        assertNull("no choice yet: the phone's default stands", s.keyBarSurface)
        s.saveKeyBarSurface(false)
        assertEquals(false, s.keyBarSurface)
        assertEquals(false, io.github.yhzion.velo.Settings(prefs).keyBarSurface)
        s.saveKeyBarSurface(true)
        assertEquals(true, s.keyBarSurface)
        assertEquals(true, io.github.yhzion.velo.Settings(prefs).keyBarSurface)
    }
}
