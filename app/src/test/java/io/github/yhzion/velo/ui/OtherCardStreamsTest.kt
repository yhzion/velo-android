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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.SessionBlock
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.FloatingLayer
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
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * The card of a tab of another session shows the tab's latest screen while it is on screen (#511). The stage
 * ([TabStage]) is drawn over two connections of the shadow core, as [OverviewGlobalRowTest] draws it: the remote r1
 * shows the session a and has the session b, the remote r2 shows the session c. A card asks its own remote's
 * connection for its panes' streams ([HostConnection.wantedStreams]); the shadow core says when a pane holds its
 * screen ([ShadowVeloCore.ready]) and how many frames it has drawn ([ShadowVeloCore.swaps]). The rules themselves
 * (when a card wants, what it draws) are the core's (`GlobalTabs.zig`); [FakeGlobalTabRules] answers as it does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowEndPullNative::class], instrumentedPackages = [CorePackage])
class OtherCardStreamsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var one: HostConnection? = null
    private var two: HostConnection? = null
    private lateinit var overview: OverviewState
    private lateinit var holds: CardHolds
    private lateinit var view: View
    private var live by mutableStateOf(GlobalOrder.Empty)
    private var grid by mutableStateOf(false)
    private val tabRules = FakeGlobalTabRules()

    private fun window(id: String) = WindowInfo(id, label = id, layout = LayoutNode(block = "block:$id"))
    /** A tab of one pane; a tab of a session its remote does not show carries its own layout, as the core writes it (#506). */
    private fun tab(id: String, shown: Boolean = false, layout: LayoutNode? = LayoutNode(block = "block:$id"),
        blocks: List<String> = listOf("block:$id")) =
        TabInfo(id, label = "tab $id", panes = blocks.size, terminalBlocks = blocks, program = "zsh", cwd = "~/src", block = blocks.firstOrNull(),
            active = shown, layout = layout)

    private val sessionA = SessionInfo("a", "alpha", listOf(tab("a1", layout = null), tab("a2", shown = true, layout = null)))
    /** b2 is split in two panes. */
    private val sessionB = SessionInfo("b", "beta", listOf(tab("b1", shown = true),
        tab("b2", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:b2"), second = LayoutNode(block = "block:b2x")),
            blocks = listOf("block:b2", "block:b2x"))))
    /** b2 split again while its card is drawn: b2 and b2x stay, b2y comes. */
    private val b2split = tab("b2", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:b2"),
        second = LayoutNode(dir = "row", first = LayoutNode(block = "block:b2x"), second = LayoutNode(block = "block:b2y"))),
        blocks = listOf("block:b2", "block:b2x", "block:b2y"))
    /** r1 shows the session a and its tab a2. */
    private val onA = UiState(status = "connected", server = "one", sessions = listOf(sessionA, sessionB), session = "a",
        windows = listOf(window("a1"), window("a2")), window = "a2", focused = "block:a2")
    /** r2 shows the session c: its tab is laid out in its windows, as a shown session's are. */
    private val other = UiState(status = "connected", server = "two",
        sessions = listOf(SessionInfo("c", "gamma", listOf(tab("c1", shown = true, layout = null)))),
        session = "c", windows = listOf(window("c1")), window = "c1", focused = "block:c1")

    private fun orderOf(vararg sessions: Triple<String, String, List<String>>, shown: Int = 0, newTabs: Boolean = true) = GlobalOrder(
        sessions.withIndex().flatMap { (group, s) -> (if (newTabs) s.third + null else s.third).map { GlobalSlot(s.first, s.second, it, group) } }, shown)

    private val a = Triple("r1", "a", listOf("a1", "a2"))
    private val b = Triple("r1", "b", listOf("b1", "b2"))
    private val c = Triple("r2", "c", listOf("c1"))
    /** a1 a2 a+ | b1 b2 b+ | c1 c+: the row's places 0 1 2 | 3 4 5 | 6 7 around the session a. */
    private val all = orderOf(a, b, c, shown = 1)

    private val b1 = SessionBlock("b", "block:b1")
    private val b2 = SessionBlock("b", "block:b2")
    private val b2x = SessionBlock("b", "block:b2x")
    private val b2y = SessionBlock("b", "block:b2y")
    private val c1 = SessionBlock("c", "block:c1")

    /** The session z stands before the shown one: a change of the shown tab names every place anew twice over (#531). */
    private val sessionZ = SessionInfo("z", "zeta", listOf(tab("z1")))
    /** r1 shows the session z and its tab z1, with the sessions a and b beside it. */
    private val onZ = UiState(status = "connected", server = "one", sessions = listOf(sessionZ, sessionA, sessionB),
        session = "z", windows = listOf(window("z1")), window = "z1", focused = "block:z1")
    /** z1 z+ a1 a2 a+ | b1 b2 b+ | c1 c+ around the session a: the places -2 -1 | 0 1 2 | 3 4 5 | 6 7. */
    private val onAZ = onA.copy(sessions = listOf(sessionZ, sessionA, sessionB))
    private val orderZABC = orderOf(Triple("r1", "z", listOf("z1")), a, b, c, shown = 3)

    @Before fun forget() {
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.demands.clear()
        ShadowVeloCore.events.clear()
        ShadowVeloCore.ready.clear()
        ShadowVeloCore.swaps.clear()
        ShadowVeloCore.generations.clear()
        ShadowVeloCore.previews.clear()
    }

    /** Robolectric lays out the SurfaceViews without the native surface callback: each pane view is told of its surface here. */
    private fun giveSurfaces() = compose.runOnIdle {
        (view.rootView as android.view.ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().forEach {
            it.surfaceChanged(it.holder, android.graphics.PixelFormat.OPAQUE, it.width, it.height)
        }
    }

    @After fun destroy() {
        one?.destroy()
        two?.destroy()
        forget()
    }

    /** The frames and the device's clock go on by [ms]: the row knows that it rests by the device's clock ([RowMotionClock]). */
    private fun settle(ms: Long = 700) {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ROW_QUIET_MS * 2)
        compose.waitForIdle()
    }

    private var probe: PaneSurfaceView? = null
    /** The pane view of [block] in the stage now, or null when none is composed. */
    private fun paneView(block: String): PaneSurfaceView? {
        compose.runOnIdle {
            probe = (view.rootView as android.view.ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().firstOrNull { it.block == block }
        }
        return probe
    }

    /** The stage alone over r1 with the order [order], the overview open unless [open] is false. Its cards ask r1 and r2. */
    private fun stage(order: GlobalOrder = all, state: UiState = onA, open: Boolean = true): HostConnection {
        live = order
        val r1 = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { one = it }
        val r2 = fakeConnection(ApplicationProvider.getApplicationContext(), other).also { two = it }
        val source = GlobalSource(
            rules = tabRules, order = { live }, active = { "r1" },
            card = card@{ slot ->
                val conn = if (slot.remote == "r1") r1 else r2
                val of = conn.state
                val session = of.sessions.firstOrNull { it.id == slot.session } ?: return@card null
                val row = slot.tab?.let { tabOf(of, slot.session, it) ?: return@card null }
                OtherCard(row, connected = true, ActivityReadState(), remote = if (slot.remote == "r1") "one" else "two", session = session.label, conn = conn)
            },
            elsewhere = { _, _ -> true },
        )
        holds = source.holds
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            val input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(r1, remember { OverviewCarry() }, source) {}
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.fillMaxSize()) {
                        val now = r1.state
                        val selected = now.windows.firstOrNull { it.id == now.window }
                        val strip = remember {
                            StripSource(remotes = {
                                stripRemotes(listOf(
                                    StripRemote("r1", "one", active = true, connected = true, chips = sessionChips(r1.state) { false }, icon = ""),
                                    StripRemote("r2", "two", active = false, connected = true, chips = sessionChips(other) { false }, icon = ""),
                                ), overview.chosen)
                            }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> })
                        }
                        if (selected != null) TabStage(r1, now, selected, overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                            controls = true, haptics = false, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                            grid = grid, fontSize = 13f)
                    }
                }
            }
        }
        settle()
        if (!open) return r1
        compose.runOnIdle { overview.open() }
        settle()
        assertEquals("the overview is open", 1f, overview.progress, 0f)
        ShadowVeloCore.commands.clear()
        return r1
    }

    private fun measures() = checkNotNull(overview.stage)
    private fun box(index: Int) = cardBox(index, overview.rowAnchor(), overview.progress, overview.scroll, measures())
    private fun onScreen(index: Int) = inView(box(index), measures())
    /** How far the row is from resting on the place [index], in px. */
    private fun away(index: Int) = cardScroll(index, overview.rowAnchor(), measures()) - overview.scroll

    /** One finger drags the row by [dx] px, rests, and lets go: the row then rests on the card nearest. [during] runs after each move. */
    private fun drag(dx: Float, steps: Int = 8, during: () -> Unit = {}) {
        val node = compose.onNodeWithTag("overview-stage")
        // The first move only says that the finger scrolls: the row follows from the next one.
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop + 2f
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); advanceEventTime(16); moveBy(Offset(Math.signum(dx) * slop, 0f)) }
        repeat(steps) {
            node.performTouchInput { advanceEventTime(16); moveBy(Offset(dx / steps, 0f)) }
            compose.waitForIdle()
            during()
        }
        compose.mainClock.autoAdvance = false
        node.performTouchInput { advanceEventTime(400); up() }
        compose.mainClock.autoAdvance = true
        settle()
    }

    /** The finger takes the row to the place [index] and lets go there. */
    private fun dragTo(index: Int, during: () -> Unit = {}) = drag(-away(index), during = during)

    private fun wanted(conn: HostConnection?): Set<SessionBlock> {
        var blocks = emptySet<SessionBlock>()
        compose.runOnIdle { blocks = checkNotNull(conn).wantedStreams }
        return blocks
    }

    private fun shows(tag: String) = compose.onAllNodes(androidx.compose.ui.test.hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** One frame, as a device draws it: the compose clock and the device's clock step together. */
    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
    }

    /** How many cards have been composed over the hold of [tab] of [session], and how many of those have left, read on
     * the UI thread: the two count every composition and disposal over the hold's life, and the hold is dropped with
     * its counts [CARD_GRACE_MS] after its last card leaves ([CardHolds.of] then answers a fresh one at `0 to 0`) — so
     * a test reads them frame by frame, while the hold is held ([CardHold.cards] says only how many there are now). */
    private fun lives(conn: HostConnection?, session: String, tab: String): Pair<Int, Int> =
        compose.runOnUiThread { holds.of(checkNotNull(conn), session, tab).let { it.taken to it.left } }

    @Test fun aCardOnScreenWantsItsTerminalBlocks() {
        val r1 = stage()
        // The row rests on the shown tab: its neighbours are the shown session's own, and no card of another is on screen.
        assertFalse(onScreen(3))
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        // On b's New Tab card: b2 stands beside it, on screen. Both of its panes are asked for, of r1.
        dragTo(5)
        assertTrue("b2 is on screen", onScreen(4))
        assertFalse("c1, past the session gap, is not", onScreen(6))
        assertEquals(setOf(b2, b2x), wanted(r1))
        assertEquals("""{"blocks":[{"session":"b","block":"block:b2"},{"session":"b","block":"block:b2x"}]}""", ShadowVeloCore.demands.last())
        assertEquals(emptySet<SessionBlock>(), wanted(two))
        // On c's New Tab card: c1, asked of its own remote, r2; b2 has left the screen.
        dragTo(7)
        assertTrue(onScreen(6))
        assertEquals(setOf(c1), wanted(two))
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        // Asking sends no command: nothing is taken and no size is asked for (D7). What the panes do with their surfaces
        // is theCardShowsItsTileUntilTheFirstFrame's.
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.filter { "\"op\":\"fit\"" in it || "resize" in it })
    }

    @Test fun aCardOffScreenDropsThem() {
        val r1 = stage()
        dragTo(5)
        assertEquals(setOf(b2, b2x), wanted(r1))
        // On the shown session's New Tab card: b2 has left the pane area; b1's card is composed, a card's width from it.
        dragTo(2)
        assertFalse(onScreen(3) || onScreen(4))
        assertTrue("b1's card is still composed", 3 in nearOthers(overview.places, overview.rowAnchor(), overview.scroll, measures()))
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        assertEquals("""{"blocks":[]}""", ShadowVeloCore.demands.last())
    }

    @Test fun closingTheOverviewDropsAll() {
        val r1 = stage()
        dragTo(5)
        assertEquals(setOf(b2, b2x), wanted(r1))
        compose.runOnIdle { overview.close() }
        settle()
        assertEquals(0f, overview.progress, 0f)
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        assertEquals("""{"blocks":[]}""", ShadowVeloCore.demands.last())
        // And the other remote's card.
        compose.runOnIdle { overview.open() }
        settle()
        dragTo(7)
        assertEquals(setOf(c1), wanted(two))
        compose.runOnIdle { overview.close() }
        settle()
        assertEquals(emptySet<SessionBlock>(), wanted(two))
    }

    @Test fun shownSessionCardsWantNothing() {
        // With other sessions beside it, the shown session's own cards ask for nothing: resting among them names no
        // block, and with a card of b on screen only b's blocks are named.
        val r1 = stage()
        dragTo(2)
        assertTrue("a1 is not on screen, a2 is", !onScreen(0) && onScreen(1))
        assertEquals(emptyList<String>(), ShadowVeloCore.demands.toList())
        dragTo(5)
        assertEquals(setOf(b2, b2x), wanted(r1))
        assertTrue("no block of the shown session", ShadowVeloCore.demands.none { "block:a" in it })
    }

    @Test fun aSessionAloneWantsNothing() {
        // One session alone: every card is the shown session's, and nothing is ever asked for.
        val r1 = stage(orderOf(a, shown = 1), onA.copy(sessions = listOf(sessionA)))
        dragTo(0)
        dragTo(2)
        assertEquals(emptyList<String>(), ShadowVeloCore.demands.toList())
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        compose.runOnIdle { overview.close() }
        settle()
        assertEquals(emptyList<String>(), ShadowVeloCore.demands.toList())
    }

    @Test fun aThrowOpensNoStreamsUntilTheRowRests() {
        val r1 = stage()
        // The finger takes the row past b1 and lets it go at speed: the row runs on and comes to rest further on. One
        // frame follows each move, as on a device: the test's own waiting would let the strip's motion run out between
        // two moves, and a finger that holds the row still for that long is at rest.
        val node = compose.onNodeWithTag("overview-stage")
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop + 2f
        val far = -away(4)
        compose.mainClock.autoAdvance = false
        fun frame() {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
        }
        fun on(index: Int) = compose.runOnUiThread<Boolean> { inView(box(index), measures()) }
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); advanceEventTime(16); moveBy(Offset(-slop, 0f)) }
        frame()
        var passed = false
        repeat(10) {
            node.performTouchInput { advanceEventTime(16); moveBy(Offset(far / 10, 0f)) }
            frame()
            if (on(3)) passed = true
            assertEquals("no stream while the finger moves the row", emptyList<String>(), ShadowVeloCore.demands.toList())
        }
        assertTrue("b1 passed through the pane area", passed)
        node.performTouchInput { advanceEventTime(16); up() }
        // The throw, frame by frame, until the row has stood for three frames: less than its quiet time.
        var last = Float.NaN
        var still = 0
        var frames = 0
        while (still < 3 && frames++ < 600) {
            frame()
            // To the pixel, as the card reads where it stands: the end of the spring moves it by less.
            val scroll = compose.runOnUiThread<Float> { box(4).left.roundToInt().toFloat() }
            if (scroll == last) still++ else still = 0
            last = scroll
            assertEquals("no stream while the row is thrown (frame $frames)", emptyList<String>(), ShadowVeloCore.demands.toList())
        }
        assertTrue("the row ran on past the card it was let go on", frames > 6)
        settle()
        assertEquals("the row rests on b's New Tab card", 0f, away(5), 1f)
        // At rest: b2, on screen beside the card the row rests on, and not b1, which only passed.
        assertFalse(onScreen(3))
        assertEquals(setOf(b2, b2x), wanted(r1))
        assertTrue("b1 was never asked for", ShadowVeloCore.demands.none { "block:b1" in it })
    }

    @Test fun aCardKeepsItsStreamsWhileTheRowMovesWithItOnScreen() {
        val r1 = stage()
        dragTo(5)
        assertEquals(setOf(b2, b2x), wanted(r1))
        ShadowVeloCore.demands.clear()
        // The finger moves the row a little and lets go: b2 stays on screen, and its streams are not closed and opened again.
        drag(-20f, during = { assertTrue(onScreen(4)) })
        assertEquals(0f, away(5), 1f)
        assertEquals(setOf(b2, b2x), wanted(r1))
        assertEquals(emptyList<String>(), ShadowVeloCore.demands.toList())
    }

    /** r1 shows the session b and its tab b1: the session a stands before it in the row, its tabs with their own layouts. */
    private val onB = UiState(status = "connected", server = "one", sessions = listOf(
        SessionInfo("a", "alpha", listOf(tab("a1"), tab("a2", shown = true))),
        SessionInfo("b", "beta", listOf(tab("b1", shown = true, layout = null), tab("b2", layout = null, blocks = listOf("block:b2", "block:b2x")))),
    ), session = "b", windows = listOf(window("b1"), window("b2")), window = "b1", focused = "block:b1")

    @Test fun aCardBeforeTheShownSessionKeepsItsStreamsWhenTheFingerLetsGo() {
        // What the card itself does when the row moves under it and lands on it. The server here selects nothing, so
        // the shown session never changes and the card is never out of the row: aCardComposedAnewKeepsItsStreams holds
        // the case where it is, for the frame a move between the row and the drum takes.
        // a1 a2 a+ | b1 b2 b+ | c1 c+ around the session b: the places -3 -2 -1 | 0 1 2 | 3 4.
        val r1 = stage(orderOf(a, b, c, shown = 3), onB)
        val a2 = SessionBlock("a", "block:a2")
        dragTo(-1)
        assertTrue("a2 is on screen beside a's New Tab card", onScreen(-2))
        assertEquals(setOf(a2), wanted(r1))
        // The finger moves the row a little and lets go: the row is back on that card, and a2 kept its stream.
        ShadowVeloCore.demands.clear()
        drag(20f, during = { assertTrue(onScreen(-2)) })
        assertEquals(0f, away(-1), 1f)
        assertEquals(setOf(a2), wanted(r1))
        assertEquals(emptyList<String>(), ShadowVeloCore.demands.toList())
        // The row comes to rest on a2: its session is asked for, and until the server shows it the card keeps its stream.
        dragTo(-2)
        assertTrue(ShadowVeloCore.commands.any { "selectWindow" in it && "\"window\":\"a2\"" in it })
        assertTrue(a2 in wanted(r1))
        assertTrue("a2's stream was never let go: ${ShadowVeloCore.demands}", ShadowVeloCore.demands.all { "block:a2" in it })
    }

    @Test fun aCardComposedAnewKeepsItsStreams() {
        // A card out of the composition for a frame — as one that moves from the drum to the row the button reopens
        // is — finds its hold again: its streams are not closed and opened for that. A change of the row's anchor
        // keeps the card composed since #531, so the absence is driven by hand here.
        val r1 = fakeConnection(ApplicationProvider.getApplicationContext(), onA).also { one = it }
        val source = GlobalSource(tabRules, order = { all }, active = { "r1" }, card = { null }, elsewhere = { _, _ -> true })
        val card = OtherCard(checkNotNull(tabOf(onA, "b", "b1")), connected = true, ActivityReadState(), remote = "one", session = "beta", conn = r1)
        var there by mutableStateOf(true)
        compose.setContent {
            val context = LocalContext.current
            val input = remember(context) { TerminalInputView(context) }
            val sight = remember { CardSight(source, { CardBox(0f, 0f, 100f, 100f) }, 8.dp, input) }
            VeloTheme(UiSize.Medium) { if (there) OtherTabCard(card, 12.dp, sight = sight) }
        }
        settle()
        assertEquals(setOf(b1), wanted(r1))
        // Its panes drew their screen.
        compose.runOnIdle { ShadowVeloCore.ready += "block:b1"; ShadowVeloCore.swaps["block:b1"] = 1 }
        settle(400)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b1"] = 2 }
        settle(400)
        assertFalse(shows("other-card-tile-b1"))
        ShadowVeloCore.demands.clear()
        // Out of the composition for a frame, and back, within the hold's grace: the device's clock stands meanwhile.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { there = false; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeByFrame()
        assertFalse(shows("other-card-b1"))
        compose.runOnUiThread { there = true; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(setOf(b1), compose.runOnUiThread<Set<SessionBlock>> { r1.wantedStreams })
        // Its views are new ones: the tile covers them until the panes have drawn there.
        assertTrue(shows("other-card-tile-b1"))
        settle()
        assertEquals(setOf(b1), wanted(r1))
        assertEquals("nothing was let go, and nothing asked for again", emptyList<String>(), ShadowVeloCore.demands.toList())
        assertTrue("the panes are under the tile", shows("other-card-tile-b1") && shows("other-card-panes-b1"))
        compose.runOnIdle { ShadowVeloCore.swaps["block:b1"] = 3 }
        settle(400)
        assertFalse(shows("other-card-tile-b1"))
        // Gone for good: its streams go once the grace is over.
        compose.runOnUiThread { there = false }
        settle()
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        assertEquals("""{"blocks":[]}""", ShadowVeloCore.demands.last())
        // A card that comes after that starts anew: it asks for nothing until it has stood for its rest.
        ShadowVeloCore.demands.clear()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { there = true; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertTrue(shows("other-card-tile-b1"))
        assertFalse(shows("other-card-panes-b1"))
        assertEquals(emptySet<SessionBlock>(), compose.runOnUiThread<Set<SessionBlock>> { r1.wantedStreams })
        assertEquals(emptyList<String>(), ShadowVeloCore.demands.toList())
        settle()
        assertEquals(setOf(b1), wanted(r1))
    }

    @Test fun aCardOfTheSessionBesideIsNotComposedAnewWhenTheShownTabChangesUnderARowAtRestOnAnotherSessionsNewTabCard() {
        // The composition that sees the shown tab changed still reads the scroll of before: asked with the two, it
        // composed the cards of the session beside for one frame the row's next stance does not show, and disposed
        // them in the next (#531). The question is asked of the row as it stands. The counts are the compositions and
        // disposals over each hold's life, and a hold is dropped with them [CARD_GRACE_MS] after its last card leaves:
        // a window over the change is read frame by frame, with the clock standing, while the holds are held; past it
        // the counts of a card composed and disposed mid-settle are gone, and only a held hold's do the ends say.
        val r1 = stage(orderZABC, onAZ)
        dragTo(7)
        val b1 = lives(r1, "b", "b1")
        val b2 = lives(r1, "b", "b2")
        val c1 = lives(two, "c", "c1")
        assertEquals("c1's card is beside the New Tab card", 1, c1.first - c1.second)
        // The server shows z1: the row drops in around it, and every place is named around the session z now. None of
        // the cards is composed anew in the window; c1's card goes once, when the drop in carries it out of sight,
        // within it. A card composed anew for a frame would take the hold that is still held there, and show in its
        // counts on the very frame.
        live = orderOf(Triple("r1", "z", listOf("z1")), a, b, c, shown = 0)
        r1.publish(onZ)
        compose.mainClock.autoAdvance = false
        repeat(4) {
            frame()
            assertEquals("c1's card is not composed anew", c1.first, lives(two, "c", "c1").first)
            assertEquals("b1's card is not composed anew", b1, lives(r1, "b", "b1"))
            assertEquals("b2's card is not composed anew", b2, lives(r1, "b", "b2"))
        }
        // c1's card left once and none was composed in its place: one more leaving than at the rest, no composition.
        assertEquals("c1's card goes once", c1.first to c1.second + 1, lives(two, "c", "c1"))
        compose.mainClock.autoAdvance = true
        settle()
        // The holds of the cards out of sight were let go with the settle: their counts at the end are a fresh hold's.
        assertEquals("c1's hold let go: no card of it is composed after", 0 to 0, lives(two, "c", "c1"))
        assertEquals("a1's card, beside the card the row came to rest on, is composed once", 1 to 0, lives(r1, "a", "a1"))
    }

    @Test fun aCardOutOfSightIsNotComposedAnewWhenTheFingerLetsGoOnAnotherSessionsCard() {
        // The finger lets go on b1's card: the row lands on it, and the server shows the session b. c1's card is out
        // of sight from the stance the landing keeps, and the composition that sees the shown session change still
        // reads the scroll of before: asked with the two, it composed c1's card for one frame (#531). The counts live
        // only while the hold is held, so the window over the change runs frame by frame with the clock standing.
        val r1 = stage()
        dragTo(3)
        val c1 = lives(two, "c", "c1")
        r1.publish(onB)
        compose.mainClock.autoAdvance = false
        repeat(4) {
            frame()
            assertEquals("c1's card is not composed", c1, lives(two, "c", "c1"))
        }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals("a2's card, beside the card the row landed on, is composed once", 1 to 0, lives(r1, "a", "a2"))
    }

    @Test fun aDragThatBeginsAfterALandingComposesNoCardAnew() {
        // The finger takes the row while the shown session is on its way: the card beside the card the row lands on
        // is composed once, and no card out of sight is composed for a frame (#531). b1 and b2's cards went when their
        // session became the shown one, and their holds let go after their grace; their counts are not the question
        // here. The counts live only while the hold is held, so the end of the settle would read c1's absence from a
        // fresh hold all the same: the frame-by-frame window is what pins it, and no end comparison stands beside it.
        val r1 = stage()
        dragTo(3)
        val c1 = lives(two, "c", "c1")
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { one?.publish(onB); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        val node = compose.onNodeWithTag("overview-stage")
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop + 2f
        node.performTouchInput { down(Offset(width / 2f, height / 2f)); advanceEventTime(16); moveBy(Offset(slop, 0f)) }
        repeat(6) {
            node.performTouchInput { advanceEventTime(16); moveBy(Offset(30f, 0f)) }
            frame()
            assertEquals("c1's card is never composed", c1, lives(two, "c", "c1"))
        }
        node.performTouchInput { advanceEventTime(400); up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals("a2's card, beside the card the row lands on, is composed once", 1 to 0, lives(r1, "a", "a2"))
    }

    @Test fun aCardThatComesToAnotherSessionWhileTheRowStandsIsComposed() {
        // The row stands still; the session beside it names its new tab before the old ones and the order follows. The
        // stage's question is answered from the arrangement the row stood in: asked again as the arrangement is
        // written, the new card composes and the old one goes, without a move (#531).
        val r1 = stage()
        live = orderOf(a, Triple("r1", "b", listOf("b3", "b1", "b2")), c, shown = 1)
        r1.publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = listOf(tab("b3"), tab("b1", shown = true), tab("b2"))))))
        settle()
        assertTrue("b3's card is composed", shows("other-card-b3"))
        assertTrue("b1's card, out of sight now, is composed no more", !shows("other-card-b1"))
    }

    @Test fun aCardThatMovesByLessThanAPixelIsAtRest() {
        // The end of the row's spring moves a card by a part of a pixel for most of a second: its streams do not wait
        // for that. A card that moves by pixels is passing.
        val r1 = fakeConnection(ApplicationProvider.getApplicationContext(), onA).also { one = it }
        val source = GlobalSource(tabRules, order = { all }, active = { "r1" }, card = { null }, elsewhere = { _, _ -> true })
        val card = OtherCard(checkNotNull(tabOf(onA, "b", "b1")), connected = true, ActivityReadState(), remote = "one", session = "beta", conn = r1)
        var x by mutableStateOf(10.1f)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val context = LocalContext.current
            val input = remember(context) { TerminalInputView(context) }
            val sight = remember { CardSight(source, { CardBox(x, 0f, x + 100f, 100f) }, 8.dp, input) }
            VeloTheme(UiSize.Medium) { OtherTabCard(card, 12.dp, sight = sight) }
        }
        fun frames(count: Int, step: Float) = repeat(count) {
            compose.runOnUiThread { x += step; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            compose.mainClock.advanceTimeByFrame()
        }
        // Twenty frames, 3 px each: never at rest.
        frames(20, 3f)
        assertEquals(emptySet<SessionBlock>(), compose.runOnUiThread<Set<SessionBlock>> { r1.wantedStreams })
        // Twenty more, a hundredth of a pixel each: longer than the rest, and within one pixel.
        compose.runOnUiThread { x = 100.1f; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeByFrame()
        frames(20, 0.01f)
        assertEquals(setOf(b1), compose.runOnUiThread<Set<SessionBlock>> { r1.wantedStreams })
    }

    @Test fun theCardShowsItsTileUntilTheFirstFrame() {
        stage()
        dragTo(7)
        assertEquals(setOf(c1), wanted(two))
        // Asked for, and nothing has come: the tile, and no pane.
        assertTrue(shows("other-card-tile-c1"))
        assertFalse(shows("other-card-panes-c1"))
        // The pane holds its screen: it is drawn under the tile, which stays until the pane has put a frame on its surface.
        compose.runOnIdle { ShadowVeloCore.ready += "block:c1" }
        settle(200)
        assertTrue(shows("other-card-panes-c1"))
        assertTrue("the tile covers a surface with no frame yet", shows("other-card-tile-c1"))
        compose.runOnIdle { ShadowVeloCore.swaps["block:c1"] = 1 }
        settle(400)
        assertTrue(shows("other-card-panes-c1"))
        assertFalse("the tile is gone", shows("other-card-tile-c1"))
        assertTrue("the card is still found by its tab", shows("other-card-c1"))
        // The pane's view gave its surface for a preview, on its own remote: nothing is taken, no size is asked for (D7).
        // c1 is of the session its remote shows, whose panes a surface given outright would take and size.
        giveSurfaces()
        assertTrue("block:c1" in ShadowVeloCore.previews)
        assertEquals(emptyList<String>(), ShadowVeloCore.events.filter { it == "surface block:c1" || it.startsWith("fit ") })
        // Its stream starts over (the remote connected again): the tile is back until the screen has come anew.
        compose.runOnIdle { ShadowVeloCore.ready -= "block:c1" }
        settle(600)
        assertTrue(shows("other-card-tile-c1"))
        assertFalse(shows("other-card-panes-c1"))
    }

    @Test fun aCardOfSeveralPanesWaitsForEachOfThem() {
        stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2" }
        settle(200)
        assertFalse("one pane of two has its screen", shows("other-card-panes-b2"))
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        assertTrue(shows("other-card-panes-b2"))
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 3 }
        settle(400)
        assertTrue("one pane of two has drawn", shows("other-card-tile-b2"))
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        // Both panes are previews (D7).
        giveSurfaces()
        assertTrue(ShadowVeloCore.previews.containsAll(listOf("block:b2", "block:b2x")))
        assertEquals(emptyList<String>(), ShadowVeloCore.events.filter { it == "surface block:b2" || it == "surface block:b2x" || it.startsWith("fit ") })
    }

    @Test fun aPaneThatDrewBeforeTheCardCameIsNotItsFirstFrame() {
        // c1 is of the session r2 shows: its pane streams already, and has drawn frames on another surface before.
        ShadowVeloCore.ready += "block:c1"
        ShadowVeloCore.swaps["block:c1"] = 41
        stage()
        dragTo(7)
        settle(400)
        assertTrue(shows("other-card-panes-c1"))
        assertTrue("it has drawn nothing on this card's surface", shows("other-card-tile-c1"))
        assertTrue("its view is covered till its surface presents", shows("pane-renewing-block:c1"))
        // The view's surface arrives: the cover lifts at the pane's first frame on it.
        giveSurfaces()
        compose.runOnIdle { ShadowVeloCore.swaps["block:c1"] = 42 }
        settle(400)
        assertFalse(shows("other-card-tile-c1"))
        assertFalse("the pane's cover lifted with its first frame", shows("pane-renewing-block:c1"))
    }

    /** The split that stands b2y beside b2 and b2x while their card is drawn. */
    private fun HostConnection.publishSplit() =
        publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = sessionB.tabs?.map { if (it.id == "b2") b2split else it }))))

    /** The close that takes b2's tab back to its one pane while its card is drawn. */
    private fun HostConnection.publishClose() =
        publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = sessionB.tabs?.map { if (it.id == "b2") b2closed else it }))))

    /** The second split that stands b2z beside them while b2y is waited for. */
    private fun HostConnection.publishSecondSplit() =
        publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = sessionB.tabs?.map { if (it.id == "b2") b2resplit else it }))))

    /** b2 closed back to its one pane: the staying pane's view is made anew for the tree the workspace draws. */
    private val b2closed = tab("b2", blocks = listOf("block:b2"))

    /** b2, b2x and b2y stay, b2z comes: a pane that comes while a pane that came is waited for. */
    private val b2resplit = tab("b2", layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:b2"),
        second = LayoutNode(dir = "row", first = LayoutNode(dir = "row", first = LayoutNode(block = "block:b2x"), second = LayoutNode(block = "block:b2y")),
            second = LayoutNode(block = "block:b2z"))),
        blocks = listOf("block:b2", "block:b2x", "block:b2y", "block:b2z"))

    @Test fun aTabSplitWhileItsCardIsDrawnKeepsThePaneThatStays() {
        val r1 = stage()
        dragTo(5)
        assertEquals(setOf(b2, b2x), wanted(r1))
        // The card is drawn: both panes hold their screen and have put a frame on this card's surfaces. The screens
        // are looked for between the two, so the first one counts the frames from 0.
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        val b2view = paneView("block:b2")
        // b2 is split on the desktop while the card draws it: b2 and b2x stay, and b2y comes, its stream not come yet.
        r1.publishSplit()
        settle(400)
        assertEquals(setOf(b2, b2x, b2y), wanted(r1))
        // The first pane's view stood all the while, still drawn, and the panes are not taken back to the tile: the
        // card keeps what they drew, and b2y's place alone waits under its cover. (b2x's view the workspace makes
        // anew itself: its pane went a split deeper in the tree, as the shown session's panes do.)
        assertEquals("b2's view stood all the while", b2view, paneView("block:b2"))
        assertTrue("the panes that stay stayed composed", shows("other-card-panes-b2"))
        assertFalse("the tile does not come back over the panes that stay", shows("other-card-tile-b2"))
        assertTrue("b2y's place alone waits under its cover", shows("pane-cover-block:b2y"))
        // b2y holds its screen and draws its first frame: its cover lifts, and no view was made anew.
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2y"; ShadowVeloCore.swaps["block:b2y"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        assertFalse("the cover lifted", shows("pane-cover-block:b2y"))
        assertEquals(b2view, paneView("block:b2"))
    }

    @Test fun aPaneThatComesWhileTheCardWaitsKeepsTheCardOnItsPanesCovers() {
        val r1 = stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        // The split stands b2y beside the panes that stay: the card keeps them and waits for b2y under its cover.
        r1.publishSplit()
        settle(100)
        assertTrue(shows("pane-cover-block:b2y"))
        assertFalse(shows("other-card-tile-b2"))
        // A pane that comes while a pane that came is waited for keeps the keeping: b2y and b2z are waited for
        // together under their covers, and the tile does not come back over the panes that stay (#532).
        r1.publishSecondSplit()
        settle(100)
        assertFalse("the tile does not come back", shows("other-card-tile-b2"))
        assertTrue("b2y's place still waits under its cover", shows("pane-cover-block:b2y"))
        assertTrue("b2z's place waits under its own cover", shows("pane-cover-block:b2z"))
        // The panes that came draw: the covers lift.
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2y"; ShadowVeloCore.ready += "block:b2z" }
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2y"] = 1; ShadowVeloCore.swaps["block:b2z"] = 1 }
        settle(400)
        assertFalse(shows("pane-cover-block:b2y"))
        assertFalse(shows("pane-cover-block:b2z"))
        assertFalse(shows("other-card-tile-b2"))
    }

    @Test fun aPaneThatDrawsBeforeItsStreamIsRestoredKeepsTheCardOnItsPanes() {
        val r1 = stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        val b2view = paneView("block:b2")
        // The split stands b2y beside the panes that stay; the card waits for it under its cover.
        r1.publishSplit()
        settle(100)
        assertTrue(shows("pane-cover-block:b2y"))
        // b2y puts its first frame up before its stream is restored — the render thread draws as soon as the surface
        // arrives, the snapshot is restored later — and the card counts a pane as drawn only while it holds its
        // screen: the keeping goes on, the tile stays away, b2y's place stays covered (the frame it has is the
        // renderer's empty grid), and no view is made anew (#532).
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2y"] = 1 }
        settle(400)
        assertFalse("the tile does not come back", shows("other-card-tile-b2"))
        assertTrue("b2y's place is still covered", shows("pane-cover-block:b2y"))
        assertEquals("b2's view stood", b2view, paneView("block:b2"))
        // The stream is restored: drawn, the cover lifts, and no view was made anew.
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2y" }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        assertFalse("the cover lifted with the real screen", shows("pane-cover-block:b2y"))
        assertEquals("no view was made anew", b2view, paneView("block:b2"))
    }

    @Test fun aPaneWhoseViewWasMadeAnewIsCoveredTillItsSurfacePresents() {
        val r1 = stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        // The pane closes on the desktop: the tab is its one pane again, and the workspace makes the staying pane's
        // view anew for the tree it draws — the pane's frames stand on the surface that view lost (#532). The card's
        // face stands (no tile), and the view made anew is covered from the frame it was made.
        r1.publishClose()
        settle(400)
        assertFalse("the tile does not come back over the pane that stays", shows("other-card-tile-b2"))
        assertTrue("the view made anew is covered till the surface presents", shows("pane-renewing-block:b2"))
        assertEquals(setOf(b2), wanted(r1))
        // A frame the pane's last surface took while it died raises the count before the view's own surface arrives:
        // the arrival counts it, and the cover still stands — the lift waits for a frame that went to this surface.
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 2 }
        giveSurfaces()
        settle(400)
        assertTrue("the cover stands on a frame that went to no surface of this view", shows("pane-renewing-block:b2"))
        // The pane presents on its surface: the cover is still there the frame the rise is seen, and gone the next —
        // the lift lets the frame reach the screen before it goes (#532).
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 3 }
        compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the cover stands the frame the rise is seen", shows("pane-renewing-block:b2"))
        compose.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.autoAdvance = true
        assertFalse("the pane's cover lifted", shows("pane-renewing-block:b2"))
        assertFalse(shows("other-card-tile-b2"))
    }

    @Test fun aPaneClosingWhoseEntryWentBeforeTheStateLeavesTheCardAlone() {
        val r1 = stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        val b2view = paneView("block:b2")
        // The pane closed on the desktop, and the core removed its entry with the view that closed it — before the
        // state that says so has reached the card: the tab's list still names the block, and the core answers no pane
        // at all for it — no screen, no frames. The card reads neither a remake nor a lost screen in that gap: the
        // tile stays away and no view is made anew (#532).
        compose.runOnIdle {
            ShadowVeloCore.generations["block:b2x"] = 0L
            ShadowVeloCore.ready -= "block:b2x"
            ShadowVeloCore.swaps.remove("block:b2x")
        }
        settle(400)
        assertFalse("the tile does not come back for a pane on its way out", shows("other-card-tile-b2"))
        assertFalse("no pane was made anew in the gap", shows("pane-renewing-block:b2"))
        assertEquals("b2's view stood", b2view, paneView("block:b2"))
        assertTrue(shows("other-card-panes-b2"))
        // The state lands, and the block leaves the tab's layout: what the card keeps stands.
        r1.publishClose()
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        assertEquals(setOf(b2), wanted(r1))
    }

    @Test fun aPaneThatDrewBeforeTheLookThatCountsItIsWaitedForFromZero() {
        val r1 = stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        val b2view = paneView("block:b2")
        // The split is published, and b2y's stream comes and puts its first frame on the surface in the same turn:
        // on a device the pane's view is made in the composition that reflects the split, and a quick stream can
        // draw there before the look that counts the pane runs. The pane joins at zero, so that frame is the one
        // the card waited for, and the card is not held on its cover until the pane prints again (#532).
        compose.runOnIdle {
            r1.publishSplit()
            ShadowVeloCore.ready += "block:b2y"
            ShadowVeloCore.swaps["block:b2y"] = 1
        }
        settle(400)
        assertEquals(setOf(b2, b2x, b2y), wanted(r1))
        assertFalse("the card is not held on its cover", shows("pane-cover-block:b2y"))
        assertFalse(shows("other-card-tile-b2"))
        assertTrue(shows("other-card-panes-b2"))
        assertEquals("b2's view stood all the while", b2view, paneView("block:b2"))
    }

    @Test fun aSplitThatLandsWhileTheCardDrawsIsCoveredByTheLookItsWakeRuns() {
        val r1 = stage()
        dragTo(5)
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x" }
        settle(200)
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 1; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
        // The split lands while the card draws its panes: the wake runs the look that sees it at the change's
        // apply, so b2y's place is covered a composition or two after the one that brought it — without waiting a
        // watch out. The tile does not step over the drawn panes to come back off again (#532).
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            r1.publishSplit()
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue("b2y's place is covered by the look the split woke", shows("pane-cover-block:b2y"))
        assertFalse("the whole tile does not come back", shows("other-card-tile-b2"))
        compose.mainClock.autoAdvance = true
        // b2y draws its first frame: its cover lifts.
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2y"; ShadowVeloCore.swaps["block:b2y"] = 1 }
        settle(400)
        assertFalse(shows("pane-cover-block:b2y"))
        assertFalse(shows("other-card-tile-b2"))
    }

    @Test fun aPaneMadeAnewWithoutAFrameGivesTheCardNewViews() {
        stage()
        dragTo(5)
        // The card waits for b2x's first frame: b2 drew, b2x holds its screen and has drawn nothing (count 0).
        compose.runOnIdle { ShadowVeloCore.ready += "block:b2"; ShadowVeloCore.ready += "block:b2x"; ShadowVeloCore.swaps["block:b2"] = 1 }
        settle(400)
        assertTrue(shows("other-card-tile-b2"))
        assertTrue(shows("other-card-panes-b2"))
        val b2view = paneView("block:b2")
        // b2x's pane is made anew between two looks, and its stream is back before the next one: no frame went back
        // for a count of frames to see, and its generation did (#532). The card makes its views anew, so the new pane
        // gets a surface of its own.
        compose.runOnIdle { ShadowVeloCore.generations["block:b2x"] = 2L }
        settle(400)
        assertTrue(shows("other-card-tile-b2"))
        val b2new = paneView("block:b2")
        assertTrue("the views were made anew", b2new != null && b2view != null && b2new !== b2view)
        // The panes draw on their new views: the tile gives way.
        compose.runOnIdle { ShadowVeloCore.swaps["block:b2"] = 2; ShadowVeloCore.swaps["block:b2x"] = 1 }
        settle(400)
        assertFalse(shows("other-card-tile-b2"))
    }

    @Test fun aGridCardWantsItsBlocksToo() {
        // The grid of every tab draws the same card (#509): what is in the pane area and at rest asks, as in the row.
        grid = true
        val r1 = stage()
        val node = compose.onNodeWithTag("overview-stage")
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop + 2f
        /** One finger moves the grid up by [dy] px, rests, and lets go. */
        fun up(dy: Float) {
            node.performTouchInput { down(Offset(width / 2f, height * 0.8f)); advanceEventTime(16); moveBy(Offset(0f, -slop)) }
            repeat(8) { node.performTouchInput { advanceEventTime(16); moveBy(Offset(0f, -dy / 8)) } }
            node.performTouchInput { advanceEventTime(400); up() }
            settle()
        }
        fun seen() = (overview.places.first..overview.places.last).filter { overview.places.other(it)?.tab != null && onScreen(it) }
        // The shown session's two lines fill the pane area: b's line is under it, and asks for nothing.
        assertEquals(emptyList<Int>(), seen())
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        // The grid moves up until b's line is in the pane area: both of its cards are, and both ask.
        up(box(3).top - measures().height / 2f)
        assertEquals(listOf(3, 4), seen())
        assertEquals(setOf(b1, b2, b2x), wanted(r1))
        assertEquals(emptySet<SessionBlock>(), wanted(two))
        // On to the grid's end: c1 is in the pane area and asks its own remote.
        up(box(6).top - measures().height / 2f)
        assertTrue("c1 is in the pane area: ${seen()}", 6 in seen())
        assertEquals(setOf(c1), wanted(two))
        assertEquals("only what is still in the pane area", seen().filter { it < 6 }.flatMap { if (it == 3) listOf(b1) else listOf(b2, b2x) }.toSet(), wanted(r1))
        // Closed: every stream goes.
        compose.runOnIdle { overview.close() }
        settle()
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        assertEquals(emptySet<SessionBlock>(), wanted(two))
    }

    @Test fun aDrumCardWantsItsBlocksOnceTheWheelRests() {
        val r1 = stage(open = false)
        // The rail's wheel opens on a2, the second of a1 a2 | b1 b2 | c1, and rests there: b1 stands under it on the drum.
        val slots = orderOf(a, b, c, shown = 1, newTabs = false).slots
        compose.runOnIdle { assertEquals(slots.map { it.tab }, overview.openWheel(slots)?.map { it.tab }) }
        settle()
        assertEquals(setOf(b1), wanted(r1))
        // It turns on, a little with each frame, to c1: b2 only passes the front, and nothing new is asked for meanwhile.
        compose.mainClock.autoAdvance = false
        ShadowVeloCore.demands.clear()
        var position = 1f
        while (position < 4f) {
            position += 0.125f
            compose.runOnUiThread { overview.turnWheel(position, position.toInt().coerceAtMost(4)) }
            compose.mainClock.advanceTimeByFrame()
            assertTrue("no stream opens while the wheel turns: ${ShadowVeloCore.demands}", ShadowVeloCore.demands.none { "block:b2" in it || "block:c1" in it })
        }
        assertEquals(emptySet<SessionBlock>(), compose.runOnUiThread<Set<SessionBlock>> { checkNotNull(two).wantedStreams })
        settle()
        // At rest on c1: it is asked of its own remote, and b2, which stands over it on the drum, of r1.
        assertEquals(setOf(c1), wanted(two))
        assertEquals(setOf(b2, b2x), wanted(r1))
        // Let go on a tab of the shown session: the drum closes and every stream goes.
        compose.runOnIdle { overview.pickWheel(slots[1], select = true) }
        settle()
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        assertEquals(emptySet<SessionBlock>(), wanted(two))
    }

    @Test fun aRowTheButtonReopensWhileTheDrumClosesContinuesTheDrumCardsHoldWithinTheGrace() {
        // The rail's wheel rests on b2 with b1 before it, and the three blocks of b are asked for. While the drum
        // closes, its cards keep their streams; when the button reopens the row half way, the drum's cards leave the
        // composition and the row's first composition asks with the drum's arrangement, which has no row, so the
        // row's card comes one frame after the drum's card left — the gap the hold's grace bridges (#511). The
        // frames run as a device draws them, and the device's clock runs the frame's real time between the two,
        // where a drop with the grace at 0 would fire: the record then shows the stream let go, and the row's card
        // starts a new hold. What the grace bridges ends there: the reopened row rests on the card it is built
        // around, two places from b1, and the row's own card lets the stream go once it stands, as a card out of
        // the pane area does.
        val r1 = stage(open = false)
        val slots = orderOf(a, b, c, shown = 1, newTabs = false).slots
        compose.runOnIdle { assertEquals(slots.map { it.tab }, overview.openWheel(slots)?.map { it.tab }) }
        settle()
        assertEquals(setOf(b1), wanted(r1))
        // Turned to b2, the drum rests with b1 before the front card: b2 and b2x are asked for too, c1 of r2.
        compose.runOnUiThread { overview.turnWheel(3f, 3) }
        settle()
        assertEquals(setOf(b1, b2, b2x), wanted(r1))
        assertEquals(setOf(c1), wanted(two))
        val hold = holds.of(r1, "b", "b1")
        ShadowVeloCore.demands.clear()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { overview.close() }
        while (compose.runOnUiThread<Float> { overview.progress } > 0.6f) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            compose.mainClock.advanceTimeByFrame()
        }
        assertEquals("the drum's cards keep their streams while it closes", setOf(b1, b2, b2x), wanted(r1))
        compose.runOnUiThread { overview.open() }
        // The drum's cards leave with this frame; the row's cards come with the next. While the row's card is still
        // to come, nothing of the hold's may speak: only the grace's own drop could, and with the grace at 0 it
        // fires within this frame's real time on the device's clock, ahead of the row's card.
        val before = ShadowVeloCore.demands.size
        frame()
        assertEquals("nothing was let go before the row's card came", before, ShadowVeloCore.demands.size)
        frame()
        assertSame("the row's card continues the drum's hold", hold, compose.runOnUiThread<CardHold> { holds.of(r1, "b", "b1") })
        assertEquals("the drum's card and the row's card, one leaving", 2 to 1, compose.runOnUiThread<Pair<Int, Int>> { hold.let { it.taken to it.left } })
        // From here the record speaks, and what it says is the row's own: the reopened row rests on the card it is
        // built around, two places from b1, so the row's card stands out of the pane area and lets the stream go
        // once it stands — the grace bridged the gap, and the row's own rules end what it bridged.
        val afterGap = ShadowVeloCore.demands.size
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(emptySet<SessionBlock>(), wanted(r1))
        assertEquals(emptySet<SessionBlock>(), wanted(two))
        assertTrue("b1's stream was never asked for again after the drum: ${ShadowVeloCore.demands.drop(afterGap)}",
            ShadowVeloCore.demands.drop(afterGap).none { "block:b1" in it })
    }

    @Test fun aTabThatGoesTakesItsStreams() {
        val r1 = stage()
        dragTo(5)
        assertEquals(setOf(b2, b2x), wanted(r1))
        // b2 closes on its remote: its card goes, and so does what it asked for.
        live = orderOf(a, Triple("r1", "b", listOf("b1")), c, shown = 1)
        r1.publish(onA.copy(sessions = listOf(sessionA, sessionB.copy(tabs = sessionB.tabs?.filter { it.id != "b2" }))))
        settle()
        assertFalse(b2 in wanted(r1) || b2x in wanted(r1))
    }

    @Test fun cardBlocksAreTheTerminalsTheLayoutDraws() {
        val split = LayoutNode(dir = "row", first = LayoutNode(block = "t1"), second = LayoutNode(block = "web"))
        val float = FloatingLayer("t2")
        // The terminals among the panes drawn, tiled then floating; a pane that is no terminal has no stream.
        assertEquals(listOf("t1", "t2"), cardBlocks(WindowInfo("w", layout = split, floating = listOf(float)), listOf("t1", "t2", "t3")))
        // A zoomed tab draws the zoomed pane and the floating ones.
        assertEquals(listOf("t1", "t2"), cardBlocks(WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "t1"), second = LayoutNode(block = "t3")),
            zoomed = "t1", floating = listOf(float)), listOf("t1", "t2", "t3")))
        // A terminal the tab holds in a minimized layer is in no layout: not asked for.
        assertEquals(listOf("t1"), cardBlocks(WindowInfo("w", layout = LayoutNode(block = "t1")), listOf("t1", "stashed")))
        // A tab of the session the remote shows is laid out in its windows; one of another session carries its layout.
        assertEquals(CardTab(window("c1"), listOf("block:c1")), cardTab(other, "c", "c1"))
        assertEquals(listOf("block:b2", "block:b2x"), cardTab(onA, "b", "b2")?.blocks)
        assertNull(cardTab(onA, "b", "gone"))
        assertNull(cardTab(onA, "gone", "b1"))
    }

    @Test fun cardFramesFollowTheCore() {
        val ready = mutableSetOf<String>()
        val swaps = mutableMapOf<String, Long>()
        val generations = mutableMapOf<String, Long>()
        val frames = CardFrames({ it in ready }, { swaps[it] ?: 0L }, { generations[it] ?: 1L }, tabRules::cardLook)
        frames.read(listOf("p", "q"))
        assertFalse(frames.ready)
        ready += "p"
        frames.read(listOf("p", "q"))
        assertFalse("one of two", frames.ready)
        // Both hold their screens: the first screen to draw. p drew before, with another surface.
        swaps["p"] = 7
        ready += "q"
        frames.read(listOf("p", "q"))
        assertTrue(frames.ready)
        assertFalse(frames.drawn)
        assertEquals(1, frames.screen)
        // q's pane was made anew in the core before it drew its first frame for this card, and its stream is back
        // already: no frame went back for a count of frames to see, and its generation did (#532). Its views are to be
        // made anew.
        generations["q"] = 2
        frames.read(listOf("p", "q"))
        assertTrue(frames.ready)
        assertFalse(frames.drawn)
        assertEquals(2, frames.screen)
        swaps["q"] = 1
        frames.read(listOf("p", "q"))
        assertFalse("p has drawn nothing with this card's surface", frames.drawn)
        swaps["p"] = 8
        frames.read(listOf("p", "q"))
        assertTrue(frames.drawn)
        assertEquals(2, frames.screen)
        // A pane comes while the card is drawn (a split): the card keeps the panes that stay and waits for it alone,
        // covered in its place, and makes no view anew (#532).
        frames.read(listOf("p", "q", "r"))
        assertTrue(frames.ready)
        assertTrue(frames.keeping)
        assertFalse(frames.drawn)
        assertEquals("no view was made anew for the panes that stay", 2, frames.screen)
        assertEquals(setOf("r"), frames.waiting)
        // The pane that came puts its first frame up before its stream is restored — the render thread draws as soon
        // as the surface arrives, the snapshot is restored later — and the card counts a pane as drawn only while it
        // holds its screen: the keeping goes on, the tile stays away, and the pane is still waited for, for the frame
        // it has is the renderer's empty grid (#532).
        swaps["r"] = 1
        frames.read(listOf("p", "q", "r"))
        assertTrue(frames.keeping)
        assertFalse(frames.drawn)
        assertEquals(setOf("r"), frames.waiting)
        assertEquals("no view was made anew", 2, frames.screen)
        // Its screen is restored, and the frame the pane holds counts now that the screen is real: drawn, the cover's
        // waiting set empty, and no view was made anew — the panes that stayed keep theirs.
        ready += "r"
        frames.read(listOf("p", "q", "r"))
        assertTrue(frames.drawn)
        assertFalse(frames.keeping)
        assertEquals(emptySet<String>(), frames.waiting)
        assertEquals(2, frames.screen)
        // Another pane comes (a second split): the keeping holds for the panes that stay, and the pane that came is
        // waited for alone (#532).
        frames.read(listOf("p", "q", "r", "s"))
        assertTrue(frames.keeping)
        assertFalse(frames.drawn)
        assertEquals(setOf("s"), frames.waiting)
        ready += "s"
        swaps["s"] = 1
        frames.read(listOf("p", "q", "r", "s"))
        assertTrue(frames.drawn)
        assertFalse(frames.keeping)
        assertEquals(emptySet<String>(), frames.waiting)
        assertEquals(2, frames.screen)
        // A block the tab's list still names and the core holds no pane for is a pane on its way out: its entry went
        // before the state that says so did, and the core answers no pane at all for it — no screen, no frames — while
        // the card reads neither a remake nor a lost screen in it (#532).
        generations["q"] = 0
        ready -= "q"
        swaps.remove("q")
        frames.read(listOf("p", "q", "r", "s"))
        assertTrue(frames.ready)
        assertTrue(frames.drawn)
        assertEquals(2, frames.screen)
        // The state lands, and the block leaves the tab's layout: what the card keeps stands.
        frames.read(listOf("p", "r", "s"))
        assertTrue(frames.ready)
        assertTrue(frames.drawn)
        assertEquals(2, frames.screen)
        // A tab that holds no pane is never ready, whatever it drew: the wait has nothing to wait for.
        frames.read(emptyList())
        assertFalse(frames.ready)
        assertFalse(frames.keeping)
        // The panes are back, q's pane with a screen of its own: another first screen.
        ready += "q"
        frames.read(listOf("p", "q", "r"))
        assertTrue(frames.ready)
        assertEquals(3, frames.screen)
        // A pane that lost its screen: not ready, and the next screen is another.
        ready -= "p"
        frames.read(listOf("p", "q", "r"))
        assertFalse(frames.ready)
        assertFalse(frames.drawn)
        ready += "p"
        frames.read(listOf("p", "q", "r"))
        assertTrue(frames.ready)
        assertEquals(4, frames.screen)
        // No pane at all is never ready.
        val none = CardFrames({ true }, { 1L }, { 1L }, tabRules::cardLook)
        none.read(emptyList())
        assertFalse(none.ready)
    }
}
