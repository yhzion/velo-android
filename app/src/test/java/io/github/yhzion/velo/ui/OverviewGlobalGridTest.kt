package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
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
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 * The overview's grid walks every tab of every session of every connected remote (#509), as the row does (#508): each
 * session starts a new line of cards under a header that names its remote and session. The stage ([TabStage]) is drawn
 * in the grid over a connection of the shadow core, with an order the test chose ([FakeGlobalTabRules]): the remote r1
 * has the sessions a (shown) and b, the remote r2 the session c.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowEndPullNative::class], instrumentedPackages = [CorePackage])
class OverviewGlobalGridTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var conn: HostConnection? = null
    private lateinit var overview: OverviewState
    private lateinit var view: View
    private var haptics by mutableStateOf(true)
    /** The backdrop's text and secondary colours, as the stage draws with them. */
    private var textColour = Color.Unspecified
    private var secondaryColour = Color.Unspecified
    /** The caption type the strip's chips use. */
    private var caption = androidx.compose.ui.text.TextStyle.Default
    /** The order of now, which the stage reads as the workspace's derived order. */
    private var live by mutableStateOf(GlobalOrder.Empty)
    private val tabRules = FakeGlobalTabRules()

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

    /** An order of [sessions], each a remote, a session and its tabs, with every session's New Tab card. */
    private fun orderOf(vararg sessions: Triple<String, String, List<String>>, shown: Int = 0) = GlobalOrder(
        sessions.withIndex().flatMap { (group, s) -> (s.third + null).map { GlobalSlot(s.first, s.second, it, group) } }, shown)

    private val a = Triple("r1", "a", listOf("a1", "a2"))
    private val b = Triple("r1", "b", listOf("b1", "b2"))
    private val c = Triple("r2", "c", listOf("c1"))
    /** a1 a2 a+ | b1 b2 b+ | c1 c+: the grid's places 0 1 2 | 3 4 5 | 6 7 around the session a. */
    private val all = orderOf(a, b, c, shown = 1)

    @Before fun forget() = ShadowVeloCore.commands.clear()

    @After fun destroy() {
        conn?.destroy()
        ShadowVeloCore.commands.clear()
    }

    /** The frames and the device's clock go on by [ms]: the grid knows that it rests by the device's clock ([RowMotionClock]). */
    private fun settle(ms: Long = 700) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ROW_QUIET_MS * 2)
        compose.waitForIdle()
    }

    /** The stage alone, open in the grid, over r1 with the order [order]. [fontSize]: 9 sp makes a grid of one column. */
    private fun stage(order: GlobalOrder, state: UiState = onA, fontSize: Float = 13f): HostConnection {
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
            elsewhere = { _, _ -> true },
        )
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            val input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(c, remember { OverviewCarry() }, source) {}
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects()) {
                VeloTheme(UiSize.Medium) {
                    textColour = VeloTheme.colors.backdrop.text
                    secondaryColour = VeloTheme.colors.backdrop.secondary
                    caption = VeloTheme.type.caption
                    Box(Modifier.fillMaxSize()) {
                        val now = c.state
                        val selected = now.windows.firstOrNull { it.id == now.window }
                        val strip = remember {
                            StripSource(remotes = {
                                stripRemotes(listOf(
                                    StripRemote("r1", "one", active = true, connected = true, chips = sessionChips(c.state) { false }, icon = ""),
                                    StripRemote("r2", "two", active = false, connected = true, chips = sessionChips(other) { false }, icon = ""),
                                ), overview.chosen)
                            }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> })
                        }
                        if (selected != null) TabStage(c, now, selected, overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                            controls = true, haptics = haptics, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                            grid = true, fontSize = fontSize)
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
        return c
    }

    private fun measures() = checkNotNull(overview.stage)
    private fun cells() = checkNotNull(measures().measures.grid)
    private fun box(index: Int) = cardBox(index, overview.rowAnchor(), overview.progress, overview.scroll, measures())
    private fun headerTop(session: Int) = checkNotNull(gridHeaderTop(session, overview.rowAnchor(), overview.progress, overview.scroll, measures()))
    /** How far the grid is from the scroll that brings the place [index] to the middle, in px. */
    private fun away(index: Int) = cardScroll(index, overview.rowAnchor(), measures()) - overview.scroll
    private fun density() = view.context.resources.displayMetrics.density

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    private fun sent(op: String) = ShadowVeloCore.commands.filter { it.contains("\"op\":\"$op\"") }

    /** A tap in the middle of the card at the place [index], which the grid first brings to the middle. */
    private fun tapCard(index: Int) {
        compose.runOnIdle { overview.scrollBy(away(index)) }
        settle()
        val at = box(index)
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset((at.left + at.right) / 2, (at.top + at.bottom) / 2)); up() }
        compose.waitForIdle()
    }

    @Test fun eachSessionStartsANewLineUnderItsHeader() {
        stage(all)
        val m = measures()
        val grid = checkNotNull(m.grid)
        val header = 32 * density()
        assertEquals("the shown session's cards, then b's and c's", GridSpec(grid.columns, grid.pad, grid.gap, grid.top, 3, header, emptyList(), listOf(3, 2)), grid)
        assertNull("the grid is no row", m.row)
        assertEquals(2, grid.columns)
        assertEquals("a session for each", 3, cells().sessions)
        // Each session's first card starts a line in the first column, under its header: the header is 32 dp high and stands a
        // grid gap below the last line of the session before, its card and its name.
        for ((session, first) in listOf(0 to 0, 1 to 3, 2 to 6)) {
            assertEquals("session $session starts in the first column", box(0).left, box(first).left, 0.01f)
            assertEquals("session $session's header is right above its first card", box(first).top - header, headerTop(session), 0.01f)
        }
        for ((session, last) in listOf(1 to 2, 2 to 5)) {
            assertEquals("a gap after the line before session $session", grid.gap, headerTop(session) - (box(last).bottom + m.labelRoom), 0.5f)
        }
        // Within a session the cards go on line by line: a2 beside a1, a's New Tab card on the next line.
        assertEquals(box(0).top, box(1).top, 0.01f)
        assertEquals(cells().rowStep, box(2).top - box(0).top, 0.01f)
        assertEquals(box(0).left, box(2).left, 0.01f)
        // b's last card, alone on its line, does not draw c's first card up beside it.
        assertEquals(box(3).left, box(5).left, 0.01f)
        assertTrue("c starts below b's last line", box(6).top > box(5).bottom)
        // The headers are drawn, each over its session's cards.
        compose.onNodeWithTag("grid-header-r1-a").assertExistsTop(headerTop(0))
        // Around another session: the cards before the shown one stand at the places below 0, under their own header.
        val around = orderPlaces(all, "r1", "b", 3).groups(0f)!!
        val other = m.copy(grid = grid.copy(before = around.before, after = around.after))
        assertEquals(-3, other.grid!!.first)
        assertEquals(4, other.grid!!.last)
        val o = other.measures.grid!!
        assertEquals("a is the first session", 0, o.sessionOf(-3))
        assertEquals("b is shown", 1, o.sessionOf(0))
        assertEquals(cardBox(-3, 0, 1f, 0f, other).left, cardBox(0, 0, 1f, 0f, other).left, 0.01f)
        assertEquals(cardBox(-1, 0, 1f, 0f, other).bottom + other.labelRoom + grid.gap + header, cardBox(0, 0, 1f, 0f, other).top, 0.5f)
        // The grid of one session has no header, and its cards stand as before.
        val alone = m.copy(grid = grid.copy(before = emptyList(), after = emptyList()))
        assertEquals(null, gridHeaderTop(0, 0, 1f, 0f, alone))
        assertEquals(alone.stripRoom + grid.top, cardBox(0, 0, 1f, 0f, alone).top, 0.01f)
        assertEquals(alone.stripRoom + grid.top + cells().rowStep, cardBox(2, 0, 1f, 0f, alone).top, 0.01f)
    }

    /** This header's node stands with its top [top] px down the stage. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsTop(top: Float) {
        val stageTop = compose.onNodeWithTag("overview-stage").fetchSemanticsNode().positionInRoot.y
        assertEquals(top, fetchSemanticsNode().positionInRoot.y - stageTop, 1f)
    }

    @Test fun headerNamesRemoteAndSession() {
        stage(all)
        // `<remote label> · <session label>`, as the strip's chips name them.
        assertEquals("one · alpha", gridHeaderText("one", "alpha"))
        fun text(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
        assertEquals("one · alpha", text("grid-header-r1-a"))
        assertEquals("one · beta", text("grid-header-r1-b"))
        // c's header is out of the pane area until the grid comes to it.
        compose.runOnIdle { overview.scrollBy(away(7)) }
        settle()
        assertEquals("two · gamma", text("grid-header-r2-c"))
        // A screen reader hears each as a heading.
        assertNotNull(compose.onNodeWithTag("grid-header-r2-c").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Heading))
        // The shown session's header is in the text colour, the others' in the secondary one, the strip's caption type.
        fun style(text: String): androidx.compose.ui.text.TextStyle {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            return layouts.single().layoutInput.style
        }
        fun colour(text: String) = style(text).color
        compose.runOnIdle { overview.scrollBy(away(0)) }
        settle()
        assertEquals(textColour, colour("one · alpha"))
        assertEquals(secondaryColour, colour("one · beta"))
        assertTrue("two colours", textColour != secondaryColour)
        assertEquals("the strip's caption type", caption.fontSize, style("one · beta").fontSize)
        assertEquals(caption.fontFamily, style("one · beta").fontFamily)
        // Once b is the shown session, its header is the one in the text colour.
        live = orderOf(a, b, c, shown = 3)
        compose.runOnIdle { checkNotNull(conn).publish(onB("b1")) }
        settle()
        assertEquals(secondaryColour, colour("one · alpha"))
        assertEquals(textColour, colour("one · beta"))
    }

    @Test fun gridFeel() {
        stage(all)
        val tick = wheelTickFeedback(34)
        val boundary = passFeedback(PassFeel.Boundary, 34)
        val end = checkNotNull(wheelEndFeedback(34))
        val lines = cells().lines
        assertEquals("a header and the lines of each session",
            listOf(GridLine(0, true), GridLine(0, false), GridLine(0, false), GridLine(1, true), GridLine(1, false), GridLine(1, false),
                GridLine(2, true), GridLine(2, false)), lines)
        val bounds = compose.runOnIdle { overview.rowBounds() }
        /** The finger moves the grid in small steps to [to]: what is felt at each step, nothing left out. */
        fun walk(to: Float): List<Int> {
            val felt = mutableListOf<Int>()
            compose.runOnIdle {
                val step = 2f * Math.signum(to - overview.scroll)
                while (kotlin.math.abs(to - overview.scroll) > 0.01f) {
                    forgetHaptic()
                    overview.scrollBy(if (kotlin.math.abs(to - overview.scroll) < 2f) to - overview.scroll else step, pull = true)
                    lastHaptic().takeIf { it != NoHaptic }?.let(felt::add)
                }
            }
            return felt
        }
        walk(bounds.start)
        val top = compose.runOnIdle { gridLinesPast(overview.rowAnchor(), overview.scroll, measures()) }
        assertEquals("at the top no line has passed the strip's edge", 0, top)
        // Down the grid: each line that passes up over the strip's bottom edge, once; a header distinctly (the next
        // session), a line of cards lightly (D4: within the session).
        val down = walk(bounds.endInclusive)
        val passed = compose.runOnIdle { gridLinesPast(overview.rowAnchor(), overview.scroll, measures()) }
        assertTrue("the grid passed lines of two sessions at least: $passed", passed >= 5)
        val expected = lines.take(passed).map { if (it.header) boundary else tick }
        assertEquals(expected, down)
        // A pull past the bottom is felt as the end, once.
        val pull = 12 * density()
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(pull, pull = true) }
        assertEquals("the end", end, lastHaptic())
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(pull, pull = true) }
        assertEquals("once", NoHaptic, lastHaptic())
        // Up again: the same lines pass back down over the edge, felt the same.
        assertEquals(expected.reversed(), walk(bounds.start))
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(-pull, pull = true) }
        assertEquals("the top's end", end, lastHaptic())
        // The feel is the rules': what they call a boundary is felt as one.
        tabRules.feels = { _, _ -> PassFeel.Boundary }
        assertEquals(List(passed) { boundary }, walk(bounds.endInclusive))
        tabRules.feels = { from, to -> if (from == to) PassFeel.Tick else PassFeel.Boundary }
        // A grid moved for the user (an edge under a dragged card) is felt as nothing.
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(bounds.start - overview.scroll) }
        assertEquals(NoHaptic, lastHaptic())
        // A grid the finger throws is felt as it goes; one sent to its place for the user (the tab selected) is not.
        walk(bounds.start)
        forgetHaptic()
        compose.runOnIdle { overview.throwRow(0f, to = bounds.endInclusive, lands = true) }
        settle()
        assertEquals("the last line the throw passed", lines[passed - 1].let { if (it.header) boundary else tick }, lastHaptic())
        forgetHaptic()
        compose.runOnIdle { overview.throwRow(0f, to = bounds.start) }
        settle()
        assertEquals(bounds.start, compose.runOnIdle { overview.scroll }, 0.5f)
        assertEquals(NoHaptic, lastHaptic())
        // With Haptic feedback off nothing is felt.
        haptics = false
        compose.waitForIdle()
        assertEquals(emptyList<Int>(), walk(bounds.endInclusive))
    }

    @Test fun gridFeelWithOneSession() {
        // One remote with one session of many tabs (D4): a line of cards that passes the edge is a light tick, and there is
        // no header.
        val many = (1..9).map { "a$it" }
        val state = onA.copy(sessions = listOf(SessionInfo("a", "alpha", many.map { tab(it, shown = it == "a1") })),
            windows = many.map(::window), window = "a1", focused = "block:a1")
        stage(orderOf(Triple("r1", "a", many), shown = 0), state)
        assertEquals(false, measures().grid!!.headed)
        assertEquals(0, compose.onAllNodesWithTag("grid-header-r1-a").fetchSemanticsNodes().size)
        val tick = wheelTickFeedback(34)
        val bounds = compose.runOnIdle { overview.rowBounds() }
        val felt = mutableListOf<Int>()
        compose.runOnIdle {
            overview.scrollBy(bounds.start - overview.scroll)
            while (overview.scroll < bounds.endInclusive - 0.01f) {
                forgetHaptic()
                overview.scrollBy(minOf(2f, bounds.endInclusive - overview.scroll), pull = true)
                lastHaptic().takeIf { it != NoHaptic }?.let(felt::add)
            }
        }
        val passed = compose.runOnIdle { gridLinesPast(overview.rowAnchor(), overview.scroll, measures()) }
        assertTrue("lines passed: $passed", passed >= 2)
        assertEquals(List(passed) { tick }, felt)
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(12 * density(), pull = true) }
        assertEquals("the end", checkNotNull(wheelEndFeedback(34)), lastHaptic())
    }

    @Test fun newTabCardEndsEachSessionInTheGrid() {
        val c = stage(all)
        // Every session's cards end on its New Tab card: the shown session's own, and the others'.
        assertEquals(listOf("a1", "a2", null, "b1", "b2", null, "c1", null), (0..7).map { overview.slotAt(it)?.tab })
        assertEquals(listOf("a", "a", "a", "b", "b", "b", "c", "c"), (0..7).map { overview.slotAt(it)?.session })
        // Each New Tab card is its session's last card: on its own line or after its tabs, before the next session's header.
        assertTrue(box(2).top > box(1).top)
        assertTrue(box(5).top < headerTop(2))
        // b's New Tab card is drawn in the grid, and a screen reader hears whose it is.
        compose.runOnIdle { overview.throwRow(0f, to = cardScroll(5, overview.rowAnchor(), measures()), lands = true) }
        settle()
        compose.onNodeWithContentDescription("New Tab in session beta on one").assertExists()
        assertEquals("a grid that comes to rest by the user's hand lands on nothing", emptyList<String>(), ShadowVeloCore.commands)
        // Nor on another session's tab: the grid has no card in front, and only a tap shows one.
        compose.runOnIdle { overview.throwRow(0f, to = cardScroll(4, overview.rowAnchor(), measures()), lands = true) }
        settle()
        assertEquals(emptyList<String>(), ShadowVeloCore.commands)
        assertEquals(1f, overview.progress, 0f)
        // A tap makes a tab in that session, which the core then shows.
        tapCard(5)
        assertEquals(listOf("""{"op":"newWindow","session":"b"}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), sent("selectWindow"))
        assertTrue("the overview stays until the tab has come", overview.isOpen)
        compose.runOnIdle {
            c.publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = sessionB.tabs.orEmpty().map { it.copy(active = false) } + tab("b3", shown = true))),
                session = "b", windows = listOf(window("b1"), window("b2"), window("b3")), window = "b3", focused = "block:b3"))
        }
        settle(1_500)
        assertEquals("closed into the new tab", 0f, overview.progress, 0f)
        assertEquals("nothing more was sent", 1, ShadowVeloCore.commands.size)
    }

    @Test fun otherSessionCardsInTheGridTakeTapOnly() {
        val c = stage(all)
        compose.runOnIdle { overview.scrollBy(away(3)) }
        settle()
        val at = box(3)
        val middle = Offset((at.left + at.right) / 2, (at.top + at.bottom) / 2)
        val node = compose.onNodeWithTag("overview-stage")
        // A long press on b's card picks nothing up: no card is dragged, nothing is felt.
        forgetHaptic()
        node.performTouchInput { down(middle) }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertNull("no card is picked up", overview.tabDrag)
        assertEquals(NoHaptic, lastHaptic())
        node.performTouchInput { up() }
        settle()
        // A finger that pulls it aside throws no card away: no tab is closed.
        node.performTouchInput { down(middle); repeat(8) { advanceEventTime(16); moveBy(Offset(width / 12f, 0f)) }; up() }
        settle()
        assertEquals(emptyList<String>(), sent("closeWindow"))
        // A tap shows its tab: one selectWindow names the session and the tab (D4), and the overview closes into it.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { overview.open() }
        settle()
        tapCard(3)
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b1"}"""), ShadowVeloCore.commands.toList())
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnIdle { c.publish(onB("b1")) }
        settle(1_500)
        assertEquals("closed into the tapped tab", 0f, overview.progress, 0f)
        assertEquals("nothing more was sent", 1, ShadowVeloCore.commands.size)
    }

    @Test fun aGridAtRestKeepsItsCardWhenOtherSessionsChange() {
        stage(all)
        // The grid rests with c1 in sight. Elsewhere b2 closes: b takes a line less, and c1 stays where it stands.
        compose.runOnIdle { overview.scrollBy(away(6)) }
        settle()
        val stood = box(6).top
        live = orderOf(a, Triple("r1", "b", listOf("b1")), c, shown = 1)
        settle()
        assertEquals("c1, now at the place 5", GlobalSlot("r2", "c", "c1", 2), overview.slotAt(5))
        assertEquals("c1 did not move", stood, box(5).top, 0.5f)
        assertTrue(overview.scroll in overview.rowBounds())
        // The grid rests at its bottom. The remote r2 goes: the grid stays within what is left, and nothing is felt.
        compose.runOnIdle { overview.scrollBy(overview.rowBounds().endInclusive - overview.scroll) }
        settle()
        forgetHaptic()
        live = orderOf(a, b, shown = 1)
        settle()
        val bounds = compose.runOnIdle { overview.rowBounds() }
        assertTrue("within its content: ${overview.scroll} in $bounds", overview.scroll in bounds.start - 0.5f..bounds.endInclusive + 0.5f)
        assertEquals(NoHaptic, lastHaptic())
        // A finger that moves it back up a little is not at an end: nothing is felt.
        forgetHaptic()
        compose.runOnIdle { overview.scrollBy(-2f, pull = true) }
        assertEquals(NoHaptic, lastHaptic())
        assertEquals("nothing was sent", emptyList<String>(), ShadowVeloCore.commands)
    }

    /** The shown session's own tabs change under a grid at rest that shows another session's card (re-review of #509). */
    @Test fun aGridAtRestKeepsItsCardWhenTheShownSessionChanges() {
        val c = stage(all)
        // b1 in sight. Elsewhere a1 closes: a takes a line less, and b1 stays where it stands.
        compose.runOnIdle { overview.scrollBy(away(3)) }
        settle()
        val stood = box(3)
        val onlyA2 = onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a2", shown = true))), sessionB), windows = listOf(window("a2")))
        live = orderOf(Triple("r1", "a", listOf("a2")), b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onlyA2) }
        settle()
        assertEquals("b1, now at the place 2", GlobalSlot("r1", "b", "b1", 1), overview.slotAt(2))
        assertEquals("b1 did not move", stood.top, box(2).top, 0.5f)
        assertEquals(stood.left, box(2).left, 0.5f)
        // A tap where it stands shows it.
        val at = box(2)
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset((at.left + at.right) / 2, (at.top + at.bottom) / 2)); up() }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b1"}"""), ShadowVeloCore.commands.toList())
    }

    @Test fun aGridAtRestKeepsItsCardWhenTheShownSessionGrows() {
        val c = stage(all)
        // c1 in sight. Elsewhere a gets a3 and a4: a takes a line more, and c1 stays where it stands.
        compose.runOnIdle { overview.scrollBy(away(6)) }
        settle()
        val stood = box(6).top
        val more = listOf("a1", "a2", "a3", "a4")
        live = orderOf(Triple("r1", "a", more), b, this.c, shown = 1)
        compose.runOnIdle {
            c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = more.map { tab(it, shown = it == "a2") }), sessionB), windows = more.map(::window)))
        }
        settle()
        assertEquals("c1, now at the place 8", GlobalSlot("r2", "c", "c1", 2), overview.slotAt(8))
        assertEquals("c1 did not move", stood, box(8).top, 0.5f)
        assertTrue(overview.scroll in overview.rowBounds())
    }

    /** r1 shows a1 of the session a, whose tabs are [tabs]. */
    private fun onA1(vararg tabs: String) = onA.copy(sessions = listOf(sessionA.copy(tabs = tabs.map { tab(it, shown = it == "a1") }), sessionB),
        windows = tabs.map(::window), window = "a1", focused = "block:a1")

    /** The shown session's own card is the one in sight (third review of #509): it stays when its session changes. */
    @Test fun aGridAtRestKeepsTheShownSessionsCardWhenItGrows() {
        val c = stage(orderOf(Triple("r1", "a", listOf("a1")), b, this.c, shown = 0), onA1("a1"))
        val stood = box(0)
        // Elsewhere a2 comes; a1 stays shown.
        live = orderOf(a, b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onA1("a1", "a2")) }
        settle()
        assertEquals("a1 did not move", stood.top, box(0).top, 0.5f)
        assertEquals("the tab shown is in the middle still", 0f, away(overview.rowAnchor()), 0.5f)
        // A tap where it stands is a tap on a1, not on a's New Tab card.
        compose.onNodeWithTag("overview-stage").performTouchInput { down(Offset((stood.left + stood.right) / 2, (stood.top + stood.bottom) / 2)); up() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), sent("newWindow"))
        assertTrue("a1 is picked: ${ShadowVeloCore.commands}", sent("selectWindow").single().contains("\"window\":\"a1\""))
    }

    @Test fun aGridAtRestKeepsTheShownSessionsCardWhenItShrinks() {
        val c = stage(orderOf(a, b, this.c, shown = 0), onA1("a1", "a2"))
        // a1's line nearest the strip, b1 in sight below it.
        compose.runOnIdle { overview.scrollBy(560f) }
        settle()
        val stood = box(0).top
        // Elsewhere a2 closes.
        live = orderOf(Triple("r1", "a", listOf("a1")), b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onA1("a1")) }
        settle()
        assertEquals("a1 did not move", stood, box(0).top, 0.5f)
    }

    /** A grid open on one session alone, when the first other session comes: its card stays where it stands, and the
     * cards that come with the other sessions are composed, standing still as the grid is (#531). */
    @Test fun aGridOfOneSessionKeepsItsCardWhenOthersCome() {
        stage(orderOf(a, shown = 1))
        assertEquals("no header", false, measures().grid!!.headed)
        val stood = box(1).top
        live = orderOf(a, b, c, shown = 1)
        settle()
        assertEquals("after it: a2 did not move", stood, box(1).top, 0.5f)
        // b's cards and their names are composed: the question is asked again once the arrangement the grid stands in
        // is written, though nothing moved (#531). The edges under them are the answer's too. The cards' own tags sit
        // under the card's clearAndSetSemantics: read the unmerged tree.
        compose.onNodeWithTag("other-card-b1", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("other-card-b2", useUnmergedTree = true).assertExists()
        live = orderOf(a, shown = 1)
        settle()
        val alone = box(1).top
        compose.onNodeWithTag("other-card-b1", useUnmergedTree = true).assertDoesNotExist()
        live = orderOf(c, a, shown = 3)
        settle()
        assertEquals("before it: a2 did not move", alone, box(1).top, 0.5f)
    }

    /**
     * This overview's own New Tab in a grid of one column (fourth review of #509): the new tab stands where the New Tab
     * card was tapped, not a line above it under the strip, with other sessions or alone.
     */
    @Test fun aNewTabInAGridOfOneColumnStandsWhereItWasTapped() = newTabInOneColumn(all)

    @Test fun aNewTabInAGridOfOneColumnAloneStandsWhereItWasTapped() = newTabInOneColumn(orderOf(a, shown = 1))

    private fun newTabInOneColumn(order: GlobalOrder) {
        val c = stage(order, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        tapCard(2)
        assertEquals(1, sent("newWindow").size)
        val tapped = box(2).top
        compose.mainClock.autoAdvance = false
        val more = listOf("a1", "a2", "a3")
        live = GlobalOrder(order.slots.flatMap { s -> if (s.session == "a" && s.tab == null) listOf(GlobalSlot("r1", "a", "a3", s.group), s) else listOf(s) }, order.shown)
        compose.runOnIdle {
            c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = more.map { tab(it, shown = it == "a3") }), sessionB), windows = more.map(::window),
                window = "a3", focused = "block:a3"))
        }
        // The frame the new tab comes in, and the next, as the overview closes on it.
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            if (overview.tabs.size == 3) assertEquals("a3 grows from where a+ was tapped", tapped, cardBox(2, overview.rowAnchor(), 1f, overview.scroll, measures()).top, 0.5f)
        }
        assertEquals("a3 came", 3, overview.tabs.size)
        compose.mainClock.autoAdvance = true
        settle(1_500)
        assertEquals("the overview closed on a3", 0f, overview.progress, 0f)
    }

    /**
     * A card the user closes in a grid of one column: its close is sent as the card is out of sight, with no wait for Undo
     * (#631: the server keeps the tab, and the notice over the panes offers Undo Close), and the card below comes up into
     * its place. A server that does not take the tab gives the place back.
     */
    @Test fun aCardClosedInAGridOfOneColumnIsSentAtOnceAndLeavesItsPlaceToTheNext() {
        val three = listOf("a1", "a2", "a3")
        val state = onA.copy(sessions = listOf(sessionA.copy(tabs = three.map { tab(it, shown = it == "a1") }), sessionB), windows = three.map(::window),
            window = "a1", focused = "block:a1")
        stage(orderOf(Triple("r1", "a", three), shown = 0), state, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        compose.runOnIdle { overview.scrollBy(away(1)) }
        settle()
        val stood = box(1).top
        val above = box(0).top
        var closes = 0
        compose.runOnIdle { overview.dismiss("a2") { gone -> overview.closeLater(gone, "tab $gone") { closes++; true } } }
        // Sent as the card is out of sight: long before the four seconds the close used to wait for Undo.
        repeat(30) { if (closes == 0) { compose.mainClock.advanceTimeBy(100); compose.waitForIdle() } }
        assertEquals("the close was sent at once", 1, closes)
        settle()
        assertEquals("a3 came up into a2's place", stood, box(1).top, 0.5f)
        assertEquals("a1 stays where it was", above, box(0).top, 0.5f)
        assertEquals(setOf("a2"), overview.closingTabs())
        // The server does not take the tab: the card comes back into its place.
        settle(2_500)
        assertEquals(emptySet<String>(), overview.closingTabs())
        settle()
        assertEquals("a2 is back in its place", stood, box(1).top, 0.5f)
        assertEquals(above, box(0).top, 0.5f)
    }

    /**
     * A tab made elsewhere while this overview's New Tab waits (#529): it is not taken as made here, and the card in
     * sight, of another session, keeps its place in a grid of one column.
     */
    @Test fun aTabMadeElsewhereWhileNewTabWaitsDoesNotMoveTheCardInSight() {
        val c = stage(all, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // The grid rests with b1's card in sight. New Tab is tapped for the shown session.
        compose.runOnIdle { overview.scrollBy(away(3)) }
        settle()
        assertEquals("b1 in sight", GlobalSlot("r1", "b", "b1", 1), overview.slotAt(3))
        val stood = box(3).top
        compose.runOnIdle { overview.newTab() }
        assertEquals(1, sent("newWindow").size)
        // While the wait runs, another device makes a tab in the shown session. The server does not show it here.
        val x = tab("x")
        live = orderOf(Triple("r1", "a", listOf("a1", "a2", "x")), b, this.c, shown = 1)
        compose.runOnIdle { c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1"), tab("a2", shown = true), x)), sessionB),
            windows = listOf(window("a1"), window("a2"), window("x")), window = "a2", focused = "block:a2")) }
        settle()
        assertEquals("x is in the grid", "x", overview.slotAt(2)?.tab)
        assertEquals("b1, now at the place 4", GlobalSlot("r1", "b", "b1", 1), overview.slotAt(4))
        assertEquals("b1 did not move", stood, box(4).top, 0.5f)
        // The wait ends with no tab of this overview's own: nothing is picked, and the overview stays open.
        settle(2_500)
        assertEquals("still open", 1f, overview.progress, 0f)
        assertEquals("nothing more was sent", emptyList<String>(), sent("selectWindow"))
    }

    /**
     * The card in sight closed elsewhere, in a grid of one column (#529): the card below comes up into its place, as
     * the wider grid's does, and the card under the strip stays under it.
     */
    @Test fun theCardInSightClosedElsewhereInAOneColumnGridLeavesItsPlaceToTheCardBelow() {
        val three = listOf("a1", "a2", "a3")
        val c = stage(orderOf(Triple("r1", "a", three), b, this.c, shown = 0), onA1(*three.toTypedArray()), fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // The grid rests with a2's card in sight, its top just under the strip's edge; a1's is hidden under the strip.
        compose.runOnIdle { overview.scrollBy(away(1)) }
        settle()
        assertEquals("a2 in sight", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(1))
        val stood = box(1).top
        assertTrue("a2's top is below the strip's edge", stood > measures().stripRoom)
        assertTrue("a1 is hidden under the strip", box(0).bottom <= measures().stripRoom)
        // Elsewhere a2 closes.
        live = orderOf(Triple("r1", "a", listOf("a1", "a3")), b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onA1("a1", "a3")) }
        settle()
        assertEquals("a3, now at the place 1", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(1))
        assertEquals("a3 came up into a2's place", stood, box(1).top, 0.5f)
        assertTrue("a1 stays under the strip", box(0).bottom <= measures().stripRoom)
    }

    /**
     * New Tab answered after its wait ended, in a grid of one column (#529): the late tab is still this overview's
     * own — it stands in where the New Tab card was tapped, as a timely one does — and the overview stays open, the
     * tab come to the middle as the end screen always was. Nothing is closed into the answer, and nothing is sent.
     */
    @Test fun aNewTabAnsweredAfterTheWaitStandsWhereItWasTappedAndKeepsTheOverviewOpen() {
        val order = orderOf(a, b, this.c, shown = 1)
        val c = stage(order, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        tapCard(2)
        assertEquals(1, sent("newWindow").size)
        val tapped = box(2).top
        compose.mainClock.autoAdvance = false
        // The wait ends with no tab: nothing is picked.
        compose.mainClock.advanceTimeBy(2_500)
        compose.waitForIdle()
        // Then the server answers late, with the tab shown to this client.
        val more = listOf("a1", "a2", "a3")
        live = GlobalOrder(order.slots.flatMap { s -> if (s.session == "a" && s.tab == null) listOf(GlobalSlot("r1", "a", "a3", s.group), s) else listOf(s) }, order.shown)
        compose.runOnIdle {
            c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = more.map { tab(it, shown = it == "a3") }), sessionB), windows = more.map(::window),
                window = "a3", focused = "block:a3"))
        }
        // The frame the new tab comes in: it grows from where the New Tab card was tapped.
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            if (overview.tabs.size == 3) assertEquals("a3 grows from where a+ was tapped", tapped, cardBox(2, overview.rowAnchor(), 1f, overview.scroll, measures()).top, 0.5f)
        }
        assertEquals("a3 came", 3, overview.tabs.size)
        compose.mainClock.autoAdvance = true
        settle(1_500)
        assertEquals("the overview stays open", 1f, overview.progress, 0f)
        assertEquals("a3 stands in the middle", 0f, away(overview.rowAnchor()), 0.5f)
        assertEquals("nothing was sent", emptyList<String>(), sent("selectWindow"))
    }

    /**
     * A card drag begun after the wait's end (#529): a late answer neither closes the overview nor cancels the
     * drag — the card goes back only by the user's own hand, and the tab still stands where it was tapped.
     */
    @Test fun aLateNewTabAnswerNeitherClosesTheOverviewNorCancelsACardDrag() {
        val order = orderOf(a, b, this.c, shown = 1)
        val c = stage(order, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        tapCard(2)
        // The wait ends with no tab.
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        // The tap centred the New Tab card, whose line is a card's height down; a2's card is centred for the finger.
        compose.runOnIdle { overview.scrollBy(away(1)) }
        settle()
        // A finger picks a2's card up.
        val at = box(1)
        val node = compose.onNodeWithTag("overview-stage")
        node.performTouchInput { down(Offset((at.left + at.right) / 2, (at.top + at.bottom) / 2)) }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertEquals("the card is picked up", "a2", overview.tabDrag?.id)
        // Then the server answers late, with the tab shown to this client.
        val more = listOf("a1", "a2", "a3")
        live = GlobalOrder(order.slots.flatMap { s -> if (s.session == "a" && s.tab == null) listOf(GlobalSlot("r1", "a", "a3", s.group), s) else listOf(s) }, order.shown)
        compose.runOnIdle {
            c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = more.map { tab(it, shown = it == "a3") }), sessionB), windows = more.map(::window),
                window = "a3", focused = "block:a3"))
        }
        settle(1_500)
        assertEquals("a3 came", 3, overview.tabs.size)
        assertEquals("the drag is not cancelled", "a2", overview.tabDrag?.id)
        assertEquals("the overview stays open", 1f, overview.progress, 0f)
        assertEquals("nothing was sent", emptyList<String>(), sent("selectWindow"))
        node.performTouchInput { up() }
        settle()
    }

    /**
     * A tab another device made in the session New Tab waits in (#529), shown to this client later while the wait
     * still runs — the tab shown closing, say — is not taken for the answer: the overview stays open, and the row
     * goes to the tab shown as for any change from elsewhere.
     */
    @Test fun aTabMadeElsewhereShownLaterIsNotTakenAsTheNewTabsAnswer() {
        val c = stage(all, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        compose.runOnIdle { overview.newTab() }
        assertEquals(1, sent("newWindow").size)
        // While the wait runs, another device makes a tab in the shown session; the server does not show it here.
        val x = tab("x")
        live = orderOf(Triple("r1", "a", listOf("a1", "a2", "x")), b, this.c, shown = 1)
        compose.runOnIdle { c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1"), tab("a2", shown = true), x)), sessionB),
            windows = listOf(window("a1"), window("a2"), window("x")), window = "a2", focused = "block:a2")) }
        settle()
        assertEquals("x is in the grid", "x", overview.slotAt(2)?.tab)
        // Still within the wait, the tab shown closes elsewhere and the server shows x instead.
        live = orderOf(Triple("r1", "a", listOf("a1", "x")), b, this.c, shown = 1)
        compose.runOnIdle { c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1"), x.copy(active = true))), sessionB),
            windows = listOf(window("a1"), window("x")), window = "x", focused = "block:x")) }
        settle(2_500)
        assertEquals("the overview stays open", 1f, overview.progress, 0f)
        assertEquals("the row was thrown to x, the tab shown now", 0f, away(overview.rowAnchor()), 0.5f)
        assertEquals("nothing was sent", emptyList<String>(), sent("selectWindow"))
    }

    /**
     * Another session's New Tab in a grid of one column (#529): the session switch comes first, then the tab, as the
     * core does it, the row stays where the user put it through the switch, and the overview closes into the tab.
     */
    @Test fun anotherSessionsNewTabInAOneColumnGridSwitchesTheSessionThenClosesIntoTheTab() {
        val c = stage(all, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // b's New Tab card is tapped: the core switches to b's session, then makes its tab and shows it.
        tapCard(5)
        assertEquals(listOf("""{"op":"newWindow","session":"b"}"""), sent("newWindow"))
        val tapped = box(5).top
        // The switch's row drops in, and the tab comes, within the wait for the tab: the publishes are idled, not
        // settled, so the clock spends no more than the motions themselves.
        // The session switch comes first: b's cards are the row's own, where they stood.
        live = orderOf(a, b, this.c, shown = 3)
        compose.runOnIdle { c.publish(onB("b1")) }
        compose.waitForIdle()
        assertEquals("the overview stays open on b", 1f, overview.progress, 0f)
        assertEquals("b1 is the row's own first place", "b", overview.places.session)
        assertEquals("b's New Tab card stands where it stood", tapped, box(2).top, 0.5f)
        // Then the tab comes, shown to this client, and the overview closes into it. The wait must still run
        // for that close: say so here, so a longer spring later fails with a message that says why.
        assertEquals("the wait for b's tab still runs", "b", overview.addingIn)
        live = GlobalOrder(orderOf(a, b, this.c, shown = 3).slots.flatMap { s ->
            if (s.session == "b" && s.tab == null) listOf(GlobalSlot("r1", "b", "b3", s.group), s) else listOf(s)
        }, 5)
        compose.runOnIdle { c.publish(onB("b3").copy(sessions = listOf(sessionA, sessionB.copy(tabs = listOf(tab("b1"), tab("b2"), tab("b3", shown = true)))),
            windows = listOf(window("b1"), window("b2"), window("b3")))) }
        compose.waitForIdle()
        settle(1_500)
        assertEquals("closed into the new tab", 0f, overview.progress, 0f)
        assertEquals("nothing more was sent", 1, ShadowVeloCore.commands.size)
    }

    /**
     * The user's own close answered after the wait for the server's answer, with the card come back first, in a grid
     * of one column with other sessions (#529): the answer still leaves the place to the card below.
     */
    @Test fun aCloseAnsweredAfterTheWaitLeavesThePlaceToTheCardBelowInAOneColumnGrid() {
        val three = listOf("a1", "a2", "a3")
        val c = stage(orderOf(Triple("r1", "a", three), b, this.c, shown = 0), onA1(*three.toTypedArray()), fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        compose.runOnIdle { overview.scrollBy(away(1)) }
        settle()
        val stood = box(1).top
        // a2 is closed by the user; the server keeps the tab: a3 comes up into its place.
        var closes = 0
        compose.runOnIdle { overview.dismiss("a2") { gone -> overview.closeLater(gone, "tab $gone") { closes++; true } } }
        repeat(30) { if (closes == 0) { compose.mainClock.advanceTimeBy(100); compose.waitForIdle() } }
        assertEquals("the close was sent at once", 1, closes)
        settle()
        assertEquals("a3 came up into a2's place", stood, box(1).top, 0.5f)
        assertEquals(setOf("a2"), overview.closingTabs())
        // The card comes back into its place before the close is answered.
        settle(2_500)
        assertEquals(emptySet<String>(), overview.closingTabs())
        settle()
        assertEquals("a2 is back in its place", stood, box(1).top, 0.5f)
        // Then the close is answered: no longer this overview's doing, the place is the card below's again.
        live = orderOf(Triple("r1", "a", listOf("a1", "a3")), b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onA1("a1", "a3")) }
        settle()
        assertEquals("a3, now at the place 1", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(1))
        assertEquals("a3 came up into a2's place again", stood, box(1).top, 0.5f)
        assertTrue("a1 stays under the strip", box(0).bottom <= measures().stripRoom)
    }

    /**
     * The case turned over, in a grid of one column (#529, first review): the closed card stands above the tab shown.
     * The card of the session standing in the place — the New Tab card, the gone one being the session's last —
     * comes up into it, and the card hidden under the strip stays there, where letting the place go would bring it
     * down into sight.
     */
    @Test fun theCardAboveTheShownTabClosedElsewhereInAOneColumnGridLeavesItsPlaceToItsSuccessor() {
        val c = stage(orderOf(a, b, this.c, shown = 3), onB("b1"), fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // The grid rests with a2's card just under the strip's edge; a1's is hidden under it; b1, the tab shown, below.
        compose.runOnIdle { overview.scrollBy(away(-2)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(-2).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a2 in sight", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(-2))
        val stood = box(-2).top
        assertTrue("a2's top is below the strip's edge", stood > measures().stripRoom)
        assertTrue("a1 is hidden under the strip", box(-3).bottom <= measures().stripRoom)
        // Elsewhere a2 closes: the New Tab card, which stands in a2's place now, comes up into it. a's cards are
        // numbered from the shown session back, so the place -2 of a2 is the place -1 of a session a card shorter.
        live = orderOf(Triple("r1", "a", listOf("a1")), b, this.c, shown = 2)
        compose.runOnIdle { c.publish(onB("b1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1"))), sessionB))) }
        settle()
        assertEquals("the New Tab card, now at the place -1", GlobalSlot("r1", "a", null, 0), overview.slotAt(-1))
        assertEquals("it stands in a2's place", stood, box(-1).top, 0.5f)
        assertTrue("a1 stays under the strip", box(-2).bottom <= measures().stripRoom)
    }

    /**
     * A first card of a line closed elsewhere in a wide grid (#529, first review): the session's next card keeps the
     * gone card's place on the line, as the neighbour hold of #509 did, and the line above stays hidden under the
     * strip instead of coming down into sight.
     */
    @Test fun aWideGridStandsTheNeighbourInThePlaceOfAFirstCardClosedAboveTheShownTab() {
        val four = listOf("a1", "a2", "a3", "a4")
        val state = onB("b1").copy(sessions = listOf(sessionA.copy(tabs = four.map { tab(it) }), sessionB))
        val c = stage(orderOf(Triple("r1", "a", four), b, this.c, shown = 5), state)
        assertEquals("two columns", 2, measures().grid!!.columns)
        // [a1 a2] [a3 a4] [a+] over the session b; the line [a3 a4] rests just under the strip's edge, [a1 a2] hidden.
        compose.runOnIdle { overview.scrollBy(away(-3)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(-3).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a3 in sight", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(-3))
        val stood = box(-3).top
        assertTrue("a1 is hidden under the strip", box(-5).bottom <= measures().stripRoom)
        // Elsewhere a3 closes: a4, which stands in a3's place now, keeps it. a's cards are numbered from the shown
        // session back, so the place -3 of a3 is the place -2 of a session a card shorter.
        live = orderOf(Triple("r1", "a", listOf("a1", "a2", "a4")), b, this.c, shown = 4)
        compose.runOnIdle { c.publish(onB("b1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1"), tab("a2"), tab("a4"))), sessionB))) }
        settle()
        assertEquals("a4, now at the place -2", GlobalSlot("r1", "a", "a4", 0), overview.slotAt(-2))
        assertEquals("a4 stands in a3's place", stood, box(-2).top, 0.5f)
        assertTrue("[a1 a2] stay under the strip", box(-4).bottom <= measures().stripRoom)
    }

    /** The same in a wide grid behind the tab shown (#529): the neighbour keeps the place, and nothing moves. */
    @Test fun aWideGridLeavesThePlaceToTheNeighbourWhenTheClosedCardWasBehindTheShownTab() {
        val four = listOf("a1", "a2", "a3", "a4")
        val state = onA.copy(sessions = listOf(sessionA.copy(tabs = four.mapIndexed { i, id -> tab(id, shown = i == 0) }), sessionB),
            windows = four.map(::window), window = "a1", focused = "block:a1")
        val c = stage(orderOf(Triple("r1", "a", four), b, this.c, shown = 0), state)
        assertEquals("two columns", 2, measures().grid!!.columns)
        // a1 shown and in the middle; the line [a3 a4] in sight below.
        compose.runOnIdle { overview.scrollBy(away(2)) }
        settle()
        assertEquals("a3 in sight", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(2))
        val stood = box(2).top
        val a1Stood = box(0).top
        // Elsewhere a3 closes: a4 takes a3's place on the line, and nothing moves.
        live = orderOf(Triple("r1", "a", listOf("a1", "a2", "a4")), b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1", shown = true), tab("a2"), tab("a4"))), sessionB),
            windows = listOf(window("a1"), window("a2"), window("a4")), window = "a1", focused = "block:a1")) }
        settle()
        assertEquals("a4, now at the place 2", GlobalSlot("r1", "a", "a4", 0), overview.slotAt(2))
        assertEquals("a4 stands where a3 stood", stood, box(2).top, 0.5f)
        assertEquals("a1 stays where it was", a1Stood, box(0).top, 0.5f)
    }

    /**
     * A card *before* the looked-at one closed elsewhere, in a grid of one column, in front of the tab shown
     * (round 3): the looked-at card is still there, and the hold finds it by its identity — no line is made up
     * for a place that was never gone.
     */
    @Test fun aCardBeforeTheLookedAtOneClosedElsewhereKeepsTheLookedAtCardInAOneColumnGrid() {
        val c = stage(orderOf(a, b, this.c, shown = 3), onB("b1"), fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // a2's card rests just under the strip's edge, a1 hidden under it; b1, the tab shown, below.
        compose.runOnIdle { overview.scrollBy(away(-2)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(-2).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a2 in sight", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(-2))
        val stood = box(-2).top
        assertTrue("a1 is hidden under the strip", box(-3).bottom <= measures().stripRoom)
        // Elsewhere a1 closes, the card before the looked-at one in its session: a2 keeps its place.
        live = orderOf(Triple("r1", "a", listOf("a2")), b, this.c, shown = 2)
        compose.runOnIdle { c.publish(onB("b1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a2"))), sessionB))) }
        settle()
        assertEquals("a2, still at the place -2", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(-2))
        assertEquals("a2 keeps its place", stood, box(-2).top, 0.5f)
    }

    /**
     * The same behind the tab shown (round 3): the looked-at card slides up a line with the line its session
     * lost, and the hold finds it and brings it back, where the ordinal of it would hold its New Tab card
     * and correct nothing.
     */
    @Test fun theLookedAtCardBehindTheShownTabKeepsItsPlaceWhenTheCardBeforeItCloses() {
        val c = stage(orderOf(Triple("r1", "a", listOf("a1")), b, this.c, shown = 0), onA1("a1"), fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // b2's card rests just under the strip's edge, b1 hidden under it.
        compose.runOnIdle { overview.scrollBy(away(3)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(3).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("b2 in sight", GlobalSlot("r1", "b", "b2", 1), overview.slotAt(3))
        val stood = box(3).top
        assertTrue("b1 is hidden under the strip", box(2).bottom <= measures().stripRoom)
        // Elsewhere b1 closes, the card before the looked-at one: b2 is found and brought back to its place.
        live = orderOf(Triple("r1", "a", listOf("a1")), Triple("r1", "b", listOf("b2")), this.c, shown = 0)
        compose.runOnIdle { c.publish(onA1("a1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1", shown = true))),
            sessionB.copy(tabs = listOf(tab("b2")))), windows = listOf(window("a1")))) }
        settle()
        assertEquals("b2, now at the place 2", GlobalSlot("r1", "b", "b2", 1), overview.slotAt(2))
        assertEquals("b2 keeps its place", stood, box(2).top, 0.5f)
    }

    /** The looked-at card is the session's New Tab card, and a tab before it closes elsewhere (round 3): it stays. */
    @Test fun theLookedAtNewTabCardKeepsItsPlaceWhenTheTabBeforeItCloses() {
        val c = stage(orderOf(Triple("r1", "a", listOf("a1")), b, this.c, shown = 0), onA1("a1"), fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // b's New Tab card rests just under the strip's edge, b2 hidden under it.
        compose.runOnIdle { overview.scrollBy(away(4)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(4).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("b's New Tab card in sight", GlobalSlot("r1", "b", null, 1), overview.slotAt(4))
        val stood = box(4).top
        assertTrue("b2 is hidden under the strip", box(3).bottom <= measures().stripRoom)
        // Elsewhere b1 closes: the New Tab card is found by its identity and keeps its place.
        live = orderOf(Triple("r1", "a", listOf("a1")), Triple("r1", "b", listOf("b2")), this.c, shown = 0)
        compose.runOnIdle { c.publish(onA1("a1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1", shown = true))),
            sessionB.copy(tabs = listOf(tab("b2")))), windows = listOf(window("a1")))) }
        settle()
        assertEquals("the New Tab card, now at the place 3", GlobalSlot("r1", "b", null, 1), overview.slotAt(3))
        assertEquals("it keeps its place", stood, box(3).top, 0.5f)
    }

    /** The wide grid, a card before the looked-at one closing elsewhere (round 3): the looked-at card stays. */
    @Test fun aWideGridKeepsTheLookedAtCardWhenTheCardBeforeItInItsSessionCloses() {
        val four = listOf("a1", "a2", "a3", "a4")
        val state = onB("b1").copy(sessions = listOf(sessionA.copy(tabs = four.map { tab(it) }), sessionB))
        val c = stage(orderOf(Triple("r1", "a", four), b, this.c, shown = 5), state)
        assertEquals("two columns", 2, measures().grid!!.columns)
        // The line [a3 a4] rests just under the strip's edge, [a1 a2] hidden under it.
        compose.runOnIdle { overview.scrollBy(away(-3)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(-3).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a3 in sight", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(-3))
        val stood = box(-3).top
        assertTrue("[a1 a2] hidden under the strip", box(-4).bottom <= measures().stripRoom)
        // Elsewhere a1 closes, before the looked-at one: a3 keeps its place on the line that is [a2 a3] now.
        live = orderOf(Triple("r1", "a", listOf("a2", "a3", "a4")), b, this.c, shown = 4)
        compose.runOnIdle { c.publish(onB("b1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a2"), tab("a3"), tab("a4"))), sessionB))) }
        settle()
        assertEquals("a3, still at the place -3", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(-3))
        assertEquals("a3 keeps its place", stood, box(-3).top, 0.5f)
    }

    /** Two cards of a session leaving in one view, the looked-at one among them (round 3): the next card that remains takes the place. */
    @Test fun twoCardsLeavingTogetherLeaveThePlaceToTheNextCardThatRemains() {
        val three = listOf("a1", "a2", "a3")
        val state = onB("b1").copy(sessions = listOf(sessionA.copy(tabs = three.map { tab(it) }), sessionB))
        val c = stage(orderOf(Triple("r1", "a", three), b, this.c, shown = 4), state, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // a2's card rests just under the strip's edge, a1 hidden under it.
        compose.runOnIdle { overview.scrollBy(away(-3)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(-3).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a2 in sight", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(-3))
        val stood = box(-3).top
        assertTrue("a1 is hidden under the strip", box(-4).bottom <= measures().stripRoom)
        // Elsewhere a1 and a2 close in one view: a3, the first card that remains after a2, stands in its place.
        live = orderOf(Triple("r1", "a", listOf("a3")), b, this.c, shown = 2)
        compose.runOnIdle { c.publish(onB("b1").copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a3"))), sessionB))) }
        settle()
        assertEquals("a3, now at the place -2", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(-2))
        assertEquals("a3 stands in a2's place", stood, box(-2).top, 0.5f)
    }

    /**
     * A card of the shown session gone in front of the tab shown (#529, round 3): the session's line lost
     * brings the card under the strip down a line into the place, and the hold makes the line up — a3
     * stands in a2's place and a1 stays under the strip, the issue's second case inside the shown session.
     */
    @Test fun aCardOfTheShownSessionGoneInFrontOfTheShownTabLeavesItsPlaceToTheCardAfterIt() {
        val three = listOf("a1", "a2", "a3")
        val state = onA.copy(sessions = listOf(sessionA.copy(tabs = three.mapIndexed { i, id -> tab(id, shown = i == 2) }), sessionB),
            windows = three.map(::window), window = "a3", focused = "block:a3")
        val c = stage(orderOf(Triple("r1", "a", three), b, this.c, shown = 2), state, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // a2's card rests just under the strip's edge, a1 hidden under it; the tab shown, a3, below.
        compose.runOnIdle { overview.scrollBy(away(1)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(1).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a2 in sight", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(1))
        val stood = box(1).top
        assertTrue("a1 is hidden under the strip", box(0).bottom <= measures().stripRoom)
        // Elsewhere a2 closes, the tab shown staying a3: a3 comes up into a2's place, a1 stays under the strip.
        live = orderOf(Triple("r1", "a", listOf("a1", "a3")), b, this.c, shown = 1)
        compose.runOnIdle { c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a1"), tab("a3", shown = true))), sessionB),
            windows = listOf(window("a1"), window("a3")), window = "a3", focused = "block:a3")) }
        settle()
        assertEquals("a3, now at the place 1", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(1))
        assertEquals("a3 stands in a2's place", stood, box(1).top, 0.5f)
        assertTrue("a1 stays under the strip", box(0).bottom <= measures().stripRoom)
    }

    /** Two cards of the shown session leaving in one view (round 3): the first tab that remains after them takes the place. */
    @Test fun twoCardsOfTheShownSessionLeavingTogetherLeaveThePlaceToTheCardAfterThem() {
        val three = listOf("a1", "a2", "a3")
        val state = onA.copy(sessions = listOf(sessionA.copy(tabs = three.mapIndexed { i, id -> tab(id, shown = i == 2) }), sessionB),
            windows = three.map(::window), window = "a3", focused = "block:a3")
        val c = stage(orderOf(Triple("r1", "a", three), b, this.c, shown = 2), state, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // a2's card rests just under the strip's edge, a1 hidden under it.
        compose.runOnIdle { overview.scrollBy(away(1)) }
        settle()
        compose.runOnIdle { overview.scrollBy(box(1).top - measures().stripRoom - 20f) }
        settle()
        assertEquals("a2 in sight", GlobalSlot("r1", "a", "a2", 0), overview.slotAt(1))
        val stood = box(1).top
        assertTrue("a1 is hidden under the strip", box(0).bottom <= measures().stripRoom)
        // Elsewhere a1 and a2 close in one view, the tab shown staying a3: a3 stands in a2's place.
        live = orderOf(Triple("r1", "a", listOf("a3")), b, this.c, shown = 0)
        compose.runOnIdle { c.publish(onA.copy(sessions = listOf(sessionA.copy(tabs = listOf(tab("a3", shown = true))), sessionB),
            windows = listOf(window("a3")), window = "a3", focused = "block:a3")) }
        settle()
        assertEquals("a3, now at the place 0", GlobalSlot("r1", "a", "a3", 0), overview.slotAt(0))
        assertEquals("a3 stands in a2's place", stood, box(0).top, 0.5f)
    }

    /**
     * Every held card gone, in a grid of one column (#529): the remote of the cards in sight goes, and the grid rests
     * within the content that is left.
     */
    @Test fun aOneColumnGridWhoseCardsAreAllGoneRestsWithinItsContent() {
        stage(all, fontSize = 9f)
        assertEquals("one column", 1, measures().grid!!.columns)
        // The grid rests at its bottom, c's cards in sight. The remote r2 goes: every card in sight is gone.
        compose.runOnIdle { overview.scrollBy(overview.rowBounds().endInclusive - overview.scroll) }
        settle()
        assertEquals("c's New Tab card in sight", GlobalSlot("r2", "c", null, 2), overview.slotAt(7))
        forgetHaptic()
        live = orderOf(a, b, shown = 1)
        settle()
        assertEquals("c is gone from the grid", null, overview.slotAt(6))
        val bounds = compose.runOnIdle { overview.rowBounds() }
        assertTrue("within its content: ${overview.scroll} in $bounds", overview.scroll in bounds.start - 0.5f..bounds.endInclusive + 0.5f)
        assertEquals(NoHaptic, lastHaptic())
    }

    /** An overview that opens draws the other sessions' cards for the first time: the tab shown stands where it should. */
    @Test fun theGridOpensOnTheTabShown() {
        stage(orderOf(a, b, c, shown = 3), onB("b1"))
        assertEquals("b1 is the row's own first place", "b", overview.places.session)
        assertEquals("opened by the button: on b1's place", 0f, away(overview.rowAnchor()), 0.5f)
        // Closed, and opened by a finger that stops on the way.
        compose.runOnIdle { overview.close() }
        settle()
        assertEquals(0f, overview.progress, 0f)
        compose.runOnIdle { overview.follow(0.3f) }
        compose.waitForIdle()
        compose.runOnIdle { overview.follow(0.6f) }
        compose.waitForIdle()
        compose.runOnIdle { overview.release(5f) }
        settle()
        assertEquals(1f, overview.progress, 0f)
        assertEquals("opened by a finger: on b1's place", 0f, away(overview.rowAnchor()), 0.5f)
    }

    /** A card that is dragged in the grid stays among its session's places, as in the row: the edge scrolls through those alone. */
    @Test fun aDraggedCardsEdgeStaysInItsSessionInTheGrid() {
        stage(all)
        val at = box(1)
        val node = compose.onNodeWithTag("overview-stage")
        node.performTouchInput { down(Offset((at.left + at.right) / 2, (at.top + at.bottom) / 2)) }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        assertNotNull("the card is picked up", overview.tabDrag)
        // An edge that scrolls far goes no further than the session's own New Tab card, and back no further than its first.
        compose.runOnIdle { repeat(40) { overview.scrollBy(cells().rowStep) } }
        assertEquals("the grid stops at a's New Tab card", cardScroll(2, overview.rowAnchor(), measures()), overview.scroll, 0.5f)
        assertTrue("b's header is not reached", headerTop(1) > 0f)
        compose.runOnIdle { repeat(40) { overview.scrollBy(-cells().rowStep) } }
        assertEquals(cardScroll(0, overview.rowAnchor(), measures()), overview.scroll, 0.5f)
        node.performTouchInput { up() }
        settle()
        assertEquals(emptyList<String>(), sent("selectWindow"))
    }

    private companion object {
        const val NoHaptic = -1
    }
}
