package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.FloatingLayout
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.feelConstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * A floating pane is resized by its corner grip (#571): a drag follows the finger where the rules put the pane's end
 * corner and sends the size on release, the size stays until the state has it, and a screen reader resizes it a size
 * at a time. The corner opposite the grip stays. The grip is on the selected floating pane alone, and the move of the
 * handle (#567) is as before beside it. The rules are the test's own answers ([FakeFloatResizeRules]): `zig build test`
 * holds the real ones (`native/src/rex/FloatResize.zig`).
 * The pane area is 400 by 600 px (a dp is a px here), so a fraction of it is read off at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneFloatResizeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val fake = FakeFloatResizeRules()
    private val moving = FakeFloatMoveRules()
    private val taps = mutableListOf<String>()
    private val presses = mutableListOf<String>()
    private lateinit var view: View
    private var window by mutableStateOf(WindowInfo("w"))
    private var focused by mutableStateOf<String?>("f")
    private var controls by mutableStateOf(true)
    private var overview by mutableStateOf(false)
    /** Something above the panes takes each touch before the grip has it, as a gesture of the screen around them does. */
    private var taken = false

    private val tiled = LayoutNode(block = "a")
    private fun floating(w: Float = 0.7f, h: Float = 0.7f) = FloatingLayer("f", 0.15f, 0.15f, w, h, layer = "layer:f")
    /** One tiled pane (Pane 1) under one floating pane (Pane 2), where the server floats a pane first. */
    private val one = WindowInfo("w", layout = tiled, floating = listOf(floating()))

    @Before fun forget() {
        ShadowVeloCore.commands.clear()
    }

    private fun show(
        shown: WindowInfo, direction: LayoutDirection = LayoutDirection.Ltr, preview: Boolean = false, haptics: Boolean = false,
        width: Dp = 400.dp, height: Dp = 600.dp,
    ) {
        window = shown
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context) }
            view = LocalView.current
            CompositionLocalProvider(LocalFloatResizeRules provides fake, LocalFloatMoveRules provides moving, LocalLayoutDirection provides direction) {
                VeloTheme {
                    Box(Modifier.size(width, height).pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (taken) event.changes.forEach { it.consume() }
                            }
                        }
                    }) {
                        // The overview takes the handles away, as it does in the app ([Overview]).
                        WindowPanes(conn, window, focused, 4.dp, 4.dp, input, preview = preview, controls = controls, haptics = haptics,
                            handles = PaneHandles(onTap = { taps += it }, onLongPress = { block, _ -> presses += block }, onMoveToTab = {}).takeIf { !overview },
                            returning = emptySet(), focusMark = { 1f }, onFinger = {}, onFocus = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun grip(pane: Int) = compose.onNodeWithContentDescription("Resize Pane $pane")
    private fun handle(pane: Int) = compose.onNodeWithContentDescription("Move Pane $pane")
    private fun grips() = compose.onAllNodesWithTag("pane-grip", useUnmergedTree = true).fetchSemanticsNodes().size
    private fun resizes() = ShadowVeloCore.commands.filter { "\"op\":\"resizeLayer\"" in it }
    private fun layerOps() = ShadowVeloCore.commands.filter { "Layer\"" in it }
    private fun card(pane: Int): DpRect = compose.onNodeWithTag("pane-$pane").getUnclippedBoundsInRoot()
    /** A pane's card as its left, top, width and height, in px of the pane area. */
    private fun box(pane: Int): List<Dp> = card(pane).let { listOf(it.left, it.top, it.width, it.height) }
    private fun actions(pane: Int) = grip(pane).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    private fun act(pane: Int, label: String): Boolean = compose.runOnIdle { actions(pane).single { it.label == label }.action() }
    private fun said(pane: Int) = grip(pane).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    /** The rules make the box [w] wide and [h] tall, whatever the finger did. */
    private fun dragsTo(w: Float, h: Float) {
        fake.dragTo = { if (it.extent == 400f) w else h }
    }

    private val whole = listOf(60.dp, 90.dp, 280.dp, 420.dp)

    /** The pane's end corner may lie in the reach of the system's back gesture, which takes a drag from there unless the grip's target is kept from it. */
    @Test fun theSystemsBackGestureLeavesTheGripsTargetAlone() {
        show(one)
        val kept = compose.runOnIdle { view.systemGestureExclusionRects.map { listOf(it.left, it.top, it.right, it.bottom) } }
        assertEquals(listOf(listOf(292, 462, 340, 510)), kept)

        focused = "a"
        compose.waitForIdle()
        assertEquals(emptyList<List<Int>>(), compose.runOnIdle { view.systemGestureExclusionRects.map { listOf(it.left, it.top, it.right, it.bottom) } })
    }

    @Test fun theGripIsAtTheEndCornerInsideThePane() {
        show(one)
        val pane = card(2)
        val at = grip(2).getUnclippedBoundsInRoot()
        assertEquals(pane.right to pane.bottom, at.right to at.bottom)
        assertEquals(GripTarget to GripTarget, at.width to at.height)
        assertEquals(1, grips())
    }

    @Test fun aDragOfTheGripResizesThePaneWhereTheRulesPutItAndSendsTheSizeOnRelease() {
        show(one)
        assertEquals(whole, box(2))
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(20f, 40f))
        }
        compose.waitForIdle()
        // The rules were asked with where the box starts, how large the state has it, how far the finger went, the pane area and its least.
        val reach = 12f
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, 50f, 400f, reach, 0.4f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, 40f, 600f, reach, 0.2f, false), fake.drags.last())
        // The least is the rules', asked for this area, where a dp is a px.
        assertTrue(Triple(400f, 1f, false) in fake.leasts)
        assertTrue(Triple(600f, 1f, true) in fake.leasts)
        // The pane is as large as they made it, the corner opposite the grip where it was, and nothing is sent while the finger is down.
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        assertEquals(emptyList<String>(), layerOps())
        grip(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}"""), layerOps())
        // The handle heard nothing of it.
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        // The size stays while the state still has the old one, and the grip is at the new corner.
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        assertEquals(260.dp to 330.dp, grip(2).getUnclippedBoundsInRoot().let { it.right to it.bottom })
    }

    @Test fun theSizeStaysUntilTheStateHasItAndGoesBackWhenTheServerRefused() {
        show(one)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        // No state came: the server refused it, and the pane is as large as the state has it.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(whole, box(2))

        // Again, and now the state shows the resize (as the core fitted it): that size is drawn, and stays.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.6f, 0.5f))) }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
    }

    @Test fun theWaitEndsThoughTheGripIsGone() {
        show(one)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        // The connection drops within the wait, and the request never reached the server: no size of this device alone is left.
        compose.runOnIdle { controls = false }
        compose.waitForIdle()
        assertEquals(0, grips())
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(whole, box(2))
    }

    @Test fun aSizeSentBeforeTheOverviewOpenedDoesNotComeBackLater() {
        show(one)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        // The overview opens within the wait; the server took the size.
        compose.runOnIdle {
            overview = true
            window = one.copy(floating = listOf(floating(0.5f, 0.4f)))
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        // Another client makes the layer as large as it was: that is what is drawn, not the size this device sent.
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        assertEquals(whole, box(2))
    }

    /** Each size that was sent has a wait of its own, which ends that size alone, as a place's does. */
    @Test fun aLaterSizeOutlivesTheWaitOfAnEarlierOne() {
        show(one)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        // A second release within the first one's wait, before any state came.
        dragsTo(0.6f, 0.5f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        // The first wait is over; the second is not.
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        assertEquals(whole, box(2))
    }

    @Test fun aFingerThatTakesTheGripAgainWithinTheWaitKeepsItsSize() {
        show(one)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        dragsTo(0.6f, 0.5f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        // The first release's wait ends while the finger holds the grip: the finger's size stays.
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        grip(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(2, resizes().size)
    }

    /** The wait is of the sizes it times: the sizes of another tab are other ones, and they are timed too. */
    @Test fun aSizeSentOnAnotherTabOfTheSameAreaStillWaitsOut() {
        show(one)
        compose.runOnIdle { window = one.copy(id = "w2") }
        compose.waitForIdle()
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(whole, box(2))
    }

    @Test fun twoLayersResizedOneAfterTheOtherWaitEachOnItsOwn() {
        val g = FloatingLayer("g", 0.5f, 0.5f, 0.3f, 0.3f, layer = "layer:g")
        val two = WindowInfo("w", layout = tiled, floating = listOf(floating(), g))
        show(two)
        assertEquals(listOf(200.dp, 300.dp, 120.dp, 180.dp), box(3))
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        // The other layer is selected, and its grip resizes it.
        compose.runOnIdle { focused = "g" }
        compose.waitForIdle()
        grip(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 240.dp), box(3))
        // The state answers the first layer's resize alone: the second's size is still its own.
        compose.runOnIdle { window = two.copy(floating = listOf(floating(0.5f, 0.4f), g)) }
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 240.dp), box(3))
        // The first wait ends: nothing of the second changes.
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 240.dp), box(3))
        // The second wait ends with no state for it: as large as the state has it.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        assertEquals(listOf(200.dp, 300.dp, 120.dp, 180.dp), box(3))
    }

    @Test fun aDragBackToTheSizeThePaneHasSendsNothing() {
        show(one)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertTrue(fake.drags.isNotEmpty())
        assertEquals(emptyList<String>(), layerOps())
        assertEquals(whole, box(2))
    }

    @Test fun aTapAndAHoldOfTheGripDoNothing() {
        show(one)
        grip(2).performTouchInput { click() }
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(2f, 1f))
            up()
        }
        grip(2).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(emptyList<FakeFloatResizeRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), layerOps())
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        assertEquals(whole, box(2))
    }

    @Test fun aSecondFingerEndsTheResizeWithNothingSent() {
        show(one)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        grip(2).performTouchInput {
            // On the tiled pane, far from the grip (which is at the corner 260 px across and 330 px down now).
            down(1, Offset(100f, 200f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), layerOps())
        assertEquals(whole, box(2))
    }

    @Test fun thePanesOfOneLayerGrowAndShrinkTogetherAndTheLayerHasOneGrip() {
        val layer = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        focused = "x"
        show(WindowInfo("w", layout = tiled, floating = listOf(
            FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = layer),
            FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = layer),
        )))
        assertEquals(listOf(40.dp, 120.dp, 160.dp, 240.dp), box(2))
        assertEquals(listOf(200.dp, 120.dp, 160.dp, 240.dp), box(3))
        // One grip, on the pane at the layer's end corner, though the other pane takes the keys.
        assertEquals(1, grips())
        dragsTo(0.4f, 0.6f)
        grip(3).performTouchInput {
            down(center)
            moveBy(Offset(-40f, 40f))
        }
        compose.waitForIdle()
        // The rules judge the layer's box, not the pane's.
        assertEquals(FakeFloatResizeRules.Drag(0.1f, 0.8f, -40f, 400f, 12f, 0.4f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatResizeRules.Drag(0.2f, 0.4f, 40f, 600f, 12f, 0.2f, false), fake.drags.last())
        // Each pane keeps its share of the layer's box, half of it across and all of it down, as the server lays them out.
        assertEquals(listOf(40.dp, 120.dp, 80.dp, 360.dp), box(2))
        assertEquals(listOf(120.dp, 120.dp, 80.dp, 360.dp), box(3))
        grip(3).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:s","w":0.4,"h":0.6}"""), layerOps())
    }

    /** Where the state gives the layer's tree (#572), its panes are laid out in the layer's own box, and the grip is that box's. */
    @Test fun aLayerDrawnByItsTreeHasItsGripAtTheEndCornerOfItsBox() {
        val layer = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        val tree = LayoutNode(dir = "row", ratio = 0.5f, first = LayoutNode(block = "x"), second = LayoutNode(block = "y"))
        focused = "x"
        show(WindowInfo("w", layout = tiled, floating = listOf(
            FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = layer),
            FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = layer),
        ), floatingLayouts = listOf(FloatingLayout("layer:s", tree))))
        // The box is 320 by 240 px at (40, 120), and its panes are a tiled split's: (320 - 4) / 2 px each side of the 4 px gap.
        assertEquals(listOf(40.dp, 120.dp, 158.dp, 240.dp), box(2))
        assertEquals(listOf(202.dp, 120.dp, 158.dp, 240.dp), box(3))
        assertEquals(1, grips())
        val target = grip(3).getUnclippedBoundsInRoot()
        assertEquals(listOf(312.dp, 312.dp, 360.dp, 360.dp), listOf(target.left, target.top, target.right, target.bottom))
        dragsTo(0.4f, 0.6f)
        grip(3).performTouchInput {
            down(center)
            moveBy(Offset(-40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(FakeFloatResizeRules.Drag(0.1f, 0.8f, -40f, 400f, 12f, 0.4f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatResizeRules.Drag(0.2f, 0.4f, 40f, 600f, 12f, 0.2f, false), fake.drags.last())
        // The box is 160 by 360 px now, and the tree lays its panes out in it again.
        assertEquals(listOf(40.dp, 120.dp, 78.dp, 360.dp), box(2))
        assertEquals(listOf(122.dp, 120.dp, 78.dp, 360.dp), box(3))
        grip(3).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:s","w":0.4,"h":0.6}"""), layerOps())
        // The layer has no grip while a pane outside it takes the keys.
        compose.runOnIdle { focused = "a" }
        compose.waitForIdle()
        assertEquals(0, grips())
        // Nor while the connection is down, as a pane on its own box has none: a resize is a command to the core.
        compose.runOnIdle {
            focused = "y"
            controls = false
        }
        compose.waitForIdle()
        assertEquals(0, grips())
        compose.runOnIdle { controls = true }
        compose.waitForIdle()
        assertEquals(1, grips())
    }

    @Test fun rightToLeftTheGripIsAtTheLeftAndTheWayAcrossIsMirrored() {
        show(one, direction = LayoutDirection.Rtl)
        assertEquals(whole, box(2))
        val at = grip(2).getUnclippedBoundsInRoot()
        assertEquals(60.dp to 510.dp, at.left to at.bottom)
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(50f, 40f))
        }
        compose.waitForIdle()
        assertTrue(fake.drags[fake.drags.size - 2].mirrored)
        assertEquals(50f, fake.drags[fake.drags.size - 2].travel)
        assertFalse(fake.drags.last().mirrored)
        // The box is drawn from the right, 0.15 of 400 px in from it: its right edge stays, and its left edge is the one that moved.
        assertEquals(listOf(140.dp, 90.dp, 200.dp, 240.dp), box(2))
        grip(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}"""), layerOps())
    }

    @Test fun comingOntoAStopIsFeltAsAStepAndOnlyThen() {
        show(one, haptics = true)
        val none = -1
        fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()
        val step = feelConstant(Feel.Step, Build.VERSION.SDK_INT)
        // 0.85 puts the edge on the end and 0.35 on the middle line; 0.7 and 0.6 are on neither.
        fake.stopOf = { if (it == 0.85f) 1 else if (it == 0.35f) 0 else null }
        var w = 0.6f
        fake.dragTo = { if (it.extent == 400f) w else it.size }
        forgetHaptic()
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-30f, 0f))
        }
        compose.waitForIdle()
        // Onto no stop: nothing to feel.
        assertEquals(none, lastHaptic())
        w = 0.35f
        grip(2).performTouchInput { moveBy(Offset(-30f, 0f)) }
        compose.waitForIdle()
        assertEquals(step, lastHaptic())
        // Staying on it is felt once.
        forgetHaptic()
        grip(2).performTouchInput { moveBy(Offset(-3f, 0f)) }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        // The other stop is felt as it comes.
        w = 0.85f
        grip(2).performTouchInput { moveBy(Offset(90f, 0f)) }
        compose.waitForIdle()
        assertEquals(step, lastHaptic())
        grip(2).performTouchInput { up() }
    }

    @Test fun hapticsOffFeelsNothing() {
        show(one, haptics = false)
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", -1)
        fake.stopOf = { if (it == 0.85f) 1 else null }
        dragsTo(0.85f, 0.7f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(60f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(-1, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(1, resizes().size)
    }

    @Test fun aScreenReaderResizesThePaneASizeAtATimeAndHearsHowLargeItIs() {
        show(one)
        assertEquals(listOf("Make Pane Wider", "Make Pane Narrower", "Make Pane Taller", "Make Pane Shorter"), actions(2).map { it.label })
        assertEquals("70% wide, 70% tall", said(2))

        fake.stepTo = { 0.85f }
        assertTrue(act(2, "Make Pane Wider"))
        compose.waitForIdle()
        // The way across steps to a larger size from where the box starts, with the area's least; the way down is left alone.
        assertEquals(listOf(FakeFloatResizeRules.Step(0.15f, 0.7f, 0.4f, larger = true)), fake.steps)
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.85,"h":0.7}"""), resizes())
        assertEquals(listOf(60.dp, 90.dp, 340.dp, 420.dp), box(2))
        assertEquals("85% wide, 70% tall", said(2))

        // Shorter from there, before the state has the first resize: from the size the pane is drawn at.
        fake.stepTo = { 0.35f }
        assertTrue(act(2, "Make Pane Shorter"))
        compose.waitForIdle()
        assertEquals(FakeFloatResizeRules.Step(0.15f, 0.7f, 0.2f, larger = false), fake.steps.last())
        assertEquals("""{"op":"resizeLayer","layer":"layer:f","w":0.85,"h":0.35}""", resizes().last())
        assertEquals("85% wide, 35% tall", said(2))

        // The rules give the size itself where none is farther that way: no step, and nothing sent.
        fake.stepTo = { it.size }
        val sent = resizes().size
        assertFalse(act(2, "Make Pane Wider"))
        assertFalse(act(2, "Make Pane Shorter"))
        assertEquals(sent, resizes().size)
        // Narrower and taller ask the rules the other way on their own axis.
        fake.stepTo = { 0.4f }
        assertTrue(act(2, "Make Pane Narrower"))
        assertEquals(FakeFloatResizeRules.Step(0.15f, 0.85f, 0.4f, larger = false), fake.steps.last())
        fake.stepTo = { 0.85f }
        assertTrue(act(2, "Make Pane Taller"))
        assertEquals(FakeFloatResizeRules.Step(0.15f, 0.35f, 0.2f, larger = true), fake.steps.last())
        compose.waitForIdle()
        assertEquals("40% wide, 85% tall", said(2))
    }

    @Test fun theGripIsOnTheSelectedFloatingPaneAlone() {
        // A tiled pane takes the keys: the floating pane has its handle and no grip.
        focused = "a"
        show(one.copy(layout = LayoutNode(dir = "row", first = tiled, second = LayoutNode(block = "b"))))
        assertEquals(0, grips())
        handle(3).assertExists()
        // Selected, it has one; a tiled pane never has.
        compose.runOnIdle { focused = "f" }
        compose.waitForIdle()
        assertEquals(1, grips())
        grip(3).assertExists()
        // Not while the connection is down, nor under the overview: a resize is a command to the core.
        compose.runOnIdle { controls = false }
        compose.waitForIdle()
        assertEquals(0, grips())
        compose.runOnIdle {
            controls = true
            overview = true
        }
        compose.waitForIdle()
        assertEquals(0, grips())
        // A zoomed floating pane fills the tab: it is not drawn as floating.
        compose.runOnIdle {
            overview = false
            window = one.copy(zoomed = "f")
        }
        compose.waitForIdle()
        assertEquals(0, grips())
        // A layer the server gave no id cannot be named to it.
        compose.runOnIdle { window = one.copy(floating = listOf(FloatingLayer("f", 0.15f, 0.15f, 0.7f, 0.7f))) }
        compose.waitForIdle()
        assertEquals(0, grips())
        assertEquals(emptyList<Triple<Float, Float, Float>>(), fake.stops)
    }

    @Test fun aPreviewHasNoGrip() {
        show(one, preview = true)
        assertEquals(0, grips())
    }

    @Test fun theHandleMovesThePaneAsBeforeAndAResizeStartsFromWhereThePaneIsDrawn() {
        show(one)
        moving.dragTo = { if (it.extent == 400f) 0.05f else 0.25f }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        // The move is the handle's alone: its place is sent, and the size is the state's.
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.05,"y":0.25}"""), layerOps())
        assertEquals(listOf(20.dp, 150.dp, 280.dp, 420.dp), box(2))
        assertEquals(emptyList<FakeFloatResizeRules.Drag>(), fake.drags)
        // The grip went with the pane, and a resize before the state has the move starts where the pane is drawn.
        assertEquals(300.dp to 570.dp, grip(2).getUnclippedBoundsInRoot().let { it.right to it.bottom })
        dragsTo(0.5f, 0.4f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(0.05f, fake.drags[fake.drags.size - 2].origin)
        assertEquals(0.25f, fake.drags.last().origin)
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        assertEquals("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}""", layerOps().last())
        // And the handle's tap and long press are as they were.
        handle(2).performTouchInput { click() }
        handle(2).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf("f"), taps)
        assertEquals(listOf("f"), presses)
    }

    private fun floatingAt(x: Float, y: Float, w: Float = 0.7f, h: Float = 0.7f) = FloatingLayer("f", x, y, w, h, layer = "layer:f")
    /** The handle is let go where the rules put the pane: at ([x], [y]). */
    private fun moveTo(x: Float, y: Float) {
        moving.dragTo = { if (it.extent == 400f) x else y }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
    }
    /** The grip is let go where the rules make the pane [w] wide and [h] tall. */
    private fun resizeTo(w: Float, h: Float, by: Offset = Offset(-40f, -40f)) {
        dragsTo(w, h)
        grip(2).performTouchInput {
            down(center)
            moveBy(by)
            up()
        }
        compose.waitForIdle()
    }

    /** A move and then a resize, each let go before the state answered the one before: the state's answer to the move shows no size yet, and the size stays (decision 4). */
    @Test fun theStatesAnswerToAMoveKeepsASizeSentAfterIt() {
        show(one)
        moveTo(0.05f, 0.25f)
        assertEquals(listOf(20.dp, 150.dp, 280.dp, 420.dp), box(2))
        resizeTo(0.5f, 0.4f)
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        // The state has the move now, and not yet the resize.
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f))) }
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        // Then the resize too: the state's box is drawn, and stays when the waits are over.
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f, 0.5f, 0.4f))) }
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
    }

    /** The other way round: the state's answer to the resize shows no place yet, and the place stays. */
    @Test fun theStatesAnswerToAResizeKeepsAPlaceSentAfterIt() {
        show(one)
        resizeTo(0.5f, 0.4f)
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        moveTo(0.05f, 0.25f)
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        // The state has the resize now, and not yet the move.
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.15f, 0.15f, 0.5f, 0.4f))) }
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f, 0.5f, 0.4f))) }
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
    }

    /**
     * The core asks the server one box of a layer at a time: a size let go while a move is on its way goes out with the
     * move's answer. The state's move therefore starts the size's wait over, and the size outlives a wait counted from the
     * finger. It ends a whole wait after that answer when the server refused it.
     */
    @Test fun aSizeLetGoBehindAMoveWaitsFromTheStatesAnswerToTheMove() {
        show(one)
        moveTo(0.05f, 0.25f)
        resizeTo(0.5f, 0.4f)
        // Most of the wait goes by before the state has the move.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs - 300)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f))) }
        compose.waitForIdle()
        // The wait counted from the finger is over now: the size is still drawn.
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        // The state says nothing more of the layer: the size was refused, and the state's is back.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 280.dp, 420.dp), box(2))
    }

    /** The other way round: a place let go while a resize is on its way waits from the state's answer to the resize. */
    @Test fun aPlaceLetGoBehindAResizeWaitsFromTheStatesAnswerToTheResize() {
        show(one)
        resizeTo(0.5f, 0.4f)
        moveTo(0.05f, 0.25f)
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs - 300)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.15f, 0.15f, 0.5f, 0.4f))) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
    }

    /** A state that shows the layer as it was does not start a wait over: only a change of its box does. */
    @Test fun aStateThatLeavesTheLayerAsItWasDoesNotStartTheWaitOver() {
        show(one)
        resizeTo(0.5f, 0.4f)
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs - 300)
        // The pane area is composed again with the layer where it was: another pane takes the keys.
        compose.runOnIdle { focused = "a" }
        compose.waitForIdle()
        assertEquals(0, grips())
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals(whole, box(2))
    }

    /**
     * A size no state shows, refused or dropped, while another client moves the layer once a second (#593): the first
     * move starts the size's wait over, and no later one does. The size is the server's again a wait after that.
     */
    @Test fun aSizeNoStateShowsIsOverAWaitAfterTheFirstChangeWhateverElseMovesTheLayer() {
        show(one)
        resizeTo(0.5f, 0.4f)
        for (i in 1..2) {
            compose.mainClock.advanceTimeBy(1000)
            compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.15f - i * 0.01f, 0.15f))) }
            compose.waitForIdle()
        }
        // Two seconds after the let go: the wait that began with the first move still runs.
        assertEquals(listOf(200.dp, 240.dp), box(2).drop(2))
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals(listOf(280.dp, 420.dp), box(2).drop(2))
        // What moves the layer after that brings the size back no more.
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.1f, 0.15f))) }
        compose.waitForIdle()
        assertEquals(listOf(40.dp, 90.dp, 280.dp, 420.dp), box(2))
    }

    /** So when it is this device that keeps moving the layer (#593): each move's answer changes the layer's box in the state. */
    @Test fun aSizeNoStateShowsIsOverThoughThisDeviceKeepsMovingTheLayer() {
        show(one)
        resizeTo(0.5f, 0.4f)
        moveTo(0.05f, 0.25f)
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f))) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        moveTo(0.1f, 0.3f)
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.1f, 0.3f))) }
        compose.waitForIdle()
        // A second and a half after the let go, a second after the state's first move: the size is still drawn.
        assertEquals(listOf(40.dp, 180.dp, 200.dp, 240.dp), box(2))
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals(listOf(40.dp, 180.dp, 280.dp, 420.dp), box(2))
    }

    /**
     * After its one new wait a value still loses what the state passes (#593): of two sizes on their way the first is
     * passed in the wait that runs. When the state then has the size both started from again, that is another client's
     * and no way to the second.
     */
    @Test fun aSizeWhoseWaitStartedOverStillLosesWhatTheStatePasses() {
        show(one)
        twoSizesAndAMoveOfAnotherClientThenTheFirstSize()
        assertEquals(listOf(240.dp, 300.dp), box(2).drop(2))
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.1f, 0.15f))) }
        compose.waitForIdle()
        assertEquals(listOf(280.dp, 420.dp), box(2).drop(2))
    }

    /** And the wait that runs then is still the one new wait (#593): it ends the second size when it would have, no sooner and no later. */
    @Test fun whatTheStatePassesAfterTheOneNewWaitNeitherEndsThatWaitNorStartsAnother() {
        show(one)
        twoSizesAndAMoveOfAnotherClientThenTheFirstSize()
        // The one new wait began half a second after the let go. Just short of its end the second size is drawn.
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertEquals(listOf(240.dp, 300.dp), box(2).drop(2))
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 240.dp), box(2).drop(2))
    }

    /** Two sizes are let go; half a second on another client moves the layer, and half a second after that the state has the first size. */
    private fun twoSizesAndAMoveOfAnotherClientThenTheFirstSize() {
        resizeTo(0.5f, 0.4f)
        resizeTo(0.6f, 0.5f, by = Offset(40f, 40f))
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.1f, 0.15f))) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.1f, 0.15f, 0.5f, 0.4f))) }
        compose.waitForIdle()
    }

    /**
     * A known gap of the one new wait (#593), as it is now. A size let go behind a move waits for the state's answer to
     * the move. When another client changes the layer first, that change takes the size's one new wait, and the move's
     * answer starts none: on a link whose way there and back is longer than about half the wait, the size is over
     * before the state has it, and the pane is drawn at the server's size until then.
     */
    @Test fun aSizeHeldBehindAMoveIsOverEarlyWhenAnotherClientsChangeTookItsOneNewWait() {
        show(one)
        moveTo(0.05f, 0.25f)
        resizeTo(0.5f, 0.4f)
        // Another client moves the layer before the move's answer: the size's one new wait begins here.
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.3f, 0.3f))) }
        compose.waitForIdle()
        // The state has the move, late: the core sends the size only now, and the size's wait is not started over.
        compose.mainClock.advanceTimeBy(1100)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f))) }
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 240.dp), box(2).drop(2))
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(listOf(280.dp, 420.dp), box(2).drop(2))
        // The state has the size at last, and it is drawn as the state's.
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f, 0.5f, 0.4f))) }
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 240.dp), box(2).drop(2))
    }

    /**
     * The other known gap (#593), as it is now: three values let go in a row. The third is let go between the answer
     * to the first and the state that shows the first, so that state takes the third's one new wait. The second's
     * answer starts none, and the third goes out only then: over about half the wait there and back, it is over early.
     */
    @Test fun theThirdOfThreeValuesInARowIsOverEarlyWhenTheFirstOnesStateTookItsOneNewWait() {
        show(one)
        resizeTo(0.5f, 0.4f)
        moveTo(0.05f, 0.25f)
        // The core has the first size's answer by now, and sends the move. The state does not show the size yet.
        compose.mainClock.advanceTimeBy(900)
        resizeTo(0.6f, 0.5f, by = Offset(40f, 40f))
        // The state shows the first size: the second size's one new wait.
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.15f, 0.15f, 0.5f, 0.4f))) }
        compose.waitForIdle()
        // The state shows the move, and the core sends the second size only now.
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f, 0.5f, 0.4f))) }
        compose.waitForIdle()
        assertEquals(listOf(240.dp, 300.dp), box(2).drop(2))
        // A wait after the first size's state the second is over, and the first is drawn, before the state has the second.
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 240.dp), box(2).drop(2))
        compose.runOnIdle { window = one.copy(floating = listOf(floatingAt(0.05f, 0.25f, 0.6f, 0.5f))) }
        compose.waitForIdle()
        assertEquals(listOf(240.dp, 300.dp), box(2).drop(2))
    }

    /** Two sizes let go one after the other: the state's answer to the first is on the way to the second, and does not end its wait. */
    @Test fun theStatesAnswerToAnEarlierSizeKeepsALaterOne() {
        show(one)
        resizeTo(0.5f, 0.4f)
        resizeTo(0.6f, 0.5f, by = Offset(40f, 40f))
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        // The first size as the core tidied it: a little off the Float that was sent.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.50001f, 0.39999f))) }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        // Another client's size is none of this device's: it is drawn at once.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.3f, 0.3f))) }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 120.dp, 180.dp), box(2))
    }

    /** A size is on its way, and the grip is dragged back to the size the state still has: the last drag is the size wanted, so it is sent. */
    @Test fun aDragBackToTheStatesSizeIsSentWhileAnotherSizeIsOnItsWay() {
        show(one)
        resizeTo(0.5f, 0.4f)
        resizeTo(0.7f, 0.7f, by = Offset(40f, 40f))
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}""", """{"op":"resizeLayer","layer":"layer:f","w":0.7,"h":0.7}"""), resizes())
        // The state's answer to the first does not draw it: the pane stays as large as the last drag left it.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.5f, 0.4f))) }
        compose.waitForIdle()
        assertEquals(whole, box(2))
        // The state has only the first so far: a drag to that size is the way back from the second, and is sent too.
        resizeTo(0.5f, 0.4f)
        assertEquals(3, resizes().size)
        // Once the state has shown all that was sent, a drag back to the size it has is no resize.
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.5f, 0.4f))) }
        compose.waitForIdle()
        resizeTo(0.5f, 0.4f, by = Offset(40f, 40f))
        assertEquals(3, resizes().size)
    }

    /** A cut-short drag sends nothing, also while a size is on its way. */
    @Test fun aDragCutShortWhileASizeIsOnItsWaySendsNothing() {
        show(one)
        resizeTo(0.5f, 0.4f)
        dragsTo(0.7f, 0.7f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            down(1, center + Offset(-30f, -30f))
        }
        compose.waitForIdle()
        grip(2).performTouchInput {
            up(1)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, resizes().size)
    }

    /** A resize is on its way: a move starts from the size the pane is drawn at, which says how far it may go and where its places are. */
    @Test fun aMoveStartsFromTheSizeThePaneIsDrawnAt() {
        show(one)
        resizeTo(0.5f, 0.4f)
        moveTo(0.05f, 0.25f)
        assertEquals(0.5f, moving.drags[moving.drags.size - 2].size)
        assertEquals(0.4f, moving.drags.last().size)
        assertEquals(listOf(20.dp, 150.dp, 200.dp, 240.dp), box(2))
        // So for a screen reader's step, and for the place it hears.
        val right = handle(2).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().single { it.label == "Move Pane Right" }
        moving.stepTo = { 0.5f }
        compose.runOnIdle { right.action() }
        compose.waitForIdle()
        assertEquals(0.5f, moving.steps.last().size)
        assertEquals(0.4f, moving.settles.last().second)
        assertTrue(moving.places.takeLast(2).map { it.second }.containsAll(listOf(0.5f, 0.4f)))
    }

    /** So for a layer drawn by its tree (#572): each of its handles moves the box as large as it is drawn. */
    @Test fun aMoveOfALayerDrawnByItsTreeStartsFromTheSizeItIsDrawnAt() {
        val layer = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        val tree = LayoutNode(dir = "row", ratio = 0.5f, first = LayoutNode(block = "x"), second = LayoutNode(block = "y"))
        focused = "x"
        show(WindowInfo("w", layout = tiled, floating = listOf(
            FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = layer),
            FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = layer),
        ), floatingLayouts = listOf(FloatingLayout("layer:s", tree))))
        dragsTo(0.4f, 0.6f)
        grip(3).performTouchInput {
            down(center)
            moveBy(Offset(-40f, 40f))
            up()
        }
        compose.waitForIdle()
        moving.dragTo = { if (it.extent == 400f) 0.3f else 0.1f }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(0.4f, moving.drags[moving.drags.size - 2].size)
        assertEquals(0.6f, moving.drags.last().size)
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:s","w":0.4,"h":0.6}""", """{"op":"moveLayer","layer":"layer:s","x":0.3,"y":0.1}"""), layerOps())
    }

    /** A move is on its way: a screen reader's step of the size is judged from where the pane is drawn, as a drag is. */
    @Test fun aScreenReadersStepStartsFromWhereThePaneIsDrawn() {
        show(one)
        moveTo(0.05f, 0.25f)
        fake.stepTo = { 0.45f }
        assertTrue(act(2, "Make Pane Wider"))
        assertEquals(FakeFloatResizeRules.Step(0.05f, 0.7f, 0.4f, larger = true), fake.steps.last())
        assertTrue(act(2, "Make Pane Shorter"))
        assertEquals(FakeFloatResizeRules.Step(0.25f, 0.7f, 0.2f, larger = false), fake.steps.last())
        compose.waitForIdle()
        assertEquals(listOf(20.dp, 150.dp, 180.dp, 270.dp), box(2))
    }

    /** A pane that begins on a stop is on it already: the drag's first event feels nothing, and leaving and coming back does. */
    @Test fun aDragThatBeginsOnAStopFeelsItOnlyWhenItComesBackOntoIt() {
        show(one, haptics = true)
        val none = -1
        fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()
        // The size the pane has is on the end stop.
        fake.stopOf = { if (it == 0.7f) 1 else null }
        var w = 0.7f
        fake.dragTo = { if (it.extent == 400f) w else it.size }
        forgetHaptic()
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
        }
        compose.waitForIdle()
        assertTrue(fake.drags.isNotEmpty())
        assertEquals(none, lastHaptic())
        w = 0.6f
        grip(2).performTouchInput { moveBy(Offset(-40f, 0f)) }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        w = 0.7f
        grip(2).performTouchInput { moveBy(Offset(40f, 0f)) }
        compose.waitForIdle()
        assertEquals(feelConstant(Feel.Step, Build.VERSION.SDK_INT), lastHaptic())
        grip(2).performTouchInput { up() }
    }

    /** Where a dp is two px, the rules are asked in px with the density: the least is the same dp, and a stop's reach the same 12 dp. */
    @Config(qualifiers = "+xhdpi")
    @Test fun onADenseScreenTheRulesAreAskedInPxWithTheDensity() {
        show(one)
        fake.dragTo = { it.size }
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(60f, 80f))
            up()
        }
        compose.waitForIdle()
        // The pane area is 800 by 1200 px here.
        assertTrue(Triple(800f, 2f, false) in fake.leasts)
        assertTrue(Triple(1200f, 2f, true) in fake.leasts)
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, 60f, 800f, 24f, 0.4f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, 80f, 1200f, 24f, 0.2f, false), fake.drags.last())
    }

    @Test fun aPaneResizedToTheFarEndStaysOnTheAreaToThePx() {
        // Half of an odd extent rounds up twice, the place and the size: 200 + 200 px of 399, 303 + 303 of 605.
        show(one.copy(floating = listOf(FloatingLayer("f", 0.5f, 0.5f, 0.3f, 0.3f, layer = "layer:f"))), width = 399.dp, height = 605.dp)
        dragsTo(0.5f, 0.5f)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(90f, 130f))
        }
        compose.waitForIdle()
        val pane = card(2)
        assertEquals(399.dp to 605.dp, pane.right to pane.bottom)
        assertEquals(199.dp to 302.dp, pane.left to pane.top)
        grip(2).performTouchInput { up() }
    }

    @Test fun withTheKeyboardUpTheLeastIsAskedForTheShortArea() {
        // The keyboard takes half the height: the same least in dp is asked for the 300 px that are left.
        show(one, height = 300.dp)
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
            up()
        }
        compose.waitForIdle()
        assertTrue(Triple(300f, 1f, true) in fake.leasts)
        assertEquals(0.2f, fake.drags.last().least)
        assertEquals(300f, fake.drags.last().extent)
    }

    /**
     * The pane keeps the size it had where the finger lifted (#596), as a moved pane is let go there: the lift carries
     * a place of its own, which the system's last move need not have had.
     */
    @Test fun aPaneKeepsTheSizeItHadWhereTheFingerLiftedAndNotWhereItsLastMoveWas() {
        show(one)
        // The rules' answers for where the finger lifts, (-60, -100) px from where it went down, and another for any other travel.
        fake.dragTo = { if (it.extent == 400f && it.travel == -60f) 0.5f else if (it.extent == 600f && it.travel == -100f) 0.4f else 0.6f }
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-30f, 0f))
            moveBy(Offset(-50f, -70f))
        }
        compose.waitForIdle()
        assertEquals(-80f, fake.drags[fake.drags.size - 2].travel)
        assertEquals(-70f, fake.drags.last().travel)
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 360.dp), box(2))
        grip(2).performTouchInput {
            // The finger lifts 20 px back and 30 px farther up than its last move said, and no move says so.
            updatePointerBy(0, Offset(20f, -30f))
            up()
        }
        compose.waitForIdle()
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, -60f, 400f, 12f, 0.4f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, -100f, 600f, 12f, 0.2f, false), fake.drags.last())
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}"""), layerOps())
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 240.dp), box(2))
    }

    /** A finger that passes the touch slop only as it lifts has dragged all the same: the size is the one where it lifted. */
    @Test fun aLiftThatIsTheFirstPastTheSlopResizesToWhereTheFingerLifted() {
        show(one)
        fake.dragTo = { if (it.extent == 400f && it.travel == -60f) 0.5f else if (it.extent == 600f && it.travel == -100f) 0.4f else 0.6f }
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-3f, 0f))
            updatePointerBy(0, Offset(-57f, -100f))
            up()
        }
        compose.waitForIdle()
        assertEquals(2, fake.drags.size)
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}"""), layerOps())
    }

    /** A lift within the touch slop of where the finger went down is no drag, wherever it is: nothing is asked and nothing sent. */
    @Test fun aLiftWithinTheSlopResizesNothing() {
        show(one)
        fake.dragTo = { 0.5f }
        grip(2).performTouchInput {
            down(center)
            updatePointerBy(0, Offset(-4f, 3f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<FakeFloatResizeRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), layerOps())
        assertEquals(whole, box(2))
    }

    /** The move's rules, which say which axes the finger has gone along, are told the touch slop in px, on each axis (#592): how far a finger that means to stay wavers. */
    @Test fun theRulesAreToldTheTouchSlop() {
        show(one)
        var slop = 0f
        grip(2).performTouchInput {
            slop = viewConfiguration.touchSlop
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(20f, 40f))
            up()
        }
        compose.waitForIdle()
        // The slop of this screen (Robolectric's is 16 dp, a device's 8 dp), and not the reach of a stop (12 dp).
        assertEquals(16f, slop)
        assertTrue(fake.drags.size >= 4)
        assertEquals(List(fake.drags.size) { slop }, moving.slops)
    }

    /** Where a dp is two px the size is the one where the finger lifted, in the screen's px, and the slop the same dp, twice the px (#596, #592). */
    @Config(qualifiers = "+xhdpi")
    @Test fun onADenseScreenTheSizeIsTheOneWhereTheFingerLiftedAndTheRulesAreToldTheSlopInPx() {
        show(one)
        // The pane area is 800 by 1200 px here.
        fake.dragTo = { if (it.extent == 800f && it.travel == -120f) 0.5f else if (it.extent == 1200f && it.travel == -200f) 0.4f else 0.6f }
        grip(2).performTouchInput {
            assertEquals(32f, viewConfiguration.touchSlop)
            down(center)
            moveBy(Offset(-60f, 0f))
            moveBy(Offset(-100f, -140f))
            updatePointerBy(0, Offset(40f, -60f))
            up()
        }
        compose.waitForIdle()
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, -120f, 800f, 24f, 0.4f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatResizeRules.Drag(0.15f, 0.7f, -200f, 1200f, 24f, 0.2f, false), fake.drags.last())
        assertEquals(List(fake.drags.size) { 32f }, moving.slops)
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.4}"""), layerOps())
    }

    /**
     * A finger drags the grip along one axis and wavers around the touch slop on the other (#592): the axis the move's
     * rules said was gone is said to them as gone for the rest of the drag, so the edge goes over once, does not go
     * back, and its stop is felt once. Their answers: across is gone at once, and the way down one px past the slop they
     * are told and at no other travel, so it is the app's memory alone that keeps it gone.
     */
    @Test fun anAxisOnceGoneIsGoneForTheRestOfTheResizeAndItsStopIsFeltOnce() {
        show(one, haptics = true)
        val none = -1
        fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()
        moving.goneAt = { travel, told -> travel == -40f || travel == -(told + 1f) }
        // The pane is 0.6 wide, which is on no stop. It is 0.35 tall, on a stop, once that axis is gone, and as tall as it was before.
        fake.dragTo = { if (it.extent == 400f) 0.6f else if (it.went) 0.35f else it.size }
        fake.stopOf = { if (it == 0.35f) 0 else null }
        forgetHaptic()
        grip(2).performTouchInput {
            assertEquals(16f, viewConfiguration.touchSlop)
            down(center)
            moveBy(Offset(-40f, -16f))
        }
        compose.waitForIdle()
        // The finger rose as far as the slop: the way down is not gone, and the pane is as tall as it was.
        assertTrue(fake.drags[fake.drags.size - 2].went)
        assertFalse(fake.drags.last().went)
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 420.dp), box(2))
        assertEquals(none, lastHaptic())
        // One px more: gone. The edge goes over, onto its stop, which is felt.
        grip(2).performTouchInput { moveBy(Offset(0f, -1f)) }
        compose.waitForIdle()
        assertEquals(Triple(false, -17f, 16f), moving.gones.last())
        assertTrue(fake.drags.last().went)
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 210.dp), box(2))
        assertEquals(feelConstant(Feel.Step, Build.VERSION.SDK_INT), lastHaptic())
        // The finger wavers a px back and forth, and comes back all the way and past it: the size stays, and nothing more is felt.
        forgetHaptic()
        for (dy in listOf(1f, -1f, 1f, -1f, 1f, 16f, 3f)) {
            grip(2).performTouchInput { moveBy(Offset(0f, dy)) }
            compose.waitForIdle()
            assertTrue(moving.gones.last().first)
            assertTrue(fake.drags.last().went)
            assertEquals(listOf(60.dp, 90.dp, 240.dp, 210.dp), box(2))
            assertEquals(none, lastHaptic())
        }
        assertEquals(listOf(false, true, true, true), moving.gones.filter { it.second == -16f }.map { it.first })
        assertEquals(listOf(false) + List(8) { true }, moving.gones.filter { it.second == -40f }.map { it.first })
        grip(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.6,"h":0.35}"""), layerOps())
        assertEquals(none, lastHaptic())
    }

    /** Each resize begins with no axis gone (#592): what the one before it went along, let go or cut short, is not this one's. */
    @Test fun aNewResizeBeginsWithNoAxisGone() {
        show(one)
        moving.goneAt = { travel, told -> travel == -40f || travel == -(told + 1f) }
        fake.dragTo = { if (it.extent == 400f) 0.6f else if (it.went) 0.35f else 0.5f }
        // A resize that goes up past the slop, and is let go.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -17f))
            up()
        }
        compose.waitForIdle()
        assertTrue(fake.drags.last().went)
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 210.dp), box(2))
        // The next one rises as far as the slop: its way down is not gone, and the rules are not told it was.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -16f))
        }
        compose.waitForIdle()
        assertEquals(Triple(false, -16f, 16f), moving.gones.last())
        assertFalse(fake.drags.last().went)
        assertEquals(listOf(60.dp, 90.dp, 240.dp, 300.dp), box(2))
        // It goes up past the slop, and a finger elsewhere cuts it short.
        grip(2).performTouchInput { moveBy(Offset(0f, -1f)) }
        compose.waitForIdle()
        assertTrue(fake.drags.last().went)
        grip(2).performTouchInput {
            down(1, Offset(100f, 200f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        // And the one after that begins with none gone as well.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -16f))
        }
        compose.waitForIdle()
        assertEquals(Triple(false, -16f, 16f), moving.gones.last())
        assertFalse(fake.drags.last().went)
        grip(2).performTouchInput { up() }
        compose.waitForIdle()
        // The way across is forgotten as the way down is. Each resize above went across; this one goes up and strays
        // across as far as the slop.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-16f, -40f))
        }
        compose.waitForIdle()
        assertEquals(listOf(Triple(false, -16f, 16f), Triple(false, -40f, 16f)), moving.gones.takeLast(2))
        assertEquals(listOf(false, true), fake.drags.takeLast(2).map { it.went })
        grip(2).performTouchInput { up() }
    }

    /**
     * A resize a finger elsewhere cuts short asks the rules nothing of where its own finger is by then (#596): the last
     * step of a drag is a lift's alone. The pane is drawn at no size of that event, and no stop is felt.
     */
    @Test fun aResizeCutShortByAFingerElsewhereAsksTheRulesNothingOfTheEventThatEndsIt() {
        show(one, haptics = true)
        val none = -1
        // The size where the finger is as the resize is cut would be on a stop, and the edge's coming onto it would be felt.
        fake.dragTo = { if (it.travel < -40f) 0.35f else 0.5f }
        fake.stopOf = { if (it == 0.35f) 0 else null }
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 300.dp), box(2))
        val asked = fake.drags.size
        val judged = moving.gones.size
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        grip(2).performTouchInput {
            // On the tiled pane, far from the grip: the grip sees its own finger alone, 5 px on.
            down(1, Offset(100f, 200f))
            moveBy(0, Offset(-5f, -5f))
        }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(judged, moving.gones.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(whole, box(2))
        grip(2).performTouchInput {
            // Nor of where it lifts, wherever that is.
            updatePointerBy(0, Offset(-30f, -30f))
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(emptyList<String>(), layerOps())
        assertEquals(whole, box(2))
    }

    /** A resize is over when something else takes its finger's move, or its lift: the rules are asked nothing of that event, and nothing is sent. */
    @Test fun aTouchSomethingElseTookEndsTheResizeWithNothingAskedAndNothingSent() {
        show(one, haptics = true)
        val none = -1
        fake.dragTo = { if (it.travel < -40f) 0.35f else 0.5f }
        fake.stopOf = { if (it == 0.35f) 0 else null }
        // A move that is taken.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
        }
        compose.waitForIdle()
        assertEquals(listOf(60.dp, 90.dp, 200.dp, 300.dp), box(2))
        var asked = fake.drags.size
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        taken = true
        grip(2).performTouchInput { moveBy(Offset(-5f, -5f)) }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(whole, box(2))
        grip(2).performTouchInput { up() }
        taken = false
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(emptyList<String>(), layerOps())
        // A lift that is taken: its place is a drop's alone.
        grip(2).performTouchInput {
            down(center)
            moveBy(Offset(-40f, -40f))
        }
        compose.waitForIdle()
        asked = fake.drags.size
        taken = true
        grip(2).performTouchInput {
            updatePointerBy(0, Offset(-30f, -30f))
            up()
        }
        taken = false
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(emptyList<String>(), layerOps())
        assertEquals(whole, box(2))
        // Before the slop a touch that is taken begins no resize either.
        grip(2).performTouchInput { down(center) }
        taken = true
        grip(2).performTouchInput {
            moveBy(Offset(-40f, -40f))
            up()
        }
        taken = false
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(emptyList<String>(), layerOps())
    }
}
