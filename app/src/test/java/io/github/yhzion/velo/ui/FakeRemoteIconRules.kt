package io.github.yhzion.velo.ui

/**
 * Remote icon rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/sidebar/RemoteIcon.zig` and its tests hold them). It keeps each value [parse] was asked about.
 */
class FakeRemoteIconRules(
    /** What [icons] gives: the picker's twelve as the design names them, unless a test gives others. */
    override val icons: List<RemoteIconChoice> = DesignIcons,
    /** What [parse] gives for a saved value listed here, as an id of [icons]. */
    var parsed: Map<String, String> = emptyMap(),
    /** What [parse] gives for a remote's value not in [parsed]. */
    var remoteAnswer: String = "laptop",
    /** What [parse] gives for This Device's value not in [parsed]. */
    var deviceAnswer: String = "phone",
    /** What [grid] gives for a number of columns: the design's 3 by 4, unless a test gives others. */
    var grids: Map<Int, IconGrid> = mapOf(4 to DesignGrid),
) : RemoteIconRules {
    /** The values [parse] was asked about, with whether for This Device, in order. */
    val asked = mutableListOf<Pair<String, Boolean>>()
    /** The columns [grid] was asked about, in order. */
    val gridAsked = mutableListOf<Int>()

    override fun grid(columns: Int): IconGrid {
        gridAsked += columns
        return grids[columns] ?: error("no grid of $columns columns given to the fake")
    }

    override fun parse(value: String, forDevice: Boolean): RemoteIconChoice {
        asked += value to forDevice
        val id = parsed[value] ?: if (forDevice) deviceAnswer else remoteAnswer
        return icons.first { it.id == id }
    }

    companion object {
        /** The set on the Icons board, in its order. */
        val DesignIcons = listOf(
            "laptop" to "Laptop", "desktop" to "Desktop", "mini" to "Mini PC", "tower" to "Tower", "phone" to "Phone", "tablet" to "Tablet",
            "server" to "Server", "storage" to "Storage", "board" to "Board", "container" to "Container", "cloud" to "Cloud", "globe" to "Globe",
        ).map { (id, label) -> RemoteIconChoice(id, label) }

        /** The SbIconPicker board's grid: 3 rows of 4, in the picker's order. */
        val DesignGrid = IconGrid(3, listOf(
            0 to 0, 0 to 1, 0 to 2, 0 to 3,
            1 to 0, 1 to 1, 1 to 2, 1 to 3,
            2 to 0, 2 to 1, 2 to 2, 2 to 3,
        ).map { (row, column) -> IconPlace(row, column) }, columns = 4)

        /** For a test that only draws rows: the answers above, the questions not looked at. After [DesignIcons], which it holds. */
        val Plain = FakeRemoteIconRules()
    }
}
