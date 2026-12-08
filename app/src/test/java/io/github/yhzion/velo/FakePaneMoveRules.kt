package io.github.yhzion.velo

import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.MovePlace
import io.github.yhzion.velo.ui.PaneEdge
import io.github.yhzion.velo.ui.PaneMoveRules
import io.github.yhzion.velo.ui.PaneRect

/** What a call of [PaneMoveRules.paneRects] was given. */
data class RectsAsk(val window: WindowInfo, val width: Float, val height: Float, val gap: Float, val rtl: Boolean)

/** What a call of [PaneMoveRules.placeAt] was given. */
data class PlaceAsk(val rects: List<PaneRect>, val x: Float, val y: Float, val tab: String, val dragged: String)

/**
 * The pane move's geometry as a JVM test's stand-in, for a test that cannot load the core: each answer is a fixed
 * value the test sets, never a second copy of the rule (the rule's own cases are the core's tests,
 * `native/src/rex/PaneMove.zig`). What every call was given is recorded, so a test reads the plumbing's side.
 * A test whose asks differ — two windows, the row drawn in both directions — sets [rectsBy] or [placeBy], its own
 * table of what to answer an ask with; [rectsAnswer] and [placeAnswer] answer every ask the same.
 */
internal class FakePaneMoveRules : PaneMoveRules {
    /** The rectangles every [paneRects] answers, and what it was asked. */
    var rectsAnswer: List<PaneRect> = emptyList()

    /** The ask's answer, for a test that answers two asks differently; read before [rectsAnswer]. */
    var rectsBy: ((RectsAsk) -> List<PaneRect>)? = null
    val askedRects = mutableListOf<RectsAsk>()

    /** The place every [placeAt] answers, and what it was asked. */
    var placeAnswer: MovePlace? = null

    /** The ask's answer, for a test that answers two asks differently; read before [placeAnswer]. */
    var placeBy: ((PlaceAsk) -> MovePlace?)? = null
    val askedPlace = mutableListOf<PlaceAsk>()

    /** The direction word every [wireDir] answers, and what it was asked. */
    var wireDirAnswer: String = "left"
    val askedWireDir = mutableListOf<Pair<PaneEdge, Boolean>>()

    override fun paneRects(window: WindowInfo, width: Float, height: Float, gap: Float, rtl: Boolean): List<PaneRect> {
        val ask = RectsAsk(window, width, height, gap, rtl)
        askedRects += ask
        return rectsBy?.invoke(ask) ?: rectsAnswer
    }

    override fun placeAt(rects: List<PaneRect>, x: Float, y: Float, tab: String, dragged: String): MovePlace? {
        val ask = PlaceAsk(rects, x, y, tab, dragged)
        askedPlace += ask
        return placeBy?.invoke(ask) ?: placeAnswer
    }

    override fun wireDir(edge: PaneEdge, rtl: Boolean): String {
        askedWireDir += edge to rtl
        return wireDirAnswer
    }
}

/**
 * A stand-in whose rectangles give each of the asked layout's panes an even share of the card, mirrored in [rtl],
 * as the `line(n)` fixtures' trees are laid out. For a test that counts the cells, taps them or reads their words:
 * where the rule draws a given tree is the core's tests (`native/src/rex/PaneMove.zig`), not this table's.
 */
internal fun fakeEvenPaneRects(): FakePaneMoveRules = FakePaneMoveRules().apply {
    rectsBy = { ask ->
        val blocks = ask.window.layout?.blocks().orEmpty()
        // Along the root split's axis: even columns of a row, even rows of a column.
        val vertical = ask.window.layout?.dir == "column"
        blocks.mapIndexed { i, block ->
            val from = i.toFloat() / blocks.size
            val to = (i + 1).toFloat() / blocks.size
            if (vertical) PaneRect(block, 0f, from, 1f, to)
            else if (ask.rtl) PaneRect(block, 1f - to, 0f, 1f - from, 1f)
            else PaneRect(block, from, 0f, to, 1f)
        }
    }
}
