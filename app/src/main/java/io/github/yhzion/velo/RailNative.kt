package io.github.yhzion.velo

/**
 * JNI bridge to the rail side rules of the core (`native/src/input/RailSide.zig`, through
 * libvelocore.so, `native/src/jni.zig`). Pure decisions with no state: the app keeps the settings.
 * A position crosses as its code (left 0, right 1, dynamic 2), an action as its code (double tap
 * rail 0, long press sidebar 1, shake 2); an unknown code is the default (right, double tap rail).
 * Use it through [io.github.yhzion.velo.ui.RailRules] ([io.github.yhzion.velo.ui.NativeRailRules]).
 */
object RailNative {
    init {
        System.loadLibrary("velocore")
    }

    /** Whether the rail is on the left: left and right say so, dynamic keeps [savedOnLeft]. */
    @JvmStatic external fun effectiveOnLeft(position: Int, savedOnLeft: Boolean): Boolean
    /**
     * The settings that put the rail on the other side, in one Int: the position's code in bits 0-7
     * (`result and 0xFF`), and bit 8 set when the side is the left (`result and 0x100 != 0`).
     * Dynamic changes only the side; left and right become the other one and keep [onLeft].
     */
    @JvmStatic external fun flip(position: Int, onLeft: Boolean): Int
    /** The code of the action that moves the rail now, or -1 for none (a fixed position); a shake without a sensor is the double tap. */
    @JvmStatic external fun activeAction(position: Int, action: Int, shakeAvailable: Boolean): Int
    /** The code of the action the setting's menu button shows for the saved [action]: a shake without a sensor shows as the double tap. */
    @JvmStatic external fun shownAction(action: Int, shakeAvailable: Boolean): Int
}
