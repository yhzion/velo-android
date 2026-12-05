package io.github.yhzion.velo

/**
 * JNI bridge to what opening a pane from its notification sends next (`native/src/rex/PaneOpen.zig`, through
 * libvelocore.so, `native/src/jni.zig`, #603). Pure: nothing is kept between calls. The input and the answer cross as
 * JSON (the shapes are in PaneOpen.zig). Use it through [PaneOpenRules] ([NativePaneOpenRules]).
 */
object PaneOpenNative {
    init {
        System.loadLibrary("velocore")
    }

    /** What opening a pane does next, for [input] ([PaneOpenInput]); null for input not of its shape. */
    @JvmStatic external fun open(input: String): String?
}
