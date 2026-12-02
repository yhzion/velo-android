package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorMoreLabelTest {
    private fun task(
        recordId: String,
        status: MonitorState,
        updatedAt: Long? = 1_000L,
    ) = MonitorTask(
        hostId = "host:a",
        hostName = "velo-lab",
        sessionId = "session:1",
        sessionName = "shy-cove",
        tabId = "tab:1",
        paneId = "pane:1",
        recordId = recordId,
        title = "Task $recordId",
        status = status,
        detail = null,
        updatedAt = updatedAt,
    )

    private fun overviewOf(vararg tasks: MonitorTask) = MonitorOverview(
        listOf(
            MonitorHost(
                id = "host:a",
                name = "velo-lab",
                online = true,
                lastSeen = null,
                sessions = 1,
                tabs = 1,
                unknownSessions = 0,
                tasks = tasks.toList(),
            ),
        ),
    )

    @Test
    fun summarizesRemainingStatusesForFiveReportOverview() {
        val overview = overviewOf(
            task("r1", MonitorState.Approval, updatedAt = 100L),
            task("r2", MonitorState.Working, updatedAt = 500L),
            task("r3", MonitorState.Working, updatedAt = 400L),
            task("r4", MonitorState.Done, updatedAt = 300L),
            task("r5", MonitorState.Done, updatedAt = 200L),
        )

        assertEquals(
            "View 5 more · 1 approval · 2 working · 2 done",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 0),
        )
        assertEquals(
            "View 3 more · 1 working · 2 done",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 2),
        )
        assertEquals(
            "View 2 more · 2 done",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 3),
        )
        assertEquals("", monitorMoreLabel(overview.counts, overview.ordered, visible = 5))
        assertEquals("", monitorMoreLabel(overview.counts, overview.ordered, visible = 6))
    }

    @Test
    fun distinguishesWaitingAndFailedStatesInCanonicalOrder() {
        // Tier 0 ranks Question and Input ahead of Approval here because they are older,
        // while emitted overflow groups still follow approval/question/input/failed/... order.
        val overview = overviewOf(
            task("r-unknown", MonitorState.Unknown, updatedAt = 900L),
            task("r-idle", MonitorState.Idle, updatedAt = 900L),
            task("r-done", MonitorState.Done, updatedAt = 900L),
            task("r-working", MonitorState.Working, updatedAt = 900L),
            task("r-failed-2", MonitorState.Failed, updatedAt = 600L),
            task("r-failed-1", MonitorState.Failed, updatedAt = 500L),
            task("r-approval", MonitorState.Approval, updatedAt = 300L),
            task("r-input", MonitorState.Input, updatedAt = 200L),
            task("r-question", MonitorState.Question, updatedAt = 100L),
        )

        assertEquals(
            "View 9 more · 1 approval · 1 question · 1 input · 2 failed · 1 working · 1 done · 1 idle · 1 unknown",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 0),
        )
        // Visible prefix is [Question, Input]; Approval and both Failed reports remain hidden.
        assertEquals(
            "View 7 more · 1 approval · 2 failed · 1 working · 1 done · 1 idle · 1 unknown",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 2),
        )
        // Visible prefix is [Question, Input, Approval, Failed]; one Failed remains ahead of Working.
        assertEquals(
            "View 5 more · 1 failed · 1 working · 1 done · 1 idle · 1 unknown",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 4),
        )
    }

    @Test
    fun keepsDistinctWaitingStatesSeparateWhenApprovalIsVisible() {
        val overview = overviewOf(
            task("r-approval", MonitorState.Approval, updatedAt = 100L),
            task("r-question-1", MonitorState.Question, updatedAt = 200L),
            task("r-question-2", MonitorState.Question, updatedAt = 300L),
            task("r-input", MonitorState.Input, updatedAt = 400L),
            task("r-failed", MonitorState.Failed, updatedAt = 500L),
        )

        assertEquals(
            "View 4 more · 2 question · 1 input · 1 failed",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 1),
        )
        assertEquals(
            "View 1 more · 1 failed",
            monitorMoreLabel(overview.counts, overview.ordered, visible = 4),
        )
    }

    @Test
    fun handlesEmptyNegativeAndZeroCountInputsSafely() {
        val empty = MonitorOverview(emptyList())
        assertEquals("", monitorMoreLabel(empty.counts, empty.ordered, visible = 0))
        assertEquals("", monitorMoreLabel(empty.counts, empty.ordered, visible = 2))
        assertEquals("", monitorMoreLabel(empty.counts, empty.ordered, visible = -1))

        val single = overviewOf(task("r1", MonitorState.Failed))
        assertEquals("View 1 more · 1 failed", monitorMoreLabel(single.counts, single.ordered, visible = -2))
        assertEquals("", monitorMoreLabel(single.counts, single.ordered, visible = Int.MAX_VALUE))

        val countsWithZero = mapOf(
            MonitorState.Approval to 0,
            MonitorState.Failed to 1,
            MonitorState.Done to 2,
        )
        val ordered = listOf(
            task("r1", MonitorState.Failed),
            task("r2", MonitorState.Done),
            task("r3", MonitorState.Done),
        )
        assertEquals("View 2 more · 2 done", monitorMoreLabel(countsWithZero, ordered, visible = 1))
    }

    @Test
    fun subtractsOnlyVisiblePrefixWithoutIteratingHiddenTasks() {
        val prefix = listOf(
            task("r1", MonitorState.Approval),
            task("r2", MonitorState.Failed),
        )
        val counts = mapOf(
            MonitorState.Approval to 1,
            MonitorState.Failed to 2,
            MonitorState.Working to 2_000,
            MonitorState.Done to 2_997,
        )
        val guarded = object : AbstractList<MonitorTask>() {
            override val size: Int = 5_000
            override fun get(index: Int): MonitorTask {
                if (index >= prefix.size) throw AssertionError("Accessed hidden task at index $index")
                return prefix[index]
            }
        }
        val neverRead = object : AbstractList<MonitorTask>() {
            override val size: Int = 5_000
            override fun get(index: Int): MonitorTask {
                throw AssertionError("Accessed task at index $index when visible is 0")
            }
        }

        assertEquals(
            "View 4998 more · 1 failed · 2000 working · 2997 done",
            monitorMoreLabel(counts, guarded, visible = 2),
        )
        assertEquals(
            "View 5000 more · 1 approval · 2 failed · 2000 working · 2997 done",
            monitorMoreLabel(counts, neverRead, visible = 0),
        )
    }
}
