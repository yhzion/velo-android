package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** A pointer's presses count into clicks (#651): two a word, three a line, and only quick presses at one place. */
class ClickCountTest {
    private val count = ClickCount(timeoutMs = 300) { 10f }

    @Test fun quickPressesAtOnePlaceCountUpToALineAndStayThere() {
        assertEquals(listOf(1, 2, 3, 3), listOf(0L, 100L, 200L, 300L).map { count.press(it, 50f, 50f) })
    }

    @Test fun aPressTooLateOrTooFarStartsANewRun() {
        assertEquals(1, count.press(1000, 50f, 50f))
        assertEquals(1, count.press(1301, 50f, 50f))
        assertEquals(2, count.press(1400, 58f, 56f))
        assertEquals(1, count.press(1500, 70f, 56f))
    }

    @Test fun aDragBetweenPressesStartsANewRun() {
        assertEquals(1, count.press(0, 50f, 50f))
        count.reset()
        assertEquals(1, count.press(100, 50f, 50f))
    }
}
