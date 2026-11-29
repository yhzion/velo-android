package io.github.yhzion.velo.fidelity

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.ActivityReadState
import io.github.yhzion.velo.ui.FakeReorderRules
import io.github.yhzion.velo.ui.LocalReorderRules
import io.github.yhzion.velo.ui.RowDrag
import io.github.yhzion.velo.ui.RowPlace
import io.github.yhzion.velo.ui.Sidebar
import io.github.yhzion.velo.ui.SidebarActions
import io.github.yhzion.velo.ui.SidebarHost
import io.github.yhzion.velo.ui.SidebarState
import io.github.yhzion.velo.ui.deviceRow
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * The sidebar boards of #316, drawn as the app draws them so that their parts can be measured by test tag:
 * SbDragSession (studio-mac's review header lifted, its siblings folded, the slot at its own place) and SbSessionMenu
 * (the agents session's `…` menu open, Move Up greyed out at the top). The rules are fixed answers ([FakeReorderRules]):
 * the scenes check the drawing, not the rules.
 */
val SidebarOrderScenes: Map<String, @Composable () -> Unit> = linkedMapOf(
    "sidebar-drag-session" to { DragSessionScene() },
    // Its menu drawn shut while MenuSpeechTest opens every menu itself.
    "sidebar-session-menu" to { SessionMenuScene(open = !LocalMenusShut.current) },
)

private val studio = Remote("remote:studio-mac", "studio-mac", "https://studio-mac.example.ts.net")
private val build = Remote("remote:build-server", "build-server", "https://build-server.example.ts.net")
private val fold8 = Remote("remote:fold8-rex", "fold8-rex", "https://fold8-rex.example.ts.net")
private val nas = Remote("remote:home-nas", "home-nas", "https://home-nas.example.ts.net")

/** The agents session's four tabs, as the Sidebar board lists them. */
private fun agentTabs(now: Long) = listOf(
    TabInfo("refactor-sync-queue", label = "Refactor the sync queue", program = "claude", cwd = "~/src/api", activity = "working",
        since = now - 2_000, block = "block:refactor-sync-queue"),
    TabInfo("review-release-notes", label = "Review the release notes", panes = 3, program = "claude", cwd = "~/src/web", activity = "blocked",
        since = now - 40_000, kind = "question", block = "block:review-release-notes"),
    TabInfo("port-parser-tests", label = "Port the parser tests", panes = 2, program = "codex", cwd = "~/src/cli", activity = "working",
        since = now - 12_000, block = "block:port-parser-tests", active = true),
    TabInfo("draft-migration-plan", label = "Draft the migration plan", program = "gemini", cwd = "~/notes", activity = "done",
        since = now - 26_000, block = "block:draft-migration-plan"),
)

/**
 * The read receipts of studio-mac: the waiting tab's report has been seen, so its row says it waits and its tile does
 * not bounce (Sidebar board).
 */
private fun seen(now: Long) = ActivityReadState().apply {
    show(Any(), mapOf(PaneAddress("session:agents", "review-release-notes", "block:review-release-notes") to
        BlockInfo(activity = "blocked", since = now - 40_000, kind = "question")))
}

private val devTabs = listOf(
    TabInfo("nvim", label = "nvim", panes = 2, program = "nvim", cwd = "~/src/api"),
    TabInfo("zsh", label = "zsh", panes = 4, program = "zsh", cwd = "~/src/web"),
)

/** The board's four remotes: studio-mac (active) with [sessions], build-server and fold8-rex folded, home-nas failed. */
private fun boardHosts(sessions: List<SessionInfo>, now: Long): List<SidebarHost> = listOf(
    SidebarHost(studio, UiState(status = "connected", server = "studio-mac", sessions = sessions, session = "session:agents",
        window = "port-parser-tests"), seen(now), active = true, removed = false),
    SidebarHost(build, UiState(status = "connected", server = "build-server",
        sessions = listOf(SessionInfo("session:ci", "ci", emptyList()), SessionInfo("session:nightly", "nightly", emptyList()))),
        ActivityReadState(), active = false, removed = false),
    SidebarHost(fold8, UiState(status = "connected", server = "fold8-rex"), ActivityReadState(), active = false, removed = false),
    SidebarHost(nas, UiState(status = "error", server = "home-nas"), ActivityReadState(), active = false, removed = false),
)

/** What the board folds: build-server and fold8-rex, and every session of studio-mac but agents. */
private fun boardState(folded: Set<String>) = SidebarState(collapsedSessions = folded).apply {
    collapsed = setOf(build.id, fold8.id)
}

private val device = deviceRow(TailnetState.Running("velo-fold8.tailnet.example", listOf("100.101.12.7")), paused = false, nodeName = "velo-fold8")

/** SbDragSession: review lifted from its place among agents, review, dev and ops; every session folded for the drag. */
@Composable
private fun DragSessionScene() = VeloTheme(UiSize.Medium) {
    // The overlay layer inside the theme: a menu it draws is Medium too, as the app's menu window inherits the theme.
    SceneLayer {
        val now = remember { System.currentTimeMillis() }
        val sessions = remember {
            listOf(SessionInfo("session:agents", "agents", agentTabs(now)), SessionInfo("session:review", "review", emptyList()),
                SessionInfo("session:dev", "dev", devTabs), SessionInfo("session:ops", "ops", emptyList()))
        }
        val list = rememberLazyListState()
        val drag = remember(list) { RowDrag(list) }
        // A long press may lift a header; the slot stays at its own place.
        CompositionLocalProvider(
            LocalReorderRules provides remember { FakeReorderRules(lifts = true) },
        ) {
            Sidebar(device, remember { boardHosts(sessions, now) }, Modifier.fillMaxSize(), OrderActions,
                state = remember { boardState(setOf("session:review", "session:dev", "session:ops")) }, list = list, drag = drag)
        }
        // Lifted once the list is laid out, by the long press's own way in.
        LaunchedEffect(drag) {
            val header = snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "s:${studio.id}session:review" } }
                .filterNotNull().first()
            drag.pickUp(header.offset + header.size / 2f)
        }
    }
}

/** SbSessionMenu: agents (expanded) and dev (folded) on studio-mac, the agents session's menu open: it is first, so Move Up is greyed out. */
@Composable
private fun SessionMenuScene(open: Boolean) = VeloTheme(UiSize.Medium) {
    // The overlay layer inside the theme: a menu it draws is Medium too, as the app's menu window inherits the theme.
    SceneLayer {
        val now = remember { System.currentTimeMillis() }
        val sessions = remember { listOf(SessionInfo("session:agents", "agents", agentTabs(now)), SessionInfo("session:dev", "dev", devTabs)) }
        CompositionLocalProvider(
            LocalReorderRules provides remember { FakeReorderRules(steps = mapOf((0 to false) to RowPlace(null), (1 to true) to RowPlace(0))) },
        ) {
            Sidebar(device, remember { boardHosts(sessions, now) }, Modifier.fillMaxSize(), OrderActions,
                state = remember { boardState(setOf("session:dev")).apply { if (open) sessionMenu = studio.id to "session:agents" } })
        }
    }
}

private val OrderActions = SidebarActions(
    toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
    selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, sshDetails = {}, addRemote = {},
    found = emptyList(), addFound = {},
    selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
    selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
)
