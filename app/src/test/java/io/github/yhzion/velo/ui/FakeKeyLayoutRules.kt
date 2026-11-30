package io.github.yhzion.velo.ui

/**
 * Key layout rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/input/KeyLayout.zig` and its tests hold them). It keeps the questions it was asked.
 */
open class FakeKeyLayoutRules(
    /** What [usesGrid] gives. */
    var grid: Boolean = false,
    /** What [group] gives for a key; one not listed is [KeyCapGroup.Base]. */
    var groups: Map<String, KeyCapGroup> = emptyMap(),
    /** What [dropTarget] gives. */
    var drop: BarDrop = BarDrop.Off,
    /** What every one-row edit gives; null is no change. */
    var row: List<String>? = null,
    /** What [grid] gives. */
    var shown: KeyGrid = KeyGrid.Empty,
    /** What every grid edit gives; null is no change. */
    var saves: String? = null,
    /** What [keepArmed] gives; null is no change. */
    var keeps: Set<String>? = null,
) : KeyLayoutRules {
    /** The (upright, oneRowFits) of each [usesGrid], in order. */
    val usesGridAsked = mutableListOf<Pair<Boolean, Boolean>>()
    /** The (armed, shown) of each [keepArmed], in order. */
    val keepAsked = mutableListOf<Pair<Set<String>, List<String>>>()
    /** The (geometry, x, y) of each [dropTarget], in order. */
    val dropsAsked = mutableListOf<Triple<BarGeometry, Float, Float>>()
    /** The (saved, keys) of each [grid], in order. */
    val gridAsked = mutableListOf<Pair<String?, List<String>>>()
    /** Each edit asked, by its name and arguments, in order. */
    val edits = mutableListOf<List<Any?>>()

    override fun usesGrid(upright: Boolean, oneRowFits: Boolean): Boolean {
        usesGridAsked += upright to oneRowFits
        return grid
    }
    override fun group(key: String) = groups[key] ?: KeyCapGroup.Base
    override fun dropTarget(geometry: BarGeometry, x: Float, y: Float): BarDrop {
        dropsAsked += Triple(geometry, x, y)
        return drop
    }
    override fun keepArmed(armed: Set<String>, shown: List<String>): Set<String>? {
        keepAsked += armed to shown
        return keeps
    }

    private fun rowEdit(vararg args: Any?): List<String>? {
        edits += args.toList()
        return row
    }
    override fun rowMove(keys: List<String>, from: Int, to: Int) = rowEdit("rowMove", keys, from, to)
    override fun rowInsert(keys: List<String>, key: String, at: Int) = rowEdit("rowInsert", keys, key, at)
    override fun rowToggle(keys: List<String>, key: String) = rowEdit("rowToggle", keys, key)
    override fun rowRemove(keys: List<String>, key: String) = rowEdit("rowRemove", keys, key)
    override fun rowStep(keys: List<String>, index: Int, later: Boolean) = rowEdit("rowStep", keys, index, later)

    override fun grid(saved: String?, keys: List<String>): KeyGrid {
        gridAsked += saved to keys
        return shown
    }
    private fun gridEdit(vararg args: Any?): String? {
        edits += args.toList()
        return saves
    }
    override fun gridMove(saved: String?, keys: List<String>, from: GridCell, to: GridCell) = gridEdit("gridMove", saved, keys, from, to)
    override fun gridPlace(saved: String?, keys: List<String>, key: String, to: GridCell) = gridEdit("gridPlace", saved, keys, key, to)
    override fun gridToggle(saved: String?, keys: List<String>, key: String) = gridEdit("gridToggle", saved, keys, key)
    override fun gridRemove(saved: String?, keys: List<String>, key: String) = gridEdit("gridRemove", saved, keys, key)
    override fun gridStep(saved: String?, keys: List<String>, from: GridCell, move: GridMove) = gridEdit("gridStep", saved, keys, from, move)
}

/**
 * For a workspace test about something else, which still draws the key bar: the core's answers for a bar nobody edited,
 * as `zig build test` holds them (`usesGrid`, `derive`). The grid where an upright window's one row does not fit, and
 * the grid is the one row split in half, row 1 the larger half; an armed key the shown layout lacks lets go
 * (`keepArmed`); the keys in the board's groups ([BoardKeyGroups]). A test of the key bar itself asks
 * [FakeKeyLayoutRules].
 */
class UneditedKeyLayoutRules : FakeKeyLayoutRules(groups = BoardKeyGroups) {
    override fun usesGrid(upright: Boolean, oneRowFits: Boolean): Boolean {
        super.usesGrid(upright, oneRowFits)
        return upright && !oneRowFits
    }

    override fun grid(saved: String?, keys: List<String>): KeyGrid {
        super.grid(saved, keys)
        return halves(keys)
    }

    override fun keepArmed(armed: Set<String>, shown: List<String>): Set<String>? {
        super.keepArmed(armed, shown)
        return armed.filter { it in shown }.toSet().takeIf { it.size < armed.size }
    }

    companion object {
        /** [keys] split in half, row 1 the larger half, an empty cell closing a short row 2. */
        fun halves(keys: List<String>): KeyGrid {
            val columns = (keys.size + 1) / 2
            return KeyGrid(columns, keys + List(2 * columns - keys.size) { null })
        }
    }
}
