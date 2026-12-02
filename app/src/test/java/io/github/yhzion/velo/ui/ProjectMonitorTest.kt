package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectMonitorTest {
    private fun reading(vararg states: TabIndicator): MonitorReading {
        val rows = states.mapIndexed { index, indicator ->
            TabRow("s", "$index", "", "", null, "", 1, false, "idle", "", false, indicator = indicator)
        }
        return monitorReading("Project", rows) { TabActivity(null, it.indicator, it.indicator, null) }
    }

    @Test fun approvalsTakePriorityOverWorkingAndDoneTabs() {
        assertEquals(MonitorReading("Project", "1 tab waiting for approval", true),
            reading(TabIndicator.Working, TabIndicator.Permission, TabIndicator.Done))
    }

    @Test fun questionsStayDistinctUntilDifferentTypesOfInputArePending() {
        assertEquals("2 tabs waiting for an answer", reading(TabIndicator.Question, TabIndicator.Question).status)
        assertEquals("2 tabs waiting for input", reading(TabIndicator.Permission, TabIndicator.Question).status)
    }

    @Test fun emptyProjectDoesNotClaimCompletion() {
        assertEquals("No reported activity", reading().status)
        assertEquals(MonitorReading("Project", "2 tabs working"), reading(TabIndicator.Working, TabIndicator.CodexActive))
        assertEquals(MonitorReading("Project", "1 tab failed", true), reading(TabIndicator.Error, TabIndicator.Working))
    }
}
