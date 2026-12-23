package io.github.yhzion.velo.ui

import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.awaitFirstDial
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.feelConstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
 * The overview's row walks every tab of every session of every connected remote (#508). The stage ([TabStage]) is drawn
 * over a connection of the shadow core, with an order the test chose ([FakeGlobalTabRules], never the order's rules
 * again): the remote r1 has the sessions a (shown) and b, the remote r2 the session c. The last test draws the whole
 * workspace over two remotes of an [AppController], since going to another remote is the workspace's.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowEndPullNative::class], instrumentedPackages = [CorePackage])
class OverviewGlobalRowTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var conn: HostConnection? = null
    private var app: AppController? = null
    private lateinit var overview: OverviewState
    private lateinit var view: View
    private var haptics by mutableStateOf(true)
    /** The order of now, which the stage reads as the workspace's derived order. */
    private var live by mutableStateOf(GlobalOrder.Empty)
    private val tabRules = FakeGlobalTabRules()
    /** Each place of another remote the row asked the workspace to show, with what it handed on. */
    private val elsewhere = mutableListOf<Pair<GlobalSlot, Arrival?>>()

    private fun window(id: String) = WindowInfo(id, label = id, layout = LayoutNode(block = "block:$id"))
    private fun tab(id: String, shown: Boolean = false) = TabInfo(id, label = "tab $id", panes = 1, program = "zsh", cwd = "~/src", block = "block:$id", active = shown)

    private val sessionA = SessionInfo("a", "alpha", listOf(tab("a1"), tab("a2", shown = true)))
    private val sessionB = SessionInfo("b", "beta", listOf(tab("b1", shown = true), tab("b2")))
    /** r1 shows the session a and its tab a2. */
    private val onA = UiState(status = "connected", server = "one", sessions = listOf(sessionA, sessionB), session = "a",
        windows = listOf(window("a1"), window("a2")), window = "a2", focused = "block:a2")
    /** r1 once the server shows the session b and its tab [shown]. */
    private fun onB(shown: String) = onA.copy(session = "b", windows = listOf(window("b1"), window("b2")), window = shown, focused = "block:$shown")
    private val other = UiState(status = "connected", server = "two", sessions = listOf(SessionInfo("c", "gamma", listOf(tab("c1", shown = true)))),
        session = "c", windows = listOf(window("c1")), window = "c1", focused = "block:c1")
    /** r1 shows the session a, whose tabs are known and empty: its New Tab card is the shown place (D5). */
    private val onEmptyA = UiState(status = "connected", server = "one", sessions = listOf(SessionInfo("a", "alpha", emptyList()), sessionB),
        session = "a", windows = emptyList(), window = null, focused = null)

    /** An order of [sessions], each a remote, a session and its tabs, with every session's New Tab card. */
    private fun orderOf(vararg sessions: Triple<String, String, List<String>>, shown: Int = 0) = GlobalOrder(
        sessions.withIndex().flatMap { (group, s) -> (s.third + null).map { GlobalSlot(s.first, s.second, it, group) } }, shown)
    private fun tabsOnly(order: GlobalOrder) = order.copy(slots = order.slots.filter { it.tab != null }, shown = -1)

    private val a = Triple("r1", "a", listOf("a1", "a2"))
    private val b = Triple("r1", "b", listOf("b1", "b2"))
    private val c = Triple("r2", "c", listOf("c1"))
    /** a1 a2 a+ | b1 b2 b+ | c1 c+: the row's places 0 1 2 | 3 4 5 | 6 7 around the session a. */
    private val all = orderOf(a, b, c, shown = 1)

    @Before fun forget() = ShadowVeloCore.commands.clear()

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
        ShadowVeloCore.commands.clear()
    }

    /** The frames and the device's clock go on by [ms]: the row knows that it rests by the device's clock ([RowMotionClock]). */
    private fun settle(ms: Long = 700) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ROW_QUIET_MS * 2)
        compose.waitForIdle()
    }

    /**
     * The stage alone, open, over r1 with the order [order]. With [arrival] r1 is the remote a row on another one came
     * to rest on: its overview is open from the first frame and waits for the session landed on.
     */
    private fun stage(order: GlobalOrder, state: UiState = onA, arrival: Arrival? = null, open: Boolean = true,
                      showNewTabCard: Boolean = true, showNewSessionChip: Boolean = true): HostConnection {
        live = order
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val source = GlobalSource(
            rules = tabRules, order = { live }, active = { "r1" },
            card = card@{ slot ->
                val of = if (slot.remote == "r1") c.state else other
                val session = of.sessions.firstOrNull { it.id == slot.session } ?: return@card null
                val row = slot.tab?.let { tabOf(of, slot.session, it) ?: return@card null }
                OtherCard(row, connected = true, ActivityReadState(), remote = if (slot.remote == "r1") "one" else "two", session = session.label)
            },
            elsewhere = { slot, arrival -> elsewhere += slot to arrival; true },
            pageOrder = { live.copy(slots = live.slots.filter { it.tab != null }) },
        )
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            val input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(c, remember { OverviewCarry().also { it.next = arrival } }, source) {}
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.fillMaxSize()) {
                        val now = c.state
                        val selected = shownWindow(now)
                        val strip = remember {
                            StripSource(remotes = {
                                stripRemotes(listOf(
                                    StripRemote("r1", "one", active = true, connected = true, chips = sessionChips(c.state) { false }, icon = ""),
                                    StripRemote("r2", "two", active = false, connected = true, chips = sessionChips(other) { false }, icon = ""),
                                ), overview.chosen)
                            }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> })
                        }
                        if (selected != null || sessionWithoutTabs(now, now.session)) TabStage(c, now, selected, overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                            controls = true, haptics = haptics, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                            grid = false, fontSize = 13f, showNewTabCard = showNewTabCard, showNewSessionChip = showNewSessionChip)
                    }
                }
            }
        }
        if (arrival != null) {
            // The session landed on is awaited for a time: the test goes on within it.
            compose.waitForIdle()
            assertEquals("the overview is open", 1f, overview.progress, 0f)
            return c
        }
        settle()
        if (!open) return c
        compose.runOnIdle { overview.open() }
        settle()
        assertEquals("the overview is open", 1f, overview.progress, 0f)
        ShadowVeloCore.commands.clear()
        forgetHaptic()
        return c
    }

    private fun measures() = checkNotNull(overview.stage)
    private fun box(index: Int) = cardBox(index, overview.rowAnchor(), overview.progress, overview.scroll, measures())
    /** How far the row is from resting on the place [index], in px. */
    private fun away(index: Int) = cardScroll(index, overview.rowAnchor(), measures()) - overview.scroll

    /**
     * One finger drags the row by [dx] px ([steps] moves), rests, and lets go: the row then rests on the card nearest.
     * [during] runs after each move, while the finger is down; [held] once, after the last move, while it still is;
     * [let] at once after the finger let go, before the next frame of the row. [cancelled]: the system takes the touch.
     */
    private fun drag(dx: Float, steps: Int = 8, cancelled: Boolean = false, held: () -> Unit = {}, let: () -> Unit = {}, during: () -> Unit = {}) {
        val node = compose.onNodeWithTag("overview-stage")
        // The first move only says that the finger scrolls: the row follows from the next one.
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop + 2f
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); advanceEventTime(16); moveBy(Offset(Math.signum(dx) * slop, 0f)) }
        repeat(steps) {
            node.performTouchInput { advanceEventTime(16); moveBy(Offset(dx / steps, 0f)) }
            compose.waitForIdle()
            during()
        }
        held()
        compose.waitForIdle()
        // A cancelled touch ends at the time of its last move: the finger rests first, so the row is thrown at no speed.
        if (cancelled) node.performTouchInput { repeat(6) { advanceEventTime(70); moveBy(Offset.Zero) } }
        compose.mainClock.autoAdvance = false
        node.performTouchInput { advanceEventTime(400); if (cancelled) cancel() else up() }
        compose.runOnUiThread { let() }
        compose.mainClock.autoAdvance = true
        settle()
    }

    /** The finger takes the row to the place [index] and lets go there. */
    private fun dragTo(index: Int, during: () -> Unit = {}) = drag(-away(index), during = during)

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    private fun sent(op: String) = ShadowVeloCore.commands.filter { it.contains("\"op\":\"$op\"") }

    private fun currentChips(): List<Pair<String, String>> {
        var chips = emptyList<Pair<String, String>>()
        compose.runOnIdle {
            val front = overview.frontSession.takeIf { overview.chosen == null }
            val remotes = stripRemotes(listOf(
                StripRemote("r1", "one", active = true, connected = true, chips = sessionChips(checkNotNull(conn).state) { false }, icon = ""),
                StripRemote("r2", "two", active = false, connected = true, chips = sessionChips(other) { false }, icon = ""),
            ))
            val shown = if (front != null) stripFront(remotes, front.first, front.second) else remotes
            chips = shown.flatMap { r -> r.chips.filter { it.current }.map { r.id to it.id } }
        }
        return chips
    }

    @Test fun oneSessionRowIsUnchanged() {
        // One remote with one session: the order holds the shown session's places alone.
        stage(orderOf(a, shown = 1), onA.copy(sessions = listOf(sessionA)))
        val m = measures()
        assertNull("no session stands beside the shown one", m.row)
        assertEquals(OrderPlaces.alone(3, "r1", "a"), overview.places)
        // The cards are a pitch apart, as before: the tabs and the New Tab card, around the shown tab.
        val left = m.width * (1 - m.measures.cardScale) / 2
        for (index in 0..2) assertEquals("card $index", left + (index - 1) * m.measures.pitch - overview.scroll, box(index).left, 0.01f)
        assertEquals("the row ends on its New Tab card", cardScroll(0, 1, m)..cardScroll(2, 1, m), scrollBounds(3, 1, m))
        // Nothing but the session's own cards is drawn.
        compose.onAllNodesWithContentDescription("session", substring = true).fetchSemanticsNodes()
            .forEach { node -> assertFalse("no card of another session", node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { " on " in it && "New Tab" in it }) }
        assertEquals(emptyList<Int>(), nearOthers(overview.places, overview.rowAnchor(), overview.scroll, m))
        // A card is picked up after a long press, and that is felt as it was.
        forgetHaptic()
        val node = compose.onNodeWithTag("overview-stage")
        node.performTouchInput { down(Offset(width / 2f, height / 2f)) }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertEquals("the card that is picked up", HapticFeedbackConstants.LONG_PRESS, lastHaptic())
        node.performTouchInput { up() }
        settle()
        assertEquals("nothing was sent", emptyList<String>(), ShadowVeloCore.commands.filter { "selectWindow" in it || "newWindow" in it })
        // The row of one session ticks from card to card and feels its ends too (D4).
        fun pulled(dx: Float): Int {
            forgetHaptic()
            compose.runOnIdle { overview.scrollBy(dx, pull = true) }
            compose.waitForIdle()
            return lastHaptic()
        }
        assertEquals("a2 to a1", wheelTickFeedback(34), pulled(away(0)))
        assertEquals("past the first card", wheelEndFeedback(34), pulled(-12 * view.context.resources.displayMetrics.density))
        assertEquals("a1 to a2", wheelTickFeedback(34), pulled(away(1)))
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        // A card lifted past the way to its close is felt at the threshold, and flies off with the confirm, as before.
        forgetHaptic()
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); repeat(8) { advanceEventTime(16); moveBy(Offset(0f, -height / 12f)) } }
        compose.waitForIdle()
        assertEquals("the threshold", feelConstant(Feel.ThresholdOn, 34), lastHaptic())
        node.performTouchInput { advanceEventTime(16); up() }
        compose.waitForIdle()
        assertEquals("the card that flies off", feelConstant(Feel.Confirm, 34), lastHaptic())
        settle()
    }

    @Test fun sessionsAreSeparatedBySessionGap() {
        stage(all)
        val m = measures()
        val density = view.context.resources.displayMetrics.density
        val cardGap = 24 * density
        val sessionGap = 64 * density
        assertEquals(RowGroups(before = emptyList(), own = 3, after = listOf(3, 2), gap = sessionGap), m.row)
        assertEquals(cardGap, m.cardGap, 0.01f)
        fun gap(index: Int) = box(index + 1).left - box(index).right
        // Within a session, 24 dp; between two sessions, and between two remotes, 64 dp.
        for (index in listOf(0, 1, 3, 4, 6)) assertEquals("inside a session, after $index", cardGap, gap(index), 0.01f)
        for (index in listOf(2, 5)) assertEquals("between sessions, after $index", sessionGap, gap(index), 0.01f)
        // The row rests on every card, with the card in the middle of the pane area.
        for (index in 0..7) assertEquals("card $index centred", (m.width - (box(index).right - box(index).left)) / 2,
            cardBox(index, overview.rowAnchor(), 1f, cardScroll(index, overview.rowAnchor(), m), m).left, 0.01f)
        assertEquals(cardScroll(0, 1, m)..cardScroll(7, 1, m), scrollBounds(3, 1, m))
        // The same around another session: the cards before the shown one stand below 0.
        val around = orderPlaces(all, "r1", "b", 3)
        assertEquals(-3, around.first)
        assertEquals(4, around.last)
        val other = m.copy(row = around.groups(sessionGap))
        assertEquals(sessionGap, cardBox(0, 0, 1f, 0f, other).left - cardBox(-1, 0, 1f, 0f, other).right, 0.01f)
        assertEquals(cardGap, cardBox(-1, 0, 1f, 0f, other).left - cardBox(-2, 0, 1f, 0f, other).right, 0.01f)
        assertEquals(sessionGap, cardBox(3, 0, 1f, 0f, other).left - cardBox(2, 0, 1f, 0f, other).right, 0.01f)
    }

    @Test fun newTabCardEndsEachSession() {
        val c = stage(all)
        // Every session's places end on its New Tab card: the shown session's own, and the others'.
        assertEquals(listOf("a1", "a2", null, "b1", "b2", null, "c1", null), (0..7).map { overview.slotAt(it)?.tab })
        assertEquals(listOf("a", "a", "a", "b", "b", "b", "c", "c"), (0..7).map { overview.slotAt(it)?.session })
        // The row at b's New Tab card: it is drawn, and a screen reader hears whose it is.
        dragTo(5)
        assertEquals(GlobalSlot("r1", "b", null, 1), overview.front)
        assertEquals("the row rests on it", 0f, away(5), 0.5f)
        compose.onNodeWithContentDescription("New Tab in session beta on one").assertExists()
        // The row that came to rest on it by the hand sends nothing (D4); a tap makes a tab in that session, which the
        // core then shows.
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset(width / 2f, height / 2f)); up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","session":"b"}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), sent("selectWindow"))
        assertTrue("the overview stays until the tab has come", overview.isOpen)
        // The server shows b with its new tab: the overview closes into it.
        compose.runOnIdle {
            c.publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = sessionB.tabs.orEmpty().map { it.copy(active = false) } + tab("b3", shown = true))),
                session = "b", windows = listOf(window("b1"), window("b2"), window("b3")), window = "b3", focused = "block:b3"))
        }
        settle(1_500)
        assertEquals("closed into the new tab", 0f, overview.progress, 0f)
        // Another remote's New Tab card: that remote is gone to and makes the tab; the overview is not open there.
        elsewhere.clear()
        compose.runOnIdle { overview.open() }
        settle()
        val place = checkNotNull(overview.places.indexOf(GlobalSlot("r2", "c", null, 0)))
        compose.runOnIdle { overview.pickOther(place) }
        assertEquals(listOf(GlobalSlot("r2", "c", null, 2) to null), elsewhere.toList())
    }

    @Test fun frontChipFollowsTheSession() {
        stage(all)
        assertEquals("the shown session's chip", listOf("r1" to "a"), currentChips())
        // While the finger moves the row, the chip is that of the card in front.
        val seen = mutableListOf<Pair<String, String>>()
        drag(-away(3)) { seen += currentChips() }
        assertTrue("the chip was a's, then b's, under the finger: $seen", seen.first() == ("r1" to "a") && seen.last() == ("r1" to "b"))
        // On to the other remote's session: its chip, on its remote, and no chip of the active one.
        compose.runOnIdle { overview.scrollBy(away(7)) }
        compose.waitForIdle()
        assertEquals(GlobalSlot("r2", "c", null, 2), overview.front)
        assertEquals("a New Tab card's session has the chip too", listOf("r2" to "c"), currentChips())
        compose.runOnIdle { overview.scrollBy(away(0)) }
        compose.waitForIdle()
        assertEquals(listOf("r1" to "a"), currentChips())
        // The strip draws it so.
        compose.runOnIdle { overview.scrollBy(away(6)) }
        compose.waitForIdle()
        val selected = compose.onAllNodesWithContentDescription("Session", substring = true).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
            .map { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString() }
        assertEquals(listOf("Session gamma on two, 1 tab"), selected)
    }

    @Test fun landingOnAnotherSessionSelectsIt() {
        val c = stage(all)
        // The row comes to rest on a's own New Tab card: nothing is sent.
        dragTo(2)
        assertEquals(GlobalSlot("r1", "a", null, 0), overview.front)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands)
        // And on b's second tab: one selectWindow names the session and the tab (D4), and the overview stays open.
        dragTo(4)
        assertEquals(GlobalSlot("r1", "b", "b2", 1), overview.front)
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b2"}"""), ShadowVeloCore.commands.toList())
        assertEquals(emptyList<Pair<GlobalSlot, Arrival?>>(), elsewhere.toList())
        assertEquals(1f, overview.progress, 0f)
        val before = box(4)
        // The server shows it: b's cards are the row's own now, and every card stays where it stood.
        live = orderOf(a, b, this.c, shown = 4)
        compose.runOnIdle { c.publish(onB("b2")) }
        settle()
        assertEquals(1f, overview.progress, 0f)
        assertEquals("b", overview.places.session)
        assertEquals(listOf("b1", "b2"), overview.tabs)
        assertEquals(GlobalSlot("r1", "b", "b2", 1), overview.front)
        assertEquals("the card landed on did not move", before.left, box(1).left, 0.5f)
        assertEquals(before.top, box(1).top, 0.5f)
        assertEquals("a's cards stand before b's now", listOf("a1", "a2", null), (-3..-1).map { overview.slotAt(it)?.tab })
        assertEquals("nothing more was sent", 1, ShadowVeloCore.commands.size)
        // A tab of the shown session it rests on is not selected, as before.
        ShadowVeloCore.commands.clear()
        dragTo(0)
        assertEquals(GlobalSlot("r1", "b", "b1", 1), overview.front)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands)
    }

    @Test fun landingOnAGoneSlotStays() {
        val c = stage(all)
        // While the finger holds the row on c's tab, its remote goes: the card stays under the finger.
        drag(-away(6), held = {
            live = orderOf(a, b, shown = 1)
            compose.waitForIdle()
            assertEquals("the card stays under the finger", GlobalSlot("r2", "c", "c1", 2), overview.front)
        })
        // Nothing is sent, nothing is gone to, and the row goes back to the tab shown.
        assertEquals(emptyList<String>(), ShadowVeloCore.commands)
        assertEquals(emptyList<Pair<GlobalSlot, Arrival?>>(), elsewhere.toList())
        assertEquals(GlobalSlot("r1", "a", "a2", 0), overview.front)
        assertEquals("on the shown tab's card", 0f, away(1), 0.5f)
        assertEquals("the row has the cards of now", 5, overview.places.last)
        // A tab that closed under the finger, in a session of this remote, is not selected either.
        drag(-away(4), held = { live = orderOf(a, Triple("r1", "b", listOf("b1")), shown = 1) })
        assertEquals(emptyList<String>(), ShadowVeloCore.commands)
        assertEquals(GlobalSlot("r1", "a", "a2", 0), overview.front)
        // A place the order never had is no place to land on.
        assertFalse(overview.land(GlobalSlot("r1", "zz", "z1", 9)))
        assertEquals(emptyList<String>(), ShadowVeloCore.commands)
        // Nor is anything sent while the server cannot hear it: the row goes back to the tab shown.
        live = all
        settle()
        compose.runOnIdle { c.publish(onA.copy(status = "reconnecting")) }
        settle()
        assertFalse("the server cannot hear", c.connected)
        dragTo(4)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        assertEquals(GlobalSlot("r1", "a", "a2", 0), overview.front)
    }

    /**
     * The session shown has no tab: the row still draws (#520), its front card that session's New Tab card (D5) and the
     * other sessions' cards beside it, with the row's gaps (#508).
     */
    @Test fun theRowOfASessionWithoutATabOpensOnItsNewTabCard() {
        stage(orderOf(Triple("r1", "a", listOf()), b, c), onEmptyA)
        val m = measures()
        val density = view.context.resources.displayMetrics.density
        val cardGap = 24 * density
        val sessionGap = 64 * density
        assertEquals(RowGroups(before = emptyList(), own = 1, after = listOf(3, 2), gap = sessionGap), m.row)
        // The row's places: the empty session's New Tab card first, then the sessions with tabs, each ended by its own.
        assertEquals(listOf("a", "b", "b", "b", "c", "c"), (0..5).map { overview.slotAt(it)?.session })
        assertEquals(listOf(null, "b1", "b2", null, "c1", null), (0..5).map { overview.slotAt(it)?.tab })
        assertEquals(GlobalSlot("r1", "a", null, 0), overview.front)
        assertEquals("the row is built around the New Tab card", 0, overview.rowAnchor())
        // The same gaps as on a row of tabs: the session's card gap within a session, the session gap between sessions.
        fun gap(index: Int) = box(index + 1).left - box(index).right
        assertEquals("between the empty session's card and b's first", sessionGap, gap(0), 0.01f)
        assertEquals("within b", cardGap, gap(1), 0.01f)
        assertEquals("within b", cardGap, gap(2), 0.01f)
        assertEquals("between b's New Tab card and c's first", sessionGap, gap(3), 0.01f)
        assertEquals(cardScroll(0, 0, m)..cardScroll(5, 0, m), scrollBounds(1, 0, m))
        // A screen reader hears the shown session's New Tab card, and the cards of the sessions beside it with theirs.
        compose.onNodeWithContentDescription("New Tab").assertExists()
        compose.onNodeWithContentDescription("tab b1, session beta on one").assertExists()
        // The strip still works: the empty session's chip is the current one, and it counts no tab.
        assertEquals("the shown session's chip", listOf("r1" to "a"), currentChips())
        val selected = compose.onAllNodesWithContentDescription("Session", substring = true).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
            .map { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString() }
        assertEquals(listOf("Session alpha, no tabs"), selected)
    }

    /** A swipe of the row of a session without a tab moves and lands as it does from a row of tabs (#508, #520). */
    @Test fun aSwipeFromASessionWithoutATabLandsAsFromAnyRow() {
        stage(orderOf(Triple("r1", "a", listOf()), b, c), onEmptyA)
        // While the finger moves the row, the chip is that of the card in front: the empty session's, then b's.
        val seen = mutableListOf<Pair<String, String>>()
        drag(-away(1)) { seen += currentChips() }
        assertTrue("the chip was a's, then b's, under the finger: $seen", seen.first() == ("r1" to "a") && seen.last() == ("r1" to "b"))
        // The row came to rest on b's first tab: one selectWindow names the session and the tab (D4), and it stays open.
        assertEquals(GlobalSlot("r1", "b", "b1", 1), overview.front)
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b1"}"""), ShadowVeloCore.commands.toList())
        val c = checkNotNull(conn)
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnIdle { c.publish(onB("b1")) }
        settle()
        assertEquals("b", overview.places.session)
        assertEquals(listOf("b1", "b2"), overview.tabs)
        // The row rests on b's New Tab card, the place after its tabs now, as it may on any (#508), and nothing is
        // sent: a New Tab card is no tab.
        ShadowVeloCore.commands.clear()
        dragTo(2)
        assertEquals(GlobalSlot("r1", "b", null, 1), overview.front)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
    }

    /** Shown again, the session without a tab has its New Tab card back at once, and the card still makes a tab (#520). */
    @Test fun shownAgainASessionWithoutATabHasItsNewTabCardBack() {
        val c = stage(orderOf(Triple("r1", "a", listOf()), b, c), onEmptyA)
        dragTo(1)
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnIdle { c.publish(onB("b1")) }
        settle()
        // The empty session's chip asks for it: its row is its New Tab card, which drops in with no tab to wait for.
        compose.runOnIdle { overview.showSession("a") }
        live = orderOf(Triple("r1", "a", listOf()), b, this.c)
        compose.runOnIdle { c.publish(onEmptyA) }
        settle(1_500)
        assertEquals("a", overview.places.session)
        assertEquals(GlobalSlot("r1", "a", null, 0), overview.front)
        assertEquals("on the New Tab card", 0f, away(0), 0.5f)
        // The card takes the tap: a tab is made in the session it stands for.
        ShadowVeloCore.commands.clear()
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset(width / 2f, height / 2f)); up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","session":"a"}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), sent("selectWindow"))
    }

    /**
     * The remote a row on another one came to rest on (#523): the card landed on is in the middle from the first frame
     * of its session's row, though the server shows that session with its own tab first and the tab landed on after it.
     */
    @Test fun landingFromAnotherRemoteStandsOnItsCardAtOnce() {
        // r1 still shows the session a as its overview is made; the row came to rest on b's second tab.
        val c = stage(orderOf(a, b, this.c, shown = 1), arrival = Arrival("b", 0, "b2"))
        compose.mainClock.autoAdvance = false
        // The server shows b, with the tab b showed last: the row drops in around b1, and b2's card is in the middle.
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnUiThread { c.publish(onB("b1")) }
        var frames = 0
        while (overview.tabs != listOf("b1", "b2") && frames++ < 10) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
        }
        assertEquals(listOf("b1", "b2"), overview.tabs)
        assertTrue("the row has only begun to drop in: ${overview.drop}", overview.drop > 0.8f)
        assertEquals("b2's card is in the middle on the row's first frame", 0f, away(1), 0.5f)
        val left = box(1).left
        // It stays there while the row drops in, and as the server shows the tab landed on.
        repeat(10) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("frame $it of the drop", left, box(1).left, 0.5f)
        }
        compose.runOnUiThread { c.publish(onB("b2")) }
        live = orderOf(a, b, this.c, shown = 4)
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("frame $it after the tab is shown", left, box(1).left, 0.5f)
        }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(0f, overview.drop, 0f)
        assertEquals("on b2's card", 0f, away(1), 0.5f)
        assertEquals(GlobalSlot("r1", "b", "b2", 1), overview.front)
        assertEquals("the row asked for nothing", emptyList<String>(), sent("selectWindow"))
        // The server's later selections move the row as before.
        compose.runOnIdle { c.publish(onB("b1")) }
        settle()
        assertEquals("the row follows the tab shown", 0f, away(0), 0.5f)
    }

    /**
     * The remote a row landed on shows a session without tabs while the landed session is on its way
     * (#520, #523): that session's New Tab card does not drop in — a tab must not become makeable in
     * a session that was not landed on. When the landed session's row comes, its landed card is in
     * the middle from the first frame, as in #523.
     */
    @Test fun aRemoteShowingATablessSessionWaitsForTheSessionItsRowLandedOn() {
        // r1 shows a session without tabs; the row came to rest on b's second tab.
        val c = stage(orderOf(a, b, this.c, shown = 0), state = onEmptyA, arrival = Arrival("b", 0, "b2"))
        compose.waitForIdle()
        // The tab-less session's row is drawn but not seen: no drop in while b is awaited.
        assertEquals("the tab-less session's row does not drop in while it awaits b", 1f, overview.drop, 0f)
        // The server shows b, with the tab b showed last: the row drops in around b1, and b2's card is in the middle.
        compose.mainClock.autoAdvance = false
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnUiThread { c.publish(onB("b1")) }
        var frames = 0
        while (overview.tabs != listOf("b1", "b2") && frames++ < 10) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
        }
        assertEquals(listOf("b1", "b2"), overview.tabs)
        assertTrue("the row has only begun to drop in: ${overview.drop}", overview.drop > 0.8f)
        assertEquals("b2's card is in the middle on the row's first frame", 0f, away(1), 0.5f)
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(0f, overview.drop, 0f)
        assertEquals("on b2's card", 0f, away(1), 0.5f)
        assertEquals("the row asked for nothing", emptyList<String>(), sent("selectWindow"))
    }

    /**
     * The session a row landed on never comes; the session shown has no tab, and its chip asks for it
     * (#520): the waiting ends, its New Tab card drops in, and the card makes a tab in that session.
     */
    @Test fun aTablessSessionShownWhileAnotherIsAwaitedDropsInWhenItsChipAsks() {
        val c = stage(orderOf(a, b, this.c, shown = 0), state = onEmptyA, arrival = Arrival("b", 0, "b2"))
        // The strip's chip of the session shown asks for it: the waiting ends, and its row drops in.
        compose.runOnIdle { overview.showSession("a") }
        settle(1_200)
        assertEquals("the New Tab card dropped in", 0f, overview.drop, 0f)
        ShadowVeloCore.commands.clear()
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset(width / 2f, height / 2f)); up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","session":"a"}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), sent("selectWindow"))
    }

    /** A touch the system took let nothing go (review of #508): the row lands on no card of another session. */
    @Test fun aCancelledTouchLandsNowhere() {
        stage(all)
        drag(-away(4), cancelled = true)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        assertEquals(emptyList<Pair<GlobalSlot, Arrival?>>(), elsewhere.toList())
        assertEquals("back on the tab shown", GlobalSlot("r1", "a", "a2", 0), overview.front)
        assertEquals(0f, away(1), 0.5f)
        // Nor on a card of another remote.
        drag(-away(6), cancelled = true)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        assertEquals(emptyList<Pair<GlobalSlot, Arrival?>>(), elsewhere.toList())
        // On another session's New Tab card the row may rest, as after a hand.
        drag(-away(5), cancelled = true)
        assertEquals(GlobalSlot("r1", "b", null, 1), overview.front)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
    }

    /** An overview that closes shows the tab it closes into (review of #508): a row still on its way lands on nothing. */
    @Test fun aRowThrownIntoAClosingOverviewLandsNowhere() {
        stage(all)
        // The finger lets go on b's second tab, and the overview is closed before the row's next frame: the row rests
        // there while the overview has only begun to close.
        var onItsWay = false
        drag(-away(4), let = {
            onItsWay = overview.rowMoving
            overview.close()
        })
        assertTrue("the row was on its way as the overview closed", onItsWay)
        settle(1_500)
        assertEquals("closed", 0f, overview.progress, 0f)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        assertEquals(emptyList<Pair<GlobalSlot, Arrival?>>(), elsewhere.toList())
    }

    /** A finger that moved the row and ended as a pinch threw nothing (review of #508): the cards are those of now. */
    @Test fun aRowLeftForAPinchHasTheCardsOfNow() {
        stage(all)
        val node = compose.onNodeWithTag("overview-stage")
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop + 2f
        var held = true
        // One finger moves the row a little; a second one comes, the two close in a little, rest and lift: the overview
        // is open.
        node.performTouchInput {
            down(0, Offset(width * 0.55f, height / 2f)); advanceEventTime(16); moveBy(0, Offset(-slop, 0f))
            repeat(4) { advanceEventTime(16); moveBy(0, Offset(-12f, 0f)) }
            advanceEventTime(16); down(1, Offset(width * 0.35f, height / 2f))
            repeat(6) { advanceEventTime(16); moveBy(0, Offset(-10f, 0f)); moveBy(1, Offset(10f, 0f)) }
            advanceEventTime(400); up(0); up(1)
        }
        compose.runOnUiThread { held = overview.rowMoving }
        settle(1_500)
        assertFalse("the fingers threw no row", held)
        assertTrue("the overview is open", overview.isOpen)
        assertEquals(1f, overview.progress, 0f)
        // The other remote goes: its cards go from the row.
        live = orderOf(a, b, shown = 1)
        settle()
        assertEquals("the row has the cards of now", 5, overview.places.last)
    }

    /** A card that is dragged stays among its session's places (review of #508): the edge scrolls through those alone. */
    @Test fun aDraggedCardsEdgeStaysInItsSession() {
        stage(all)
        val node = compose.onNodeWithTag("overview-stage")
        node.performTouchInput { down(Offset(width / 2f, height / 2f)) }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertNotNull("the card is picked up", overview.tabDrag)
        val m = measures()
        // An edge that scrolls far goes no further than the session's own New Tab card.
        compose.runOnIdle { repeat(40) { overview.scrollBy(m.measures.pitch) } }
        assertEquals("the row ends on a's New Tab card", 0f, away(2), 0.5f)
        compose.runOnIdle { repeat(40) { overview.scrollBy(-m.measures.pitch) } }
        assertEquals(0f, away(0), 0.5f)
        node.performTouchInput { up() }
        settle()
        assertEquals(emptyList<String>(), sent("selectWindow"))
    }

    @Test fun otherSessionCardsTakeTapOnly() {
        val c = stage(all)
        compose.runOnIdle { overview.scrollBy(away(3)) }
        settle()
        val node = compose.onNodeWithTag("overview-stage")
        // A long press on b's card picks nothing up: no card is dragged, nothing is felt.
        forgetHaptic()
        node.performTouchInput { down(Offset(width / 2f, height / 2f)) }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertNull("no card is picked up", overview.tabDrag)
        assertEquals(NoHaptic, lastHaptic())
        node.performTouchInput { up() }
        settle()
        // A finger that goes up on it lifts no card: no tab is closed.
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); repeat(8) { advanceEventTime(16); moveBy(Offset(0f, -height / 12f)) }; up() }
        settle()
        assertEquals(emptyList<String>(), sent("closeWindow"))
        // Its card offers a screen reader a click, and neither a close nor a move.
        val card = compose.onNodeWithContentDescription("tab b1, session beta on one").fetchSemanticsNode()
        assertNotNull(card.config.getOrNull(SemanticsActions.OnClick))
        assertNull(card.config.getOrNull(SemanticsActions.CustomActions))
        assertNull(card.config.getOrNull(SemanticsActions.OnLongClick))
        // A tap shows its tab and the overview closes into it.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { overview.open() }
        settle()
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b1"}"""), ShadowVeloCore.commands.toList())
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnIdle { c.publish(onB("b1")) }
        settle(1_500)
        assertEquals("closed into the tapped tab", 0f, overview.progress, 0f)
        assertEquals("nothing more was sent", 1, ShadowVeloCore.commands.size)
    }

    @Test fun rowFeel() {
        stage(all)
        val tick = wheelTickFeedback(34)
        val boundary = passFeedback(PassFeel.Boundary, 34)
        val end = checkNotNull(wheelEndFeedback(34))
        fun step(to: Int): Int {
            forgetHaptic()
            compose.runOnIdle { overview.scrollBy(away(to), pull = true) }
            compose.waitForIdle()
            return lastHaptic()
        }
        // Within the session a card that comes in front is a light tick (D4: with one session too).
        assertEquals("a2 to a1", tick, step(0))
        assertEquals("a1 to a2", tick, step(1))
        assertEquals("a2 to a's New Tab", tick, step(2))
        // Into another session, and into another remote, the distinct one; and back.
        assertEquals("a to b", boundary, step(3))
        assertEquals("b1 to b2", tick, step(4))
        assertEquals("b's New Tab", tick, step(5))
        assertEquals("b to c on the other remote", boundary, step(6))
        assertEquals("back into b", boundary, step(5))
        // The feel is the rules': what they call a boundary is felt as one.
        tabRules.feels = { _, _ -> PassFeel.Boundary }
        assertEquals(boundary, step(4))
        tabRules.feels = { from, to -> if (from == to) PassFeel.Tick else PassFeel.Boundary }
        // A pull past the last card is felt once, and again only after the row was moved back.
        step(7)
        forgetHaptic()
        val pull = 12 * view.context.resources.displayMetrics.density
        compose.runOnIdle { overview.scrollBy(pull, pull = true) }
        assertEquals("the end", end, lastHaptic())
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(pull, pull = true) }
        assertEquals("once", NoHaptic, lastHaptic())
        // A finger that trembles at the end and pulls on feels it once, as on the wheel.
        compose.runOnIdle { overview.scrollBy(-1f, pull = true); overview.scrollBy(pull, pull = true) }
        assertEquals("once, though the row came a px back", NoHaptic, lastHaptic())
        step(6)
        step(7)
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(pull, pull = true) }
        assertEquals("again after the row came back", end, lastHaptic())
        // And past the first card.
        step(0)
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(-pull, pull = true) }
        assertEquals("the first card's end", end, lastHaptic())
        // A row that is moved for the user (an edge under a dragged card) pulls nothing.
        step(1)
        step(0)
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(-pull) }
        assertEquals(NoHaptic, lastHaptic())
        // With Haptic feedback off nothing is felt.
        haptics = false
        compose.waitForIdle()
        assertEquals(NoHaptic, step(1))
        assertEquals(NoHaptic, step(3))
    }

    private fun workspaceWithTwoRemotes(rules: FakeGlobalTabRules, pages: Boolean, showNewTabCard: Boolean = true, showNewSessionChip: Boolean = true): AppController {
        // The workspace over two remotes, with the order the test chose.
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), rules)
            .also { this.app = it }
        app.settings.saveOverviewNewTabCard(showNewTabCard)
        app.settings.saveOverviewNewSessionChip(showNewSessionChip)
        app.addRemote("one", "https://one.example.ts.net")
        app.addRemote("two", "https://two.example.ts.net")
        val (first, second) = app.rows
        val one = checkNotNull(app.connectionOf(first))
        val two = checkNotNull(app.connectionOf(second))
        app.activate(first.url)
        one.publish(onA.copy(sessions = listOf(sessionA)))
        two.publish(other)
        // a1 a2 a+ | c1 c+: the other remote's tab is the fourth card.
        rules.order = orderOf(Triple(first.id, "a", listOf("a1", "a2")), Triple(second.id, "c", listOf("c1")), shown = 1)
        if (pages) rules.order = rules.order.copy(slots = rules.order.slots.filter { it.tab != null })
        compose.setContent {
            view = LocalView.current
            val active = checkNotNull(app.active)
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules(), LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, active, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        assertSame(one, app.active)
        return app
    }

    @Test fun landingOnAnotherRemoteActivatesIt() {
        val rules = FakeGlobalTabRules()
        val app = workspaceWithTwoRemotes(rules, pages = false)
        val (first, second) = app.rows
        val two = app.connectionOf(second)
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        // The workspace asked the rules for the order of every remote's tabs, with the New Tab cards.
        assertTrue("the order was asked for: ${rules.inputs.lastOrNull()}", rules.inputs.lastOrNull().orEmpty().let { "\"newTabs\":true" in it && first.id in it && second.id in it })
        compose.onNodeWithContentDescription("Session alpha, 2 tabs").assert(isSelected())
        ShadowVeloCore.commands.clear()
        // The finger takes the row to the other remote's card and lets go on it.
        val stage = compose.onNodeWithTag("overview-stage").fetchSemanticsNode().boundsInRoot
        // Its card stands beyond the pane area's edge still: brought to the area's left edge, it is the card nearest the middle.
        val card = compose.onNodeWithContentDescription("tab c1, session gamma on two").fetchSemanticsNode().positionInRoot
        drag(stage.left - card.x)
        // That remote is the active one now, and was told to show the tab, with its session.
        assertSame("the other remote is active", two, app.active)
        assertEquals(listOf("""{"op":"selectWindow","session":"c","window":"c1"}"""), sent("selectWindow"))
        assertEquals(emptyList<String>(), sent("selectSession"))
        // Its overview is open, as after a chip of its strip: its session has the chip, and the first remote's cards
        // stand beside its own.
        settle(1_500)
        compose.onNodeWithContentDescription("Session gamma, 1 tab").assert(isSelected())
        compose.onNodeWithContentDescription("New Tab in session alpha on one").assertExists()
        assertEquals("nothing more was sent", 1, sent("selectWindow").size)
    }

    /**
     * The sidebar that covers the panes drops the pane column, and with it the caption's measured room. Closing it
     * while the overview stays open brings the column back with the overview showing: the hidden caption keeps its room.
     */
    @Test fun theOverviewBehindTheCoveringSidebarKeepsTheCaptionRoom() {
        workspaceWithTwoRemotes(FakeGlobalTabRules(), pages = true)
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        val measured = compose.onNodeWithTag("overview-stage").getUnclippedBoundsInRoot()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("overview-stage").assertDoesNotExist()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        assertTrue(compose.onAllNodesWithTag("pane-caption").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("pane-caption-title", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertEquals("the hidden caption kept its room", measured, compose.onNodeWithTag("overview-stage").getUnclippedBoundsInRoot())
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        compose.onNodeWithTag("pane-caption").assertExists()
    }

    /**
     * The workspace itself, on a session whose tabs are known and empty (#520): the row of every tab draws once, over
     * the pane area's own words, with the strip above it once, and the row's New Tab card makes a tab.
     */
    @Test fun theWorkspaceDrawsTheRowOfASessionWithoutATabOnce() {
        val rules = FakeGlobalTabRules()
        val app = workspaceWithTwoRemotes(rules, pages = false)
        val (first, second) = app.rows
        val one = checkNotNull(app.connectionOf(first))
        // The shown session a is one whose tabs are known and empty; the other remote keeps its tab.
        rules.order = orderOf(Triple(first.id, "a", listOf()), Triple(second.id, "c", listOf("c1")))
        compose.runOnIdle {
            one.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = emptyList()), sessionB), windows = emptyList(), window = null, focused = null))
        }
        settle()
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        // The row's front card is the session's New Tab card, with the other remote's cards beside it.
        compose.onNodeWithContentDescription("New Tab").assertExists()
        compose.onNodeWithContentDescription("tab c1, session gamma on two").assertExists()
        // The strip is the row's own, drawn once; the pane area's words gave way to the row.
        assertEquals(1, compose.onAllNodesWithContentDescription("Session alpha, no tabs").fetchSemanticsNodes().size)
        compose.onNodeWithText("No tabs in this session").assertDoesNotExist()
        // The card makes a tab in the session it stands for; the workspace numbers the tab it waits for (#634).
        ShadowVeloCore.commands.clear()
        compose.onNodeWithContentDescription("New Tab").performClick()
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","tag":1,"session":"a"}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), sent("selectWindow"))
    }

    /** The workspace over two remotes, the first showing a session whose tabs are known and empty. */
    private fun tablessWorkspace(): AppController {
        val rules = FakeGlobalTabRules()
        val app = workspaceWithTwoRemotes(rules, pages = false)
        val (first, second) = app.rows
        val one = checkNotNull(app.connectionOf(first))
        rules.order = orderOf(Triple(first.id, "a", listOf()), Triple(second.id, "c", listOf("c1")))
        compose.runOnIdle {
            one.publish(onEmptyA.copy(server = "one"))
        }
        settle()
        return app
    }

    /**
     * In a session without a tab the pane area's own words are the way out while the overview is shut:
     * a finger on New Tab makes a tab, though the row's stage is composed over the words (#520).
     */
    @Test fun theTablessPaneAreasWordsTakeAFingerWhileTheOverviewIsShut() {
        tablessWorkspace()
        compose.onNodeWithText("No tabs in this session").assertExists()
        compose.onNodeWithText("New Tab").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","tag":1}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), sent("selectWindow"))
    }

    /** With the overview out, the row takes the touch: its New Tab card is what makes the tab, not the words' (#520). */
    @Test fun withTheOverviewOpenTheRowTakesTheTouch() {
        tablessWorkspace()
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        compose.onNodeWithText("No tabs in this session").assertDoesNotExist()
        ShadowVeloCore.commands.clear()
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset(width / 2f, height / 2f)); up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","tag":1,"session":"a"}"""), sent("newWindow"))
    }

    /**
     * A remote that is down while it shows a session without a tab (#520): its pane area's words —
     * Reconnect, Show Remotes — take the finger, though the row's stage is composed over them while
     * the overview is shut. (The words' Copy command cannot be offered here: a failure is the core's
     * word, and [HostConnection.failure] is not the test's to set.)
     */
    @Test fun aDownRemoteTablessPaneAreasWordsTakeTheFinger() {
        val app = tablessWorkspace()
        val (first, second) = app.rows
        val one = checkNotNull(app.connectionOf(first))
        compose.runOnIdle {
            one.publish(onEmptyA.copy(server = "one", status = "error"))
        }
        settle()
        // The first dial goes out on another thread. A Reconnect before that joins it, and the count would not show the tap.
        awaitFirstDial(one)
        val dialsBefore = one.dials
        compose.onNodeWithText("Reconnect").performTouchInput { click() }
        compose.waitForIdle()
        // The tap reached the words' button: Reconnect dials again.
        assertEquals(dialsBefore + 1L, one.dials)
        compose.onNodeWithText("Show Remotes").performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithTag("sidebar").assertExists()
    }

    /** Three separate contacts on the closed terminal stage, moving together, then lifting or being cancelled by Android. */
    private fun page(left: Boolean, cancel: Boolean = false, released: () -> Unit = {}, held: () -> Unit = {}) {
        val node = compose.onNodeWithTag("overview-stage")
        node.performTouchInput {
            val from = width * if (left) 0.82f else 0.18f
            val dx = width * if (left) -0.64f else 0.64f
            fun position(id: Int, step: Int) = Offset(from + dx * step / 8, height * (0.4f + id * 0.1f))
            for (id in 0..2) down(id, position(id, 0))
            for (step in 1..8) {
                for (id in 0..2) updatePointerTo(id, position(id, step))
                move()
            }
        }
        compose.waitForIdle()
        held()
        compose.mainClock.autoAdvance = false
        node.performTouchInput {
            if (cancel) cancel() else for (id in 2 downTo 0) up(id)
        }
        compose.runOnUiThread { released() }
        compose.mainClock.autoAdvance = true
        settle()
    }

    @Test fun workspaceSwipesCrossSessionsInBothDirections() {
        val c = stage(all, open = false)
        page(left = true) {
            compose.onNodeWithTag("other-card-tile-b1", useUnmergedTree = true).assertIsDisplayed()
            assertTrue(sent("selectWindow").isEmpty())
        }
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b1"}"""), sent("selectWindow"))
        compose.runOnIdle { c.publish(onB("b1")) }
        settle()
        page(left = false)
        assertEquals("""{"op":"selectWindow","session":"a","window":"a2"}""", sent("selectWindow").last())
        assertEquals(2, sent("selectWindow").size)
        assertFalse(overview.isOpen)
    }

    @Test fun workspacePageCancelsAndNeverSubstitutesANewNeighbor() {
        val connection = stage(all, open = false)
        page(left = true, cancel = true)
        page(left = true) { compose.runOnIdle { live = orderOf(a, c) } }
        assertTrue(sent("selectWindow").isEmpty())
        assertTrue(elsewhere.isEmpty())
        compose.runOnIdle { live = all }
        page(left = true, released = { live = orderOf(a, c) })
        assertTrue(sent("selectWindow").isEmpty())
        assertTrue(elsewhere.isEmpty())
        compose.runOnIdle { live = all }
        page(left = true) { compose.runOnIdle { connection.publish(onA.copy(status = "disconnected")) } }
        assertTrue(sent("selectWindow").isEmpty())
        assertFalse(overview.isOpen)
    }

    @Test fun workspaceWithoutGlobalTabsKeepsLocalPagingAndStopsAtBothEnds() {
        val c = stage(GlobalOrder.Empty, open = false)
        page(left = true)
        assertTrue(sent("selectWindow").isEmpty())
        page(left = false)
        assertEquals(listOf("""{"op":"selectWindow","session":"a","window":"a1"}"""), sent("selectWindow"))
        compose.runOnIdle { c.publish(onA.copy(window = "a1", focused = "block:a1")) }
        settle()
        page(left = false)
        assertEquals(1, sent("selectWindow").size)
    }

    @Test fun workspaceStartsAtTheDrawnWindowWhileServerSelectionIsMissing() {
        // The session list remembers a2. The actual workspace falls back to its first window, a1.
        stage(all, state = onA.copy(window = null), open = false)
        page(left = true)
        assertEquals(listOf("""{"op":"selectWindow","session":"a","window":"a2"}"""), sent("selectWindow"))
    }

    @Test fun workspaceSwipeActivatesTheDestinationRemoteOnlyOnRelease() {
        val rules = FakeGlobalTabRules()
        val app = workspaceWithTwoRemotes(rules, pages = true)
        val (one, two) = app.rows.map { app.connectionOf(it) }
        ShadowVeloCore.commands.clear()
        page(left = true) {
            assertSame(one, app.active)
            assertTrue(sent("selectWindow").isEmpty())
            assertTrue(rules.inputs.any { "\"newTabs\":false" in it })
        }
        assertSame(two, app.active)
        assertEquals(listOf("""{"op":"selectWindow","session":"c","window":"c1"}"""), sent("selectWindow"))
        compose.onNodeWithContentDescription("Session gamma, 1 tab").assertDoesNotExist()
        page(left = true)
        assertEquals(1, sent("selectWindow").size)
        page(left = false)
        assertSame(one, app.active)
        assertEquals("""{"op":"selectWindow","session":"a","window":"a2"}""", sent("selectWindow").last())
        assertEquals(2, sent("selectWindow").size)
    }

    @Test fun workspaceStaysOnItsRemoteWhenTheDestinationDisconnects() {
        val app = workspaceWithTwoRemotes(FakeGlobalTabRules(), pages = true)
        val (one, two) = app.rows.map { checkNotNull(app.connectionOf(it)) }
        ShadowVeloCore.commands.clear()
        // The fake order still names the remote. The final activation must check its live connection.
        page(left = true, released = { two.publish(other.copy(status = "disconnected")) })
        assertSame(one, app.active)
        assertTrue(sent("selectWindow").isEmpty())
    }

    @Test fun hiddenNewTabCardsAndNewSessionChipHaveNoPlacesOrControls() {
        stage(tabsOnly(all), showNewTabCard = false, showNewSessionChip = false)
        assertEquals(2, overview.places.own)
        assertEquals(listOf("a1", "a2", "b1", "b2"), (0..3).map { overview.slotAt(it)?.tab })
        assertTrue(compose.onAllNodesWithContentDescription("New Tab", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithContentDescription("New Session", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { overview.newTab() }
        assertEquals(emptyList<String>(), sent("newWindow"))
        // The place after the shown tabs is another session's tab, not a hidden New Tab card.
        assertEquals("b1", overview.slotAt(2)?.tab)
    }

    @Test fun theRowFocusLightsTheFrontTabAndItsStripChip() {
        stage(all)
        assertEquals(StripFocus("r1", "a", setOf("a2")), overview.focus)
        compose.onNodeWithContentDescription("Session alpha, 2 tabs").assert(isSelected())
        compose.runOnIdle { overview.scrollBy(away(0)) }
        compose.waitForIdle()
        assertEquals(StripFocus("r1", "a", setOf("a1")), overview.focus)
        compose.runOnIdle { overview.scrollBy(away(3)) }
        compose.waitForIdle()
        assertEquals(StripFocus("r1", "b", setOf("b1")), overview.focus)
        compose.onNodeWithContentDescription("Session beta, 2 tabs").assert(isSelected())
        compose.runOnIdle { overview.scrollBy(away(5)) }
        compose.waitForIdle()
        assertEquals(StripFocus("r1", "b", emptySet()), overview.focus)
        compose.onNodeWithContentDescription("Session beta, 2 tabs").assert(isSelected())
    }

    @Test fun anEmptyShownSessionWithOtherCardsShowsThemWithoutTheNotice() {
        val order = GlobalOrder(listOf(
            GlobalSlot("r1", "b", "b1", 0), GlobalSlot("r1", "b", "b2", 0), GlobalSlot("r2", "c", "c1", 1),
        ), -1)
        stage(order, onEmptyA, showNewTabCard = false)
        assertEquals(0, overview.places.own)
        assertEquals(listOf("b1", "b2", "c1"), (0..2).map { overview.slotAt(it)?.tab })
        compose.onNodeWithTag("overview-empty-notice").assertDoesNotExist()
        assertTrue(compose.onAllNodesWithContentDescription("session beta", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun anEmptyShownSessionWithNoCardsShowsTheNoticeOnlyWhileOpen() {
        val empty = UiState(status = "connected", server = "one", sessions = listOf(SessionInfo("a", "alpha", emptyList())),
            session = "a", windows = emptyList(), window = null, focused = null)
        stage(GlobalOrder.Empty, empty, showNewTabCard = false, showNewSessionChip = false, open = false)
        compose.onNodeWithTag("overview-empty-notice").assertDoesNotExist()
        compose.runOnIdle { overview.open() }
        settle()
        compose.onNodeWithTag("overview-empty-notice").assertExists()
        compose.onNodeWithText("No tabs in this session").assertExists()
        compose.onNodeWithContentDescription("Session alpha, no tabs").assertExists()
        assertTrue(compose.onAllNodesWithContentDescription("New Session", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { overview.close() }
        settle()
        compose.onNodeWithTag("overview-empty-notice").assertDoesNotExist()
    }

    @Test fun theWorkspaceDefaultsHideTheCardsAndChipAndPassNewTabsFalseToTheOrder() {
        val rules = FakeGlobalTabRules()
        workspaceWithTwoRemotes(rules, pages = false, showNewTabCard = false, showNewSessionChip = false)
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        assertTrue("newTabs false: ${rules.inputs.lastOrNull()}", rules.inputs.lastOrNull().orEmpty().let { "\"newTabs\":false" in it })
        assertTrue(compose.onAllNodesWithContentDescription("New Tab", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithContentDescription("New Session", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun theCaptionIsHiddenInTheOverviewWithoutMovingTheStage() {
        workspaceWithTwoRemotes(FakeGlobalTabRules(), pages = true)
        compose.onNodeWithTag("pane-caption").assertExists()
        val before = compose.onNodeWithTag("overview-stage").getUnclippedBoundsInRoot()
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        assertTrue(compose.onAllNodesWithTag("pane-caption").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("pane-caption-title", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertEquals(before, compose.onNodeWithTag("overview-stage").getUnclippedBoundsInRoot())
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        compose.onNodeWithTag("pane-caption").assertExists()
        assertEquals(before, compose.onNodeWithTag("overview-stage").getUnclippedBoundsInRoot())
    }

    private companion object {
        const val NoHaptic = -1
    }
}
