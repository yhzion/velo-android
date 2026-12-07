package io.github.yhzion.velo.ui

import android.app.Application
import android.graphics.PixelFormat
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.time.Duration

/**
 * A pointer wheel over the open overview (a mouse's wheel, a trackpad's scroll, #551) turns through the row of cards,
 * following the row's own swipe direction: towards the user or to the right is the later cards, turned away or to the
 * left the earlier ones. A notch of the wheel is a card, landed on exactly; a trackpad's parts of notches add up; a
 * turn past an end pulls as a finger's does, felt once and rearmed after the row came back. Nothing under the
 * overview — the pane behind it — scrolls with it, and where the overview is closed the wheel is the pane's (#542),
 * as it was.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class OverviewPointerScrollTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var conn: HostConnection? = null
    private lateinit var overview: OverviewState
    private lateinit var view: View
    private lateinit var input: TerminalInputView

    private fun window(id: String) = WindowInfo(id, label = id, layout = LayoutNode(block = "block:$id"))
    private fun tab(id: String, shown: Boolean = false) = TabInfo(id, label = "tab $id", panes = 1, program = "zsh", cwd = "~/src", block = "block:$id", active = shown)

    /** The session a with the tabs a1, a2 (a2 shown): the row's places 0 1 2, the last the New Tab card. */
    private val onA = UiState(status = "connected", server = "one",
        sessions = listOf(SessionInfo("a", "alpha", listOf(tab("a1"), tab("a2", shown = true)))),
        session = "a", windows = listOf(window("a1"), window("a2")), window = "a2", focused = "block:a2")

    @Before fun forget() {
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.pointerScrolls.clear()
        ShadowVeloCore.commands.clear()
    }

    @After fun destroy() {
        conn?.destroy()
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.pointerScrolls.clear()
        ShadowVeloCore.commands.clear()
    }

    /** The frames and the device's clock go on by [ms]: the row knows that it rests by the device's clock ([RowMotionClock]). */
    private fun settle(ms: Long = 700) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ROW_QUIET_MS * 2)
        compose.waitForIdle()
    }

    /** The stage alone, open, over the one session a. */
    private fun stage(open: Boolean = true) {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), onA).also { conn = it }
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(c, remember { OverviewCarry() }) {}
            VeloTheme(UiSize.Medium) {
                Box(Modifier.fillMaxSize()) {
                    val now = c.state
                    val selected = shownWindow(now)
                    val strip = remember {
                        StripSource(remotes = {
                            stripRemotes(listOf(
                                StripRemote("r1", "one", active = true, connected = true,
                                    chips = sessionChips(c.state) { false }, icon = ""),
                            ), overview.chosen)
                        }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> })
                    }
                    TabStage(c, now, selected, overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                        controls = true, haptics = true, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                        grid = false, fontSize = 13f)
                }
            }
        }
        settle()
        if (!open) return
        compose.runOnIdle { overview.open() }
        settle()
        assertEquals("the overview is open", 1f, overview.progress, 0f)
    }

    /** A pointer of a mouse at ([x], [y]) scrolls by [v] of a notch up or down and [h] sideways. */
    private fun scroll(v: Float, h: Float = 0f, x: Float = 0f, y: Float = 0f): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            setAxisValue(MotionEvent.AXIS_VSCROLL, v)
            setAxisValue(MotionEvent.AXIS_HSCROLL, h)
        }
        return MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE, 0)
    }

    /** The wheel turns by [v] notches towards or away from the user and [h] sideways, at the middle of the pane area. */
    private fun turn(v: Float = 0f, h: Float = 0f) {
        compose.runOnIdle {
            assertTrue(view.dispatchGenericMotionEvent(scroll(v, h, view.width / 2f, view.height / 2f)))
        }
    }

    /** How far the row is from resting on the place [index], in px. */
    private fun away(index: Int) = cardScroll(index, overview.rowAnchor(), checkNotNull(overview.stage)) - overview.scroll

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    @Test fun aWheelTowardsTheUserTurnsToTheLaterCardsAndAwayToTheEarlierOnes() {
        stage()
        // The shown tab a2 is the row's first card; a notch towards the user brings a's New Tab card in front.
        turn(v = -1f)
        settle()
        assertEquals("on the New Tab card", 0f, away(2), 0.5f)
        // And a notch away brings a2 back.
        turn(v = 1f)
        settle()
        assertEquals("back on a2", 0f, away(1), 0.5f)
    }

    @Test fun aTiltOrASidewaysScrollToTheRightTurnsToTheLaterCardsAndToLeftToTheEarlierOnes() {
        stage()
        turn(h = 1f)
        settle()
        assertEquals("on the New Tab card", 0f, away(2), 0.5f)
        turn(h = -1f)
        settle()
        assertEquals("back on a2", 0f, away(1), 0.5f)
    }

    @Test fun aTrackpadsPartsOfANotchAddUpAndLandOnTheNextCardExactly() {
        stage()
        // Two fifths of a notch twice: still no card's worth, and the row stands on the card it rested on.
        turn(v = -0.4f)
        settle()
        turn(v = -0.4f)
        settle()
        assertEquals("the parts have not made a notch", 0f, away(1), 0.5f)
        // A fifth more: the notch is whole, and the row lands on the next card.
        turn(v = -0.4f)
        settle()
        assertEquals("the card, not part of the way to it", 0f, away(2), 0.5f)
    }

    @Test fun aTurnPastTheFirstCardIsFeltOnceAndAgainAfterTheRowCameBack() {
        stage()
        val end = checkNotNull(wheelEndFeedback(34))
        // Back to the first card.
        turn(v = 1f)
        settle()
        assertEquals("on a1", 0f, away(0), 0.5f)
        forgetHaptic()
        // A notch towards the earlier cards past the first: the end is felt, and the row stays on the card.
        turn(v = 1f)
        settle()
        assertEquals("the end", end, lastHaptic())
        assertEquals("the row stays on the first card", 0f, away(0), 0.5f)
        forgetHaptic()
        turn(v = 1f)
        settle()
        assertEquals("felt once", NoHaptic, lastHaptic())
        // Back on the row and past the end again: felt anew.
        turn(v = -1f)
        settle()
        assertEquals("back on a2", 0f, away(1), 0.5f)
        turn(v = 1f)
        settle()
        forgetHaptic()
        turn(v = 1f)
        settle()
        assertEquals("felt anew after the row came back", end, lastHaptic())
    }

    @Test fun aTurnPastTheLastCardIsFeltOnceAndAgainAfterTheRowCameBack() {
        stage()
        val end = checkNotNull(wheelEndFeedback(34))
        // To the last card: the New Tab card is the row's last place.
        turn(v = -1f)
        settle()
        assertEquals("on the New Tab card", 0f, away(2), 0.5f)
        forgetHaptic()
        // A notch towards the later cards past the last: the end is felt, and the row stays on the card.
        turn(v = -1f)
        settle()
        assertEquals("the end", end, lastHaptic())
        assertEquals("the row stays on the last card", 0f, away(2), 0.5f)
        forgetHaptic()
        turn(v = -1f)
        settle()
        assertEquals("felt once", NoHaptic, lastHaptic())
        // Back on the row and past the end again: felt anew.
        turn(v = 1f)
        settle()
        assertEquals("back on a2", 0f, away(1), 0.5f)
        turn(v = -1f)
        settle()
        forgetHaptic()
        turn(v = -1f)
        settle()
        assertEquals("felt anew after the row came back", end, lastHaptic())
    }

    @Test fun aWheelOnTheRowOfASessionWithoutTabsTurnsPastItsNewTabCardAndFeelsTheEnd() {
        // A session whose tab list is empty has its New Tab card alone in the row (#520): the wheel
        // turns through it as through any row, and a turn past its only card pulls as at an end.
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), UiState(status = "connected", server = "one",
            sessions = listOf(SessionInfo("a", "alpha", emptyList())), session = "a")).also { conn = it }
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(c, remember { OverviewCarry() }) {}
            VeloTheme(UiSize.Medium) {
                Box(Modifier.fillMaxSize()) {
                    val now = c.state
                    val strip = remember {
                        StripSource(remotes = {
                            stripRemotes(listOf(
                                StripRemote("r1", "one", active = true, connected = true,
                                    chips = sessionChips(now) { false }, icon = ""),
                            ), overview.chosen)
                        }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> })
                    }
                    TabStage(c, now, shownWindow(now), overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                        controls = true, haptics = true, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                        grid = false, fontSize = 13f)
                }
            }
        }
        settle()
        compose.runOnIdle { overview.open() }
        settle()
        assertEquals("the overview is open", 1f, overview.progress, 0f)
        assertEquals("the New Tab card is the row's only card", 0f, away(0), 0.5f)
        val end = checkNotNull(wheelEndFeedback(34))
        forgetHaptic()
        turn(v = -1f)
        settle()
        assertEquals("the turn past the only card is the end", end, lastHaptic())
        assertEquals("the row stays on the New Tab card", 0f, away(0), 0.5f)
        forgetHaptic()
        turn(v = -1f)
        settle()
        assertEquals("felt once", NoHaptic, lastHaptic())
    }

    @Test fun aWheelOverTheOpenOverviewReachesNoPane() {
        stage()
        turn(v = -1f)
        settle()
        // The wheel was the row's: the card came in front, and nothing panned in the core behind the overview.
        assertEquals("the row turned", 0f, away(2), 0.5f)
        assertEquals(emptyList<String>(), ShadowVeloCore.pointerScrolls)
        assertEquals(emptyList<String>(), ShadowVeloCore.pans)
    }

    @Test fun withTheOverviewClosedTheWheelMovesNoRowAndIsThePanes() {
        stage(open = false)
        // Robolectric lays out the SurfaceViews without delivering the native surface callback.
        compose.runOnIdle {
            (view.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().toList()
                .forEach { it.surfaceChanged(it.holder, PixelFormat.OPAQUE, it.width, it.height) }
        }
        settle()
        // The pane takes the wheel, as it does without the overview (#542): it pans, and no row moves anywhere.
        turn(v = -1f)
        settle()
        assertEquals("the pane took the wheel", 1, ShadowVeloCore.pointerScrolls.size)
        assertEquals("the overview stayed closed", 0f, overview.progress, 0f)
        assertEquals("its row did not move", 0f, overview.scroll, 0f)
    }

    private companion object {
        const val NoHaptic = -1
    }
}
