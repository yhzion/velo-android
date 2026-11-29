package io.github.yhzion.velo

/**
 * JNI bridge to the remote and This Device icon rules of the core (`native/src/sidebar/RemoteIcon.zig`, through
 * libvelocore.so, `native/src/jni.zig`). Pure answers with no state: the app keeps the chosen id. An icon crosses as its
 * code, its place in the picker (0 laptop … 11 globe); an unknown code is the laptop.
 * Use it through [io.github.yhzion.velo.ui.RemoteIconRules] ([io.github.yhzion.velo.ui.NativeRemoteIconRules]).
 */
object RemoteIconNative {
    init {
        System.loadLibrary("velocore")
    }

    /** How many icons the picker shows. */
    @JvmStatic external fun count(): Int
    /** The id the app stores for the icon at [code], and its drawable's name (`ic_remote_<id>`). */
    @JvmStatic external fun id(code: Int): String
    /** The name the picker shows under the icon at [code], which a screen reader says too. */
    @JvmStatic external fun label(code: Int): String
    /** The code of the icon the saved [value] names: an empty or unknown one is the laptop, or the phone [forDevice]. */
    @JvmStatic external fun parse(value: String, forDevice: Boolean): Int
    /** The rows of the picker's grid with [columns] cells to a row; 0 for no columns. */
    @JvmStatic external fun gridRows(columns: Int): Int
    /** The columns of that grid: no more than there are icons; 0 for no columns. */
    @JvmStatic external fun gridColumns(columns: Int): Int
    /** The row, from 0, of the icon at [index] in a grid of [columns] cells to a row; -1 for no place. */
    @JvmStatic external fun gridRow(index: Int, columns: Int): Int
    /** The column, from 0, of the icon at [index] in a grid of [columns] cells to a row; -1 for no place. */
    @JvmStatic external fun gridColumn(index: Int, columns: Int): Int
}
