package io.github.yhzion.velo.ui

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.AttachedSurfaceControl
import android.view.Choreographer
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.View
import io.github.yhzion.velo.KeySoundNative
import java.io.File
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Debug builds only. Measures when the three senses of each key press start on the phone it runs on (#386, docs/perf.md
 * "Key press feel"), for the key bar preview's `-e measure on`. For each moment a frame shows (a press, a lift) it keeps,
 * on one clock (`System.nanoTime`'s, CLOCK_MONOTONIC):
 *
 * - the touch: the `MotionEvent`'s own time ([touched]);
 * - the frame that draws the face (Choreographer's time) and when the display showed it: the present fence of a
 *   transaction applied with that frame's draw (API 34 and up);
 * - when the vibration was asked for, and when the phone first moved with it: the accelerometer at its highest rate,
 *   the first sample past the noise before the ask;
 * - when the sound was asked to be heard, and where the core placed its first frame by the audio stream's timestamps
 *   (`KeySoundNative.onsets`). The core writes silence while measured (`KeySoundNative.measure`): nothing is heard.
 *
 * Each press goes to logcat (tag `VeloKeyOnset`) and to `key-onsets.csv` in the app's external files, with its spread
 * (the latest of the three less the earliest) and whether the sound came before the face was seen; [report] sums them
 * up by key group and moment. The accelerometer around each vibration goes to `key-onsets-accel.csv`, to check the
 * onset found by eye. [mode] names the run ("on": aligned, "off": each sense at once) in each line.
 */
internal class KeyOnsetMeasure(private val activity: Activity, private val mode: String) : KeyOnsetProbe, KeyBarSurfaceWatcher, SensorEventListener {
    private val thread = HandlerThread("velo-key-onset").apply { start() }
    private val worker = Handler(thread.looper)
    /** Where the present fences are waited for. Once it is shut, a fence still to come is dropped, not thrown at its binder thread. */
    private val fences = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(), ThreadPoolExecutor.DiscardPolicy())
    private val sensors = activity.getSystemService(SensorManager::class.java)
    private val accel: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    /** The accelerometer's last samples, on the monotonic clock: the worker thread's only. */
    private val sampleTimes = LongArray(Samples)
    private val sampleAxes = Array(3) { FloatArray(Samples) }
    private var sampleCount = 0L

    /** The sensors' clock (CLOCK_BOOTTIME) less the monotonic one: the time the phone slept, steady while it is awake. */
    @Volatile private var bootAhead = 0L

    private val dir = activity.getExternalFilesDir(null)
    private val table = File(dir, "key-onsets.csv")
    private val traces = File(dir, "key-onsets-accel.csv")

    /** The touch times of the last finger down and up (main thread). */
    private var lastDown = 0L
    private var lastUp = 0L
    private var sequence = 0

    /**
     * Whether the bar's frames tell their own present (#809, the surface prototype): the bar's view
     * stamps each frame as the display shows it ([barFramePresented], the renderer's commit callback
     * with `waitForPresent`), and the window's fence is not waited for, since a cap's change no
     * longer draws the window at all. Set before the presses of a run.
     */
    @Volatile var barSurfaceMode: Boolean = false

    /**
     * The hosted bar's view whose surface carries the frames, in the surface mode of Stage B1
     * (#809): the window's draw does not carry them. At every moment the fence transaction is
     * merged with that view's surface control's draw, exactly as the window's is in board mode.
     * The control exists from the hosted view's first draw on, so it is read here and now.
     */
    @Volatile var presentHostView: View? = null

    /** The watcher the workspace's slot hands the hosted bar's view through, as the preview's slot does directly. */
    override fun hostedBarView(view: View?) {
        presentHostView = view
    }

    /** The display's frame period, the step the bar surface's present stamps are counted in. */
    private val framePeriodNanos = (activity.display?.refreshRate?.takeIf { it > 1f } ?: 60f).let { (1e9 / it).toLong() }

    /** One moment measured. Written on the main thread and the fence thread, read on the worker once all is in. */
    private class Row(val id: Int, val stroke: KeyStroke, val told: Long, val touch: Long) {
        @Volatile var frame = 0L
        @Volatile var present = 0L
        @Volatile var vibrationAsked = 0L
        /** The fence that came back was latched far from this row's frame: not the frame's own buffer, counted and not trusted. */
        @Volatile var fenceOff = false
    }

    /** The moments told and not yet finished, for [vibrated] to find (main thread). */
    private val open = ArrayDeque<Row>()
    /** Every finished moment (worker thread). */
    private val done = mutableListOf<Finished>()
    /** Rows whose present never came, and rows whose fence was another buffer's (worker thread): the fence's attrition, counted so it cannot hide in the display stats (#809). */
    private var fenceMissing = 0
    private var fenceOff = 0

    private data class Finished(
        val group: KeyCapGroup, val moment: KeyMoment, val spread: Double?, val soundFirst: Boolean?,
        val display: Double?, val motor: Double?, val audio: Double?, val visual: Double?, val haptic: Double?, val sound: Double?,
    )

    fun start() {
        bootAhead = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        // The highest rate the sensor has: 0 µs between samples asks for it (HIGH_SAMPLING_RATE_SENSORS for past 200 Hz).
        val listening = accel != null && sensors.registerListener(this, accel, 0, worker)
        if (!table.exists()) table.writeText(Header + "\n")
        if (!traces.exists()) traces.writeText("mode,id,key,moment,t_from_ask_ms,x,y,z,deviation\n")
        Log.i(Tag, "measure: start mode=$mode device=${Build.DEVICE} sdk=${Build.VERSION.SDK_INT} accelerometer=${accel?.name} " +
            "fastest=${accel?.minDelay}us listening=$listening present=${Build.VERSION.SDK_INT >= 34}")
    }

    /**
     * Stops once the moments told last are finished: each is read [FinishAfterMillis] after it was told, with the
     * accelerometer still listening, and the report follows them.
     */
    fun stop() {
        worker.postDelayed({
            sensors?.unregisterListener(this)
            report()
            thread.quitSafely()
            fences.shutdown()
        }, FinishAfterMillis + StopSlackMillis)
    }

    /** A touch on the window, before the views see it. */
    fun touched(event: MotionEvent) {
        val at = if (Build.VERSION.SDK_INT >= 34) event.eventTimeNanos else event.eventTime * 1_000_000L
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> lastDown = at
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> lastUp = at
        }
    }

    override fun told(stroke: KeyStroke, frame: KeyFrame?) {
        val shown = stroke.moment == KeyMoment.Down || stroke.moment == KeyMoment.Up || stroke.moment == KeyMoment.Cancel
        if (!shown && stroke.moment != KeyMoment.Repeat) return
        val row = Row(++sequence, stroke, System.nanoTime(), if (stroke.moment == KeyMoment.Up || stroke.moment == KeyMoment.Cancel) lastUp else lastDown)
        // A repeat shows nothing: the held face does not move. Its vibration and its sound are measured against each other.
        if (shown) {
            // Told in the frame that draws it (aligned), or at the touch, before that frame: then it is the next one.
            if (frame != null) row.frame = frame.timeNanos else Choreographer.getInstance().postFrameCallback { row.frame = it }
            if (Build.VERSION.SDK_INT >= 34) presentOf(row)
        }
        open.addLast(row)
        while (open.size > 8) open.removeFirst()
        worker.postDelayed({ finish(row) }, FinishAfterMillis)
    }

    override fun vibrated(stroke: KeyStroke, nanos: Long) {
        open.lastOrNull { it.stroke.key == stroke.key && it.stroke.moment == stroke.moment && it.vibrationAsked == 0L }?.vibrationAsked = nanos
    }

    /** When the display shows the frame drawn next: the present fence of a transaction applied with its draw. */
    private fun presentOf(row: Row) {
        val hostView = presentHostView
        if (hostView != null) {
            // The hosted bar's own surface (#809): the fence rides its draw, as the window's rides
            // the window's, and the frame that draws the face is the one this was told in.
            if (Build.VERSION.SDK_INT < 34) return
            val surface = hostView.rootSurfaceControl ?: return
            val t = SurfaceControl.Transaction()
            t.addTransactionCompletedListener(fences) { stats -> fenceOf(row, stats) }
            surface.applyTransactionOnDraw(t)
            return
        }
        if (barSurfaceMode) return // The bar's view stamps the present itself (#809); the window does not draw this frame.
        if (Build.VERSION.SDK_INT < 34) return
        val surface = activity.window.decorView.rootSurfaceControl ?: return
        val t = SurfaceControl.Transaction()
        t.addTransactionCompletedListener(fences) { stats -> fenceOf(row, stats) }
        surface.applyTransactionOnDraw(t)
    }

    /** The present fence of [stats], waited out for [row]; the fence thread closes it either way. */
    private fun fenceOf(row: Row, stats: SurfaceControl.TransactionStats) {
        val fence = stats.presentFence
        try {
            if (fence.await(Duration.ofMillis(FenceWaitMillis))) {
                row.present = fence.signalTime
                // The fence belongs to the buffer this row's frame drew only while nothing else drew
                // the surface between the touch and the frame (#809). A latch far from the frame's
                // time says another buffer's present was paired with the row: it is counted at the
                // report, and its reading is not taken for this frame's.
                val latch = stats.latchTimeNanos
                if (latch > 0 && row.frame > 0 && Math.abs(latch - row.frame) > 3 * framePeriodNanos) {
                    row.fenceOff = true
                    Log.w(FenceTag, "row=${row.id} ${row.stroke.key} ${row.stroke.moment}: fence latched ${ms(latch - row.frame)} ms from its frame; not its buffer")
                }
            }
        } finally {
            fence.close()
        }
    }

    /**
     * The bar surface's frame that draws at [frameTimeNanos] was rendered and posted, stamped
     * [commitNanos] ([System.nanoTime]'s clock) by the renderer's commit callback. The display
     * shows a buffer posted in a frame's budget at the vsync after its commit boundary: the
     * present is stamped at the first whole frame period past [commitNanos], plus one for the
     * scanout — the pipeline every on-time frame rides on here (about 32 ms; #419). A commit past
     * a boundary counts the vsync it lands in too, one step late as the display is; the trace of
     * the run is what says whether the steps held. On the main thread.
     */
    fun barFrameCommitted(frameTimeNanos: Long, commitNanos: Long) {
        if (!barSurfaceMode) return
        val row = open.lastOrNull { it.frame == frameTimeNanos && it.present == 0L } ?: return
        val after = (commitNanos - frameTimeNanos).coerceAtLeast(0L)
        val vsyncs = (after + framePeriodNanos - 1) / framePeriodNanos + 1
        row.present = frameTimeNanos + vsyncs * framePeriodNanos
        Log.i(FenceTag, "bar commit row=${row.id} frame=$frameTimeNanos commit=$commitNanos present=${row.present}")
    }

    override fun onSensorChanged(event: SensorEvent) {
        val i = (sampleCount % Samples).toInt()
        sampleTimes[i] = event.timestamp - bootAhead
        for (a in 0..2) sampleAxes[a][i] = event.values[a]
        sampleCount++
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /**
     * When the phone first moved with a vibration asked for at [asked]: the first sample after it whose distance from
     * the mean of the samples before it is past the noise those had, the crossing put between it and the one before.
     * Null with no sample past the noise in time, or too few before. Writes the samples around it to [traces].
     */
    private fun motorStart(row: Row, asked: Long): Long? {
        val n = minOf(sampleCount, Samples.toLong()).toInt()
        val idx = (0 until n).map { ((sampleCount - n + it) % Samples).toInt() }.filter { sampleTimes[it] in asked - BaselineNanos..asked + SearchNanos }
        val before = idx.filter { sampleTimes[it] < asked }
        if (before.size < 5) return null
        val mean = FloatArray(3) { a -> before.map { sampleAxes[a][it] }.average().toFloat() }
        fun deviation(i: Int) = sqrt((0..2).sumOf { a -> (sampleAxes[a][i] - mean[a]).toDouble().let { it * it } })
        val noise = before.maxOf { deviation(it) }
        val line = maxOf(noise * 1.5, MinDeviation)
        val sb = StringBuilder()
        for (i in idx) sb.append("$mode,${row.id},${row.stroke.key},${row.stroke.moment},${ms(sampleTimes[i] - asked)},${sampleAxes[0][i]},${sampleAxes[1][i]},${sampleAxes[2][i]},${"%.4f".format(deviation(i))}\n")
        traces.appendText(sb.toString())
        val after = idx.filter { sampleTimes[it] >= asked }
        var previous = before.last()
        for (i in after) {
            val d = deviation(i)
            if (d > line) {
                val d0 = deviation(previous)
                val t0 = sampleTimes[previous]
                val f = ((line - d0) / (d - d0)).coerceIn(0.0, 1.0)
                return t0 + ((sampleTimes[i] - t0) * f).toLong()
            }
            previous = i
        }
        return null
    }

    /** Where the core placed the sound of [row] to be heard, from its last sounds asked for by time; null for none. */
    private fun soundOf(row: Row): Pair<Long, Long>? {
        val pairs = KeySoundNative.onsets() ?: return null
        val asked = (pairs.indices step 2).map { pairs[it] to pairs[it + 1] }
        val plan = row.stroke.onset
        // A planned sound was asked for its moment; one with no plan, as it was told.
        return if (!plan.atOnce) asked.firstOrNull { it.first == plan.soundNanos }
        else asked.filter { it.first in row.told - 1_000_000L..row.told + 20_000_000L }.minByOrNull { it.first }
    }

    private fun finish(row: Row) {
        val motor = if (row.vibrationAsked != 0L) motorStart(row, row.vibrationAsked) else null
        val sound = soundOf(row)?.takeIf { it.second != KnownNot }
        val present = row.present.takeIf { !row.fenceOff && it > 0 }
        if (row.frame > 0 && row.present == 0L) {
            // A frame whose present never came (its transaction rode no draw): counted at the
            // report, so the fence's attrition cannot hide inside the display stats.
            Log.w(FenceTag, "row=${row.id} ${row.stroke.key} ${row.stroke.moment}: no present came for its frame")
            fenceMissing++
        }
        if (row.fenceOff) fenceOff++
        val starts = listOfNotNull(present, motor, sound?.second)
        val spread = if (starts.size >= 2) ms(starts.max() - starts.min()) else null
        val soundFirst = if (present != null && sound != null) sound.second < present else null
        val f = Finished(
            row.stroke.group, row.stroke.moment, spread, soundFirst,
            display = if (present != null && row.frame > 0) ms(present - row.frame) else null,
            motor = if (motor != null) ms(motor - row.vibrationAsked) else null,
            audio = if (sound != null) ms(sound.second - sound.first) else null,
            visual = present?.let { ms(it - row.touch) }, haptic = motor?.let { ms(it - row.touch) }, sound = sound?.let { ms(it.second - row.touch) },
        )
        done += f
        val cells = listOf(
            mode, row.id, row.stroke.key, row.stroke.group, row.stroke.moment, row.touch, row.frame, row.told, present ?: "",
            row.stroke.onset.takeUnless { it.atOnce }?.onsetNanos ?: "", row.vibrationAsked.takeIf { it > 0 } ?: "", motor ?: "",
            sound?.first ?: "", sound?.second ?: "", f.visual ?: "", f.haptic ?: "", f.sound ?: "", f.spread ?: "", f.soundFirst ?: "",
            f.display ?: "", f.motor ?: "", f.audio ?: "",
        )
        table.appendText(cells.joinToString(",") + "\n")
        Log.i(Tag, "onset mode=$mode #${row.id} ${row.stroke.key} ${row.stroke.group} ${row.stroke.moment} " +
            "seen=${fmt(f.visual)} felt=${fmt(f.haptic)} heard=${fmt(f.sound)} spread=${fmt(f.spread)} soundFirst=${f.soundFirst} " +
            "display=${fmt(f.display)} motor=${fmt(f.motor)} audio=${fmt(f.audio)}")
    }

    /** The spread and the delays by key group and moment, so far: to logcat. */
    fun report() = worker.post {
        Log.i(Tag, "report mode=$mode: ${done.size} moments, fences missing=$fenceMissing off=$fenceOff")
        for ((key, rows) in done.groupBy { it.group to it.moment }.toSortedMap(compareBy({ it.first.ordinal }, { it.second.ordinal }))) {
            val spreads = rows.mapNotNull { it.spread }
            Log.i(Tag, "report mode=$mode ${key.first} ${key.second} n=${rows.size} spread p50=${fmt(pct(spreads, 0.5))} p90=${fmt(pct(spreads, 0.9))} " +
                "max=${fmt(spreads.maxOrNull())} soundFirst=${rows.count { it.soundFirst == true }}/${rows.count { it.soundFirst != null }} " +
                "display p50=${fmt(pct(rows.mapNotNull { it.display }, 0.5))} motor p50=${fmt(pct(rows.mapNotNull { it.motor }, 0.5))} " +
                "audio p50=${fmt(pct(rows.mapNotNull { it.audio }, 0.5))}")
        }
    }

    private companion object {
        const val Tag = "VeloKeyOnset"
        const val FenceTag = "VeloKeyFence"
        const val Header = "mode,id,key,group,moment,touch_ns,frame_ns,told_ns,present_ns,onset_ns,vibration_asked_ns,motor_start_ns," +
            "sound_asked_ns,sound_heard_ns,seen_ms,felt_ms,heard_ms,spread_ms,sound_first,display_ms,motor_ms,audio_ms"
        /** About 16 s at 500 Hz. */
        const val Samples = 8_192
        const val FinishAfterMillis = 700L
        /** How long after the last moment's finish [stop] ends: past it, whatever the worker's clock reads. */
        const val StopSlackMillis = 50L
        const val FenceWaitMillis = 500L
        /** The samples before a vibration taken for the noise, and how long after it to look. */
        const val BaselineNanos = 60_000_000L
        const val SearchNanos = 150_000_000L
        /** The least distance from rest taken as the motor moving, in m/s². derived: well past a resting phone's noise. */
        const val MinDeviation = 0.05
        /** The core's "could not say" for where a sound was placed. */
        const val KnownNot = -1L

        fun ms(ns: Long) = ns / 1e6
        fun fmt(v: Double?) = if (v == null) "-" else "%.1f".format(v)
        fun pct(values: List<Double>, p: Double): Double? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            return sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]
        }
    }
}
