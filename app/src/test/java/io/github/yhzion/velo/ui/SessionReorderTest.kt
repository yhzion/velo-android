package io.github.yhzion.velo.ui

import androidx.compose.ui.platform.LocalViewConfiguration
import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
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
import io.github.yhzion.velo.fidelity.HostActivityRule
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
 * A remote's sessions move (#316): Move Up and Move Down in a header's `…` menu and as its screen reader actions, and a
 * long press that lifts the header and drops it in a slot. The places come from the rules ([FakeReorderRules] gives
 * the answers the test chose); these check what the sidebar does with them: one `session.move`, or none.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class SessionReorderTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View

    private val remote = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private fun tab(id: String) = TabInfo(id, label = id, program = "zsh", cwd = "~/src")

    /** Four sessions: agents with two tabs, review with none, dev with one, ops with none. */
    private val sessions = listOf(
        SessionInfo("session:agents", "agents", listOf(tab("a1"), tab("a2"))),
        SessionInfo("session:review", "review", emptyList()),
        SessionInfo("session:dev", "dev", listOf(tab("d1"))),
        SessionInfo("session:ops", "ops", emptyList()),
    )
    private val moves = mutableListOf<Pair<Remote, SessionMove>>()
    /** The sessions the server lists now: a test changes them while a header is lifted. */
    private var listed by mutableStateOf(sessions)
    private var back: OnBackPressedDispatcher? = null
    /** The platform's touch slop here, px. */
    private var slop = 0f

    private fun show(rules: FakeReorderRules, status: String = "connected") {
        compose.setContent {
            CompositionLocalProvider(
                LocalReorderRules provides rules,
                LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
            ) {
                view = LocalView.current
                slop = LocalViewConfiguration.current.touchSlop
                back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                val host = remember(listed) {
                    SidebarHost(remote, UiState(status = status, server = "studio-mac", sessions = listed, session = "session:agents", window = "a1"),
                        ActivityReadState(), active = true, removed = false)
                }
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), listOf(host),
                            Modifier.fillMaxSize(), actions(), state = remember { SidebarState() })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theListDoesNotScrollUnderALiftedHeaderBeforeTheRuleSaysTheFingerHasMoved() {
        val rules = FakeReorderRules(lifts = true)
        // The finger has not moved enough, however far it went.
        rules.arms = false
        show(rules)
        compose.onNodeWithTag("session-header-review").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        // Lifted and still: the list is asked for a lift that is not armed, and nothing asked whether it is.
        assertTrue(rules.scrollArmedAsked.isNotEmpty())
        assertTrue(rules.scrollArmedAsked.none { it })
        assertTrue(rules.armAsked.isEmpty())
        // The finger moves: the rule is given how far it is from where it lifted the row, and the touch slop.
        compose.onNodeWithTag("drop-slot").performTouchInput { moveBy(Offset(3f, 20f)) }
        compose.waitForIdle()
        assertEquals(listOf(false, 3f, 20f, slop), rules.armAsked.last())
        assertTrue(slop > 0f)
        assertTrue("the rule said the finger has not moved enough", rules.scrollArmedAsked.none { it })
        // The list is told how far down it the finger has just come, with the touch slop; and it is asked again once
        // the finger has rested, when it has come nowhere.
        assertTrue("asked with: ${rules.driftAsked}", rules.driftAsked.contains(20f to slop))
        assertEquals(0f to slop, rules.driftAsked.last())
        // It moves on and the rule says it has: the distance is still from the lift, and the list is asked for an armed one.
        rules.arms = true
        compose.onNodeWithTag("drop-slot").performTouchInput { moveBy(Offset(0f, 20f)) }
        compose.waitForIdle()
        assertEquals(listOf(false, 3f, 40f, slop), rules.armAsked.last())
        assertTrue(rules.scrollArmedAsked.last())
        // Armed, the lift is not weighed again.
        val asks = rules.armAsked.size
        compose.onNodeWithTag("drop-slot").performTouchInput { moveBy(Offset(0f, 5f)) }
        compose.waitForIdle()
        assertEquals(asks, rules.armAsked.size)
        compose.onNodeWithTag("drop-slot").performTouchInput { up() }
    }

    /** Lifts review with rules that would drop it before ops, and has it crossed down two slots. */
    private fun liftReview(): FakeReorderRules {
        val rules = FakeReorderRules(lifts = true, slotAt = 2, drop = RowPlace(3), order = listOf(0, 2, 1, 3))
        show(rules)
        compose.onNodeWithTag("session-header-review").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("drop-slot").performTouchInput { moveBy(Offset(0f, 60f)) }
        compose.onNodeWithTag("drop-slot").assertExists()
        return rules
    }

    /** The drag went with nothing sent: the slot is gone, the siblings unfolded, the server's order shows. */
    private fun assertNothingSent() {
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-a1").assertExists()
        assertEquals(listOf("agents", "review", "dev", "ops"), headerOrder())
    }

    private fun top(label: String) = compose.onNodeWithTag("session-header-$label").getBoundsInRoot().top

    /** The headers' labels from the top down. */
    private fun headerOrder() = listOf("agents", "review", "dev", "ops").sortedBy { top(it).value }

    private fun note(): String? = compose.onNodeWithTag("sidebar-moved-note").fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()

    private fun customActions(label: String) = compose.onNodeWithTag("session-header-$label").fetchSemanticsNode()
        .config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    @Test fun theMenuMovesASessionOnePlaceUpAndHoldsTheNewOrder() {
        show(FakeReorderRules(steps = mapOf((1 to true) to RowPlace(0)), order = listOf(1, 0, 2, 3)))
        compose.onNodeWithTag("session-menu-review").performClick()
        compose.onNodeWithText(MoveUpCommand).assertIsEnabled()
        // No place down by the rules: greyed out, still listed.
        compose.onNodeWithText(MoveDownCommand).assertIsNotEnabled()
        compose.onNodeWithText(MoveUpCommand).performClick()
        compose.waitForIdle()
        assertEquals(listOf(remote to SessionMove("session:review", "session:agents")), moves)
        // The order the move makes shows until the server lists it, and a screen reader hears the new place.
        assertEquals(listOf("review", "agents", "dev", "ops"), headerOrder())
        assertEquals("review, 1 of 4", note())
    }

    @Test fun aScreenReaderMovesASessionByItsHeadersActionsWithNoneAtAnEnd() {
        show(FakeReorderRules(steps = mapOf((1 to false) to RowPlace(3)), order = listOf(0, 2, 1, 3)))
        assertEquals(listOf(MoveDownCommand), customActions("review").map { it.label })
        // A header with no place on either side by the rules has no move.
        assertTrue(customActions("ops").isEmpty())
        compose.runOnIdle { customActions("review").single().action() }
        compose.waitForIdle()
        assertEquals(listOf(remote to SessionMove("session:review", "session:ops")), moves)
        assertEquals(listOf("agents", "dev", "review", "ops"), headerOrder())
        assertEquals("review, 3 of 4", note())
    }

    @Test fun anOfflineRemotesSessionsDoNotMove() {
        val rules = FakeReorderRules(steps = mapOf((1 to true) to RowPlace(0), (1 to false) to RowPlace(3)), lifts = true)
        show(rules, status = "disconnected")
        assertTrue(customActions("review").isEmpty())
        compose.onNodeWithTag("session-menu-review").performClick()
        compose.onNodeWithText(MoveUpCommand).assertIsNotEnabled()
        compose.onNodeWithText(MoveDownCommand).assertIsNotEnabled()
        // The rules hear that the sessions' order cannot be kept; the remotes' is the phone's (#317).
        val sessionsAsked = rules.liftAsked.filter { it[3] == 4 }
        assertTrue(sessionsAsked.isNotEmpty() && sessionsAsked.all { it[2] == false })
        assertTrue(moves.isEmpty())
    }

    @Test fun aLongPressLiftsAHeaderFoldsItsSiblingsAndADropSendsOneMove() {
        val rules = FakeReorderRules(lifts = true, slotAt = 2, drop = RowPlace(3), order = listOf(0, 2, 1, 3))
        show(rules)
        compose.onNodeWithTag("tab-row-a1").assertExistsNow()
        compose.onNodeWithTag("session-header-review").performTouchInput {
            down(center)
        }
        // Past the long-press timeout, and the frames the fold takes.
        compose.mainClock.advanceTimeBy(1_000)
        // Lifted: the slot and the lifted header show, and every session shows folded.
        compose.onNodeWithTag("drop-slot").assertExistsNow()
        compose.onNodeWithTag("lifted-review").assertExistsNow()
        compose.onNodeWithTag("tab-row-a1").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-d1").assertDoesNotExist()
        compose.onNodeWithTag("session-header-review").assertDoesNotExist()
        compose.onNodeWithTag("session-header-review", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("drop-slot").performTouchInput {
            moveBy(Offset(0f, 60f))
            moveBy(Offset(0f, 30f))
            up()
        }
        compose.waitForIdle()
        // One move, by the rules' place: before ops.
        assertEquals(listOf(remote to SessionMove("session:review", "session:ops")), moves)
        // The drop asked the rules for review (1) landing at the slot shown (2).
        assertEquals(1 to 2, rules.drops.last())
        // The siblings unfold again, and the dropped order holds.
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-a1").assertExistsNow()
        compose.onNodeWithTag("tab-row-d1").assertExistsNow()
        assertEquals(listOf("agents", "dev", "review", "ops"), headerOrder())
        // A drag says nothing: the hand sees where it went.
        assertNull(runCatching { note() }.getOrNull())
    }

    /**
     * The lifted header lies where the board draws it (Sidebar board, `left:-1; top:-9` inside the slot's dashed edge):
     * as wide as the slot's dashed edge, 8 above it. Its test tag is the pill as drawn, offset included, so that the
     * fidelity review can measure it.
     */
    @Test fun theLiftedHeaderIsAsWideAsTheSlotsEdgeAndRaised8AboveIt() {
        show(FakeReorderRules(lifts = true))
        compose.onNodeWithTag("session-header-review").performTouchInput { down(center) }
        // Past the long-press timeout, the fold's frames and the glide to the slot.
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        // The slot's box holds its margins: 8 in from the sides, 4 from the rows around it, then the dashed edge.
        val slot = compose.onNodeWithTag("drop-slot").getBoundsInRoot()
        val lifted = compose.onNodeWithTag("lifted-review").getBoundsInRoot()
        // One px of rounding at 420 dpi is 0.38 dp; the offset rounds to a px.
        val px = 0.2f
        assertEquals((slot.left + 8.dp).value, lifted.left.value, px)
        assertEquals((slot.right - 8.dp).value, lifted.right.value, px)
        assertEquals((slot.top + 4.dp - 8.dp).value, lifted.top.value, px)
        assertEquals(44f, (lifted.bottom - lifted.top).value, px)
        compose.onNodeWithTag("drop-slot").performTouchInput { up() }
    }

    @Test fun aDropAtItsOwnPlaceSendsNothing() {
        val rules = FakeReorderRules(lifts = true, drop = null)
        show(rules)
        compose.onNodeWithTag("session-header-dev").performTouchInput {
            down(center)
        }
        // Past the long-press timeout, and the frames the fold takes.
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("drop-slot").assertExistsNow()
        compose.onNodeWithTag("drop-slot").performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-d1").assertExistsNow()
        assertEquals(listOf("agents", "review", "dev", "ops"), headerOrder())
    }

    @Test fun aLongPressLiftsNothingWhereTheRulesSayNo() {
        val rules = FakeReorderRules(lifts = false, drop = RowPlace(0))
        show(rules)
        // Activity off, no filter, connected, four sessions: what the rules were asked.
        assertTrue(rules.liftAsked.contains(listOf(false, false, true, 4)))
        compose.onNodeWithTag("session-header-review").performTouchInput {
            down(center)
            advanceEventTime(1_000)
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        assertTrue(moves.isEmpty())
    }

    @Test fun aTouchTheWindowLosesSendsNothing() {
        liftReview()
        // The window lost the touch (the screen went off, another window took it): Compose sends a cancel.
        compose.onNodeWithTag("drop-slot").performTouchInput { cancel() }
        assertNothingSent()
    }

    @Test fun backPutsTheLiftedHeaderBackAndSendsNothing() {
        liftReview()
        compose.runOnIdle { back!!.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onNodeWithTag("session-header-review").performTouchInput { up() }
        assertNothingSent()
    }

    @Test fun aSecondFingerPutsTheLiftedHeaderBackAndSendsNothing() {
        liftReview()
        compose.onNodeWithTag("drop-slot").performTouchInput { down(1, center) }
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onRoot().performTouchInput {
            up(1)
            up(0)
        }
        assertNothingSent()
    }

    @Test fun aSessionClosedMeanwhilePutsTheLiftedHeaderBack() {
        liftReview()
        // Another client closed ops: the places changed under the finger.
        listed = sessions.dropLast(1)
        compose.waitForIdle()
        compose.onNodeWithTag("drop-slot").assertDoesNotExist()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(moves.isEmpty())
        assertEquals(listOf("agents", "review", "dev"), listOf("agents", "review", "dev").sortedBy { top(it).value })
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsNow() = assertExists()

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        moveSession = { r, move -> moves += r to move },
    )
}
