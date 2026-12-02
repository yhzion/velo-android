package io.github.yhzion.velo.ui

import java.util.Collections

/**
 * Pure aggregation model for the multi-host Project Monitor overview. No Android or Compose
 * dependencies so JVM unit tests exercise it directly.
 */

internal enum class MonitorState(val label: String) {
    Approval("Approval"),
    Question("Question"),
    Input("Input"),
    Failed("Failed"),
    Working("Working"),
    Done("Done"),
    Idle("Idle"),
    Unknown("Unknown"),
}

internal data class MonitorTask(
    val hostId: String,
    val hostName: String,
    val sessionId: String,
    val sessionName: String,
    val tabId: String,
    val paneId: String,
    val recordId: String,
    val title: String,
    val status: MonitorState,
    val detail: String?,
    val updatedAt: Long?,
    val tabName: String = "",
)

internal data class MonitorHost(
    val id: String,
    val name: String,
    val online: Boolean,
    val lastSeen: Long?,
    val sessions: Int,
    val tabs: Int,
    val unknownSessions: Int,
    val tasks: List<MonitorTask>,
)

/**
 * Deterministic multi-host overview derived from [hosts].
 *
 * Only currently online hosts contribute to [counts] and [ordered]; offline hosts remain in
 * [hosts] so detail views and filters can inspect previous reports alongside [MonitorHost.lastSeen].
 */
internal class MonitorOverview(hosts: List<MonitorHost>) {
    val hosts: List<MonitorHost> = if (hosts.isEmpty()) emptyList() else Collections.unmodifiableList(hosts.toList())
    val headline: String
    val counts: Map<MonitorState, Int>
    val ordered: List<MonitorTask>
    val attention: Boolean

    init {
        val tally = IntArray(MonitorState.entries.size)
        val buckets = Array<HashMap<String, ArrayList<MonitorTask>>?>(TIER_COUNT) { null }
        var onlineHosts = 0
        var offlineHosts = 0
        var unknownSessions = 0
        var onlineKnownSessions = 0
        var totalLive = 0

        for (host in this.hosts) {
            if (!host.online) {
                offlineHosts++
                continue
            }
            onlineHosts++
            val hostUnknown = host.unknownSessions.coerceAtLeast(0)
            unknownSessions += hostUnknown
            onlineKnownSessions += (host.sessions - hostUnknown).coerceAtLeast(0)
            for (task in host.tasks) {
                totalLive++
                tally[task.status.ordinal]++
                val tier = task.status.priorityTier()
                val byHost = buckets[tier] ?: HashMap<String, ArrayList<MonitorTask>>().also { buckets[tier] = it }
                val hostKey = task.hostId.ifEmpty { host.id }
                byHost.getOrPut(hostKey) { ArrayList() }.add(task)
            }
        }

        val countsMap = LinkedHashMap<MonitorState, Int>()
        for (state in MonitorState.entries) {
            val count = tally[state.ordinal]
            if (count > 0) countsMap[state] = count
        }
        counts = if (countsMap.isEmpty()) emptyMap() else Collections.unmodifiableMap(countsMap)

        ordered = if (totalLive == 0) emptyList() else Collections.unmodifiableList(orderByTierAndHost(buckets, totalLive))

        val approvals = tally[MonitorState.Approval.ordinal]
        val questions = tally[MonitorState.Question.ordinal]
        val inputs = tally[MonitorState.Input.ordinal]
        val pending = approvals + questions + inputs
        val failed = tally[MonitorState.Failed.ordinal]
        val working = tally[MonitorState.Working.ordinal]
        val done = tally[MonitorState.Done.ordinal]
        val idle = tally[MonitorState.Idle.ordinal]
        val unknownTasks = tally[MonitorState.Unknown.ordinal]

        attention = pending > 0 || failed > 0 || (this.hosts.isNotEmpty() && onlineHosts == 0)

        headline = buildHeadline(
            totalHosts = this.hosts.size,
            onlineHosts = onlineHosts,
            offlineHosts = offlineHosts,
            onlineKnownSessions = onlineKnownSessions,
            unknownSessions = unknownSessions,
            approvals = approvals,
            questions = questions,
            pending = pending,
            failed = failed,
            working = working,
            done = done,
            idle = idle,
            unknownTasks = unknownTasks,
        )
    }

    override fun equals(other: Any?): Boolean = this === other || (other is MonitorOverview && hosts == other.hosts)

    override fun hashCode(): Int = hosts.hashCode()

    override fun toString(): String = "MonitorOverview(hosts=$hosts, headline=$headline, counts=$counts, attention=$attention)"
}

private const val TIER_COUNT = 6

private fun MonitorState.priorityTier(): Int = when (this) {
    MonitorState.Approval, MonitorState.Question, MonitorState.Input -> 0
    MonitorState.Failed -> 1
    MonitorState.Working -> 2
    MonitorState.Done -> 3
    MonitorState.Idle -> 4
    MonitorState.Unknown -> 5
}

private val OldestFirstComparator = Comparator<MonitorTask> { a, b -> compareTasks(a, b, oldestFirst = true) }
private val NewestFirstComparator = Comparator<MonitorTask> { a, b -> compareTasks(a, b, oldestFirst = false) }

