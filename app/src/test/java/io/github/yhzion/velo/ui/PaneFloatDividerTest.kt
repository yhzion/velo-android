package io.github.yhzion.velo.ui

import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.FloatingLayout
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A floating layer with a split has the divider of a tiled split between its panes (#572): the same handle, drag and
 * screen reader node, which send `resizePane`, while the layer still moves as one by any of its panes' handles (#567).
 * The pane area is 400 by 600 px (a dp is a px here). The layer's box is [0.1, 0.2, 0.8, 0.4]: 320 by 240 px at
 * (40, 120), its panes 4 px apart.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-mdpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneFloatDividerTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val fake = FakeFloatMoveRules()
    private val taps = mutableListOf<String>()
    private val fingers = mutableListOf<String>()
    private val focused = mutableListOf<String>()
    private var root: android.view.View? = null
    private var window by mutableStateOf(WindowInfo("w"))
    private var preview by mutableStateOf(false)
    private var controls by mutableStateOf(true)

    private val tiled = LayoutNode(block = "a")
    private val box = listOf(0.1f, 0.2f, 0.8f, 0.4f)
    /** One tiled pane (Pane 1) under a floating layer of two panes (Panes 2 and 3), side by side or one above the other ([column]). */
    private fun layered(column: Boolean = false, ratio: Float = 0.5f): WindowInfo {
        val panes = if (column) listOf(FloatingLayer("x", 0.1f, 0.2f, 0.8f, 0.2f, layer = "layer:s", box = box), FloatingLayer("y", 0.1f, 0.4f, 0.8f, 0.2f, layer = "layer:s", box = box))
            else listOf(FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box), FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box))
        val tree = LayoutNode(dir = if (column) "column" else "row", ratio = ratio, first = LayoutNode(block = "x"), second = LayoutNode(block = "y"))
        return WindowInfo("w", layout = tiled, floating = panes, floatingLayouts = listOf(FloatingLayout("layer:s", tree)))
    }

    @Before fun forget() {
        ShadowVeloCore.commands.clear()
    }

    private fun show(shown: WindowInfo, width: Dp = 400.dp, height: Dp = 600.dp) {
        window = shown
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context) }
            root = LocalView.current
            CompositionLocalProvider(LocalFloatMoveRules provides fake, LocalFloatResizeRules provides FakeFloatResizeRules()) {
                VeloTheme {
                    Box(Modifier.size(width, height)) {
                        WindowPanes(conn, window, "x", 4.dp, 4.dp, input, preview = preview, controls = controls, haptics = false,
                            handles = PaneHandles(onTap = { taps += it }, onLongPress = { _, _ -> }, onMoveToTab = {}),
                            returning = emptySet(), focusMark = { 1f }, onFinger = { fingers += it }, onFocus = { focused += it })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private val across = "Resize panes left and right"
    private val down = "Resize panes above and below"
    private fun dividers() = compose.onAllNodesWithContentDescription(across).fetchSemanticsNodes().size +
        compose.onAllNodesWithContentDescription(down).fetchSemanticsNodes().size
    private fun paneAt(pane: Int): Pair<Dp, Dp> = compose.onNodeWithTag("pane-$pane").getUnclippedBoundsInRoot().let { it.left to it.top }
    private fun handle(pane: Int) = compose.onNodeWithContentDescription("Move Pane $pane")
    private fun resizes() = ShadowVeloCore.commands.filter { "\"op\":\"resizePane\"" in it }
    private fun moves() = ShadowVeloCore.commands.filter { "\"op\":\"moveLayer\"" in it }
    /** The ratio a `resizePane` sent. */
    private fun ratioOf(command: String) = Regex("\"ratio\":([0-9.]+)").find(command)!!.groupValues[1].toFloat()

    /** A pane's view takes no touch before its surface is there, and Robolectric lays the views out without delivering it. */
    private fun surfacesArrive() = compose.runOnIdle {
        (root as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().forEach { it.surfaceChanged(it.holder, android.graphics.PixelFormat.OPAQUE, it.width, it.height) }
    }

    /**
     * While the connection is down no divider covers the gap between the layer's panes (#594): a touch there is the
     * layer's all the same, and does not go through to the tiled pane under it. The panes beside the gap, and the tiled
     * pane where no layer lies over it, take their touches as before.
     */
    @Test fun aTouchInTheGapOfTheLayerDoesNotReachTheTiledPaneUnderItWhileTheConnectionIsDown() {
        controls = false
        show(layered())
        surfacesArrive()
        assertEquals(0, dividers())
        // The gap is 198..202 across, in the box's 120..360 down.
        compose.onNodeWithTag("pane-1").performTouchInput { click(Offset(200f, 240f)) }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), fingers)
        // On each side of it a pane of the layer, and outside the box the tiled pane.
        compose.onNodeWithTag("pane-1").performTouchInput { click(Offset(120f, 240f)) }
        compose.onNodeWithTag("pane-1").performTouchInput { click(Offset(280f, 240f)) }
        compose.onNodeWithTag("pane-1").performTouchInput { click(Offset(200f, 60f)) }
        compose.waitForIdle()
        assertEquals(listOf("x", "y", "a"), fingers)
    }

    /** With the connection up the layer's box takes nothing from its panes' handles or its divider (#594). */
    @Test fun theLayersBoxLeavesItsHandlesAndItsDividerTheirTouches() {
        show(layered())
        surfacesArrive()
        handle(3).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("y"), taps)
        compose.onNodeWithTag("pane-1").performTouchInput {
            down(Offset(200f, 240f))
            moveBy(Offset(20f, 0f))
            moveBy(Offset(20f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, resizes().size)
        assertEquals(emptyList<String>(), fingers)
    }

    @Test fun theLayersPanesAreLaidOutInItsBoxAsATiledSplitIs() {
        show(layered())
        // (320 - 4) / 2 = 158 px each side, the second after the 4 px gap.
        assertEquals(40.dp to 120.dp, paneAt(2))
        assertEquals(202.dp to 120.dp, paneAt(3))
        assertEquals(158.dp, compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot().let { it.right - it.left })
        assertEquals(1, dividers())
        // They are floating panes: their views lie over the docked one's.
        val views = (root as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().associate { it.block to it.floating }
        assertEquals(mapOf("a" to false, "x" to true, "y" to true), views)
    }

    @Test fun aDragOfTheDividerFollowsTheFingerAndSendsResizePaneOnRelease() {
        show(layered())
        compose.onNodeWithContentDescription(across).performTouchInput {
            down(center)
            moveBy(Offset(20f, 0f))
            moveBy(Offset(20f, 0f))
        }
        compose.waitForIdle()
        // The ratio follows the finger: 0.5 + 40 / 316. Nothing is sent while it is down.
        val ratio = 0.5f + 40f / 316f
        assertEquals(40f + 316f * ratio + 4f, compose.onNodeWithTag("pane-3").getUnclippedBoundsInRoot().left.value, 0.5f)
        assertEquals(emptyList<String>(), resizes())
        compose.onNodeWithContentDescription(across).performTouchInput { up() }
        compose.waitForIdle()
        val sent = resizes().single()
        assertTrue(sent, sent.startsWith("""{"op":"resizePane","before":"x","after":"y","direction":"horizontal","ratio":"""))
        assertEquals(ratio, ratioOf(sent), 1e-4f)
        // The layer did not move.
        assertEquals(emptyList<String>(), moves())
        // The ratio waits for the state as a tiled split's does, and goes back when it does not come.
        assertEquals(40f + 316f * ratio + 4f, compose.onNodeWithTag("pane-3").getUnclippedBoundsInRoot().left.value, 0.5f)
        compose.mainClock.advanceTimeBy(1600)
        compose.waitForIdle()
        assertEquals(202.dp to 120.dp, paneAt(3))
    }

    @Test fun theStatesRatioIsDrawnWhenItComes() {
        show(layered())
        compose.runOnIdle { window = layered(ratio = 0.25f) }
        compose.waitForIdle()
        // (320 - 4) / 4 = 79 px for the first side.
        assertEquals(40f + 79f + 4f, compose.onNodeWithTag("pane-3").getUnclippedBoundsInRoot().left.value, 0.5f)
    }

    @Test fun aScreenReaderSetsTheRatioAsOnATiledDivider() {
        show(layered(column = true))
        val node = compose.onNodeWithContentDescription(down).fetchSemanticsNode()
        assertEquals(ProgressBarRangeInfo(0.5f, 0.05f..0.95f), node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        assertTrue(compose.runOnIdle { node.config[SemanticsActions.SetProgress].action!!(0.3f) })
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizePane","before":"x","after":"y","direction":"vertical","ratio":0.3}"""), resizes())
    }

    @Test fun theLowerPanesHandleAndTheDividerAboveItShareNoTouch() {
        // One above the other: (240 - 4) / 2 = 118 px each, so the lower pane starts at 242, its handle 16 px below that.
        show(layered(column = true))
        assertEquals(40.dp to 242.dp, paneAt(3))
        val handleTop = handle(3).getUnclippedBoundsInRoot().top
        val dividerBottom = compose.onNodeWithContentDescription(down).getUnclippedBoundsInRoot().bottom
        assertTrue("$dividerBottom <= $handleTop", dividerBottom <= handleTop)
        // A tap on the handle is the handle's.
        handle(3).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("y"), taps)
        assertEquals(emptyList<String>(), resizes())
        // A drag of it moves the whole layer, and no divider.
        fake.dragTo = { if (it.extent == 400f) 0.15f else 0.3f }
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), resizes())
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:s","x":0.15,"y":0.3}"""), moves())
    }

    @Test fun theLayerStillMovesAsOneByAnyOfItsPanesHandles() {
        show(layered())
        fake.dragTo = { if (it.extent == 400f) 0.2f else 0.5f }
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        // The rules judge the layer's box, and both panes go with it: to 80 across and 300 down.
        assertEquals(FakeFloatMoveRules.Drag(0.1f, 0.8f, 40f, 400f, 12f, false), fake.drags[fake.drags.size - 2])
        assertEquals(80.dp to 300.dp, paneAt(2))
        assertEquals(242.dp to 300.dp, paneAt(3))
        handle(3).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:s","x":0.2,"y":0.5}"""), moves())
        assertEquals(emptyList<String>(), resizes())
    }

    /** Like a pane on its own box, no move of a layer drawn by its tree while the panes draw no controls: it is a command to a core that is down. */
    @Test fun theLayerDoesNotMoveWhileTheConnectionIsDown() {
        controls = false
        show(layered())
        fake.dragTo = { if (it.extent == 400f) 0.2f else 0.5f }
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), moves())
        assertEquals(202.dp to 120.dp, paneAt(3))
    }

    /** The layers lie one over the other in the state's order, and a layer drawn by its tree is where its first pane is in that order. */
    @Test fun theLayersAreDrawnInTheStatesOrder() {
        val split = layered()
        val other = FloatingLayer("p", 0.3f, 0.3f, 0.3f, 0.3f, layer = "layer:o")
        val under = split.copy(floating = listOf(other) + split.floating)
        val over = split.copy(floating = split.floating + other)
        assertEquals(listOf("p", "layer:s"), floatDraws(under, drawnFloating(under)).map { it.key })
        assertEquals(listOf("layer:s", "p"), floatDraws(over, drawnFloating(over)).map { it.key })
    }

    /** At the far end of an area of odd px the layer's place and its size may each round up: its box stays on the area to the px, as a pane's own does. */
    @Test fun aLayerAtTheFarEndStaysOnTheAreaToThePx() {
        val half = listOf(0.5f, 0.5f, 0.5f, 0.5f)
        val tree = LayoutNode(dir = "row", ratio = 0.5f, first = LayoutNode(block = "x"), second = LayoutNode(block = "y"))
        val panes = listOf(FloatingLayer("x", 0.5f, 0.5f, 0.25f, 0.5f, layer = "layer:s", box = half), FloatingLayer("y", 0.75f, 0.5f, 0.25f, 0.5f, layer = "layer:s", box = half))
        show(WindowInfo("w", layout = tiled, floating = panes, floatingLayouts = listOf(FloatingLayout("layer:s", tree))), width = 399.dp, height = 605.dp)
        val last = compose.onNodeWithTag("pane-3").getUnclippedBoundsInRoot()
        assertEquals(399.dp to 605.dp, last.right to last.bottom)
    }

    /** The card of another session's tab draws that tab's panes as the pane area does, so it has the trees of its layers. */
    @Test fun anotherSessionsTabCardHasItsLayersTrees() {
        val split = layered()
        val tab = TabInfo("t", "t", layout = tiled, floating = split.floating, floatingLayouts = split.floatingLayouts)
        assertEquals(listOf("layer:s"), cardWindow(tab).let { w -> floatDraws(w, drawnFloating(w)).filterIsInstance<FloatTree>().map { it.layer } })
    }

    @Test fun aLayerOfOnePaneHasNoDivider() {
        show(WindowInfo("w", layout = tiled, floating = listOf(FloatingLayer("x", 0.1f, 0.2f, 0.8f, 0.4f, layer = "layer:s"))))
        assertEquals(40.dp to 120.dp, paneAt(2))
        assertEquals(0, dividers())
    }

    /** Where the view of [block] is, in px of the window. */
    private fun viewAt(block: String): Pair<Int, Int> = compose.runOnIdle {
        val view = (root as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().single { it.block == block }
        IntArray(2).also { view.getLocationInWindow(it) }.let { it[0] to it[1] }
    }

    @Test fun noDividerInAPreviewOrWhileTheConnectionIsDown() {
        show(layered())
        val live = viewAt("x") to viewAt("y")
        compose.runOnIdle { preview = true }
        compose.waitForIdle()
        // A preview (a tab's card) draws the layer's panes where the tab does.
        assertEquals(live, viewAt("x") to viewAt("y"))
        assertEquals(0, dividers())
        compose.runOnIdle { preview = false; controls = false }
        compose.waitForIdle()
        assertEquals(202.dp to 120.dp, paneAt(3))
        assertEquals(0, dividers())
    }

    @Test fun aZoomedPaneOfTheLayerLeavesTheOtherOnItsOwnBox() {
        show(layered().copy(zoomed = "y"))
        // The zoomed pane fills the tab; the other is where the server puts it, with no divider beside it.
        assertEquals(40.dp to 120.dp, paneAt(2))
        assertEquals(160.dp, compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot().let { it.right - it.left })
        assertEquals(0, dividers())
    }

    // #1297: the divider's touch area lies 14 px over each pane beside the gap. Two tiled panes a and b here: 198 px
    // each, the gap from 198 to 202, the area from 184 to 216.

    private val pair = WindowInfo("w", layout = LayoutNode(dir = "row", ratio = 0.5f, first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))

    private fun touch(at: Offset, moves: List<Offset> = emptyList(), hold: Long = 0) {
        compose.onNodeWithTag("pane-1").performTouchInput {
            down(at)
            if (hold > 0) advanceEventTime(hold)
            moves.forEach { moveBy(it) }
            up()
        }
        compose.waitForIdle()
    }

    private fun panned() = ShadowVeloCore.pans.map { it.substringBefore(' ') }.distinct()

    private fun showPair() {
        show(pair)
        surfacesArrive()
        ShadowVeloCore.pans.clear()
    }

    @Test fun aTapBesideTheGapIsThePanes() {
        showPair()
        for (x in listOf(186f, 196f, 204f, 214f)) touch(Offset(x, 300f))
        assertEquals(listOf("a", "a", "b", "b"), fingers)
        assertEquals(listOf("a", "a", "b", "b"), focused)
        assertEquals(emptyList<String>(), resizes())
    }

    @Test fun aScrollThatBeginsBesideTheGapIsThePanes() {
        for ((x, block) in listOf(188f to "a", 212f to "b")) {
            if (x == 188f) showPair() else ShadowVeloCore.pans.clear()
            touch(Offset(x, 400f), listOf(Offset(0f, -40f), Offset(0f, -60f), Offset(0f, -60f)))
            assertEquals(listOf(block), panned())
        }
        assertEquals(emptyList<String>(), resizes())
    }

    @Test fun aDragAcrossTheDividerThatBeginsOnAPaneResizesAndScrollsNothing() {
        showPair()
        touch(Offset(188f, 300f), listOf(Offset(30f, 0f), Offset(30f, 0f)))
        assertEquals(0.5f + 60f / 396f, ratioOf(resizes().single()), 1e-4f)
        assertEquals(emptyList<String>(), panned())
        // The pane saw its touch canceled: it was no tap.
        assertEquals(emptyList<String>(), focused)
    }

    @Test fun aHeldTouchBesideTheGapStaysThePanes() {
        showPair()
        touch(Offset(188f, 300f), listOf(Offset(30f, 0f), Offset(30f, 0f)), hold = 1_000)
        assertEquals(emptyList<String>(), resizes())
    }

    @Test fun aTouchInTheGapIsTheDividersAlone() {
        showPair()
        touch(Offset(200f, 300f))
        touch(Offset(200f, 400f), listOf(Offset(0f, -60f), Offset(0f, -60f)))
        assertEquals(emptyList<String>(), fingers)
        assertEquals(emptyList<String>(), panned())
        assertEquals(emptyList<String>(), resizes())
        // Held first, it still drags.
        touch(Offset(200f, 300f), listOf(Offset(30f, 0f), Offset(30f, 0f)), hold = 1_000)
        assertEquals(1, resizes().size)
    }
}
