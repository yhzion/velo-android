package io.github.yhzion.velo.ui

import android.app.Application
import android.graphics.PixelFormat
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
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
import java.time.Duration

/**
 * A pointer wheel over the open overview (a mouse's wheel, a trackpad's scroll, #551) turns through the row of cards,
 * following the row's own swipe direction: towards the user or to the right is the later cards, turned away or to the
 * left the earlier ones. A notch of the wheel is a card on either axis, landed on exactly; a trackpad's parts of
 * notches add up; several notches of one report land the card they reach, the end card among them; a notch past an
 * end, once the row stands on the end card, pulls as a finger's does, felt once and rearmed after the row came back.
 * A landing on another session's card shows that session and numbers the row's places anew; the notch after it lands
 * the neighbouring card still. Nothing under the overview — the pane behind it — scrolls with it, the wheel leaves
 * the event consumed, and where the overview is closed the wheel is the pane's (#542), as it was; while it closes a
 * turn is consumed and dropped.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowEndPullNative::class], instrumentedPackages = [CorePackage])
class OverviewPointerScrollTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var conn: HostConnection? = null
    private lateinit var overview: OverviewState
    private lateinit var view: View
    private lateinit var input: TerminalInputView
    /** The order of now, which the stage reads as the workspace's derived order. */
    private var live by mutableStateOf(GlobalOrder.Empty)
    private val tabRules = FakeGlobalTabRules()
    /** The sideways travel of each scroll the stage left for what is behind it. */
    private val unconsumedScrolls = mutableListOf<Float>()

    private fun window(id: String) = WindowInfo(id, label = id, layout = LayoutNode(block = "block:$id"))
    private fun tab(id: String, shown: Boolean = false) = TabInfo(id, label = "tab $id", panes = 1, program = "zsh", cwd = "~/src", block = "block:$id", active = shown)

    /** The session a with the tabs a1, a2 (a2 shown): the row's places 0 1 2, the last the New Tab card. */
    private val onA = UiState(status = "connected", server = "one",
        sessions = listOf(SessionInfo("a", "alpha", listOf(tab("a1"), tab("a2", shown = true)))),
        session = "a", windows = listOf(window("a1"), window("a2")), window = "a2", focused = "block:a2")

    /** The sessions a (a1, a2), b (b1, b2) and c (c1, c2) of the one remote r1, as the row's three groups. */
    private val sessionA = SessionInfo("a", "alpha", listOf(tab("a1"), tab("a2", shown = true)))
    private val sessionB = SessionInfo("b", "beta", listOf(tab("b1", shown = true), tab("b2")))
    private val sessionC = SessionInfo("c", "gamma", listOf(tab("c1", shown = true), tab("c2")))
    private val ab = listOf(sessionA, sessionB)
    private val abc = listOf(sessionA, sessionB, sessionC)
    private val rowA = Triple("r1", "a", listOf("a1", "a2"))
    private val rowB = Triple("r1", "b", listOf("b1", "b2"))
    private val rowC = Triple("r1", "c", listOf("c1", "c2"))

    /** r1 with the sessions [sessions], whose session [session] shows the tab [shown]. */
    private fun showing(sessions: List<SessionInfo>, session: String, shown: String) = UiState(
        status = "connected", server = "one", sessions = sessions, session = session,
        windows = sessions.first { it.id == session }.tabs.orEmpty().map { window(it.id) },
        window = shown, focused = "block:$shown")

    /** An order of [sessions], each a remote, a session and its tabs, with every session's New Tab card. */
    private fun orderOf(vararg sessions: Triple<String, String, List<String>>, shown: Int = 0) = GlobalOrder(
        sessions.withIndex().flatMap { (group, s) -> (s.third + null).map { GlobalSlot(s.first, s.second, it, group) } }, shown)

    @Before fun forget() {
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.pointerScrolls.clear()
        ShadowVeloCore.commands.clear()
        unconsumedScrolls.clear()
    }

    @After fun destroy() {
        conn?.destroy()
        ShadowVeloCore.pans.clear()
        ShadowVeloCore.pointerScrolls.clear()
        ShadowVeloCore.commands.clear()
        unconsumedScrolls.clear()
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
                wheelRecorder {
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

    /**
     * The stage's container, over the whole screen: what the overview leaves unconsumed arrives here as it arrives at
     * whatever is drawn behind it, and is recorded ([unconsumedScrolls]).
     */
    @Composable
    private fun wheelRecorder(content: @Composable BoxScope.() -> Unit) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    if (event.type == PointerEventType.Scroll) {
                        event.changes.filter { !it.isConsumed }.forEach { unconsumedScrolls += it.scrollDelta.y }
                    }
                }
            }
        }, content = content)
    }

    /**
     * The stage alone, open, over r1 with the order [order] and [state]'s session shown: a row of several sessions of
     * the one remote, as the workspace's derived order has it.
     */
    private fun globalStage(order: GlobalOrder, state: UiState) {
        live = order
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val source = GlobalSource(
            rules = tabRules, order = { live }, active = { "r1" },
            card = card@{ slot ->
                val of = c.state
                val session = of.sessions.firstOrNull { it.id == slot.session } ?: return@card null
                val row = slot.tab?.let { tabOf(of, slot.session, it) ?: return@card null }
                OtherCard(row, connected = true, ActivityReadState(), remote = "one", session = session.label)
            },
            elsewhere = { _, _ -> true },
            pageOrder = { live.copy(slots = live.slots.filter { it.tab != null }) },
        )
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(c, remember { OverviewCarry() }, source) {}
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects()) {
                VeloTheme(UiSize.Medium) {
                    wheelRecorder {
                        val now = c.state
                        val selected = shownWindow(now)
                        val strip = remember {
                            StripSource(remotes = {
                                stripRemotes(listOf(
                                    StripRemote("r1", "one", active = true, connected = true,
                                        chips = sessionChips(now) { false }, icon = ""),
                                ), overview.chosen)
                            }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> })
                        }
                        TabStage(c, now, selected, overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                            controls = true, haptics = true, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                            grid = false, fontSize = 13f)
                    }
                }
            }
        }
        settle()
        compose.runOnIdle { overview.open() }
        settle()
        assertEquals("the overview is open", 1f, overview.progress, 0f)
        ShadowVeloCore.commands.clear()
        forgetHaptic()
    }

    /** The server shows [slot]'s session and tab now: the order's shown place moves with it, and the state arrives. */
    private fun arrive(slot: Int, state: UiState) {
        live = live.copy(shown = slot)
        val c = checkNotNull(conn)
        compose.runOnIdle { c.publish(state) }
        settle()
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

    /**
     * The wheel turns [vs] notches towards the user, dispatched before a frame runs: the row is still on its way from
     * the notch before, as it is under a hand that turns fast.
     */
    private fun turnMidFlight(vararg vs: Float) {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            for (v in vs) check(view.dispatchGenericMotionEvent(scroll(v, 0f, view.width / 2f, view.height / 2f)))
        }
        compose.mainClock.autoAdvance = true
    }

    /** What the connection was told of [op] since it was last cleared. */
    private fun sent(op: String) = ShadowVeloCore.commands.filter { it.contains("\"op\":\"$op\"") }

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

    @Test fun theWheelsEndPullLeavesNoHoldOnTheRow() {
        // The sessions a and b, the row on a2: the places are 0 a1, 1 a2, 2 a+ | 3 b1, 4 b2, 5 b+.
        globalStage(orderOf(rowA, rowB, shown = 1), showing(ab, "a", "a2"))
        // Back one card to a1, then a notch past it: the end is felt, and the pull, being the wheel's whole gesture,
        // lets the row.
        turn(v = 1f)
        settle()
        assertEquals("on a1", 0f, away(0), 0.5f)
        forgetHaptic()
        turn(v = 1f)
        settle()
        assertEquals("the end", checkNotNull(wheelEndFeedback(34)), lastHaptic())
        assertEquals("the row stays on the first card", 0f, away(0), 0.5f)
        // With no hold on the row, the row draws the order of now: a tab closed on another device leaves the row, as
        // soon as the workspace's order has it.
        live = orderOf(Triple("r1", "a", listOf("a1")), rowB, shown = 0)
        compose.waitForIdle()
        assertEquals("the drawn order has no a2 any more",
            emptyList<GlobalSlot>(), overview.drawnOrder().slots.filter { it.tab == "a2" })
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

    @Test fun afterALandingOnAnotherSessionsTabANotchEachWayLandsOnTheNeighbouringCard() {
        // The sessions a and b of the one remote, the row on a2: the places are 0 a1, 1 a2, 2 a+ | 3 b1, 4 b2, 5 b+.
        globalStage(orderOf(rowA, rowB, shown = 1), showing(ab, "a", "a2"))
        turn(v = -1f)
        settle()
        assertEquals("on a's New Tab card", 0f, away(2), 0.5f)
        // A second notch lands on b1, whose card is shown: the server is told, and its answer makes b's cards the
        // row's own, numbered anew — b1 is the row's place 0 now.
        turn(v = -1f)
        settle()
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b1"}"""), sent("selectWindow"))
        arrive(3, showing(ab, "b", "b1"))
        assertEquals("b", overview.places.session)
        assertEquals("the row stands where it landed, on b1", 0f, away(0), 0.5f)
        // A notch towards the user lands the neighbouring card, b2 — not past the row's end, where b1's stale place
        // from a's numbering (3) would throw it onto b's New Tab card.
        turn(v = -1f)
        settle()
        assertEquals("on b2", 0f, away(1), 0.5f)
        // And a notch away lands b1 again, not two cards forward.
        turn(v = 1f)
        settle()
        assertEquals("on b1", 0f, away(0), 0.5f)
    }

    @Test fun afterALandingPastItARowOfThreeSessionsTurnsCardByCardToo() {
        // As the row of two, with c after b: in b's numbering b1 is 0 and c1 is 3, so a stale place of 3 would land
        // b's notch on c's ground.
        globalStage(orderOf(rowA, rowB, rowC, shown = 1), showing(abc, "a", "a2"))
        turn(v = -1f)
        settle()
        assertEquals("on a's New Tab card", 0f, away(2), 0.5f)
        turn(v = -1f)
        settle()
        arrive(3, showing(abc, "b", "b1"))
        assertEquals("b", overview.places.session)
        assertEquals("on b1", 0f, away(0), 0.5f)
        // A notch towards the user lands b2, not c2, and c is left alone.
        turn(v = -1f)
        settle()
        assertEquals("on b2", 0f, away(1), 0.5f)
        assertEquals("no card of c was landed on", emptyList<String>(),
            sent("selectWindow").filter { it.contains("\"session\":\"c\"") })
        // A notch away lands b1 again, not b's New Tab card.
        turn(v = 1f)
        settle()
        assertEquals("on b1", 0f, away(0), 0.5f)
    }

    @Test fun turningFastGoesCardByCardAndLandsOnTheLastCardAimed() {
        globalStage(orderOf(rowA, rowB, rowC, shown = 1), showing(abc, "a", "a2"))
        // Three notches turned before the row has moved a frame: each lands the card after the one the last throw is
        // still on its way to — the places 2, 3, 4 — and the row rests on b2, which is shown.
        turnMidFlight(-1f, -1f, -1f)
        settle()
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b2"}"""), sent("selectWindow"))
        arrive(4, showing(abc, "b", "b2"))
        assertEquals("b", overview.places.session)
        assertEquals("on b2", 0f, away(1), 0.5f)
    }

    @Test fun severalNotchesOfOneReportFromRestLandOnTheEndCardTheyReach() {
        // The shown session b stands between a and c, the row on b1: away from the user, past its own cards, the
        // row's first place is a1, a tab of another session. Around b the places are -2 a1, -1 a2, 0 b1 .. 5 c+.
        globalStage(orderOf(rowA, rowB, rowC, shown = 3), showing(abc, "b", "b1"))
        // One report of four notches would be place -4, past the end: the row lands on the end card, a1, and shows
        // it, instead of being pulled past the end and standing there with the server still showing b.
        compose.runOnUiThread {
            check(view.dispatchGenericMotionEvent(scroll(4f, 0f, view.width / 2f, view.height / 2f)))
        }
        settle()
        assertEquals(listOf("""{"op":"selectWindow","session":"a","window":"a1"}"""), sent("selectWindow"))
        arrive(0, showing(abc, "a", "a1"))
        assertEquals("a", overview.places.session)
        assertEquals("on a1, the end card", 0f, away(0), 0.5f)
    }

    @Test fun severalNotchesPastTheEndOfOneReportWhileTheRowStillTravelsLandTheEndCard() {
        // The sessions a and b, the row on a2. One notch towards the user, then a report of five more while the row
        // is still on its way: seven would be past b's New Tab card, the row's end. The row lands on that end card,
        // not pulled back by the throw the report interrupted.
        globalStage(orderOf(rowA, rowB, shown = 1), showing(ab, "a", "a2"))
        turnMidFlight(-1f, -5f)
        settle()
        assertEquals("on b's New Tab card, the end", 0f, away(5), 0.5f)
    }

    @Test fun aSidewaysNotchTurnsACardEvenWhenTheAxesNotchPxDiffer() {
        // A device may set the two axes' notch px differently: the wheel counts notches, so a notch of either axis is
        // still a card. Here the sideways factor is half the vertical one.
        val configuration = ViewConfiguration.get(ApplicationProvider.getApplicationContext())
        ReflectionHelpers.setField(configuration, "mVerticalScrollFactor", 168f)
        ReflectionHelpers.setField(configuration, "mHorizontalScrollFactor", 84f)
        stage()
        assertEquals(84f, ViewConfiguration.get(view.context).scaledHorizontalScrollFactor, 0f)
        turn(h = 1f)
        settle()
        assertEquals("the sideways notch is a card", 0f, away(2), 0.5f)
    }

    @Test fun aWheelOverTheOpenOverviewIsConsumedAndLeavesNothingBehindToScroll() {
        stage()
        turn(v = -1f)
        settle()
        assertEquals("the row turned", 0f, away(2), 0.5f)
        assertEquals("the event arrived consumed at what is behind", emptyList<Float>(), unconsumedScrolls)
    }

    @Test fun aTurnWhileTheOverviewIsClosingIsConsumedButTurnsNothing() {
        stage()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { overview.close() }
        assertFalse("the overview is closing", overview.isOpen)
        assertTrue("it still shows", overview.showing)
        compose.runOnUiThread {
            check(view.dispatchGenericMotionEvent(scroll(-1f, 0f, view.width / 2f, view.height / 2f)))
        }
        var threw = true
        compose.runOnUiThread { threw = overview.rowMoving }
        compose.mainClock.autoAdvance = true
        assertFalse("the turn while closing throws no row", threw)
        assertEquals("the event was still the showing stage's", emptyList<Float>(), unconsumedScrolls)
        settle()
    }

    private companion object {
        const val NoHaptic = -1
    }
}
