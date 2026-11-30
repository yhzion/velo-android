package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.yhzion.velo.KeyLayoutNative
import io.github.yhzion.velo.Settings

/**
 * What a key does, which decides its keycap's colour (#381) and its feel (#384): the core's `Group`
 * (`native/src/input/KeyLayout.zig`), whose names and codes these are.
 */
enum class KeyCapGroup(val code: Int, internal val zigName: String) {
    Escape(KeyLayoutNative.GROUP_ESCAPE, "escape"),
    Base(KeyLayoutNative.GROUP_BASE, "base"),
    Modifier(KeyLayoutNative.GROUP_MODIFIER, "modifier"),
    Navigation(KeyLayoutNative.GROUP_NAVIGATION, "navigation");

    companion object {
        /** The group of [code]; an unknown code is [Base], every other key's group. */
        fun ofCode(code: Int): KeyCapGroup = entries.firstOrNull { it.code == code } ?: Base
    }
}

/** A cell of the two-row grid: [row] 0 is row 1 (the top); the column just past the last is the extra column. */
data class GridCell(val row: Int, val column: Int)

/** A screen reader's move of a key in the two-row grid: the core's `Direction`. */
enum class GridMove(val code: Int, internal val zigName: String) {
    Up(KeyLayoutNative.DIRECTION_UP, "up"),
    Down(KeyLayoutNative.DIRECTION_DOWN, "down"),
    Left(KeyLayoutNative.DIRECTION_LEFT, "left"),
    Right(KeyLayoutNative.DIRECTION_RIGHT, "right"),
}

/**
 * The two-row grid in use: [columns] cells in each of two rows, [cells] row 1 then row 2, null for an empty cell.
 */
data class KeyGrid(val columns: Int, val cells: List<String?>) {
    /** The key in [cell], null for an empty one or no cell. */
    fun at(cell: GridCell): String? =
        if (cell.row in 0..1 && cell.column in 0 until columns) cells[cell.row * columns + cell.column] else null

    /** Row 1 ([row] 0) or row 2. */
    fun row(row: Int): List<String?> = cells.subList(row * columns, (row + 1) * columns)

    /** The cell that holds [key]; null when it is not in the grid. */
    fun cellOf(key: String): GridCell? = cells.indexOf(key).takeIf { it >= 0 }?.let { GridCell(it / columns, it % columns) }

    companion object {
        val Empty = KeyGrid(0, emptyList())
    }
}

/**
 * The bar's cells as they lie under a drag, in px of the bar (0 at its left and top edges): [columns] × [rows] cells
 * of [cellWidth] × [cellHeight], [gap] apart and [padding] from the edges, scrolled by [scroll], [width] wide. [extra]
 * offers the column past the last (the two-row editor's new column; on the one row, the place after the last key).
 */
data class BarGeometry(
    val cellWidth: Float, val cellHeight: Float, val gap: Float, val padding: Float,
    val columns: Int, val rows: Int, val scroll: Float, val width: Float, val extra: Boolean,
)

/** Where a drop lands on the bar. */
sealed interface BarDrop {
    /** Outside the bar: the drop removes the key. */
    data object Off : BarDrop
    /** On a cell. */
    data class OnCell(val cell: GridCell) : BarDrop
    /** On the extra column, in [row]. */
    data class Extra(val row: Int) : BarDrop

    companion object {
        /** A drop packed as the core packs it (`packDrop`). */
        fun unpack(code: Int): BarDrop = when {
            code < 0 -> Off
            code and KeyLayoutNative.DROP_EXTRA != 0 -> Extra((code shr 16) and 0xFF)
            else -> OnCell(GridCell((code shr 16) and 0xFF, code and 0xFFFF))
        }
    }
}

/**
 * The key bar's two layouts and every edit to them (#379): the one-row list (`keyBar`) and the two-row grid with
 * empty cells (`keyBarGrid`). The app's are the core's ([NativeKeyLayoutRules], `native/src/input/KeyLayout.zig`); a
 * JVM test, which cannot load the core, provides its own through [LocalKeyLayoutRules].
 *
 * An edit gives the layout to save, or null when nothing changes. The grid crosses as its saved string, [saved] null
 * while none is saved: the grid in use is then the one row ([keys]) split in half, and any edit saves it from then on.
 */
interface KeyLayoutRules {
    /** Whether the bar shows the two-row grid: only an [upright] window where the one row does not fit ([oneRowFits]). */
    fun usesGrid(upright: Boolean, oneRowFits: Boolean): Boolean
    /** The group of [key]; a key the app does not know is [KeyCapGroup.Base]. */
    fun group(key: String): KeyCapGroup
    /** Where a drop at ([x], [y]) px of the bar laid out as [geometry] lands. */
    fun dropTarget(geometry: BarGeometry, x: Float, y: Float): BarDrop
    /**
     * The [armed] modifiers that stay armed when the bar shows [shown]: those still on it (#380). A latch on a key the
     * layout no longer shows would reach the next key with nothing lit, so it lets go. Null when every one stays.
     */
    fun keepArmed(armed: Set<String>, shown: List<String>): Set<String>?

