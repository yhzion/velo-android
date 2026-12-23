package io.github.yhzion.velo.ui

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateSetOf
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.SessionInfo
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class TabActivity(
    val icon: String?, val indicator: TabIndicator?, val badge: TabIndicator?, val since: Long?, val block: String? = null,
    /** The explicit agent of the promoted status record, if supplied. [icon] retains the lead identity. */
    val reportedAgent: TabAgent? = null,
)

/** A local reminder belongs to a tab, or to one specific pane of that tab. Never a server report. */
@Serializable
internal data class UnreadTarget(val session: String, val tab: String, val block: String? = null)

internal class ManualUnread(saved: String? = null, private val persist: (String) -> Unit = {}) {
    private val marks = mutableStateSetOf<UnreadTarget>().apply {
        if (saved != null) addAll(runCatching { Json.decodeFromString<Set<UnreadTarget>>(saved) }.getOrDefault(emptySet()))
    }

    fun mark(target: UnreadTarget) { if (marks.add(target)) save() }
    fun unmark(target: UnreadTarget) {
        val removed = if (target.block == null) {
            marks.removeAll { it.session == target.session && it.tab == target.tab }
        } else {
            marks.remove(target)
        }
        if (removed) save()
    }
    fun visit(target: UnreadTarget) { if (marks.remove(target)) save() }

    fun includes(row: TabRow): Boolean {
        if (marks.isEmpty()) return false
        if (!row.pane && UnreadTarget(row.session, row.tab) in marks) return true
        return row.terminalBlocks.ifEmpty { listOfNotNull(row.block) }.any { UnreadTarget(row.session, row.tab, it) in marks }
    }

    fun retain(sessions: List<SessionInfo>) {
        if (marks.removeAll { target ->
            val session = sessions.firstOrNull { it.id == target.session } ?: return@removeAll true
            val tabs = session.tabs ?: return@removeAll false // Not listed yet, not removed.
            val tab = tabs.firstOrNull { it.id == target.tab } ?: return@removeAll true
            target.block != null && target.block != tab.block && target.block !in tab.terminalBlocks
        }) save()
    }

    private fun save() = persist(Json.encodeToString(marks.toSet()))
}

