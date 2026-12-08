package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.DiscoveredServer
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The start screen's step indicator says only which step the user is on ("Step 1 of 3") so the card heading beside it
 * names the step once (#761). Covers every state where the steps list is followed directly by a card whose heading
 * names that step, including the states the fidelity boards do not draw (NeedsLogs, Failed, and Found without a node
 * name).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class StartStepsSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun model(
        step: StartStep,
        found: List<DiscoveredServer> = emptyList(),
        note: FoundNote = FoundNote.None,
    ) = StartCardModel(
        step = step, waitingFor = null, unopened = null, connectedAs = null,
        found = found, note = note, searching = false,
        logIn = {}, reopenLoginPage = {}, tryAgain = {}, searchAgain = {}, connect = {}, getRex = { true },
    )

    @OptIn(ExperimentalComposeUiApi::class)
    private fun assertNoStepNameRepeat(model: StartCardModel, stepsText: String, headingText: String) {
        lateinit var view: View
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                view = LocalView.current
                Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    VeloTheme(size = UiSize.Medium) {
                        StartScreenBody(model, onAddByQr = {}, onSettings = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        val stops = compose.runOnIdle { Speech.focusableNodes(view).filter { it.second.isNotEmpty() } }
        val stepsIndex = stops.indexOfFirst { it.first.viewIdResourceName == "start-steps" }
        assertTrue("start-steps stop must be present", stepsIndex >= 0)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, stops[stepsIndex].first.liveRegion)
        assertEquals(listOf(stepsText), stops[stepsIndex].second)
        assertTrue("a stop follows start-steps", stepsIndex + 1 < stops.size)
        assertEquals(listOf(headingText), stops[stepsIndex + 1].second)
        for ((info, parts) in stops) {
            assertFalse("${info.viewIdResourceName} said twice: $parts", Speech.saysTwice(parts))
        }
        for ((a, b) in stops.zipWithNext()) {
            assertFalse(
                "repeated between ${a.first.viewIdResourceName}(${a.second}) and ${b.first.viewIdResourceName}(${b.second})",
                Speech.repeatsNeighbour(a.second, b.second),
            )
        }
    }

    @Test fun theLoginCardDoesNotRepeatTheStepsIndicator() =
        assertNoStepNameRepeat(model(StartStep.LogIn(null)), "Step 1 of 3", "Log in to Tailscale")

    @Test fun theNeedsLogsCardDoesNotRepeatTheStepsIndicator() =
        assertNoStepNameRepeat(model(StartStep.NeedsLogs), "Step 1 of 3", "Log in to Tailscale")

    @Test fun theFailedCardDoesNotRepeatTheStepsIndicator() =
        assertNoStepNameRepeat(model(StartStep.Failed("network error")), "Step 1 of 3", "Log in to Tailscale")

    @Test fun thePickerCardWithoutNodeNameDoesNotRepeatTheStepsIndicator() =
        assertNoStepNameRepeat(
            model(StartStep.Found, found = listOf(DiscoveredServer("studio-mac", "macOS · 100.101.4.20"))),
            "Step 2 of 3",
            "Pick a computer",
        )

    @Test fun theEmptyFoundCardWithoutNodeNameDoesNotRepeatTheStepsIndicator() =
        assertNoStepNameRepeat(model(StartStep.Found, note = FoundNote.NothingFound), "Step 2 of 3", "Pick a computer")
}
