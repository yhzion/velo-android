package io.github.yhzion.velo

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import io.github.yhzion.velo.ui.KeyMoment

/**
 * The key sounds' way from a key's stroke to the audio callback on a real device (#385), with the device's own core:
 * the core's table of which sound a moment makes, the names of the sounds and volumes, the stream opened for a
 * family, presses and repeat ticks taken by the callback (counted, [KeySoundNative.voices]), another family's voices
 * taken without the stream stopping, a preview, and an output too slow refusing every press once it is judged.
 *
 * **It makes no sound unless the phone is silent.** A press that reaches the callback is played, so before any press
 * it reads the phone's volumes: with any of them above zero it asks for no voice and only checks what needs none,
 * and says so in its report. Pass `-e triggers always` on a device with no audio output (an emulator started with
 * `-no-audio`) to ask for voices whatever the volumes say.
 *
 * `adb shell am instrument -w io.github.yhzion.velo.test/io.github.yhzion.velo.KeySoundWireInstrumentation`
 */
class KeySoundWireInstrumentation : Instrumentation() {
    private var always = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        always = arguments?.getString("triggers") == "always"
        start()
    }

    override fun onStart() {
        val report = StringBuilder()
        val result = runCatching {
            rules(report)
            stream(report)
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("wire", result.exceptionOrNull()?.let { "$it\n$report" } ?: "Key sound wiring check passed\n$report")
        })
    }

    /** The core's rules as they answer over JNI on this device: no stream, no sound. */
    private fun rules(report: StringBuilder) {
        fun voice(key: String, moment: KeyMoment, latched: Boolean = false) = KeySoundNative.voice(key, moment.code, latched)
        val table = listOf(
            Triple("Tab", KeyMoment.Down, false) to KeyVoice.Base.code,
            Triple("Left", KeyMoment.Down, false) to KeyVoice.Navigation.code,
            Triple("Esc", KeyMoment.Down, false) to KeyVoice.Escape.code,
            Triple("Ctrl", KeyMoment.Down, false) to KeyVoice.ModifierDown.code,
            Triple("Ctrl", KeyMoment.Up, false) to KeyVoice.ModifierLatch.code,
            Triple("Ctrl", KeyMoment.Up, true) to KeyVoice.ModifierUnlatch.code,
            Triple("Space", KeyMoment.Down, false) to KeyVoice.Space.code,
            Triple("Enter", KeyMoment.Down, false) to KeyVoice.Enter.code,
            Triple("Tab", KeyMoment.Up, false) to KeyVoice.Release.code,
            Triple("Backspace", KeyMoment.Repeat, false) to KeySoundNative.VOICE_TICK,
            Triple("Tab", KeyMoment.Cancel, false) to KeySoundNative.VOICE_NONE,
            Triple("Esc", KeyMoment.Click, false) to KeyVoice.Escape.code,
        )
        for ((q, want) in table) {
            val got = voice(q.first, q.second, q.third)
            check(got == want) { "voice(${q.first}, ${q.second}, latched ${q.third}) is $got, not $want" }
        }
        val families = listOf("hand", "water", "felt", "red", "blue", "domes")
        check(families.map(KeySoundNative::family) == listOf(0, 1, 2, 3, 4, 5)) { "the families' codes: ${families.map(KeySoundNative::family)}" }
        check(KeySoundNative.family("no such sound") == 0 && KeySoundNative.family("") == 0)
        check(listOf("soft", "medium", "loud").map(KeySoundNative::volume) == listOf(0, 1, 2))
        check(KeySoundNative.volume("no such volume") == 1)
        check(!KeySoundNative.setFamily(99) && !KeySoundNative.setVolume(-1))

        val normal = AudioManager.RINGER_MODE_NORMAL
        check(KeySoundNative.audible(true, true, normal, true, false))
        check(KeySoundNative.audible(true, true, normal, false, true))
        check(!KeySoundNative.audible(true, true, normal, false, false))
        check(!KeySoundNative.audible(false, true, normal, true, true))
        check(!KeySoundNative.audible(true, false, normal, true, true))
        check(!KeySoundNative.audible(true, true, AudioManager.RINGER_MODE_VIBRATE, true, true))
        check(!KeySoundNative.audible(true, true, KeySoundNative.RINGER_UNKNOWN, true, true))
        check(KeySoundNative.previewLingerMillis() == 2_000)
        check(KeySoundNative.judgedWithinMillis() == 1_800)
        report.append("rules: ${table.size} moments, ${families.size} families, 3 volumes and the gate answer as the core's tests say\n")
    }

    private fun stream(report: StringBuilder) {
        val audio = targetContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val streams = listOf(
            "system" to AudioManager.STREAM_SYSTEM, "ring" to AudioManager.STREAM_RING, "music" to AudioManager.STREAM_MUSIC,
            "notification" to AudioManager.STREAM_NOTIFICATION, "alarm" to AudioManager.STREAM_ALARM, "accessibility" to AudioManager.STREAM_ACCESSIBILITY,
        )
        val volumes = streams.map { (name, stream) -> name to audio.getStreamVolume(stream) }
        // The key sounds play as assistance sonification, which the system volume carries; the others are read too,
        // so that a phone with any sound on is left alone.
        val silent = volumes.all { it.second == 0 }
        val triggers = always || silent
        report.append("volumes: ${volumes.joinToString { "${it.first} ${it.second}" }}; voices are ${if (triggers) "asked for" else "NOT asked for (a volume is above zero)"}\n")

        check(KeySoundNative.state() == KeySoundNative.STATE_CLOSED) { "a stream before any was asked for: state ${KeySoundNative.state()}" }
        check(KeySoundNative.setFamily(KeySoundNative.family("felt")))
        check(KeySoundNative.setVolume(KeySoundNative.volume("soft")))
        val asked = SystemClock.elapsedRealtime()
        KeySoundNative.open()
        val first = waitUntil(5_000) { KeySoundNative.state().takeIf { it != KeySoundNative.STATE_CLOSED } }
        report.append("open: state $first ${SystemClock.elapsedRealtime() - asked} ms after open()\n")
        if (first == KeySoundNative.STATE_FAILED) {
            report.append("  no stream: the core could not open one here and carried on\n")
            check(!KeySoundNative.play(KeyVoice.Base.code, 0.5f)) { "a voice was taken with no stream" }
            KeySoundNative.close()
            return
        }
        check(first == KeySoundNative.STATE_OPEN) { "the stream neither opened nor failed in 5 s: state $first" }

        // A stream just opened is not judged yet (the first asking comes 300 ms in), so it takes presses whatever
        // its delay turns out to be: on an output that will be judged too slow this is the one moment in which a
        // press can be followed to the callback.
        if (triggers) {
            val voices = KeySoundNative.voices()
            val pressed = KeySoundNative.play(KeyVoice.Base.code, 0.5f)
            val lifted = KeySoundNative.play(KeyVoice.Release.code, 0.5f)
            val started = waitUntil(200) { (KeySoundNative.voices() - voices).takeIf { it >= 2 } }
            report.append("before it was judged: a press and a lift taken ($pressed, $lifted), ${started ?: (KeySoundNative.voices() - voices)} voices started by the callback\n")
            if (pressed && lifted) check(started == 2L) { "a press and a lift were queued and ${KeySoundNative.voices() - voices} started" }
        }

        // The stream's thread asks a new stream for its delay a few times (every 300 ms, five times at most), and
        // pauses the sounds on one slower than 50 ms. It is judged by the time the core names.
        SystemClock.sleep(KeySoundNative.judgedWithinMillis() + 400L)
        val delays = (1..5).mapNotNull {
            SystemClock.sleep(100)
            KeySoundNative.report()?.get(KeySoundNative.REPORT_LATENCY_MICROS)?.takeIf { it != KeySoundNative.NO_LATENCY }
        }
        val judged = KeySoundNative.state()
        report.append("judged: state $judged; output delay in µs, five reads: ${if (delays.isEmpty()) "no timestamp" else delays.joinToString()}\n")
        check(judged == KeySoundNative.STATE_OPEN || judged == KeySoundNative.STATE_SLOW) { "state $judged after the stream was judged" }
        if (delays.isNotEmpty()) {
            val slow = delays.min() > 50_000
            val fast = delays.max() <= 50_000
            if (slow) check(judged == KeySoundNative.STATE_SLOW) { "an output delayed ${delays.min()} µs or more was not judged slow" }
            if (fast) check(judged == KeySoundNative.STATE_OPEN) { "an output delayed ${delays.max()} µs or less was judged slow" }
        }
        val framesBefore = KeySoundNative.frames()
        SystemClock.sleep(300)
        check(KeySoundNative.frames() > framesBefore) { "the callback wrote no frame in 300 ms" }

        if (judged == KeySoundNative.STATE_SLOW) {
            // Paused: the stream is open and writes silence, and every press is refused before it is queued.
            val voices = KeySoundNative.voices()
            check(!KeySoundNative.play(KeyVoice.Base.code, 0.5f)) { "a press was taken on an output too slow" }
            KeySoundNative.tick(KeySoundNative.NO_HOLD, SystemClock.uptimeMillis(), 0.5f)
            KeySoundNative.preview()
            SystemClock.sleep(400)
            check(KeySoundNative.voices() == voices) { "a voice started on an output too slow" }
            report.append("  too slow: a press, a repeat tick and a preview were refused; ${KeySoundNative.voices() - voices} voices started\n")
        } else if (triggers) {
            var voices = KeySoundNative.voices()
            check(KeySoundNative.play(KeyVoice.Base.code, 0.2f)) { "the press was refused" }
            check(KeySoundNative.play(KeyVoice.Release.code, 0.2f)) { "the lift was refused" }
            var hold = KeySoundNative.NO_HOLD
            for (n in 0 until 3) {
                hold = KeySoundNative.tick(hold, SystemClock.uptimeMillis(), 0.8f)
                check(hold != KeySoundNative.NO_HOLD) { "repeat tick $n gave no run" }
                SystemClock.sleep(60)
            }
            SystemClock.sleep(200)
            check(KeySoundNative.voices() == voices + 5) { "5 were queued and ${KeySoundNative.voices() - voices} started" }
            report.append("  felt: a press, a lift and 3 repeat ticks queued, ${KeySoundNative.voices() - voices} voices started by the callback\n")

            // Another family while the stream plays: it goes on (never closed on the way), and takes presses after.
            voices = KeySoundNative.voices()
            val changeAsked = SystemClock.elapsedRealtime()
            check(KeySoundNative.setFamily(KeySoundNative.family("blue")))
            var neverClosed = true
            var framesSeen = KeySoundNative.frames()
            var stalled = 0L
            val until = SystemClock.elapsedRealtime() + 1_000
            while (SystemClock.elapsedRealtime() < until) {
                if (KeySoundNative.state() != KeySoundNative.STATE_OPEN) neverClosed = false
                SystemClock.sleep(20)
                val now = KeySoundNative.frames()
                if (now == framesSeen) stalled += 20
                framesSeen = now
            }
            check(neverClosed) { "the stream was not open throughout the change of voices" }
            check(KeySoundNative.play(KeyVoice.Enter.code, 0.5f)) { "a press after the change was refused" }
            SystemClock.sleep(150)
            check(KeySoundNative.voices() == voices + 1) { "the press after the change did not start" }
            report.append("  blue: voices changed with the stream open throughout (${SystemClock.elapsedRealtime() - changeAsked} ms watched, callback idle for $stalled ms of them), a press after it started\n")

            // A preview: a press now and its lift a tap's time later, both taken by the callback at once.
            voices = KeySoundNative.voices()
            check(KeySoundNative.setFamily(KeySoundNative.family("domes")))
            KeySoundNative.preview()
            val heard = waitUntil(2_000) { (KeySoundNative.voices() - voices).takeIf { it >= 2 } }
            check(heard == 2L) { "a preview starts a press and a lift: ${KeySoundNative.voices() - voices} started" }
            report.append("  domes: a preview right after the family was picked started ${heard} voices (its press and its lift)\n")
        }

        KeySoundNative.close()
        val closed = waitUntil(5_000) { KeySoundNative.state().takeIf { it == KeySoundNative.STATE_CLOSED } }
        check(closed == KeySoundNative.STATE_CLOSED) { "the stream did not close in 5 s: state ${KeySoundNative.state()}" }
        check(!KeySoundNative.play(KeyVoice.Base.code, 0.5f)) { "a voice was taken after the close" }
        // The settings the app starts with, for whatever runs next in this process.
        KeySoundNative.setFamily(KeySoundNative.family(DefaultKeySound))
        KeySoundNative.setVolume(KeySoundNative.volume(DefaultKeySoundVolume))
        report.append("closed\n")
    }

    /** Polls [read] every 20 ms until it gives a value or [millis] have passed. */
    private fun <T : Any> waitUntil(millis: Long, read: () -> T?): T? {
        val until = SystemClock.elapsedRealtime() + millis
        while (true) {
            read()?.let { return it }
            if (SystemClock.elapsedRealtime() >= until) return null
            SystemClock.sleep(20)
        }
    }
}
