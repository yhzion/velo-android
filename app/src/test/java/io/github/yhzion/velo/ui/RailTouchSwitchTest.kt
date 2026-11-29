package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The touch switch actions of the Dynamic rail (#300) in the workspace: the double tap on the rail's strip and the long
 * press on its sidebar button each move the rail only while the core's [RailRules.activeAction] says it is the action
 * now. Here a [FakeRailRules] gives that answer and a [FakeRailTapJudges] judges the double tap.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailTouchSwitchTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null
    private val judges = FakeRailTapJudges(FakeRailTapJudges.onTheSecondLift)

    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The workspace on the right in Dynamic, with [active] the switch action the core answers; a flip puts it on the left. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun workspace(active: RailSwitchAction?, onLeft: Boolean = false): FakeRailRules {
        val rules = FakeRailRules(onLeft = onLeft, flipped = RailFlip(RailPosition.Dynamic, onLeft = !onLeft), active = active)
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), rules, judges::make).also { this.app = it }
        app.settings.saveRailPosition(RailPosition.Dynamic)
        compose.setContent {
            view = LocalView.current
            VeloTheme(UiSize.Medium) {
                Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        return rules
    }

    private fun doubleTapStrip() {
        compose.onNodeWithTag("rail-strip").performTouchInput { doubleClick(center) }
        settle()
    }

    private fun longPressSidebar() {
        compose.onNodeWithTag("rail-sidebar").performTouchInput { longClick(center) }
        settle()
    }

    private fun longClickAction() = compose.onNodeWithTag("rail-sidebar").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)

    @Test fun theDoubleTapMovesTheRailWhileItIsTheAction() {
        val rules = workspace(RailSwitchAction.DoubleTapRail)
        doubleTapStrip()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false)), rules.flipsAsked)
        assertEquals(RailPosition.Dynamic, app!!.settings.railPosition)
        assertTrue(app!!.settings.railOnLeft)
        // The sidebar button keeps its tap alone.
        assertNull(longClickAction())
    }

    @Test fun theDoubleTapDoesNothingWhileTheLongPressIsTheAction() {
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        doubleTapStrip()
        assertTrue("no judge is made: ${judges.made.size}", judges.made.isEmpty())
        assertTrue(rules.flipsAsked.isEmpty())
    }

    @Test fun noTouchMovesTheRailWhileNoActionIs() {
        val rules = workspace(null)
        doubleTapStrip()
        longPressSidebar()
        assertTrue(judges.made.isEmpty())
        assertNull(longClickAction())
        assertTrue(rules.flipsAsked.isEmpty())
        assertFalse(app!!.settings.railOnLeft)
    }

    @Test fun theLongPressMovesTheRailWhileItIsTheActionAndATapStillOpensTheSidebar() {
        val rules = workspace(RailSwitchAction.LongPressSidebar)
        longPressSidebar()
        assertEquals(listOf(RailFlip(RailPosition.Dynamic, onLeft = false)), rules.flipsAsked)
        assertTrue(app!!.settings.railOnLeft)
        // A tap is the sidebar's, as before.
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        compose.onNodeWithTag("sidebar").assertExists()
        assertEquals(1, rules.flipsAsked.size)
    }

    @Test fun theLongPressDoesNothingWhileTheDoubleTapIsTheAction() {
        val rules = workspace(RailSwitchAction.DoubleTapRail)
        longPressSidebar()
        assertTrue(rules.flipsAsked.isEmpty())
    }

    @Test fun theLongPressIsNamedForTheSideTheRailGoesTo() {
        workspace(RailSwitchAction.LongPressSidebar, onLeft = false)
        assertEquals("Move rail to left", longClickAction()?.label)
    }

    @Test fun onTheLeftTheLongPressIsNamedForTheRight() {
        workspace(RailSwitchAction.LongPressSidebar, onLeft = true)
        assertEquals("Move rail to right", longClickAction()?.label)
    }
}
