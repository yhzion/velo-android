package io.github.yhzion.velo.ui

import android.app.Application
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The surface bar's slot while something covers it (#809): the shadow layer — the nodes a screen
 * reader and the hardware keyboard use — is not composed then, so every key has one node and not
 * two; and a touch gesture is sent to one side for its whole life, the one its DOWN chose, so a
 * held key's repeat cannot keep firing into the pane under a cover and every UP ends where its
 * DOWN began.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarSurfaceSlotTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val cells = KeyBarCells()
    private val focus = ShadowFocus()

    @Test fun aCoveredSlotComposesNoShadowNodes() {
        // While the overview or a dialog covers the bar, the in-window bar carries the nodes: the
        // shadow's must be gone, or a screen reader reads every key twice (#809, P2-4).
        var covered by mutableStateOf(false)
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                KeyBarShadowOverlay(Modifier, barSize = IntSize(810, 72), covered = covered, cells = cells,
                    armed = emptySet(), locked = emptySet(), enabled = true, spoken = ::spokenKeyName,
                    focus = focus, onSend = {})
            }
        }
        cells.placed(Settings.DEFAULT_KEY_BAR.split(',').associateWith { IntRect(0, 0, 90, 72) }, 810, 72, false) { 0 }
        compose.waitForIdle()
        assertEquals("the uncovered slot's shadow has a node per key", 9, shadowNodes())
        covered = true
        compose.waitForIdle()
        assertEquals("a covered slot composes no shadow node: the in-window bar's are the bar's", 0, shadowNodes())
        covered = false
        compose.waitForIdle()
        assertEquals(9, shadowNodes())
    }

    @Test fun aGestureKeepsTheSideItsDownChose() {
        // Uncovered at DOWN: every event of that gesture goes to the hosted bar. A cover in the
        // middle answers Cancel once; the gesture stays in flight until that cancel is sent, and
        // the UP after it is dropped, so the repeat stops and nothing reaches the hosted bar after
        // the cancel (#809, P1-1 and P2-A).
        val routing = SurfaceTouchRouting()
        assertEquals(SurfaceTouch.Forward, routing.event(MotionEvent.ACTION_DOWN, covered = false))
        assertEquals(SurfaceTouch.Forward, routing.event(MotionEvent.ACTION_MOVE, covered = false))
        assertEquals(SurfaceTouch.Cancel, routing.event(MotionEvent.ACTION_MOVE, covered = true))
        assertTrue("the gesture is still in flight until the cancel is sent", routing.forwarding)
        assertTrue("the view sends the cancel", routing.cancel())
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_UP, covered = true))
    }

    @Test fun aGestureUnderACoverNeverReachesTheHostedBar() {
        val routing = SurfaceTouchRouting()
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_DOWN, covered = true))
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_MOVE, covered = true))
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_UP, covered = true))
    }

    @Test fun aGestureThatEndsUncoveredEndsOnTheHostedBar() {
        val routing = SurfaceTouchRouting()
        assertEquals(SurfaceTouch.Forward, routing.event(MotionEvent.ACTION_DOWN, covered = false))
        assertEquals(SurfaceTouch.Forward, routing.event(MotionEvent.ACTION_UP, covered = false))
        // The next gesture starts afresh: its DOWN decides again, and nothing is in flight.
        assertTrue(!routing.forwarding)
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_DOWN, covered = true))
    }

    @Test fun aCancelEndsTheForwardedGestureOnce() {
        val routing = SurfaceTouchRouting()
        routing.event(MotionEvent.ACTION_DOWN, covered = false)
        assertTrue(routing.cancel())
        assertTrue(!routing.cancel())
        assertEquals(SurfaceTouch.Drop, routing.event(MotionEvent.ACTION_UP, covered = false))
    }

    private fun shadowNodes(): Int = compose.onAllNodes(SemanticsMatcher("a shadow node") { node ->
        node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("surface-") == true
    }, useUnmergedTree = true).fetchSemanticsNodes().size
}
