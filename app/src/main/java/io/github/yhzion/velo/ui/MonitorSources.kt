package io.github.yhzion.velo.ui

import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import java.time.Instant

internal fun monitorHosts(app: AppController) = app.saved.map { remote ->
    val connection = app.connectionOf(remote)
    val online = connection?.connected == true
    monitorHost(remote, online, if (online) connection.state else connection?.lastMonitorState,
        if (online) connection.activityReadState.reportedPanes() else connection?.lastMonitorReports.orEmpty(),
        connection?.lastMonitorUpdate.takeUnless { online })
}

/** Snapshots describe one lead report. Once the pane watch has answered, its records are authoritative. */
internal fun monitorHost(remote: Remote, online: Boolean, state: UiState?,
    reports: Map<PaneAddress, Map<String, SeenReport>>, lastSeen: Long?): MonitorHost {
    val name = remote.label.ifBlank { state?.server?.takeIf(String::isNotBlank) ?: "Remote" }
    val tasks = mutableListOf<MonitorTask>()
    var tabCount = 0
    var unknown = 0
    for (session in state?.sessions.orEmpty()) {
        val group = session.label.ifBlank { "Session" }
        val tabs = session.tabs ?: state?.takeIf { it.session == session.id && it.windows.isNotEmpty() }
            ?.let { current -> current.windows.map { it.asTabInfo(current) } }
        if (tabs == null) {
            unknown++
            continue
        }
        tabCount += tabs.size
        for (tab in tabs) {
            for (block in (tab.terminalBlocks + listOfNotNull(tab.block)).distinct().ifEmpty { listOf("") }) {
                val byId = reports[PaneAddress(session.id, tab.id, block)]
                fun add(id: String, status: MonitorState, title: String?, message: String?, at: Long?) {
                    val detail = message?.singleLine()?.takeIf(String::isNotEmpty)
                    val subject = title?.singleLine()?.takeIf(String::isNotEmpty) ?: detail
                        ?: ownTabLabel(tab.label).singleLine().ifEmpty { "Unnamed task" }
                    tasks += MonitorTask(remote.id, name, session.id, group, tab.id, block, id, subject,
                        status, detail?.takeUnless { it == subject }, at, ownTabLabel(tab.label).singleLine())
                }
                val info = state?.blocks?.get(block)?.takeIf { session.id == state.session }
                val lead = block == tab.block || (block.isEmpty() && tab.block == null)
                val summary = info?.statusSummary ?: tab.statusSummary.takeIf { lead }
                val title = info?.statusTitle ?: tab.statusTitle.takeIf { lead }
                val activity = info?.activity ?: tab.activity.takeIf { lead }
                val since = info?.since ?: tab.since.takeIf { lead }
                val terminalTitle = info?.title ?: tab.title.takeIf { lead }
                val namedPane = when {
                    terminalTitle.isNullOrBlank() -> null
                    info != null -> paneName(info)
                    else -> tab.displayName(session.id)
                }
                if (byId != null) {
                    for ((id, record) in byId) {
                        val status = reportState(record.state, record.kind) ?: continue
                        val at = record.updatedAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                        // Older servers omit report text. A matching timestamp identifies the same record in the tab snapshot.
                        val sameSnapshot = at != null && at == since && record.state == activity && byId.size == 1
                        add(id, status, record.title ?: title?.ifBlank { null }.takeIf { sameSnapshot },
                            record.msg ?: (summary?.ifBlank { null } ?: namedPane).takeIf { sameSnapshot }, at)
                    }
                    continue
                }
                if (activity == null) continue
                val explicitIdle = info?.reportedIdle ?: tab.reportedIdle
                val status = if (activity == "idle" && !explicitIdle) {
                    if (!codexIsWorking(info?.program ?: tab.program, if (info != null) info.icon else tab.icon, terminalTitle.orEmpty())) continue
                    MonitorState.Working
                } else reportState(activity, if (info != null) info.kind else tab.kind) ?: continue
                add("", status, title?.ifBlank { null } ?: namedPane, summary, since)
            }
        }
    }
    return MonitorHost(remote.id, name, online, lastSeen, state?.sessions?.size ?: 0, tabCount, unknown, tasks)
}

private fun reportState(state: String, kind: String?) = when (state) {
    "blocked" -> when (blockedIndicator(kind)) {
        TabIndicator.Permission -> MonitorState.Approval
        TabIndicator.Question -> MonitorState.Question
        else -> MonitorState.Input
    }
    "error" -> MonitorState.Failed
    "working" -> MonitorState.Working
    "done" -> MonitorState.Done
    "idle" -> MonitorState.Idle
    "clear" -> null
    else -> MonitorState.Unknown
}
