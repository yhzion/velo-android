package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PointerScrollTest {
    @Test
    fun aNotchAwayFromTheUserPansDownByThePlatformsFactor() {
        assertEquals(168f, pointerScrollPx(1f, 168f), 0f)
    }

    @Test
    fun aNotchTowardsTheUserPansUp() {
        assertEquals(-168f, pointerScrollPx(-1f, 168f), 0f)
    }

    @Test
    fun partsOfANotchStayParts() {
        assertEquals(8.4f, pointerScrollPx(0.05f, 168f), 0.0001f)
        assertEquals(-4.2f, pointerScrollPx(-0.025f, 168f), 0.0001f)
    }

    @Test
    fun noTurnAndNoNumberMoveNothing() {
        assertEquals(0f, pointerScrollPx(0f, 168f), 0f)
        assertEquals(0f, pointerScrollPx(Float.NaN, 168f), 0f)
        assertEquals(0f, pointerScrollPx(Float.POSITIVE_INFINITY, 168f), 0f)
    }
}
