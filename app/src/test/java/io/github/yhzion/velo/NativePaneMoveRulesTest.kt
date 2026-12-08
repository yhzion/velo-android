package io.github.yhzion.velo

import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.NativePaneMoveRules
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * A JVM has no libvelocore, so the rules' own bridge fails here where it happens: the guards of
 * [NativePaneMoveRules] must not turn that failure into rectangles of none (#780's review, round 1).
 */
class NativePaneMoveRulesTest {
    @Test
    fun aNativeFailureShowsWhereItHappensInsteadOfBecomingEmptyRectangles() {
        assertThrows(LinkageError::class.java) { NativePaneMoveRules.paneRects(WindowInfo("w"), 100f, 100f, 0f, false) }
        assertThrows(LinkageError::class.java) { NativePaneMoveRules.placeAt(emptyList(), 0f, 0f, "w", "x") }
    }
}
