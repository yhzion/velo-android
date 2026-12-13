package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * The rail's window wheel walks every tab of every session of every connected remote (#510). The first tests turn the
 * strip alone ([RailScrubber]) over windows of three sessions on two remotes; the others turn it in the whole workspace
 * over two remotes of an [AppController], with orders the test chose (never the order's rules again).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowEndPullNative::class], instrumentedPackages = [CorePackage])
class RailScrubberGlobalTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var view: View
    private var app: AppController? = null

    @Before fun forget() = ShadowVeloCore.commands.clear()

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.commands.clear()
    }

    // a1 a2 | b1 on the remote one, c1 c2 on the remote two: three sessions, three groups.
    private val windows = listOf(
        WheelWindow("a1", "tab a1", "zsh", "r1", "a", 0, "alpha", "one"),
        WheelWindow("a2", "tab a2", "zsh", "r1", "a", 0, "alpha", "one"),
        WheelWindow("b1", "tab b1", "zsh", "r1", "b", 1, "beta", "one"),
        WheelWindow("c1", "tab c1", "zsh", "r2", "c", 2, "gamma", "two"),
        WheelWindow("c2", "tab c2", "zsh", "r2", "c", 2, "gamma", "two"),
    )
    private var feels: (Int, Int) -> PassFeel = ::groupFeel
    private var haptics by mutableStateOf(true)
    private val opened = mutableListOf<Int>()
    private val turned = mutableListOf<Int>()
    private val picked = mutableListOf<WheelWindow>()
    private val selected = mutableListOf<WheelWindow>()

    /** The strip alone, its windows [windows] with the one at [shown] shown. */
    private fun strip(shown: Int) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules()) {
                VeloTheme(UiSize.Medium) {
                    RailScrubber(windows, shown = shown, turns = true, haptics = haptics,
                        onOpen = { opened += 1; windows }, onTurn = { _, front -> turned += front },
                        onPick = { picked += it; true }, onSelect = { selected += it },
                        modifier = Modifier.size(60.dp, 600.dp).testTag("strip"), feel = { from, to -> feels(from, to) })
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
    }

    private val detent get() = WheelDetentDp * view.context.resources.displayMetrics.density

    /** A drag past the slop on the node tagged [tag]: the wheel opens under the finger. */
    private fun openWheel(tag: String) {
        compose.onNodeWithTag(tag).performTouchInput { down(center); moveBy(Offset(0f, -viewConfiguration.touchSlop - 1f)) }
        compose.mainClock.advanceTimeBy(300)
        forgetHaptic()
    }

    /** The finger on [tag] turns the wheel by [windows], slowly (one window to a detent), later windows for positive ones. */
    private fun turn(tag: String, windows: Float) {
        compose.onNodeWithTag(tag).performTouchInput { advanceEventTime(300); moveBy(Offset(0f, -windows * detent)) }
        compose.mainClock.advanceTimeBy(300)
    }

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    @Test fun wheelTicksTickInsideASessionAndBoundaryAcross() {
        strip(shown = 0)
        openWheel("strip")
        val tick = wheelTickFeedback(34)
        val boundary = passFeedback(PassFeel.Boundary, 34)
        fun step(windows: Float): Int {
            forgetHaptic()
            turn("strip", windows)
            return lastHaptic()
        }
        assertEquals("a1 to a2, one session", tick, step(1f))
        assertEquals("a2 to b1, another session", boundary, step(1f))
        assertEquals("b1 to c1, another remote", boundary, step(1f))
        assertEquals("c1 to c2", tick, step(1f))
        assertEquals("back into b", boundary, step(-2f))
        // The feel is the rules': what they call a boundary is felt as one.
        feels = { _, _ -> PassFeel.Boundary }
        assertEquals(boundary, step(-1f))
        // Turning sends nothing: only the front is told.
        assertEquals(emptyList<WheelWindow>(), picked)
        assertEquals(1, opened.size)
        assertEquals(listOf(0, 1, 2, 3, 4, 3, 2, 1), turned.filterIndexed { i, f -> i == 0 || turned[i - 1] != f })
        // With Haptic feedback off nothing is felt.
        haptics = false
        compose.mainClock.advanceTimeByFrame()
        assertEquals(NoHaptic, step(1f))
    }

    @Test fun wheelEndsKeepEndFeedback() {
        strip(shown = 0)
        openWheel("strip")
        val end = checkNotNull(wheelEndFeedback(34))
        // A pull past the first window: the end, as the wheel of one session felt it.
        turn("strip", -0.5f)
        assertEquals("the first window's end", end, lastHaptic())
        turn("strip", 0.5f)
        // To the last window, across both remotes, and past it.
        turn("strip", 4f)
        forgetHaptic()
        turn("strip", 0.5f)
        assertEquals("the last window's end", end, lastHaptic())
        forgetHaptic()
        turn("strip", 0.3f)
        assertEquals("once", NoHaptic, lastHaptic())
        // The same end, come back from, is felt again: back inside the wheel, up to the end's line
        // with the drawn wheel caught up, then past it by a little, so no crossing follows it.
        turn("strip", -1.5f)
        turn("strip", 0.8f)
        forgetHaptic()
        turn("strip", 0.3f)
        assertEquals("the last window's end again, come back from", end, lastHaptic())
    }

    @Test fun dividerBetweenTitlesOfTwoSessions() {
        strip(shown = 1)
        openWheel("strip")
        // a1 a2 | b1 | c1 c2: a divider after a2 and after b1, and none inside a session.
        compose.drawn("wheel-divider-1").assertExists()
        compose.drawn("wheel-divider-2").assertExists()
        compose.drawn("wheel-divider-0").assertDoesNotExist()
        compose.drawn("wheel-divider-3").assertDoesNotExist()
        assertEquals(listOf(1, 2), windows.indices.filter { dividerAfter(windows, it) })
        // On the drum halfway between the two titles, as it turns and as it opens: a2 in front, it stands under a2 and
        // over b1; turned to b1, over b1 still.
        for (open in listOf(0.4f, 1f)) for (position in listOf(1f, 1.3f, 2f)) {
            val divider = drumDividerAngle(1, position, open)
            assertEquals("$open $position", (drumTitleAngle(1, position, open) + drumTitleAngle(2, position, open)) / 2, divider, 0.001f)
        }
        assertTrue(drumDividerAngle(1, 2f, 1f) < drumTitleAngle(2, 2f, 1f))
        // It turns with the drum: turned to c1, the divider over it is still in sight.
        turn("strip", 2f)
        compose.drawn("wheel-divider-2").assertExists()
        assertTrue(drumTitleVisible(drumDividerAngle(2, 3f, 1f), 1f))
        // Never across the front lens: under it, on its edge on the divider's side; outside it, where it is.
        assertEquals(31f, drumDividerOffset(20f, 31f), 0f)
        assertEquals(-31f, drumDividerOffset(-3f, 31f), 0f)
        assertEquals(-40f, drumDividerOffset(-40f, 31f), 0f)
        assertEquals(60f, drumDividerOffset(60f, 31f), 0f)
    }

    @Test fun screenReaderValueNamesSessionAndRemote() {
        strip(shown = 2)
        val node = compose.onNodeWithTag("strip").fetchSemanticsNode()
        assertEquals(WheelName, node.config[SemanticsProperties.ContentDescription].single())
        // The tab, its session and its remote, then its place among every tab.
        assertEquals("tab b1, session beta on one, 3 of 5", node.config[SemanticsProperties.StateDescription])
        assertEquals(5f, node.config[SemanticsProperties.ProgressBarRangeInfo].range.endInclusive, 0f)
        // A step goes to the next tab, on the other remote: it is shown at once.
        compose.runOnIdle { node.config[SemanticsActions.SetProgress].action!!.invoke(4f) }
        assertEquals(listOf("c1"), selected.map { it.id })
        assertEquals("two", selected.single().remoteName)
        // A wheel of one session names its tab alone, as before.
        assertEquals("build, 3 of 12", wheelValueText(WheelWindow("x", "build", null), 2, 12))
    }

    // The workspace over two remotes.

    private fun window(id: String) = WindowInfo(id, label = id, layout = LayoutNode(block = "block:$id"))
    private fun tab(id: String, shown: Boolean = false) = TabInfo(id, label = "tab $id", panes = 1, program = "zsh", cwd = "~/src", block = "block:$id", active = shown)

    private val sessionA = SessionInfo("a", "alpha", listOf(tab("a1"), tab("a2", shown = true)))
    private val sessionB = SessionInfo("b", "beta", listOf(tab("b1", shown = true), tab("b2")))
    /** The first remote shows the session a and its tab a2. */
    private val onA = UiState(status = "connected", server = "one", sessions = listOf(sessionA, sessionB), session = "a",
        windows = listOf(window("a1"), window("a2")), window = "a2", focused = "block:a2")
    private val other = UiState(status = "connected", server = "two", sessions = listOf(SessionInfo("c", "gamma", listOf(tab("c1", shown = true)))),
        session = "c", windows = listOf(window("c1")), window = "c1", focused = "block:c1")

    /** The orders the test chose: the wheel's (no New Tab cards) and the row's (with them). Read as state, as the core's answer is. */
    private var wheelOrder by mutableStateOf(GlobalOrder.Empty)
    private var rowOrder by mutableStateOf(GlobalOrder.Empty)
    private val orderRules = object : GlobalTabRules {
        override fun order(input: String) = if ("\"newTabs\":false" in input) wheelOrder else rowOrder
        override fun feel(fromGroup: Int, toGroup: Int) = groupFeel(fromGroup, toGroup)
        // The cards of these tests have no connection to ask: they stay their tiles.
        override fun cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean) = false
        override fun cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean) = CardFace.Tile
        override fun cardLook(was: CardLook, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean) = CardLook.None
    }

    /** An order of [sessions], each a remote, a session and its tabs, with each session's New Tab card when [newTabs]. */
    private fun orderOf(vararg sessions: Triple<String, String, List<String>>, shown: Int, newTabs: Boolean) = GlobalOrder(
        sessions.withIndex().flatMap { (group, s) -> (if (newTabs) s.third + null else s.third).map { GlobalSlot(s.first, s.second, it, group) } }, shown)

    private fun settle(ms: Long = 700) {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** The workspace over the remotes one (a1 a2 | b1 b2) and two (c1); one is active, showing a2. */
    private fun workspace(): Pair<io.github.yhzion.velo.HostConnection, io.github.yhzion.velo.HostConnection> {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), orderRules)
            .also { this.app = it }
        app.addRemote("one", "https://one.example.ts.net")
        app.addRemote("two", "https://two.example.ts.net")
        val (first, second) = app.rows
        val one = checkNotNull(app.connectionOf(first))
        val two = checkNotNull(app.connectionOf(second))
        app.activate(first.url)
        one.publish(onA)
        two.publish(other)
        val a = Triple(first.id, "a", listOf("a1", "a2"))
        val b = Triple(first.id, "b", listOf("b1", "b2"))
        val c = Triple(second.id, "c", listOf("c1"))
        wheelOrder = orderOf(a, b, c, shown = 1, newTabs = false)
        rowOrder = orderOf(a, b, c, shown = 1, newTabs = true)
        compose.setContent {
            view = LocalView.current
            val active = checkNotNull(app.active)
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, active, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        assertSame(one, app.active)
        ShadowVeloCore.commands.clear()
        return one to two
    }

    /** The rail's counter says the place [number] of [count]. */
    private fun assertCounter(number: Int, count: Int) =
        compose.onNodeWithTag("rail-page-counter").assert(androidx.compose.ui.test.hasContentDescription("Tab $number of $count"))

    private fun sent(op: String) = ShadowVeloCore.commands.filter { it.contains("\"op\":\"$op\"") }

    /** A drag on the rail's strip in the workspace, and the drum opened under it. */
    private fun holdWheel() {
        compose.mainClock.autoAdvance = false
        openWheel("rail-strip")
        compose.mainClock.advanceTimeBy(1_000)
    }

    /** The finger lifts from the rail's strip, and everything comes to rest. */
    private fun letGo() {
        compose.onNodeWithTag("rail-strip").performTouchInput { advanceEventTime(300); up() }
        compose.mainClock.advanceTimeBy(100)
        settle(1_500)
    }

    private fun selectedChips() = compose.onAllNodesWithContentDescriptionSelected()

    /** The descriptions of the strip's chips that are the current one. */
    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithContentDescriptionSelected(): List<String> =
        onAllNodes(androidx.compose.ui.test.hasContentDescription("Session", substring = true)).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
            .map { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString() }

    @Test fun stripShowsWhileTheWheelTurns() {
        workspace()
        // The rail counts the shown tab's place among every tab of every remote: a2 is the second of five.
        assertCounter(2, 5)
        holdWheel()
        // The strip is up with the drum, its current chip the shown session's.
        assertEquals(listOf("Session alpha, 2 tabs"), selectedChips())
        // Into b: its chip, and the counter with it.
        turn("rail-strip", 1f)
        assertEquals(listOf("Session beta, 2 tabs"), selectedChips())
        assertCounter(3, 5)
        // On to c, on the other remote: its chip on its remote.
        turn("rail-strip", 2f)
        assertEquals(listOf("Session gamma on two, 1 tab"), selectedChips())
        assertCounter(5, 5)
        // The drum draws that tab's card, with its name beside it.
        compose.drawn("other-card-c1").assertExists()
        // Turning sent nothing.
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        // Back to a2 and let go: the release explicitly picks a2, even though it was already shown.
        turn("rail-strip", -3f)
        assertEquals(listOf("Session alpha, 2 tabs"), selectedChips())
        letGo()
        assertEquals(listOf("""{"op":"selectWindow","window":"a2"}"""), sent("selectWindow"))
        assertCounter(2, 5)
        // The wheel let go, the strip went with the drum.
        assertEquals(emptyList<Any>(), stripChips())
    }

    /** The strip's chips on the screen. */
    private fun stripChips() = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Session ", substring = true)).fetchSemanticsNodes()

    @Test fun theStripTakesNoTapWhileTheWheelTurns() {
        val (one, _) = workspace()
        holdWheel()
        // Seen, not touched: a chip has no click and no long press while the finger turns the wheel.
        val beta = compose.onNodeWithContentDescription("Session beta, 2 tabs")
        val actions = beta.fetchSemanticsNode().config
        assertEquals(null, actions.getOrNull(SemanticsActions.OnClick))
        assertEquals(null, actions.getOrNull(SemanticsActions.OnLongClick))
        // A thumb on it all the same: nothing is sent, the chip is no current one, and the wheel turns on under the finger.
        beta.performTouchInput { down(7, center); advanceEventTime(50); up(7) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals(emptyList<String>(), ShadowVeloCore.commands.toList())
        assertEquals(listOf("Session alpha, 2 tabs"), selectedChips())
        turn("rail-strip", 3f)
        assertEquals(listOf("Session gamma on two, 1 tab"), selectedChips())
        letGo()
        assertEquals(listOf("""{"op":"selectWindow","session":"c","window":"c1"}"""), sent("selectWindow"))
        assertEquals(emptyList<String>(), sent("selectSession"))
        assertEquals(emptyList<Any>(), stripChips())
        // Once the wheel is let go, the strip of an open overview takes taps again.
        checkNotNull(one)
    }

    @Test fun theLandedCardStaysWhileTheDrumCloses() {
        workspace()
        holdWheel()
        // a2 -> b1 -> b2: in front, a card of another session on this remote.
        turn("rail-strip", 2f)
        compose.mainClock.advanceTimeBy(300)
        val stage = compose.onNodeWithTag("overview-stage").fetchSemanticsNode().boundsInRoot
        val held = compose.drawn("other-card-b2").fetchSemanticsNode().boundsInRoot.center.y
        compose.onNodeWithTag("rail-strip").performTouchInput { advanceEventTime(16); up() }
        // While the drum closes and its session is on its way, the card grows where it stands: no jump off the stage.
        var drawn = 0
        for (frame in 1..14) {
            compose.mainClock.advanceTimeByFrame()
            val nodes = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("other-card-b2"), useUnmergedTree = true).fetchSemanticsNodes()
            val card = nodes.singleOrNull()?.boundsInRoot ?: continue
            drawn++
            assertTrue("frame $frame: b2 at ${card.center.y}, held at $held, stage $stage",
                kotlin.math.abs(card.center.y - held) < stage.height * 0.12f)
        }
        assertTrue("the card was drawn while the drum closed ($drawn frames)", drawn >= 10)
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b2"}"""), sent("selectWindow"))
    }

    @Test fun releaseOnAGoneTabOfTheShownSessionSendsNothing() {
        val (one, _) = workspace()
        holdWheel()
        turn("rail-strip", -1f)
        // While the finger holds the wheel on a1, a1 goes.
        val gone = sessionA.copy(tabs = listOf(tab("a2", shown = true)))
        compose.runOnIdle { one.publish(onA.copy(sessions = listOf(gone, sessionB), windows = listOf(window("a2")))) }
        compose.mainClock.advanceTimeBy(100)
        forgetHaptic()
        letGo()
        // Nothing is asked for and nothing is felt as done: a2 stays.
        assertEquals(emptyList<String>(), sent("selectWindow"))
        assertNotEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        assertEquals("a2", one.state.window)
    }

    @Test fun releaseOnAnotherRemoteActivatesIt() {
        val (_, two) = workspace()
        holdWheel()
        turn("rail-strip", 3f)
        forgetHaptic()
        letGo()
        // Letting go there is felt as done; that remote is the active one, and was told to show the tab with its session.
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        assertSame("the other remote is active", two, checkNotNull(app).active)
        assertEquals(listOf("""{"op":"selectWindow","session":"c","window":"c1"}"""), sent("selectWindow"))
        assertEquals(emptyList<String>(), sent("selectSession"))
        // Its overview is not open: the wheel let go is no overview.
        compose.onNodeWithContentDescription("Session gamma, 1 tab").assertDoesNotExist()
    }

    @Test fun releaseOnAnotherSessionShowsIt() {
        val (one, _) = workspace()
        holdWheel()
        turn("rail-strip", 2f)
        letGo()
        // One selectWindow names the session and the tab (D4); the drum closed.
        assertEquals(listOf("""{"op":"selectWindow","session":"b","window":"b2"}"""), sent("selectWindow"))
        assertSame(one, checkNotNull(app).active)
        compose.runOnIdle { one.publish(onA.copy(session = "b", windows = listOf(window("b1"), window("b2")), window = "b2", focused = "block:b2")) }
        settle()
        assertCounter(4, 5)
        assertEquals("nothing more was sent", 1, sent("selectWindow").size)
    }

    @Test fun landingOnAGoneSlotStays() {
        val (one, _) = workspace()
        holdWheel()
        turn("rail-strip", 3f)
        // While the finger holds the wheel on c1, its remote goes: the title stays under the finger.
        val (first, _) = checkNotNull(app).rows
        val a = Triple(first.id, "a", listOf("a1", "a2"))
        val b = Triple(first.id, "b", listOf("b1", "b2"))
        wheelOrder = orderOf(a, b, shown = 1, newTabs = false)
        rowOrder = orderOf(a, b, shown = 1, newTabs = true)
        compose.mainClock.advanceTimeBy(100)
        compose.drawn("wheel-title-c1-name").assertExists()
        forgetHaptic()
        letGo()
        // Nothing is sent, nothing is gone to, nothing is felt as done, and the shown tab stays.
        assertEquals(emptyList<String>(), sent("selectWindow"))
        assertSame(one, checkNotNull(app).active)
        assertNotEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        assertEquals("a2", one.state.window)
        assertCounter(2, 4)
        assertFalse("the drum closed", compose.onAllNodes(androidx.compose.ui.test.hasTestTag("other-card-c1"), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty())
    }

    // The strip composed as the workspace composes it (Workspace.kt: the same derivations, [closedWheelWindows] of
    // [wheelOrderOf]'s order), with a count of the compositions: what a title change on another remote costs the rail
    // (#525). The workspace tests above cannot count; this counter is the measure.

    /** How many times the strip has composed: it grows only when the closed wheel's windows change. */
    private var stripCompositions = 0
    /** The closed wheel's windows as the last composition read them, to be compared by identity. */
    private var closedSeen: List<WheelWindow> = emptyList()

    /** The workspace's rail strip alone, its derivations the workspace's and the count kept. Returns the two connections. */
    private fun countingStrip(): Pair<io.github.yhzion.velo.HostConnection, io.github.yhzion.velo.HostConnection> {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), orderRules)
            .also { this.app = it }
        app.addRemote("one", "https://one.example.ts.net")
        app.addRemote("two", "https://two.example.ts.net")
        val (first, second) = app.rows
        val one = checkNotNull(app.connectionOf(first))
        val two = checkNotNull(app.connectionOf(second))
        app.activate(first.url)
        one.publish(onA)
        two.publish(other)
        val a = Triple(first.id, "a", listOf("a1", "a2"))
        val b = Triple(first.id, "b", listOf("b1", "b2"))
        val c = Triple(second.id, "c", listOf("c1"))
        wheelOrder = orderOf(a, b, c, shown = 1, newTabs = false)
        rowOrder = orderOf(a, b, c, shown = 1, newTabs = true)
        compose.mainClock.autoAdvance = false
        stripCompositions = 0
        compose.setContent {
            view = LocalView.current
            val conn = checkNotNull(app.active)
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    // As the workspace's strip derives it (#525): the order, the closed windows, the shown place.
                    val order = remember(app) { derivedStateOf { wheelOrderOf(app) } }
                    val windows = remember(app) { derivedStateOf { closedWheelWindows(app, conn, true, order.value) } }
                    val slots = remember(app) { derivedStateOf { globalWheelSlots(order.value, app.activeRemote?.id, conn.steady) } }
                    val shown = remember(app) { derivedStateOf { wheelShownOf(slots.value, app.activeRemote?.id, conn.steady) } }
                    // The measure (#525): this scope composes again only when the closed wheel's windows change.
                    stripCompositions++
                    closedSeen = windows.value
                    RailScrubber(windows.value, shown = shown.value, turns = true, haptics = true,
                        onOpen = { opened += 1; namedWheelWindows(app, conn, true, order.value) },
                        onTurn = { _, _ -> }, onPick = { true }, onSelect = {},
                        modifier = Modifier.size(60.dp, 600.dp).testTag("strip"))
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        return one to two
    }

    /** The other remote's state with its tab named by [title] alone: its label gone, as an agent's title names the row. */
    private fun agentTitled(title: String) = other.copy(sessions = listOf(SessionInfo("c", "gamma",
        listOf(TabInfo("c1", block = "block:c1", title = title, panes = 1, program = "zsh", cwd = "~/src", active = true)))))

    @Test fun aTitleChangeOnAnotherRemoteComposesTheRailNoMore() {
        countingStrip()
        val at = stripCompositions
        val closed = closedSeen
        assertTrue("the strip composed to begin with", at > 0)
        // An agent on the other remote changes its title, several times a second: none of it may reach the closed wheel.
        compose.runOnIdle { checkNotNull(app?.connectionOf(checkNotNull(app).rows[1]))?.publish(agentTitled("an agent's title, at work")) }
        settle(300)
        assertEquals("the strip composed no more", at, stripCompositions)
        assertSame("the closed wheel's windows are the ones it had", closed, closedSeen)
    }

    @Test fun openingTheWheelNamesTheOtherTabsAsTheyAreNamedNow() {
        val (_, two) = workspace()
        // An agent on the other remote renamed its tab while the wheel was closed.
        compose.runOnIdle { two.publish(agentTitled("renamed while shut")) }
        settle(300)
        // The counter still counts places, not names: c1 kept its place, a2 kept its place.
        assertCounter(2, 5)
        holdWheel()
        // The drum names the tab as it is named now, not as it was when the rail was last composed.
        compose.drawn("wheel-title-c1-name").assertTextEquals("renamed while shut")
    }

    @Test fun aWorkspaceOfOneTabTurnsTheWheelOfItAlone() {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), orderRules)
            .also { this.app = it }
        app.addRemote("one", "https://one.example.ts.net")
        val first = app.rows.single()
        val one = checkNotNull(app.connectionOf(first))
        app.activate(first.url)
        one.publish(UiState(status = "connected", server = "one", sessions = listOf(SessionInfo("a", "alpha", listOf(tab("a1", shown = true)))),
            session = "a", windows = listOf(window("a1")), window = "a1", focused = "block:a1"))
        wheelOrder = orderOf(Triple(first.id, "a", listOf("a1")), shown = 0, newTabs = false)
        rowOrder = wheelOrder
        compose.setContent {
            view = LocalView.current
            val active = checkNotNull(app.active)
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, active, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        ShadowVeloCore.commands.clear()
        // One tab is nothing to turn to: the slider is silent, and the strip still turns the wheel of it alone.
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(WheelName)).fetchSemanticsNodes().isEmpty())
        holdWheel()
        compose.drawn("wheel-title-a1-name").assertExists()
        letGo()
        assertEquals(listOf("""{"op":"selectWindow","window":"a1"}"""), sent("selectWindow"))
    }

    private companion object {
        const val NoHaptic = -1
    }
}
