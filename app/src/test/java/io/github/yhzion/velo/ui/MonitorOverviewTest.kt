package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MonitorOverviewTest {
    private fun task(
        hostId: String = "host:a",
        hostName: String = "velo-lab",
        sessionId: String = "session:1",
        sessionName: String = "shy-cove",
        tabId: String = "tab:1",
        paneId: String = "pane:1",
        recordId: String = "rec:1",
        title: String = "Task",
        status: MonitorState = MonitorState.Working,
        detail: String? = null,
        updatedAt: Long? = 1_000L,
    ) = MonitorTask(
        hostId = hostId,
        hostName = hostName,
        sessionId = sessionId,
        sessionName = sessionName,
        tabId = tabId,
        paneId = paneId,
        recordId = recordId,
        title = title,
        status = status,
        detail = detail,
        updatedAt = updatedAt,
    )

    private fun host(
        id: String = "host:a",
        name: String = "velo-lab",
        online: Boolean = true,
        lastSeen: Long? = null,
        sessions: Int = 1,
        tabs: Int = 1,
        unknownSessions: Int = 0,
        tasks: List<MonitorTask> = emptyList(),
    ) = MonitorHost(
        id = id,
        name = name,
        online = online,
        lastSeen = lastSeen,
        sessions = sessions,
        tabs = tabs,
        unknownSessions = unknownSessions,
        tasks = tasks,
    )

    @Test
    fun ordersInputBeforeFailureWorkingDoneIdleAndUnknown() {
        val items = listOf(
            task(recordId = "r-unknown", title = "Unknown task", status = MonitorState.Unknown, updatedAt = 9_000L),
            task(recordId = "r-idle", title = "Idle shell", status = MonitorState.Idle, updatedAt = 9_000L),
            task(recordId = "r-done", title = "Done build", status = MonitorState.Done, updatedAt = 9_000L),
            task(recordId = "r-work", title = "Active build", status = MonitorState.Working, updatedAt = 9_000L),
            task(recordId = "r-fail", title = "Broken test", status = MonitorState.Failed, updatedAt = 5_000L),
            task(recordId = "r-input", title = "Sign in", status = MonitorState.Input, updatedAt = 3_000L),
            task(recordId = "r-question", title = "Sort order", status = MonitorState.Question, updatedAt = 2_000L),
            task(recordId = "r-approval", title = "Publish APK", status = MonitorState.Approval, updatedAt = 1_000L),
        )
        val overview = MonitorOverview(listOf(host(tasks = items)))

        assertEquals(
            listOf("Approval", "Question", "Input", "Failed", "Working", "Done", "Idle", "Unknown"),
            MonitorState.entries.map { it.label },
        )
        assertEquals(
            listOf("r-approval", "r-question", "r-input", "r-fail", "r-work", "r-done", "r-idle", "r-unknown"),
            overview.ordered.map { it.recordId },
        )
        assertEquals(
            mapOf(
                MonitorState.Approval to 1,
                MonitorState.Question to 1,
                MonitorState.Input to 1,
                MonitorState.Failed to 1,
                MonitorState.Working to 1,
                MonitorState.Done to 1,
                MonitorState.Idle to 1,
                MonitorState.Unknown to 1,
            ),
            overview.counts,
        )
        assertEquals("3 tasks waiting for input", overview.headline)
        assertTrue(overview.attention)
    }

    @Test
    fun givesEachHostOneTurnPerRoundWithinOnePriorityTier() {
        val hostA = host(
            id = "host:a",
            name = "velo-lab",
            tasks = listOf(
                // Input tier: oldest first within host (100, 150, 400)
                task(hostId = "host:a", hostName = "velo-lab", recordId = "a-in-2", status = MonitorState.Question, updatedAt = 150L),
                task(hostId = "host:a", hostName = "velo-lab", recordId = "a-in-3", status = MonitorState.Input, updatedAt = 400L),
                task(hostId = "host:a", hostName = "velo-lab", recordId = "a-in-1", status = MonitorState.Approval, updatedAt = 100L),
                // Working tier: newest first within host (900, 800, 700)
                task(hostId = "host:a", hostName = "velo-lab", recordId = "a-wk-3", status = MonitorState.Working, updatedAt = 700L),
                task(hostId = "host:a", hostName = "velo-lab", recordId = "a-wk-1", status = MonitorState.Working, updatedAt = 900L),
                task(hostId = "host:a", hostName = "velo-lab", recordId = "a-wk-2", status = MonitorState.Working, updatedAt = 800L),
            ),
        )
        val hostB = host(
            id = "host:b",
            name = "build-node",
            tasks = listOf(
                // Newer than hostA's second input (200 > 150), yet still gets round 0 before hostA's second turn.
                task(hostId = "host:b", hostName = "build-node", recordId = "b-in-1", status = MonitorState.Approval, updatedAt = 200L),
                // Older than hostA's second working task (500 < 800), yet still gets round 0 before hostA's second turn.
                task(hostId = "host:b", hostName = "build-node", recordId = "b-wk-1", status = MonitorState.Working, updatedAt = 500L),
            ),
        )
        val hostC = host(
            id = "host:c",
            name = "index-node",
            tasks = listOf(
                task(hostId = "host:c", hostName = "index-node", recordId = "c-in-1", status = MonitorState.Input, updatedAt = 50L),
                task(hostId = "host:c", hostName = "index-node", recordId = "c-wk-2", status = MonitorState.Working, updatedAt = 600L),
                task(hostId = "host:c", hostName = "index-node", recordId = "c-wk-1", status = MonitorState.Working, updatedAt = 950L),
            ),
        )

        val overview = MonitorOverview(listOf(hostA, hostB, hostC))

        assertEquals(
            listOf(
                // Input round 0 (oldest first: c=50, a=100, b=200)
                "c-in-1", "a-in-1", "b-in-1",
                // Input round 1 (a=150) and round 2 (a=400)
                "a-in-2", "a-in-3",
                // Working round 0 (newest first: c=950, a=900, b=500)
                "c-wk-1", "a-wk-1", "b-wk-1",
                // Working round 1 (newest first: a=800, c=600)
                "a-wk-2", "c-wk-2",
                // Working round 2 (a=700)
                "a-wk-3",
            ),
            overview.ordered.map { it.recordId },
        )
    }

    @Test
    fun ordersOldestFirstForInputAndFailuresNewestFirstForProgressAndUnknownTimesLast() {
        val h = host(
            tasks = listOf(
                task(recordId = "in-null", status = MonitorState.Approval, updatedAt = null),
                task(recordId = "in-max", status = MonitorState.Question, updatedAt = Long.MAX_VALUE),
                task(recordId = "in-min", status = MonitorState.Input, updatedAt = Long.MIN_VALUE),
                task(recordId = "in-mid", status = MonitorState.Approval, updatedAt = 0L),
                task(recordId = "fail-null", status = MonitorState.Failed, updatedAt = null),
                task(recordId = "fail-new", status = MonitorState.Failed, updatedAt = 2_000L),
                task(recordId = "fail-old", status = MonitorState.Failed, updatedAt = 1_000L),
                task(recordId = "work-null", status = MonitorState.Working, updatedAt = null),
                task(recordId = "work-min", status = MonitorState.Working, updatedAt = Long.MIN_VALUE),
                task(recordId = "work-max", status = MonitorState.Working, updatedAt = Long.MAX_VALUE),
                task(recordId = "done-null", status = MonitorState.Done, updatedAt = null),
                task(recordId = "done-old", status = MonitorState.Done, updatedAt = 100L),
                task(recordId = "done-new", status = MonitorState.Done, updatedAt = 300L),
                task(recordId = "idle-null", status = MonitorState.Idle, updatedAt = null),
                task(recordId = "idle-old", status = MonitorState.Idle, updatedAt = 10L),
                task(recordId = "idle-new", status = MonitorState.Idle, updatedAt = 20L),
                task(recordId = "unk-null", status = MonitorState.Unknown, updatedAt = null),
                task(recordId = "unk-old", status = MonitorState.Unknown, updatedAt = 1L),
                task(recordId = "unk-new", status = MonitorState.Unknown, updatedAt = 2L),
            ),
        )

        val overview = MonitorOverview(listOf(h))

        assertEquals(
            listOf(
                "in-min", "in-mid", "in-max", "in-null",
                "fail-old", "fail-new", "fail-null",
                "work-max", "work-min", "work-null",
                "done-new", "done-old", "done-null",
                "idle-new", "idle-old", "idle-null",
                "unk-new", "unk-old", "unk-null",
            ),
            overview.ordered.map { it.recordId },
        )
    }

    @Test
    fun distinguishesSameSessionNamesAcrossHostsAndWithinOneHostByStableIds() {
        val hostZ = host(
            id = "host:1",
            name = "Zebra",
            sessions = 2,
            tasks = listOf(
                task(
                    hostId = "host:1", hostName = "Zebra",
                    sessionId = "sess:b", sessionName = "shy-cove",
                    tabId = "tab:1", paneId = "pane:1", recordId = "r1",
                    title = "Edge APK build", status = MonitorState.Working, updatedAt = 5_000L,
                ),
                task(
                    hostId = "host:1", hostName = "Zebra",
                    sessionId = "sess:a", sessionName = "shy-cove",
                    tabId = "tab:1", paneId = "pane:1", recordId = "r1",
                    title = "Edge APK build", status = MonitorState.Working, updatedAt = 5_000L,
                ),
            ),
        )
        val hostA = host(
            id = "host:2",
            name = "Alpha",
            sessions = 1,
            tasks = listOf(
                task(
                    hostId = "host:2", hostName = "Alpha",
                    sessionId = "sess:a", sessionName = "shy-cove",
                    tabId = "tab:1", paneId = "pane:1", recordId = "r1",
                    title = "Search index refresh", status = MonitorState.Working, updatedAt = 5_000L,
                ),
            ),
        )
        // Same display name ("Alpha") on a third host with distinct hostId.
        val hostA2 = host(
            id = "host:3",
            name = "Alpha",
            sessions = 1,
            tasks = listOf(
                task(
                    hostId = "host:3", hostName = "Alpha",
                    sessionId = "sess:a", sessionName = "shy-cove",
                    tabId = "tab:1", paneId = "pane:1", recordId = "r1",
                    title = "Backup verification", status = MonitorState.Working, updatedAt = 5_000L,
                ),
            ),
        )

        val forward = MonitorOverview(listOf(hostZ, hostA, hostA2))
        val reversed = MonitorOverview(listOf(hostA2, hostA, hostZ.copy(tasks = hostZ.tasks.reversed())))

        // Round 0 breaks equal-time ties by hostId ("host:1" < "host:2" < "host:3"), regardless of display name.
        // Within host:1, sessionId breaks equal-time ties ("sess:a" < "sess:b") even with identical sessionName.
        val expected = listOf(
            "host:1/sess:a",
            "host:2/sess:a",
            "host:3/sess:a",
            "host:1/sess:b",
        )
        assertEquals(expected, forward.ordered.map { "${it.hostId}/${it.sessionId}" })
        assertEquals(forward.ordered, reversed.ordered)
        assertEquals(mapOf(MonitorState.Working to 4), forward.counts)
        assertEquals("4 tasks working", forward.headline)
    }

    @Test
    fun preservesMultipleDifferentNamedTasksInSamePaneAndCountsRawRecords() {
        val singlePaneHost = host(
            id = "host:lab",
            name = "velo-lab",
            sessions = 1,
            tabs = 1,
            tasks = listOf(
                task(
                    hostId = "host:lab", sessionId = "s1", tabId = "t1", paneId = "block:1",
                    recordId = "rec:build", title = "Edge APK build", status = MonitorState.Working,
                    detail = "Compiling arm64", updatedAt = 4_000L,
                ),
                task(
                    hostId = "host:lab", sessionId = "s1", tabId = "t1", paneId = "block:1",
                    recordId = "rec:lint", title = "Doc link check", status = MonitorState.Working,
                    detail = "Checking docs/", updatedAt = 4_000L,
                ),
                task(
                    hostId = "host:lab", sessionId = "s1", tabId = "t1", paneId = "block:1",
                    recordId = "rec:test", title = "Brightness restore test", status = MonitorState.Done,
                    updatedAt = 3_000L,
                ),
                task(
                    hostId = "host:lab", sessionId = "s1", tabId = "t1", paneId = "block:1",
                    recordId = "rec:deploy", title = "Publish Edge APK", status = MonitorState.Approval,
                    detail = "Publish verified APK to Edge?", updatedAt = 2_000L,
                ),
            ),
        )

        val overview = MonitorOverview(listOf(singlePaneHost))

        assertEquals(4, overview.ordered.size)
        assertEquals(
            listOf("rec:deploy", "rec:build", "rec:lint", "rec:test"),
            overview.ordered.map { it.recordId },
        )
        assertEquals(
            mapOf(MonitorState.Approval to 1, MonitorState.Working to 2, MonitorState.Done to 1),
            overview.counts,
        )
        assertEquals("1 task waiting for approval", overview.headline)
        assertTrue(overview.attention)
    }

    @Test
    fun distinguishesApprovalQuestionInputAndFailureHeadlines() {
        val oneApproval = MonitorOverview(listOf(host(tasks = listOf(task(recordId = "1", status = MonitorState.Approval)))))
        assertEquals("1 task waiting for approval", oneApproval.headline)
        assertTrue(oneApproval.attention)

        val twoApprovals = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Approval),
            task(recordId = "2", status = MonitorState.Approval),
        ))))
        assertEquals("2 tasks waiting for approval", twoApprovals.headline)
        assertTrue(twoApprovals.attention)

        val twoQuestions = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Question),
            task(recordId = "2", status = MonitorState.Question),
        ))))
        assertEquals("2 tasks waiting for an answer", twoQuestions.headline)
        assertTrue(twoQuestions.attention)

        val oneInput = MonitorOverview(listOf(host(tasks = listOf(task(recordId = "1", status = MonitorState.Input)))))
        assertEquals("1 task waiting for input", oneInput.headline)
        assertTrue(oneInput.attention)

        val mixedInput = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Approval),
            task(recordId = "2", status = MonitorState.Question),
        ))))
        assertEquals("2 tasks waiting for input", mixedInput.headline)
        assertTrue(mixedInput.attention)

        val failed = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Failed, detail = "HTTP 429"),
            task(recordId = "2", status = MonitorState.Working),
        ))))
        assertEquals("1 task failed", failed.headline)
        assertTrue(failed.attention)
    }

    @Test
    fun reportsMixedCompletedAndIdleStatesWithoutOverclaiming() {
        val workingAndDone = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Working),
            task(recordId = "2", status = MonitorState.Done),
            task(recordId = "3", status = MonitorState.Done),
        ))))
        assertEquals("1 task working", workingAndDone.headline)
        assertFalse(workingAndDone.attention)
        assertEquals(mapOf(MonitorState.Working to 1, MonitorState.Done to 2), workingAndDone.counts)

        val reportedDone = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Done),
            task(recordId = "2", status = MonitorState.Done),
            task(recordId = "3", status = MonitorState.Done),
        ))))
        assertEquals("3 reported tasks done", reportedDone.headline)
        assertFalse(reportedDone.attention)

        val doneAndIdle = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Done, updatedAt = 100L),
            task(recordId = "2", status = MonitorState.Idle, updatedAt = 500L),
        ))))
        assertEquals("1 reported task done", doneAndIdle.headline)
        assertEquals(listOf("1", "2"), doneAndIdle.ordered.map { it.recordId })
        assertEquals(mapOf(MonitorState.Done to 1, MonitorState.Idle to 1), doneAndIdle.counts)
        assertFalse(doneAndIdle.attention)

        val idleOnly = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Idle),
            task(recordId = "2", status = MonitorState.Idle),
        ))))
        assertEquals("2 reported tasks idle", idleOnly.headline)
        assertFalse(idleOnly.headline.contains("done", ignoreCase = true))
        assertFalse(idleOnly.attention)
    }

    @Test
    fun neverClaimsAllWorkDoneWhenSessionInventoryIsUnknownOrStatusIsPartial() {
        val doneWithUnknownSession = MonitorOverview(listOf(
            host(
                sessions = 2,
                tabs = 2,
                unknownSessions = 1,
                tasks = listOf(
                    task(recordId = "1", status = MonitorState.Done),
                    task(recordId = "2", status = MonitorState.Done),
                ),
            ),
        ))
        assertEquals("Partial status · 2 reported done · 1 session unavailable", doneWithUnknownSession.headline)
        assertFalse(doneWithUnknownSession.headline.contains("all", ignoreCase = true))
        assertFalse(doneWithUnknownSession.attention)

        val workingWithUnknownSession = MonitorOverview(listOf(
            host(
                sessions = 2,
                tabs = 1,
                unknownSessions = 1,
                tasks = listOf(task(recordId = "1", status = MonitorState.Working)),
            ),
        ))
        assertEquals("1 task working · 1 session unavailable", workingWithUnknownSession.headline)
        assertFalse(workingWithUnknownSession.attention)

        val doneWithOfflineHost = MonitorOverview(listOf(
            host(id = "h1", online = true, tasks = listOf(task(hostId = "h1", recordId = "1", status = MonitorState.Done))),
            host(id = "h2", online = false, lastSeen = 1_000L, tasks = listOf(task(hostId = "h2", recordId = "s", status = MonitorState.Working))),
        ))
        assertEquals("Partial status · 1 reported done · 1 remote offline", doneWithOfflineHost.headline)
        assertEquals(mapOf(MonitorState.Done to 1), doneWithOfflineHost.counts)
        assertFalse(doneWithOfflineHost.attention)

        val doneWithUnknownTask = MonitorOverview(listOf(
            host(tasks = listOf(
                task(recordId = "1", status = MonitorState.Done),
                task(recordId = "2", status = MonitorState.Unknown),
            )),
        ))
        assertEquals("Partial status · 1 reported done · 1 task unknown", doneWithUnknownTask.headline)

        val allSessionsUnknown = MonitorOverview(listOf(host(sessions = 2, tabs = 0, unknownSessions = 2)))
        assertEquals("Status unavailable for 2 sessions", allSessionsUnknown.headline)
        assertFalse(allSessionsUnknown.attention)

        val oneKnownOneUnknownEmpty = MonitorOverview(listOf(host(sessions = 2, tabs = 1, unknownSessions = 1)))
        assertEquals("Partial status · 1 session unavailable", oneKnownOneUnknownEmpty.headline)

        val unknownTaskOnly = MonitorOverview(listOf(host(tasks = listOf(
            task(recordId = "1", status = MonitorState.Unknown),
            task(recordId = "2", status = MonitorState.Unknown),
        ))))
        assertEquals("Status unavailable · 2 tasks unknown", unknownTaskOnly.headline)

        val idleWithUnknownSession = MonitorOverview(listOf(
            host(sessions = 2, unknownSessions = 1, tasks = listOf(task(recordId = "1", status = MonitorState.Idle))),
        ))
        assertEquals("Partial status · 1 reported idle · 1 session unavailable", idleWithUnknownSession.headline)
    }

    @Test
    fun handlesNoRemotesAllOfflineEmptyAndStaleOfflineReports() {
        val noRemotes = MonitorOverview(emptyList())
        assertEquals("No remotes", noRemotes.headline)
        assertTrue(noRemotes.counts.isEmpty())
        assertTrue(noRemotes.ordered.isEmpty())
        assertFalse(noRemotes.attention)

        val emptyOnline = MonitorOverview(listOf(host(sessions = 2, tabs = 3, unknownSessions = 0)))
        assertEquals("No reported activity", emptyOnline.headline)
        assertTrue(emptyOnline.counts.isEmpty())
        assertTrue(emptyOnline.ordered.isEmpty())
        assertFalse(emptyOnline.attention)

        val staleApproval = task(hostId = "host:off1", hostName = "qa-mac", recordId = "stale-1", status = MonitorState.Approval)
        val staleFailure = task(hostId = "host:off2", hostName = "archive", recordId = "stale-2", status = MonitorState.Failed)
        val oneOffline = MonitorOverview(listOf(
            host(id = "host:off1", name = "qa-mac", online = false, lastSeen = 10_000L, unknownSessions = 2, tasks = listOf(staleApproval)),
        ))
        assertEquals("1 remote offline", oneOffline.headline)
        assertTrue(oneOffline.counts.isEmpty())
        assertTrue(oneOffline.ordered.isEmpty())
        assertTrue(oneOffline.attention)
        assertEquals(listOf(staleApproval), oneOffline.hosts.single().tasks)

        val allOffline = MonitorOverview(listOf(
            host(id = "host:off1", name = "qa-mac", online = false, lastSeen = 10_000L, tasks = listOf(staleApproval)),
            host(id = "host:off2", name = "archive", online = false, lastSeen = 9_000L, tasks = listOf(staleFailure)),
        ))
        assertEquals("All 2 remotes offline", allOffline.headline)
        assertTrue(allOffline.counts.isEmpty())
        assertTrue(allOffline.ordered.isEmpty())
        assertTrue(allOffline.attention)

        // Online host working alongside offline host with stale approval/failure and unknownSessions:
        // stale records and offline unknownSessions never contaminate live counts, ordered, headline or attention.
        val mixed = MonitorOverview(listOf(
            host(id = "host:live", name = "velo-lab", online = true, tasks = listOf(
                task(hostId = "host:live", hostName = "velo-lab", recordId = "live-1", status = MonitorState.Working),
            )),
            host(id = "host:off1", name = "qa-mac", online = false, lastSeen = 10_000L, unknownSessions = 4, tasks = listOf(staleApproval, staleFailure)),
        ))
        assertEquals("1 task working", mixed.headline)
        assertEquals(mapOf(MonitorState.Working to 1), mixed.counts)
        assertEquals(listOf("live-1"), mixed.ordered.map { it.recordId })
        assertFalse(mixed.attention)

        val emptyOnlineWithOffline = MonitorOverview(listOf(
            host(id = "host:live", online = true, sessions = 0, tabs = 0, unknownSessions = 0),
            host(id = "host:off1", online = false, lastSeen = 10_000L, tasks = listOf(staleApproval)),
        ))
        assertEquals("Partial status · 1 remote offline", emptyOnlineWithOffline.headline)
        assertTrue(emptyOnlineWithOffline.counts.isEmpty())
        assertTrue(emptyOnlineWithOffline.ordered.isEmpty())
        assertFalse(emptyOnlineWithOffline.attention)
    }

    @Test
    fun scalesDeterministicallyAcrossThousandsOfReportsAndEqualTimes() {
        val hostCount = 20
        val tasksPerHost = 250 // 5,000 live tasks total
        val equalTime = 1_700_000_000_000L
        val hosts = ArrayList<MonitorHost>(hostCount + 2)

        for (h in 0 until hostCount) {
            val hostId = "host:${h.toString().padStart(2, '0')}"
            val hostName = "node-$h"
            val hostTasks = ArrayList<MonitorTask>(tasksPerHost)
            for (i in 0 until tasksPerHost) {
                val status = when {
                    i < 5 -> MonitorState.Approval
                    i < 10 -> MonitorState.Failed
                    i < 110 -> MonitorState.Working // 2,000 equal-time Working tasks across 20 hosts
                    i < 200 -> MonitorState.Done
                    i < 230 -> MonitorState.Idle
                    else -> MonitorState.Unknown
                }
                val updatedAt = when {
                    status == MonitorState.Working -> equalTime
                    i % 17 == 0 -> null
                    else -> equalTime - (i * 1_000L + h * 10L)
                }
                hostTasks.add(
                    task(
                        hostId = hostId,
                        hostName = hostName,
                        sessionId = "sess:${(i / 10).toString().padStart(2, '0')}",
                        sessionName = "batch",
                        tabId = "tab:${(i % 10).toString().padStart(2, '0')}",
                        paneId = "pane:0",
                        recordId = "rec:${i.toString().padStart(3, '0')}",
                        title = "Work $i",
                        status = status,
                        updatedAt = updatedAt,
                    ),
                )
            }
            hosts.add(host(id = hostId, name = hostName, online = true, sessions = 25, tabs = 250, tasks = hostTasks))
        }
        // Add offline hosts with stale tasks that must be excluded from live aggregation.
        for (off in 0 until 2) {
            val staleId = "host:offline-$off"
            val staleTasks = List(100) { idx ->
                task(hostId = staleId, hostName = "offline-$off", recordId = "stale-$idx", status = MonitorState.Failed, updatedAt = 1L)
            }
            hosts.add(host(id = staleId, name = "offline-$off", online = false, lastSeen = 500L, tasks = staleTasks))
        }

        val overview = MonitorOverview(hosts)

        assertEquals(hostCount * tasksPerHost, overview.ordered.size)
        assertEquals(hostCount * tasksPerHost, overview.counts.values.sum())
        assertEquals(100, overview.counts[MonitorState.Approval])
        assertEquals(100, overview.counts[MonitorState.Failed])
        assertEquals(2_000, overview.counts[MonitorState.Working])
        assertEquals("100 tasks waiting for approval", overview.headline)
        assertTrue(overview.attention)

        // Verify the 2,000 equal-time Working tasks (indices 200..2199) rotate fairly through all 20 hosts in stable hostId order.
        val workingSlice = overview.ordered.subList(200, 2_200)
        val expectedHostCycle = (0 until hostCount).map { "host:${it.toString().padStart(2, '0')}" }
        for (round in 0 until 100) {
            val slice = workingSlice.subList(round * hostCount, (round + 1) * hostCount)
            assertEquals(expectedHostCycle, slice.map { it.hostId })
        }

        // Verify input-order permutation invariance (shuffled hosts and shuffled per-host tasks).
        val rng = Random(42)
        val shuffledHosts = hosts.shuffled(rng).map { it.copy(tasks = it.tasks.shuffled(rng)) }
        val fromShuffled = MonitorOverview(shuffledHosts)
        assertEquals(overview.ordered, fromShuffled.ordered)
        assertEquals(overview.counts, fromShuffled.counts)
        assertEquals(overview.headline, fromShuffled.headline)
        assertEquals(overview.attention, fromShuffled.attention)

        // Verify skewed-host fast path (1 heavy host + 19 single-task hosts) preserves fairness and total count.
        val heavyTasks = List(2_000) { idx ->
            task(hostId = "host:heavy", hostName = "heavy", recordId = "h:${idx.toString().padStart(4, '0')}", status = MonitorState.Working, updatedAt = equalTime)
        }
        val skewedHosts = mutableListOf(host(id = "host:heavy", name = "heavy", tasks = heavyTasks))
        for (i in 0 until 19) {
            val id = "host:light-${i.toString().padStart(2, '0')}"
            skewedHosts.add(host(id = id, name = id, tasks = listOf(
                task(hostId = id, hostName = id, recordId = "l:0", status = MonitorState.Working, updatedAt = equalTime),
            )))
        }
        val skewed = MonitorOverview(skewedHosts)
        assertEquals(2_019, skewed.ordered.size)
        // Round 0 gives every one of the 20 hosts its first turn before host:heavy's second entry.
        assertEquals(20, skewed.ordered.take(20).map { it.hostId }.toSet().size)
        assertTrue(skewed.ordered.drop(20).all { it.hostId == "host:heavy" })

        // Verify defensive snapshot copy and structural equality.
        val originalCopy = MonitorOverview(skewedHosts.toList())
        skewedHosts.clear()
        assertEquals(20, skewed.hosts.size)
        assertEquals(skewed, originalCopy)
        assertEquals(skewed.hashCode(), originalCopy.hashCode())
    }
}
