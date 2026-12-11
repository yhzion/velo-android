package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The hold's remaining seconds a close's notice counts beside its words (#879). */
class UndoCloseCountdownTest {
    @Test fun aNoticeWithoutATimeCountsNothing() {
        assertNull(remainingHoldSeconds(0L, 5_000L, 60))
    }

    @Test fun aHoldOfZeroOrLessCountsNothing() {
        assertNull(remainingHoldSeconds(1_000L, 2_000L, 0))
    }

    @Test fun theCountStartsAtTheWholeHold() {
        assertEquals(60, remainingHoldSeconds(1_000L, 1_000L, 60))
    }

    @Test fun theCountFallsWithTheElapsedSeconds() {
        assertEquals(42, remainingHoldSeconds(1_000L, 19_000L, 60))
    }

    @Test fun theCountStopsAtZeroAndNeverFallsBelow() {
        assertEquals(0, remainingHoldSeconds(1_000L, 61_000L, 60))
        assertEquals(0, remainingHoldSeconds(1_000L, 600_000L, 60))
    }

    @Test fun aClockBehindTheSentTimeClampsAtTheWholeHold() {
        assertEquals(60, remainingHoldSeconds(10_000L, 5_000L, 60))
    }

    @Test fun theOfferKeepsTheTimeTheCloseWasSent() {
        val offers = CloseOffers<Any>()
        assertEquals(5_000L, checkNotNull(offers.closed(Any(), 11, "A", 5_000L)).sentAtMillis)
        assertEquals(0L, checkNotNull(offers.closed(Any(), 12, "B")).sentAtMillis)
    }
}
