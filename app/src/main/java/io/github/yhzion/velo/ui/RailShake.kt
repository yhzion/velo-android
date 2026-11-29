package io.github.yhzion.velo.ui

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.yhzion.velo.RailNative
import kotlin.concurrent.thread

/**
 * The shake that moves the rail in Dynamic (#301). The app's is the core's ([NativeRailShake]): it reads the motion
 * sensor and judges each sample on a thread of its own, so the samples never reach Kotlin. A JVM test, which cannot
 * load the core, passes one it shakes itself. Main thread only.
 */
interface RailShakeSource {
    /**
     * Asks which sensor a shake is felt with on this device; [answer] gets its code on the main thread, once: 0 none,
     * 1 linear acceleration, 2 the accelerometer. The core's is asked on a thread of its own ([NativeRailShake]).
     */
    fun askSensor(answer: (Int) -> Unit)
    /**
     * Starts feeling shakes with the screen at [rotation] (`Display.getRotation()`); [onShake] runs on the main thread,
     * once for each shake, until [stop]. One already started is stopped first. False when it could not start.
     */
    fun start(rotation: Int, onShake: () -> Unit): Boolean
    /** The screen turned to [rotation] while shakes are felt. */
    fun rotate(rotation: Int)
    /** Stops feeling shakes; [start]'s `onShake` does not run after it. Nothing when none are felt. */
    fun stop()
}

/** What the core calls on its sensor thread for each shake it felt ([RailNative.shakeStart]); looked up by name. */
interface RailShakeListener {
    fun onShake()
}

/** The core's shake ([RailNative]). */
object NativeRailShake : RailShakeSource {
    private val main = Handler(Looper.getMainLooper())
    /** The listener of the running start, null when stopped: a shake posted before a stop is dropped. */
    private var current: Listener? = null

    /**
     * Asks on a thread of its own: the first ask in a process makes the NDK's sensor manager, a binder call to the
     * sensor service, which the main thread would otherwise wait for at every cold start (#297). The answer is posted
     * to the main thread, as the CA export's end is ([io.github.yhzion.velo.TrustedCas.start]).
     */
    override fun askSensor(answer: (Int) -> Unit) {
        thread(name = "velo-shake-ask", isDaemon = true) {
            val code = RailNative.shakeSensor()
            main.post { answer(code) }
        }
    }

    override fun start(rotation: Int, onShake: () -> Unit): Boolean {
        stop()
        val listener = Listener(onShake)
        if (!RailNative.shakeStart(listener, rotation)) return false
        current = listener
        return true
    }

    override fun rotate(rotation: Int) {
        if (current != null) RailNative.shakeRotate(rotation)
    }

    override fun stop() {
        if (current == null) return
        current = null
        RailNative.shakeStop()
    }

    private class Listener(private val heard: () -> Unit) : RailShakeListener {
        /** On the core's sensor thread: the shake is acted on in the main thread, if this start still runs then. */
        override fun onShake() {
            main.post { if (current === this) heard() }
        }
    }
}

/**
 * Feels shakes from [source] for the screen [view] is on, turning them as the screen turns (a half turn changes no
 * configuration, so the display is watched), and calls [onShake] for each. It gives back what stops it.
 */
internal fun feelRailShakes(view: View, source: RailShakeSource, onShake: () -> Unit): () -> Unit {
    val display = view.display
    if (!source.start(display?.rotation ?: 0, onShake)) return {}
    val displays = view.context.getSystemService(DisplayManager::class.java)
    val watch = display?.let { shown ->
        object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == shown.displayId) source.rotate(shown.rotation)
            }
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
        }
    }
    watch?.let { displays?.registerDisplayListener(it, Handler(Looper.getMainLooper())) }
    return {
        watch?.let { displays?.unregisterDisplayListener(it) }
        source.stop()
    }
}
