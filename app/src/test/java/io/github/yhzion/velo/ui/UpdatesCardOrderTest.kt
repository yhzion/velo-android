package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.updates.AppRelease
import io.github.yhzion.velo.updates.ChangeKind
import io.github.yhzion.velo.updates.ChangeSection
import io.github.yhzion.velo.updates.UpdateChannel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › About › Updates (#892): on the real page, a long What's new is collapsed under the card's
 * title, its control ends before Download update starts, and both are on screen — the order that makes
 * the update reachable without scrolling the whole changelog.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class UpdatesCardOrderTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun longRelease() = AppRelease(
        tag = "v2.35.0", versionCode = Long.MAX_VALUE / 2, channel = UpdateChannel.Stable,
        apkUrl = "https://example.invalid/velo.apk", sha256 = "", notesUrl = "https://github.com/yhzion/velo-android/releases",
        changes = listOf(
            ChangeSection(ChangeKind.Added, (1..6).map { "An added change number $it." }),
            ChangeSection(ChangeKind.Fixed, (1..3).map { "A fixed change number $it." }),
        ),
    )

    @Test fun theCollapsedListEndsAboveTheDownloadButton() {
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context).apply { releases = listOf(longRelease()) } }
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalTypingFeelRules provides FakeTypingFeelRules(),
                    LocalKeyLayoutRules provides host.keyLayoutRules,
                    LocalReorderRules provides FakeReorderRules(),
                ) {
                    OverlayLayerBox(OverlayLayer(), Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.About, SettingsLevel.Updates))
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("download-update-button").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("whats-new-show-all").fetchSemanticsNodes().isNotEmpty() }

        val list = compose.onNodeWithTag("whats-new-show-all").getUnclippedBoundsInRoot()
        val button = compose.onNodeWithTag("download-update-button").getUnclippedBoundsInRoot()
        assertTrue("the list's control ends at ${list.bottom}, the button starts at ${button.top}", list.bottom <= button.top)
        compose.onNodeWithTag("whats-new-show-all").assertIsDisplayed()
        compose.onNodeWithTag("download-update-button").assertIsDisplayed()
    }
}
