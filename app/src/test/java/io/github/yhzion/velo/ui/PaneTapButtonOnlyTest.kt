package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Keyboard › Typing › Open keyboard from its button only (#654). Off, a tap on the pane that takes the keys
 * opens the keyboard, as before. On, a tap on a pane selects it and never shows the keyboard, also on the pane that
 * takes the keys already; the rail's Keyboard button still opens it. The switch sits under the session connection switch, off until
 * it is turned on.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneTapButtonOnlyTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private lateinit var input: TerminalInputView

    // Two panes side by side; the first takes the keys.
    private val state = UiState(status = "connected", server = "velo", session = "s", focused = "a", window = "w1",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))))

    @Before fun forget() = ShadowVeloCore.commands.clear()

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.commands.clear()
    }

    /** The workspace with the switch [buttonOnly], its keyboard's view in the window as the app's is. */
    private fun workspace(buttonOnly: Boolean) {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveKeyboardButtonOnly(buttonOnly)
        app.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(app.active)
        c.publish(state)
        compose.setContent {
            val context = LocalContext.current
            val view = remember { TerminalInputView(context).also { input = it } }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
                LocalModifierLockRules provides FakeModifierLockRules(),
            ) { VeloTheme(UiSize.Medium) {
                Box {
                    AndroidView({ view }, Modifier.size(1.dp))
                    Workspace(app, c, view, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        // Robolectric lays out the SurfaceViews without delivering the native surface callback.
        compose.runOnIdle {
            (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().forEach {
                it.surfaceChanged(it.holder, android.graphics.PixelFormat.OPAQUE, it.width, it.height)
            }
        }
    }

    private fun keyboardUp(): Boolean = compose.runOnIdle {
        shadowOf(input.context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible
    }

    private fun tapPane(number: Int) {
        compose.onNodeWithTag("pane-$number").performTouchInput { click() }
        compose.waitForIdle()
    }

    /** Each pane the workspace asked the core to focus. */
    private fun focusOps() = ShadowVeloCore.commands.filter { "\"op\":\"focus\"" in it }.map { it.substringAfter("\"block\":\"").substringBefore('"') }

    @Test fun withTheSwitchOffATapOnThePaneThatTakesTheKeysOpensTheKeyboard() {
        workspace(buttonOnly = false)
        assertFalse(keyboardUp())
        tapPane(1)
        assertTrue(keyboardUp())
    }

    @Test fun withTheSwitchOnATapOnlySelectsThePaneAndTheKeyboardButtonOpensTheKeyboard() {
        workspace(buttonOnly = true)
        // The other pane is selected, and the keyboard stays down.
        tapPane(2)
        assertEquals(listOf("b"), focusOps())
        assertFalse(keyboardUp())
        // The pane that takes the keys, tapped twice: it takes the keys, and the keyboard still stays down.
        tapPane(1)
        tapPane(1)
        assertFalse(keyboardUp())
        compose.runOnIdle { assertTrue("the keys go to the pane", input.hasFocus()) }
        compose.onNodeWithTag("rail-keyboard").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertTrue(keyboardUp())
    }

    @Test fun theSwitchSitsUnderKeepKeyboardOpenAndIsOffUntilTurnedOn() {
        val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("button-only", Context.MODE_PRIVATE))
        compose.setContent {
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalReorderRules provides FakeReorderRules(), LocalTypingFeelRules provides FakeTypingFeelRules(),
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
                LocalModifierLockRules provides FakeModifierLockRules(),
            ) {
                VeloTheme(UiSize.Medium) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        KeyboardSettings(settings, RecordingTypingSounds(AudioManager.RINGER_MODE_NORMAL))
                    }
                }
            }
        }
        compose.waitForIdle()
        fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
        node("keyboard-button-only-row").performScrollTo().assertIsOff()
        node("keyboard-button-only-label").assertTextEquals("Open keyboard from its button only")
        node("keyboard-button-only-caption").assertTextEquals("A tap on a pane only selects it.")
        // Key feel & sounds, the row after it, in sight too: a row the page has not reached yet is not placed.
        node("keyboard-key-feel-nav-row").performScrollTo()
        val keep = node("keyboard-keep-open-row").getBoundsInRoot()
        val row = node("keyboard-button-only-row").getBoundsInRoot()
        val feel = node("keyboard-key-feel-nav-row").getBoundsInRoot()
        assertTrue("under the session connection switch: $keep, $row", row.top > keep.top)
        assertTrue("over Key feel & sounds: $row, $feel", row.top < feel.top)
        node("keyboard-button-only-row").performClick()
        compose.waitForIdle()
        node("keyboard-button-only-row").assertIsOn()
        assertTrue(settings.keyboardButtonOnly)
        // Saved: a later start reads it on.
        assertTrue(Settings(RuntimeEnvironment.getApplication().getSharedPreferences("button-only", Context.MODE_PRIVATE)).keyboardButtonOnly)
    }
}
