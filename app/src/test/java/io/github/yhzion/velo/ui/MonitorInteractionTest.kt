package io.github.yhzion.velo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w500dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MonitorInteractionTest {
    private val ui = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(ui)
    private val report = MonitorTask("server", "My server", "session", "Builds", "tab", "right", "build",
        "Compile sources", MonitorState.Working, null, null, "Main build")
    private val host = MonitorHost("server", "My server", true, null, 1, 1, 0, listOf(report))
    private val opened = mutableListOf<MonitorDestination>()
    private var controls = 0
    private var brightness = 0f

    private fun show(overview: MonitorOverview = MonitorOverview(listOf(host))) {
        ui.setContent {
            MonitorOverviewContent(overview = overview, onShowControls = { controls++ },
                onBrightnessDrag = { brightness += it }, onOpenDestination = opened::add)
        }
    }

    @Test fun verticalDragOverTaskSuppressesNavigationAndBlankTapLeavesControlsClosed() {
        show()
        ui.onRoot().performTouchInput { click(Offset(center.x, height * .9f)) }
        ui.onNodeWithText(report.title).performTouchInput { swipeUp() }
        assertTrue(brightness > 0f)
        assertTrue(opened.isEmpty())
        assertEquals(0, controls)
        ui.onNodeWithText("Controls").performClick()
        assertEquals(1, controls)
    }

    @Test fun tabNamesAndTaskReportsOpenTheirOwnTargetsOnBothScreens() {
        show()
        fun openBoth() {
            ui.onNodeWithText(report.title).performClick()
            ui.onNodeWithText(report.tabName).performClick()
        }
        openBoth()
        ui.onNodeWithText("All tasks").performClick()
        openBoth()
        assertEquals(listOf(report.destination(), report.tabDestination(), report.destination(), report.tabDestination()), opened)
    }

    @Test fun historicalReportsHaveNoOpenAction() {
        show(MonitorOverview(listOf(host.copy(online = false))))
        ui.onNodeWithText("All tasks").performClick()
        ui.onNodeWithText(report.title).assertHasNoClickAction()
        ui.onNodeWithText(report.tabName).assertHasNoClickAction()
    }
}
