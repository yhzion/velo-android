package io.github.yhzion.velo.ui

import androidx.compose.ui.unit.IntRect

/**
 * Counts the key bar's placements for a test (#837): [KeyPlaces.laid] and [KeyBarCells.placed] run
 * only in the bar's SubcomposeLayout placement, so a test that holds these counts still watches the
 * bar's measure and layout, not its caps — a latch flip must recompose one cap and place nothing again.
 */
internal class CountingPlaces : KeyPlaces() {
    /** How often the bar has placed its keys since it was made. */
    var laidCount = 0
        private set

    override fun laid(centres: Map<String, Float>, width: Int, rtl: Boolean, scrolled: () -> Int) {
        laidCount++
        super.laid(centres, width, rtl, scrolled)
    }
}

/** The counting twin of [KeyBarCells], for the same watch ([CountingPlaces]). */
internal class CountingCells : KeyBarCells() {
    /** How often the bar has reported its cells since it was made. */
    var placedCount = 0
        private set

    override fun placed(rects: Map<String, IntRect>, width: Int, height: Int, rtl: Boolean, scrolled: () -> Int) {
        placedCount++
        super.placed(rects, width, height, rtl, scrolled)
    }
}
