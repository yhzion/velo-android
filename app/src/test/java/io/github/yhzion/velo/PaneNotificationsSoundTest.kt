package io.github.yhzion.velo

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * The sounds alerts make and the sounds played to hear a pick, each on a player of its own (#921): stopping a sound
 * played to hear it ends that one and no sound an alert is making, a sound played to hear it is what an alert of the
 * kind would make (and nothing where that would be silent), each pick ends the sound played to hear before it whatever
 * becomes of the new one, and it does not wait for the pause between alerts' sounds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [HearingMediaPlayer::class])
class PaneNotificationsSoundTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val sounds = PaneNotifications(app, HostStore(app.getSharedPreferences("sounds", Context.MODE_PRIVATE)))

    @Before fun aPhoneThatRings() {
        HearingMediaPlayer.players.clear()
        HearingMediaPlayer.unopenable.clear()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        sounds.createChannels()
    }

    /** The pause between alerts' sounds ([PaneNotifications.play] keeps 300 ms), having passed. */
    private fun aPausePasses() = ShadowSystemClock.advanceBy(Duration.ofMillis(300))

    /** The one player [ask] made, as the last made. */
    private inline fun made(ask: () -> Unit): HearingMediaPlayer {
        val before = HearingMediaPlayer.players.size
        ask()
        assertEquals("one player was made", before + 1, HearingMediaPlayer.players.size)
        return HearingMediaPlayer.players.last()
    }

    /** The player [PaneNotifications.play] made for an alert of [kind], the pause after the last sound having passed. */
    private fun alert(kind: PaneAlertKind, sound: ActivitySound = kind.defaultSound, volume: Float = 1f): HearingMediaPlayer {
        aPausePasses()
        return made { sounds.play(kind, sound, volume) }.also { assertEquals("the alert's sound was started", 1, it.started) }
    }

    /** The player [PaneNotifications.preview] made for [sound] picked to hear [kind]. */
    private fun heard(kind: PaneAlertKind, sound: ActivitySound, volume: Float = 1f): HearingMediaPlayer =
        made { sounds.preview(kind, sound, volume) }.also { assertEquals("the sound played to hear it was started", 1, it.started) }

    @Test fun `stopping a sound played to hear it leaves the sound an alert is making`() {
        val alert = alert(PaneAlertKind.Done)
        val heard = heard(PaneAlertKind.Done, ActivitySound.Ready)
        sounds.stopPreview()
        assertEquals("the sound played to hear it is ended", 1, heard.released)
        assertEquals("the alert's sound is left to finish", 0, alert.released)
        // Where nothing was played to hear it since, a stop ends nothing: not the alert's sound that is making.
        sounds.stopPreview()
        assertEquals(0, alert.released)
        assertEquals(1, heard.released)
    }

    @Test fun `an alert's sound ends the sound played to hear it and the sound of the alert before it`() {
        val first = alert(PaneAlertKind.Done)
        val heard = heard(PaneAlertKind.Done, ActivitySound.Ready)
        val second = alert(PaneAlertKind.Error)
        assertEquals("the pick sounding is ended by an alert's sound", 1, heard.released)
        assertEquals("the alert's sound before it is ended", 1, first.released)
        assertEquals(0, second.released)
        // A stop after that ends nothing more: the alert's sound that is making is not the page's.
        sounds.stopPreview()
        assertEquals(0, second.released)
        assertEquals(1, heard.released)
    }

    @Test fun `alerts' sounds wait for the pause after the last, and sounds played to hear it do not`() {
        val alert = alert(PaneAlertKind.Done)
        val before = HearingMediaPlayer.players.size
        sounds.play(PaneAlertKind.Error, ActivitySound.Error, 1f)
        assertEquals("an alert's sound right after another is not made", before, HearingMediaPlayer.players.size)
        val one = heard(PaneAlertKind.Done, ActivitySound.Ready)
        val two = heard(PaneAlertKind.Error, ActivitySound.Warning)
        assertEquals("each pick is a sound of its own, at once after the last", 1, one.released)
        assertEquals("the alert's sound is not ended by a pick", 0, alert.released)
        assertEquals(0, two.released)
        aPausePasses()
        val next = alert(PaneAlertKind.Error)
        assertEquals(1, two.released)
        assertEquals(1, alert.released)
        assertEquals(0, next.released)
    }

    @Test fun `a sound played to hear it is the sound an alert of the kind makes, at the volume`() {
        val alert = alert(PaneAlertKind.Done, ActivitySound.Success, 0.5f)
        val heard = heard(PaneAlertKind.Done, ActivitySound.Success, 0.5f)
        assertEquals(Uri.parse("android.resource://${app.packageName}/${ActivitySound.Success.resource}"), alert.source)
        assertEquals(alert.source, heard.source)
        assertEquals(alert.gain, heard.gain, 0f)
        assertEquals(0.5f, heard.gain, 0f)
    }

    @Test fun `where the user set the channel's sound in android, an alert and a pick both play that`() {
        // Not the sound a channel starts with, Android's own default notification sound: one the user picked on the channel's page.
        val own = Uri.parse("content://media/external/audio/media/7")
        assertFalse("the user's sound is not the one a channel starts with", AndroidSettings.System.DEFAULT_NOTIFICATION_URI == own)
        val kind = PaneAlertKind.Done
        // What Android does as the user picks a sound there: the channel's sound is the user's, and no app may set it again. The
        // manager keeps the channel itself, so that is what is changed; the lock flags are not public, so one is set by reflection.
        val stored = checkNotNull(manager.getNotificationChannel(kind.channel))
        stored.setSound(own, null)
        NotificationChannel::class.java.getDeclaredMethod("lockFields", Int::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(stored, NotificationChannel::class.java.getField("USER_LOCKED_SOUND").getInt(null))
        assertEquals("the channel as Android keeps it has the user's sound", own, manager.getNotificationChannel(kind.channel).sound)
        val alert = alert(kind, ActivitySound.Success)
        val heard = heard(kind, ActivitySound.Success)
        assertEquals(own, alert.source)
        assertEquals("a pick is heard as the alert sounds, not as the sound saved", own, heard.source)
    }

    @Test fun `nothing is played to hear it where an alert of the kind would be silent`() {
        val silent = { sound: () -> Unit ->
            val before = HearingMediaPlayer.players.size
            sound()
            assertEquals("no player was made", before, HearingMediaPlayer.players.size)
        }
        val done = PaneAlertKind.Done
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        silent { sounds.preview(done, ActivitySound.Success, 1f) }
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        silent { sounds.preview(done, ActivitySound.Success, 1f) }
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        silent { sounds.preview(done, ActivitySound.Success, 1f) }
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        silent { sounds.preview(done, ActivitySound.Success, 0f) }
        // The kind's channel turned off in Android: an alert of it makes no sound either, where another kind's still does.
        manager.createNotificationChannel(NotificationChannel(done.channel, done.label, NotificationManager.IMPORTANCE_NONE))
        silent { sounds.preview(done, ActivitySound.Success, 1f) }
        silent { sounds.play(done, ActivitySound.Success, 1f) }
        heard(PaneAlertKind.Error, ActivitySound.Warning)
    }

    @Test fun `a pick that would not be heard ends the sound played to hear before it, and no sound an alert is making`() {
        val done = PaneAlertKind.Done
        val error = PaneAlertKind.Error
        // An alert's sound is making throughout: it is for none of these picks to end.
        val alert = alert(done)
        // A sound played to hear Done while the phone rings; then [hold] keeps the kind picked silent, and the pick is made.
        fun endsTheSoundBefore(hold: () -> Unit, letGo: () -> Unit, pick: () -> Unit) {
            val heard = heard(done, ActivitySound.Ready)
            hold()
            val before = HearingMediaPlayer.players.size
            pick()
            assertEquals("no player was made for a pick that would not be heard", before, HearingMediaPlayer.players.size)
            assertEquals("the sound played to hear before it is ended by the pick", 1, heard.released)
            assertEquals("the alert's sound is left to finish", 0, alert.released)
            letGo()
        }
        val ringing = AudioManager.RINGER_MODE_NORMAL
        // The phone on vibrate, on silent and in Do Not Disturb.
        for (mode in listOf(AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT)) {
            endsTheSoundBefore({ audio.ringerMode = mode }, { audio.ringerMode = ringing }) { sounds.preview(error, ActivitySound.Warning, 1f) }
        }
        endsTheSoundBefore(
            { manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) },
            { manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) },
        ) { sounds.preview(error, ActivitySound.Warning, 1f) }
        // The volume at 0, and the kind picked having its channel turned off in Android.
        endsTheSoundBefore({}, {}) { sounds.preview(error, ActivitySound.Warning, 0f) }
        manager.createNotificationChannel(NotificationChannel(error.channel, error.label, NotificationManager.IMPORTANCE_NONE))
        endsTheSoundBefore({}, {}) { sounds.preview(error, ActivitySound.Warning, 1f) }
    }

    @Test fun `a pick whose source cannot be opened ends the sound played to hear before it, and starts nothing`() {
        val alert = alert(PaneAlertKind.Done)
        val heard = heard(PaneAlertKind.Done, ActivitySound.Ready)
        // A sound the user picked whose file is gone: Android throws as the player is given it.
        val gone = Uri.parse("android.resource://${app.packageName}/${ActivitySound.Warning.resource}")
        HearingMediaPlayer.unopenable += gone
        val failed = made { sounds.preview(PaneAlertKind.Error, ActivitySound.Warning, 1f) }
        assertEquals("the sound played to hear before it is ended by the pick", 1, heard.released)
        assertEquals("nothing is started for the pick", 0, failed.started)
        assertEquals("the player that could not be set up is released", 1, failed.released)
        assertEquals("the alert's sound is left to finish", 0, alert.released)
        // A stop after that ends nothing more.
        sounds.stopPreview()
        assertEquals(0, alert.released)
        assertEquals(1, heard.released)
        assertEquals(1, failed.released)
    }

    @Test fun `release ends a sound an alert is making and a sound played to hear it`() {
        val alert = alert(PaneAlertKind.Done)
        val heard = heard(PaneAlertKind.Done, ActivitySound.Ready)
        sounds.release()
        assertEquals(1, alert.released)
        assertEquals(1, heard.released)
    }
}
