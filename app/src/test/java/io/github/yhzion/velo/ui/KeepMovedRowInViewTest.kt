package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A row moved by Move Up or Move Down, from its menu or a screen reader's action, stays in view (#334): on a folded
 * Fold (475×751) the list scrolls to show it once the order has changed, as the rules ([FakeReorderRules.keep]) say,
 * and a screen reader's focus stays on it. A long-press drag keeps its row under the finger and never asks.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w475dp-h751dp-420dpi")
class KeepMovedRowInViewTest {
    private val compose = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private lateinit var list: LazyListState

    private fun tab(id: String) = TabInfo(id, label = id, program = "zsh", cwd = "~/src")
    private fun sessions(prefix: String, count: Int) =
        List(count) { i -> SessionInfo("session:$prefix$i", "$prefix$i", listOf(tab("$prefix$i-a"), tab("$prefix$i-b"))) }

    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private val build = Remote("remote:build", "build-server", "https://build-server.example.ts.net")
    private val fold8 = Remote("remote:fold8", "fold8-rex", "https://fold8-rex.example.ts.net")
    private val nas = Remote("remote:nas", "home-nas", "https://home-nas.example.ts.net")

    /** studio-mac's sessions as the server lists them: a session move lists them again. */
    private var listed by mutableStateOf(sessions("s", 6))
    /** build-server's sessions. */
    private var buildListed by mutableStateOf(listOf(SessionInfo("session:ci", "ci", listOf(tab("c1")))))
    private fun states() = mapOf(
        studio.id to UiState(status = "connected", server = "studio-mac", sessions = listed, session = "session:s0", window = "s0-a"),
        build.id to UiState(status = "connected", server = "build-server", sessions = buildListed),
        fold8.id to UiState(status = "connected", server = "fold8-rex"),
        nas.id to UiState(status = "error", server = "home-nas"),
    )

    /** The phone's saved list: a remote move rewrites it at once, as HostStore.moveRemote does. */
    private var saved by mutableStateOf(listOf(studio, build, fold8, nas))
    private val remoteMoves = mutableListOf<RemoteMove>()
    private val sessionMoves = mutableListOf<SessionMove>()

    private fun moveRemote(move: RemoteMove) {
        remoteMoves += move
        val moving = saved.first { it.id == move.remote }
        val rest = saved - moving
        val at = move.before?.let { b -> rest.indexOfFirst { it.id == b } } ?: rest.size
        saved = rest.take(at) + moving + rest.drop(at)
    }

