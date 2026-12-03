package io.github.yhzion.velo

/**
 * JNI bridge to the one order of every tab of every connected remote (`native/src/rex/GlobalTabs.zig`, through
 * libvelocore.so, `native/src/jni.zig`, #507). Pure: nothing is kept between calls. The order crosses as JSON both
 * ways (the shapes are in GlobalTabs.zig); the feel as its code (tick 0, boundary 1).
 * Use it through [io.github.yhzion.velo.ui.GlobalTabRules] ([io.github.yhzion.velo.ui.NativeGlobalTabRules]).
 */
object GlobalTabsNative {
    init {
        System.loadLibrary("velocore")
    }

    /** The order of every tab [json] lists ([io.github.yhzion.velo.ui.globalInput]); null for input not of its shape. */
    @JvmStatic external fun order(json: String): String?
    /** The code of the feel of passing from a slot of [fromGroup] to a slot of [toGroup]: tick 0, boundary 1. */
    @JvmStatic external fun feel(fromGroup: Int, toGroup: Int): Int
}
