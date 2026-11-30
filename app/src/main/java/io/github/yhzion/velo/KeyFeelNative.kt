package io.github.yhzion.velo

/**
 * JNI bridge to which feel each key touch gets (`native/src/input/KeyFeel.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #384, #401). Pure decisions with no state. Use it through [io.github.yhzion.velo.ui.KeyFeelRules]
 * ([io.github.yhzion.velo.ui.NativeKeyFeelRules]).
 */
object KeyFeelNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * What a device on API [sdk] that plays the composition primitives [supported] (bit `code` for each) plays for
     * [moment] on a key of [group] ([KeyLayoutNative.group]) in the key feel preset [preset] (#401); [latched] is whether
     * the key, a modifier, was latched before. [lengths]: how long the device plays each primitive, in ms, a byte each
     * (click, thud, tick, low tick from the lowest byte; 0 when unknown), from which the core times a second step.
     * Packed: `[0]` nothing, `[1, constant]` a `HapticFeedbackConstants` constant, or `[2, …]` a composition, four for
     * each step: its primitive, its scale in thousandths, Android's delay before it in ms and its strength's code.
     */
    @JvmStatic external fun feel(preset: Int, group: Int, moment: Int, latched: Boolean, sdk: Int, supported: Int, lengths: Int): IntArray?
}
