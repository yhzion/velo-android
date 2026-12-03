package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManualUnreadVisitTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun visibleRemindersWaitForAnotherVisitAndHiddenPanesWaitForTheirOwnVisit() {
        val read = ActivityReadState()
        val tab = UnreadTarget("s", "w")
        val row = TabRow("s", "w", "Shell", "", null, "", 2, false, "idle", "", false,
            block = "one", terminalBlocks = listOf("one", "two"))
        fun badge(block: String) = read.activity(row.copy(pane = true, block = block, terminalBlocks = listOf(block)), true).badge
        var window by mutableStateOf("w")
        var panes by mutableStateOf(listOf("one"))
        compose.setContent { ManualUnreadVisits(read.manual, "s", window, panes) }
        compose.runOnIdle {
            read.manual.mark(tab)
            read.manual.mark(tab.copy(block = "one"))
            read.manual.mark(tab.copy(block = "two")) // hidden behind a zoom
            panes = listOf("two", "one")
        }
        compose.runOnIdle {
            assertNull(badge("two"))
            assertEquals(TabIndicator.Unread, badge("one"))
            panes = listOf("two")
        }
        compose.runOnIdle { panes = listOf("one") }
        compose.runOnIdle {
            assertNull(badge("one"))
            assertEquals(TabIndicator.Unread, read.activity(row, true).badge) // never left the tab
            window = "other"
        }
        compose.runOnIdle {
            read.manual.mark(tab.copy(block = "two"))
            assertEquals(TabIndicator.Unread, badge("two"))
            window = "w"
        }
        compose.runOnIdle {
            assertNull(read.activity(row.copy(terminalBlocks = listOf("one")), true).badge)
            assertEquals(TabIndicator.Unread, badge("two"))
            panes = listOf("two")
        }
        compose.runOnIdle { assertNull(read.activity(row, true).badge) }
    }
}
