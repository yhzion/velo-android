package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.view.View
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.TileDot
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Marking a tab or pane unread and back to read from its menu (#643): the menu item switches between
 * "Mark as Unread" and "Mark as Read", its spoken label matches the action it will take (once, never twice),
 * the unread dot clears without opening the tab, and nothing is sent to the server.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class MarkAsReadMenuTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val studio = Remote("remote:studio", "studio-mac", "https://studio-mac.example.ts.net")
    private val taps = FakeRemoteTapRules(tap = RemoteTap.Collapse)

    private fun sidebarActions(selected: MutableList<String>) = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, row -> selected += row.tab }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
    )

    private fun assertSpokenMenuAction(view: View, expected: String, absent: String) {
        compose.onNodeWithText(absent).assertDoesNotExist()
        val node = compose.onNodeWithContentDescription(expected)
        node.assertExists()
        assertEquals(listOf(expected), node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.toList())
        val said = compose.runOnIdle { Speech.saidAt(view, node.fetchSemanticsNode().id) }
        assertEquals(listOf(expected), said)
        assertFalse("Spoken once, not twice: $said", Speech.saysTwice(said))
    }

    @Test fun tabMenuMarksUnreadThenReadWithoutOpeningTheTabAndSpeaksTheNextAction() {
        var savedManual: String? = null
        val readState = ActivityReadState(manual = ManualUnread { savedManual = it })
        val shellTab = TabInfo("w-shell", label = "shell", block = "b-shell", terminalBlocks = listOf("b-shell"), program = "zsh", cwd = "~/src")
        val otherTab = TabInfo("w-other", label = "other", block = "b-other", terminalBlocks = listOf("b-other"), program = "zsh", cwd = "~/src")
        val state = UiState(status = "connected", server = "studio-mac",
            sessions = listOf(SessionInfo("s1", "work", listOf(shellTab, otherTab))), session = "s1", window = "w-other")
        val selected = mutableListOf<String>()
        val row = tabOf(state, "s1", "w-shell")!!
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)),
                            listOf(SidebarHost(studio, state, readState, active = true, removed = false)),
                            Modifier.fillMaxSize(), sidebarActions(selected))
                    }
                }
            }
        }
        compose.waitForIdle()

        // Initially read: long-press offers "Mark as Unread".
        compose.onNodeWithTag("tab-row-w-shell").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkUnreadCommand, MarkReadCommand)

        // Marking unread puts the dot on the tab without opening it or adding it to the activity list.
        compose.onNodeWithContentDescription(MarkUnreadCommand).performClick()
        compose.waitForIdle()
        val afterUnread = readState.activity(row, connected = true)
        assertEquals(TabIndicator.Unread, afterUnread.badge)
        assertEquals(TileDot.Unread, tabTile(row, afterUnread).dot)
        assertNull("Manual unread stays out of the activity list", activityPriority(row, afterUnread))
        assertTrue(ManualUnread(savedManual).includes(row))
        assertTrue(selected.isEmpty())

        // Long-pressing again without opening the tab offers "Mark as Read".
        compose.onNodeWithTag("tab-row-w-shell").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkReadCommand, MarkUnreadCommand)

        // Marking read clears the dot and persisted mark without opening the tab.
        compose.onNodeWithContentDescription(MarkReadCommand).performClick()
        compose.waitForIdle()
        val afterRead = readState.activity(row, connected = true)
        assertNull(afterRead.badge)
        assertNull(tabTile(row, afterRead).dot)
        assertFalse(ManualUnread(savedManual).includes(row))
        assertTrue(selected.isEmpty())

        // Reopening the menu switches back to "Mark as Unread".
        compose.onNodeWithTag("tab-row-w-shell").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkUnreadCommand, MarkReadCommand)
    }

    @Test fun tabMenuClearsAPaneReminderWithoutOpeningTheTab() {
        var savedManual: String? = null
        val readState = ActivityReadState(manual = ManualUnread { savedManual = it })
        val splitTab = TabInfo("w-split", label = "split", block = "p1", terminalBlocks = listOf("p1", "p2"), panes = 2, program = "zsh")
        val state = UiState(status = "connected", server = "studio-mac",
            sessions = listOf(SessionInfo("s1", "work", listOf(splitTab))), session = "s1", window = "other")
        val row = tabOf(state, "s1", "w-split")!!
        val paneRow = row.copy(pane = true, block = "p2", terminalBlocks = listOf("p2"))
        readState.manual.mark(UnreadTarget("s1", "w-split", "p2"))
        assertEquals(TileDot.Unread, tabTile(row, readState.activity(row, true)).dot)

        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)),
                            listOf(SidebarHost(studio, state, readState, active = true, removed = false)),
                            Modifier.fillMaxSize(), sidebarActions(mutableListOf()))
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("tab-row-w-split").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkReadCommand, MarkUnreadCommand)
        compose.onNodeWithContentDescription(MarkReadCommand).performClick()
        compose.waitForIdle()

        assertNull(readState.activity(row, true).badge)
        assertNull(readState.activity(paneRow, true).badge)
        assertFalse(ManualUnread(savedManual).includes(row))
    }

    @Test fun activityRowMarksUnseenReportReadAndTogglesManualReminder() {
        val readState = ActivityReadState()
        val doneTab = TabInfo("w-done", label = "build", block = "b-done", terminalBlocks = listOf("b-done"),
            program = "make", activity = "done", since = 5_000)
        val state = UiState(status = "connected", server = "studio-mac",
            sessions = listOf(SessionInfo("s1", "work", listOf(doneTab))), session = "s1")
        val row = tabOf(state, "s1", "w-done")!!
        val sidebarState = SidebarState().apply { activityOnly = true }
        val selected = mutableListOf<String>()
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides taps,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.width(393.dp).height(894.dp)) {
                        Sidebar(DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok)),
                            listOf(SidebarHost(studio, state, readState, active = true, removed = false)),
                            Modifier.fillMaxSize(), sidebarActions(selected), state = sidebarState)
                    }
                }
            }
        }
        compose.waitForIdle()

        val rowTag = "activity-row-${studio.id}/s1/w-done"
        // Unseen Done report starts with an unread badge, so the menu offers Mark as Read.
        compose.onNodeWithTag(rowTag).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkReadCommand, MarkUnreadCommand)
        compose.onNodeWithContentDescription(MarkReadCommand).performClick()
        compose.waitForIdle()
        assertNull(readState.activity(row, true).badge)
        assertTrue(selected.isEmpty())

        // The row stays in Done and now offers Mark as Unread, then Mark as Read again.
        compose.onNodeWithTag(rowTag).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkUnreadCommand, MarkReadCommand)
        compose.onNodeWithContentDescription(MarkUnreadCommand).performClick()
        compose.waitForIdle()
        assertEquals(TabIndicator.Unread, readState.activity(row, true).badge)

        compose.onNodeWithTag(rowTag).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertSpokenMenuAction(view, MarkReadCommand, MarkUnreadCommand)
        compose.onNodeWithContentDescription(MarkReadCommand).performClick()
        compose.waitForIdle()
        assertNull(readState.activity(row, true).badge)
    }

    @Test fun paneMenuMarksUnreadThenReadLocallyWithoutSendingAnyProtocolCommand() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = context.getSharedPreferences("fake-core", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val window = WindowInfo("w1", layout = LayoutNode(
            dir = "horizontal",
            first = LayoutNode(block = "p1"),
            second = LayoutNode(block = "p2"),
        ))
        val state = UiState(status = "connected", server = "velo", session = "s1", window = "w1", focused = "p1", windows = listOf(window))
        val conn = fakeConnection(context, state)
        var target by mutableStateOf<String?>("p1")
        lateinit var view: View
        try {
            compose.setContent {
                view = LocalView.current
                val layer = remember { OverlayLayer() }
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.width(393.dp).height(894.dp)) {
                        target?.let { block ->
                            PaneMenu(
                                window = window, block = block, onDismiss = { target = null }, conn = conn,
                                onCopyMode = {}, onAutoSplit = {}, onFind = {}, onNotifications = {}, onClose = {},
                                onCloseOthers = { _, _ -> }, onCompose = { _, _ -> }, showing = { it }, onMoveToNewTab = {}, onForwardPort = {},
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()
            ShadowVeloCore.commands.clear()

            val pane1 = window.paneRow(state, "s1", "p1")
            val pane2 = window.paneRow(state, "s1", "p2")
            // Initially read: offers Mark as Unread.
            assertSpokenMenuAction(view, MarkUnreadCommand, MarkReadCommand)
            compose.onNodeWithContentDescription(MarkUnreadCommand).performClick()
            compose.waitForIdle()

            assertNull(target)
            assertEquals(TabIndicator.Unread, conn.activityReadState.activity(pane1, true).badge)
            assertNull(conn.activityReadState.activity(pane2, true).badge)
            assertTrue("Nothing sent to the server", ShadowVeloCore.commands.isEmpty())
            assertTrue(ManualUnread(HostStore(prefs).manualUnread(conn.url)).includes(pane1))

            // Sibling pane still offers Mark as Unread.
            target = "p2"
            compose.waitForIdle()
            assertSpokenMenuAction(view, MarkUnreadCommand, MarkReadCommand)

            // Marked pane offers Mark as Read and clears it locally.
            target = "p1"
            compose.waitForIdle()
            assertSpokenMenuAction(view, MarkReadCommand, MarkUnreadCommand)
            compose.onNodeWithContentDescription(MarkReadCommand).performClick()
            compose.waitForIdle()

            assertNull(target)
            assertNull(conn.activityReadState.activity(pane1, true).badge)
            assertTrue("Nothing sent to the server", ShadowVeloCore.commands.isEmpty())
            assertFalse(ManualUnread(HostStore(prefs).manualUnread(conn.url)).includes(pane1))
        } finally {
            conn.destroy()
        }
    }
}
