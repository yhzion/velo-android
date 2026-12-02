package io.github.yhzion.velo.ui

/** A tab on one remote, optionally narrowed to the pane that reported the task. */
internal data class MonitorDestination(
    val hostId: String,
    val sessionId: String,
    val tabId: String,
    val paneId: String? = null,
)

internal fun MonitorTask.tabDestination() = MonitorDestination(hostId, sessionId, tabId)

internal fun MonitorTask.destination() = MonitorDestination(hostId, sessionId, tabId, paneId.ifBlank { null })
