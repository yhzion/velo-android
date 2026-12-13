package io.github.yhzion.velo.ui

import android.app.Application
import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Try your key feel bar sends nothing to the terminal (#402). The settings are opened over a workspace whose pane takes the
 * keys: a key of the workspace's bar reaches the core ([ShadowVeloCore.keys] keeps it), which shows that a key sent
 * here is seen; then every key of the Try your key feel bar is tapped, held and clicked as a screen reader clicks, and the core
 * gets none of them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TryItSendsNothingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private var settingsOpen by mutableStateOf(false)
    private lateinit var host: FakeSettingsHost

    private val state = UiState(status = "connected", server = "velo", session = "s", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))), window = "w1")

    @Before fun forget() = ShadowVeloCore.keys.clear()

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.keys.clear()
    }

    private fun show() {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        // The app's own active connection, over the shadow core: only its focused pane takes the keys.
        app.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(app.active)
        c.publish(state)
        compose.setContent {
            val view: View = LocalView.current
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context).also { host = it } }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
                LocalTypingFeelRules provides BoardTypingRules,
            ) { VeloTheme(UiSize.Medium) {
                Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = settingsOpen, onSettings = {}, onTailscale = {})
                if (settingsOpen) OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                    Box(Modifier.fillMaxSize()) { SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel)) }
                }
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    @Test fun everyTryKeyTappedHeldAndClickedReachesNoPane() {
        show()
        // The workspace's own Tab reaches the pane: a key sent from this screen is kept here.
        compose.onNodeWithTag(keyTestTag("Tab"), useUnmergedTree = true).performTouchInput { down(center); up() }
        compose.waitForIdle()
        assertTrue("the workspace's key reached the core: ${ShadowVeloCore.keys}", ShadowVeloCore.keys.any { it.second == KeyEvent.KEYCODE_TAB })
        ShadowVeloCore.keys.clear()

        settingsOpen = true
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-try-hint", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        for (key in TryKeys) {
            compose.onNodeWithTag(keyTestTag(key, "keyboard-try"), useUnmergedTree = true).performTouchInput { down(center); up() }
            compose.waitForIdle()
        }
        // A hold past the long press and many repeats.
        for (key in listOf("Up", "Backspace")) {
            compose.mainClock.autoAdvance = false
            compose.onNodeWithTag(keyTestTag(key, "keyboard-try"), useUnmergedTree = true).performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag(keyTestTag(key, "keyboard-try"), useUnmergedTree = true).performTouchInput { up() }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
        }
        // Ctrl tapped, then a key that would take an armed Ctrl. The core is not loaded here and no modifier rules are
        // given, so whether Ctrl arms is not what this checks: neither key may reach the pane.
        for (key in listOf("Ctrl", "Enter")) compose.onNodeWithContentDescription(tryKeyName(key)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        // The taps that answer a change press the bar's Tab on their own: a feel, a loudness, a sense switched off and on.
        for (pick in listOf("keyboard-feel-water", "keyboard-haptics-row", "keyboard-haptics-row")) {
            compose.onNodeWithTag(pick, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription("Loud").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertEquals("water", host.settings.keySound)
        assertEquals("loud", host.settings.keySoundVolume)
        assertEquals(emptyList<Triple<String, Int, Int>>(), ShadowVeloCore.keys.toList())
    }
}
