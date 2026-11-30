package io.github.yhzion.velo.ui

/**
 * Key feel rules for a JVM test, which cannot load the core: the answers the test chose, never the table again (the
 * table is tested in `KeyFeel.zig`). An answer for a group's moment with its latch ([exact]) comes first, then one for
 * a preset's moment ([byPreset]), then one for the moment on any key ([byMoment]); else each moment has its own mark
 * ([mark]), a constant no other moment gives. [asked] records each question's key, moment and latch, [presets] its
 * preset, [supported] and [lengths] what the last one gave of the device.
 */
class FakeKeyFeelRules(
    var byMoment: Map<KeyMoment, Haptic> = emptyMap(),
    var exact: Map<Triple<KeyCapGroup, KeyMoment, Boolean>, Haptic> = emptyMap(),
    var byPreset: Map<Pair<KeyFeelPreset, KeyMoment>, Haptic> = emptyMap(),
) : KeyFeelRules {
    val asked = mutableListOf<Triple<KeyCapGroup, KeyMoment, Boolean>>()
    val presets = mutableListOf<KeyFeelPreset>()
    var supported: Int? = null
    var lengths: Int? = null

    override fun feel(preset: KeyFeelPreset, group: KeyCapGroup, moment: KeyMoment, latched: Boolean, sdk: Int, supported: Int, lengths: Int): Haptic {
        val question = Triple(group, moment, latched)
        asked += question
        presets += preset
        this.supported = supported
        this.lengths = lengths
        return exact[question] ?: byPreset[preset to moment] ?: byMoment[moment] ?: mark(moment)
    }

    companion object {
        /** The mark of [moment]: a constant no other moment gives, and no Android constant. */
        fun mark(moment: KeyMoment) = Haptic.Constant(900 + moment.code)
    }
}

/**
 * Stroke rules for a JVM test: the answers the test chose ([answers], by event), never the core's table again (it is
 * tested in `KeyStroke.zig`). Without one, an event tells its own moment (a send tells nothing, a repeated send a
 * repeat) and leaves the key idle. [asked] records each question: the state given, the event and whether the key repeats.
 */
class FakeKeyStrokeRules(var answers: Map<StrokeEvent, StrokeStep> = emptyMap()) : KeyStrokeRules {
    val asked = mutableListOf<Triple<Int, StrokeEvent, Boolean>>()

    override fun step(state: Int, event: StrokeEvent, repeats: Boolean): StrokeStep {
        asked += Triple(state, event, repeats)
        return answers[event] ?: StrokeStep(StrokeStep.Idle, when (event) {
            StrokeEvent.Down -> KeyMoment.Down
            StrokeEvent.Up -> KeyMoment.Up
            StrokeEvent.Cancel -> KeyMoment.Cancel
            StrokeEvent.Sent -> null
            StrokeEvent.SentRepeat -> KeyMoment.Repeat
        })
    }
}

/** A device's haptics that only records what it is told to play; it plays the primitives [supported], for [lengths]. */
class RecordingHapticOutput(override var supported: Int = AllPrimitives, override var lengths: Int = 0) : HapticOutput {
    val played = mutableListOf<Haptic>()

    override fun constant(constant: Int) {
        played += Haptic.Constant(constant)
    }

    override fun compose(steps: List<FeelStep>) {
        played += Haptic.Compose(steps)
    }

    companion object {
        val AllPrimitives = HapticPrimitive.entries.fold(0) { bits, p -> bits or p.bit }
    }
}
