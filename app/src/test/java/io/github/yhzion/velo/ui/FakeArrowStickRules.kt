package io.github.yhzion.velo.ui

/**
 * The Arrows key's rule for a JVM test, which cannot load the core (#669): the answers the test chose ([answer]), never
 * the core's rule again (it is tested in `ArrowStick.zig`). Without one, every event answers [ArrowStep.Idle]: nothing
 * to send, nothing to stop, nothing to wait for. [hold] and [flick] give the shapes a test of the bar needs, each named by
 * the test. [asked] records each event the bar tells, with the offset, the dead zone, the time and the timing it gave;
 * [sends] the time and the arrow of each answer that named a send, and whether it was sent as a tap.
 */
class FakeArrowStickRules(var answer: (Asked) -> ArrowStep = { ArrowStep.Idle }) : ArrowStickRules {
    data class Asked(val event: ArrowStickEvent, val dx: Float, val dy: Float, val slop: Float, val nowMillis: Long, val timing: JoystickTiming)

    val asked = mutableListOf<Asked>()

    val sends = mutableListOf<Triple<Long, String, Boolean>>()

    override fun step(state: ArrowStep, event: ArrowStickEvent, dx: Float, dy: Float, slop: Float, nowMillis: Long, timing: JoystickTiming): ArrowStep {
        val question = Asked(event, dx, dy, slop, nowMillis, timing)
        asked += question
        return answer(question).also { told -> told.send?.let { sends += Triple(nowMillis, it, told.flick) } }
    }

    companion object {
        /**
         * A step that tells the bar to send [send] (as a tap if [flick]), to end [stop]'s run, and to tell `Due` at
         * [wakeMillis], in the bits the bar reads (`ArrowStick.pack`).
         */
        fun step(send: String? = null, flick: Boolean = false, stop: String? = null, wakeMillis: Long? = null): ArrowStep {
            fun code(arrow: String?) = (ArrowKeys.indexOf(arrow) + 1).toLong()
            var bits = (code(send) shl 8) or (code(stop) shl 12)
            if (flick) bits = bits or (1L shl 11)
            if (wakeMillis != null) bits = bits or (1L shl 15) or (wakeMillis shl 16)
            return ArrowStep(bits)
        }

        /**
         * A hold toward [arrow], as the test moves the finger: a move away from where it landed is the finger leaving the
         * dead zone, which waits the timing's delay as the bar gave it; each due sends [arrow] and waits the timing's interval; a
         * move back to where it landed, a lift and a taken-away touch end [arrow]'s run if it sent, and wait for nothing.
         */
        fun hold(arrow: String): (Asked) -> ArrowStep {
            var wake: Long? = null
            var running = false
            fun end(): String? = (if (running) arrow else null).also { running = false; wake = null }
            return { a ->
                when (a.event) {
                    ArrowStickEvent.Down -> step(stop = end())
                    ArrowStickEvent.Move ->
                        if (a.dx == 0f && a.dy == 0f) step(stop = end())
                        else step(wakeMillis = (wake ?: (a.nowMillis + a.timing.delayMillis)).also { wake = it })
                    ArrowStickEvent.Due -> {
                        running = true
                        val interval = if (arrow == "Up" || arrow == "Down") a.timing.verticalMillis else a.timing.horizontalMillis
                        step(send = arrow, wakeMillis = (a.nowMillis + interval).also { wake = it })
                    }
                    ArrowStickEvent.Up, ArrowStickEvent.Cancel -> step(stop = end())
                }
            }
        }

        /** A flick toward [arrow]: a lift away from where the finger landed sends it as a tap; every other event, nothing. */
        fun flick(arrow: String): (Asked) -> ArrowStep = { a ->
            if (a.event == ArrowStickEvent.Up && (a.dx != 0f || a.dy != 0f)) step(send = arrow, flick = true) else ArrowStep.Idle
        }
    }
}
