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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.SceneLayer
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
 * A floating pane is moved by its handle (#567): a drag follows the finger where the rules put it and sends the place
 * on release, the place stays until the state has it, and a screen reader moves it a place at a time. A tap and a long
 * press of the handle are as before, and a tiled pane's handle moves no layer. The rules are the test's own answers
 * ([FakeFloatMoveRules]): `zig build test` holds the real ones (`native/src/rex/FloatMove.zig`).
 * The pane area is 400 by 600 px (a dp is a px here), so a fraction of it is read off at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneFloatMoveTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val fake = FakeFloatMoveRules()
    private val taps = mutableListOf<String>()
    private val presses = mutableListOf<String>()
    private lateinit var view: View
    private var window by mutableStateOf(WindowInfo("w"))
    /** As the workspace passes them: no controls while the connection is down, no handles then or while the overview is open. */
    private var linked by mutableStateOf(true)
    private var handled by mutableStateOf(true)
    /** Something above the panes takes each touch before the handle has it, as a gesture of the screen around them does. */
    private var taken = false

    private val tiled = LayoutNode(block = "a")
    private fun floating(x: Float = 0.15f, y: Float = 0.15f) = FloatingLayer("f", x, y, 0.7f, 0.7f, layer = "layer:f")
    /** One tiled pane (Pane 1) under one floating pane (Pane 2), where the server floats a pane first. */
    private val one = WindowInfo("w", layout = tiled, floating = listOf(floating()))

    @Before fun forget() {
        ShadowVeloCore.commands.clear()
    }

    private fun show(
        shown: WindowInfo, direction: LayoutDirection = LayoutDirection.Ltr, controls: Boolean = true, preview: Boolean = false, haptics: Boolean = false,
        width: Dp = 400.dp, height: Dp = 600.dp,
    ) {
        window = shown
        linked = controls
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context) }
            view = LocalView.current
            CompositionLocalProvider(LocalFloatMoveRules provides fake, LocalFloatResizeRules provides FakeFloatResizeRules(), LocalLayoutDirection provides direction) {
                VeloTheme {
                    Box(Modifier.size(width, height).pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (taken) event.changes.forEach { it.consume() }
                            }
                        }
                    }) {
                        WindowPanes(conn, window, "f", 4.dp, 4.dp, input, preview = preview, controls = linked, haptics = haptics,
                            handles = if (handled) PaneHandles(onTap = { taps += it }, onLongPress = { block, _ -> presses += block }, onMoveToTab = {}) else null,
                            returning = emptySet(), focusMark = { 1f }, onFinger = {}, onFocus = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun handle(pane: Int) = compose.onNodeWithContentDescription("Move Pane $pane")
    private fun moves() = ShadowVeloCore.commands.filter { "\"op\":\"moveLayer\"" in it }
    /** Where a pane's card starts, in px of the pane area. */
    private fun paneAt(pane: Int): Pair<Dp, Dp> = compose.onNodeWithTag("pane-$pane").getUnclippedBoundsInRoot().let { it.left to it.top }
    private fun actions(pane: Int) = handle(pane).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    private fun act(pane: Int, label: String): Boolean = compose.runOnIdle { actions(pane).single { it.label == label }.action() }

    /** The rules put the box at 0.05 across and 0.25 down, whatever the finger did. */
    private fun dragsTo(x: Float, y: Float) {
        fake.dragTo = { if (it.extent == 400f) x else y }
    }

    @Test fun aDragOfTheHandleMovesThePaneWhereTheRulesPutItAndSendsThePlaceOnRelease() {
        show(one)
        assertEquals(60.dp to 90.dp, paneAt(2))
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(20f, 40f))
        }
        compose.waitForIdle()
        // The rules were asked with the box as the state has it, how far the finger went, and the pane area.
        val reach = 12f
        assertEquals(FakeFloatMoveRules.Drag(0.15f, 0.7f, 50f, 400f, reach, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.15f, 0.7f, 40f, 600f, reach, false), fake.drags.last())
        // The pane is drawn where they put it, and nothing is sent while the finger is down.
        assertEquals(20.dp to 150.dp, paneAt(2))
        assertEquals(emptyList<String>(), moves())
        handle(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.05,"y":0.25}"""), moves())
        // Neither a tap nor a long press came of it.
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        // The place stays while the state still has the old one.
        assertEquals(20.dp to 150.dp, paneAt(2))
    }

    @Test fun thePlaceStaysUntilTheStateHasItAndGoesBackWhenTheServerRefused() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        // No state came: the server refused it, and the pane is back where the state has it.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(60.dp to 90.dp, paneAt(2))

        // Again, and now the state shows the move (to where the core fitted it): that place is drawn, and stays.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.1f, 0.2f))) }
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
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

    private fun outwait() {
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs + 100)
        compose.waitForIdle()
    }

    @Test fun aPlaceSentAsTheConnectionWentDownIsNotKeptByThisDeviceAlone() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, moves().size)
        assertEquals(20.dp to 150.dp, paneAt(2))
        // The request was lost: the connection went down within the wait, and is back with the layer where it was.
        handlesGoAndComeBack(up = false) { outwait() }
        // The wait ran out though the handle that sent the place was gone: the pane is where every client draws it.
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aPlaceSentBeforeTheOverviewOpenedDoesNotComeBackWhenAnotherClientPutsTheLayerBack() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        // The move was taken, and the overview opened within the wait.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.05f, 0.25f))) }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        handlesGoAndComeBack(up = true) { outwait() }
        // Long after, another client moves the layer back to the box this device's move left.
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aSentPlaceIsOverAsSoonAsTheStateMovesItsLayer() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        // The state shows the move, and at once, well within the wait, another client puts the layer back.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.05f, 0.25f))) }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        // The box this device's move left is the state's again, but the place it sent is not: it was answered.
        assertEquals(60.dp to 90.dp, paneAt(2))
        // The same when the layer was drawn no more meanwhile (minimized by another client, and shown again).
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        compose.runOnIdle { window = one.copy(floating = emptyList()) }
        compose.waitForIdle()
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aHandleThatLosesItsMoveMidDragSendsNothingAndKeepsNoPlace() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        handlesGoAndComeBack(up = false) {}
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aLayerThatLeavesTheTabMidDragComesBackAtTheStatesPlace() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        // Minimized or closed from another client while the finger holds it, and shown again.
        compose.runOnIdle { window = one.copy(floating = emptyList()) }
        compose.waitForIdle()
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    /** Each place that was sent has a wait of its own, which ends that place alone: the first drop's wait does not take the second's place. */
    @Test fun aLaterPlaceOutlivesTheWaitOfAnEarlierOne() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        // A second drop within the first one's wait, before any state came.
        dragsTo(0.1f, 0.2f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        // The first wait is over; the second is not.
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aFingerThatTakesTheLayerAgainWithinTheWaitKeepsIt() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        dragsTo(0.1f, 0.2f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        // The first drop's wait ends while the finger holds the layer: the finger's place stays.
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        handle(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(2, moves().size)
    }

    /** The wait is of the places it times: the places of another tab are other ones, and they are timed too. */
    @Test fun aPlaceSentOnAnotherTabOfTheSameAreaStillWaitsOut() {
        show(one)
        // The area shows another tab: its places are its own, and so is their wait.
        compose.runOnIdle { window = one.copy(id = "w2") }
        compose.waitForIdle()
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        outwait()
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun twoLayersMovedOneAfterTheOtherWaitEachOnItsOwn() {
        val g = FloatingLayer("g", 0.5f, 0.5f, 0.3f, 0.3f, layer = "layer:g")
        val two = WindowInfo("w", layout = tiled, floating = listOf(floating(), g))
        show(two)
        assertEquals(200.dp to 300.dp, paneAt(3))
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        assertEquals(20.dp to 150.dp, paneAt(3))
        // The state answers the first layer's move alone: the second's place is still its own.
        compose.runOnIdle { window = two.copy(floating = listOf(floating(0.1f, 0.2f), g)) }
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        assertEquals(20.dp to 150.dp, paneAt(3))
        // The first wait ends: nothing of the second changes.
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(3))
        // The second wait ends with no state for it: back where the state has it.
        compose.mainClock.advanceTimeBy(FloatMoveWaitMs)
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        assertEquals(200.dp to 300.dp, paneAt(3))
    }

    /** The handle is let go where the rules put the pane: at ([x], [y]). */
    private fun moveTo(x: Float, y: Float) {
        dragsTo(x, y)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
    }

    /** Two places let go one after the other: the state's answer to the first is on the way to the second, and does not end its wait (#571). */
    @Test fun theStatesAnswerToAnEarlierPlaceKeepsALaterOne() {
        show(one)
        moveTo(0.05f, 0.25f)
        moveTo(0.1f, 0.2f)
        assertEquals(40.dp to 120.dp, paneAt(2))
        // The first place as the core tidied it: a little off the Float that was sent.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.05001f, 0.24999f))) }
        compose.waitForIdle()
        assertEquals(40.dp to 120.dp, paneAt(2))
        // Another client's place is none of this device's: it is drawn at once.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.2f, 0.1f))) }
        compose.waitForIdle()
        assertEquals(80.dp to 60.dp, paneAt(2))
    }

    /** A place is on its way, and the handle is dragged back to where the state still has the pane: the last drag is the place wanted, so it is sent (#571). */
    @Test fun aDragBackToTheStatesPlaceIsSentWhileAnotherPlaceIsOnItsWay() {
        show(one)
        moveTo(0.05f, 0.25f)
        moveTo(0.15f, 0.15f)
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.05,"y":0.25}""", """{"op":"moveLayer","layer":"layer:f","x":0.15,"y":0.15}"""), moves())
        // The state's answer to the first does not draw it: the pane stays where the last drag left it.
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.05f, 0.25f))) }
        compose.waitForIdle()
        assertEquals(60.dp to 90.dp, paneAt(2))
        // The state has only the first so far: a drag to that place is the way back from the second, and is sent too.
        moveTo(0.05f, 0.25f)
        assertEquals(3, moves().size)
        // Once the state has shown all that was sent, a drag back to where it has the pane is no move.
        compose.runOnIdle { window = one }
        compose.waitForIdle()
        compose.runOnIdle { window = one.copy(floating = listOf(floating(0.05f, 0.25f))) }
        compose.waitForIdle()
        moveTo(0.05f, 0.25f)
        assertEquals(3, moves().size)
    }

    /** A place waits on the place alone: the state resizing the layer meanwhile, this device's resize answered (#571), does not end the wait. */
    @Test fun aSentPlaceStaysWhenTheStateChangesTheSizeAlone() {
        show(one)
        moveTo(0.05f, 0.25f)
        compose.runOnIdle { window = one.copy(floating = listOf(FloatingLayer("f", 0.15f, 0.15f, 0.5f, 0.4f, layer = "layer:f"))) }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
    }

    @Test fun aDragBackToWhereThePaneIsSendsNothing() {
        show(one)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertTrue(fake.drags.isNotEmpty())
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aTapAndALongPressOfTheHandleAreAsBefore() {
        show(one)
        handle(2).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("f"), taps)
        // A finger that stays within the touch slop is still a tap.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(2f, 1f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("f", "f"), taps)
        assertEquals(emptyList<String>(), presses)
        handle(2).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf("f"), presses)
        assertEquals(listOf("f", "f"), taps)
        // No drag was asked of the rules, and nothing moved.
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun aFingerThatMovesAfterTheLongPressDragsNothing() {
        show(one)
        handle(2).performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(60f, 60f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("f"), presses)
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), moves())
    }

    @Test fun aFingerThatLeavesTheHandleWithinTheSlopIsNoTapAndNoDrag() {
        show(one)
        handle(2).performTouchInput {
            assertTrue(viewConfiguration.touchSlop > 4f)
            // Down at the handle's left edge, and off it by less than the slop: as the library's tap, it is over.
            down(Offset(1f, centerY))
            moveBy(Offset(-4f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), moves())
        // The next touch is a touch of its own.
        handle(2).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("f"), taps)
    }

    @Test fun aTouchTakenFromTheHandleIsNoTapAndEndsADragWithNothingSent() {
        show(one)
        // Before the slop: the finger's lift is not the handle's tap.
        handle(2).performTouchInput { down(center) }
        taken = true
        handle(2).performTouchInput {
            moveBy(Offset(2f, 1f))
            up()
        }
        taken = false
        compose.waitForIdle()
        assertEquals(emptyList<String>(), taps)
        assertEquals(emptyList<String>(), presses)
        // Mid-drag: the drag is over, nothing is sent and the pane is back where the state has it.
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        taken = true
        handle(2).performTouchInput { moveBy(Offset(5f, 5f)) }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
        handle(2).performTouchInput { up() }
        taken = false
        compose.waitForIdle()
        assertEquals(emptyList<String>(), moves())
        assertEquals(emptyList<String>(), taps)
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    /** A drag of a tiled pane's handle is its tear-off's (#573, [PaneTearOffTest]): it asks nothing of a move, and here its rules never tear the pane off. */
    @Test fun aTiledPanesHandleMovesNoLayer() {
        show(WindowInfo("w", layout = LayoutNode(dir = "row", first = tiled, second = LayoutNode(block = "b"))))
        val before = paneAt(1)
        handle(1).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(0f, 80f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), moves())
        assertEquals(before, paneAt(1))
        // Its tap and its long press are the library's, as they were.
        handle(1).performTouchInput { click() }
        handle(1).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf("a"), taps)
        assertEquals(listOf("a"), presses)
        // And a screen reader is offered no move within the tab.
        assertEquals(listOf("Move Pane to Tab…"), actions(1).map { it.label })
        assertNull(handle(1).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test fun theHandleOverATiledDividerMovesThePaneAndNotTheDivider() {
        // The floating pane's handle is at the middle of the tab, where the divider of the two tiled panes runs under it (a 4 px gap: the second starts at 202).
        show(one.copy(layout = LayoutNode(dir = "row", ratio = 0.5f, first = tiled, second = LayoutNode(block = "b"))))
        assertEquals(202.dp, compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot().left)
        dragsTo(0.25f, 0.15f)
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 0f))
            up()
        }
        compose.waitForIdle()
        // Only the move was sent: the divider under the handle took nothing, and the tiled panes are where they were.
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.25,"y":0.15}"""), ShadowVeloCore.commands.filter { "\"op\":\"setting\"" !in it })
        assertEquals(202.dp, compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot().left)
    }

    @Test fun aSecondFingerEndsTheDragWithNothingSent() {
        show(one)
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(20.dp to 150.dp, paneAt(2))
        handle(2).performTouchInput {
            // On the tiled pane beside it, far from the handle (which is 136 px from the left now).
            down(1, Offset(-130f, 300f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    @Test fun thePanesOfOneLayerMoveTogetherByTheLayersBox() {
        val box = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        show(WindowInfo("w", layout = tiled, floating = listOf(
            FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box),
            FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box),
        )))
        assertEquals(40.dp to 120.dp, paneAt(2))
        assertEquals(200.dp to 120.dp, paneAt(3))
        dragsTo(0.2f, 0.5f)
        handle(3).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        // The rules judge the layer's box, not the pane's.
        assertEquals(FakeFloatMoveRules.Drag(0.1f, 0.8f, 40f, 400f, 12f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.2f, 0.4f, 40f, 600f, 12f, false), fake.drags.last())
        // Both panes went the layer's way: 0.1 across and 0.3 down.
        assertEquals(80.dp to 300.dp, paneAt(2))
        assertEquals(240.dp to 300.dp, paneAt(3))
        handle(3).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:s","x":0.2,"y":0.5}"""), moves())
    }

    @Test fun rightToLeftMirrorsTheWayAcrossAndNotTheWayDown() {
        show(one, direction = LayoutDirection.Rtl)
        // The box is drawn from the right: 0.15 of 400 px in from it, 280 px wide.
        assertEquals(60.dp to 90.dp, paneAt(2))
        dragsTo(0.05f, 0.25f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(50f, 40f))
        }
        compose.waitForIdle()
        assertTrue(fake.drags[fake.drags.size - 2].mirrored)
        assertEquals(50f, fake.drags[fake.drags.size - 2].travel)
        assertFalse(fake.drags.last().mirrored)
        // 0.05 from the right edge: the card's left is at 400 - 20 - 280.
        assertEquals(100.dp to 150.dp, paneAt(2))
        handle(2).performTouchInput { up() }
    }

    @Test fun comingOntoAPlaceIsFeltAsAStepAndOnlyThen() {
        show(one, haptics = true)
        val none = -1
        fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()
        val step = feelConstant(Feel.Step, Build.VERSION.SDK_INT)
        // 0.3 is a place (the right end) and 0.2 is none; the pane starts at the middle of both axes.
        fake.placeOf = { if (it == 0.15f) 1 else if (it == 0.3f) 2 else null }
        var x = 0.2f
        fake.dragTo = { if (it.extent == 400f) x else it.origin }
        forgetHaptic()
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
        }
        compose.waitForIdle()
        // Off its place, onto none: nothing to feel.
        assertEquals(none, lastHaptic())
        x = 0.3f
        handle(2).performTouchInput { moveBy(Offset(30f, 0f)) }
        compose.waitForIdle()
        assertEquals(step, lastHaptic())
        // Staying on it is felt once.
        forgetHaptic()
        handle(2).performTouchInput { moveBy(Offset(3f, 0f)) }
        compose.waitForIdle()
        assertEquals(none, lastHaptic())
        handle(2).performTouchInput { up() }
    }

    @Test fun hapticsOffFeelsNothing() {
        show(one, haptics = false)
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", -1)
        fake.placeOf = { if (it == 0.3f) 2 else null }
        dragsTo(0.3f, 0.15f)
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            up()
        }
        compose.waitForIdle()
        assertEquals(-1, shadowOf(view).lastHapticFeedbackPerformed())
    }

    @Test fun aScreenReaderMovesThePaneAPlaceAtATimeAndHearsWhereItIs() {
        // The pane is at the middle of both axes; 0 is the left or top place, 0.3 the right or bottom one.
        fake.placeOf = { if (it == 0f) 0 else if (it == 0.15f) 1 else if (it == 0.3f) 2 else null }
        show(one)
        assertEquals(listOf("Move Pane to Tab…", "Move Pane Up", "Move Pane Down", "Move Pane Left", "Move Pane Right"), actions(2).map { it.label })
        fun said() = handle(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        assertEquals("Middle", said())

        fake.stepTo = { 0f }
        assertTrue(act(2, "Move Pane Left"))
        compose.waitForIdle()
        // The way across steps to the left (not far), the way down settles where it is.
        assertEquals(FakeFloatMoveRules.Step(0.15f, 0.7f, toFar = false, mirrored = false), fake.steps.last())
        assertEquals(0.15f to 0.7f, fake.settles.last())
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.0,"y":0.15}"""), moves())
        assertEquals(0.dp to 90.dp, paneAt(2))
        assertEquals("Left", said())

        // Down from there, before the state has the first move: from the place the pane is drawn at.
        fake.stepTo = { 0.3f }
        assertTrue(act(2, "Move Pane Down"))
        compose.waitForIdle()
        assertEquals(FakeFloatMoveRules.Step(0.15f, 0.7f, toFar = true, mirrored = false), fake.steps.last())
        assertEquals(0f to 0.7f, fake.settles.last())
        assertEquals("""{"op":"moveLayer","layer":"layer:f","x":0.0,"y":0.3}""", moves().last())
        assertEquals("Bottom left", said())

        // At the end it faces there is no place farther: no move, and nothing sent.
        fake.stepTo = { it.position }
        val sent = moves().size
        assertFalse(act(2, "Move Pane Down"))
        assertFalse(act(2, "Move Pane Left"))
        assertEquals(sent, moves().size)
        // Up and to the right ask the rules the other way.
        fake.stepTo = { 0.15f }
        assertTrue(act(2, "Move Pane Up"))
        assertEquals(FakeFloatMoveRules.Step(0.3f, 0.7f, toFar = false, mirrored = false), fake.steps.last())
        assertTrue(act(2, "Move Pane Right"))
        assertEquals(FakeFloatMoveRules.Step(0f, 0.7f, toFar = true, mirrored = false), fake.steps.last())
        compose.waitForIdle()
        assertEquals("Middle", said())
    }

    @Test fun aScreenReadersStepAcrossIsMirroredRightToLeft() {
        fake.placeOf = { if (it == 0f) 2 else if (it == 0.15f) 1 else null }
        show(one, direction = LayoutDirection.Rtl)
        fake.stepTo = { 0f }
        assertTrue(act(2, "Move Pane Right"))
        assertEquals(FakeFloatMoveRules.Step(0.15f, 0.7f, toFar = true, mirrored = true), fake.steps.last())
        // The place across is asked as the screen shows it; the place down never is mirrored.
        assertTrue(fake.places.any { it.third })
        assertTrue(fake.places.any { !it.third })
        compose.waitForIdle()
        assertEquals("Right", handle(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test fun aPaneAtTheFarEndStaysOnTheAreaToThePx() {
        // Half of an odd extent rounds up twice, the place and the size: 200 + 200 px of 399, 303 + 303 of 605.
        show(one.copy(floating = listOf(FloatingLayer("f", 0.5f, 0.5f, 0.5f, 0.5f, layer = "layer:f"))), width = 399.dp, height = 605.dp)
        val card = compose.onNodeWithTag("pane-2").getUnclippedBoundsInRoot()
        assertEquals(399.dp to 605.dp, card.right to card.bottom)
        assertEquals(199.dp to 302.dp, card.left to card.top)
    }

    @Test fun aSceneReadsAFloatingPanesPlaceByRulesOfItsOwn() {
        // The scenes cannot load the core: their layer gives the rules, so that a floating pane with a layer id is read without it.
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            val input = remember { TerminalInputView(context) }
            SceneLayer {
                VeloTheme {
                    Box(Modifier.size(400.dp, 600.dp)) {
                        WindowPanes(conn, one, "f", 4.dp, 4.dp, input, preview = false, controls = true, haptics = false,
                            handles = PaneHandles(onTap = {}, onLongPress = { _, _ -> }, onMoveToTab = {}),
                            returning = emptySet(), focusMark = { 1f }, onFinger = {}, onFocus = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        assertNull(handle(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test fun aPaneBetweenPlacesSaysNoPlace() {
        show(one)
        assertNull(handle(2).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test fun noMoveWhileTheConnectionIsDownOrForAZoomedPaneOrALayerWithoutAnId() {
        show(one, controls = false)
        assertEquals(listOf("Move Pane to Tab…"), actions(2).map { it.label })
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<FakeFloatMoveRules.Drag>(), fake.drags)
        assertEquals(emptyList<String>(), moves())
        // A zoomed floating pane fills the tab: it is not drawn as floating, and has no move.
        compose.runOnIdle { window = one.copy(zoomed = "f") }
        compose.waitForIdle()
        assertEquals(listOf("Move Pane to Tab…"), actions(2).map { it.label })
        // A layer the server gave no id cannot be named to it.
        compose.runOnIdle { window = one.copy(floating = listOf(FloatingLayer("f", 0.15f, 0.15f, 0.7f, 0.7f))) }
        compose.waitForIdle()
        assertEquals(listOf("Move Pane to Tab…"), actions(2).map { it.label })
        assertEquals(emptyList<Triple<Float, Float, Boolean>>(), fake.places)
    }

    /**
     * The pane is let go where the finger lifted (#596). The lift carries a place of its own: the system's last move
     * may be a place it predicted ahead of the finger, or one the finger had passed before it lifted.
     */
    @Test fun aPaneIsLetGoWhereTheFingerLiftedAndNotWhereItsLastMoveWas() {
        show(one)
        // The rules' answers for where the finger lifts, (60, 100) px from where it went down, and another for any other travel.
        fake.dragTo = { if (it.extent == 400f && it.travel == 60f) 0.3f else if (it.extent == 600f && it.travel == 100f) 0.25f else 0.1f }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(50f, 70f))
        }
        compose.waitForIdle()
        assertEquals(80f, fake.drags[fake.drags.size - 2].travel)
        assertEquals(70f, fake.drags.last().travel)
        assertEquals(40.dp to 60.dp, paneAt(2))
        handle(2).performTouchInput {
            // The finger lifts 20 px back and 30 px farther down than its last move said, and no move says so.
            updatePointerBy(0, Offset(-20f, 30f))
            up()
        }
        compose.waitForIdle()
        // The rules were asked for the lift, and what they gave for it is what was sent and is drawn.
        assertEquals(FakeFloatMoveRules.Drag(0.15f, 0.7f, 60f, 400f, 12f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.15f, 0.7f, 100f, 600f, 12f, false), fake.drags.last())
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.3,"y":0.25}"""), moves())
        assertEquals(120.dp to 150.dp, paneAt(2))
        assertEquals(emptyList<String>(), taps)
    }

    /** A lift that is where the last move was changes nothing: the place sent is that move's. */
    @Test fun aLiftWhereTheLastMoveWasSendsThatMovesPlace() {
        show(one)
        fake.dragTo = { if (it.extent == 400f && it.travel == 80f) 0.3f else if (it.extent == 600f && it.travel == 70f) 0.25f else 0.1f }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(50f, 70f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.3,"y":0.25}"""), moves())
    }

    /** A drag that is cut short as the finger lifts elsewhere sends nothing: the lift's place is a drop's alone. */
    @Test fun aLiftSomethingElseTookMovesNothing() {
        show(one)
        fake.dragTo = { 0.3f }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(30f, 0f))
        }
        compose.waitForIdle()
        val asked = fake.drags.size
        taken = true
        handle(2).performTouchInput {
            updatePointerBy(0, Offset(40f, 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    /** The rules are told the touch slop in px, on each axis (#592): how far a finger that means to stay wavers. */
    @Test fun theRulesAreToldTheTouchSlop() {
        show(one)
        var slop = 0f
        handle(2).performTouchInput {
            slop = viewConfiguration.touchSlop
            down(center)
            moveBy(Offset(30f, 0f))
            moveBy(Offset(20f, 40f))
            up()
        }
        compose.waitForIdle()
        // The slop of this screen (Robolectric's is 16 dp, a device's 8 dp), and not the reach of a place (12 dp).
        assertEquals(16f, slop)
        assertTrue(fake.drags.size >= 4)
        assertEquals(List(fake.drags.size) { slop }, fake.slops)
    }

    /** Where a dp is two px the lift's place is the screen's px as a move's is, and the slop the same dp, twice the px (#596, #592). */
    @Config(qualifiers = "+xhdpi")
    @Test fun onADenseScreenThePaneIsLetGoWhereTheFingerLiftedAndTheRulesAreToldTheSlopInPx() {
        show(one)
        // The pane area is 800 by 1200 px here.
        fake.dragTo = { if (it.extent == 800f && it.travel == 120f) 0.3f else if (it.extent == 1200f && it.travel == 200f) 0.25f else 0.1f }
        handle(2).performTouchInput {
            assertEquals(32f, viewConfiguration.touchSlop)
            down(center)
            moveBy(Offset(60f, 0f))
            moveBy(Offset(100f, 140f))
            updatePointerBy(0, Offset(-40f, 60f))
            up()
        }
        compose.waitForIdle()
        assertEquals(FakeFloatMoveRules.Drag(0.15f, 0.7f, 120f, 800f, 24f, false), fake.drags[fake.drags.size - 2])
        assertEquals(FakeFloatMoveRules.Drag(0.15f, 0.7f, 200f, 1200f, 24f, false), fake.drags.last())
        assertEquals(List(fake.drags.size) { 32f }, fake.slops)
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.3,"y":0.25}"""), moves())
    }

    /**
     * A finger goes along one axis and wavers around the touch slop on the other (#592): the axis the rules said was gone
     * is said to them as gone for the rest of the drag, so the pane goes over once, does not go back, and its place is
     * felt once. The rules' answers: across is gone at once, and the way down one px past the slop they are told and at
     * no other travel, so it is the app's memory alone that keeps it gone. The slop is this screen's, in px.
     */
    private fun wavesAroundTheSlopOnce(slop: Float) {
        show(one, haptics = true)
        val none = -1
        fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()
        val across = slop * 2.5f
        // The pane area is 400 dp wide, and the slop is 16 dp here.
        val width = slop * 25f
        fake.goneAt = { travel, told -> travel == across || travel == told + 1f }
        // Across the pane is at 0.2, which is no place. Down it is at 0.25, a place, once that axis is gone, and at 0.05 before.
        fake.dragTo = { if (it.extent == width) 0.2f else if (it.went) 0.25f else 0.05f }
        fake.placeOf = { if (it == 0.25f) 2 else null }
        forgetHaptic()
        handle(2).performTouchInput {
            assertEquals(slop, viewConfiguration.touchSlop)
            down(center)
            moveBy(Offset(across, slop))
        }
        compose.waitForIdle()
        // The finger sagged as far as the slop: the way down is not gone, and the pane is where the rules keep it.
        assertTrue(fake.drags[fake.drags.size - 2].went)
        assertFalse(fake.drags.last().went)
        assertEquals(80.dp to 30.dp, paneAt(2))
        assertEquals(none, lastHaptic())
        // One px more: gone. The pane goes over, onto its place, which is felt.
        handle(2).performTouchInput { moveBy(Offset(0f, 1f)) }
        compose.waitForIdle()
        assertEquals(Triple(false, slop + 1f, slop), fake.gones.last())
        assertTrue(fake.drags.last().went)
        assertEquals(80.dp to 150.dp, paneAt(2))
        assertEquals(feelConstant(Feel.Step, Build.VERSION.SDK_INT), lastHaptic())
        // The finger wavers a px back and forth, and comes back all the way and past it: the pane stays, and nothing more is felt.
        forgetHaptic()
        for (dy in listOf(-1f, 1f, -1f, 1f, -1f, -slop, -3f)) {
            handle(2).performTouchInput { moveBy(Offset(0f, dy)) }
            compose.waitForIdle()
            assertTrue(fake.gones.last().first)
            assertTrue(fake.drags.last().went)
            assertEquals(80.dp to 150.dp, paneAt(2))
            assertEquals(none, lastHaptic())
        }
        // The rules were told that the axis was gone each time, and across from its second step on.
        assertEquals(listOf(false, true, true, true), fake.gones.filter { it.second == slop }.map { it.first })
        assertEquals(listOf(false) + List(8) { true }, fake.gones.filter { it.second == across }.map { it.first })
        assertEquals(setOf(slop), fake.slops.toSet())
        handle(2).performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"moveLayer","layer":"layer:f","x":0.2,"y":0.25}"""), moves())
        assertEquals(none, lastHaptic())
    }

    @Test fun anAxisOnceGoneIsGoneForTheRestOfTheDragAndItsPlaceIsFeltOnce() = wavesAroundTheSlopOnce(16f)

    /** Where a dp is two px the slop is twice the px, and the axis is gone one px past that. */
    @Config(qualifiers = "+xhdpi")
    @Test fun onADenseScreenAnAxisOnceGoneIsGoneForTheRestOfTheDrag() = wavesAroundTheSlopOnce(32f)

    /** Each drag begins with no axis gone (#592): what the one before it went along, let go or cut short, is not this one's. */
    @Test fun aNewDragBeginsWithNoAxisGone() {
        show(one)
        fake.goneAt = { travel, told -> travel == 40f || travel == told + 1f }
        fake.dragTo = { if (it.extent == 400f) 0.2f else if (it.went) 0.25f else 0.05f }
        // A drag that goes down past the slop, and is let go.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 17f))
            up()
        }
        compose.waitForIdle()
        assertTrue(fake.drags.last().went)
        assertEquals(80.dp to 150.dp, paneAt(2))
        // The next one sags as far as the slop: its way down is not gone, and the rules are not told it was.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 16f))
        }
        compose.waitForIdle()
        assertEquals(Triple(false, 16f, 16f), fake.gones.last())
        assertFalse(fake.drags.last().went)
        assertEquals(80.dp to 30.dp, paneAt(2))
        // It goes down past the slop, and a finger elsewhere cuts it short.
        handle(2).performTouchInput { moveBy(Offset(0f, 1f)) }
        compose.waitForIdle()
        assertTrue(fake.drags.last().went)
        handle(2).performTouchInput {
            down(1, Offset(-130f, 300f))
            moveBy(0, Offset(5f, 5f))
            up(1)
            up(0)
        }
        compose.waitForIdle()
        // And the one after that begins with none gone as well.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 16f))
        }
        compose.waitForIdle()
        assertEquals(Triple(false, 16f, 16f), fake.gones.last())
        assertFalse(fake.drags.last().went)
        handle(2).performTouchInput { up() }
        compose.waitForIdle()
        // The way across is forgotten as the way down is. Each drag above went across; this one goes down and sags
        // across as far as the slop.
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(16f, 40f))
        }
        compose.waitForIdle()
        assertEquals(listOf(Triple(false, 16f, 16f), Triple(false, 40f, 16f)), fake.gones.takeLast(2))
        assertEquals(listOf(false, true), fake.drags.takeLast(2).map { it.went })
        handle(2).performTouchInput { up() }
    }

    /**
     * A drag a finger elsewhere cuts short asks the rules nothing of where its own finger is by then (#596): the last
     * step of a drag is a lift's alone. The pane is drawn at no place of that event, and none is felt.
     */
    @Test fun aDragCutShortByAFingerElsewhereAsksTheRulesNothingOfTheEventThatEndsIt() {
        show(one, haptics = true)
        val none = -1
        // Where the finger is as the drag is cut would be a place, and the pane's coming onto it would be felt.
        fake.dragTo = { if (it.travel > 40f) 0.3f else 0.05f }
        fake.placeOf = { if (it == 0.3f) 2 else null }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        assertEquals(20.dp to 30.dp, paneAt(2))
        val asked = fake.drags.size
        val judged = fake.gones.size
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        handle(2).performTouchInput {
            // On the tiled pane beside it, far from the handle: the handle sees its own finger alone, 5 px on.
            down(1, Offset(-130f, 300f))
            moveBy(0, Offset(5f, 5f))
        }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(judged, fake.gones.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(60.dp to 90.dp, paneAt(2))
        handle(2).performTouchInput {
            // Nor of where it lifts, wherever that is.
            updatePointerBy(0, Offset(30f, 30f))
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(emptyList<String>(), moves())
        assertEquals(60.dp to 90.dp, paneAt(2))
    }

    /** A move something else took mid-drag is the same: the rules are asked nothing of it, and the drag is over. */
    @Test fun aMoveSomethingElseTookAsksTheRulesNothing() {
        show(one, haptics = true)
        val none = -1
        fake.dragTo = { if (it.travel > 40f) 0.3f else 0.05f }
        fake.placeOf = { if (it == 0.3f) 2 else null }
        handle(2).performTouchInput {
            down(center)
            moveBy(Offset(40f, 40f))
        }
        compose.waitForIdle()
        val asked = fake.drags.size
        ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", none)
        taken = true
        handle(2).performTouchInput { moveBy(Offset(5f, 5f)) }
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(none, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(60.dp to 90.dp, paneAt(2))
        handle(2).performTouchInput { up() }
        taken = false
        compose.waitForIdle()
        assertEquals(asked, fake.drags.size)
        assertEquals(emptyList<String>(), moves())
    }
}
