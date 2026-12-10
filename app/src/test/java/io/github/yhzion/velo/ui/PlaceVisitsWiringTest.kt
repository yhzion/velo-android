package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.RecordingShortcutRules
import io.github.yhzion.velo.ShortcutOpening
import io.github.yhzion.velo.ShortcutStep
import io.github.yhzion.velo.ShortcutTarget
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Place
import io.github.yhzion.velo.core.PlaceBeing
import io.github.yhzion.velo.core.PlaceEchoMillis
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.homeShortcutGate
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.time.Duration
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

private fun there(place: Place) = PlaceBeing.There

/** No entries on a side of the history. */
private val none: List<Place> = emptyList()

private const val oneUrl = "https://one.example.ts.net"
private const val twoUrl = "https://two.example.ts.net"
private val tabA = Place(hostKey(oneUrl), "s1", "a")
private val tabB = Place(hostKey(twoUrl), "s2", "b")
private val tabC = Place(hostKey(oneUrl), "s1", "c")
private val tabX = Place(hostKey(twoUrl), "s2", "x")

/** The first remote, showing [window] of its session, whose tabs are `a` and `c`. */
private fun firstRemote(window: String) = UiState(status = "connected", server = "one", session = "s1", focused = "a",
    sessions = listOf(SessionInfo("s1", tabs = listOf(TabInfo("a"), TabInfo("c")))),
    windows = listOf(WindowInfo("a", layout = LayoutNode(block = "a")), WindowInfo("c", layout = LayoutNode(block = "c"))), window = window)

/** The tabs of the second remote's session: `x`, then `b`. */
private val secondTabs = listOf(SessionInfo("s2", tabs = listOf(TabInfo("x"), TabInfo("b"))))

/** The second remote: [status], listing [sessions], and showing [window] of its session, or no session with null. */
private fun secondRemote(window: String? = "b", status: String = "connected", sessions: List<SessionInfo> = secondTabs) = UiState(
    status = status, server = "two", sessions = sessions, session = window?.let { "s2" },
    windows = window?.let { listOf(WindowInfo(it, layout = LayoutNode(block = "block-$it"))) }.orEmpty(), window = window,
)

/** The command the sidebar's tab row sends for [window] of the session `s`. */
private fun selectWindow(window: String) = """{"op":"selectWindow","session":"s","window":"$window"}"""

/** The command a step sends for tab [window] of session [session]. */
private fun selectWindow(session: String, window: String) = """{"op":"selectWindow","session":"$session","window":"$window"}"""

