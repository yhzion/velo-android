package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A remote's row does what the core's rule says (#314): it folds and unfolds what is listed under it, or selects the
 * remote, and a screen reader hears which. A connected remote with no session offers New Session under its row (#315).
 * The rules themselves are the core's (`native/src/sidebar/RemoteTap.zig`, `zig build test`); here they give the answer
 * each test chose ([FakeRemoteTapRules]), and the test checks what the row asks them and does with the answer.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RemoteRowTapTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View

    private val selected = mutableListOf<Remote>()
    private val created = mutableListOf<Remote>()

    private fun show(host: SidebarHost, fake: FakeRemoteTapRules, state: SidebarState = SidebarState()) = compose.setContent {
        view = LocalView.current
        CompositionLocalProvider(
            LocalRemoteTapRules provides fake,
            LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
            LocalReorderRules provides FakeReorderRules(),
        ) {
            VeloTheme(size = UiSize.Medium) {
                Box(Modifier.width(309.dp).height(878.dp)) {
                    Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)), listOf(host),
                        Modifier.fillMaxSize(), actions(), state = state)
                }
            }
        }
    }

    private fun host(status: String, sessions: List<SessionInfo>, needsAnswer: Boolean = false, removed: Boolean = false) =
        SidebarHost(Remote("remote:mac", "mac", "https://mac.example.ts.net"),
            UiState(status = status, server = "mac", sessions = sessions), ActivityReadState(), active = false, removed = removed,
            needsAnswer = needsAnswer)

    private fun session(id: String) = SessionInfo("session:$id", id, listOf(TabInfo("t-$id", label = "Build $id", program = "htop",
        cwd = "~/src", block = "block:$id", active = true)))

    /** The label a screen reader says for a click on the row: TalkBack's "Double-tap to …". */
    private fun clickLabel(tag: String): String? {
        val id = compose.onNodeWithTag(tag).fetchSemanticsNode().id
        return compose.runOnIdle {
            Speech.node(view, id).actionList.firstOrNull { it.id == AccessibilityNodeInfo.ACTION_CLICK }?.label?.toString()
        }
    }

    @Test fun aTapOnARowThatFoldsFoldsAndUnfoldsItsSessions() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Collapse)
        show(host("connected", listOf(session("a"), session("b"))), fake)
        compose.onNodeWithTag("session-header-a").assertExists()
        compose.onNodeWithTag("remote-collapse-mac", useUnmergedTree = true).assertExists()
        assertEquals("Collapse", clickLabel("remote-row-mac"))
        assertEquals(RemoteRowFacts(connected = true, listed = 2, needsAnswer = false, removed = false), fake.tapsAsked.last())

        compose.onNodeWithTag("remote-row-mac").performClick()
        compose.onNodeWithTag("session-header-a").assertDoesNotExist()
        compose.onNodeWithTag("tab-row-t-a").assertDoesNotExist()
        assertEquals("Expand", clickLabel("remote-row-mac"))
        // Folded, it still counts what it would list: a second tap must unfold it.
        assertEquals(2, fake.tapsAsked.last().listed)

        compose.onNodeWithTag("remote-row-mac").performClick()
        compose.onNodeWithTag("session-header-a").assertExists()
        assertEquals("Collapse", clickLabel("remote-row-mac"))
        assertTrue("a fold selects nothing", selected.isEmpty())
    }

    @Test fun theChevronIsADrawnMarkInA40By48Box() {
        show(host("connected", listOf(session("a"))), FakeRemoteTapRules(tap = RemoteTap.Collapse))
        val chevron = compose.onNodeWithTag("remote-collapse-mac", useUnmergedTree = true)
        // The chevron is a drawn mark, not a control of its own: the row takes the tap and says what it does.
        assertTrue("the chevron has no click of its own",
            chevron.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick) == null)
        assertTrue("the chevron says nothing",
            chevron.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty())
        val box = chevron.fetchSemanticsNode().boundsInRoot
        with(compose.density) {
            assertEquals(40f, box.width.toDp().value, 0.5f)
            assertEquals(48f, box.height.toDp().value, 0.5f)
        }
    }

    /**
     * The chevron points down while the row is unfolded (`ExpandMore` at 0°) and right while it is folded (−90°), as a
     * session header's does. Told from its pixels: a "v" is wider than tall with its point at the bottom, a ">" is taller
     * than wide with its point on the right.
     */
    @Test fun theChevronPointsDownUnfoldedAndRightFolded() {
        show(host("connected", listOf(session("a"))), FakeRemoteTapRules(tap = RemoteTap.Collapse))
        assertEquals("unfolded", Point.Down, chevronPoint())
        compose.onNodeWithTag("remote-row-mac").performClick()
        compose.waitForIdle()
        assertEquals("folded", Point.Right, chevronPoint())
    }

    private enum class Point { Down, Right, Other }

    /** Which way the chevron's drawn mark points, from the lit pixels of its box. */
    private fun chevronPoint(): Point {
        val image = compose.onNodeWithTag("remote-collapse-mac", useUnmergedTree = true).captureToImage().asAndroidBitmap()
        // The mark is the surface's secondary grey on the sidebar's near-black.
        fun lit(x: Int, y: Int) = android.graphics.Color.red(image.getPixel(x, y)) > 0x50
        val xs = mutableListOf<Int>()
        val ys = mutableListOf<Int>()
        for (y in 0 until image.height) for (x in 0 until image.width) if (lit(x, y)) { xs += x; ys += y }
        if (xs.isEmpty()) return Point.Other
        val w = xs.max() - xs.min() + 1
        val h = ys.max() - ys.min() + 1
        // The point is the end where the lit pixels gather to a narrow span; the open end spans the whole mark.
        fun spanAtRow(y: Int) = (0 until image.width).filter { lit(it, y) }.let { if (it.isEmpty()) 0 else it.max() - it.min() + 1 }
        fun spanAtColumn(x: Int) = (0 until image.height).filter { lit(x, it) }.let { if (it.isEmpty()) 0 else it.max() - it.min() + 1 }
        return when {
            w > h && spanAtRow(ys.max()) < spanAtRow(ys.min()) -> Point.Down
            h > w && spanAtColumn(xs.max()) < spanAtColumn(xs.min()) -> Point.Right
            else -> Point.Other
        }
    }

    /** The row keeps 12 between its parts: the dot, the chevron's box, then `…`. */
    @Test fun theChevronIs12AfterTheDotAndTheMenuButton12AfterIt() {
        show(host("connected", listOf(session("a"))), FakeRemoteTapRules(tap = RemoteTap.Collapse))
        fun box(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        with(compose.density) {
            assertEquals(12f, (box("remote-collapse-mac").left - box("remote-dot-mac").right).toDp().value, 0.5f)
            assertEquals(12f, (box("remote-menu-mac").left - box("remote-collapse-mac").right).toDp().value, 0.5f)
        }
    }

    @Test fun aSelectingRowPutsTheMenuButton12AfterTheDot() {
        show(host("connecting", emptyList()), FakeRemoteTapRules(tap = RemoteTap.Select))
        fun box(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        with(compose.density) {
            assertEquals(12f, (box("remote-menu-mac").left - box("remote-dot-mac").right).toDp().value, 0.5f)
        }
    }

    @Test fun aTapOnARowWithNothingListedSelectsTheRemote() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Select)
        val h = host("connecting", emptyList())
        show(h, fake)
        assertEquals(RemoteRowFacts(connected = false, listed = 0, needsAnswer = false, removed = false), fake.tapsAsked.last())
        compose.onNodeWithTag("remote-collapse-mac", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("Select", clickLabel("remote-row-mac"))
        compose.onNodeWithTag("remote-row-mac").performClick()
        assertEquals(listOf(h.remote), selected)
    }

    @Test fun anSshLoginThatWaitsForAnAnswerIsAskedAsSuch() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Select)
        show(host("connecting", emptyList(), needsAnswer = true), fake)
        assertEquals(RemoteRowFacts(connected = false, listed = 0, needsAnswer = true, removed = false), fake.tapsAsked.last())
        compose.onNodeWithTag("remote-row-mac").performClick()
        assertEquals(1, selected.size)
    }

    @Test fun anOfflineRemoteCountsTheSessionsItStillLists() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Collapse)
        show(host("disconnected", listOf(session("a"), session("b"), session("c"))), fake)
        assertEquals(RemoteRowFacts(connected = false, listed = 3, needsAnswer = false, removed = false), fake.tapsAsked.last())
        compose.onNodeWithTag("remote-row-mac").performClick()
        compose.onNodeWithTag("session-header-a").assertDoesNotExist()
        assertTrue(selected.isEmpty())
    }

    @Test fun theRemovedActiveRemoteTakesNoTap() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.None)
        show(host("disconnected", emptyList(), removed = true), fake)
        assertEquals(RemoteRowFacts(connected = false, listed = 0, needsAnswer = false, removed = true), fake.tapsAsked.last())
        compose.onNodeWithTag("remote-row-mac").assertIsNotEnabled()
        compose.onNodeWithTag("remote-collapse-mac", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(selected.isEmpty())
    }

    @Test fun theFilterTextIsInTheCountAndTheEmptyLine() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Collapse, empty = EmptyRow.NoMatch)
        show(host("connected", listOf(session("a"), session("b"))), fake, SidebarState().apply { query = "nothing like it" })
        assertEquals(0, fake.tapsAsked.last().listed)
        assertEquals(EmptyRowFacts(connected = true, folded = false, sessions = 2, listed = 0, filtering = true), fake.emptiesAsked.last())
        compose.onNode(hasText("No matching tab")).assertExists()
        compose.onNodeWithTag("remote-new-session-mac").assertDoesNotExist()
    }

    @Test fun newSessionShowsWhereTheRuleSaysAndStartsASession() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Collapse, empty = EmptyRow.NewSession)
        val h = host("connected", emptyList())
        show(h, fake)
        assertEquals(EmptyRowFacts(connected = true, folded = false, sessions = 0, listed = 0, filtering = false), fake.emptiesAsked.last())
        val button = compose.onNodeWithTag("remote-new-session-mac")
        button.assertHasClickAction()
        compose.onNode(hasText("No sessions")).assertDoesNotExist()
        val id = button.fetchSemanticsNode().id
        val info = compose.runOnIdle { Speech.node(view, id) }
        assertEquals(listOf("New Session on mac"), compose.runOnIdle { Speech.said(view, info) })
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        button.performClick()
        assertEquals(listOf(h.remote), created)
    }

    /** The button's place and size (spec table "New Session", Medium): 44 high, 20 from the sidebar's edge, 4 under the row, 8 above the next. */
    @Test fun newSessionSitsWhereTheSpecPutsIt() {
        show(host("connected", emptyList()), FakeRemoteTapRules(tap = RemoteTap.Collapse, empty = EmptyRow.NewSession))
        fun box(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val button = box("remote-new-session-mac")
        with(compose.density) {
            assertEquals(44f, button.height.toDp().value, 0.5f)
            assertEquals(20f, (button.left - box("sidebar").left).toDp().value, 0.5f)
            assertEquals(4f, (button.top - box("remote-row-mac").bottom).toDp().value, 0.5f)
            assertEquals(8f, (box("add-remote-row").top - button.bottom).toDp().value, 0.5f)
        }
    }

    @Test fun foldingTheRowAsksTheEmptyLineAgainAsFolded() {
        val fake = FakeRemoteTapRules(tap = RemoteTap.Collapse, empty = EmptyRow.NewSession)
        show(host("connected", emptyList()), fake)
        compose.onNodeWithTag("remote-new-session-mac").assertExists()
        fake.empty = EmptyRow.None
        compose.onNodeWithTag("remote-row-mac").performClick()
        compose.waitForIdle()
        assertEquals(true, fake.emptiesAsked.last().folded)
        compose.onNodeWithTag("remote-new-session-mac").assertDoesNotExist()
    }

    @Test fun noLineShowsWhereTheRuleSaysNone() {
        show(host("disconnected", emptyList()), FakeRemoteTapRules(tap = RemoteTap.Select, empty = EmptyRow.None))
        compose.onNodeWithTag("remote-new-session-mac").assertDoesNotExist()
        compose.onNode(hasText("No matching tab")).assertDoesNotExist()
    }

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = { selected += it }, newSession = { created += it }, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        toggleDock = {},
    )
}
