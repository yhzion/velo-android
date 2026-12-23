package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.provider.Settings.Global
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.flow.filterNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The core's answers for a row that is above, in or below the view, which a JVM test cannot load; the rest are [fake]'s. */
internal class KeepInViewRules(private val fake: FakeReorderRules = FakeReorderRules()) : ReorderRules by fake {
    val asked get() = fake.keepAsked
    override fun keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float): KeepInView {
        fake.keepInView(top, height, viewTop, viewBottom)
        return if (top < viewTop) KeepInView.Top else if (top + height > viewBottom) KeepInView.Bottom else KeepInView.Stay
    }
}

/**
 * The header of a session made on this phone comes into view in the sidebar (#1332), above the Filter field and by the
 * smallest scroll, once, whichever comes first: the core's word that it was made here ([MadeSession]) or the state that
 * lists it. A session of another device moves nothing, and nothing moves under the person's hand or their screen reader.
 * The core's rule ([ReorderRules.keepInView], `Reorder.zig`) says which way the list scrolls; [KeepInViewRules] answers
 * as it does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w475dp-h751dp-420dpi")
class MadeSessionInViewTest {
    private val compose = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var list: LazyListState
    private lateinit var view: View

    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private val build = Remote("remote:build", "build-server", "https://build-server.example.ts.net")
    private fun session(id: String, vararg tabs: String = arrayOf("$id-a")) =
        SessionInfo("session:$id", id, tabs.map { TabInfo(it, label = it, program = "zsh", cwd = "~") })
    private val made = MadeSession()
    /** studio-mac's sessions, and build-server's under them. */
    private var listed by mutableStateOf(List(40) { session("s$it") })
    private var others by mutableStateOf(List(3) { session("b$it") })
    private var shown by mutableStateOf("session:s0")
    private var status by mutableStateOf("connected")
    private var open by mutableStateOf(true)
    private var kept = SidebarState()
    private var size = UiSize.Medium

    /** Each place the list was laid out at, by its first row: a list that glides passes many, one that jumps none. */
    private val places = mutableListOf<Pair<Int, Int>>()
    private fun LazyListState.place() = layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.index to it.offset }
    private val rules = KeepInViewRules()

    private fun show(rules: ReorderRules = this.rules) {
        compose.setContent {
            CompositionLocalProvider(LocalReorderRules provides rules, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                view = LocalView.current
                VeloTheme(size) {
                    Box(Modifier.fillMaxSize()) {
                        if (open) {
                            val state = rememberLazyListState().also { list = it }
                            LaunchedEffect(state) { snapshotFlow { state.place() }.filterNotNull().collect { places += it } }
                            Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), listOf(
                                SidebarHost(studio, UiState(status = status, server = "studio-mac", sessions = listed, session = shown,
                                    window = "${shown.removePrefix("session:")}-a"), ActivityReadState(), active = true, removed = false),
                                SidebarHost(build, UiState(status = "connected", server = "build-server", sessions = others),
                                    ActivityReadState(), active = false, removed = false),
                            ), Modifier.fillMaxSize(), actions(), state = kept, list = state, made = made)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        places.clear()
    }

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
    )

    /** The core's word that this phone made the session [id] on [remote]. */
    private fun answer(id: String, remote: Remote = studio) {
        compose.runOnIdle { made.last = MadeSession.Made(remote.url, "session:$id") }
        compose.waitForIdle()
    }

    /** A state of studio-mac with the sessions [now]. */
    private fun state(now: List<SessionInfo>) {
        compose.runOnIdle { listed = now }
        compose.waitForIdle()
    }

    private fun scrollTo(key: String) {
        compose.onNode(hasScrollToKeyAction()).performScrollToKey(key)
        compose.waitForIdle()
    }

    private fun key(id: String, remote: Remote = studio) = "s:${remote.id}session:$id"
    private fun position() = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
    private fun isListed(id: String) = compose.onAllNodes(hasTestTag("session-header-$id")).fetchSemanticsNodes().isNotEmpty()

    /** How far the foot of [id]'s header is above the Filter field's band, in px, as they are drawn: at whole pixels, so 1 or 2 may be rounded. */
    private fun room(id: String, remote: Remote = studio): Float {
        val filter = compose.onNodeWithTag("sidebar-filter").getUnclippedBoundsInRoot().top - 12.dp * (size.factor / UiSize.Medium.factor)
        val header = compose.onNodeWithTag("session-header-$id").getUnclippedBoundsInRoot()
        val row = compose.runOnIdle { list.layoutInfo.visibleItemsInfo.first { it.key == key(id, remote) } }
        assertTrue("$id is under the list's top: ${row.offset}", row.offset >= 0)
        return with(compose.density) { (filter - header.bottom).toPx() }
    }

    /** The header of [id] shows whole; at the foot of the view, where the list went no further than it had to. */
    private fun assertInView(id: String, remote: Remote = studio, atTheFoot: Boolean = false) {
        val room = room(id, remote)
        assertTrue("$id is above the Filter field's band by $room px", room > -1.5f)
        if (atTheFoot) assertTrue("and no further: $room px", room < 2.5f)
    }

    // Which comes first.

    @Test fun theListScrollsAsTheStateListsTheSessionTheCoreNamedBefore() {
        show()
        answer("new")
        assertEquals("nothing to show yet", emptyList<Any>(), places)
        state(listed + session("new") + List(8) { session("x$it") })
        assertInView("new", atTheFoot = true)
        assertNull("it is shown once", made.last)
    }

    @Test fun theListScrollsAsTheCoreNamesTheSessionTheStateListedBefore() {
        show()
        state(listed + session("new") + List(8) { session("x$it") })
        assertEquals("it may be another device's", emptyList<Any>(), places)
        answer("new")
        assertInView("new", atTheFoot = true)
        assertNull(made.last)
    }

    @Test fun theAnswerMayComeTwoMinutesLaterWithASessionOfAnotherDevice() {
        show()
        compose.mainClock.advanceTimeBy(119_000)
        answer("new")
        state(listed + session("new") + List(8) { session("x$it") } + session("theirs"))
        assertInView("new", atTheFoot = true)
    }

    // What is in view, and how far the list goes.

    /** The new session listed, its header's top [at] px down the list, and then named as made here. */
    private fun namedWhereItLies(at: (height: Int, viewEnd: Int) -> Int) {
        show()
        state(listed.take(20) + session("new") + List(20) { session("x$it") })
        scrollTo(key("new"))
        compose.runOnIdle {
            val row = list.layoutInfo.visibleItemsInfo.first { it.key == key("new") }
            list.requestScrollToItem(row.index, -at(row.size, list.layoutInfo.viewportEndOffset))
        }
        compose.waitForIdle()
        places.clear()
        answer("new")
    }

    @Test fun aRowUnderTheFilterFieldComesUpAboveIt() {
        namedWhereItLies { _, end -> end - with(compose.density) { 60.dp.roundToPx() } }
        assertInView("new", atTheFoot = true)
        assertTrue(places.isNotEmpty())
    }

    @Test fun aRowThatEndsWhereTheFilterFieldsBandBeginsStays() {
        namedWhereItLies { height, end -> end - with(compose.density) { 76.dp.roundToPx() } - height }
        assertInView("new", atTheFoot = true)
        assertEquals(emptyList<Any>(), places)
        // Asked with where the row lies: that is what the rule decides on.
        val (top, height, viewTop, viewBottom) = rules.asked.last()
        assertEquals(0f, viewTop)
        assertEquals(viewBottom, top + height, 1f)
    }

    @Test fun aSessionWhoseRowShowsMovesNothing() {
        listed = List(3) { session("s$it") }
        show()
        answer("new")
        state(listed + session("new"))
        assertInView("new")
        assertEquals(emptyList<Any>(), places)
        assertNull(made.last)
    }

    @Test fun aSessionAboveTheViewComesDownToTheListsTop() {
        others = List(30) { session("b$it") }
        show()
        scrollTo("add")
        answer("new")
        state(listed.take(20) + session("new") + listed.drop(20))
        assertEquals(0, compose.runOnIdle { list.layoutInfo.visibleItemsInfo.first { it.key == key("new") }.offset })
        assertInView("new")
    }

    /** The list keeps the row at its top where it is as rows come above it: the new one's place was that row's until then. */
    @Test fun aSessionListedJustAboveTheTopRowComesIntoView() {
        show()
        scrollTo(key("s20"))
        assertEquals("s20 is at the list's top", key("s20") to 0, compose.runOnIdle { list.layoutInfo.visibleItemsInfo.first().let { it.key to it.offset } })
        answer("new")
        state(listed.take(20) + session("new") + listed.drop(20))
        assertInView("new")
    }

    @Test fun theOtherRemotesSessionsAreFoundUnderThatRemote() {
        // The same id on both: a session is known by its remote too.
        show()
        state(listed + session("new"))
        answer("new", build)
        assertEquals("build-server does not list it yet", emptyList<Any>(), places)
        compose.runOnIdle { others = others + session("new") + List(9) { session("y$it") } }
        compose.waitForIdle()
        assertTrue(key("new", build) in compose.runOnIdle { list.layoutInfo.visibleItemsInfo.map { it.key } })
    }

    /** A header is taller at the app's Large size, and the Filter field with the system's largest text. */
    @Test fun atTheLargeSizeAndWithLargeTextItsWholeHeaderShowsToo() {
        RuntimeEnvironment.setFontScale(2f)
        size = UiSize.Large
        others = emptyList()
        listed = List(1) { session("s$it", *Array(40) { t -> "t$t" }) }
        show()
        answer("new")
        state(listed + session("new") + List(8) { session("x$it") })
        assertInView("new", atTheFoot = true)
    }

    // What is not this phone's.

    @Test fun aSessionOfAnotherDeviceDoesNotMoveTheList() {
        show()
        state(listed + session("theirs"))
        compose.runOnIdle { shown = "session:theirs" }
        compose.waitForIdle()
        assertEquals(emptyList<Any>(), places)
        assertTrue(rules.asked.isEmpty())
    }

    @Test fun aSessionOfAnotherDeviceThatComesWhileOursIsOnItsWayDoesNotEither() {
        show()
        state(listed + session("theirs"))
        assertEquals(emptyList<Any>(), places)
        answer("new")
        assertEquals(emptyList<Any>(), places)
        state(listed + List(8) { session("x$it") } + session("new"))
        assertInView("new", atTheFoot = true)
    }

    // More states while it scrolls.

    /** [change] while the test holds the clock: the app has it before the next frame. */
    private fun midway(change: () -> Unit) {
        compose.runOnUiThread(change)
        compose.waitForIdle()
    }

    private fun atRest() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test fun itStaysInViewWhileMoreStatesCome() {
        show()
        scrollTo(key("s30"))
        answer("new")
        compose.mainClock.autoAdvance = false
        midway { listed = listed + session("new", *emptyArray<String>()) + List(8) { session("x$it") } }
        for (change in listOf<() -> Unit>(
            { listed = listed.map { if (it.id == "session:new") session("new") else it } },
            { listed = listed.map { if (it.id == "session:s39") session("s39", "s39-a", "s39-b", "s39-c") else it } },
            { shown = "session:new" },
        )) {
            compose.mainClock.advanceTimeBy(100)
            assertTrue("it glides", list.isScrollInProgress)
            midway(change)
        }
        atRest()
        assertInView("new")
    }

    /** A glide goes to where the row was as it began: a row that comes above it meanwhile leaves the list one short, twice here. */
    @Test fun itIsInViewThoughARowComesAboveItDuringTwoGlides() {
        show()
        scrollTo(key("s30"))
        answer("new")
        compose.mainClock.autoAdvance = false
        midway { listed = listed + session("new") + List(8) { session("x$it") } }
        for ((looks, tabs) in listOf(arrayOf("s39-a", "s39-b"), arrayOf("s39-a", "s39-b", "s39-c")).withIndex()) {
            // The list looks where the row lies before each glide.
            compose.mainClock.advanceTimeUntil { rules.asked.size > looks }
            compose.mainClock.advanceTimeByFrame()
            assertTrue("it glides", list.isScrollInProgress)
            midway { listed = listed.map { if (it.id == "session:s39") session("s39", *tabs) else it } }
        }
        atRest()
        assertInView("new", atTheFoot = true)
    }

    /** A row that comes above the view moves no other, and is no scroll of the person's: the row stays in view after it too. */
    @Test fun itStaysInViewAsRowsComeAboveTheViewAndThenAboveIt() {
        show()
        scrollTo(key("s30"))
        answer("new")
        state(listed.take(32) + session("new") + listed.drop(32))
        assertInView("new")
        state(listed.map { if (it.id == "session:s0") session("s0", "s0-a", "s0-b") else it })
        state(listed.map { if (it.id == "session:s31") session("s31", *Array(20) { t -> "t$t" }) else it })
        assertInView("new", atTheFoot = true)
    }

    @Test fun afterAMomentRowsThatComeAboveItMoveNothing() {
        show()
        scrollTo(key("s30"))
        answer("new")
        state(listed.take(32) + session("new") + listed.drop(32))
        compose.mainClock.advanceTimeBy(MADE_SESSION_FOLLOW_MS)
        compose.waitForIdle()
        val before = position()
        state(listed.map { if (it.id == "session:s31") session("s31", *Array(20) { t -> "t$t" }) else it })
        assertEquals(before, position())
    }

    /** Scrolled to once, the list is the person's: [change]s of its rows that take the session away and bring it back move nothing. */
    @Test fun oneSessionScrollsTheListOnce() {
        show()
        answer("new")
        state(listed + session("new"))
        assertInView("new")
        scrollTo("h:${studio.id}")
        val before = position()
        fun unmoved(what: String, change: () -> Unit) {
            compose.runOnIdle(change)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            assertNotEquals("$what: the session's row", true, isListed("new"))
            assertEquals(what, before, position())
        }
        unmoved("folded") { kept.collapsed = setOf(studio.id) }
        unmoved("unfolded") { kept.collapsed = emptySet() }
        unmoved("filtered") { kept.query = "s1" }
        unmoved("no filter") { kept.query = "" }
        unmoved("the link is down") { status = "reconnecting" }
        unmoved("and its list is gone") { listed = listed.dropLast(1) }
        unmoved("the link is back") { status = "connected"; listed = listed + session("new") }
        unmoved("a tab above") { listed = listed.map { if (it.id == "session:s30") session("s30", "s30-a", "s30-b") else it } }
    }

    @Test fun ofTwoSessionsMadeQuicklyTheSecondShows() {
        show()
        answer("n1")
        state(listed + session("n1") + List(20) { session("x$it") })
        answer("n2")
        state(listed + session("n2") + List(8) { session("y$it") })
        assertInView("n2", atTheFoot = true)
    }

    @Test fun ofTwoSessionsNamedBeforeEitherIsListedTheSecondShows() {
        show()
        answer("n1")
        answer("n2")
        state(listed + session("n1") + List(20) { session("x$it") } + session("n2") + List(8) { session("y$it") })
        assertInView("n2", atTheFoot = true)
        assertNull(made.last)
    }

    // Rows that are not listed.

    /** The session is listed while [hide] keeps its row away; then another device makes one, and [bringBack] shows both rows. */
    private fun neverLater(hide: () -> Unit, bringBack: () -> Unit) {
        show()
        compose.runOnIdle(hide)
        answer("new")
        state(listed + session("new"))
        assertNull("its row is not listed", made.last)
        val saved = kept.folds.value
        val activity = kept.activityOnly
        val query = kept.query
        state(listed + session("theirs"))
        assertEquals("nothing is unfolded or cleared", Triple(saved, activity, query), Triple(kept.folds.value, kept.activityOnly, kept.query))
        compose.runOnIdle(bringBack)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(0 to 0, position())
        assertTrue(rules.asked.isEmpty())
    }

    @Test fun inAFoldedRemoteItDoesNotShowAndTheRemoteStaysFolded() =
        neverLater({ kept.collapsed = setOf(studio.id) }) { kept.collapsed = emptySet() }

    @Test fun underAFilterItDoesNotShowNorLater() = neverLater({ kept.query = "zzz" }) { kept.query = "" }

    @Test fun underAFilterThatListsItItComesIntoView() {
        show()
        compose.runOnIdle { kept.query = "s" }
        answer("s99")
        state(listed + session("s99"))
        assertInView("s99", atTheFoot = true)
    }

    @Test fun inActivityItDoesNotShowNorLater() = neverLater({ kept.activityOnly = true }) { kept.activityOnly = false }

    // The person's hand on the list.

    private fun lifting(rows: () -> Unit) {
        show(KeepInViewRules(FakeReorderRules(lifts = true)))
        rows()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("drop-slot").assertExists()
        places.clear()
    }

    private fun letGo() {
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test fun theListStaysUnderALiftedSessionOfTheOtherRemoteAndDoesNotJumpAfterwards() {
        lifting {
            scrollTo(key("b0", build))
            compose.onNodeWithTag("session-header-b0").performTouchInput { down(center) }
        }
        answer("new")
        state(listOf(session("new")) + listed)
        compose.onNodeWithTag("drop-slot").assertExists()
        val held = position()
        letGo()
        assertEquals(held, position())
        assertEquals(false, isListed("new"))
    }

    @Test fun theListStaysUnderALiftedRemote() {
        lifting { compose.onNodeWithTag("remote-row-studio-mac").performTouchInput { down(center) } }
        answer("new")
        state(listed + session("new"))
        compose.onNodeWithTag("drop-slot").assertExists()
        assertNull(made.last)
        letGo()
        assertEquals(0 to 0, position())
    }

    @Test fun aLiftThatTheNewSessionEndsStillKeepsTheListUnderTheFinger() {
        lifting { compose.onNodeWithTag("session-header-s1").performTouchInput { down(center) } }
        answer("new")
        state(listed + session("new"))
        // The lifted row went back, since its remote's sessions changed: the finger is still there.
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        assertNull(made.last)
        assertEquals(false, isListed("new"))
        letGo()
        assertEquals(false, isListed("new"))
    }

    @Test fun theListStaysUnderAFingerThatScrollsItAndDoesNotJumpAfterwards() {
        show()
        compose.onNodeWithTag("sidebar").performTouchInput {
            down(center)
            moveBy(Offset(0f, -200f))
        }
        val held = position()
        assertNotEquals("the finger scrolls", 0 to 0, held)
        answer("new")
        state(listed + session("new"))
        assertEquals(held, position())
        compose.onNodeWithTag("sidebar").performTouchInput {
            // At rest before it lets go, so that the list does not fling.
            repeat(5) { move(50) }
        }
        letGo()
        assertEquals(held, position())
    }

    /** The finger only rests there as the session comes, and leaves: the next state moves nothing either. The next session does. */
    @Test fun aFingerThatRestedOnTheListAsItCameHoldsItForThatSession() {
        show()
        answer("new")
        compose.onNodeWithTag("sidebar").performTouchInput { down(center) }
        state(listed + session("new"))
        compose.onNodeWithTag("sidebar").performTouchInput { cancel() }
        state(listed.dropLast(1) + session("new", "new-a", "new-b"))
        assertEquals(0 to 0, position())
        answer("next")
        state(listed + session("next"))
        assertInView("next", atTheFoot = true)
    }

    @Test fun theListGoesOnWithTheFlingOfAFinger() {
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("sidebar").performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f, durationMillis = 60) }
        compose.mainClock.advanceTimeBy(32)
        assertTrue("it flings", list.isScrollInProgress)
        midway {
            made.last = MadeSession.Made(studio.url, "session:new")
            listed = listed + List(60) { session("x$it") } + session("new")
        }
        assertTrue("it still does", list.isScrollInProgress)
        compose.mainClock.advanceTimeBy(5_000)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(false, isListed("new"))
    }

    @Test fun aFingerThatTakesTheListMeanwhileKeepsIt() {
        show()
        compose.mainClock.autoAdvance = false
        midway {
            made.last = MadeSession.Made(studio.url, "session:new")
            listed = listed + session("new")
        }
        for (frame in 1..60) if (places.size < 3) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        assertEquals("it glides", 3, places.size)
        compose.onNodeWithTag("sidebar").performTouchInput {
            down(center)
            moveBy(Offset(0f, 60f))
        }
        compose.mainClock.advanceTimeByFrame()
        val taken = position()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("the list stays under the finger", taken, position())
        compose.onNodeWithTag("sidebar").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("and it is not pulled away afterwards", false, isListed("new"))
    }

    // A screen reader.

    /** A screen reader as TalkBack is: on, exploring by touch, its focus on the node of [tag]. Gives that node's id. */
    private fun focusWithScreenReader(tag: String): Int {
        shadowOf(ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)).apply {
            setEnabled(true)
            setTouchExplorationEnabled(true)
            setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        }
        val id = compose.onNodeWithTag(tag).fetchSemanticsNode().id
        compose.runOnIdle { view.accessibilityNodeProvider.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        compose.waitForIdle()
        assertTrue("$tag has the screen reader's focus", focused(id))
        return id
    }

    private fun focused(id: Int) = compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(id)?.isAccessibilityFocused == true }

    @Test fun theRowAScreenReaderReadsIsNotScrolledAway() {
        show()
        val id = focusWithScreenReader("remote-menu-studio-mac")
        answer("new")
        state(listed + session("new"))
        assertEquals(0 to 0, position())
        assertTrue("the focus stays", focused(id))
        assertNull("and nothing scrolls later", made.last)
    }

    @Test fun norDownUnderTheFilterFieldForASessionAboveTheView() {
        others = List(30) { session("b$it") }
        show()
        scrollTo("add")
        val id = focusWithScreenReader("session-header-b29")
        val before = position()
        state(listed.take(20) + session("new") + listed.drop(20))
        val named = position()
        assertEquals("the rows stay as rows come above them", before.second, named.second)
        answer("new")
        assertEquals(named, position())
        assertTrue("the focus stays", focused(id))
    }

    @Test fun theListScrollsAsFarAsTheRowAScreenReaderReadsStays() {
        listed = List(5) { session("s$it") }
        others = List(20) { session("b$it") }
        show()
        // The new session's header lies under the Filter field, and what is read is in the middle of the view.
        val under = compose.runOnIdle {
            val end = list.layoutInfo.viewportEndOffset - with(compose.density) { 76.dp.toPx() }
            list.layoutInfo.visibleItemsInfo.first { (it.key as String).startsWith("s:") && it.offset + it.size > end }.key as String
        }
        val id = under.removePrefix("s:${build.id}session:")
        val read = focusWithScreenReader("session-header-s4")
        answer(id, build)
        assertInView(id, build, atTheFoot = true)
        assertTrue("the focus stays", focused(read))
    }

    @Test fun aScreenReaderOutsideTheListOrTurnedOffDoesNotHoldIt() {
        show()
        for ((name, focus) in listOf<Pair<String, () -> Unit>>(
            "above" to { focusWithScreenReader("sidebar-toggle") },
            // Rows pass under the field.
            "filter" to { focusWithScreenReader("sidebar-filter") },
            "off" to {
                focusWithScreenReader("session-header-s1")
                shadowOf(ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(false)
            },
        )) {
            scrollTo("h:${studio.id}")
            focus()
            answer(name)
            state(listed + session(name))
            assertInView(name, atTheFoot = true)
        }
    }

    /** The lower window of a split screen starts further down the screen, by which a screen reader's places are given. */
    @Test fun aScreenReaderOutsideTheListDoesNotHoldItInALowerWindowEither() {
        show()
        compose.runOnUiThread {
            val window = (compose as AndroidComposeTestRule<*, *>).activity.window
            window.attributes = window.attributes.apply { gravity = Gravity.TOP; y = 400 }
        }
        compose.waitForIdle()
        assertEquals(400, compose.runOnIdle { IntArray(2).also(view::getLocationOnScreen)[1] })
        focusWithScreenReader("sidebar-toggle")
        answer("new")
        state(listed + session("new"))
        assertInView("new", atTheFoot = true)
    }

    // Animations.

    @Test fun theListGlidesThereAndWithAnimationsOffItIsThereAtOnce() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        show()
        answer("new")
        state(listed + session("new") + List(8) { session("x$it") })
        assertTrue("it passes the rows between: $places", places.size > 3)
        assertInView("new", atTheFoot = true)

        try {
            // The person turns them off while the sidebar is open.
            Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 0f)
            resolver.notifyChange(Global.getUriFor(Global.ANIMATOR_DURATION_SCALE), null)
            scrollTo(key("s0"))
            places.clear()
            answer("other")
            compose.mainClock.autoAdvance = false
            midway { listed = listed + session("other") + List(8) { session("y$it") } }
            // In the frame that lists it.
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            assertEquals("one jump: $places", 1, places.size)
            assertInView("other", atTheFoot = true)
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals("and it is there for good: $places", 1, places.size)
        } finally {
            Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    // A sidebar that was closed as the session was made.

    private fun opening(now: Boolean) {
        compose.runOnIdle { open = now }
        compose.waitForIdle()
    }

    @Test fun theSidebarsNextOpeningOpensOnItAndTheOneAfterAtItsTop() {
        open = false
        show()
        answer("new")
        state(listed + session("new"))
        compose.runOnIdle { shown = "session:s1" }
        assertEquals("nobody has seen it yet", "session:new", made.last?.session)
        opening(true)
        assertInView("new", atTheFoot = true)
        // Nothing glides past a sidebar that only opens.
        assertTrue("$places", places.size <= 2)
        opening(false)
        opening(true)
        assertEquals(0 to 0, position())
    }

    @Test fun ofSessionsMadeOnTwoRemotesTheLastOneShows() {
        open = false
        show()
        answer("new")
        answer("b9", build)
        listed = listed + session("new")
        others = others + session("b9")
        opening(true)
        assertInView("b9", build)
        opening(false)
        opening(true)
        assertEquals("the one before it is not shown later", 0 to 0, position())
    }

    @Test fun oneOpeningIsAllItHasShownOrNot() {
        for (hidden in listOf<Pair<String, () -> Unit>>(
            "its remote is folded" to { kept.collapsed = setOf(studio.id) },
            "its remote is not connected yet" to { status = "connecting"; listed = emptyList() },
        )) {
            val before = listed
            if (!hidden.first.contains("folded")) opening(false) else { open = false; show() }
            compose.runOnIdle(hidden.second)
            answer("new")
            if (listed.isNotEmpty()) state(listed + session("new"))
            opening(true)
            opening(false)
            assertNull(hidden.first, made.last)
            compose.runOnIdle { kept.collapsed = emptySet(); status = "connected"; listed = before + session("new") }
            opening(true)
            assertEquals(hidden.first, 0 to 0, position())
            state(before)
        }
    }

    @Test fun aSessionNamedAsTheSidebarClosesIsShownByTheNextOne() {
        show()
        answer("new")
        opening(false)
        state(listed + session("new"))
        opening(true)
        assertInView("new", atTheFoot = true)
    }
}
