package io.github.yhzion.velo

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DialSoundTest {
    @Test fun aDetentKeepsItsPositionAndFirstTickIntensityAndHonorsTheSetting() {
        val app: Application = ApplicationProvider.getApplicationContext()
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        val core = FakeKeySoundCore()
        var enabled = true
        var now = 1_000L
        val sounds = KeySounds(app, core, { enabled }, uptimeMillis = { now }) { call -> call() }
        sounds.barShown(Any(), true)
        sounds.foreground(true)
        shadowOf(Looper.getMainLooper()).idle()

        sounds.dialTick(.15f)
        now += 24
        sounds.dialTick(.85f)
        enabled = false
        sounds.dialTick(.85f)
        enabled = true
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(
            FakeKeySoundCore.Tick(KeySoundNative.NO_HOLD, 1_000L, .15f),
            FakeKeySoundCore.Tick(KeySoundNative.NO_HOLD, 1_024L, .85f),
        ), core.ticks)
        sounds.release()
    }
}