/**
 * The places the person visited (#634) through the real wiring, over real [AppController]s and connections on the
 * shadow core (which keeps what was sent): the workspace feeds the history from the remotes' states, a navigation is
 * told of where it is sent, the chords and the palette follow the ways the history has, and a home-screen shortcut's
 * opening is a visit when its place shows. The remotes answer when the test says so, also late, and the clock is the
 * test's: what a step sends is read before its effect arrives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PlaceVisitsWiringTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var app: AppController
    private lateinit var remote: Remote
    private lateinit var conn: HostConnection
    private lateinit var input: TerminalInputView

    private val key get() = hostKey(remote.url)
    private val visits get() = app.places.visits
    private val current get() = visits.history.current
    private val w1 get() = Place(key, "s", "w1")
    private val w2 get() = Place(key, "s", "w2")
    private val w3 get() = Place(key, "s", "w3")

    /** What the core was asked since the test began or the list was cleared: every command, from any remote's connection. */
    private val sent get() = ShadowVeloCore.commands.toList()

    /** The number the newest op [op] was sent with, read from what the core was asked: the core's answer names it again. */
    private fun tagOf(op: String): Long = Regex("\"tag\":(\\d+)").find(ShadowVeloCore.commands.last { it.startsWith("{\"op\":\"$op\"") })!!.groupValues[1].toLong()

    /** The remote showing [window] of its session `s`, which lists [tabs]. */
    private fun showing(window: String, tabs: List<String> = listOf("w1", "w2", "w3", "w4")) = UiState(
        status = "connected", server = "velo", session = "s", focused = "a", sessions = listOf(SessionInfo("s", tabs = (tabs + window).distinct().map { TabInfo(it) })),
        windows = (tabs + window).distinct().map { WindowInfo(it, layout = LayoutNode(block = "block-$it")) }, window = window,
    )

    @Before fun sentNothing() {
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
    }

    @After fun destroy() {
        app.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
    }

    /** The app with a saved remote for each label and address, the first drawn, and its connection over the shadow core. */
    private fun startApp(vararg remotes: Pair<String, String>) {
        app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        for ((label, url) in remotes) app.addRemote(label, url)
        remote = app.saved.first()
        conn = checkNotNull(app.active)
    }

    private fun showWorkspace() {
        compose.setContent {
            val view: View = LocalView.current
            val terminalInput = remember { TerminalInputView(view.context).also { input = it } }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
                LocalTypingFeelRules provides BoardTypingRules,
            ) { VeloTheme(UiSize.Medium) {
                Workspace(app, conn, terminalInput, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = false, onSettings = {}, onTailscale = {})
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The remote shows [state] as the core would publish it, and the workspace has read it. */
    private fun theRemotePublishes(connection: HostConnection, state: UiState) {
        compose.runOnIdle { connection.publish(state) }
        compose.waitForIdle()
    }

    /** The person picks [window] of the shown session in the sidebar: the tab is asked for, and the remote shows it. */
    private fun visit(window: String) {
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to window) }
        compose.waitForIdle()
        theRemotePublishes(conn, showing(window))
    }

    /** Whether each chord is offered now. */
    private fun chords() = compose.runOnIdle { (input.onPreviousPlaceShortcut != null) to (input.onNextPlaceShortcut != null) }

    /** The palette, with "place" typed: the two commands alone are listed. */
    private fun openPalette() {
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("place")
    }

    /**
     * Whether the palette lists each command as enabled, beside whether each chord is offered at the same moment (the
     * chords are withdrawn while the palette is open, so they are read first). The palette is closed again.
     */
    private fun ways(): List<Boolean> {
        val offered = chords()
        openPalette()
        fun enabled(tag: String) = !compose.onNodeWithTag(tag).fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        val listed = enabled("palette-row-previous-place") to enabled("palette-row-next-place")
        // A tap outside the palette, on the scrim's own corner, closes it.
        compose.onNodeWithTag("palette-scrim").performTouchInput { click(Offset(8f, height - 8f)) }
        compose.waitForIdle()
        assertEquals("the palette's commands and the chords", offered, listed)
        return offered.toList()
    }

    /**
     * The history's entries behind the current one, nearest first, and ahead of it. It is walked as the screen would
     * move it, so that it is left as it was, the entry the person last came to included.
     */
    private fun around(): Pair<List<Place>, List<Place>> {
        val history = visits.history
        val start = history.current
        val behind = mutableListOf<Place>()
        while (true) {
            val way = history.wayTo(forward = false, being = ::there, drop = false) ?: break
            behind += way.place
            history.follow(way.index)
        }
        // Back where it was, then on: the start is in neither list.
        history.follow(behind.size)
        val ahead = mutableListOf<Place>()
        while (true) {
            val way = history.wayTo(forward = true, being = ::there, drop = false) ?: break
            ahead += way.place
            history.follow(way.index)
        }
        history.follow(behind.size)
        assertEquals(start, history.current)
        return behind to ahead
    }

    /**
     * Two remotes, each of one session, and the person at C after A on the first, B on the second, and C on the first
     * again (the second was drawn in between, so the first one's own later tab is where its row takes them back).
     */
    private fun visitedAcrossTwoRemotes(): Pair<HostConnection, HostConnection> {
        val c1 = checkNotNull(app.connectionOf(app.saved[0]))
        val c2 = checkNotNull(app.connectionOf(app.saved[1]))
        theRemotePublishes(c1, firstRemote("a"))
        showWorkspace()
        assertEquals(tabA, current)
        // The second remote's row, and a moment later its tab.
        compose.runOnIdle { app.activate(twoUrl) }
        theRemotePublishes(c2, secondRemote(window = null))
        assertEquals(tabA, current)
        theRemotePublishes(c2, secondRemote("b"))
        assertEquals(tabB, current)
        assertEquals(listOf(tabA) to none, around())
        // The first remote shows C meanwhile, and its row takes the person back to it.
        theRemotePublishes(c1, firstRemote("c"))
        assertEquals(tabB, current)
        compose.runOnIdle { app.activate(oneUrl) }
        compose.waitForIdle()
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
        return c1 to c2
    }

    @Test fun anExtraAddressOfTheSameServerKeepsPlaceHistoryOnTheRemoteThatConnectsIt() {
        val kUrl = "https://studio.example.ts.net"
        val eUrl = "http://192.168.1.20:7297"
        val pcUrl = "https://pc.example.ts.net"
        startApp("Studio" to kUrl, "Studio LAN" to eUrl, "PC" to pcUrl)
        val kRemote = app.saved[0]
        val eRemote = app.saved[1]
        val kConn = checkNotNull(app.ownConnection(kRemote))
        val eConn = checkNotNull(app.ownConnection(eRemote))
        val state = showing("w1").copy(serverHostId = "host-1")
        compose.runOnIdle {
            eConn.publish(state)
            kConn.publish(state)
        }
        compose.waitForIdle()
        val kKey = hostKey(kRemote.url)
        val eKey = hostKey(eRemote.url)
        assertTrue(eKey != kKey)
        assertNull(app.ownConnection(eRemote))

        compose.runOnIdle {
            app.activate(pcUrl)
            app.activate(eRemote.url)
            val shown = checkNotNull(shownPlace(app))
            assertEquals(kKey, shown.remote)
            assertEquals(kKey, checkNotNull(app.activeRemote).let { hostKey(it.url) })
            visits.shown(shown)
            assertFalse(visits.waiting)
        }
    }

    @Test fun theWorkspaceFeedsTheHistoryTheConnectionsTellItAndTheChordsFollowTheWays() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        // The list starts with the place the app shows, and neither way is open.
        compose.runOnIdle {
            assertEquals(w1, visits.history.current)
            assertNull(input.onPreviousPlaceShortcut)
            assertNull(input.onNextPlaceShortcut)
        }
        // A tab picked in the sidebar: told of where its op is sent, and a visit when it shows.
        compose.runOnIdle {
            conn.op("selectWindow", "session" to "s", "window" to "w2")
            assertTrue(visits.waiting)
            assertEquals(w1, visits.history.current)
            conn.publish(showing("w2"))
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(w2, visits.history.current)
            assertEquals(w1, visits.history.neighbour(forward = false, being = ::there))
            // Back is a way now; forward is not.
            assertNotNull(input.onPreviousPlaceShortcut)
            assertNull(input.onNextPlaceShortcut)
            // The server's own step shows the first tab, an entry: the list is where the screen is, and nothing is written.
            conn.publish(showing("w1"))
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(w1, visits.history.current)
            assertEquals(none to listOf(w2), around())
            // So back is no way now, and forward is.
            assertNull(input.onPreviousPlaceShortcut)
            assertNotNull(input.onNextPlaceShortcut)
            // Next place shows the entry as the sidebar shows a tab, and the history's own showing is told of nowhere as
            // a navigation of the person's. Next again at once, while it is on its way: refused.
            ShadowVeloCore.commands.clear()
            input.onNextPlaceShortcut!!.invoke()
            input.onNextPlaceShortcut!!.invoke()
            assertEquals(listOf(selectWindow("w2")), sent)
            assertTrue(visits.waiting)
            conn.publish(showing("w2"))
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(w2, visits.history.current)
            // No second entry for the tab the step showed.
            assertEquals(listOf(w1) to none, around())
            assertNull(input.onNextPlaceShortcut)
        }
    }

    @Test fun aHomeScreenShortcutsOpeningIsAVisitWhenItsPlaceShows() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, UiState(status = "connected"))
        val target = Place(key, "session:a", "window:x")
        val gate = RecordingShortcutRules({ ShortcutTarget(remote.id, "session:a", "window:x") }) { ShortcutOpening(ShortcutStep.SelectTab) }
        compose.setContent { homeShortcutGate(app, "velo-shortcut://open/test", gate, leave = {}).notice?.invoke() }
        compose.waitForIdle()
        // The gate asked the connection for the tab: the history keeps the intent, and has no visit yet.
        assertEquals(listOf(selectWindow("session:a", "window:x")), ShadowVeloCore.commands.filter { it.contains("\"op\":\"selectWindow\"") })
        compose.runOnIdle {
            assertTrue(visits.waiting || visits.owed)
            assertNull(visits.history.current)
            // Its tab shows: that is the visit.
            visits.shown(target)
            assertEquals(target, visits.history.current)
        }
    }

    @Test fun aRemoteThatIsDownIsPassedAndKeptAndOneThatNoLongerHasThePlaceIsDropped() {
        startApp("one" to oneUrl, "two" to twoUrl)
        val (c1, c2) = visitedAcrossTwoRemotes()
        // The second remote's link drops.
        theRemotePublishes(c2, secondRemote("b", status = "reconnecting"))
        // Previous place from C: B's remote is down, so B is passed and told nothing; A is asked of the first remote.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s1", "a")), sent)
        assertTrue(visits.waiting)
        // The step is not committed before its place shows.
        assertEquals(tabC, current)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(tabC, current)
        theRemotePublishes(c1, firstRemote("a"))
        assertEquals(tabA, current)
        assertEquals(none to listOf(tabB, tabC), around())
        // The second remote is back: Next place is B, which it shows already, so only its remote is drawn.
        theRemotePublishes(c2, secondRemote("b"))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), sent)
        assertSame(c2, app.active)
        assertEquals(tabB, current)
        assertEquals(listOf(tabA) to listOf(tabC), around())
        // And the way on is C, on the first remote.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s1", "c")), sent)
        assertSame(c1, app.active)
        theRemotePublishes(c1, firstRemote("c"))
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
        // The second remote drops again: Previous place passes B and asks A of the first remote.
        theRemotePublishes(c2, secondRemote("b", status = "reconnecting"))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s1", "a")), sent)
        theRemotePublishes(c1, firstRemote("a"))
        assertEquals(tabA, current)
        // The second remote is up again and lists no such session: that is confirmed, and B is gone for good.
        theRemotePublishes(c2, secondRemote(window = null, sessions = emptyList()))
        assertEquals(none to listOf(tabB, tabC), around())
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s1", "c")), sent)
        theRemotePublishes(c1, firstRemote("c"))
        assertEquals(tabC, current)
        assertEquals(listOf(tabA) to none, around())
    }

    @Test fun aSlowArrivalAfterTheWaitLandsAndNeverTruncatesTheWayForward() {
        startApp("one" to oneUrl, "two" to twoUrl)
        val (c1, c2) = visitedAcrossTwoRemotes()
        // The second remote lists B, but shows no session yet, as right after a reconnect.
        theRemotePublishes(c2, secondRemote(window = null))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s2", "b")), sent)
        assertSame(c2, app.active)
        assertTrue(visits.waiting)
        assertEquals(tabC, current)
        // Longer than the app waits for a place: the step is given up. Steps are offered again, and the history is as it was.
        compose.mainClock.advanceTimeBy(PlaceWaitMillis + 1_000)
        compose.waitForIdle()
        assertFalse(visits.waiting)
        assertTrue(visits.owed)
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
        assertTrue(chords().first)
        // The remote shows a tab of its own on the way: the screen follows, the history does not.
        theRemotePublishes(c2, secondRemote("x"))
        assertEquals(tabX, visits.shown)
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
        // B comes late: the step lands, C is still the way forward, and the cursor is where the screen is.
        compose.mainClock.advanceTimeBy(10_000)
        theRemotePublishes(c2, secondRemote("b"))
        assertEquals(tabB, current)
        assertEquals(listOf(tabA) to listOf(tabC), around())
        assertEquals(tabB, shownPlace(app))
        // The first remote moved on to its own tab A meanwhile. Next place is C, as it was before the slow step: the
        // first remote is drawn, and asked for C.
        theRemotePublishes(c1, firstRemote("a"))
        assertEquals(tabB, current)
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s1", "c")), sent)
        assertSame(c1, app.active)
        theRemotePublishes(c1, firstRemote("c"))
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
    }

    @Test fun rapidPreviousAndNextAreAnsweredInOrderAndTheScreenEndsWhereTheCursorIs() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        visit("w3")
        // Back to the middle entry first, where both ways are open.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        theRemotePublishes(conn, showing("w2"))
        assertEquals(listOf(selectWindow("w2")), sent)
        assertEquals(w2, current)
        assertEquals(listOf(w1) to listOf(w3), around())
        // The chords as a keyboard takes them at W2: one after the other, before the screen can change.
        val previous = compose.runOnIdle { checkNotNull(input.onPreviousPlaceShortcut) }
        val next = compose.runOnIdle { checkNotNull(input.onNextPlaceShortcut) }
        ShadowVeloCore.commands.clear()
        compose.runOnIdle {
            previous()
            next()
        }
        compose.waitForIdle()
        // One selection, of the first key: the second arrived while the first was on its way, and is not answered.
        assertEquals(listOf(selectWindow("w1")), sent)
        assertTrue(visits.waiting)
        assertEquals(w2, current)
        assertEquals(listOf(false, false), ways())
        // The remote is slow; nothing moves meanwhile.
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(w2, current)
        theRemotePublishes(conn, showing("w1"))
        // The screen and the cursor are the same place, and nothing ahead was dropped.
        assertEquals(w1, current)
        assertEquals(w1, shownPlace(app))
        assertEquals(none to listOf(w2, w3), around())
        assertEquals(listOf(false, true), ways())
        // Next place again, now that the first has landed: W2, and it lands.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w2")), sent)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(w2, shownPlace(app))
        assertEquals(listOf(w1) to listOf(w3), around())
    }

    @Test fun aTabAnotherClientSelectsIsNoVisitAndNextStillGoesToTheEntryAhead() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        visit("w3")
        assertEquals(listOf(w2, w1) to none, around())
        // Previous place, and the remote answers.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        theRemotePublishes(conn, showing("w2"))
        assertEquals(listOf(selectWindow("w2")), sent)
        assertEquals(w2, current)
        assertEquals(listOf(w1) to listOf(w3), around())
        // Another client of the same user selects a tab of the session: the screen follows, the history does not.
        theRemotePublishes(conn, showing("w4"))
        assertEquals(Place(key, "s", "w4"), visits.shown)
        assertEquals(w2, current)
        assertEquals(listOf(w1) to listOf(w3), around())
        // Next place is still the entry that was ahead, and the other client's tab is in none.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w3")), sent)
        theRemotePublishes(conn, showing("w3"))
        assertEquals(w3, current)
        assertEquals(listOf(w2, w1) to none, around())
    }

    @Test fun aTabTheSessionListsButDoesNotDrawIsSelectedAgainSoItsViewIsAskedFor() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w1, current)
        // The remote reconnected: its session lists the tabs, the second marked active, but the view has not arrived.
        val listed = UiState(status = "connected", server = "velo", session = "s",
            sessions = listOf(SessionInfo("s", tabs = listOf(TabInfo("w1"), TabInfo("w2", active = true)))))
        theRemotePublishes(conn, listed)
        assertNull(visits.shown)
        // Next place names that listed tab: it is selected all the same, which asks for its view.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w2")), sent)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(listOf(w1) to none, around())
    }

    @Test fun aSessionShownWithoutItsViewIsSelectedAgainSoTheViewIsAskedFor() {
        startApp("velo" to "https://velo.example.ts.net")
        val s = Place(key, "s")
        val t = Place(key, "t")
        // Two sessions without tabs; the first shown without its view after a reconnect: its tabs are not known and it draws nothing.
        fun showing(session: String) = UiState(status = "connected", server = "velo", session = session,
            sessions = listOf(SessionInfo("s", tabs = emptyList()), SessionInfo("t", tabs = emptyList())))
        val viewless = UiState(status = "connected", server = "velo", session = "s",
            sessions = listOf(SessionInfo("s", tabs = null), SessionInfo("t", tabs = emptyList())))
        theRemotePublishes(conn, showing("s"))
        showWorkspace()
        assertEquals(s, current)
        // The other session, picked in the sidebar.
        compose.runOnIdle { conn.selectSession("t") }
        theRemotePublishes(conn, showing("t"))
        assertEquals(t, current)
        assertEquals(listOf(s) to none, around())
        // The remote reconnects and shows the first session again, without its view: that merely appears.
        theRemotePublishes(conn, viewless)
        assertNull(visits.shown)
        assertEquals(t, current)
        // Previous place names the session that is shown already: it is selected all the same, which asks for the view.
        ShadowVeloCore.selected.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        assertEquals(listOf("s"), ShadowVeloCore.selected)
        theRemotePublishes(conn, showing("s"))
        assertEquals(s, current)
        // The view is lost again. Next place is the other session: selecting it asks for its view.
        theRemotePublishes(conn, viewless)
        assertNull(visits.shown)
        ShadowVeloCore.selected.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        assertEquals(listOf("t"), ShadowVeloCore.selected)
        theRemotePublishes(conn, showing("t"))
        assertEquals(t, current)
        assertEquals(listOf(s) to none, around())
    }

    @Test fun theChordsAreOfferedExactlyWhereThePaletteOffersItsCommandsAndThePaletteRunsThem() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        // One entry: neither is offered, as neither command is enabled.
        assertEquals(listOf(false, false), ways())
        visit("w2")
        assertEquals(listOf(true, false), ways())
        // A step on its way: neither, until it has landed.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1")), sent)
        assertEquals(listOf(false, false), ways())
        theRemotePublishes(conn, showing("w1"))
        assertEquals(listOf(false, true), ways())
        // The palette's own row runs the command, as the chord does.
        ShadowVeloCore.commands.clear()
        openPalette()
        compose.onNodeWithText("Next place").performClick()
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w2")), sent)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(listOf(true, false), ways())
    }

    @Test fun aNewTabIsAVisitByTheIdTheCoreAnswersNotByBeingTheNextNewTab() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("newWindow") }
        compose.waitForIdle()
        // The op carries a number of its own, which the core's answer names again.
        assertEquals(1, sent.size)
        assertTrue(sent.single().startsWith("""{"op":"newWindow","tag":"""))
        val tag = tagOf("newWindow")
        assertTrue(visits.waiting)
        // A tab another client makes now shows first: no visit of this phone's.
        theRemotePublishes(conn, showing("w4"))
        assertEquals(w1, current)
        // The core's answer names the tab it made for this phone, for the number the op was sent with. It is told before the tab shows.
        compose.runOnIdle { conn.onCreated("s", "w9", tag) }
        compose.waitForIdle()
        assertTrue(visits.waiting)
        assertEquals(w1, current)
        theRemotePublishes(conn, showing("w9"))
        val mine = Place(key, "s", "w9")
        assertEquals(mine, current)
        assertEquals(listOf(w1) to none, around())
        assertEquals(listOf(true, false), ways())
    }

    @Test fun selectingTheShownTabAgainCancelsAStepOnItsWayAndItsLateArrivalMovesNothing() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        assertEquals(listOf(w1) to none, around())
        // Previous place asks for the first tab; the remote is slow.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1")), sent)
        assertTrue(visits.waiting)
        // The person changes their mind and taps the tab that is shown again: nothing waits any more.
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1"), selectWindow("w2")), sent)
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        assertEquals(listOf(true, false), ways())
        // The first request takes effect late, then the second: the list stays on the second tab.
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w2, current)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(w2, shownPlace(app))
        assertEquals(listOf(w1) to none, around())
    }

    @Test fun theSessionItselfShownAgainWithATabButNoViewIsSelectedAgainSoTheViewIsAskedFor() {
        startApp("velo" to "https://velo.example.ts.net")
        val s = Place(key, "s")
        val t = Place(key, "t")
        val noneShown = listOf(SessionInfo("s", tabs = emptyList()), SessionInfo("t", tabs = emptyList()))
        // The first session has a tab now; `windows` names the tab it draws.
        val withTab = listOf(SessionInfo("s", tabs = listOf(TabInfo("w"))), SessionInfo("t", tabs = emptyList()))
        fun state(session: String, sessions: List<SessionInfo>, window: String?) = UiState(status = "connected", server = "velo", session = session, sessions = sessions,
            windows = window?.let { listOf(WindowInfo(it, layout = LayoutNode(block = "block-$it"))) }.orEmpty(), window = window)
        theRemotePublishes(conn, state("s", noneShown, null))
        showWorkspace()
        assertEquals(s, current)
        // The other session, picked in the sidebar.
        compose.runOnIdle { conn.selectSession("t") }
        theRemotePublishes(conn, state("t", noneShown, null))
        assertEquals(t, current)
        assertEquals(listOf(s) to none, around())
        // The remote reconnects: it shows the first session again and lists its tab, but the view has not arrived.
        theRemotePublishes(conn, state("s", withTab, null))
        assertNull(visits.shown)
        assertEquals(t, current)
        // Previous place is that session, the one shown: it is selected all the same, which asks for the view.
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        assertEquals(listOf("s"), ShadowVeloCore.selected)
        assertEquals(emptyList<String>(), sent)
        // The view comes: the step lands.
        theRemotePublishes(conn, state("s", withTab, "w"))
        assertEquals(s, current)
        assertEquals(none to listOf(t), around())
    }

    @Test fun aStepWhoseResultComesLongAfterTheWaitStillPutsTheCursorWhereTheScreenIsAndKeepsTheWayForward() {
        startApp("one" to oneUrl, "two" to twoUrl)
        val (c1, c2) = visitedAcrossTwoRemotes()
        // The second remote lists B, but shows no session yet, as right after a reconnect.
        theRemotePublishes(c2, secondRemote(window = null))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s2", "b")), sent)
        assertSame(c2, app.active)
        assertTrue(visits.waiting)
        // More than a minute passes with nothing arriving: the step is given up, and kept, as it asked the remote
        // for its place. The list is as it was.
        compose.mainClock.advanceTimeBy(PlaceWaitMillis + PlaceOwedMillis + 60_000)
        compose.waitForIdle()
        assertFalse(visits.waiting)
        assertTrue(visits.owed)
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
        // The remote shows a tab of its own on the way, then the place that was asked for: the list is where the screen is, and C is still ahead.
        theRemotePublishes(c2, secondRemote("x"))
        assertEquals(tabC, current)
        theRemotePublishes(c2, secondRemote("b"))
        assertEquals(tabB, current)
        assertEquals(tabB, shownPlace(app))
        assertEquals(listOf(tabA) to listOf(tabC), around())
        // In the middle of the list, both ways are open.
        assertEquals(listOf(true, true), ways())
        // Next place is C, as it was before the slow step.
        theRemotePublishes(c1, firstRemote("a"))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onNextPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s1", "c")), sent)
        assertSame(c1, app.active)
        theRemotePublishes(c1, firstRemote("c"))
        assertEquals(tabC, current)
        assertEquals(listOf(tabB, tabA) to none, around())
    }

    @Test fun aTabAnotherClientSelectsThatThePersonVisitedPutsTheCursorThereAndWritesNothing() {
        startApp("velo" to "https://velo.example.ts.net")
        val w4 = Place(key, "s", "w4")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        visit("w3")
        assertEquals(listOf(w2, w1) to none, around())
        // Another client of the same user selects the first tab, then the second: the screen goes there and the list with it. Nothing is written.
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w1, current)
        assertEquals(none to listOf(w2, w3), around())
        assertEquals(listOf(false, true), ways())
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(listOf(w1) to listOf(w3), around())
        assertEquals(listOf(true, true), ways())
        // The person opens another tab from there: a visit, as ever, added at the end. Nothing ahead of the third tab is lost: they went back by no step of their own.
        visit("w4")
        assertEquals(w4, current)
        assertEquals(listOf(w3, w2, w1) to none, around())
        // A step back of their own, then a visit: the way forward is dropped, as after going back.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        theRemotePublishes(conn, showing("w3"))
        assertEquals(listOf(selectWindow("w3")), sent)
        assertEquals(w3, current)
        assertEquals(listOf(w2, w1) to listOf(w4), around())
        visit("w5")
        assertEquals(Place(key, "s", "w5"), current)
        assertEquals(listOf(w3, w2, w1) to none, around())
    }

    @Test fun theAnswerToANewTabThePersonWentAwayFromIsNoVisit() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("newWindow") }
        compose.waitForIdle()
        val tag = tagOf("newWindow")
        assertTrue(visits.waiting)
        // On the way the person picks the second tab, which shows.
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(listOf(w1) to none, around())
        // The answer to New Tab comes now, and the tab that was made shows: no visit.
        compose.runOnIdle { conn.onCreated("s", "x", tag) }
        compose.waitForIdle()
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        theRemotePublishes(conn, showing("x"))
        assertEquals(w2, current)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(listOf(w1) to none, around())
    }

    @Test fun aLateAnswerBelongsToTheNewTabThatAskedForItAndToNoLaterOne() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("newWindow") }
        compose.waitForIdle()
        val first = tagOf("newWindow")
        // The person goes to the second tab, then asks for a new tab again: a press of its own.
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        theRemotePublishes(conn, showing("w2"))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("newWindow") }
        compose.waitForIdle()
        val second = tagOf("newWindow")
        assertTrue(second != first)
        assertTrue(visits.waiting)
        // The first answer comes: it is the first press's, whose tab the person went away from. It names nothing.
        compose.runOnIdle { conn.onCreated("s", "x", first) }
        compose.waitForIdle()
        assertTrue(visits.waiting)
        theRemotePublishes(conn, showing("x"))
        assertEquals(w2, current)
        // The second answer names its own tab: that is the visit.
        compose.runOnIdle { conn.onCreated("s", "y", second) }
        compose.waitForIdle()
        theRemotePublishes(conn, showing("y"))
        assertEquals(Place(key, "s", "y"), current)
        assertEquals(listOf(w2, w1) to none, around())
    }

    @Test fun selectingTheShownTabAgainHoldsThroughALoadingStateBeforeTheLateArrival() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1")), sent)
        // The person taps the shown tab again.
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        compose.waitForIdle()
        assertFalse(visits.waiting)
        // The remote reads its view again, so nothing is drawn for a moment.
        theRemotePublishes(conn, showing("w2").copy(windows = emptyList(), window = null))
        assertEquals(w2, current)
        // Then the first request takes effect late, and the second: the list stays on the second tab.
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w2, current)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(listOf(w1) to none, around())
    }

    @Test fun theEchoOfACancelledRequestIsExpectedForAWhileOnly() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1")), sent)
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        compose.waitForIdle()
        // The remote shows the first tab a moment later, the echo of the request that was cancelled: it moves nothing.
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w2, current)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        // Once more, and this time no echo comes. A while later another client of the same user selects the first
        // tab: the screen goes there, and the list with it.
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        compose.waitForIdle()
        // The app's own clock, not the screen's, times an echo: a while passes on it.
        ShadowSystemClock.advanceBy(Duration.ofMillis(PlaceEchoMillis + 1_000))
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w1, current)
        assertEquals(none to listOf(w2), around())
        assertEquals(listOf(false, true), ways())
    }

    @Test fun aStepThatLandsAfterTheLastWaitMakesTheNextVisitDropTheWayForward() {
        startApp("one" to oneUrl, "two" to twoUrl)
        val (_, c2) = visitedAcrossTwoRemotes()
        // The second remote lists B, but shows no session yet, as right after a reconnect.
        theRemotePublishes(c2, secondRemote(window = null))
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s2", "b")), sent)
        // Past both waits with nothing arriving; then the place asked for.
        compose.mainClock.advanceTimeBy(PlaceWaitMillis + PlaceOwedMillis + 60_000)
        compose.waitForIdle()
        theRemotePublishes(c2, secondRemote("b"))
        assertEquals(tabB, current)
        assertEquals(tabB, shownPlace(app))
        // The person opens the remote's other tab from there: a visit. The way forward (C) is dropped, as after going back by a step.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { c2.op("selectWindow", "session" to "s2", "window" to "x") }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s2", "x")), sent)
        theRemotePublishes(c2, secondRemote("x"))
        assertEquals(tabX, current)
        assertEquals(listOf(tabB, tabA) to none, around())
        // So Previous place is B.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("s2", "b")), sent)
        assertSame(c2, app.active)
        theRemotePublishes(c2, secondRemote("b"))
        assertEquals(tabB, current)
    }

    @Test fun aTabAnsweredBeforeAnotherNewTabPressIsAVisitWhenItShows() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("newWindow") }
        compose.waitForIdle()
        val first = tagOf("newWindow")
        // The answer names the first tab, and the person presses New Tab again before it shows.
        compose.runOnIdle { conn.onCreated("s", "x", first) }
        compose.waitForIdle()
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("newWindow") }
        compose.waitForIdle()
        val second = tagOf("newWindow")
        val x = Place(key, "s", "x")
        val y = Place(key, "s", "y")
        theRemotePublishes(conn, showing("x"))
        assertEquals(x, current)
        compose.runOnIdle { conn.onCreated("s", "y", second) }
        compose.waitForIdle()
        theRemotePublishes(conn, showing("y"))
        assertEquals(y, current)
        assertEquals(listOf(x, w1) to none, around())
    }

    @Test fun aStepToAPlaceShownByTheEchoOfAnEarlierRequestIsAskedForAgainAndIsTheLastRequest() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        visit("w3")
        // Previous place asks for the second tab; the remote is slow.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w2")), sent)
        // The person changes their mind and taps the third tab, the one shown: that request goes after the first.
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w3") }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w2"), selectWindow("w3")), sent)
        // The first request takes effect late: the screen shows the second tab, an echo that moves nothing.
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w3, current)
        assertEquals(listOf(w2, w1) to none, around())
        // Previous place names the tab that looks shown. It is asked for again: the earlier requests may still move
        // the screen, and this one is to be the last.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w2")), sent)
        // The second request takes effect late too, an echo now that a later one went: it moves nothing.
        theRemotePublishes(conn, showing("w3"))
        assertEquals(w2, current)
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w2, current)
        assertEquals(w2, shownPlace(app))
        assertEquals(listOf(w1) to listOf(w3), around())
    }

    @Test fun aStepAgainToACancelledRequestsPlaceLandsWhenThatPlaceShows() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        // Previous place asks for the first tab; the person changes their mind and taps the second, shown still.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1"), selectWindow("w2")), sent)
        // Within the echo's while, Previous place again: the first tab is asked for once more.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1")), sent)
        assertEquals(listOf(false, false), ways())
        // The remote shows it: the step lands, and the screen and the list are the same place.
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w1, current)
        assertEquals(w1, shownPlace(app))
        assertEquals(none to listOf(w2), around())
        assertEquals(listOf(false, true), ways())
        // The second request's effect shows next, then the last one's: the list stays on the first tab, where the
        // screen ends.
        theRemotePublishes(conn, showing("w2"))
        assertEquals(w1, current)
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w1, current)
        assertEquals(none to listOf(w2), around())
    }

    @Test fun aTabPickedAgainThatACancelledRequestAskedForIsAVisitWhenItShows() {
        startApp("velo" to "https://velo.example.ts.net")
        theRemotePublishes(conn, showing("w1"))
        showWorkspace()
        visit("w2")
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { input.onPreviousPlaceShortcut!!.invoke() }
        compose.waitForIdle()
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w2") }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1"), selectWindow("w2")), sent)
        // Within the echo's while, the person picks the first tab in the sidebar.
        ShadowVeloCore.commands.clear()
        compose.runOnIdle { conn.op("selectWindow", "session" to "s", "window" to "w1") }
        compose.waitForIdle()
        assertEquals(listOf(selectWindow("w1")), sent)
        assertTrue(visits.waiting)
        theRemotePublishes(conn, showing("w1"))
        assertEquals(w1, current)
        assertEquals(w1, shownPlace(app))
        // A visit, as ever: added at the end, so the second tab is the way back.
        assertEquals(listOf(w2, w1) to none, around())
        assertEquals(listOf(true, false), ways())
    }
}
