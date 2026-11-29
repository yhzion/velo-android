package io.github.yhzion.velo.ui

/**
 * Double-tap judges for a JVM test, which cannot load the core: each answers what the test chose ([answer]), never
 * judges again (`native/src/input/DoubleTap.zig` and its tests do). It keeps every judge it made and what each was told.
 */
class FakeRailTapJudges(
    /** Whether a judge says the last of the touches it was told completed a double tap; by default never. */
    var answer: (touches: List<RailTouch>) -> Boolean = { false },
) {
    /** The judges [make] made, in order. */
    val made = mutableListOf<Judge>()

    fun make(): RailTapJudge = Judge().also { made += it }

    inner class Judge : RailTapJudge {
        /** The touches this judge was told, in order. */
        val touches = mutableListOf<RailTouch>()
        /** The thresholds of each touch, in order. */
        val configs = mutableListOf<RailTapConfig>()
        var closed = false

        override fun step(touch: RailTouch, x: Float, y: Float, tMs: Long, config: RailTapConfig): Boolean {
            check(!closed) { "stepped after close" }
            touches += touch
            configs += config
            return answer(touches)
        }

        override fun close() {
            closed = true
        }
    }

    companion object {
        /**
         * The [answer] that says every second lift a judge is told of completed a double tap: the second, the fourth,
         * and so on, so a judge that lives on after a double tap answers the next one too.
         */
        val onTheSecondLift: (List<RailTouch>) -> Boolean = { t -> t.last() == RailTouch.Up && t.count { it == RailTouch.Up } % 2 == 0 }
    }
}
