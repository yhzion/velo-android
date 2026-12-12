package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every switch the settings' pages draw is found by the search (#918): by the words of its label, and by the line
 * under them, the way the page writes both today. The pages are walked as the person sees them, so a switch added to
 * a page without a place in the search is caught here, not by a list of the search's own entries.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
class SettingsSearchReachTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var session: SettingsSession
    private lateinit var fake: FakeSettingsHost

    /** A switch's line that says what is happening now rather than what the switch does: no search can know it. */
    private val stateLines = setOf("tailscale-node")

    /** The pages there are: each category's top, and each page under one that draws rows of its own. */
    private val pages = SettingsCategory.entries.map { SettingsRoute(it) } + listOf(
        SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device),
        SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey),
        SettingsRoute(SettingsCategory.About, SettingsLevel.Updates),
    )

    @Test fun everySwitchOnEveryPageIsFoundByItsLabelAndByItsLine() {
        compose.setContent {
            val context = LocalContext.current
            fake = remember { FakeSettingsHost(context) }
            session = rememberSettingsSession()
            SettingsShellFrame(fake, fake, UnfoldedWidth, session)
        }
        val missing = mutableListOf<String>()
        var switches = 0
        for (page in pages) {
            compose.runOnIdle { session.go(page) }
            compose.waitForIdle()
            val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).fetchSemanticsNodes()
            for (node in nodes) {
                val row = node.config.getOrNull(SemanticsProperties.TestTag) ?: continue
                if (!row.endsWith("-row")) continue
                val tag = row.removeSuffix("-row")
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                // A row a screen reader says otherwise than it writes (an alert kind's "Activity sound, Work completed")
                // is found by what it says: the label alone names no one switch.
                val said = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                val label = said ?: texts.firstOrNull() ?: continue
                switches++
                // Found when a find goes to the row, or to its page by a name the words hold.
                fun reaches(words: String) = searchSettings(words, fake.settings, fake.saved).any { hit ->
                    hit.route.setting?.let(::rowTagToday) == tag || hit.route.setting == null && hit.title in words
                }
                if (!reaches(label)) missing += "$tag: label \"$label\""
                if (said == null && tag !in stateLines) texts.drop(1).forEach { line -> if (!reaches(line)) missing += "$tag: line \"$line\"" }
            }
        }
        assertTrue("walked too few switches: $switches", switches >= 20)
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
    }
}
