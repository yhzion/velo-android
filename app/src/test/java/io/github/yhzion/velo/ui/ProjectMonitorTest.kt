package io.github.yhzion.velo.ui

import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectMonitorTest {
    private val remote = Remote("blue", "Build machine", "")
    private val tab = TabInfo("w", "Builds", block = "p", terminalBlocks = listOf("p", "side"),
        activity = "done", statusTitle = "Previous snapshot")
    private val state = UiState(session = "a", sessions = listOf(SessionInfo("a", "Alpha", listOf(tab)),
        SessionInfo("b", "Beta", listOf(tab.copy(activity = "working", statusTitle = "Publish APK"))),
        SessionInfo("c", "Fetching")))
    private val address = PaneAddress("a", "w", "p")

    @Test fun namesEveryWatchedRecordAndIncludesUnselectedSessions() {
        val store = mapOf(address to mapOf("main" to SeenReport("done", title = "Compile Android"),
            "child" to SeenReport("blocked", kind = "question", title = "Select build", msg = "Which ABI?")),
            address.copy(block = "side") to mapOf("lint" to SeenReport("error", title = "Lint Kotlin")))
        val host = monitorHost(remote, true, state, store, null)
        assertEquals(listOf("Compile Android", "Select build", "Lint Kotlin", "Publish APK"), host.tasks.map { it.title })
        assertEquals("Which ABI?", host.tasks.single { it.status == MonitorState.Question }.detail)
        val lint = host.tasks.single { it.recordId == "lint" }
        assertEquals(MonitorDestination("blue", "a", "w", "side"), lint.destination())
        assertEquals(MonitorDestination("blue", "a", "w"), lint.tabDestination())
        assertEquals(3, host.sessions)
        assertEquals(2, host.tabs)
        assertEquals(1, host.unknownSessions)
    }

    @Test fun clearedOrEmptyRecordsOverrideSnapshotAndReadReceiptsNeverHideWork() {
        for (baseline in listOf(emptyMap(), mapOf("old" to SeenReport("clear")))) {
            val host = monitorHost(remote, true, state, mapOf(address to baseline), null)
            assertEquals(listOf("Publish APK"), host.tasks.map { it.title })
        }
    }

    @Test fun readsSelectedWindowWhenSessionInventoryIsPending() {
        val live = UiState(session = "a", sessions = listOf(SessionInfo("a"), SessionInfo("b")),
            windows = listOf(WindowInfo("win", layout = LayoutNode(block = "left"))),
            blocks = mapOf("left" to BlockInfo(activity = "blocked", kind = "permission", statusTitle = "Deploy APK")))
        val host = monitorHost(remote, true, live, emptyMap(), null)
        assertEquals(1, host.unknownSessions)
        assertEquals("Deploy APK", host.tasks.single().title)
        assertEquals(MonitorState.Approval, host.tasks.single().status)
    }

    @Test fun splitPanesUseTheirOwnBlockedKindAndProgramHint() {
        val split = tab.copy(terminalBlocks = listOf("p", "side", "agent"), kind = "permission", icon = "bash")
        val live = UiState(session = "a", sessions = listOf(SessionInfo("a", tabs = listOf(split))),
            blocks = mapOf("p" to BlockInfo(activity = "blocked", kind = "permission"),
                "side" to BlockInfo(activity = "blocked", kind = null),
                "agent" to BlockInfo(program = "/usr/bin/codex", title = "⠋ Compile project")))
        val tasks = monitorHost(remote, true, live, emptyMap(), null).tasks
        assertEquals(mapOf("p" to MonitorState.Approval, "side" to MonitorState.Input,
            "agent" to MonitorState.Working), tasks.associate { it.paneId to it.status })
    }

    @Test fun olderSnapshotWithoutPaneIdsStillDescribesTheNamedTask() {
        val legacy = tab.copy(block = null, terminalBlocks = emptyList(), statusTitle = "Legacy build")
        val host = monitorHost(remote, true, state.copy(sessions = listOf(SessionInfo("a", tabs = listOf(legacy)))),
            emptyMap(), null)
        assertEquals("Legacy build", host.tasks.single().title)
        assertEquals(MonitorDestination("blue", "a", "w"), host.tasks.single().destination())
    }

    @Test fun idleShellDoesNotCountAsAJobAndDisconnectPreservesProvenance() {
        val shell = tab.copy(activity = "idle", reportedIdle = false, statusTitle = "")
        val offline = monitorHost(remote, false, state.copy(sessions = listOf(
            SessionInfo("a", tabs = listOf(shell, shell.copy(id = "idle", reportedIdle = true))))), emptyMap(), 123L)
        assertEquals(listOf(MonitorState.Idle), offline.tasks.map { it.status })
        assertEquals(123L, offline.lastSeen)
        assertTrue(MonitorOverview(listOf(offline)).ordered.isEmpty())
    }
}
