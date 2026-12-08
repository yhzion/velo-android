package io.github.yhzion.velo.ui

import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two tiled panes side by side, one floating over them and one minimized, the left one zoomed (#667). */
private val tab = WindowInfo(
    "w",
    layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")),
    zoomed = "a",
    floating = listOf(FloatingLayer("f", x = 0.1f, y = 0.1f, w = 0.3f, h = 0.3f)),
    minimized = true,
    minimizedBlocks = listOf("m"),
    minimizedLayers = listOf(listOf("m")),
)

/** What a choice of the minimap did: the local views it set and the zooms it sent, in order. */
private class Choices {
    val local = mutableListOf<String?>()
    val zooms = mutableListOf<String>()
    fun choose(map: ZoomMap, block: String) = chooseZoomed(map, block, { local += it }) { zooms += it }
}

class ZoomMinimapMinimizedTest {
    /** The tiled rectangles the rules answer for the tab's row, in a unit square (`rex/PaneMove.zig` holds the tree's cases). */
    private val rules = FakePaneMoveRules()

    init {
        rules.rectsAnswer = listOf(PaneRect("a", 0f, 0f, 0.5f, 1f), PaneRect("b", 0.5f, 0f, 1f, 1f))
    }

    @Test
    fun `folded, the minimized panes come last, after the tiled and the floating ones`() {
        val map = zoomMap(tab, rtl = false, minimized = listOf("m"), rules = rules) { null }!!
        assertEquals(listOf("a", "b", "f", "m"), map.cells.map { it.block })
        assertEquals(listOf(false, false, false, true), map.cells.map { it.minimized })
        assertEquals(listOf(false, false, true, false), map.cells.map { it.floating })
        assertEquals(4, map.count)
        // A capsule along the minimap's foot, across its width.
        val m = map.cells.last().rect
        assertEquals(0f, m.left, 0.001f)
        assertEquals(1f, m.right, 0.001f)
        assertEquals(1f, m.bottom, 0.001f)
        assertTrue("at the foot, below the floating box", m.top > 0.4f && m.top < 1f)
    }

    @Test
    fun `unfolded, the minimized pane is not listed`() {
        val map = zoomMap(tab, rtl = false, rules = rules) { null }!!
        assertEquals(listOf("a", "b", "f"), map.cells.map { it.block })
    }

    @Test
    fun `a swipe goes tiled, floating, then minimized, and from the minimized one round to the first tiled`() {
        val fromFloating = zoomMap(tab.copy(zoomed = "f"), rtl = false, minimized = listOf("m"), rules = rules) { null }!!
        assertEquals("m", fromFloating.swiped(-40f, rtl = false))
        assertEquals("b", fromFloating.swiped(40f, rtl = false))
        // Open as the local view, the minimized pane is the one the minimap shows, and the next is the first tiled.
        val fromMinimized = zoomMap(tab, rtl = false, minimized = listOf("m"), local = "m", rules = rules) { null }!!
        assertEquals("m", fromMinimized.zoomed)
        assertEquals("a", fromMinimized.fullScreen)
        assertEquals(4, fromMinimized.number)
        assertEquals("a", fromMinimized.swiped(-40f, rtl = false))
        assertEquals("f", fromMinimized.swiped(40f, rtl = false))
        // Mirrored in RTL, the swipe that brings the next pane is the other way.
        assertEquals("a", fromMinimized.swiped(40f, rtl = true))
    }

    @Test
    fun `a local view of a pane that is not a listed minimized one leaves the full screen pane shown`() {
        assertEquals("a", zoomMap(tab, rtl = false, minimized = listOf("m"), local = "b", rules = rules) { null }!!.zoomed)
        assertEquals("unfolded", "a", zoomMap(tab, rtl = false, local = "m", rules = rules) { null }!!.zoomed)
    }

    @Test
    fun `the panes on screen show no report, the others do`() {
        val map = zoomMap(tab, rtl = false, minimized = listOf("m"), local = "m", rules = rules) { TabIndicator.Done }!!
        assertEquals(listOf(null, TabIndicator.Done, TabIndicator.Done, null), map.cells.map { it.alert })
    }

    @Test
    fun `several minimized panes share the foot in their order, mirrored in RTL`() {
        val two = tab.copy(minimizedBlocks = listOf("m", "n"), minimizedLayers = listOf(listOf("m"), listOf("n")))
        val ltr = zoomCells(two, rtl = false, minimized = listOf("m", "n"), rules = rules).takeLast(2)
        assertEquals(listOf("m", "n"), ltr.map { it.block })
        assertEquals(0f, ltr[0].left, 0.001f)
        assertEquals(0.5f, ltr[1].left, 0.001f)
        val rtl = zoomCells(two, rtl = true, minimized = listOf("m", "n"), rules = rules).takeLast(2)
        assertEquals(0.5f, rtl[0].left, 0.001f)
        assertEquals(0f, rtl[1].left, 0.001f)
    }

    @Test
    fun `the picker's map is not grown for the minimized panes, which are not on it`() {
        val folded = zoomMap(tab, rtl = false, minimized = listOf("m"), rules = rules) { null }!!
        val unfolded = zoomMap(tab, rtl = false, rules = rules) { null }!!
        assertEquals(zoomPickerSize(unfolded, 194f, 128f, 52f), zoomPickerSize(folded, 194f, 128f, 52f))
        assertTrue("m" !in zoomCoveredCells(folded, 194f, 128f, 52f))
    }

    @Test
    fun `choosing the minimized pane opens it as the local view and sends nothing`() {
        val map = zoomMap(tab, rtl = false, minimized = listOf("m"), rules = rules) { null }!!
        val choices = Choices()
        choices.choose(map, "m")
        assertEquals(listOf<String?>("m"), choices.local)
        assertEquals(emptyList<String>(), choices.zooms)
    }

    @Test
    fun `choosing a tiled or floating pane zooms it as before`() {
        val map = zoomMap(tab, rtl = false, minimized = listOf("m"), rules = rules) { null }!!
        val choices = Choices()
        choices.choose(map, "b")
        choices.choose(map, "f")
        assertEquals(listOf("b", "f"), choices.zooms)
        assertEquals(emptyList<String?>(), choices.local)
    }

    @Test
    fun `from the local view, a tiled pane closes it and zooms, the full screen one only closes it`() {
        val map = zoomMap(tab, rtl = false, minimized = listOf("m"), local = "m", rules = rules) { null }!!
        val toTiled = Choices()
        toTiled.choose(map, "b")
        assertEquals(listOf<String?>(null), toTiled.local)
        assertEquals(listOf("b"), toTiled.zooms)
        val toFullScreen = Choices()
        toFullScreen.choose(map, "a")
        assertEquals(listOf<String?>(null), toFullScreen.local)
        assertEquals(emptyList<String>(), toFullScreen.zooms)
    }
}
