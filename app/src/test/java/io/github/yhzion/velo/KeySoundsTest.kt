package io.github.yhzion.velo

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.ui.KeyCapGroup
import io.github.yhzion.velo.ui.KeyMoment
import io.github.yhzion.velo.ui.KeyStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The gate of the key sounds (#385): a key's stroke reaches the core, and the core's stream is open, only while the app
 * is in front, the setting is on, the phone rings and a key bar is on screen (or a sound is being tried). The core is a
 * fake ([FakeKeySoundCore]): its gate rule is the core's own, and which sound a moment makes is what each test says.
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
    private var savedSound = "hand"
    private var savedVolume = "medium"
    /** The clock a held key's ticks are counted in. */
    private var now = 10_000L
    private val sounds = KeySounds(app, core, enabled = { settingOn }, sound = { savedSound }, volume = { savedVolume }, uptimeMillis = { now }) { call ->
        if (holdSystemCalls) heldCalls += call else call()
    }
    /** The workspace's key bar, on screen unless a test takes it away. */
    private val bar = Any()

    init {
        sounds.barShown(bar, true)
        // What the core's table says for the keys these tests press (the table itself is tested in the core).
        core.sounds[FakeKeySoundCore.Moment("Tab", KeyMoment.Down)] = KeySoundAnswer.Play(KeyVoice.Base)
        core.sounds[FakeKeySoundCore.Moment("Tab", KeyMoment.Up)] = KeySoundAnswer.Play(KeyVoice.Release)
        core.sounds[FakeKeySoundCore.Moment("Enter", KeyMoment.Down)] = KeySoundAnswer.Play(KeyVoice.Enter)
        core.sounds[FakeKeySoundCore.Moment("Backspace", KeyMoment.Down)] = KeySoundAnswer.Play(KeyVoice.Base)
        core.sounds[FakeKeySoundCore.Moment("Backspace", KeyMoment.Repeat)] = KeySoundAnswer.Tick
        core.sounds[FakeKeySoundCore.Moment("Left", KeyMoment.Repeat)] = KeySoundAnswer.Tick
    }

    private fun stroke(key: String, moment: KeyMoment, at: Float = 0.5f, latched: Boolean = false, group: KeyCapGroup = KeyCapGroup.Base) =
        sounds.stroke(KeyStroke(key, group, moment, latched), at)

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

    /** A finger lands on Tab, a quarter of the way across the bar. */
    private fun press() = stroke("Tab", KeyMoment.Down, at = 0.25f)

    /** A held Backspace sends itself again, in the middle of the bar. */
    private fun repeat() = stroke("Backspace", KeyMoment.Repeat)

    @Test fun inFrontWithTheSettingOnAndThePhoneRingingThePressReachesTheCore() {
        comeToFront()
        assertEquals(listOf("open"), core.streamAsks)

        press()
        stroke("Enter", KeyMoment.Down, at = 1f)
        repeat()

        assertEquals(listOf(KeyVoice.Base to 0.25f, KeyVoice.Enter to 1f), core.played)
        assertEquals(listOf(FakeKeySoundCore.Tick(KeySoundNative.NO_HOLD, now, 0.5f)), core.ticks)
        // The stream was asked for once, not at every press.
        assertEquals(listOf("open"), core.streamAsks)
    }

    @Test fun theCoreIsAskedWithTheFacts() {
        comeToFront(AudioManager.RINGER_MODE_VIBRATE)
        core.asked.clear()

        press()
        assertEquals(FakeKeySoundCore.Asked(foreground = true, enabled = true, ringerMode = AudioManager.RINGER_MODE_VIBRATE, barShown = true, previewing = false), core.asked.single())

        settingOn = false
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        assertEquals(FakeKeySoundCore.Asked(foreground = true, enabled = false, ringerMode = AudioManager.RINGER_MODE_NORMAL, barShown = true, previewing = false), core.asked.last())

        sounds.barShown(bar, false)
        assertEquals(FakeKeySoundCore.Asked(foreground = true, enabled = false, ringerMode = AudioManager.RINGER_MODE_NORMAL, barShown = false, previewing = false), core.asked.last())
    }

    @Test fun theCoreDecidesNotTheGate() {
        // Every fact says yes, and the core says no: nothing opens and nothing plays.
        core.answer = { false }
        comeToFront()
        press()
        repeat()

        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertTrue(core.ticks.isEmpty())
    }

    @Test fun withTheSettingOffNothingOpensAndNoPressReachesTheCore() {
        settingOn = false
        comeToFront()
        press()
        repeat()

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
        repeat()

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
        repeat()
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

    // ---- The key bar ----

    @Test fun withNoKeyBarOnScreenNoStreamIsOpenAndAStrokeIsNotHeard() {
        sounds.barShown(bar, false)
        comeToFront()
        assertTrue(core.streamAsks.isEmpty())
        press()
        assertTrue(core.played.isEmpty())

        // The bar comes on screen: the stream opens for it, and closes as it goes.
        sounds.barShown(bar, true)
        assertEquals(listOf("open"), core.streamAsks)
        press()
        assertEquals(1, core.played.size)
        sounds.barShown(bar, false)
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    @Test fun theStreamStaysOpenWhileAnyBarIsOnScreen() {
        comeToFront()
        val tryIt = Any()
        sounds.barShown(tryIt, true)
        // Saying so twice is saying so once.
        sounds.barShown(tryIt, true)
        sounds.barShown(bar, false)
        assertEquals(listOf("open"), core.streamAsks)

        sounds.barShown(tryIt, false)
        assertEquals(listOf("open", "close"), core.streamAsks)
        // A bar that goes twice, or one never shown, changes nothing.
        sounds.barShown(tryIt, false)
        sounds.barShown(Any(), false)
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    @Test fun twoBarsThatAreEqualAreStillTwo() {
        // Owners are told apart by who they are, not by what they equal.
        comeToFront()
        val one = "bar"
        val other = String(one.toCharArray())
        sounds.barShown(bar, false)
        sounds.barShown(one, true)
        sounds.barShown(other, true)
        sounds.barShown(one, false)
        assertTrue(core.open)
        sounds.barShown(other, false)
        assertFalse(core.open)
    }

    // ---- A stroke's sound ----

    @Test fun aStrokePlaysWhatTheCoresTableSaysWhereTheKeyIs() {
        comeToFront()
        core.sounds[FakeKeySoundCore.Moment("Ctrl", KeyMoment.Up, latched = false)] = KeySoundAnswer.Play(KeyVoice.ModifierLatch)
        core.sounds[FakeKeySoundCore.Moment("Ctrl", KeyMoment.Up, latched = true)] = KeySoundAnswer.Play(KeyVoice.ModifierUnlatch)

        stroke("Tab", KeyMoment.Down, at = 0.1f)
        stroke("Tab", KeyMoment.Up, at = 0.1f)
        stroke("Ctrl", KeyMoment.Up, at = 0.9f, latched = false, group = KeyCapGroup.Modifier)
        stroke("Ctrl", KeyMoment.Up, at = 0.9f, latched = true, group = KeyCapGroup.Modifier)

        assertEquals(
            listOf(KeyVoice.Base to 0.1f, KeyVoice.Release to 0.1f, KeyVoice.ModifierLatch to 0.9f, KeyVoice.ModifierUnlatch to 0.9f),
            core.played,
        )
        // The table was asked with the key, the moment and the latch, each time.
        assertEquals(
            listOf(
                FakeKeySoundCore.Moment("Tab", KeyMoment.Down), FakeKeySoundCore.Moment("Tab", KeyMoment.Up),
                FakeKeySoundCore.Moment("Ctrl", KeyMoment.Up, false), FakeKeySoundCore.Moment("Ctrl", KeyMoment.Up, true),
            ),
            core.soundAsks,
        )
    }

    @Test fun aMomentTheTableGivesNoSoundIsSilent() {
        comeToFront()
        // A touch that became a scroll, and a key the test named no answer for.
        stroke("Tab", KeyMoment.Cancel)
        stroke("F13", KeyMoment.Down)
        assertTrue(core.played.isEmpty())
        assertTrue(core.ticks.isEmpty())
        assertEquals(2, core.soundAsks.size)
    }

    @Test fun aStrokeThatMayNotBeHeardDoesNotAskTheTable() {
        settingOn = false
        comeToFront()
        press()
        repeat()
        assertTrue(core.soundAsks.isEmpty())
    }

    private fun tick(hold: Long, at: Long, place: Float = 0.5f) = FakeKeySoundCore.Tick(hold, at, place)

    @Test fun aHeldKeysTicksCarryTheRunTheCoreGaveWithTheOneBefore() {
        comeToFront()
        stroke("Backspace", KeyMoment.Down)
        // The hold's first send, then one every 60 ms as the key bar's clock has them.
        now += 380
        repeat()
        now += 60
        repeat()
        now += 60
        repeat()

        // The first tick starts a run; each one after it hands back what the core gave with the last, and tells the
        // time. Which tick plays, and how long ago the first was, the core works out from that.
        assertEquals(listOf(tick(KeySoundNative.NO_HOLD, 10_380), tick(100, 10_440), tick(101, 10_500)), core.ticks)
        // The press itself was heard once, as a press.
        assertEquals(listOf(KeyVoice.Base to 0.5f), core.played)
    }

    @Test fun aNewHoldStartsItsTicksAfresh() {
        comeToFront()
        repeat()
        now += 60
        repeat()
        // The finger leaves, and comes down again: the next hold's first tick starts a run.
        stroke("Backspace", KeyMoment.Up)
        now += 500
        stroke("Backspace", KeyMoment.Down)
        now += 380
        repeat()
        assertEquals(KeySoundNative.NO_HOLD, core.ticks.last().hold)

        // A touch taken away ends the run too, and so does a moment the core gives no sound.
        now += 60
        repeat()
        stroke("Backspace", KeyMoment.Cancel)
        now += 60
        repeat()
        assertEquals(KeySoundNative.NO_HOLD, core.ticks.last().hold)
        assertEquals(5, core.ticks.size)
    }

    @Test fun eachHeldKeyKeepsItsOwnRun() {
        comeToFront()
        repeat()
        now += 30
        stroke("Left", KeyMoment.Repeat, at = 0.8f)
        now += 30
        repeat()
        now += 30
        stroke("Left", KeyMoment.Repeat, at = 0.8f)

        assertEquals(
            listOf(tick(KeySoundNative.NO_HOLD, 10_000), tick(KeySoundNative.NO_HOLD, 10_030, 0.8f), tick(100, 10_060), tick(101, 10_090, 0.8f)),
            core.ticks,
        )
    }

    @Test fun aRunOfTicksDoesNotOutliveTheStream() {
        comeToFront()
        repeat()
        now += 60
        repeat()
        // The phone is silenced mid-hold, and rings again while the key is still down.
        ringerChanges(AudioManager.RINGER_MODE_SILENT)
        now += 60
        repeat()
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        now += 60
        repeat()
        assertEquals(3, core.ticks.size)
        assertEquals(KeySoundNative.NO_HOLD, core.ticks.last().hold)
    }

    // ---- An output too slow ----

    @Test fun whetherTheOutputIsTooSlowIsReadOnceTheCoreHasJudgedTheStream() {
        assertFalse(sounds.outputSlow)
        core.slow = true
        comeToFront()
        // Just opened: not judged yet, and not asked yet.
        assertFalse(sounds.outputSlow)
        assertEquals(0, core.slowAsks)
        pass(core.readAfterMillis - 1)
        assertFalse(sounds.outputSlow)
        pass(1)
        assertTrue(sounds.outputSlow)
    }

    @Test fun aStrokeFindsAnOutputThatTurnedSlowOrFastAgain() {
        comeToFront()
        pass(core.readAfterMillis)
        assertFalse(sounds.outputSlow)
        // Bluetooth came: the core replaced the stream and judged the new one slow. The next stroke finds out.
        core.slow = true
        press()
        assertTrue(sounds.outputSlow)
        core.slow = false
        press()
        assertFalse(sounds.outputSlow)
    }

    @Test fun theOutputIsReadAgainAtEachTimeTheCoreGivesNotAtAFixedOne() {
        // The first read is set as the stream opens, at the time the core gives then (330 ms).
        comeToFront()
        core.readAfterMillis = 120
        core.slow = true
        pass(329)
        assertEquals(0, core.slowAsks)
        pass(1)
        assertEquals(1, core.slowAsks)
        assertTrue(sounds.outputSlow)
        // The next read is set at the time the core gave by then (120 ms), and the one after at the time it gives next.
        core.readAfterMillis = 300
        pass(119)
        assertEquals(1, core.slowAsks)
        pass(1)
        assertEquals(2, core.slowAsks)
        pass(299)
        assertEquals(2, core.slowAsks)
        pass(1)
        assertEquals(3, core.slowAsks)
    }

    @Test fun aStreamTheCoreOpensAnewIsFoundWithNoStroke() {
        // The page is open: the stream was judged fast, and the core looks at a judged stream every 500 ms.
        comeToFront()
        core.readAfterMillis = 500
        pass(330)
        assertFalse(sounds.outputSlow)
        // Bluetooth came: the core cut the stream off and opened another, which it judges 300 ms later. The next look
        // sees what the core says of the stream by then; no key is pressed.
        core.slow = true
        core.readAfterMillis = 330
        pass(499)
        assertFalse("the look is not due yet", sounds.outputSlow)
        pass(1)
        assertTrue(sounds.outputSlow)
        // Judged: the pace is slow again. The phone's ringer goes back to normal: the output is fast again.
        core.readAfterMillis = 500
        pass(330)
        core.slow = false
        pass(499)
        assertTrue(sounds.outputSlow)
        pass(1)
        assertFalse(sounds.outputSlow)
        assertTrue("no key was pressed", core.played.isEmpty() && core.ticks.isEmpty())
    }

    @Test fun theLooksStopWithTheStreamAndStartAgainWithTheNextOne() {
        core.slow = true
        comeToFront()
        pass(330)
        assertTrue(sounds.outputSlow)
        sounds.barShown(bar, false)
        val asks = core.slowAsks
        pass(5_000)
        assertEquals("nobody looks at a stream that is closed", asks, core.slowAsks)
        // A stream that opens anew starts the looks again, at the time the core gives it.
        core.slow = false
        core.readAfterMillis = 330
        sounds.barShown(bar, true)
        pass(329)
        assertEquals(asks, core.slowAsks)
        pass(1)
        assertEquals(asks + 1, core.slowAsks)
        assertFalse(sounds.outputSlow)
    }

    @Test fun withNoStreamNothingPausesAndNothingIsLeftToAsk() {
        core.slow = true
        comeToFront()
        pass(core.readAfterMillis)
        assertTrue(sounds.outputSlow)
        // The bar goes: no stream, so nothing pauses.
        sounds.barShown(bar, false)
        assertFalse(sounds.outputSlow)

        // A stream that closed before it was judged is not asked about afterwards.
        sounds.barShown(bar, true)
        sounds.barShown(bar, false)
        val asks = core.slowAsks
        pass(core.readAfterMillis * 2)
        assertEquals(asks, core.slowAsks)
        assertFalse(sounds.outputSlow)
    }

    // ---- Which sound, how loud ----

    @Test fun theStreamOpensWithTheSoundAndTheVolumeSaved() {
        savedSound = "felt"
        savedVolume = "loud"
        comeToFront()
        assertEquals(listOf("sound felt", "volume loud", "open"), core.calls)
    }

    @Test fun aSoundPickedWhileTheStreamIsOpenIsSetAtOnce() {
        comeToFront()
        core.calls.clear()
        savedSound = "blue"
        sounds.settingChanged()
        assertEquals(listOf("sound blue", "volume medium"), core.calls)

        savedVolume = "soft"
        sounds.settingChanged()
        assertEquals("soft", core.volumeSet)
        // The stream stayed as it was.
        assertEquals(listOf("open"), core.streamAsks)
    }

    @Test fun aSoundPickedWithNoStreamWaitsForTheNextOne() {
        sounds.barShown(bar, false)
        comeToFront()
        savedSound = "domes"
        sounds.settingChanged()
        assertTrue(core.calls.isEmpty())

        sounds.barShown(bar, true)
        assertEquals(listOf("sound domes", "volume medium", "open"), core.calls)
    }

    @Test fun theSwitchTurnedOnOpensTheStreamWithWhatIsSavedOnce() {
        settingOn = false
        comeToFront()
        settingOn = true
        savedSound = "water"
        sounds.settingChanged()
        assertEquals(listOf("sound water", "volume medium", "open"), core.calls)
    }

    // ---- Trying a sound in the settings ----

    /** Lets [millis] of the main thread's time pass. */
    private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis))

    @Test fun aPreviewOpensTheStreamForItselfPlaysTheSoundNamedAndClosesAMomentLater() {
        // In the settings: no key bar on screen.
        sounds.barShown(bar, false)
        comeToFront()
        assertTrue(core.calls.isEmpty())

        sounds.preview("red", "loud")
        // The stream opens with the sound tried, so its voices are made once, and plays it once.
        assertEquals(listOf("sound red", "volume loud", "open", "preview"), core.calls)
        assertEquals(FakeKeySoundCore.Asked(foreground = true, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, barShown = false, previewing = true), core.asked.last())

        // It lingers as long as the core says, for the next try.
        pass(core.previewLingerMillis - 1)
        assertTrue(core.open)
        pass(1)
        assertFalse(core.open)
        assertEquals(1, core.previews)
    }

    @Test fun aSecondPreviewFindsTheStreamOpenAndKeepsItOpenFromThen() {
        sounds.barShown(bar, false)
        comeToFront()
        sounds.preview("red", "medium")
        pass(1_500)
        sounds.preview("blue", "medium")
        assertEquals(listOf("open"), core.streamAsks)
        assertEquals("blue", core.soundSet)
        assertEquals(2, core.previews)

        // The first preview's time is up: the second one's is not.
        pass(600)
        assertTrue(core.open)
        pass(1_400)
        assertFalse(core.open)
    }

    @Test fun afterAPreviewOnAScreenWithAKeyBarTheSoundSavedIsBack() {
        comeToFront()
        core.calls.clear()
        sounds.preview("domes", "soft")
        assertEquals(listOf("sound domes", "volume soft", "preview"), core.calls)
        // A key pressed meanwhile is heard in the sound being tried.
        press()
        assertEquals("domes", core.soundSet)

        pass(core.previewLingerMillis)
        assertEquals("hand", core.soundSet)
        assertEquals("medium", core.volumeSet)
        // The bar is still there: the stream never closed.
        assertEquals(listOf("open"), core.streamAsks)
    }

    @Test fun aPreviewIsNotHeardWithTheSettingOffOnASilentPhoneOrBehind() {
        sounds.barShown(bar, false)
        settingOn = false
        comeToFront()
        sounds.preview("red", "loud")
        assertTrue(core.calls.isEmpty())

        settingOn = true
        ringerChanges(AudioManager.RINGER_MODE_VIBRATE)
        sounds.preview("red", "loud")
        ringerChanges(AudioManager.RINGER_MODE_SILENT)
        sounds.preview("red", "loud")
        assertTrue(core.calls.isEmpty())

        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        sounds.foreground(false)
        settle()
        sounds.preview("red", "loud")
        assertTrue(core.calls.isEmpty())
        // Nothing was left lingering by the tries that were refused.
        pass(core.previewLingerMillis)
        comeToFront()
        assertTrue(core.calls.isEmpty())
    }

    @Test fun aPreviewRefusedDoesNotKeepAnEarlierOnesStreamOpen() {
        sounds.barShown(bar, false)
        comeToFront()
        sounds.preview("red", "loud")
        assertTrue(core.open)
        // The phone is silenced: the stream closes, and a try now is refused.
        ringerChanges(AudioManager.RINGER_MODE_SILENT)
        assertFalse(core.open)
        sounds.preview("blue", "loud")
        assertEquals(1, core.previews)
        // It rings again with no bar and nothing being tried: no stream.
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        assertFalse(core.open)
    }

    @Test fun goingBehindEndsAPreviewsHoldOnTheStream() {
        sounds.barShown(bar, false)
        comeToFront()
        sounds.preview("red", "loud")
        assertTrue(core.open)
        // Behind, and back within the two seconds: no key bar and nothing tried anew, so no stream.
        sounds.foreground(false)
        settle()
        pass(500)
        comeToFront()
        assertEquals(listOf("open", "close"), core.streamAsks)
        pass(core.previewLingerMillis)
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    @Test fun theSwitchTurnedOffMidPreviewClosesTheStream() {
        sounds.barShown(bar, false)
        comeToFront()
        sounds.preview("red", "loud")
        settingOn = false
        sounds.settingChanged()
        assertFalse(core.open)
        // The linger's end finds nothing to do.
        pass(core.previewLingerMillis)
        assertEquals(listOf("open", "close"), core.streamAsks)
    }

    // ---- The ringer mode, for a screen that tells why nothing sounds ----

    @Test fun theRingerModeTheGateGoesByCanBeRead() {
        assertEquals(KeySoundNative.RINGER_UNKNOWN, sounds.ringerMode)
        comeToFront(AudioManager.RINGER_MODE_VIBRATE)
        assertEquals(AudioManager.RINGER_MODE_VIBRATE, sounds.ringerMode)
        ringerChanges(AudioManager.RINGER_MODE_NORMAL)
        assertEquals(AudioManager.RINGER_MODE_NORMAL, sounds.ringerMode)
        // Behind, nobody knows: it is read again on the way back.
        sounds.foreground(false)
        assertEquals(KeySoundNative.RINGER_UNKNOWN, sounds.ringerMode)
    }

    @Test fun theRingerModeIsComposeStateAReaderIsToldOf() {
        comeToFront(AudioManager.RINGER_MODE_SILENT)
        val seen = mutableListOf<Int>()
        val observer = androidx.compose.runtime.snapshots.Snapshot.registerApplyObserver { changed, _ -> if (changed.isNotEmpty()) seen += sounds.ringerMode }
        try {
            ringerChanges(AudioManager.RINGER_MODE_NORMAL)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            assertEquals(listOf(AudioManager.RINGER_MODE_NORMAL), seen)
        } finally {
            observer.dispose()
        }
    }

    // ---- The app's own gate ----

    /**
     * A controller's gate reads the ringer on the app's own system-call thread: lets that thread run what it was
     * handed, then the main thread what that posted.
     */
    private fun settleSystemCalls() {
        val ran = java.util.concurrent.CountDownLatch(1)
        SystemCalls.submit { ran.countDown() }
        assertTrue(ran.await(5, java.util.concurrent.TimeUnit.SECONDS))
        settle()
    }

    private fun controller() = AppController(app, io.github.yhzion.velo.ui.FakeRailRules(), io.github.yhzion.velo.ui.FakeRailTapJudges()::make, io.github.yhzion.velo.ui.FakeRailShake(), core)

    @Test fun aControllersGateFollowsTheKeySoundsSwitch() {
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val controller = controller()
        try {
            controller.resumedActivities++
            settleSystemCalls()
            controller.keySounds.barShown(bar, true)
            // On until turned off, and the sound and the volume are the defaults.
            assertTrue(core.asked.last().run { foreground && enabled && barShown })
            assertEquals(listOf("sound hand", "volume medium", "open"), core.calls)

            controller.settings.saveKeySounds(false)
            assertFalse(controller.settings.keySounds)
            assertEquals(listOf("open", "close"), core.streamAsks)
            controller.keySounds.stroke(KeyStroke("Tab", KeyCapGroup.Base, KeyMoment.Down, false), 0.5f)
            assertTrue(core.played.isEmpty())

            controller.settings.saveKeySounds(true)
            assertEquals(listOf("open", "close", "open"), core.streamAsks)
            controller.keySounds.stroke(KeyStroke("Tab", KeyCapGroup.Base, KeyMoment.Down, false), 0.5f)
            assertEquals(listOf(KeyVoice.Base to 0.5f), core.played)

            controller.resumedActivities--
            settle()
            assertFalse(core.asked.last().foreground)
            assertFalse(core.open)
        } finally {
            controller.destroy()
        }
    }

    @Test fun aControllersGatePlaysTheSoundAndTheVolumeSavedAndFollowsThemAsTheyChange() {
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val first = controller()
        try {
            assertEquals("hand", first.settings.keySound)
            assertEquals("medium", first.settings.keySoundVolume)
            first.resumedActivities++
            settleSystemCalls()
            first.keySounds.barShown(bar, true)
            core.calls.clear()

            first.settings.saveKeySound("blue")
            assertEquals("blue", first.settings.keySound)
            assertEquals("blue", core.soundSet)
            first.settings.saveKeySoundVolume("loud")
            assertEquals("loud", first.settings.keySoundVolume)
            assertEquals("loud", core.volumeSet)
            assertEquals(listOf("open"), core.streamAsks)
        } finally {
            first.destroy()
        }

        // Saved: the next start of the app opens its stream with them.
        core.calls.clear()
        core.streamAsks.clear()
        val second = controller()
        try {
            assertEquals("blue", second.settings.keySound)
            assertEquals("loud", second.settings.keySoundVolume)
            second.resumedActivities++
            settleSystemCalls()
            second.keySounds.barShown(bar, true)
            assertEquals(listOf("sound blue", "volume loud", "open"), core.calls)
        } finally {
            second.destroy()
        }
    }
}
