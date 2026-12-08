package io.github.yhzion.velo

/**
 * JNI bridge to the geometry of a pane's move (`native/src/rex/PaneMove.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #780). Pure: nothing is kept between calls; the tab's layout tree, the point, the
 * rectangles and the place cross as JSON (the shapes are in PaneMove.zig). Use it through
 * [io.github.yhzion.velo.ui.PaneMoveRules] ([io.github.yhzion.velo.ui.NativePaneMoveRules]).
 */
object PaneMoveNative {
    init {
        System.loadLibrary("velocore")
    }

    /** The rectangles of the tab's tiled panes (`PaneMove.rects`), as JSON. */
    @JvmStatic external fun rects(input: String): String

    /** What a release at the point would do (`PaneMove.place`), as JSON; null for no place. */
    @JvmStatic external fun placeAt(input: String): String?

    /** The server's direction word for a screen edge (`PaneMove.dir`). */
    @JvmStatic external fun wireDir(edge: String, rtl: Boolean): String
}
