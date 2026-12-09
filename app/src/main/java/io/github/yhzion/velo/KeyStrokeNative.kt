package io.github.yhzion.velo

/**
 * JNI bridge to what happened to a key of the key bar (`native/src/input/KeyStroke.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #384). Pure decisions with no state: the caller keeps each key's state and passes it back. Use
 * it through [io.github.yhzion.velo.ui.KeyStrokeRules] ([io.github.yhzion.velo.ui.NativeKeyStrokeRules]).
 */
object KeyStrokeNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * What [event] on a key in [state] makes happen, [repeats] whether a hold repeats the key. Packed: the next state in
     * bits 0-7, the moment's code + 1 in bits 8-15 (0 when nothing is told).
     */
    @JvmStatic external fun step(state: Int, event: Int, repeats: Boolean): Int

    /**
     * Whether the phone [device] (`Build.DEVICE`) was measured on, and so the senses of its keys' moments are aligned
     * (`native/src/input/KeyOnset.zig`, #386).
     */
    @JvmStatic external fun aligns(device: String): Boolean

    /**
     * When the senses of a key's moment start on the phone [device], each in ns on `System.nanoTime`'s clock: onset,
     * when to ask for the vibration, when the sound is heard. [shown] is [io.github.yhzion.velo.ui.KeyShown]'s code: a
     * press or a lift is drawn by a frame whose time is [at], and this is asked at [now] in that frame's callback;
     * anything else is due on a beat whose first is [at], [repeatIndex] repeats in (0 for a click). [framePeriod] is the
     * display's, in ns. [barSurface] says the key bar that shows the moment draws on a surface of its own (#809): a
     * lift's frame is then on time, and the lift is planned at the press's display time. Null for a phone never measured.
     */
    @JvmStatic external fun onset(device: String, barSurface: Boolean, shown: Int, now: Long, at: Long, repeatIndex: Int, framePeriod: Long): LongArray?
}
