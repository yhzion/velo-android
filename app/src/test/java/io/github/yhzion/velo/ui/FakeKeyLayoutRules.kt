package io.github.yhzion.velo.ui

/**
 * Key layout rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/input/KeyLayout.zig` and its tests hold them). It keeps the questions it was asked.
 */
class FakeKeyLayoutRules(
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
) : KeyLayoutRules {
    /** The (saved, keys) of each [grid], in order. */
    val gridAsked = mutableListOf<Pair<String?, List<String>>>()
    /** Each edit asked, by its name and arguments, in order. */
    val edits = mutableListOf<List<Any?>>()

    override fun usesGrid(upright: Boolean, oneRowFits: Boolean) = grid
    override fun group(key: String) = groups[key] ?: KeyCapGroup.Base
    override fun dropTarget(geometry: BarGeometry, x: Float, y: Float) = drop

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
