package io.github.yhzion.velo

import io.github.yhzion.velo.ui.JoystickDelay
import io.github.yhzion.velo.ui.JoystickInterval
import io.github.yhzion.velo.ui.JoystickTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The Arrows key's hold in the settings (#792): the repeat delay and the two intervals, kept across a restart, and the
 * timing the bar is given from them. Until the person chooses, they are today's — Android's long-press timeout and the
 * 60 ms of every held key — so nothing changes by itself.
 */
class SettingsJoystickTest {
    @Test fun untilOneIsChosenTheHoldIsTodaysLongPressTimeoutAndTheBarsSixtyMillis() {
        val settings = Settings(FakePrefs())
        assertEquals(JoystickDelay.System, settings.joystickDelay)
        assertEquals(null, settings.joystickDelay.millis)
        assertEquals(JoystickInterval.Standard, settings.joystickVerticalInterval)
        assertEquals(JoystickInterval.Standard, settings.joystickHorizontalInterval)
        // The phone's own long-press timeout is the view's to say: 1500 here, as accessibility's Touch and hold delay can
        // make it, and not the 400 ms a fixed fallback would give (#792).
        assertEquals(JoystickTiming(1_500, 60, 60), settings.joystickTiming(1_500))
        assertNotEquals(JoystickTiming(400, 60, 60), settings.joystickTiming(1_500))
        // The delay's first choice is the phone's own long-press timeout, which the key waited before there was a setting
        // (#669); the settings give it whatever the fallback is, since the phone's is the view's to say.
        assertEquals(JoystickDelay.System, JoystickDelay.entries.first())
        assertEquals("1500 ms", JoystickDelay.System.label(1_500))
        assertEquals("250 ms", JoystickDelay.Short.label(500))
    }

    @Test fun eachOfTheThreeIsKeptAcrossARestart() {
        val prefs = FakePrefs()
        Settings(prefs).saveJoystickDelay(JoystickDelay.Long)
        Settings(prefs).saveJoystickVerticalInterval(JoystickInterval.Slow)
        Settings(prefs).saveJoystickHorizontalInterval(JoystickInterval.Slowest)
        val restarted = Settings(prefs)
        assertEquals(JoystickDelay.Long, restarted.joystickDelay)
        assertEquals(JoystickInterval.Slow, restarted.joystickVerticalInterval)
        assertEquals(JoystickInterval.Slowest, restarted.joystickHorizontalInterval)
        assertEquals(JoystickTiming(600, 120, 200), restarted.joystickTiming(1_500))
    }

    @Test fun anUnknownSavedValueIsTheDefault() {
        val prefs = FakePrefs()
        prefs.edit().putString("joystickDelay", "fastest").putString("joystickVerticalInterval", "fast")
            .putString("joystickHorizontalInterval", "").apply()
        val settings = Settings(prefs)
        assertEquals(JoystickDelay.System, settings.joystickDelay)
        assertEquals(JoystickInterval.Standard, settings.joystickVerticalInterval)
        assertEquals(JoystickInterval.Standard, settings.joystickHorizontalInterval)
    }

    @Test fun theSavesKeepTheirOwnNamesAndDoNotMoveTheOtherTwo() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveJoystickVerticalInterval(JoystickInterval.Slow)
        // A saved name is the value the settings keep: neither it nor the millis may change once shipped.
        assertEquals("slow", prefs.getString("joystickVerticalInterval", null))
        assertEquals(120L, settings.joystickVerticalInterval.millis)
        assertEquals(JoystickDelay.System, settings.joystickDelay)
        assertEquals(JoystickInterval.Standard, settings.joystickHorizontalInterval)
        assertNotEquals(settings.joystickVerticalInterval.millis, settings.joystickHorizontalInterval.millis)
    }
}
