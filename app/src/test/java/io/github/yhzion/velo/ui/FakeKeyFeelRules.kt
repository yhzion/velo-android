package io.github.yhzion.velo.ui

import android.view.HapticFeedbackConstants

/**
 * Key feel rules for a JVM test, which cannot load the core: the board's table (`Haptics`) written out, for a device
 * that composes ([supported] has [HapticPrimitive.Click]) on API 31 and up, and for one that does not. The core's own
 * table is tested in `KeyFeel.zig`; this one is for the wiring. [asked] records each question.
 */
class FakeKeyFeelRules : KeyFeelRules {
    val asked = mutableListOf<Pair<KeyCapGroup, KeyMoment>>()

    override fun feel(group: KeyCapGroup, moment: KeyMoment, latched: Boolean, sdk: Int, supported: Int): Haptic {
        asked += group to moment
        val rich = sdk >= 31 && supported and HapticPrimitive.Click.bit != 0
        fun compose(vararg steps: FeelStep) = Haptic.Compose(steps.toList())
        fun step(p: HapticPrimitive, s: FeelStrength, scale: Float, delay: Int = 0) = FeelStep(p.code, scale, delay, s)
        fun press() = if (!rich) Haptic.Constant(HapticFeedbackConstants.KEYBOARD_PRESS) else when (group) {
            KeyCapGroup.Escape -> compose(step(HapticPrimitive.Click, FeelStrength.PressEscape, 1f))
            KeyCapGroup.Navigation -> compose(step(HapticPrimitive.Click, FeelStrength.PressNavigation, 0.55f))
            KeyCapGroup.Modifier -> compose(step(HapticPrimitive.Click, FeelStrength.PressModifier, 0.7f))
            KeyCapGroup.Base -> compose(step(HapticPrimitive.Click, FeelStrength.Press, 0.7f))
        }
        fun toggle() = when {
            latched && rich -> compose(step(HapticPrimitive.Tick, FeelStrength.Unlatch, 0.6f))
            latched -> Haptic.Constant(if (sdk >= 34) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.KEYBOARD_RELEASE)
            rich -> compose(step(HapticPrimitive.Click, FeelStrength.CatchClick, 0.8f), step(HapticPrimitive.Tick, FeelStrength.CatchTick, 0.5f, 35))
            else -> Haptic.Constant(if (sdk >= 34) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.KEYBOARD_RELEASE)
        }
        return when (moment) {
            KeyMoment.Down -> press()
            KeyMoment.Up -> when {
                group == KeyCapGroup.Modifier -> toggle()
                rich -> compose(step(HapticPrimitive.Tick, FeelStrength.Release, 0.3f))
                else -> Haptic.Constant(HapticFeedbackConstants.KEYBOARD_RELEASE)
            }
            KeyMoment.Cancel -> Haptic.None
            KeyMoment.Repeat -> if (rich) compose(step(HapticPrimitive.LowTick, FeelStrength.Repeat, 0.4f)) else Haptic.Constant(HapticFeedbackConstants.CLOCK_TICK)
            KeyMoment.Click -> if (group == KeyCapGroup.Modifier) toggle() else press()
            KeyMoment.Lift -> if (rich) compose(step(HapticPrimitive.Thud, FeelStrength.Lift, 0.6f)) else Haptic.Constant(HapticFeedbackConstants.LONG_PRESS)
            KeyMoment.Cross -> Haptic.Constant(if (rich && sdk >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
            KeyMoment.Drop -> Haptic.Constant(HapticFeedbackConstants.CONFIRM)
            KeyMoment.Remove -> Haptic.Constant(if (rich) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
        }
    }
}

/** A device's haptics that only records what it is told to play; it plays the primitives [supported]. */
class RecordingHapticOutput(override var supported: Int = AllPrimitives) : HapticOutput {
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