/** One host's latest records, with read receipts keyed by pane, record ID and the server's update time. */
internal class ActivityReadState(
    saved: String? = null, val manual: ManualUnread = ManualUnread(),
    private val parse: (String) -> Instant = Instant::parse, private val persist: (String) -> Unit = {},
) {
    @Serializable
    private data class Receipt(val target: PaneAddress, val id: String?, val state: String, val updatedAt: String?)
    /**
     * A pane's latest [record] and its time, read from its text once (#1322). [update] keeps the same one while the
     * record stays the same, so a report that arrives again changes nothing a composition has read.
     */
    private inner class Timed(val record: SeenReport) {
        val at by lazy(LazyThreadSafetyMode.NONE) { record.updatedAt?.let(parse) }
    }
    /** A report that can take the tile; [read] when it is one to see and was seen as it is now. */
    private class Candidate(val target: PaneAddress, val mark: TabIndicator, val icon: String?, val at: Instant?, val read: Boolean) {
        val rank get() = when (mark) {
            TabIndicator.Done -> 0
            TabIndicator.Working -> 1
            TabIndicator.Error -> 3
            else -> 4
        }
    }

    /** When each tab came into its Activity group ([observeActivity]): kept with the connection, not the sidebar (#247). */
    val entered = ActivityEntered()

    private val views = mutableMapOf<Any, Set<PaneAddress>>()
    private val records = mutableStateMapOf<PaneAddress, Map<String, Timed>>()
    private val seen = mutableStateMapOf<Pair<PaneAddress, String?>, Receipt>()
    private val order = LinkedHashSet<Pair<PaneAddress, String?>>()

    init {
        val receipts = saved?.let { runCatching { Json.decodeFromString<List<Receipt>>(it) }.getOrNull() }.orEmpty()
        for (receipt in receipts.takeLast(LIMIT)) remember(receipt)
    }

    fun retainTargets(targets: Set<PaneAddress>) {
        records.keys.removeAll { it !in targets }
    }

    /** Called after the alert store has reconciled snapshots, removals and out-of-order live events. */
    fun update(target: PaneAddress, latest: Map<String, SeenReport>) {
        val fallback = seen[target to null]
        val fallbackAt = fallback?.updatedAt
        val fallbackMillis = fallbackAt?.let { parse(it).toEpochMilli() }
        val visible = views.values.any { target in it }
        var changed = false
        // Legacy reports can omit their time. An intervening state or removal ends the old receipt.
        val before = records[target].orEmpty()
        for ((id, previous) in before) {
            if (previous.record.state != latest[id]?.state) changed = forget(target, id) || changed
        }
        records[target] = latest.mapValues { (id, record) -> before[id]?.takeIf { it.record == record } ?: Timed(record) }
        for ((id, record) in latest) {
            if (record.state !in badgeStates) {
                changed = forget(target, id) || changed
                continue
            }
            val receipt = Receipt(target, id, record.state, record.updatedAt)
            // A pane can be drawn before its initial records arrive. Bridge its millisecond snapshot once.
            // The same string is the same time: only another spelling is parsed.
            val readFromSnapshot = fallback != null && fallback.state == record.state && fallbackAt != null &&
                (receipt.updatedAt == fallbackAt || receipt.updatedAt?.let { parse(it).toEpochMilli() } == fallbackMillis)
            if (visible || readFromSnapshot) changed = remember(receipt) || changed
        }
        if (fallback != null) {
            changed = forget(target, null) || changed
        }
        if (changed) save()
    }

    fun show(owner: Any, panes: Map<PaneAddress, BlockInfo?>): Set<PaneAddress> {
        views[owner] = panes.keys
        var changed = false
        for ((target, info) in panes) {
            // A snapshot without a badge ends the receipt of the one before it that had one.
            if (info != null && info.activity !in badgeStates && records[target] == null) changed = forget(target, null) || changed
            changed = readPane(target, info?.activity, info?.since) || changed
        }
        if (changed) save()
        return views.values.flatten().toSet()
    }

    fun hide(owner: Any): Set<PaneAddress> {
        views.remove(owner)
        return views.values.flatten().toSet()
    }

    /** Marks [row]'s local reminder and, while [connected], its panes' unseen reports read without opening it. */
    fun markRead(row: TabRow, connected: Boolean = true) {
        if (!row.pane) manual.unmark(UnreadTarget(row.session, row.tab))
        else row.terminalBlocks.ifEmpty { listOfNotNull(row.block) }.forEach { manual.unmark(UnreadTarget(row.session, row.tab, it)) }
        if (!connected) return
        var changed = false
        // The row carries its focused pane's report ([TabRow.block]); of a sibling pane only its records are known. Another
        // pane's state, which lights the tile ([TabRow.worst]), is neither: nothing of it is marked read here.
        for (block in row.terminalBlocks.ifEmpty { listOfNotNull(row.block) }) {
            changed = readPane(PaneAddress(row.session, row.tab, block), row.activity.takeIf { block == row.block }, row.since) || changed
        }
        if (changed) save()
    }

    /**
     * The tab's tile, mark and badge. The mark and the badge are its panes' unseen or animating report with the
     * highest rank, then the newest, from any pane. With none, the tile shows the tab's report, the worst of its
     * panes' ([TabRow.tileReport], #790). Work is no report to see: where that report works, waits or failed, a
     * working report gives way to it, whichever of the two reported first, and the tile is the tab's report's. A
     * report that waits, failed or finished and is not yet seen takes the tile over the tab's report, with its own
     * time: [TabActivity.block] is then its pane's, the pane the tile draws, whose words the row and Activity say.
     * The tile names the program of the focused pane ([TabRow.block]) alone (#162): the agent of that pane's best
     * unseen report, else of its best seen one, ranked the same way, and else the program ([TabRow.icon]). A seen
     * report loses its mark but keeps the agent it names. Both come from [records] as they are now, so a report that
     * has left the pane takes its agent with it.
     */
    fun activity(row: TabRow, connected: Boolean): TabActivity {
        val reminder = TabIndicator.Unread.takeIf { manual.includes(row) }
        // The state of another pane than the lead is the tile's only: a report not yet seen is still the lead pane's own
        // ([row]'s activity) or one pane's record, as [show] and [markRead] read them.
        val report = row.tileReport
        // Offline the tile draws the tab's report alone, so it is the pane the tile draws.
        if (!connected) return TabActivity(row.icon, report.mark.indicatorWhile(false), reminder, null, block = drawnBlock(report))
        var selected: Candidate? = null
        var leadShown: Candidate? = null
        var leadSeen: Candidate? = null
        for (block in row.terminalBlocks.ifEmpty { listOfNotNull(row.block) }) {
            val target = PaneAddress(row.session, row.tab, block)
            val lead = block == row.block
            val latest = records[target]
            if (latest == null && !lead) continue
            val candidates = if (latest == null) {
                listOfNotNull(row.indicator?.takeIf { row.activity in badgeStates || it == TabIndicator.Working }?.let {
                    Candidate(target, it, row.icon, row.since?.let(Instant::ofEpochMilli),
                        read = !it.animates && isRead(target, null, row.activity) { instant(row.since) })
                })
            } else latest.mapNotNull { (id, timed) ->
                val record = timed.record
                val mark = when (record.state) {
                    "working" -> TabIndicator.Working
                    "done" -> TabIndicator.Done
                    "error" -> TabIndicator.Error
                    "blocked" -> blockedIndicator(record.kind ?: row.kind.takeIf { lead && row.activity == "blocked" })
                    else -> return@mapNotNull null
                }
                Candidate(target, mark, record.agent, timed.at, read = !mark.animates && isRead(target, id, record.state) { record.updatedAt })
            }
            for (candidate in candidates) {
                if (candidate.read) {
                    // Seen: no mark, but the agent it names still runs in the pane.
                    if (lead && candidate.agent != null && outranks(candidate, leadSeen)) leadSeen = candidate
                    continue
                }
                if (outranks(candidate, selected)) selected = candidate
                if (lead && outranks(candidate, leadShown)) leadShown = candidate
            }
        }
        // Preserve the lead's identity for consumers of the title and the agent. Only the renderer
        // promotes another pane's program along with its report.
        val icon = leadShown?.agent ?: leadSeen?.agent ?: row.icon
        // Work is no report to see. Where the tile's report is working or worse ([TabRow.tileReport], #790), it is the
        // tile's: a working report, the lead pane's snapshot or any pane's record, gives way to it, whether it outranks
        // work or shares its state and reported first. A tile whose report is merely done keeps a newer report's mark.
        val result = selected?.takeUnless { it.mark.animates && activityRank(report.activity) >= activityRank("working") }
            ?: return TabActivity(icon, report.mark, reminder, report.since, block = drawnBlock(report))
        return TabActivity(icon, result.mark, result.mark.takeUnless { it.animates } ?: reminder, result.at?.toEpochMilli(),
            block = result.target.block,
            reportedAgent = if (result.target.block != row.block) TabAgent.from(result.agent) else null)
    }

    /**
     * The states of the reports the app shows for the pane [target], seen or not (Confirm before closing, #1333): of
     * "working", "blocked", "done" and "error", what its records say and what the state's snapshot of it, [activity],
     * does. A cleared or an idle report, and a state the app does not know, is none. Null when nothing is known of its
     * reports: it has no records yet, and the state does not describe it.
     */
    fun reports(target: PaneAddress, activity: String?): Set<String>? {
        val latest = records[target]?.values?.map { it.record.state } ?: if (activity == null) return null else emptyList()
        return (latest + listOfNotNull(activity)).intersect(badgeStates + "working")
    }

    /** The pane whose report the tile draws with the tab's report [report]: none while it is idle with no mark. */
    private fun drawnBlock(report: TileReport) = report.block.takeIf { report.mark != null || report.activity != "idle" }

    /** The agent this report names, or null when its icon is a program's (a snapshot's [TabRow.icon]). */
    private val Candidate.agent get() = icon?.takeIf { TabAgent.from(it) != null }

    /** Whether [candidate] beats [best] for the tile: the higher rank, then the newer report. */
    private fun outranks(candidate: Candidate, best: Candidate?) =
        best == null || compareValuesBy(candidate, best, { it.rank }, { it.at }) > 0

    /** Whether [target]'s report [id] was seen as it is now: in [state], at the time [updatedAt] writes. */
    private inline fun isRead(target: PaneAddress, id: String?, state: String, updatedAt: () -> String?) =
        seen[target to id]?.let { it == Receipt(target, id, state, updatedAt()) } == true

    /**
     * What a visit reads in one pane, the same for [show] and [markRead] so that neither leaves a badge the other
     * clears: each record of [target] that shows a badge or, until its records arrive, the snapshot of [activity] at
     * [since] when that shows one. A null [activity] means nothing is known of the pane without its records. Returns
     * whether a receipt was added, for the caller to save.
     */
    private fun readPane(target: PaneAddress, activity: String?, since: Long?): Boolean {
        val latest = records[target]
        if (latest != null) {
            var changed = false
            for ((id, timed) in latest) if (timed.record.state in badgeStates) {
                changed = remember(Receipt(target, id, timed.record.state, timed.record.updatedAt)) || changed
            }
            return changed
        }
        if (activity == null || activity !in badgeStates) return false
        return remember(Receipt(target, null, activity, instant(since)))
    }

    private fun forget(target: PaneAddress, id: String?): Boolean {
        val key = target to id
        order.remove(key)
        return seen.remove(key) != null
    }

    private fun remember(receipt: Receipt): Boolean {
        val key = receipt.target to receipt.id
        if (seen[key] == receipt) return false
        order.remove(key)
        order.add(key)
        seen[key] = receipt
        if (order.size > LIMIT) {
            val oldest = order.first()
            order.remove(oldest)
            seen.remove(oldest)
        }
        return true
    }

    private fun save() = persist(Json.encodeToString(order.mapNotNull { seen[it] }))

    private companion object {
        const val LIMIT = 512
        val badgeStates = setOf("blocked", "error", "done")
        fun instant(at: Long?) = at?.let { Instant.ofEpochMilli(it).toString() }
    }
}
