package io.github.yhzion.velo

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The gate of the key sounds (#385): a press reaches the core, and the core's stream is open, only while the app is in
 * front, the setting is on and the phone rings. The core is a fake ([FakeKeySoundCore]); its rule is the core's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeySoundsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val core = FakeKeySoundCore()
    private var settingOn = true
    /** The calls to system_server the gate handed over and that did not run yet ([holdSystemCalls]). */
    private val heldCalls = ArrayDeque<() -> Unit>()
    private var holdSystemCalls = false
    private val sounds = KeySounds(app, core, enabled = { settingOn }) { call -> if (holdSystemCalls) heldCalls += call else call() }

    /** Lets what was posted to the main thread run: the ringer mode read off it, a broadcast. */
    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    private fun comeToFront(ringerMode: Int = AudioManager.RINGER_MODE_NORMAL) {
        audio.ringerMode = ringerMode
        sounds.foreground(true)
        settle()
    }

    /** The phone's ringer changed, as Android tells it. */
    private fun ringerChanges(mode: Int) {
        audio.ringerMode = mode
        app.sendBroadcast(Intent(AudioManager.RINGER_MODE_CHANGED_ACTION).putExtra(AudioManager.EXTRA_RINGER_MODE, mode))
        settle()
    }

    private fun press() = sounds.play(KeyVoice.Base, 0.25f)

    @Test fun inFrontWithTheSettingOnAndThePhoneRingingThePressReachesTheCore() {
        comeToFront()
        assertEquals(listOf("open"), core.streamAsks)

        press()
        sounds.play(KeyVoice.Enter, 1f)
        sounds.repeatTick(120f, true, 0.5f)

        assertEquals(listOf(KeyVoice.Base to 0.25f, KeyVoice.Enter to 1f), core.played)
        assertEquals(listOf(Triple(120f, true, 0.5f)), core.ticks)
        // The stream was asked for once, not at every press.
        assertEquals(listOf("open"), core.streamAsks)
    }

    @Test fun theCoreIsAskedWithTheThreeFacts() {
        comeToFront(AudioManager.RINGER_MODE_VIBRATE)
        core.asked.clear()

        press()
        assertEquals(FakeKeySoundCore.Asked(foreground = true, enabled = true, ringerMode = AudioManager.RINGER_MODE_VIBRATE), core.asked.single())

        settingOn = false
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        assertEquals(FakeKeySoundCore.Asked(foreground = true, enabled = false, ringerMode = AudioManager.RINGER_MODE_NORMAL), core.asked.last())
    }

    @Test fun theCoreDecidesNotTheGate() {
        // Every fact says yes, and the core says no: nothing opens and nothing plays.
        core.answer = { false }
        comeToFront()
        press()
        sounds.repeatTick(0f, false, 0.5f)

        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertTrue(core.ticks.isEmpty())
    }

    @Test fun withTheSettingOffNothingOpensAndNoPressReachesTheCore() {
        settingOn = false
        comeToFront()
        press()
        sounds.repeatTick(0f, false, 0.5f)

        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertTrue(core.ticks.isEmpty())
    }

    @Test fun inSilentModeNoPressReachesTheCore() {
        comeToFront(AudioManager.RINGER_MODE_SILENT)
        press()

        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
    }

    @Test fun inVibrateModeNoPressReachesTheCore() {
        comeToFront(AudioManager.RINGER_MODE_VIBRATE)
        press()
        sounds.repeatTick(0f, false, 0.5f)

        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertTrue(core.ticks.isEmpty())
    }

    @Test fun behindTheStreamClosesAndNoPressReachesTheCore() {
        comeToFront()
        sounds.foreground(false)
        settle()
        assertEquals(listOf("open", "close"), core.streamAsks)

        press()
        sounds.repeatTick(0f, false, 0.5f)
        assertTrue(core.played.isEmpty())
        assertTrue(core.ticks.isEmpty())
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    @Test fun neverInFrontNothingOpens() {
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        press()
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
    }

    @Test fun theRingerTurnedSilentInFrontClosesTheStreamAndTurnedBackOpensIt() {
        comeToFront()
        ringerChanges(AudioManager.RINGER_MODE_SILENT)
        assertEquals(listOf("open", "close"), core.streamAsks)
        press()
        assertTrue(core.played.isEmpty())

        ringerChanges(AudioManager.RINGER_MODE_VIBRATE)
        assertEquals(listOf("open", "close"), core.streamAsks)

        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        assertEquals(listOf("open", "close", "open"), core.streamAsks)
        press()
        assertEquals(1, core.played.size)
    }

    @Test fun theSettingTurnedOffClosesTheStreamAndTurnedOnOpensIt() {
        comeToFront()
        settingOn = false
        sounds.settingChanged()
        assertEquals(listOf("open", "close"), core.streamAsks)

        settingOn = true
        sounds.settingChanged()
        assertEquals(listOf("open", "close", "open"), core.streamAsks)
    }

    @Test fun aPressFindsTheSettingTurnedOffEvenWhenNobodySaidSo() {
        comeToFront()
        settingOn = false
        press()

        assertTrue(core.played.isEmpty())
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    @Test fun untilTheRingerModeIsReadNothingSounds() {
        // The read waits its turn on the system-call thread: a press meanwhile stays silent, on a ringing phone too.
        holdSystemCalls = true
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        sounds.foreground(true)
        settle()
        press()
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertEquals(KeySoundNative.RINGER_UNKNOWN, core.asked.last().ringerMode)

        heldCalls.removeFirst()()
        settle()
        assertEquals(listOf("open"), core.streamAsks)
        press()
        assertEquals(1, core.played.size)
    }

    @Test fun theRingerTurnedSilentBehindIsFoundOnTheWayBack() {
        comeToFront()
        sounds.foreground(false)
        settle()
        // Behind, the gate does not listen: this change is not heard.
        ringerChanges(AudioManager.RINGER_MODE_SILENT)
        val asksBehind = core.asked.size

        sounds.foreground(true)
        settle()
        press()
        assertEquals(listOf("open", "close"), core.streamAsks)
        assertTrue(core.played.isEmpty())
        assertTrue(core.asked.size > asksBehind)
        assertEquals(AudioManager.RINGER_MODE_SILENT, core.asked.last().ringerMode)
    }

    @Test fun backInFrontNothingSoundsUntilTheRingerModeIsReadAgain() {
        // It rang when the app left; nobody knows what it does now until the read on the way back has run.
        comeToFront()
        sounds.foreground(false)
        settle()
        holdSystemCalls = true
        sounds.foreground(true)
        settle()

        press()
        assertEquals(listOf("open", "close"), core.streamAsks)
        assertTrue(core.played.isEmpty())
    }

    @Test fun aRingerChangeHeardAfterLeavingIsNotKept() {
        // The app left, and its receiver is still registered for a moment (the unregistration waits its turn): a
        // change told then is not remembered as the mode to trust on the way back.
        comeToFront(AudioManager.RINGER_MODE_SILENT)
        holdSystemCalls = true
        sounds.foreground(false)
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        sounds.foreground(true)
        settle()

        press()
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertEquals(KeySoundNative.RINGER_UNKNOWN, core.asked.last().ringerMode)
    }

    @Test fun aReadThatLandsBehindIsNotTrustedOnTheWayBack() {
        // In front on a ringing phone, and gone again before the mode was read: that read's answer lands while the
        // app is behind. The phone is then silenced, unheard. Back in front, with the new read still waiting, the old
        // answer must not be the mode a press goes by.
        holdSystemCalls = true
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        sounds.foreground(true)
        val firstRead = heldCalls.removeFirst()
        sounds.foreground(false)
        heldCalls.clear()
        firstRead()
        settle()
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        sounds.foreground(true)
        settle()

        press()
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertEquals(KeySoundNative.RINGER_UNKNOWN, core.asked.last().ringerMode)
    }

    @Test fun aChangeHeardBeforeTheFirstReadArrivesIsNotUndoneByIt() {
        // The read on the way to the front said "normal"; before its answer reached the main thread the phone was
        // silenced and the receiver, registered before the read, heard of it. The answer comes after, and is older.
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        sounds.foreground(true)
        val receiver = shadowOf(app).registeredReceivers.single { it.intentFilter.hasAction(AudioManager.RINGER_MODE_CHANGED_ACTION) }.broadcastReceiver
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        receiver.onReceive(app, Intent(AudioManager.RINGER_MODE_CHANGED_ACTION).putExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_SILENT))
        // Now the read's answer runs.
        settle()

        press()
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertEquals(AudioManager.RINGER_MODE_SILENT, core.asked.last().ringerMode)

        // The next time in front starts afresh: with nothing heard, its read is what counts.
        sounds.foreground(false)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        sounds.foreground(true)
        settle()
        press()
        assertEquals(listOf("open"), core.streamAsks)
        assertEquals(1, core.played.size)
    }

    @Test fun aRingerModeReadForAnEarlierTimeInFrontIsDropped() {
        // In front on a ringing phone, the read still waiting; then behind; then in front again on a silent one.
        holdSystemCalls = true
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        sounds.foreground(true)
        val firstRead = heldCalls.removeFirst()
        sounds.foreground(false)
        heldCalls.clear()
        firstRead()
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        sounds.foreground(true)
        // The first read's answer (normal) arrives now, during the second time in front.
        settle()

        press()
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
    }

    /** How many receivers the app has registered for the ringer mode's changes. */
    private fun ringerReceivers() = shadowOf(app).registeredReceivers.count { it.intentFilter.hasAction(AudioManager.RINGER_MODE_CHANGED_ACTION) }

    @Test fun theRingerIsListenedToOnlyInFront() {
        assertEquals(0, ringerReceivers())
        comeToFront()
        assertEquals(1, ringerReceivers())
        sounds.foreground(false)
        assertEquals(0, ringerReceivers())
        // Each time in front registers once: nothing piles up.
        comeToFront()
        comeToFront()
        assertEquals(1, ringerReceivers())
        sounds.release()
        assertEquals(0, ringerReceivers())
    }

    @Test fun comingToFrontTwiceOrLeavingTwiceAsksOnce() {
        comeToFront()
        sounds.foreground(true)
        settle()
        assertEquals(listOf("open"), core.streamAsks)

        sounds.foreground(false)
        sounds.foreground(false)
        settle()
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    @Test fun releasedTheStreamClosesAndTheRingerIsNoLongerHeard() {
        comeToFront()
        sounds.release()
        settle()
        assertEquals(listOf("open", "close"), core.streamAsks)
        assertFalse(core.open)

        val asks = core.asked.size
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        assertEquals(asks, core.asked.size)
    }

    @Test fun aControllerKeepsTheSoundsOffUntilTheSettingIsWired() {
        // The Key sounds switch (#382) is not in yet: an activity on screen opens no stream, on a ringing phone.
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val controller = AppController(app, io.github.yhzion.velo.ui.FakeRailRules(), io.github.yhzion.velo.ui.FakeRailTapJudges()::make, io.github.yhzion.velo.ui.FakeRailShake(), core)
        try {
            controller.resumedActivities++
            settle()
            controller.keySounds.play(KeyVoice.Base, 0.5f)
            assertTrue(core.asked.isNotEmpty())
            assertTrue(core.asked.all { it.foreground && !it.enabled })
            assertTrue(core.streamAsks.isEmpty())
            assertTrue(core.played.isEmpty())

            controller.resumedActivities--
            settle()
            assertFalse(core.asked.last().foreground)
        } finally {
            controller.destroy()
        }
    }
}
