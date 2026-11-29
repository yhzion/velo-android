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
     * The settings that put the rail on the other side, in one Int (`Flipped.pack`): the position's code in bits 0-7
     * ([FLIP_POSITION_MASK]), and [FLIP_LEFT_BIT] set when the side is the left; [io.github.yhzion.velo.ui.unpackRailFlip]
     * reads it. Dynamic changes only the side; left and right become the other one and keep [onLeft].
     */
    @JvmStatic external fun flip(position: Int, onLeft: Boolean): Int
    /** The code of the action that moves the rail now, or [NO_ACTION] for none (a fixed position); a shake without a sensor is the double tap. */
    @JvmStatic external fun activeAction(position: Int, action: Int, shakeAvailable: Boolean): Int
    /** The code of the action the setting's menu button shows for the saved [action]: a shake without a sensor shows as the double tap. */
    @JvmStatic external fun shownAction(action: Int, shakeAvailable: Boolean): Int
    /** The code of why the Switch action menu cannot pick [action] on this device: 0 when it can, 1 for no motion sensor (a shake). */
    @JvmStatic external fun unselectable(action: Int, shakeAvailable: Boolean): Int

    /** The bits of a packed [flip] that hold the position's code (`Flipped.position_mask` in RailSide.zig). */
    const val FLIP_POSITION_MASK = 0xFF
    /** The bit of a packed [flip] that is set when the side is the left (`Flipped.left_bit` in RailSide.zig). */
    const val FLIP_LEFT_BIT = 0x100
    /** What [activeAction] gives when no action moves the rail (`no_action` in RailSide.zig). */
    const val NO_ACTION = -1
}
