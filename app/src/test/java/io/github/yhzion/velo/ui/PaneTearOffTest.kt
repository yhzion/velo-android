package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import io.github.yhzion.velo.core.FloatingLayer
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
import org.junit.Assert.assertNull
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
 * A tiled pane is torn off its layout by a drag of its handle (#573): before the rules say it is off it only gives
 * with the finger, and a finger that lifts there sends nothing; once off, its picture is drawn at the floating size
 * where the rules of a floating pane's move put it, and on release one `float` with that place is sent. The picture
 * stays until the state has the pane floating, or until the move's wait is over. A tap, a long press, a divider's drag,
 * a floating pane's move (#567) and its resize (#571) are as before. The rules are the test's own answers
 * ([FakeFloatMoveRules]): `zig build test` holds the real ones (`native/src/rex/FloatMove.zig`).
 * The pane area is 400 by 600 px (a dp is a px here) and the panes are 4 px apart.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneTearOffTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val fake = FakeFloatMoveRules()
    private val sizing = FakeFloatResizeRules()
    private val taps = mutableListOf<String>()
    private val presses = mutableListOf<String>()
    private lateinit var view: View
    private var window by mutableStateOf(WindowInfo("w"))
    private var focus by mutableStateOf<String?>("a")
    /** As the workspace passes them: no controls while the connection is down, no handles then or while the overview is open. */
    private var linked by mutableStateOf(true)
    private var handled by mutableStateOf(true)

    private val a = LayoutNode(block = "a")
    private val b = LayoutNode(block = "b")
    /** Pane 1 (a) left of pane 2 (b): 198 px each, the gap from 198 to 202. Pane 1's handle is at (75..123, 16..48). */
    private val row = WindowInfo("w", layout = LayoutNode(dir = "row", ratio = 0.5f, first = a, second = b))
    /** Pane 1 (a) above pane 2 (b): 298 px each, the gap from 298 to 302. Pane 2's handle is at (176..224, 318..350). */
    private val column = WindowInfo("w", layout = LayoutNode(dir = "column", ratio = 0.5f, first = a, second = b))
    private fun floating(block: String, x: Float, y: Float) = FloatingLayer(block, x, y, 0.7f, 0.7f, layer = "layer:$block")
    /** What the state is once the server floated pane a at (x, y): b alone is tiled. */
    private fun floated(x: Float, y: Float) = WindowInfo("w", layout = b, floating = listOf(floating("a", x, y)))

    @Before fun forget() {
        ShadowVeloCore.commands.clear()
    }

    private fun show(
        shown: WindowInfo, direction: LayoutDirection = LayoutDirection.Ltr, controls: Boolean = true, preview: Boolean = false, haptics: Boolean = false,
        focused: String? = "a", width: Dp = 400.dp, height: Dp = 600.dp, inset: Dp = 0.dp,
    ) {
        window = shown
        linked = controls
        focus = focused
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context) }
            view = LocalView.current
            CompositionLocalProvider(LocalFloatMoveRules provides fake, LocalFloatResizeRules provides sizing, LocalLayoutDirection provides direction) {
                VeloTheme {
                    // The pane area starts [inset] from the left and twice that from the top of the window.
                    Box(Modifier.padding(start = inset, top = inset * 2).size(width, height)) {
                        WindowPanes(conn, window, focus, 4.dp, 4.dp, input, preview = preview, controls = linked, haptics = haptics,
                            handles = if (handled) PaneHandles(onTap = { taps += it }, onLongPress = { block, _ -> presses += block }, onMoveToTab = {}) else null,
                            returning = emptySet(), focusMark = { 1f }, onFinger = {}, onFocus = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun handle(pane: Int) = compose.onNodeWithContentDescription("Move Pane $pane")
    private fun ops(op: String) = ShadowVeloCore.commands.filter { "\"op\":\"$op\"" in it }
    /** Every command sent but the settings a connection tells its core as it starts. */
    private fun sent() = ShadowVeloCore.commands.filter { "\"op\":\"setting\"" !in it }
    private fun floats() = ops("float")
    /** Where a pane's card starts, in px of the pane area. */
    private fun paneAt(pane: Int): Pair<Dp, Dp> = compose.onNodeWithTag("pane-$pane").getUnclippedBoundsInRoot().let { it.left to it.top }
    /** How many pictures of torn-off panes are drawn, and how many tiled places are dimmed under one. */
    private fun torn() = compose.onAllNodesWithTag("torn-pane").fetchSemanticsNodes().size
    private fun dimmed() = compose.onAllNodesWithTag("torn-from", useUnmergedTree = true).fetchSemanticsNodes().size
    /** The picture's box as its left, top, width and height, in px of the pane area. */
    private fun tornBox(): List<Dp> = compose.onNodeWithTag("torn-pane").getUnclippedBoundsInRoot().let { listOf(it.left, it.top, it.width, it.height) }

    /** The rules: a pane is off once the finger is more than 40 px away, floats at half the area each way, and is put at (x, y) whatever the finger does. */
    private fun tearsTo(x: Float, y: Float) {
        fake.tornAt = { dx, dy -> Offset(dx, dy).getDistance() > 40f }
        fake.floatedSize = 0.5f
        fake.dragTo = { if (it.extent == 400f) x else y }
    }

    private fun outwait() {
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
    }

    /** Pane 1's handle is pulled past the threshold and let go. */
    private fun tearOffAndLetGo() {
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
            up()
        }
        compose.waitForIdle()
    }

    @Test fun beforeTheThresholdThePaneGivesWithTheFingerAndLettingGoSendsNothing() {
        show(row)
        fake.giveOf = { it / 4 }
        assertEquals(0.dp to 0.dp, paneAt(1))
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(4f, 8f))
        }
        compose.waitForIdle()
        // The rules were asked whether the pane is off, with how far the finger is and the screen's density, and then how
        // far it gives on each axis: the finger's way on that axis, on the other, and the gap as the most.
        assertEquals(listOf<Any>(false, 28f, 8f, 1f), fake.torns.last())
        assertEquals(listOf(Triple(28f, 8f, 4f), Triple(8f, 28f, 4f)), fake.gives.takeLast(2))
        // The pane's card is drawn that far from its place, at its own size: nothing of the layout changed.
        assertEquals(7.dp to 2.dp, paneAt(1))
        assertEquals(198.dp, compose.onNodeWithTag("pane-1").getUnclippedBoundsInRoot().width)
        assertEquals(202.dp to 0.dp, paneAt(2))
        assertEquals(0, torn())
        assertEquals(0, dimmed())
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        // Let go there: the pane is back, and nothing came of it. No tap and no long press either.
        assertEquals(0.dp to 0.dp, paneAt(1))
        assertEquals(emptyList<String>(), sent())
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        // A move's rules were not asked: the pane never came off.
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        outwait()
        assertEquals(0.dp to 0.dp, paneAt(1))
    }

    @Test fun pastTheThresholdThePaneIsDrawnAtTheFloatingSizeWhereTheMovesRulesPutItAndOneFloatIsSentOnRelease() {
        show(row)
        tearsTo(0.25f, 0.3f)
        fake.giveOf = { it / 4 }
        fake.underOf = { if (it.extent == 400f) 0.1f else 0.2f }
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
        }
        compose.waitForIdle()
        assertEquals(6.dp to 0.dp, paneAt(1))
        handle(1).performTouchInput { moveBy(Offset(18f, 20f)) }
        compose.waitForIdle()
        // Where the box starts under the finger: the finger went down at the middle of the handle, which is (99, 32) in
        // the pane area. The box is held at the middle of its width, and 32 px below its top (the handle's 16 and the 16
        // down to its middle).
        assertEquals(FakeFloatMoveRules.Under(99f, 400f, 0.5f, 0.5f, 0f, false), fake.unders[fake.unders.size - 2])
        assertEquals(FakeFloatMoveRules.Under(32f, 600f, 0.5f, 0f, 32f, false), fake.unders.last())
        // From there it is a floating pane's move: its rules, with that origin, the floating size, the finger's whole way,
        // the pane area and the move's reach.
        assertEquals(FakeFloatMoveRules.Drag(0.1f, 0.5f, 42f, 400f, 12f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.2f, 0.5f, 20f, 600f, 12f, false), fake.drags.last())
        // The picture is drawn at the floating size where they put it, over the layout, which is as it was: the pane's
        // place is dimmed and no longer gives, and the pane beside it has not grown.
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
        assertEquals(1, dimmed())
        assertEquals(0.dp to 0.dp, paneAt(1))
        assertEquals(198.dp, compose.onNodeWithTag("pane-1").getUnclippedBoundsInRoot().width)
        assertEquals(202.dp to 0.dp, paneAt(2))
        // Nothing is sent while the finger is down.
        assertEquals(emptyList<String>(), sent())
        // It follows on as the rules say, back under the threshold too: once off, the pane stays off.
        fake.dragTo = { if (it.extent == 400f) 0.5f else 0.5f }
        handle(1).performTouchInput { moveBy(Offset(-25f, -18f)) }
        compose.waitForIdle()
        assertEquals(listOf<Any>(true, 17f, 2f, 1f), fake.torns.last())
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 300.dp), tornBox())
        fake.dragTo = { if (it.extent == 400f) 0.25f else 0.3f }
        handle(1).performTouchInput {
            moveBy(Offset(1f, 0f))
            up()
        }
        compose.waitForIdle()
        // One request, with the place. Neither a tap nor a long press came of it.
        assertEquals(listOf("""{"op":"float","block":"a","x":0.25,"y":0.3}"""), sent())
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        // The picture stays there while the state still has the pane tiled.
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
        assertEquals(1, dimmed())
    }

    @Test fun thePictureStaysUntilTheStateHasThePaneFloatingAndThePaneGoesBackWhenTheServerRefused() {
        show(row)
        tearsTo(0.25f, 0.3f)
        tearOffAndLetGo()
        assertEquals(1, floats().size)
        assertEquals(1, torn())
        // No state came: the server refused it, and the pane is at its tiled place alone again.
        outwait()
        assertEquals(0, torn())
        assertEquals(0, dimmed())
        assertEquals(0.dp to 0.dp, paneAt(1))

        // Again, and now the state has the pane floating (where the core fitted it): the state's pane is drawn, and at
        // once, well within the wait, the picture is gone.
        tearOffAndLetGo()
        assertEquals(2, floats().size)
        assertEquals(1, torn())
        compose.runOnIdle { window = floated(0.25f, 0.3f) }
        compose.waitForIdle()
        assertEquals(0, torn())
        // Pane b is pane 1 now, the tab's whole layout, and the floating pane a is pane 2, at the state's box.
        assertEquals(0.dp to 0.dp, paneAt(1))
        assertEquals(100.dp to 180.dp, paneAt(2))
        outwait()
        assertEquals(100.dp to 180.dp, paneAt(2))
        assertEquals(2, floats().size)
    }

    /** The handles go, as when the connection is down (not [up]: the controls too) or the overview is open, and come back. */
    private fun handlesGoAndComeBack(up: Boolean, between: () -> Unit) {
        compose.runOnIdle {
            linked = up
            handled = false
        }
        compose.waitForIdle()
        between()
        compose.runOnIdle {
            linked = true
            handled = true
        }
        compose.waitForIdle()
    }

    @Test fun aTearSentAsTheConnectionWentDownIsNotKeptByThisDeviceAlone() {
        show(row)
        tearsTo(0.25f, 0.3f)
        tearOffAndLetGo()
        assertEquals(1, torn())
        // The request was lost: the connection went down within the wait. The picture is still drawn, with no handle.
        handlesGoAndComeBack(up = false) {
            assertEquals(1, torn())
            outwait()
            // The wait ran out though the handle that sent the tear was gone.
            assertEquals(0, torn())
        }
        assertEquals(0, torn())
        assertEquals(0, dimmed())
    }

    @Test fun aTearSentBeforeTheOverviewOpenedEndsWithItsWaitToo() {
        show(row)
        tearsTo(0.25f, 0.3f)
        tearOffAndLetGo()
        handlesGoAndComeBack(up = true) { outwait() }
        assertEquals(0, torn())
        assertEquals(0, dimmed())
    }

    /** The wait is of the tears it times: the tears of another tab are other ones, and they are timed too. */
    @Test fun aTearSentOnAnotherTabOfTheSameAreaStillWaitsOut() {
        show(row)
        tearsTo(0.25f, 0.3f)
        tearOffAndLetGo()
        assertEquals(1, torn())
        // Another tab is shown in the same pane area: the first tab's picture is not this tab's.
        compose.runOnIdle { window = row.copy(id = "w2") }
        compose.waitForIdle()
        assertEquals(0, torn())
        tearOffAndLetGo()
        assertEquals(1, torn())
        outwait()
        assertEquals(0, torn())
    }

    @Test fun untilTheTearSentIsAnsweredThePanesPlaceAndItsPictureTakeNoTouch() {
        show(row)
        // The picture is put over pane 2's handle: its box is 200..400 by 0..300 px.
        tearsTo(0.5f, 0f)
        tearOffAndLetGo()
        assertEquals(1, floats().size)
        assertEquals(listOf(200.dp, 0.dp, 200.dp, 300.dp), tornBox())
        // The request is on the way. A second pull of the pane's handle, at its dimmed place, tears nothing off again:
        // the server would refuse a pane that floats already.
        tearOffAndLetGo()
        assertEquals(1, floats().size)
        assertEquals(listOf(200.dp, 0.dp, 200.dp, 300.dp), tornBox())
        // Nor does a tap or a long press of it open anything.
        handle(1).performTouchInput { click() }
        handle(1).performTouchInput { longClick() }
        compose.waitForIdle()
        // And the picture is no pane yet: it has no handle to move it by, and what it covers is not touched through it.
        handle(2).performTouchInput { click() }
        compose.onNodeWithTag("torn-pane").performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        assertEquals(listOf("""{"op":"float","block":"a","x":0.5,"y":0.0}"""), sent())
        // The server refused it: the pane is at its tiled place alone, and its handle is its own again.
        outwait()
        assertEquals(0, torn())
        handle(2).performTouchInput { click() }
        handle(1).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("b", "a"), taps)
        tearOffAndLetGo()
        assertEquals(2, floats().size)
    }

    @Test fun aLaterTearOfThePaneIsNotEndedByAnEarlierOnesWait() {
        show(row)
        tearsTo(0.25f, 0.3f)
        tearOffAndLetGo()
        // The state has the pane floating, and at once another client puts it back beside pane b: the first tear was
        // answered, well within its wait.
        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle { window = floated(0.25f, 0.3f) }
        compose.waitForIdle()
        compose.runOnIdle { window = row }
        compose.waitForIdle()
        assertEquals(0, torn())
        // The pane is torn off again, to another place, and held while the first wait runs out.
        tearsTo(0.5f, 0.5f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 300.dp), tornBox())
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        // The picture is the second pull's, and stays.
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 300.dp), tornBox())
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(2, floats().size)
        // And the second has its own whole wait.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs - 200)
        compose.waitForIdle()
        assertEquals(1, torn())
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertEquals(0, torn())
    }

    @Test fun aPaneThatLeavesTheLayoutMidPullIsNotTornAndNothingIsSent() {
        show(row)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(1, torn())
        // Another client floats the pane meanwhile: the state's floating pane is drawn, and the pull is over.
        compose.runOnIdle { window = floated(0.15f, 0.15f) }
        compose.waitForIdle()
        assertEquals(0, torn())
        assertEquals(60.dp to 90.dp, paneAt(2))
        assertEquals(emptyList<String>(), floats())
    }

    @Test fun aHandleThatGoesMidPullSendsNothingAndKeepsNoPicture() {
        show(row)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(1, torn())
        handlesGoAndComeBack(up = false) {}
        assertEquals(0, torn())
        assertEquals(0, dimmed())
        assertEquals(emptyList<String>(), floats())
    }

    @Test fun aSecondFingerEndsThePullWithNothingSent() {
        show(row)
        tearsTo(0.25f, 0.3f)
        fake.giveOf = { it / 4 }
        // Before the pane is off.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
        }
        compose.waitForIdle()
        assertEquals(6.dp to 0.dp, paneAt(1))
        handle(1).performTouchInput {
            // On the pane beside it, far from the handle.
            down(1, Offset(200f, 300f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(0.dp to 0.dp, paneAt(1))
        assertEquals(emptyList<String>(), floats())
        // And once it is off.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(1, torn())
        handle(1).performTouchInput {
            down(1, Offset(200f, 300f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(0, torn())
        assertEquals(0, dimmed())
        assertEquals(emptyList<String>(), floats())
    }

    @Test fun aTapAndALongPressOfTheHandleAreAsBefore() {
        show(row)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("a"), taps)
        assertEquals(emptyList<String>(), presses)
        handle(2).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf("a"), taps)
        assertEquals(listOf("b"), presses)
        // A finger that moves after the long press is the caller's (the move to another tab): it tears nothing off.
        handle(1).performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(60f, 60f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("b", "a"), presses)
        assertEquals(emptyList<List<Any>>(), fake.torns)
        assertEquals(0, torn())
        assertEquals(emptyList<String>(), floats())
        // And a screen reader has the menu's Float as before: the handle offers it no action more, and says no place.
        val actions = handle(1).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf("Move Pane to Tab…"), actions.map { it.label })
        assertNull(handle(1).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test fun aDragOfADividerResizesItsSplitAndTearsNothingOff() {
        show(row)
        tearsTo(0.25f, 0.3f)
        // The divider of the two panes is at 198..202; its touch band reaches 14 px into each.
        compose.onNodeWithTag("pane-1").performTouchInput {
            down(Offset(200f, 300f))
            moveBy(Offset(-30f, 0f))
            moveBy(Offset(-30f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, ops("resizePane").size)
        assertEquals(emptyList<String>(), floats())
        assertEquals(emptyList<List<Any>>(), fake.torns)
        assertEquals(0, torn())
    }

    @Test fun theHandleUnderADividerTearsItsPaneOffAndTheDividerAboveItKeepsItsDrag() {
        show(column)
        tearsTo(0.25f, 0.3f)
        // Pane 2's handle starts 16 px under its top edge (302), and the divider's band ends at 316: no touch is shared.
        // A pull of the handle up across the divider tears the pane off and resizes nothing.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(0f, -24f))
            moveBy(Offset(0f, -30f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"float","block":"b","x":0.25,"y":0.3}"""), sent())
        outwait()
        ShadowVeloCore.commands.clear()
        fake.torns.clear()
        // A drag from the divider's band down over the handle resizes the split and tears nothing off.
        compose.onNodeWithTag("pane-2").performTouchInput {
            down(Offset(200f, 12f))
            moveBy(Offset(0f, 15f))
            moveBy(Offset(0f, 25f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, ops("resizePane").size)
        assertEquals(emptyList<String>(), floats())
        assertEquals(emptyList<List<Any>>(), fake.torns)
    }

    @Test fun aFloatingPanesMoveAndResizeAreAsBeforeBesideATiledPaneThatTearsOff() {
        // Pane 2 (f) floats over the two tiled panes and takes the keys: its handle moves it and its grip resizes it.
        show(row.copy(floating = listOf(floating("f", 0.15f, 0.15f))), focused = "f")
        tearsTo(0.05f, 0.25f)
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.05,"y":0.25}"""), sent())
        // The move asked nothing of the tear-off's rules, and drew no picture.
        assertEquals(emptyList<List<Any>>(), fake.torns)
        assertEquals(emptyList<FakeFloatMoveRules.Under>(), fake.unders)
        assertEquals(0, torn())
        compose.runOnIdle { window = row.copy(floating = listOf(floating("f", 0.05f, 0.25f))) }
        compose.waitForIdle()
        ShadowVeloCore.commands.clear()
        sizing.dragTo = { 0.5f }
        compose.onNodeWithContentDescription("Resize Pane 3").performTouchInput {
            down(center)
            moveBy(Offset(-30f, -30f))
            moveBy(Offset(-30f, -30f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"resizeLayer","layer":"layer:f","w":0.5,"h":0.5}"""), sent())
        assertEquals(emptyList<List<Any>>(), fake.torns)
        assertEquals(0, torn())
    }

    @Test fun theTearOffIsOfferedWhereTheMenuOffersFloat() {
        // The rule beside the menu's: a pane that is not floating, while the connection takes commands.
        for (floating in listOf(false, true)) for (connected in listOf(false, true)) {
            val menu = paneMenu(floating, zoomed = false, paneCount = 2, connected = connected).firstOrNull { it.action == PaneAction.Float }
            assertEquals("floating $floating, connected $connected", menu?.enabled == true, offersTearOff(floating, zoomed = false, preview = false, controls = connected))
        }
        // And never on a zoomed pane or a preview, which the menu's rule does not say.
        assertTrue(!offersTearOff(floating = false, zoomed = true, preview = false, controls = true))
        assertTrue(!offersTearOff(floating = false, zoomed = false, preview = true, controls = true))
    }

    /** A drag of a pane's handle, past where the rules tear a pane off. */
    private fun pull(pane: Int) {
        handle(pane).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
            up()
        }
        compose.waitForIdle()
    }

    @Test fun noTearOffOfAZoomedPaneOrWhileTheConnectionIsDown() {
        tearsTo(0.25f, 0.3f)
        fake.giveOf = { it / 4 }
        // A zoomed pane fills the tab: its handle has its tap and its long press, and a drag of it means nothing.
        show(row.copy(zoomed = "a"))
        pull(1)
        assertEquals(emptyList<List<Any>>(), fake.torns)
        assertEquals(emptyList<String>(), sent())
        assertEquals(0, torn())
    }

    @Test fun noTearOffWhileThePanesDrawNoControls() {
        tearsTo(0.25f, 0.3f)
        // The connection is down: a float is a command to a core that is down. The workspace still passes the handles here.
        show(row, controls = false)
        pull(1)
        assertEquals(emptyList<List<Any>>(), fake.torns)
        assertEquals(emptyList<String>(), sent())
        assertEquals(0, torn())
        // With the controls back, the same drag tears the pane off.
        compose.runOnIdle { linked = true }
        compose.waitForIdle()
        pull(1)
        assertEquals(1, floats().size)
    }

    @Test fun aPreviewDrawsNoPictureAndTearsNothingOff() {
        tearsTo(0.25f, 0.3f)
        show(row, preview = true)
        assertEquals(0, compose.onAllNodesWithTag("pane-1").fetchSemanticsNodes().size)
        assertEquals(0, torn())
        assertEquals(emptyList<List<Any>>(), fake.torns)
    }

    @Test fun rightToLeftMirrorsTheWayAcrossAndNotTheWayDown() {
        // Right to left, pane 1 is at the right: its handle's middle is at 301 px from the left.
        show(row, direction = LayoutDirection.Rtl)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(FakeFloatMoveRules.Under(301f, 400f, 0.5f, 0.5f, 0f, true), fake.unders[fake.unders.size - 2])
        assertEquals(FakeFloatMoveRules.Under(32f, 600f, 0.5f, 0f, 32f, false), fake.unders.last())
        assertEquals(true, fake.drags[fake.drags.size - 2].mirrored)
        assertEquals(false, fake.drags.last().mirrored)
        // The box starts 0.25 from the right: 400 - 100 - 200.
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
        handle(1).performTouchInput { up() }
    }

    @Test fun theFingersPlaceIsCountedInThePaneAreaNotInTheWindow() {
        // The pane area starts at (10, 20) of the window, as it does beside the rail and under the status bar.
        show(row, inset = 10.dp, width = 380.dp, height = 560.dp)
        tearsTo(0.25f, 0.25f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        // Pane 1 is 188 px wide: its handle's middle is 94 px into the area, and 32 px down, wherever the area is.
        assertEquals(FakeFloatMoveRules.Under(94f, 380f, 0.5f, 0.5f, 0f, false), fake.unders[fake.unders.size - 2])
        assertEquals(FakeFloatMoveRules.Under(32f, 560f, 0.5f, 0f, 32f, false), fake.unders.last())
        // The box is a share of the area, drawn in it: 95 and 140 px into it, 190 by 280.
        assertEquals(listOf(105.dp, 160.dp, 190.dp, 280.dp), tornBox())
        handle(1).performTouchInput { up() }
    }

    @Test fun aBoxAtTheFarEndIsKeptOnTheAreaToThePx() {
        // 399 by 601 px: half of each rounds up, for the box's size and for its start alike.
        show(row, width = 399.dp, height = 601.dp)
        tearsTo(0.5f, 0.5f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(listOf(199.dp, 300.dp, 200.dp, 301.dp), tornBox())
        handle(1).performTouchInput { up() }
    }

    @Test fun aZoomByAnotherClientWhileTheTearWaitsEndsThePictureAtOnce() {
        show(row)
        tearsTo(0.25f, 0.3f)
        tearOffAndLetGo()
        assertEquals(1, torn())
        // A zoomed tab lays no tiled pane out: the picture does not stay over it for the wait, taking its touches.
        compose.runOnIdle { window = row.copy(zoomed = "b") }
        compose.waitForIdle()
        assertEquals(0, torn())
    }

    @Test fun rightToLeftThePaneGivesTheWayTheFingerGoesOnTheScreen() {
        show(row, direction = LayoutDirection.Rtl)
        fake.giveOf = { it / 4 }
        val start = paneAt(1)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(4f, 8f))
        }
        compose.waitForIdle()
        // 28 px to the right and 8 px down: a quarter of each, to the right as the finger went and not mirrored.
        assertEquals(start.first + 7.dp to start.second + 2.dp, paneAt(1))
        handle(1).performTouchInput { up() }
    }

    @Test fun thePictureLiesOverAFloatingPaneAndATouchOnItDoesNotReachThatPanesHandle() {
        show(row.copy(floating = listOf(floating("f", 0.15f, 0.15f))))
        // The floating pane's box is 60..340 by 90..510: its handle's middle is at (200, 122), and a tap there is its own.
        compose.onRoot().performTouchInput { click(Offset(200f, 122f)) }
        compose.waitForIdle()
        assertEquals(listOf("f"), taps)
        taps.clear()
        tearsTo(0.25f, 0.1f)
        tearOffAndLetGo()
        // The picture's box is 100..300 by 60..360, over that handle.
        assertEquals(listOf(100.dp, 60.dp, 200.dp, 300.dp), tornBox())
        compose.onRoot().performTouchInput { click(Offset(200f, 122f)) }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), taps)
    }

    @Test fun aDividerBesideAPaneWhoseTearWaitsTakesNoDragUntilTheWaitIsOver() {
        show(row)
        tearsTo(0.5f, 0.5f)
        fun dividers() = compose.onAllNodesWithContentDescription("Resize panes left and right").fetchSemanticsNodes().size
        // The divider's band is 184..216: at (190, 500) it lies over pane 1, left of the picture's box (200..400 by 300..600).
        fun dragTheDivider() {
            compose.onRoot().performTouchInput {
                down(Offset(190f, 500f))
                moveBy(Offset(-30f, 0f))
                moveBy(Offset(-30f, 0f))
                up()
            }
            compose.waitForIdle()
        }
        assertEquals(1, dividers())
        tearOffAndLetGo()
        assertEquals(1, torn())
        // The server may have floated the pane by now, and refuses a resize of two panes of different layers: none is sent,
        // by a finger or by a screen reader.
        assertEquals(0, dividers())
        dragTheDivider()
        assertEquals(emptyList<String>(), ops("resizePane"))
        assertEquals(1, floats().size)
        // Refused or never answered, the pane is tiled as it was: its divider drags again.
        outwait()
        assertEquals(0, torn())
        assertEquals(1, dividers())
        dragTheDivider()
        assertEquals(1, ops("resizePane").size)
    }

    @Test fun theDividerBeforeAPaneWhoseTearWaitsTakesNoDragEither() {
        show(row)
        tearsTo(0.5f, 0.5f)
        // Pane 2, after the divider, is let go off its layout.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, floats().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Resize panes left and right").fetchSemanticsNodes().size)
        // Its band at (190, 100) lies over pane 1, which is as it was, clear of the picture's box (200..400 by 300..600).
        compose.onRoot().performTouchInput {
            down(Offset(190f, 100f))
            moveBy(Offset(-30f, 0f))
            moveBy(Offset(-30f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), ops("resizePane"))
    }

    /** The overview opens while a tear waits (#597): the handles go, and the divider beside the pane still stays away. */
    @Test fun aDividerBesideAPaneWhoseTearWaitsStaysAwayWhenTheHandlesGo() {
        show(row)
        tearsTo(0.5f, 0.5f)
        fun dividers() = compose.onAllNodesWithContentDescription("Resize panes left and right").fetchSemanticsNodes().size
        tearOffAndLetGo()
        assertEquals(1, torn())
        assertEquals(0, dividers())
        // The overview takes the handles and leaves the controls.
        handled = false
        compose.waitForIdle()
        assertEquals(1, torn())
        assertEquals(0, dividers())
        // The wait is the pane area's: over, the divider is back.
        outwait()
        assertEquals(0, torn())
        assertEquals(1, dividers())
    }

    /** A pull that is not off its layout yet hides no divider (#597): the pane only gives, and may still go back. */
    @Test fun beforeThePaneIsOffItsLayoutTheDividerBesideItStays() {
        show(row)
        fake.tornAt = { _, _ -> false }
        fun dividers() = compose.onAllNodesWithContentDescription("Resize panes left and right").fetchSemanticsNodes().size
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
        }
        compose.waitForIdle()
        assertEquals(1, dividers())
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, dividers())
        assertEquals(emptyList<String>(), floats())
    }

    /**
     * In a nested split only the dividers that name the torn pane go (#597): of pane 1 beside a column of panes 2 and 3,
     * pane 3's tear hides the divider of the column and leaves the outer one, between panes 1 and 2. That one's band
     * reaches over pane 3's dimmed place and still takes a drag there: the server takes that resize, of two tiled panes.
     */
    @Test fun inANestedSplitTheDividerThatDoesNotNameTheTornPaneStillDragsOverItsDimmedPlace() {
        val c = LayoutNode(block = "c")
        show(WindowInfo("w", layout = LayoutNode(dir = "row", ratio = 0.5f, first = a, second = LayoutNode(dir = "column", ratio = 0.5f, first = b, second = c))))
        tearsTo(0f, 0f)
        fun across() = compose.onAllNodesWithContentDescription("Resize panes left and right").fetchSemanticsNodes().size
        fun upDown() = compose.onAllNodesWithContentDescription("Resize panes above and below").fetchSemanticsNodes().size
        assertEquals(1 to 1, across() to upDown())
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, floats().size)
        assertEquals(1, dimmed())
        assertEquals(1 to 0, across() to upDown())
        // The outer band (184..216) lies over pane 3's place (202..400 by 302..600).
        compose.onRoot().performTouchInput {
            down(Offset(208f, 560f))
            moveBy(Offset(30f, 0f))
            moveBy(Offset(30f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, ops("resizePane").size)
        assertTrue("\"before\":\"a\"" in ops("resizePane")[0] && "\"after\":\"b\"" in ops("resizePane")[0])
    }

    /** On a screen of 2 px a dp the rules are asked in its px: the pane area is 800 by 1200 px. */
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    @Test fun theRulesAreAskedInThePxOfTheScreen() {
        show(row)
        fake.tornAt = { dx, dy -> Offset(dx, dy).getDistance() > 60f }
        fake.floatedSize = 0.5f
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
        }
        compose.waitForIdle()
        // Not off yet: the density is 2, and the panes' gap of 4 dp is 8 px.
        assertEquals(listOf<Any>(false, 40f, 0f, 2f), fake.torns.last())
        assertEquals(8f, fake.gives.last().third)
        handle(1).performTouchInput { moveBy(Offset(30f, 20f)) }
        compose.waitForIdle()
        // Off: the handle's middle is 64 px under the pane's top (16 dp and half of 32 dp), and a place's reach of 12 dp is 24 px.
        assertEquals(64f, fake.unders.last().finger)
        assertEquals(64f, fake.unders.last().inset)
        assertEquals(24f, fake.drags.last().reach)
        handle(1).performTouchInput { up() }
    }

    private val none = -1
    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    @Test fun comingOffIsFeltOnceAsAThresholdAndAPlaceAsAStepAsAMovesIs() {
        show(row, haptics = true)
        tearsTo(0.2f, 0.3f)
        // 0.25 is a place (the middle of the way across) and 0.2 is none.
        fake.placeOf = { if (it == 0.25f) 1 else null }
        forgetHaptic()
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
        }
        compose.waitForIdle()
        // A pull that has not torn the pane off is not felt.
        assertEquals(none, lastHaptic())
        handle(1).performTouchInput { moveBy(Offset(18f, 20f)) }
        compose.waitForIdle()
        assertEquals(feelConstant(Feel.ThresholdOn, Build.VERSION.SDK_INT), lastHaptic())
        // Once: the pane stays off, and where it is now is no place.
        forgetHaptic()
        handle(1).performTouchInput { moveBy(Offset(3f, 0f)) }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        // Onto a place: a step, as a floating pane's move feels it, and once.
        fake.dragTo = { if (it.extent == 400f) 0.25f else 0.3f }
        handle(1).performTouchInput { moveBy(Offset(3f, 0f)) }
        compose.waitForIdle()
        assertEquals(feelConstant(Feel.Step, Build.VERSION.SDK_INT), lastHaptic())
        forgetHaptic()
        handle(1).performTouchInput { moveBy(Offset(3f, 0f)) }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        // Let go: the request is not felt, as a move's is not.
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        assertEquals(1, floats().size)
    }

    @Test fun aPaneThatComesOffOnAPlaceIsFeltAsTheThresholdAlone() {
        show(row, haptics = true)
        tearsTo(0.25f, 0.3f)
        fake.placeOf = { if (it == 0.25f) 1 else null }
        forgetHaptic()
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(feelConstant(Feel.ThresholdOn, Build.VERSION.SDK_INT), lastHaptic())
        // It is on that place still: nothing more to feel.
        forgetHaptic()
        handle(1).performTouchInput { moveBy(Offset(3f, 0f)) }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        handle(1).performTouchInput { up() }
    }

    @Test fun aTornPaneCutShortIsFeltGoingBackAndAPullCutShortIsNot() {
        show(row, haptics = true)
        tearsTo(0.25f, 0.3f)
        // Not off yet: a second finger ends the pull, and nothing was crossed either way.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
        }
        compose.waitForIdle()
        forgetHaptic()
        handle(1).performTouchInput {
            down(1, Offset(200f, 300f))
            moveBy(0, Offset(2f, 2f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        // Off, and cut short: the pane goes back across the threshold.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        forgetHaptic()
        handle(1).performTouchInput {
            down(1, Offset(200f, 300f))
            moveBy(0, Offset(2f, 2f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(feelConstant(Feel.ThresholdOff, Build.VERSION.SDK_INT), lastHaptic())
    }

    /** Pane 1 is off its layout with the finger still on it, and what was felt so far is forgotten. */
    private fun tornAndHeld() {
        show(row, haptics = true)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(1, torn())
        forgetHaptic()
    }

    @Test fun aTornPaneAnotherClientFloatsMidPullIsNotFeltGoingBack() {
        tornAndHeld()
        // It goes back nowhere: it floats where the state has it.
        compose.runOnIdle { window = floated(0.15f, 0.15f) }
        compose.waitForIdle()
        assertEquals(0, torn())
        assertEquals(none, lastHaptic())
    }

    @Test fun aTornPaneAnotherClientClosesMidPullIsNotFeltGoingBack() {
        tornAndHeld()
        compose.runOnIdle { window = WindowInfo("w", layout = b) }
        compose.waitForIdle()
        assertEquals(0, torn())
        assertEquals(none, lastHaptic())
    }

    @Test fun hapticsOffFeelsNothing() {
        show(row, haptics = false)
        tearsTo(0.25f, 0.3f)
        fake.placeOf = { 1 }
        forgetHaptic()
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
            moveBy(Offset(3f, 0f))
        }
        compose.waitForIdle()
        assertEquals(1, torn())
        assertEquals(none, lastHaptic())
        handle(1).performTouchInput {
            down(1, Offset(200f, 300f))
            moveBy(0, Offset(2f, 2f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
    }

    @Test fun theKeyboardComingUpMidPullKeepsThePaneOnTheAreaByTheAreaAsItIsThen() {
        var height by mutableStateOf(600.dp)
        window = row
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context) }
            view = LocalView.current
            CompositionLocalProvider(LocalFloatMoveRules provides fake, LocalFloatResizeRules provides sizing) {
                VeloTheme {
                    Box(Modifier.size(400.dp, height)) {
                        WindowPanes(conn, window, "a", 4.dp, 4.dp, input, preview = false, controls = true, haptics = false,
                            handles = PaneHandles(onTap = { taps += it }, onLongPress = { block, _ -> presses += block }, onMoveToTab = {}),
                            returning = emptySet(), focusMark = { 1f }, onFinger = {}, onFocus = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
        // The keyboard comes up: the pane area is 300 px high now, and the box is its share of that at once.
        compose.runOnIdle { height = 300.dp }
        compose.waitForIdle()
        assertEquals(listOf(100.dp, 90.dp, 200.dp, 150.dp), tornBox())
        // The next move asks the rules with the area as it is now.
        handle(1).performTouchInput { moveBy(Offset(1f, 0f)) }
        compose.waitForIdle()
        assertEquals(300f, fake.drags.last().extent)
        assertEquals(FakeFloatMoveRules.Under(32f, 300f, 0.5f, 0f, 32f, false), fake.unders.last())
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, floats().size)
    }

    /**
     * A pane torn off is floated where the finger lifted (#596), as a moved pane is let go there: the lift carries a
     * place of its own, which the system's last move need not have had.
     */
    @Test fun aTornPaneIsFloatedWhereTheFingerLiftedAndNotWhereItsLastMoveWas() {
        show(row)
        fake.tornAt = { dx, dy -> Offset(dx, dy).getDistance() > 40f }
        fake.floatedSize = 0.5f
        fake.underOf = { if (it.extent == 400f) 0.1f else 0.2f }
        // The rules' answers for where the finger lifts, (30, 60) px from where it went down, and another for any other travel.
        fake.dragTo = { if (it.extent == 400f && it.travel == 30f) 0.25f else if (it.extent == 600f && it.travel == 60f) 0.3f else 0.5f }
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            moveBy(Offset(18f, 20f))
        }
        compose.waitForIdle()
        assertEquals(listOf(200.dp, 300.dp, 200.dp, 300.dp), tornBox())
        handle(1).performTouchInput {
            // The finger lifts 12 px back and 40 px farther down than its last move said, and no move says so.
            updatePointerBy(0, Offset(-12f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(FakeFloatMoveRules.Drag(0.1f, 0.5f, 30f, 400f, 12f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.2f, 0.5f, 60f, 600f, 12f, false), fake.drags.last())
        assertEquals(listOf("""{"op":"float","block":"a","x":0.25,"y":0.3}"""), sent())
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
    }

    /** A pane the lift itself takes past the threshold is off, and floats where the finger lifted: the lift is the pull's last step. */
    @Test fun aLiftPastTheThresholdTearsThePaneOffAndFloatsItThere() {
        show(row, haptics = true)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
        }
        compose.waitForIdle()
        assertEquals(0, torn())
        handle(1).performTouchInput {
            updatePointerBy(0, Offset(18f, 20f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf<Any>(false, 42f, 20f, 1f), fake.torns.last())
        assertEquals(listOf("""{"op":"float","block":"a","x":0.25,"y":0.3}"""), sent())
        assertEquals(1, torn())
        // Coming off is felt, once, as on a move.
        assertEquals(feelConstant(Feel.ThresholdOn, Build.VERSION.SDK_INT), shadowOf(view).lastHapticFeedbackPerformed())
    }

    /** A lift before the threshold, wherever it is, sends nothing: the pane is not off. */
    @Test fun aLiftBeforeTheThresholdTearsNothingOff() {
        show(row)
        tearsTo(0.25f, 0.3f)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(24f, 0f))
            updatePointerBy(0, Offset(6f, 6f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf<Any>(false, 30f, 6f, 1f), fake.torns.last())
        assertEquals(emptyList<String>(), sent())
        assertEquals(0, torn())
    }

    /**
     * The move's rules are told the touch slop in px for a torn-off pane too (#592): this screen's (Robolectric's is
     * 16 dp, a device's 8 dp), and twice the px where a dp is two.
     */
    @Test fun theMovesRulesAreToldTheTouchSlop() {
        show(row)
        tearsTo(0.25f, 0.3f)
        var slop = 0f
        handle(1).performTouchInput { slop = viewConfiguration.touchSlop }
        tearOffAndLetGo()
        assertEquals(16f, slop)
        assertTrue(fake.drags.size >= 2)
        // Each step of the pull asks which axes are gone, before the pane is off too.
        assertTrue(fake.slops.size >= fake.drags.size)
        assertEquals(setOf(slop), fake.slops.toSet())
    }

    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    @Test fun onADenseScreenTheMovesRulesAreToldTheTouchSlopInPx() {
        show(row)
        fake.tornAt = { dx, dy -> Offset(dx, dy).getDistance() > 60f }
        fake.floatedSize = 0.5f
        handle(1).performTouchInput {
            assertEquals(32f, viewConfiguration.touchSlop)
            down(center)
            moveBy(Offset(40f, 0f))
            moveBy(Offset(30f, 20f))
            updatePointerBy(0, Offset(10f, 20f))
            up()
        }
        compose.waitForIdle()
        assertEquals(80f, fake.drags[fake.drags.size - 2].travel)
        assertEquals(40f, fake.drags.last().travel)
        assertTrue(fake.slops.size >= fake.drags.size)
        assertEquals(setOf(32f), fake.slops.toSet())
    }

    /** The rules of the pulls below: a pane is off once the finger is 60 px across, floats at half the area each way, and its box starts at (0.1, 0.2) under the finger. */
    private fun tearsAcross() {
        fake.tornAt = { dx, _ -> dx >= 60f }
        fake.floatedSize = 0.5f
        fake.underOf = { if (it.extent == 400f) 0.1f else 0.2f }
        // Across is gone where the pane comes off; the way down one px past the slop the rules are told, and at no other travel.
        fake.goneAt = { travel, told -> travel >= 60f || travel == told + 1f }
        // Across the box is at 0.25, which is no place. Down it is at 0.3, a place, once that axis is gone, and where it began before.
        fake.dragTo = { if (it.extent == 400f) 0.25f else if (it.went) 0.3f else it.origin }
        fake.placeOf = { if (it == 0.3f) 2 else null }
    }

    /**
     * The axes the finger has gone along are those of the whole pull (#592): one it went along before the pane came
     * off is gone when it does, though the finger is back within the slop there by then. The box is under the finger on
     * that axis from its first frame, and does not jump there later.
     */
    @Test fun anAxisTheFingerWentAlongBeforeThePaneCameOffIsGoneWhenItDoes() {
        show(row)
        tearsAcross()
        handle(1).performTouchInput {
            assertEquals(16f, viewConfiguration.touchSlop)
            down(center)
            // Down past the slop, and back within it, before the pane is off.
            moveBy(Offset(20f, 17f))
            moveBy(Offset(0f, -7f))
        }
        compose.waitForIdle()
        assertEquals(0, torn())
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(Triple(true, 10f, 16f), fake.gones.last())
        handle(1).performTouchInput { moveBy(Offset(40f, 0f)) }
        compose.waitForIdle()
        assertEquals(1, torn())
        assertEquals(FakeFloatMoveRules.Drag(0.1f, 0.5f, 60f, 400f, 12f, false, went = true), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.2f, 0.5f, 10f, 600f, 12f, false, went = true), fake.drags.last())
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"float","block":"a","x":0.25,"y":0.3}"""), sent())
    }

    /**
     * A pane comes off with the finger sagged no farther than the slop: that axis is not gone, and the box is where it
     * began there. Then the finger wavers around the slop (#592): the box goes over once, does not go back, and its
     * place is felt once, as a floating pane's is.
     */
    @Test fun aTornPaneGoesOverOnceWhenTheFingerWaversAroundTheSlop() {
        show(row, haptics = true)
        val none = -1
        fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()
        tearsAcross()
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(20f, 16f))
            moveBy(Offset(40f, 0f))
        }
        compose.waitForIdle()
        assertEquals(1, torn())
        assertTrue(fake.drags[fake.drags.size - 2].went)
        assertEquals(FakeFloatMoveRules.Drag(0.2f, 0.5f, 16f, 600f, 12f, false, went = false), fake.drags.last())
        assertEquals(listOf(100.dp, 120.dp, 200.dp, 300.dp), tornBox())
        assertEquals(feelConstant(Feel.ThresholdOn, Build.VERSION.SDK_INT), lastHaptic())
        // One px more: gone. The box goes over, onto its place, which is felt.
        handle(1).performTouchInput { moveBy(Offset(0f, 1f)) }
        compose.waitForIdle()
        assertEquals(Triple(false, 17f, 16f), fake.gones.last())
        assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
        assertEquals(feelConstant(Feel.Step, Build.VERSION.SDK_INT), lastHaptic())
        forgetHaptic()
        for (dy in listOf(-1f, 1f, -1f, 1f, -1f, -16f, -3f)) {
            handle(1).performTouchInput { moveBy(Offset(0f, dy)) }
            compose.waitForIdle()
            assertTrue(fake.gones.last().first)
            assertTrue(fake.drags.last().went)
            assertEquals(listOf(100.dp, 180.dp, 200.dp, 300.dp), tornBox())
            assertEquals(none, lastHaptic())
        }
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"float","block":"a","x":0.25,"y":0.3}"""), sent())
    }

    /** Each pull begins with no axis gone (#592): what the one before it went along, let go before the pane was off or cut short, is not this one's. */
    @Test fun aNewPullBeginsWithNoAxisGone() {
        show(row)
        tearsAcross()
        // A pull that goes down past the slop, and is let go before the pane is off.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(20f, 17f))
            up()
        }
        compose.waitForIdle()
        assertTrue(fake.gones.last().first)
        assertEquals(emptyList<String>(), sent())
        // The next one sags as far as the slop and tears the pane off: its way down is not gone.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(20f, 16f))
            moveBy(Offset(40f, 0f))
        }
        compose.waitForIdle()
        assertEquals(Triple(false, 16f, 16f), fake.gones.last())
        assertFalse(fake.drags.last().went)
        assertEquals(listOf(100.dp, 120.dp, 200.dp, 300.dp), tornBox())
        // It goes down past the slop, and a finger elsewhere cuts it short.
        handle(1).performTouchInput { moveBy(Offset(0f, 1f)) }
        compose.waitForIdle()
        assertTrue(fake.drags.last().went)
        handle(1).performTouchInput {
            down(1, Offset(200f, 300f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(0, torn())
        // The way across is forgotten as the way down is. The pull cut short went across; this one strays across as
        // far as the slop, and is let go before the pane is off.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(16f, 17f))
        }
        compose.waitForIdle()
        assertEquals(listOf(Triple(false, 16f, 16f), Triple(false, 17f, 16f)), fake.gones.takeLast(2))
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), sent())
        // And the one after that begins with none gone as well.
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(20f, 16f))
            moveBy(Offset(40f, 0f))
        }
        compose.waitForIdle()
        assertEquals(Triple(false, 16f, 16f), fake.gones.last())
        assertFalse(fake.drags.last().went)
        handle(1).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"float","block":"a","x":0.25,"y":0.2}"""), sent())
    }
}
