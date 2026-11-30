package io.github.yhzion.velo

/**
 * JNI bridge to the key bar's two layouts (`native/src/input/KeyLayout.zig`, through libvelocore.so, `native/src/jni.zig`,
 * #379). Pure decisions with no state. The saved strings cross as they are saved: the one-row layout (`keyBar`, names
 * joined by `,`) and the grid (`keyBarGrid`, null when none is saved, then derived from the one row). Each edit gives
 * the string to save, or null when nothing changes. A cell is its row (0 is row 1) and column.
 * Use it through [io.github.yhzion.velo.ui.KeyLayoutRules] ([io.github.yhzion.velo.ui.NativeKeyLayoutRules]).
 */
object KeyLayoutNative {
    init {
        System.loadLibrary("velocore")
    }

    /** Whether the bar shows the two-row grid: an [upright] window where the one row does not fit ([oneRowFits]). */
    @JvmStatic external fun usesGrid(upright: Boolean, oneRowFits: Boolean): Boolean
    /** The [key]'s group: [GROUP_ESCAPE], [GROUP_BASE], [GROUP_MODIFIER] or [GROUP_NAVIGATION]. */
    @JvmStatic external fun group(key: String): Int
    /**
     * Where a drop at ([x], [y]) px of the bar lands, packed: [DROP_OFF], else the column in bits 0-15, the row in bits
     * 16-23 and [DROP_EXTRA] for the extra column. The bar has [columns] × [rows] cells of [cellWidth] × [cellHeight],
     * [gap] apart and [padding] from its edges, is scrolled by [scroll] and [width] wide; [extra] offers the column
     * past the last.
     */
    @JvmStatic external fun dropTarget(
        x: Float, y: Float, cellWidth: Float, cellHeight: Float, gap: Float, padding: Float,
        columns: Int, rows: Int, scroll: Float, width: Float, extra: Boolean,
    ): Int

    /** The key at [from] goes to index [to] of the row after the move. */
    @JvmStatic external fun rowMove(oneRow: String, from: Int, to: Int): String?
    /** [key] dropped from the list at index [at] (a key on the bar moves there). */
    @JvmStatic external fun rowInsert(oneRow: String, key: String, at: Int): String?
    /** A tap on [key] in the list: removes it, or adds it as the app always has (`/` first, before a trailing Backspace, else last). */
    @JvmStatic external fun rowToggle(oneRow: String, key: String): String?
    /** [key] leaves the bar. */
    @JvmStatic external fun rowRemove(oneRow: String, key: String): String?
    /** The [armed] modifiers (`,`-joined) still among the keys the bar [shown]; null when every one is. */
    @JvmStatic external fun keepArmed(armed: String, shown: String): String?
    /** Move earlier or [later] by one place the key at [index]. */
    @JvmStatic external fun rowStep(oneRow: String, index: Int, later: Boolean): String?

    /** The grid in use as its cells, row 1 then row 2, an empty cell as ""; null without memory. */
    @JvmStatic external fun grid(grid: String?, oneRow: String): Array<String>?
    /** The key in the from cell goes to the to cell (the extra column at [toColumn] = the columns): into an empty cell, or swapped. */
    @JvmStatic external fun gridMove(grid: String?, oneRow: String, fromRow: Int, fromColumn: Int, toRow: Int, toColumn: Int): String?
    /** [key] from the list into that cell (or the extra column); a key there leaves the bar. */
    @JvmStatic external fun gridPlace(grid: String?, oneRow: String, key: String, row: Int, column: Int): String?
    /** A tap on [key] in the list: removes it, or adds it to the first empty cell, else a new column. */
    @JvmStatic external fun gridToggle(grid: String?, oneRow: String, key: String): String?
    /** [key]'s cell becomes empty. */
    @JvmStatic external fun gridRemove(grid: String?, oneRow: String, key: String): String?
    /** The screen reader's move of the key in that cell: [direction] [DIRECTION_UP] to [DIRECTION_RIGHT]. */
    @JvmStatic external fun gridStep(grid: String?, oneRow: String, row: Int, column: Int, direction: Int): String?

    /** `Group` codes in KeyLayout.zig. */
    const val GROUP_ESCAPE = 0
    const val GROUP_BASE = 1
    const val GROUP_MODIFIER = 2
    const val GROUP_NAVIGATION = 3

    /** `Direction` codes in KeyLayout.zig. */
    const val DIRECTION_UP = 0
    const val DIRECTION_DOWN = 1
    const val DIRECTION_LEFT = 2
    const val DIRECTION_RIGHT = 3

    /** A drop off the bar (`packDrop`). */
    const val DROP_OFF = -1
    /** The bit of a drop on the extra column (`packDrop`). */
    const val DROP_EXTRA = 1 shl 24
}
