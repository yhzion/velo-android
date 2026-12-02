package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorFitColumnTest {
    @Test fun countsOnlyWholeRowsAndGapsAtThePixelBoundary() {
        assertEquals(0, fittingMonitorRows(39, 40, 8, 5))
        assertEquals(1, fittingMonitorRows(40, 40, 8, 5))
        assertEquals(4, fittingMonitorRows(231, 40, 8, 5))
        assertEquals(5, fittingMonitorRows(232, 40, 8, 5))
        assertEquals(5, fittingMonitorRows(1000, 40, 8, 5))
    }

    @Test fun scalesWithMeasuredTypeAndReservesRoomForTheOverflowAction() {
        assertEquals(6, fittingMonitorRows(280, 40, 8, 100))
        assertEquals(4, fittingMonitorRows(280 - 48 - 8, 48, 8, 100))
        assertEquals(0, fittingMonitorRows(-12, 48, 8, 100))
        assertEquals(0, fittingMonitorRows(280, 0, 8, 0))
    }
}
