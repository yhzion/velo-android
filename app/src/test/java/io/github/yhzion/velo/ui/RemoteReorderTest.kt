package io.github.yhzion.velo.ui

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The saved remotes move (#317): Move Up and Move Down in a remote row's `…` menu, in Settings › Remotes and as the
 * row's screen reader actions, and a long press that lifts the row and drops it in a slot. The places come from the
 * rules ([FakeReorderRules] gives the answers the test chose); these check what the sidebar does with them: one move
 * of the phone's list, or none.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RemoteReorderTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun tab(id: String) = TabInfo(id, label = id, program = "zsh", cwd = "~/src")
    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private val build = Remote("remote:build", "build-server", "https://build-server.example.ts.net")
    private val nas = Remote("remote:nas", "home-nas", "https://home-nas.example.ts.net")
    private val states = mapOf(
        "remote:pc" to UiState(status = "disconnected", server = "pc"),
        studio.id to UiState(status = "connected", server = "studio-mac",
            sessions = listOf(SessionInfo("session:agents", "agents", listOf(tab("a1"), tab("a2")))), session = "session:agents", window = "a1"),
        build.id to UiState(status = "connected", server = "build-server",
            sessions = listOf(SessionInfo("session:ci", "ci", listOf(tab("c1"))))),
        nas.id to UiState(status = "disconnected", server = "home-nas"),
    )

    /** The phone's saved list as the sidebar shows it: [moves] rewrites it, as the app's store does. */
    private var saved by mutableStateOf(listOf(studio, build, nas))
    private var removed by mutableStateOf<Remote?>(null)
    private val moves = mutableListOf<Pair<Remote, RemoteMove>>()
    private val selected = mutableListOf<Remote>()
    private var back: OnBackPressedDispatcher? = null

    private fun move(order: List<Remote>, move: RemoteMove): List<Remote> {
        val moving = order.first { it.id == move.remote }
        val rest = order - moving
        val at = move.before?.let { b -> rest.indexOfFirst { it.id == b } } ?: rest.size
        return rest.take(at) + moving + rest.drop(at)
    }

    /**
     * A remote row's tap as the core answers here (#314): a connected remote with sessions folds; home-nas, offline with
     * nothing listed, is selected.
     */
    private val taps = FakeRemoteTapRules(tap = RemoteTap.Collapse, taps = mapOf(RemoteRowFacts(false, 0, false, false) to RemoteTap.Select))

    private fun show(rules: FakeReorderRules, state: SidebarState = SidebarState()) {
        compose.setContent {
            CompositionLocalProvider(LocalReorderRules provides rules, LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                val hosts = (saved + listOfNotNull(removed)).map { r ->
                    SidebarHost(r, states.getValue(r.id), ActivityReadState(), active = r == studio, removed = r == removed)
                }
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), hosts,
                            Modifier.fillMaxSize(), actions(), state = remember { state })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun top(name: String) = compose.onNodeWithTag("remote-row-$name").getBoundsInRoot().top

    /** The remote rows' names from the top down. */
    private fun rowOrder(names: List<String> = listOf("studio-mac", "build-server", "home-nas")) = names.sortedBy { top(it).value }

    private fun note(): String? = compose.onNodeWithTag("sidebar-moved-note").fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()

    private fun customActions(name: String) = compose.onNodeWithTag("remote-row-$name").fetchSemanticsNode()
        .config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    /** Lifts build-server with rules that would drop it before studio-mac, and has it cross up one slot. */
    private fun liftBuild(): FakeReorderRules {
        val rules = FakeReorderRules(lifts = true, slotAt = 0, drop = RowPlace(0), order = listOf(1, 0, 2))
        show(rules)
        compose.onNodeWithTag("remote-row-build-server").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("drop-slot").performTouchInput { moveBy(Offset(0f, -60f)) }
        compose.onNodeWithTag("drop-slot").assertExists()
        return rules
    }

    /** The drag went with nothing sent: the slot is gone, the remotes unfolded, the saved order shows. */
    private fun assertNothingSent() {
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-a1").assertExists()
        assertEquals(listOf("studio-mac", "build-server", "home-nas"), rowOrder())
    }

    @Test fun theMenuMovesARemoteOnePlaceUp() {
        show(FakeReorderRules(steps = mapOf((1 to true) to RowPlace(0)), order = listOf(1, 0, 2)))
        compose.onNodeWithTag("remote-menu-build-server").performClick()
        compose.onNodeWithText(MoveUpCommand).assertIsEnabled()
        // No place down by the rules: greyed out, still listed.
        compose.onNodeWithText(MoveDownCommand).assertIsNotEnabled()
        compose.onNodeWithText(MoveUpCommand).performClick()
        compose.waitForIdle()
        assertEquals(listOf(build to RemoteMove(build.id, studio.id)), moves)
        assertEquals(listOf("build-server", "studio-mac", "home-nas"), rowOrder())
        // A screen reader hears the new place.
        assertEquals("build-server, 1 of 3", note())
    }

    @Test fun anOfflineRemoteMovesAsWell() {
        show(FakeReorderRules(steps = mapOf((2 to true) to RowPlace(1)), order = listOf(0, 2, 1)))
        compose.onNodeWithTag("remote-menu-home-nas").performClick()
        compose.onNodeWithText(MoveUpCommand).performClick()
        compose.waitForIdle()
        assertEquals(listOf(nas to RemoteMove(nas.id, build.id)), moves)
        assertEquals(listOf("studio-mac", "home-nas", "build-server"), rowOrder())
    }

    @Test fun aScreenReaderMovesARemoteByItsRowsActionsWithNoneAtAnEnd() {
        show(FakeReorderRules(steps = mapOf((0 to false) to RowPlace(2)), order = listOf(1, 0, 2)))
        assertEquals(listOf(MoveDownCommand), customActions("studio-mac").map { it.label })
        // A row with no place on either side by the rules has no move.
        assertTrue(customActions("home-nas").isEmpty())
        compose.runOnIdle { customActions("studio-mac").single().action() }
        compose.waitForIdle()
        assertEquals(listOf(studio to RemoteMove(studio.id, nas.id)), moves)
        assertEquals(listOf("build-server", "studio-mac", "home-nas"), rowOrder())
        assertEquals("studio-mac, 2 of 3", note())
    }

    @Test fun theRemovedRowHasNoMoveAndIsNotLifted() {
        removed = nas
        saved = listOf(studio, build)
        val rules = FakeReorderRules(steps = mapOf((2 to true) to RowPlace(1), (1 to false) to RowPlace(null)), lifts = true)
        show(rules)
        compose.onNodeWithTag("remote-menu-home-nas").assertDoesNotExist()
        assertTrue(customActions("home-nas").isEmpty())
        // The rules hear the saved remotes only.
        assertTrue(rules.liftAsked.contains(listOf(false, false, true, 2)))
        compose.onNodeWithTag("remote-row-home-nas").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onRoot().performTouchInput { up() }
        // Move Up and Move Down go among the saved remotes: build-server is the last of two, past the removed row.
        compose.runOnIdle { customActions("build-server").single().action() }
        compose.waitForIdle()
        assertEquals(listOf(build to RemoteMove(build.id, null)), moves)
        assertEquals("build-server, 2 of 2", note())
    }

    @Test fun aLongPressLiftsARemoteFoldsEveryRemoteAndADropMovesItOnce() {
        val state = SidebarState().apply { collapsed = setOf(build.id) }
        val rules = FakeReorderRules(lifts = true, slotAt = 0, drop = RowPlace(0), order = listOf(1, 0, 2))
        show(rules, state)
        compose.onNodeWithTag("tab-row-a1").assertExists()
        compose.onNodeWithTag("remote-row-build-server").performTouchInput { down(center) }
        // Past the long-press timeout, and the frames the fold takes.
        compose.mainClock.advanceTimeBy(1_000)
        // Lifted: a slot of a remote row's height and the lifted row show, and every remote shows its row only.
        // The slot is 56 tall, 4 from the rows around it.
        compose.onNodeWithTag("drop-slot").assertExists().assertHeightIsEqualTo(64.dp)
        compose.onNodeWithTag("lifted-build-server").assertExists()
        compose.onNodeWithTag("tab-row-a1").assertDoesNotExist()
        compose.onNodeWithTag("session-header-agents").assertDoesNotExist()
        compose.onNodeWithTag("remote-row-build-server").assertDoesNotExist()
        compose.onNodeWithTag("drop-slot").performTouchInput {
            moveBy(Offset(0f, -60f))
            moveBy(Offset(0f, -30f))
            up()
        }
        compose.waitForIdle()
        // One move of the saved list, by the rules' place: before studio-mac.
        assertEquals(listOf(build to RemoteMove(build.id, studio.id)), moves)
        assertEquals(1 to 0, rules.drops.last())
        assertEquals(listOf("build-server", "studio-mac", "home-nas"), rowOrder())
        // The fold states come back: studio-mac's tabs show again, build-server stays folded.
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-a1").assertExists()
        compose.onNodeWithTag("session-header-ci").assertDoesNotExist()
        // A drag says nothing, and a long press is no tap.
        assertNull(runCatching { note() }.getOrNull())
        assertTrue(selected.isEmpty())
    }

    @Test fun aTapOnARemoteRowIsStillATap() {
        show(FakeReorderRules(lifts = true))
        // Since #314 a tap on a row with sessions under it folds them; it lifts nothing.
        compose.onNodeWithTag("session-header-ci").assertExists()
        compose.onNodeWithTag("remote-row-build-server").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("session-header-ci").assertDoesNotExist()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        // With nothing to fold the tap selects, as before.
        compose.onNodeWithTag("remote-row-home-nas").performClick()
        compose.waitForIdle()
        assertEquals(listOf(nas), selected)
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
    }

    @Test fun aLongPressLiftsNoRemoteWhereTheRulesSayNo() {
        val rules = FakeReorderRules(lifts = false, drop = RowPlace(0))
        show(rules)
        // Activity off, no filter, three saved remotes: what the rules were asked for the remotes.
        assertTrue(rules.liftAsked.contains(listOf(false, false, true, 3)))
        compose.onNodeWithTag("remote-row-build-server").performTouchInput {
            down(center)
            advanceEventTime(1_000)
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        assertTrue(moves.isEmpty())
    }

    @Test fun aTouchTheWindowLosesSendsNothing() {
        liftBuild()
        compose.onNodeWithTag("drop-slot").performTouchInput { cancel() }
        assertNothingSent()
    }

    @Test fun backPutsTheLiftedRowBackAndSendsNothing() {
        liftBuild()
        compose.runOnIdle { back!!.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onRoot().performTouchInput { up() }
        assertNothingSent()
    }

    @Test fun aRemoteRemovedMeanwhilePutsTheLiftedRowBack() {
        liftBuild()
        saved = listOf(studio, build)
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
    }

    /**
     * The lifted row lies where the board draws it, as a lifted session header does (#316): as wide as the slot's dashed
     * edge, 8 above it, a remote row's 56 tall.
     */
    @Test fun theLiftedRowIsAsWideAsTheSlotsEdgeAndRaised8AboveIt() {
        show(FakeReorderRules(lifts = true))
        compose.onNodeWithTag("remote-row-build-server").performTouchInput { down(center) }
        // Past the long-press timeout, the fold's frames and the glide to the slot.
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        // The slot's box holds its margins: 8 in from the sides, 4 from the rows around it, then the dashed edge.
        val slot = compose.onNodeWithTag("drop-slot").getBoundsInRoot()
        val lifted = compose.onNodeWithTag("lifted-build-server").getBoundsInRoot()
        // One px of rounding at 420 dpi is 0.38 dp; the offset rounds to a px.
        val px = 0.2f
        assertEquals((slot.left + 8.dp).value, lifted.left.value, px)
        assertEquals((slot.right - 8.dp).value, lifted.right.value, px)
        assertEquals((slot.top + 4.dp - 8.dp).value, lifted.top.value, px)
        assertEquals(56f, (lifted.bottom - lifted.top).value, px)
        compose.onNodeWithTag("drop-slot").performTouchInput { up() }
    }

    @Test fun aRemoteAddedMeanwhilePutsTheLiftedRowBack() {
        liftBuild()
        saved = saved + Remote("remote:pc", "pc", "https://pc.example.ts.net")
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
    }

    @Test fun settingsShowsTheSidebarsOrderAndMovesARemote() {
        val asked = mutableListOf<Pair<String, String?>>()
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                val fake = FakeSettingsHost(context)
                object : SettingsHost by fake {
                    override var saved by mutableStateOf(listOf(build, studio, nas))
                    override val reorderRules = FakeReorderRules(steps = mapOf((2 to true) to RowPlace(1)))
                    override fun moveRemote(id: String, before: String?) {
                        asked += id to before
                        saved = move(saved, RemoteMove(id, before))
                    }
                }
            }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes))
                    }
                }
            }
        }
        compose.waitForIdle()
        fun order() = listOf("studio-mac", "build-server", "home-nas")
            .sortedBy { compose.onNodeWithTag("saved-remote-row-$it").getBoundsInRoot().top.value }
        assertEquals(listOf("build-server", "studio-mac", "home-nas"), order())
        compose.onNodeWithTag("saved-remote-menu-home-nas").performClick()
        compose.onNodeWithTag("remote-menu-move-down").assertIsNotEnabled()
        compose.onNodeWithTag("remote-menu-move-up").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf(nas.id to studio.id), asked)
        assertEquals(listOf("build-server", "home-nas", "studio-mac"), order())
        assertTrue(compose.onAllNodesWithText(MoveUpCommand).fetchSemanticsNodes().isEmpty())
    }

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = { selected += it }, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        moveRemote = { r, m ->
            moves += r to m
            saved = move(saved, m)
        },
    )
}
