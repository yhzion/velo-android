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
) : RemoteIconRules {
    /** The values [parse] was asked about, with whether for This Device, in order. */
    val asked = mutableListOf<Pair<String, Boolean>>()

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

        /** For a test that only draws rows: the answers above, the questions not looked at. After [DesignIcons], which it holds. */
        val Plain = FakeRemoteIconRules()
    }
}
