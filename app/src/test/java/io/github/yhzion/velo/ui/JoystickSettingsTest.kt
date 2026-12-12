package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Keyboard › Joystick (#792): the repeat delay and the two intervals, each a menu of the settings' choices,
 * the default marked until another is picked, and each pick saved at once. The hold the bar is given from them is the
 * settings' ([io.github.yhzion.velo.SettingsJoystickTest]); this is the page and its menus.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class JoystickSettingsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var settings: Settings

    private fun show() {
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context).also { settings = it.settings } }
            // The page's other groups ask their own rules, which a JVM test answers with its fake beside the bar's.
            CompositionLocalProvider(
                LocalKeyLayoutRules provides FakeKeyLayoutRules(groups = BoardKeyGroups), LocalReorderRules provides FakeReorderRules(),
                LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyFeelRules provides FakeKeyFeelRules(),
                LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
                // The phone's long-press timeout is the view's to say: 1500 ms here, as accessibility's Touch and hold delay
                // can make it. The screen must say it, and not a fixed 400 ms (#792).
                LocalViewConfiguration provides FakeViewConfiguration(LocalViewConfiguration.current, longPressTimeoutMillis = 1_500),
            ) {
                // The sheet's own scroll, as the page is drawn in Settings; the group sits below Typing.
                VeloTheme(UiSize.Medium) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { KeyboardSettings(settings, host.typingSounds, SettingsLevel.KeyBar) } }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theJoystickGroupComesAfterTypingWithItsThreeRowsShowingTheDefaults() {
        show()
        compose.onNodeWithTag("keyboard-joystick-header").performScrollTo()
        // Each row's control says its name and its value, the defaults until one is picked (#792); the delay's default
        // is the phone's own long-press timeout.
        compose.onNodeWithTag("keyboard-joystick-delay-menu").performScrollTo()
            .assertContentDescriptionEquals("Repeat delay: 1500 ms")
        compose.onNodeWithTag("keyboard-joystick-vertical-menu").performScrollTo().assertContentDescriptionEquals("Up and Down: 60 ms")
        compose.onNodeWithTag("keyboard-joystick-horizontal-menu").performScrollTo().assertContentDescriptionEquals("Left and Right: 60 ms")
    }

    @Test fun eachChoiceOfTheDelayIsListedAndAPickSavesItAndSaysIt() {
        show()
        compose.onNodeWithTag("keyboard-joystick-delay-menu").performScrollTo().performClick()
        compose.waitForIdle()
        for (delay in JoystickDelay.entries) {
            val choice = compose.onNodeWithTag("keyboard-joystick-delay-choice-${delay.saved}")
            choice.assertTextEquals(delay.label(1_500))
            if (delay == JoystickDelay.System) choice.assertIsSelected() else choice.assertIsNotSelected()
        }
        compose.onNodeWithTag("keyboard-joystick-delay-choice-long").performClick()
        compose.waitForIdle()
        assertEquals(JoystickDelay.Long, settings.joystickDelay)
        compose.onNodeWithTag("keyboard-joystick-delay-menu").assertContentDescriptionEquals("Repeat delay: 600 ms")
        assertEquals(JoystickTiming(600, 60, 60), settings.joystickTiming(1_500))
    }

    @Test fun theTwoIntervalsAreChosenApart() {
        show()
        // Up and Down has its own menu, with the default marked where nothing was picked yet.
        compose.onNodeWithTag("keyboard-joystick-vertical-menu").performScrollTo().performClick()
        compose.waitForIdle()
        for (interval in JoystickInterval.entries) {
            val choice = compose.onNodeWithTag("keyboard-joystick-vertical-choice-${interval.saved}")
            if (interval == JoystickInterval.Standard) choice.assertIsSelected() else choice.assertIsNotSelected()
        }
        compose.onNodeWithTag("keyboard-joystick-vertical-choice-slowest").performClick()
        compose.waitForIdle()
        assertEquals(JoystickInterval.Slowest, settings.joystickVerticalInterval)
        // Left and Right is another: the pick moved nothing there.
        assertEquals(JoystickInterval.Standard, settings.joystickHorizontalInterval)
        compose.onNodeWithTag("keyboard-joystick-horizontal-menu").assertContentDescriptionEquals("Left and Right: 60 ms")
        compose.onNodeWithTag("keyboard-joystick-vertical-menu").assertContentDescriptionEquals("Up and Down: 200 ms")
        assertEquals(JoystickTiming(1_500, 200, 60), settings.joystickTiming(1_500))
    }
}
