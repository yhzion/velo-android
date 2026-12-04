package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PointerScrollTest {
    @Test
    fun aNotchAwayFromTheUserPansDownByThePlatformsFactor() {
        assertEquals(168f, pointerScrollPx(1f, 168f, 2000f), 0f)
    }

    @Test
    fun aNotchTowardsTheUserPansUp() {
        assertEquals(-168f, pointerScrollPx(-1f, 168f, 2000f), 0f)
    }

    @Test
    fun partsOfANotchStayParts() {
        assertEquals(8.4f, pointerScrollPx(0.05f, 168f, 2000f), 0.0001f)
        assertEquals(-4.2f, pointerScrollPx(-0.025f, 168f, 2000f), 0.0001f)
    }

    @Test
    fun noTurnAndNoNumberMoveNothing() {
        assertEquals(0f, pointerScrollPx(0f, 168f, 2000f), 0f)
        assertEquals(0f, pointerScrollPx(Float.NaN, 168f, 2000f), 0f)
        assertEquals(0f, pointerScrollPx(Float.POSITIVE_INFINITY, 168f, 2000f), 0f)
        assertEquals(0f, pointerScrollPx(Float.NEGATIVE_INFINITY, 168f, 2000f), 0f)
    }

    @Test
    fun aFastTurnAtTheFullAccelerationPansWholeOnAShortPane() {
        // Eight notches in one report, quadrupled by the platform, on a pane a few notches tall.
        assertEquals(32 * 176f, pointerScrollPx(32f, 176f, 600f), 0f)
        assertEquals(-32 * 176f, pointerScrollPx(-32f, 176f, 600f), 0f)
    }

    @Test
    fun aHugeValueStopsAtThePaneOrThirtyTwoNotchesWhicheverIsMore() {
        // The Velvet's factor: 2,727 notches would leave the core a remainder; one scroll is cut long before.
        assertEquals(32 * 176f, pointerScrollPx(3000f, 176f, 600f), 0f)
        assertEquals(-32 * 176f, pointerScrollPx(-3000f, 176f, 600f), 0f)
        // A pane taller than that pans its own height at most.
        assertEquals(8000f, pointerScrollPx(3000f, 176f, 8000f), 0f)
        assertEquals(-8000f, pointerScrollPx(-Float.MAX_VALUE, 176f, 8000f), 0f)
    }
}
