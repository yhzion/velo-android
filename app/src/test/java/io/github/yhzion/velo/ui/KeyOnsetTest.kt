package io.github.yhzion.velo.ui

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.KeySoundAnswer
import io.github.yhzion.velo.KeySounds
import io.github.yhzion.velo.KeyVoice
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.nextRepeat
import io.github.yhzion.velo.ui.theme.repeatWait
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val Ms = 1_000_000L

/**
 * When each sense of a key's moment starts (#386): on a phone the core aligns, a press and a lift are told to every
 * sense in the frame that draws them, all with one plan; a vibration is asked for when the plan says and a sound is
 * placed where it says, whichever senses are on; a hold's repeats are planned on one beat. On any other phone each
 * sense starts as it is told, as before. The plan itself is the core's (`KeyOnset.zig`, tested there): the rules here
 * only record what they were asked and give the answers each test chose.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyOnsetTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** Stroke rules of a phone that aligns: the moments [moments] tells, and the plans each test chooses. */
    private class AlignedRules(val moments: FakeKeyStrokeRules = FakeKeyStrokeRules()) : KeyStrokeRules {
        data class Asked(val shown: KeyShown, val now: Long, val at: Long, val index: Int, val period: Long, val barSurface: Boolean = false)

        val asked = mutableListOf<Asked>()
        /**
         * The plan for what is asked; by default one that names its question: 30 ms after the frame, or after the
         * [Asked.index]th place 60 ms apart from the first, the vibration 12 ms ahead.
         */
        var plan: (Asked) -> KeyOnset = {
            val base = it.at + it.index * 60 * Ms
            KeyOnset(base + 30 * Ms, base + 18 * Ms, base + 30 * Ms)
        }

        override fun step(state: Int, event: StrokeEvent, repeats: Boolean) = moments.step(state, event, repeats)
        override fun aligns() = true
        override fun onset(
            shown: KeyShown, nowNanos: Long, atNanos: Long, repeatIndex: Int, framePeriodNanos: Long, barSurface: Boolean,
        ): KeyOnset {
            val q = Asked(shown, nowNanos, atNanos, repeatIndex, framePeriodNanos, barSurface)
            asked += q
            return plan(q)
        }
    }

    /** Frames a test sends by hand ([frame]): what waits for the next one runs then. */
    private class ManualFrames(override val periodNanos: Long = 16_666_667L) : KeyFrames {
        val waiting = mutableListOf<(KeyFrame) -> Unit>()
        override fun next(then: (KeyFrame) -> Unit) {
            waiting += then
        }

        fun frame(timeNanos: Long, nowNanos: Long) {
            val due = waiting.toList()
            waiting.clear()
            for (then in due) then(KeyFrame(timeNanos, nowNanos))
        }
    }

    /** A timer that keeps what it is asked to run and when, and runs it only when told. */
    private class HeldTimer : KeyTimer {
        val asked = mutableListOf<Long>()
        private val due = mutableListOf<() -> Unit>()
        override fun at(nanos: Long, block: () -> Unit) {
            asked += nanos
            due += block
        }

        fun runAll() {
            val now = due.toList()
            due.clear()
            now.forEach { it() }
        }
    }

    /** Keeps each stroke told and each vibration asked for. */
    private class RecordingProbe : KeyOnsetProbe {
        val seen = mutableListOf<Pair<KeyStroke, KeyFrame?>>()
        val vibrations = mutableListOf<Long>()
        override fun told(stroke: KeyStroke, frame: KeyFrame?) {
            seen += stroke to frame
        }

        override fun vibrated(stroke: KeyStroke, nanos: Long) {
            vibrations += nanos
        }
    }

    /** One key bar's senses, as the workspace wires them: the feel first, then the sound, through [strokes]. */
    private inner class Bar(
        rules: KeyStrokeRules,
        hapticsOn: Boolean = true,
        soundsOn: Boolean = true,
        feelRules: FakeKeyFeelRules = FakeKeyFeelRules(),
        barSurface: (String) -> Boolean = { false },
    ) {
        var clock = 0L
        val frames = ManualFrames()
        val timer = HeldTimer()
        val haptics = RecordingHapticOutput(supported = 0)
        val core = FakeKeySoundCore()
        val probe = RecordingProbe()
        val feel = KeyFeelPlayer(feelRules, haptics, { hapticsOn }, { true }, later = timer, nanoTime = { clock }, probe = { probe })
        val sounds = KeySounds(app, core, enabled = { soundsOn }, uptimeMillis = { clock / Ms }) { it() }
        val strokes = KeyStrokes({ rules }, { listOf(feel, { s: KeyStroke -> sounds.stroke(s, 0.5f) }) }, { frames }, { clock }, { probe }, barSurface)

        init {
            app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
            sounds.foreground(true)
            shadowOf(Looper.getMainLooper()).idle()
            sounds.barShown(this, true)
            for (moment in listOf(KeyMoment.Down, KeyMoment.Up)) {
                core.sounds[FakeKeySoundCore.Moment("Tab", moment)] = KeySoundAnswer.Play(if (moment == KeyMoment.Down) KeyVoice.Base else KeyVoice.Release)
            }
            core.sounds[FakeKeySoundCore.Moment("Backspace", KeyMoment.Repeat)] = KeySoundAnswer.Tick
        }

        fun touch(key: String, touch: KeyTouch) = strokes.touch(key, KeyCapGroup.Base, touch, repeats = key == "Backspace", latched = false)
    }

    @Test
    fun aPhoneThatDoesNotAlignFeelsAndHearsEachMomentAsItIsTold() {
        val bar = Bar(FakeKeyStrokeRules())
        bar.clock = 1_000 * Ms
        bar.touch("Tab", KeyTouch.Down)
        assertTrue("no frame is waited for", bar.frames.waiting.isEmpty())
        assertEquals("felt at once", listOf(FakeKeyFeelRules.mark(KeyMoment.Down)), bar.haptics.played)
        assertEquals("heard at once", listOf(KeyVoice.Base to 0.5f), bar.core.played)
        assertTrue("played as it always was, by no time", bar.core.timed.isEmpty())
        assertTrue("no vibration waits", bar.timer.asked.isEmpty())
        assertEquals(KeyOnset.AtOnce, bar.probe.seen.single().first.onset)
    }

    @Test
    fun aPressIsToldInTheFrameThatDrawsItEverySenseWithOnePlan() {
        val rules = AlignedRules()
        val bar = Bar(rules)
        bar.clock = 1_000 * Ms
        bar.touch("Tab", KeyTouch.Down)
        assertTrue("nothing is felt or heard before the frame", bar.haptics.played.isEmpty() && bar.core.played.isEmpty() && bar.timer.asked.isEmpty())

        bar.clock = 1_009 * Ms
        bar.frames.frame(timeNanos = 1_008 * Ms, nowNanos = 1_009 * Ms)
        assertEquals("planned from the frame's time, in its callback", listOf(AlignedRules.Asked(KeyShown.Press, 1_009 * Ms, 1_008 * Ms, 0, 16_666_667L)), rules.asked)
        val plan = KeyOnset(1_038 * Ms, 1_026 * Ms, 1_038 * Ms)
        val (stroke, frame) = bar.probe.seen.single()
        assertEquals(plan, stroke.onset)
        assertEquals(KeyFrame(1_008 * Ms, 1_009 * Ms), frame)
        assertEquals("the vibration is asked for when the plan says", listOf(plan.hapticNanos), bar.timer.asked)
        assertEquals("the sound is placed to be heard at the moment", listOf(FakeKeySoundCore.Timed(KeyVoice.Base, plan.soundNanos)), bar.core.timed)
        assertTrue("and the constant waits for its time", bar.haptics.played.isEmpty())
        bar.clock = plan.hapticNanos
        bar.timer.runAll()
        assertEquals(listOf(FakeKeyFeelRules.mark(KeyMoment.Down)), bar.haptics.played)
        assertEquals(listOf(plan.hapticNanos), bar.probe.vibrations)

        // The lift: the same way, in the frame after it.
        bar.touch("Tab", KeyTouch.Up)
        bar.clock = 1_110 * Ms
        bar.frames.frame(timeNanos = 1_108 * Ms, nowNanos = 1_110 * Ms)
        assertEquals(FakeKeySoundCore.Timed(KeyVoice.Release, 1_138 * Ms), bar.core.timed.last())
        assertEquals(1_126 * Ms, bar.timer.asked.last())
        assertEquals("a lift is asked for as one", KeyShown.Lift, rules.asked.last().shown)
    }

    @Test
    fun aPressAndALiftInOneFrameAreToldInTheirOrder() {
        val rules = AlignedRules()
        val bar = Bar(rules)
        bar.touch("Tab", KeyTouch.Down)
        bar.touch("Tab", KeyTouch.Up)
        bar.frames.frame(timeNanos = 500 * Ms, nowNanos = 501 * Ms)
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Up), bar.probe.seen.map { it.first.moment })
        assertEquals(listOf(KeyVoice.Base, KeyVoice.Release), bar.core.timed.map { it.voice })
    }

    /** A press and its lift on a bar with [hapticsOn] and [soundsOn]: when each vibration was to be asked for, and each sound placed. */
    private fun pressAndLift(hapticsOn: Boolean, soundsOn: Boolean, feelRules: FakeKeyFeelRules = FakeKeyFeelRules()): Pair<List<Long>, List<Long>> {
        val bar = Bar(AlignedRules(), hapticsOn, soundsOn, feelRules)
        bar.clock = 2_000 * Ms
        bar.touch("Tab", KeyTouch.Down)
        bar.clock = 2_010 * Ms
        bar.frames.frame(2_009 * Ms, 2_010 * Ms)
        bar.timer.runAll()
        bar.touch("Tab", KeyTouch.Up)
        bar.clock = 2_120 * Ms
        bar.frames.frame(2_118 * Ms, 2_120 * Ms)
        bar.timer.runAll()
        val felt = bar.timer.asked.toList()
        val heard = bar.core.timed.map { it.atNanos }
        return felt to heard
    }

    @Test
    fun withOneSenseOffTheOtherKeepsItsMoment() {
        val (felt, heard) = pressAndLift(hapticsOn = true, soundsOn = true)
        assertEquals(listOf(2_027 * Ms, 2_136 * Ms), felt)
        assertEquals(listOf(2_039 * Ms, 2_148 * Ms), heard)
        // Sounds off (the setting, or a silent phone: the gate keeps them from the core): felt as before.
        val (feltAlone, heardNone) = pressAndLift(hapticsOn = true, soundsOn = false)
        assertEquals(felt, feltAlone)
        assertTrue(heardNone.isEmpty())
        // Haptics off: heard as before.
        val (feltNone, heardAlone) = pressAndLift(hapticsOn = false, soundsOn = true)
        assertTrue(feltNone.isEmpty())
        assertEquals(heard, heardAlone)
    }

    @Test
    fun aComposedFeelIsAskedForAtOnceAndPausesUntilItsMoment() {
        val step = FeelStep(HapticPrimitive.Click.code, 0.7f, 0, FeelStrength.Press)
        val follow = FeelStep(HapticPrimitive.Tick.code, 0.5f, 20, FeelStrength.Follow)
        val rules = FakeKeyFeelRules(byMoment = mapOf(KeyMoment.Down to Haptic.Compose(listOf(step, follow))))
        val bar = Bar(AlignedRules(), feelRules = rules)
        bar.clock = 3_000 * Ms
        bar.touch("Tab", KeyTouch.Down)
        bar.clock = 3_006 * Ms
        bar.frames.frame(3_005 * Ms, 3_006 * Ms)
        // Planned 18 ms after the frame's time: asked for 17 ms after the callback, by the vibrator's own pause.
        assertTrue("no timer: the vibrator keeps the pause", bar.timer.asked.isEmpty())
        assertEquals(listOf(Haptic.Compose(listOf(step.copy(delayMillis = 17), follow))), bar.haptics.played)
        assertEquals(listOf(3_023 * Ms), bar.probe.vibrations)
        // The same feels, one with no time of its own: no pause added.
        val plain = Bar(FakeKeyStrokeRules(), feelRules = rules)
        plain.touch("Tab", KeyTouch.Down)
        assertEquals(listOf(Haptic.Compose(listOf(step, follow))), plain.haptics.played)
    }

    @Test
    fun aVibrationPastItsTimeIsAskedForAtOnce() {
        val rules = AlignedRules().apply { plan = { KeyOnset(it.now - 1 * Ms, it.now - 5 * Ms, it.now - 1 * Ms) } }
        val bar = Bar(rules)
        bar.touch("Tab", KeyTouch.Down)
        bar.clock = 4_000 * Ms
        bar.frames.frame(3_999 * Ms, 4_000 * Ms)
        assertTrue(bar.timer.asked.isEmpty())
        assertEquals(listOf(FakeKeyFeelRules.mark(KeyMoment.Down)), bar.haptics.played)
    }

    @Test
    fun aConstantVibrationLessThanHalfAMillisecondAheadIsAskedForAtOnce() {
        for ((aheadNanos, waits) in listOf(300_000L to false, 499_999L to false, 500_000L to true, 2 * Ms to true)) {
            val rules = AlignedRules().apply { plan = { KeyOnset(it.now + 10 * Ms, it.now + aheadNanos, it.now + 10 * Ms) } }
            val bar = Bar(rules)
            bar.touch("Tab", KeyTouch.Down)
            bar.clock = 5_000 * Ms
            bar.frames.frame(4_999 * Ms, 5_000 * Ms)
            assertEquals("$aheadNanos ns ahead", if (waits) listOf(5_000 * Ms + aheadNanos) else emptyList(), bar.timer.asked)
            assertEquals("$aheadNanos ns ahead", if (waits) 0 else 1, bar.haptics.played.size)
        }
    }

    @Test
    fun aComposedFeelsPauseIsTheWaitToTheNearestMillisecond() {
        val step = FeelStep(HapticPrimitive.Click.code, 0.7f, 0, FeelStrength.Press)
        val rules = FakeKeyFeelRules(byMoment = mapOf(KeyMoment.Down to Haptic.Compose(listOf(step))))
        for ((aheadNanos, pause) in listOf(400_000L to 0, 600_000L to 1, 1_499_999L to 1, 1_500_000L to 2)) {
            val bar = Bar(AlignedRules().apply { plan = { KeyOnset(it.now + 10 * Ms, it.now + aheadNanos, it.now + 10 * Ms) } }, feelRules = rules)
            bar.touch("Tab", KeyTouch.Down)
            bar.clock = 6_000 * Ms
            bar.frames.frame(5_999 * Ms, 6_000 * Ms)
            assertEquals("$aheadNanos ns ahead", listOf(Haptic.Compose(listOf(step.copy(delayMillis = pause)))), bar.haptics.played)
        }
    }

    @Test
    fun aTouchTakenAwayIsPlannedAsALift() {
        assertEquals(KeyShown.Press, KeyShown.of(KeyMoment.Down))
        assertEquals(KeyShown.Lift, KeyShown.of(KeyMoment.Up))
        assertEquals(KeyShown.Lift, KeyShown.of(KeyMoment.Cancel))
        assertEquals(KeyShown.None, KeyShown.of(KeyMoment.Repeat))
        val rules = AlignedRules()
        val bar = Bar(rules)
        bar.touch("Tab", KeyTouch.Down)
        bar.frames.frame(7_000 * Ms, 7_001 * Ms)
        bar.touch("Tab", KeyTouch.Cancel)
        bar.frames.frame(7_017 * Ms, 7_018 * Ms)
        assertEquals(KeyMoment.Cancel, bar.probe.seen.last().first.moment)
        assertEquals(listOf(KeyShown.Press, KeyShown.Lift), rules.asked.map { it.shown })
    }

    @Test
    fun aBarOnItsSurfaceTellsTheRuleSoWithEveryLiftItPlansAndOnlyForTheKeysItNames() {
        // #809: the workspace's bar on its surface plans a lift at the press's display time, so the rule must be told
        // which bar draws and which key — the bar is asked per key, and its answer stands for that key (the rule of
        // [surfaceLiftOnTime] names every key of the surface bar since #837 made a modifier's lift frame as light as
        // another key's; a measured exception can be named again). A press is never a lift and is told false either way.
        val rules = AlignedRules()
        val surface = Bar(rules, barSurface = { it == "Tab" })
        surface.touch("Tab", KeyTouch.Down)
        surface.frames.frame(8_000 * Ms, 8_001 * Ms)
        surface.touch("Tab", KeyTouch.Up)
        surface.frames.frame(8_100 * Ms, 8_101 * Ms)
        // The press (false: only a lift takes the surface rule) and the lift of the key the marker names.
        assertEquals(listOf(false, true), rules.asked.map { it.barSurface })
        // Another key's lift on the same surface bar: the marker is asked with its own key, and this bar's answer
        // for it is no.
        surface.touch("Ctrl", KeyTouch.Down)
        surface.frames.frame(8_200 * Ms, 8_201 * Ms)
        surface.touch("Ctrl", KeyTouch.Up)
        surface.frames.frame(8_300 * Ms, 8_301 * Ms)
        assertEquals(listOf(false, false), rules.asked.drop(2).map { it.barSurface })
        // The bar in the window: nothing is told of the surface.
        val window = Bar(rules)
        window.touch("Tab", KeyTouch.Down)
        window.frames.frame(8_400 * Ms, 8_401 * Ms)
        assertEquals(false, rules.asked.last().barSurface)
    }

    @Test
    fun everyKeyOfASurfaceBarTakesThePresssDisplayTimeForItsLift() {
        // The rule the workspace and the preview pass to [rememberKeyStrokes] (#809, #837): every key of a bar on its
        // surface plans its lift at the press's display time — a sticky modifier's too, whose lift frame carries no
        // more than another key's since the latch is read where the cap composes and draws; off the surface (or with
        // no bar) no key does, and the measured late frame stands.
        for (key in listOf("Tab", "Ctrl", "Alt", "Shift", "Esc")) assertTrue("$key lifts at the press's display time", surfaceLiftOnTime(key, barSurface = true))
        for (key in listOf("Tab", "Ctrl")) assertFalse(surfaceLiftOnTime(key, barSurface = false))
    }

    @Test
    fun theMainThreadsTimerRunsAVibrationAtItsNearestMillisecondPastAFrameWaitingToBeDrawn() {
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        val now = android.os.SystemClock.uptimeMillis()
        var ran = false
        // A frame waiting to be drawn holds back the main thread's ordinary messages (a sync barrier); not this one.
        val queue = Looper.getMainLooper().queue
        val barrier = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Int>(queue, "postSyncBarrier")
        try {
            MainKeyTimer.at(now * Ms + 5 * Ms + 600_000L) { ran = true }
            looper.idleFor(java.time.Duration.ofMillis(5))
            assertTrue("not before its millisecond", !ran)
            looper.idleFor(java.time.Duration.ofMillis(1))
            assertTrue("at 6 ms, the nearest", ran)
        } finally {
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                queue, "removeSyncBarrier", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, barrier),
            )
        }
    }

    @Test
    fun aHoldsRepeatsArePlannedOnOneBeatCountedFromTheFirst() {
        // The core says a hold's first send is a repeat, and so is each send after it.
        val moments = FakeKeyStrokeRules(mapOf(StrokeEvent.Sent to StrokeStep(2, KeyMoment.Repeat), StrokeEvent.SentRepeat to StrokeStep(2, KeyMoment.Repeat)))
        val rules = AlignedRules(moments)
        val bar = Bar(rules)
        bar.touch("Backspace", KeyTouch.Down)
        bar.frames.frame(0, 1 * Ms)
        rules.asked.clear()

        // Told late by a little more each time, as a busy thread's timer is: the plan is asked from the first, by count.
        val told = listOf(400L, 461L, 523L, 580L, 645L).map { it * Ms }
        for ((i, at) in told.withIndex()) {
            bar.clock = at
            bar.strokes.sent("Backspace", KeyCapGroup.Base, repeated = i > 0, repeats = true, latched = false)
        }
        assertEquals(told.indices.map { AlignedRules.Asked(KeyShown.None, told[it], 400 * Ms, it, 16_666_667L) }, rules.asked)
        // Felt and heard together on each.
        val plans = bar.probe.seen.drop(1).map { it.first.onset }
        assertEquals(plans.map { it.hapticNanos }, bar.timer.asked.drop(1))
        assertEquals(plans.map { it.soundNanos }, bar.core.timed.filter { it.voice == null }.map { it.atNanos })
        assertTrue("no frame is waited for", bar.probe.seen.drop(1).all { it.second == null })

        // A new hold starts a new beat.
        bar.touch("Backspace", KeyTouch.Up)
        bar.frames.frame(700 * Ms, 701 * Ms)
        bar.touch("Backspace", KeyTouch.Down)
        bar.frames.frame(800 * Ms, 801 * Ms)
        rules.asked.clear()
        bar.clock = 1_300 * Ms
        bar.strokes.sent("Backspace", KeyCapGroup.Base, repeated = false, repeats = true, latched = false)
        assertEquals(AlignedRules.Asked(KeyShown.None, 1_300 * Ms, 1_300 * Ms, 0, 16_666_667L), rules.asked.single())
    }

    @Test
    fun aClickWithNoFingerIsDueAsItIsTold() {
        val rules = AlignedRules()
        val bar = Bar(rules)
        bar.clock = 5_000 * Ms
        bar.strokes.sent("Tab", KeyCapGroup.Base, repeated = false, repeats = false, latched = false)
        // FakeKeyStrokeRules tells a send with no finger as nothing; the core tells a click: ask for one.
        val clicks = AlignedRules(FakeKeyStrokeRules(mapOf(StrokeEvent.Sent to StrokeStep(0, KeyMoment.Click))))
        val clicked = Bar(clicks)
        clicked.clock = 5_000 * Ms
        clicked.strokes.sent("Tab", KeyCapGroup.Base, repeated = false, repeats = false, latched = false)
        assertEquals(AlignedRules.Asked(KeyShown.None, 5_000 * Ms, 5_000 * Ms, 0, 16_666_667L), clicks.asked.single())
        assertTrue(rules.asked.isEmpty())
    }

    @Test
    fun aHeldKeysTimerKeepsOneBeat() {
        // On time: one interval each.
        assertEquals(60L, repeatWait(firstMillis = 1_000, n = 1, nowMillis = 1_000))
        // Woken 7 ms late for the second: the third waits 7 ms less, so it is on its place.
        assertEquals(53L, repeatWait(1_000, 3, 1_127))
        // Woken past the next place altogether: at once.
        assertEquals(0L, repeatWait(1_000, 2, 1_130))
        // A clock that has not moved (a test's frozen one): one interval each, as a plain timer.
        for (n in 1L..5L) assertEquals(60L, repeatWait(1_000, n, 1_000))
    }

    @Test
    fun aHeldKeysTimerWokenLateSkipsThePlacesItMissedInsteadOfSendingThemAtOnce() {
        // On time, or a little late: the next place.
        assertEquals(1L, nextRepeat(firstMillis = 1_000, last = 0, nowMillis = 1_000))
        assertEquals(3L, nextRepeat(1_000, 2, 1_127))
        // Woken 300 ms late for the second place (the main thread was busy): the second is sent late, in the seventh's
        // place, and the timer waits for the eighth, the first still ahead, a whole interval on; never one at once
        // after another.
        var now = 1_420L
        var n = 2L
        val sent = mutableListOf(now)
        repeat(3) {
            n = nextRepeat(1_000, n, now)
            val wait = repeatWait(1_000, n, now)
            assertTrue("$n waits $wait", wait > 0)
            now += wait
            sent += now
        }
        assertEquals(listOf(1_420L, 1_480L, 1_540L, 1_600L), sent)
        assertEquals(10L, n)
        // A clock that has not moved: the next place each time.
        assertEquals(6L, nextRepeat(1_000, 5, 1_000))
    }
}
