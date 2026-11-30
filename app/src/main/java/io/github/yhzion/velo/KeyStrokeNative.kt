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
}
