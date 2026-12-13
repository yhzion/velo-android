package io.github.yhzion.velo

/**
 * JNI bridge to what the Typing group of Settings › Keyboard shows and answers with
 * (`native/src/input/TypingFeel.zig`, through libvelocore.so, `native/src/jni.zig`, #402). Pure decisions with no
 * state. Use it through [io.github.yhzion.velo.ui.TypingFeelRules] ([io.github.yhzion.velo.ui.NativeTypingFeelRules]).
 */
object TypingFeelNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * The group with Haptic feedback [haptics], Key sounds [keySounds], the phone's ringer in [ringerMode]
     * (`AudioManager`'s) and the key sounds' output judged too slow or not ([outputSlow]). Packed: Volume dimmed in
     * bit 0, the key feels dimmed in bit 1, the note under Key sounds in bits 2-3, the Try your key feel bar's hint in bits 4-6.
     */
    @JvmStatic external fun group(haptics: Boolean, keySounds: Boolean, ringerMode: Int, outputSlow: Boolean): Int

    /**
     * Whether [change] (the core's `Change` code) is answered with one tap of the Try your key feel bar's Tab key. [on]: what a
     * switch was turned to; [haptics], [keySounds]: the two switches after the change; [tabHeld]: a finger holds that key.
     */
    @JvmStatic external fun tap(change: Int, on: Boolean, haptics: Boolean, keySounds: Boolean, tabHeld: Boolean): Boolean

    /** How long after it went down the key of an answering tap comes back up, in ms. */
    @JvmStatic external fun tapMillis(): Int
}
