package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.RailNative
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Workspace → Layout → Rail position, and the Switch action row it shows in Dynamic (#298). The rules are the
 * core's; here a [FakeRailRules] gives the answers, and the page must follow them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RailPositionSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val action = "workspace-rail-switch-action"

    /** A segment of Rail position: the tag is on a node inside the selectable one, which holds the state. */
    private fun option(position: RailPosition) =
        compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("workspace-rail-position-${position.saved}-option")), useUnmergedTree = true)
    private fun menuButton() = compose.onNodeWithTag("$action-menu")
    private fun menuOption(a: RailSwitchAction) = compose.onNodeWithTag("select-menu-option-${a.saved}")

    private fun overlaid(content: @Composable () -> Unit) {
        compose.setContent {
            val layer = remember { OverlayLayer() }
            VeloTheme(UiSize.Medium) { OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) { content() } }
        }
        compose.waitForIdle()
    }

    /** The Workspace page of the settings, as the app draws it; the [Settings] it saves to. */
    private fun showWorkspace(): Settings {
        lateinit var settings: Settings
        overlaid {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context) }
            settings = host.settings
            SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Workspace))
        }
        return settings
    }

    /** The row alone, in a card, with [rules] and what the app knows of the sensor, [shakeSensor] (0 none, 1 one). */
    private fun showRow(settings: Settings, rules: RailRules, shakeSensor: Int) =
        overlaid { GroupCard { RailPositionSetting(settings, rules, shakeSensor) } }

    private fun dynamicSettings(saved: RailSwitchAction = RailSwitchAction.DoubleTapRail) =
        Settings(RuntimeEnvironment.getApplication().getSharedPreferences("rail-position", Context.MODE_PRIVATE)).apply {
            saveRailPosition(RailPosition.Dynamic)
            saveRailSwitchAction(saved)
        }

    private fun pick(position: RailPosition) {
        option(position).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun openMenu() {
        menuButton().performClick()
        compose.waitForIdle()
    }

    private fun pickAction(a: RailSwitchAction) {
        openMenu()
        menuOption(a).performClick()
        compose.waitForIdle()
    }

    @Test fun theRowSitsBetweenOverviewAndMinimizedWindowsWithRightPickedAndNoSwitchAction() {
        showWorkspace()
        val rail = compose.onNodeWithTag("workspace-rail-position-row").performScrollTo().getUnclippedBoundsInRoot()
        val overview = compose.onNodeWithTag("workspace-overview-row").getUnclippedBoundsInRoot()
        val minimized = compose.onNodeWithTag("workspace-minimized-row").getUnclippedBoundsInRoot()
        assertTrue("Overview above Rail position", overview.bottom <= rail.top)
        assertTrue("Rail position above Minimized windows", rail.bottom <= minimized.top)
        compose.onNodeWithTag("workspace-rail-position-label").assertExists()
        compose.onNodeWithTag("workspace-rail-position-options").assertExists()
        option(RailPosition.Right).assertIsSelected()
        option(RailPosition.Left).assertIsNotSelected()
        option(RailPosition.Dynamic).assertIsNotSelected()
        compose.onNodeWithTag("$action-row").assertDoesNotExist()
    }

    @Test fun pickingDynamicShowsTheSwitchActionAtDoubleTapRail() {
        val settings = showWorkspace()
        pick(RailPosition.Dynamic)
        assertEquals(RailPosition.Dynamic, settings.railPosition)
        option(RailPosition.Dynamic).assertIsSelected()
        compose.onNodeWithTag("$action-row").assertExists()
        menuButton().assertContentDescriptionEquals("Switch action: Double tap rail. What moves the rail to the other side.")
    }

    @Test fun pickingLeftOrRightHidesTheSwitchActionAndKeepsTheChosenOne() {
        val settings = showWorkspace()
        pick(RailPosition.Dynamic)
        menuButton().performScrollTo()
        pickAction(RailSwitchAction.LongPressSidebar)
        assertEquals(RailSwitchAction.LongPressSidebar, settings.railSwitchAction)
        for (fixed in listOf(RailPosition.Left, RailPosition.Right)) {
            pick(fixed)
            assertEquals(fixed, settings.railPosition)
            compose.onNodeWithTag("$action-row").assertDoesNotExist()
            assertEquals(RailSwitchAction.LongPressSidebar, settings.railSwitchAction)
            pick(RailPosition.Dynamic)
            menuButton().assertContentDescriptionEquals("Switch action: Hold sidebar button. What moves the rail to the other side.")
            menuButton().assertTextEquals("Hold sidebar button")
            openMenu()
            menuOption(RailSwitchAction.LongPressSidebar).assertIsSelected().assertTextEquals("Hold sidebar button").performClick()
        }
    }

    @Test fun theSensorAnswerReachesTheRules() {
        val settings = dynamicSettings()
        val rulesFor = mapOf(RailNative.SENSOR_UNKNOWN to FakeRailRules(), 1 to FakeRailRules(), 0 to FakeRailRules())
        var sensor by mutableStateOf(RailNative.SENSOR_UNKNOWN)
        overlaid { GroupCard { RailPositionSetting(settings, rulesFor.getValue(sensor), sensor) } }
        for (next in listOf(1, 0)) {
            sensor = next
            compose.waitForIdle()
        }
        for ((with, rules) in rulesFor)
            assertTrue("asked with $with: ${rules.askedWithSensor}", rules.askedWithSensor.isNotEmpty() && rules.askedWithSensor.all { it == with })
    }

    @Test fun anActionTheRulesKeepCanBePickedAndSaysNothingMore() {
        val settings = dynamicSettings()
        showRow(settings, FakeRailRules(), shakeSensor = 1)
        openMenu()
        for (a in RailSwitchAction.entries) menuOption(a).assertIsEnabled()
        compose.onNodeWithText(NoMotionSensorNote, useUnmergedTree = true).assertDoesNotExist()
        menuOption(RailSwitchAction.Shake).performClick()
        compose.waitForIdle()
        assertEquals(RailSwitchAction.Shake, settings.railSwitchAction)
        menuButton().assertContentDescriptionEquals("Switch action: Shake. What moves the rail to the other side.")
    }

    @Test fun anActionTheRulesCannotPickIsListedButCannotBePickedAndSaysWhy() {
        val settings = dynamicSettings()
        showRow(settings, FakeRailRules(shown = mapOf(RailSwitchAction.Shake to RailSwitchAction.DoubleTapRail),
            unselectable = mapOf(RailSwitchAction.Shake to RailUnselectable.NoMotionSensor)), shakeSensor = 0)
        openMenu()
        menuOption(RailSwitchAction.DoubleTapRail).assertIsEnabled().assertIsSelected()
        menuOption(RailSwitchAction.LongPressSidebar).assertIsEnabled()
        menuOption(RailSwitchAction.Shake).assertIsNotEnabled()
        compose.onNodeWithText(NoMotionSensorNote, useUnmergedTree = true).assertExists()
        menuOption(RailSwitchAction.Shake).performClick()
        compose.waitForIdle()
        assertEquals(RailSwitchAction.DoubleTapRail, settings.railSwitchAction)
    }

    @Test fun anActionTheRulesShowAsAnotherCanStillBePickedWhenTheyAllowIt() {
        // Whether a choice can be picked is the rules' answer, not read from what they show it as.
        val settings = dynamicSettings()
        showRow(settings, FakeRailRules(shown = mapOf(RailSwitchAction.LongPressSidebar to RailSwitchAction.DoubleTapRail)), shakeSensor = 1)
        openMenu()
        for (a in RailSwitchAction.entries) menuOption(a).assertIsEnabled()
        compose.onNodeWithText(NoMotionSensorNote, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun theButtonShowsWhatTheRulesShowAndTheSavedActionIsKept() {
        val settings = dynamicSettings(saved = RailSwitchAction.Shake)
        val rules = FakeRailRules(shown = mapOf(RailSwitchAction.Shake to RailSwitchAction.DoubleTapRail),
            unselectable = mapOf(RailSwitchAction.Shake to RailUnselectable.NoMotionSensor),
            // The core's answer without a sensor: picking the double tap the saved Shake shows as saves nothing.
            unsavedPicks = setOf(RailSwitchAction.Shake to RailSwitchAction.DoubleTapRail))
        showRow(settings, rules, shakeSensor = 0)
        menuButton().assertContentDescriptionEquals("Switch action: Double tap rail. What moves the rail to the other side.")
        // Picking the action already shown changes nothing, so the saved Shake stays.
        pickAction(RailSwitchAction.DoubleTapRail)
        assertEquals(RailSwitchAction.Shake, settings.railSwitchAction)
        // Another action is a choice, and replaces it.
        pickAction(RailSwitchAction.LongPressSidebar)
        assertEquals(RailSwitchAction.LongPressSidebar, settings.railSwitchAction)
        assertTrue("asked with the sensor: ${rules.askedWithSensor}", rules.askedWithSensor.all { it == 0 })
    }

    @Test fun aPickIsSavedOnlyWhenTheRulesSaySo() {
        val settings = dynamicSettings(saved = RailSwitchAction.DoubleTapRail)
        // Whether a pick is saved is the rules' answer, not read from what the button shows.
        showRow(settings, FakeRailRules(unsavedPicks = setOf(RailSwitchAction.DoubleTapRail to RailSwitchAction.LongPressSidebar)), shakeSensor = 1)
        pickAction(RailSwitchAction.LongPressSidebar)
        assertEquals(RailSwitchAction.DoubleTapRail, settings.railSwitchAction)
        pickAction(RailSwitchAction.Shake)
        assertEquals(RailSwitchAction.Shake, settings.railSwitchAction)
    }

    @Test fun changingThePositionSavesTheSideTheRulesGive() {
        val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("rail-enter", Context.MODE_PRIVATE)).apply {
            saveRailPosition(RailPosition.Left)
            saveRailOnLeft(false)
        }
        val rules = FakeRailRules(entered = true)
        showRow(settings, rules, shakeSensor = 1)
        // The row alone has nothing to scroll.
        option(RailPosition.Dynamic).performClick()
        compose.waitForIdle()
        assertEquals(RailPosition.Dynamic, settings.railPosition)
        assertTrue("the side the core gave is saved", settings.railOnLeft)
        assertEquals(listOf(Triple(RailPosition.Left, RailPosition.Dynamic, false)), rules.entersAsked)
        // Leaving Dynamic asks again, with the side saved now.
        rules.entered = null
        option(RailPosition.Right).performClick()
        compose.waitForIdle()
        assertEquals(RailPosition.Right, settings.railPosition)
        assertTrue(settings.railOnLeft)
        assertEquals(Triple(RailPosition.Dynamic, RailPosition.Right, true), rules.entersAsked.last())
    }
}