private fun compareTasks(a: MonitorTask, b: MonitorTask, oldestFirst: Boolean): Int {
    val time = compareTime(a.updatedAt, b.updatedAt, oldestFirst)
    if (time != 0) return time
    a.hostId.compareTo(b.hostId).let { if (it != 0) return it }
    a.sessionId.compareTo(b.sessionId).let { if (it != 0) return it }
    a.tabId.compareTo(b.tabId).let { if (it != 0) return it }
    a.paneId.compareTo(b.paneId).let { if (it != 0) return it }
    a.recordId.compareTo(b.recordId).let { if (it != 0) return it }
    a.status.ordinal.compareTo(b.status.ordinal).let { if (it != 0) return it }
    a.title.compareTo(b.title).let { if (it != 0) return it }
    a.hostName.compareTo(b.hostName).let { if (it != 0) return it }
    a.sessionName.compareTo(b.sessionName).let { if (it != 0) return it }
    return compareValues(a.detail, b.detail)
}

private fun compareTime(a: Long?, b: Long?, oldestFirst: Boolean): Int = when {
    a == null && b == null -> 0
    a == null -> 1
    b == null -> -1
    oldestFirst -> a.compareTo(b)
    else -> b.compareTo(a)
}

private fun orderByTierAndHost(
    buckets: Array<HashMap<String, ArrayList<MonitorTask>>?>,
    totalLive: Int,
): List<MonitorTask> {
    val result = ArrayList<MonitorTask>(totalLive)
    for (tier in 0 until TIER_COUNT) {
        val byHost = buckets[tier] ?: continue
        val comparator = if (tier <= 1) OldestFirstComparator else NewestFirstComparator
        if (byHost.size == 1) {
            val only = byHost.values.first()
            if (only.size > 1) only.sortWith(comparator)
            result.addAll(only)
            continue
        }
        val queues = ArrayList<ArrayList<MonitorTask>>(byHost.size)
        for (queue in byHost.values) {
            if (queue.size > 1) queue.sortWith(comparator)
            queues.add(queue)
        }
        // Longest queues first so exhausted hosts drop off the tail in O(1) amortized.
        queues.sortByDescending { it.size }
        var active = queues.size
        var round = 0
        val roundItems = ArrayList<MonitorTask>(active)
        while (active > 0) {
            while (active > 0 && queues[active - 1].size <= round) active--
            if (active == 0) break
            if (active == 1) {
                val remaining = queues[0]
                for (i in round until remaining.size) result.add(remaining[i])
                break
            }
            roundItems.clear()
            for (i in 0 until active) roundItems.add(queues[i][round])
            roundItems.sortWith(comparator)
            result.addAll(roundItems)
            round++
        }
    }
    return result
}

private fun buildHeadline(
    totalHosts: Int,
    onlineHosts: Int,
    offlineHosts: Int,
    onlineKnownSessions: Int,
    unknownSessions: Int,
    approvals: Int,
    questions: Int,
    pending: Int,
    failed: Int,
    working: Int,
    done: Int,
    idle: Int,
    unknownTasks: Int,
): String {
    if (totalHosts == 0) return "No remotes"
    if (onlineHosts == 0) {
        return if (totalHosts == 1) "1 remote offline" else "All $totalHosts remotes offline"
    }
    if (pending > 0) {
        val waiting = when {
            approvals == pending -> "waiting for approval"
            questions == pending -> "waiting for an answer"
            else -> "waiting for input"
        }
        return "$pending ${noun(pending, "task")} $waiting"
    }
    if (failed > 0) return "$failed ${noun(failed, "task")} failed"
    if (working > 0) {
        return if (unknownSessions > 0) {
            "$working ${noun(working, "task")} working · $unknownSessions ${noun(unknownSessions, "session")} unavailable"
        } else {
            "$working ${noun(working, "task")} working"
        }
    }

    val partialParts = ArrayList<String>(3)
    if (offlineHosts > 0) partialParts.add("$offlineHosts ${noun(offlineHosts, "remote")} offline")
    if (unknownSessions > 0) partialParts.add("$unknownSessions ${noun(unknownSessions, "session")} unavailable")
    if (unknownTasks > 0) partialParts.add("$unknownTasks ${noun(unknownTasks, "task")} unknown")

    if (done > 0) {
        return if (partialParts.isEmpty()) {
            "$done reported ${noun(done, "task")} done"
        } else {
            "Partial status · $done reported done · ${partialParts.joinToString(", ")}"
        }
    }
    if (partialParts.isEmpty()) {
        return if (idle > 0) "$idle reported ${noun(idle, "task")} idle" else "No reported activity"
    }
    if (idle > 0) {
        return "Partial status · $idle reported idle · ${partialParts.joinToString(", ")}"
    }
    if (offlineHosts == 0 && unknownTasks == 0 && onlineKnownSessions == 0) {
        return "Status unavailable for $unknownSessions ${noun(unknownSessions, "session")}"
    }
    if ((unknownSessions > 0 && onlineKnownSessions == 0) || (offlineHosts == 0 && unknownSessions == 0)) {
        return "Status unavailable · ${partialParts.joinToString(", ")}"
    }
    return "Partial status · ${partialParts.joinToString(", ")}"
}

private fun noun(count: Int, singular: String): String = if (count == 1) singular else "${singular}s"