    /** The key at [from] goes to index [to] of the row after the move; the others shift. */
    fun rowMove(keys: List<String>, from: Int, to: Int): List<String>?
    /** [key] dropped from the list at index [at]; a key already on the bar moves there. */
    fun rowInsert(keys: List<String>, key: String, at: Int): List<String>?
    /**
     * A tap on [key] in the list: removes it, or adds it as the app always has (`/` first, before a trailing Backspace,
     * else last). The bar keeps one key at least: its only key is not removed, by this or by [rowRemove].
     */
    fun rowToggle(keys: List<String>, key: String): List<String>?
    /** [key] leaves the bar. */
    fun rowRemove(keys: List<String>, key: String): List<String>?
    /** Move earlier, or [later], by one place the key at [index]; null at the end it faces. */
    fun rowStep(keys: List<String>, index: Int, later: Boolean): List<String>?

    /** The grid in use: the saved one, else the one derived from [keys]. */
    fun grid(saved: String?, keys: List<String>): KeyGrid
    /** The key in [from] goes to [to]: into an empty cell (its old cell empties), onto a key (they swap), or the extra column. */
    fun gridMove(saved: String?, keys: List<String>, from: GridCell, to: GridCell): String?
    /** [key] from the list into [to] (or the extra column); a key there leaves the bar. */
    fun gridPlace(saved: String?, keys: List<String>, key: String, to: GridCell): String?
    /** A tap on [key] in the list: removes it, or adds it to the first empty cell in reading order, else a new column. */
    fun gridToggle(saved: String?, keys: List<String>, key: String): String?
    /** [key]'s cell becomes empty; no other key moves. The grid's only key stays, here and in [gridToggle]. */
    fun gridRemove(saved: String?, keys: List<String>, key: String): String?
    /** The screen reader's [move] of the key in [from]: one cell, swapping with a key there; null off the edge. */
    fun gridStep(saved: String?, keys: List<String>, from: GridCell, move: GridMove): String?
}

/** The core's key layout rules ([KeyLayoutNative]). */
object NativeKeyLayoutRules : KeyLayoutRules {
    private fun oneRow(keys: List<String>) = keys.joinToString(",")
    private fun row(saved: String?) = saved?.let { readKeyOrder(it, ordered = true) }

    override fun usesGrid(upright: Boolean, oneRowFits: Boolean) = KeyLayoutNative.usesGrid(upright, oneRowFits)
    override fun group(key: String) = KeyCapGroup.ofCode(KeyLayoutNative.group(key))
    override fun dropTarget(geometry: BarGeometry, x: Float, y: Float) = with(geometry) {
        BarDrop.unpack(KeyLayoutNative.dropTarget(x, y, cellWidth, cellHeight, gap, padding, columns, rows, scroll, width, extra))
    }

    override fun keepArmed(armed: Set<String>, shown: List<String>) =
        KeyLayoutNative.keepArmed(armed.joinToString(","), oneRow(shown))?.split(',')?.filter { it.isNotEmpty() }?.toSet()

    override fun rowMove(keys: List<String>, from: Int, to: Int) = row(KeyLayoutNative.rowMove(oneRow(keys), from, to))
    override fun rowInsert(keys: List<String>, key: String, at: Int) = row(KeyLayoutNative.rowInsert(oneRow(keys), key, at))
    override fun rowToggle(keys: List<String>, key: String) = row(KeyLayoutNative.rowToggle(oneRow(keys), key))
    override fun rowRemove(keys: List<String>, key: String) = row(KeyLayoutNative.rowRemove(oneRow(keys), key))
    override fun rowStep(keys: List<String>, index: Int, later: Boolean) = row(KeyLayoutNative.rowStep(oneRow(keys), index, later))

    override fun grid(saved: String?, keys: List<String>): KeyGrid {
        val cells = KeyLayoutNative.grid(saved, oneRow(keys)) ?: return KeyGrid.Empty
        return KeyGrid(cells.size / 2, cells.map { it.ifEmpty { null } })
    }
    override fun gridMove(saved: String?, keys: List<String>, from: GridCell, to: GridCell) =
        KeyLayoutNative.gridMove(saved, oneRow(keys), from.row, from.column, to.row, to.column)
    override fun gridPlace(saved: String?, keys: List<String>, key: String, to: GridCell) =
        KeyLayoutNative.gridPlace(saved, oneRow(keys), key, to.row, to.column)
    override fun gridToggle(saved: String?, keys: List<String>, key: String) = KeyLayoutNative.gridToggle(saved, oneRow(keys), key)
    override fun gridRemove(saved: String?, keys: List<String>, key: String) = KeyLayoutNative.gridRemove(saved, oneRow(keys), key)
    override fun gridStep(saved: String?, keys: List<String>, from: GridCell, move: GridMove) =
        KeyLayoutNative.gridStep(saved, oneRow(keys), from.row, from.column, move.code)
}

/** The key layout rules the key bar and the Keyboard settings ask: the core's, unless a JVM test provides its own. */
val LocalKeyLayoutRules = staticCompositionLocalOf<KeyLayoutRules> { NativeKeyLayoutRules }

/** The two-row grid in use for [settings]: its saved grid ([Settings.keyBarGrid]), else its one row split in half. */
@Composable
fun rememberKeyBarGrid(settings: Settings): KeyGrid {
    val rules = LocalKeyLayoutRules.current
    val saved = settings.keyBarGrid
    val keys = settings.keyBar
    return remember(rules, saved, keys) { rules.grid(saved, keys) }
}
