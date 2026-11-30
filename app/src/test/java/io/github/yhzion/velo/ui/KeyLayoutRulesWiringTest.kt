package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The key bar's grid is the rules' answer (#379): what [LocalKeyLayoutRules] provides is asked with the saved grid and
 * the one row, again when either changes. The rules themselves are the core's (`zig build test`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeyLayoutRulesWiringTest {
    private val compose = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theGridInUseIsTheProvidedRulesAnswerForTheSavedStrings() {
        val shown = KeyGrid(2, listOf("Esc", "Tab", "Up", null))
        val rules = FakeKeyLayoutRules(shown = shown)
        val settings = Settings(FakePrefs())
        settings.saveKeyBar(listOf("Esc", "Tab", "Up"))
        var grid = KeyGrid.Empty
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides rules) { grid = rememberKeyBarGrid(settings) }
        }
        compose.runOnIdle {
            assertEquals(shown, grid)
            assertEquals(listOf<Pair<String?, List<String>>>(null to listOf("Esc", "Tab", "Up")), rules.gridAsked)
        }

        // An edit saves the grid it gives: the bar asks again with it.
        rules.saves = "Tab,Esc;Up,"
        compose.runOnIdle {
            rules.gridMove(settings.keyBarGrid, settings.keyBar, GridCell(0, 0), GridCell(0, 1))?.let(settings::saveKeyBarGrid)
        }
        compose.runOnIdle {
            assertEquals("Tab,Esc;Up,", rules.gridAsked.last().first)
            assertEquals(listOf("gridMove", null, listOf("Esc", "Tab", "Up"), GridCell(0, 0), GridCell(0, 1)), rules.edits.single())
        }
    }
}
