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
    /** Whether the card of a tab of another session wants its panes' streams (#511): on screen, and at rest there or wanting them already. */
    @JvmStatic external fun cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean): Boolean
    /** The code of what that card draws: its tile 0, its tile over its panes 1, its panes 2. */
    @JvmStatic external fun cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean): Int
    /** One look at that card's panes, as the bits of the core's CardLook: ready 1, drawn 2, fresh 4 (#511), keeping 8 (#532). What the card saw between two looks — a pane that came, one made anew, one that lost its screen — is what the look reads. */
    @JvmStatic external fun cardLook(was: Int, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean): Int
}