    private fun show(rules: FakeReorderRules) {
        compose.setContent {
            CompositionLocalProvider(LocalReorderRules provides rules, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                view = LocalView.current
                list = rememberLazyListState()
                val states = states()
                val hosts = saved.map { r -> SidebarHost(r, states.getValue(r.id), ActivityReadState(), active = r == studio, removed = false) }
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.fillMaxSize()) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), hosts,
                            Modifier.fillMaxSize(), actions(), state = remember { SidebarState() }, list = list)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        moveSession = { _, m -> sessionMoves += m }, moveRemote = { _, m -> moveRemote(m) },
    )

    private fun scrollTo(key: String) {
        compose.onNode(hasScrollToKeyAction()).performScrollToKey(key)
        compose.waitForIdle()
    }

    private fun visible(): List<Any> = compose.runOnIdle { list.layoutInfo.visibleItemsInfo.map { it.key } }
    private fun position() = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }

    private fun act(tag: String, label: String) {
        val action = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
            .first { it.label == label }
        compose.runOnIdle { action.action() }
        compose.waitForIdle()
    }

    /** A screen reader as TalkBack is: on, exploring by touch, its focus on the node of [tag]. Gives that node's id. */
    private fun focusWithScreenReader(tag: String): Int {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).apply {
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

    /** The last remote, at the foot of the list, goes to the top: far above the rows the list shows. */
    private fun lastRemoteToTheTop() = FakeReorderRules(steps = mapOf((3 to true) to RowPlace(0)), keep = KeepInView.Top)

    @Test fun aScreenReaderMovesTheLastRemoteToTheTopAndTheListShowsIt() {
        val rules = lastRemoteToTheTop()
        show(rules)
        scrollTo("add")
        assertTrue("h:${nas.id}" in visible())
        act("remote-row-home-nas", MoveUpCommand)
        assertEquals(listOf(RemoteMove(nas.id, studio.id)), remoteMoves)
        assertTrue("home-nas is in view: ${visible()}", "h:${nas.id}" in visible())
        // The list did not lay it out after the move: it was above the view, by the height it had.
        val asked = rules.keepAsked.single()
        assertEquals(Float.NEGATIVE_INFINITY, asked[0])
        assertTrue(asked[1] > 0f && asked[2] == 0f && asked[3] > asked[1])
    }

    @Test fun theMenusMoveUpShowsTheMovedRemoteToo() {
        show(lastRemoteToTheTop())
        scrollTo("add")
        compose.onNodeWithTag("remote-menu-home-nas").performClick()
        compose.onNodeWithText(MoveUpCommand).performClick()
        compose.waitForIdle()
        assertEquals(listOf(RemoteMove(nas.id, studio.id)), remoteMoves)
        assertTrue("home-nas is in view: ${visible()}", "h:${nas.id}" in visible())
    }

    @Test fun aScreenReadersFocusStaysOnTheMovedRemote() {
        show(lastRemoteToTheTop())
        scrollTo("add")
        val id = focusWithScreenReader("remote-row-home-nas")
        act("remote-row-home-nas", MoveUpCommand)
        assertTrue("h:${nas.id}" in visible())
        // The same node, so that the next Move Up or Move Down follows from where the focus is.
        assertEquals(id, compose.onNodeWithTag("remote-row-home-nas").fetchSemanticsNode().id)
        assertTrue("the moved row keeps the screen reader's focus", focused(id))
    }

    @Test fun aSessionMovedToTheTopShowsAsItsNewOrderDoes() {
        // The order the move makes, as the core gives it: the sidebar holds it until the server lists it.
        val rules = FakeReorderRules(steps = mapOf((5 to true) to RowPlace(0)), order = listOf(5, 0, 1, 2, 3, 4), keep = KeepInView.Top)
        show(rules)
        val key = "s:${studio.id}session:s5"
        scrollTo("add")
        // s5 shows, but not first: the list keeps the row it shows first where it is.
        assertTrue(key in visible() && visible().first() != key)
        val id = focusWithScreenReader("session-header-s5")
        act("session-header-s5", MoveUpCommand)
        assertEquals(listOf(SessionMove("session:s5", "session:s0")), sessionMoves)
        assertTrue("s5 is in view: ${visible()}", key in visible())
        assertEquals(Float.NEGATIVE_INFINITY, rules.keepAsked.single()[0])
        assertEquals(id, compose.onNodeWithTag("session-header-s5").fetchSemanticsNode().id)
        assertTrue("the moved header keeps the screen reader's focus", focused(id))
        // The server lists s5 first: the list stays, and nothing is asked again.
        val shown = position()
        compose.runOnIdle { listed = listOf(listed[5]) + listed.take(5) }
        compose.waitForIdle()
        assertEquals(shown, position())
        assertEquals(1, rules.keepAsked.size)
    }

    @Test fun aSessionMovedFarDownShowsItsBottomAtTheFilterBand() {
        // build-server's first session goes to the end of its ten, far below the rows the list shows.
        listed = sessions("s", 1)
        buildListed = sessions("b", 10)
        val rules = FakeReorderRules(steps = mapOf((0 to false) to RowPlace(null)), order = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0),
            keep = KeepInView.Bottom)
        show(rules)
        val key = "s:${build.id}session:b0"
        // From the list's top, where b0 shows.
        assertTrue(key in visible())
        val id = focusWithScreenReader("session-header-b0")
        act("session-header-b0", MoveDownCommand)
        assertEquals(listOf(SessionMove("session:b0", null)), sessionMoves)
        // It was below the view after the move, with the height it had.
        val (top, height, _, viewBottom) = rules.keepAsked.single()
        assertEquals(Float.POSITIVE_INFINITY, top)
        assertTrue(height > 0f)
        val item = compose.runOnIdle { list.layoutInfo.visibleItemsInfo.first { it.key == key } }
        assertEquals(viewBottom, (item.offset + item.size).toFloat(), 1.5f)
        assertEquals(id, compose.onNodeWithTag("session-header-b0").fetchSemanticsNode().id)
        assertTrue("the moved header keeps the screen reader's focus", focused(id))
    }

    @Test fun aMoveThatStaysInViewDoesNotScroll() {
        // build-server down one place, before home-nas: it stays on the screen.
        val rules = FakeReorderRules(steps = mapOf((1 to false) to RowPlace(3)))
        show(rules)
        scrollTo("add")
        val before = position()
        act("remote-row-build-server", MoveDownCommand)
        assertEquals(listOf(RemoteMove(build.id, nas.id)), remoteMoves)
        assertEquals(before, position())
        // The rules were asked with where it lies, in view.
        val (top, height, viewTop, viewBottom) = rules.keepAsked.single()
        assertTrue("$top..${top + height} within $viewTop..$viewBottom", top >= viewTop && top + height <= viewBottom)
    }

    @Test fun aDragDoesNotAsk() {
        val rules = FakeReorderRules(lifts = true, slotAt = 0, drop = RowPlace(0), order = listOf(3, 0, 1, 2), keep = KeepInView.Top)
        show(rules)
        scrollTo("add")
        compose.onNodeWithTag("remote-row-home-nas").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("drop-slot").performTouchInput { moveBy(Offset(0f, -60f)) }
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(RemoteMove(nas.id, studio.id)), remoteMoves)
        assertTrue(rules.keepAsked.isEmpty())
    }
}
