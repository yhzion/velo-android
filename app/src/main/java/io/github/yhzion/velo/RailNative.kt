package io.github.yhzion.velo

/**
 * JNI bridge to the rail side rules of the core (`native/src/input/RailSide.zig`, through
 * libvelocore.so, `native/src/jni_rail.zig`). Pure decisions with no state: the app keeps the settings.
 * It also holds the strip's double-tap detectors (`native/src/input/DoubleTap.zig`): their state lives in the core,
 * the app keeps only a handle ([tapNew], [tapStep], [tapFree]).
 * It also starts and stops the core's shake sensor (`native/src/sys/shake.zig`), which hears only a whole shake
 * ([shakeSensor], [shakeStart], [shakeRotate], [shakeStop]).
 * A position crosses as its code (left 0, right 1, dynamic 2), an action as its code (double tap
 * rail 0, long press sidebar 1, shake 2); an unknown code is the default (right, double tap rail). What the app knows
 * of the shake's sensor crosses as the code [shakeSensor] gave, or [SENSOR_UNKNOWN] before it has that answer.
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
    /**
     * The code of the action that moves the rail now, or [NO_ACTION] for none (a fixed position); a shake on a device
     * known to have no sensor ([shakeSensor] 0) is the double tap.
     */
    @JvmStatic external fun activeAction(position: Int, action: Int, shakeSensor: Int): Int
    /** The code of the action the setting's menu button shows for the saved [action]: a shake without a sensor shows as the double tap. */
    @JvmStatic external fun shownAction(action: Int, shakeSensor: Int): Int
    /** The code of why the Switch action menu cannot pick [action] on this device: 0 when it can, 1 for no motion sensor (a shake). */
    @JvmStatic external fun unselectable(action: Int, shakeSensor: Int): Int
    /** Whether picking [picked] in the Switch action menu saves it over the [saved] action: not when the button shows it already. */
    @JvmStatic external fun savesPick(saved: Int, picked: Int, shakeSensor: Int): Boolean
    /** The side to save, true for the left, as the user changes the Rail position from [from] to [to]: entering Dynamic keeps the rail where it is. */
    @JvmStatic external fun enter(from: Int, to: Int, savedOnLeft: Boolean): Boolean

    /** The bits of a packed [flip] that hold the position's code (`Flipped.position_mask` in RailSide.zig). */
    const val FLIP_POSITION_MASK = 0xFF
    /** The bit of a packed [flip] that is set when the side is the left (`Flipped.left_bit` in RailSide.zig). */
    const val FLIP_LEFT_BIT = 0x100
    /** What [activeAction] gives when no action moves the rail (`no_action` in RailSide.zig). */
    const val NO_ACTION = -1
    /** The sensor code the app passes before [shakeSensor] has answered (`Sensor.unknown_code` in RailSide.zig): it counts as a sensor. */
    const val SENSOR_UNKNOWN = -1

    // The double tap on the rail's free strip (`native/src/input/DoubleTap.zig`): the detector's state lives in the
    // core, the app holds only its handle. Use it through [io.github.yhzion.velo.ui.RailTapJudge].

    /** A fresh double-tap detector's handle, or 0 when the core could not make one; [tapFree] frees it. */
    @JvmStatic external fun tapNew(): Long
    /**
     * Feeds the detector [handle] one pointer's change in a touch event as the system reported it: [kind] what pointer
     * [pointer] did (down 0, move 1, up 2) at ([x], [y]) px, [tMs] the event's uptime in ms, [pressed] how many pointers
     * of the event are down after it, [consumed] whether a handler before the strip took it. It is judged with the
     * device's thresholds (ms and px; [doubleTapMinTimeMs] is the least time from the first lift to the second press).
     * The core decides which pointer's touches are the taps. Gives 1 when this change completes a clean double tap,
     * else 0; handle 0 and an unknown kind give 0.
     */
    @JvmStatic external fun tapStep(
        handle: Long, kind: Int, pointer: Long, x: Float, y: Float, tMs: Long, pressed: Int, consumed: Boolean,
        doubleTapTimeoutMs: Long, doubleTapMinTimeMs: Long, doubleTapSlopPx: Float, touchSlopPx: Float, longPressTimeoutMs: Long,
    ): Int
    /** Frees the detector [handle]; 0 is nothing to free. */
    @JvmStatic external fun tapFree(handle: Long)

    // The shake that moves the rail (`native/src/sys/shake.zig`): the core reads the sensor on a thread of its own and
    // judges every sample there; only a whole shake reaches Kotlin. Use it through [io.github.yhzion.velo.ui.RailShakeSource]
    // ([io.github.yhzion.velo.ui.NativeRailShake]).

    /**
     * The sensor a shake is felt with: 0 none, 1 linear acceleration, 2 the accelerometer (the core takes gravity out).
     * Any thread: the first call in a process makes the NDK's sensor manager, a binder call to the sensor service.
     */
    @JvmStatic external fun shakeSensor(): Int
    /**
     * Starts feeling shakes with the screen at [rotation] (`Display.getRotation()`), stopping one already started; the
     * core calls [listener]'s `onShake()` once for each shake, on its sensor thread. True once the sensor is on.
     */
    @JvmStatic external fun shakeStart(listener: io.github.yhzion.velo.ui.RailShakeListener, rotation: Int): Boolean
    /** The screen turned to [rotation]: samples are read along its new axes. */
    @JvmStatic external fun shakeRotate(rotation: Int)
    /** Turns the sensor off and ends the thread; no `onShake()` comes after it returns. */
    @JvmStatic external fun shakeStop()
}
