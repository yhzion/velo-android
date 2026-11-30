package io.github.yhzion.velo

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock

/**
 * The key sounds' output stream on a real device (#385): the core opens it, its callback runs, and it closes, twice
 * over. It plays nothing: no voice is ever asked for, so the callback writes only silence, whatever the volume.
 *
 * It reports what the stream says of itself: sample rate, channels, frames per burst, buffer size, the performance
 * mode granted and the output delay estimated from the stream's timestamps.
 *
 * A device with no audio output (an emulator started with `-no-audio`) cannot open a stream. The core then says
 * "failed" and goes on, which is what this checks there. Pass `-e expect open` to demand a stream, `-e expect failed`
 * to demand none; without it either is accepted and reported.
 *
 * `adb shell am instrument -w io.github.yhzion.velo.test/io.github.yhzion.velo.KeySoundStreamInstrumentation`
 */
class KeySoundStreamInstrumentation : Instrumentation() {
    private var expect: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        expect = arguments?.getString("expect")
        start()
    }

    override fun onStart() {
        val report = StringBuilder()
        val result = runCatching {
            check(KeySoundNative.state() == KeySoundNative.STATE_CLOSED) { "a stream before any was asked for: state ${KeySoundNative.state()}" }
            check(!KeySoundNative.play(KeyVoice.Base.code, 0.5f)) { "a voice was taken with no stream" }
            for (round in 1..2) openAndClose(round, report)
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", result.exceptionOrNull()?.let { "$it\n$report" } ?: "Key sound stream check passed\n$report")
        })
    }

    private fun openAndClose(round: Int, report: StringBuilder) {
        val asked = SystemClock.elapsedRealtime()
        KeySoundNative.open()
        val state = waitUntil(5_000) { KeySoundNative.state().takeIf { it != KeySoundNative.STATE_CLOSED } }
        report.append("round $round: state $state ${SystemClock.elapsedRealtime() - asked} ms after open()\n")
        when (expect) {
            "open" -> check(state == KeySoundNative.STATE_OPEN) { "the stream did not open: state $state" }
            "failed" -> check(state == KeySoundNative.STATE_FAILED) { "a stream opened where none was expected: state $state" }
            else -> check(state == KeySoundNative.STATE_OPEN || state == KeySoundNative.STATE_FAILED) { "the stream neither opened nor failed in 5 s: state $state" }
        }
        if (state == KeySoundNative.STATE_OPEN) {
            // The callback runs: frames are written, all of them silence.
            val first = KeySoundNative.frames()
            SystemClock.sleep(500)
            val later = KeySoundNative.frames()
            check(later > first) { "the callback wrote no frame in 500 ms ($first then $later)" }
            // The timestamp comes once the stream has played for a while: ask a few times.
            var facts = KeySoundNative.report()
            val delays = mutableListOf<Int>()
            repeat(10) {
                SystemClock.sleep(100)
                facts = KeySoundNative.report()
                facts?.get(KeySoundNative.REPORT_LATENCY_MICROS)?.takeIf { it != KeySoundNative.NO_LATENCY }?.let(delays::add)
            }
            val f = checkNotNull(facts) { "no report" }
            check(f[KeySoundNative.REPORT_STATE] == KeySoundNative.STATE_OPEN)
            val rate = f[KeySoundNative.REPORT_SAMPLE_RATE]
            check(rate in 16_000..192_000) { "sample rate $rate" }
            check(f[KeySoundNative.REPORT_CHANNELS] >= 1)
            val written = later - first
            report.append(
                "  $rate Hz, ${f[KeySoundNative.REPORT_CHANNELS]} channels, burst ${f[KeySoundNative.REPORT_FRAMES_PER_BURST]} frames, " +
                    "buffer ${f[KeySoundNative.REPORT_BUFFER_FRAMES]} of ${f[KeySoundNative.REPORT_BUFFER_CAPACITY_FRAMES]} frames, " +
                    "performance mode ${f[KeySoundNative.REPORT_PERFORMANCE_MODE]}, xruns ${f[KeySoundNative.REPORT_XRUNS]}\n" +
                    "  $written frames in 500 ms (${written * 2 * 1000 / rate} per mille of real time)\n" +
                    "  output delay in µs, ten reads 100 ms apart: ${if (delays.isEmpty()) "no timestamp" else delays.joinToString()}\n",
            )
        } else {
            report.append("  no stream: the core could not open one here (no audio output?) and carried on\n")
        }

        KeySoundNative.close()
        val closed = waitUntil(5_000) { KeySoundNative.state().takeIf { it == KeySoundNative.STATE_CLOSED } }
        check(closed == KeySoundNative.STATE_CLOSED) { "the stream did not close in 5 s: state ${KeySoundNative.state()}" }
        // Closed: the callback has stopped, and a voice is refused.
        val stopped = KeySoundNative.frames()
        SystemClock.sleep(300)
        check(KeySoundNative.frames() == stopped) { "frames were written after the close" }
        check(!KeySoundNative.play(KeyVoice.Base.code, 0.5f)) { "a voice was taken after the close" }
        check(KeySoundNative.report()?.get(KeySoundNative.REPORT_SAMPLE_RATE) == 0) { "the report still shows a stream" }
        report.append("  closed; no frame written after it\n")
    }

    /** Asks [read] every 10 ms until it gives a value or [timeoutMs] have passed; the last answer of `state()` then. */
    private fun waitUntil(timeoutMs: Long, read: () -> Int?): Int {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            read()?.let { return it }
            SystemClock.sleep(10)
        }
        return KeySoundNative.state()
    }
}
