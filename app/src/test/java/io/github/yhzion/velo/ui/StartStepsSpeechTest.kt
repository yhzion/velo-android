package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.DiscoveredServer
import io.github.yhzion.velo.NeedsLogsReason
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ScanWidth
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The start screen's step indicator says the number alone where the card's heading names the step, and the number and
 * the name where the heading says something else (the browser wait, the node starting, a computer opening), so the
 * step's name is said exactly once in every state (#761). Covers every state at the phone's and the unfolded Fold8's
 * width, including the ones the fidelity boards do not draw (NeedsLogs, Failed, and Found without a node name).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class StartStepsSpeechTest(private val width: ScanWidth) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Before fun drawAtTheWidth() = width.apply()

    private val loginPage = "https://login.tailscale.com/a/sample"

    private fun model(
        step: StartStep,
        waitingFor: String? = null,
        found: List<DiscoveredServer> = emptyList(),
        note: FoundNote = FoundNote.None,
        opening: String? = null,
        cantConnect: String? = null,
    ) = StartCardModel(
        step = step, waitingFor = waitingFor, unopened = null, connectedAs = null, cantConnect = cantConnect,
        found = found, note = note, searching = false,
        logIn = {}, reopenLoginPage = {}, tryAgain = {}, searchAgain = {}, connect = {}, getRex = { true },
        opening = opening,
    )

    /** Draws the real start screen for [model], and answers the stops that say something, in tree order. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun draw(model: StartCardModel): List<Pair<AccessibilityNodeInfo, List<String>>> {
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
        return compose.runOnIdle { Speech.focusableNodes(view).filter { it.second.isNotEmpty() } }
    }

    /**
     * Draws the real start screen for [model] and reads, as a screen reader does, the stops in tree order: the steps
     * list says [stepsText] and the stop right after it says [nextText], so the step's name is said once — and nothing
     * is said twice anywhere on the screen.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun assertTheStepNameIsSaidOnce(model: StartCardModel, stepsText: String, nextText: String) {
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
        assertEquals(listOf(nextText), stops[stepsIndex + 1].second)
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

    // The five states whose card heading names the step: the steps say the number alone, and the heading the name.

    @Test fun theLoginCardDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(model(StartStep.LogIn(null)), "Step 1 of 3", "Log in to Tailscale")

    @Test fun theNeedsLogsCardDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(model(StartStep.NeedsLogs), "Step 1 of 3", "Log in to Tailscale")

    @Test fun theLockedOutCardDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(model(StartStep.LockedOut("nodekey:0123456789abcdef")), "Step 1 of 3", "Log in to Tailscale")

    @Test fun theLockedOutCardWithoutAKeyDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(model(StartStep.LockedOut("")), "Step 1 of 3", "Log in to Tailscale")

    @Test fun theFailedCardDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(model(StartStep.Failed("network error")), "Step 1 of 3", "Log in to Tailscale")

    // #788: the first step's cards say "Can't connect" with the reason after 15 seconds; the real cards are drawn, so
    // a card that stops drawing it, or draws its own sentence beside it, fails here.

    @Test fun theNeedsLogsCardSaysTheReasonInPlaceOfItsOwnSentence() {
        val stops = draw(model(StartStep.NeedsLogs, cantConnect = NeedsLogsReason))
        val said = stops.map { it.second }.flatten()
        assertEquals(1, said.count { it == "Can't connect" })
        assertEquals(1, said.count { it == NeedsLogsReason })
        // The card's own sentence is not drawn under the reason: one sentence, not two.
        assertFalse(stops.any { (info, _) -> info.viewIdResourceName == "tailscale-needs-logs-sheet-text" })
    }

    @Test fun theNeedsLogsCardKeepsItsSentenceWhileTheNodeStillHasTime() {
        val stops = draw(model(StartStep.NeedsLogs))
        val said = stops.map { it.second }.flatten()
        assertFalse(said.any { it == "Can't connect" })
        assertEquals(1, said.count { it == NeedsLogsReason })
    }

    @Test fun theStartingCardSaysTheReasonOnceItIsDrawn() {
        val stops = draw(model(StartStep.Starting, cantConnect = "the relay is unreachable"))
        val said = stops.map { it.second }.flatten()
        assertEquals(1, said.count { it == "Can't connect" })
        assertEquals(1, said.count { it == "the relay is unreachable" })
        assertFalse(said.any { it == "Starting Tailscale…" })
    }

    @Test fun thePickerCardWithoutNodeNameDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(
            model(StartStep.Found, found = listOf(DiscoveredServer("studio-mac", "macOS · 100.101.4.20"))),
            "Step 2 of 3",
            "Pick a computer",
        )

    @Test fun theEmptyFoundCardWithoutNodeNameDoesNotRepeatTheStepsIndicator() =
        assertTheStepNameIsSaidOnce(model(StartStep.Found, note = FoundNote.NothingFound), "Step 2 of 3", "Pick a computer")

    // The three states whose heading says something else: the steps say the number and the name.

    @Test fun theStepNameIsSaidWhileTheBrowserWaits() =
        assertTheStepNameIsSaidOnce(
            model(StartStep.LogIn(loginPage), waitingFor = loginPage),
            "Step 1 of 3: Log in to Tailscale",
            "Waiting for the browser…",
        )

    @Test fun theStepNameIsSaidWhileTheNodeStarts() =
        assertTheStepNameIsSaidOnce(model(StartStep.Starting), "Step 1 of 3: Log in to Tailscale", "Starting Tailscale…")

    @Test fun theStepNameIsSaidWhileAComputerOpens() =
        assertTheStepNameIsSaidOnce(
            model(StartStep.Found, opening = "studio-mac"),
            "Step 3 of 3: Use its terminals",
            "Opening studio-mac",
        )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun widths() = ScanWidth.parameters()
    }
}
