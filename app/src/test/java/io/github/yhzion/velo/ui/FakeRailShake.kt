package io.github.yhzion.velo.ui

/**
 * A shake source for a JVM test, which cannot load the core: the test says which sensor there is and shakes it itself
 * ([shake]), on the main thread as [NativeRailShake] delivers a shake. It keeps each start, rotation and stop.
 */
class FakeRailShake(
    /** What [askSensor] answers: 0 none, 1 linear acceleration, 2 the accelerometer. */
    var sensorCode: Int = 1,
    /** Whether [start] succeeds. */
    var starts: Boolean = true,
    /** Whether [askSensor] answers as it is asked; when false the answer waits for [answerSensor], as the core's comes later. */
    private val answersAtOnce: Boolean = true,
) : RailShakeSource {
    /** The answer [askSensor] holds back until [answerSensor]. */
    private var waiting: ((Int) -> Unit)? = null

    override fun askSensor(answer: (Int) -> Unit) {
        if (answersAtOnce) answer(sensorCode) else waiting = answer
    }

    /** Gives the answer held back ([answersAtOnce] false): [sensorCode]. */
    fun answerSensor() {
        waiting?.invoke(sensorCode)
        waiting = null
    }

    /** The rotation of each [start], in order. */
    val startedAt = mutableListOf<Int>()
    /** The rotation of each [rotate], in order. */
    val rotatedTo = mutableListOf<Int>()
    /** How many times [stop] stopped a running start. */
    var stops = 0
        private set
    private var heard: (() -> Unit)? = null

    /** Whether shakes are felt now: started and not stopped since. */
    val running get() = heard != null

    override fun start(rotation: Int, onShake: () -> Unit): Boolean {
        stop()
        startedAt += rotation
        if (!starts) return false
        heard = onShake
        return true
    }

    override fun rotate(rotation: Int) {
        rotatedTo += rotation
    }

    override fun stop() {
        if (heard == null) return
        heard = null
        stops++
    }

    /** One shake the core felt; nothing when none are felt. */
    fun shake() {
        heard?.invoke()
    }
}
