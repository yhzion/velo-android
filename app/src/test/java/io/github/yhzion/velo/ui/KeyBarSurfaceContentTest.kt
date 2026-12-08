package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import io.github.yhzion.velo.KeyMacro
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.KeyLiftBoost
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloPalettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The hosted composition holds to the workspace's own words and sends (#809): a macro key is named
 * by its macro ([LocalMacroKeys], which the app's root provides around the workspace and
 * [KeyBarSurfaceContent] provides around the hosted bar — a legend never draws or speaks the id),
 * a tap on a key goes to the caller's [KeyBarSurfaceState.onKey], and a touch to its `onTouch`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarSurfaceContentTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun show(vararg keys: String, macros: List<KeyMacro> = emptyList()): KeyBarSurfaceState {
        val state = KeyBarSurfaceState()
        state.keys = keys.toList()
        state.macros = macros
        // The rules a JVM test can ask, and no boost: the core's own answers and the phone's
        // boost are not on the host.
        state.boost = KeyLiftBoost.None
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides FakeKeyLayoutRules(groups = BoardKeyGroups)) {
                KeyBarSurfaceContent(state)
            }
        }
        compose.waitForIdle()
        return state
    }

    @Test
    fun aMacroKeyIsNamedByItsMacroNotByItsId() {
        show("Macro.m1", "Esc", macros = listOf(KeyMacro("Macro.m1", "Deploy", "echo hi")))
        compose.onNodeWithContentDescription("Deploy").assertExists()
        compose.onNodeWithContentDescription("Macro.m1").assertDoesNotExist()
    }

    @Test
    fun aTapAndATouchGoToTheCallersOwnCallbacks() {
        val state = show("Esc")
        val touched = mutableListOf<Pair<String, KeyTouch>>()
        val sent = mutableListOf<String>()
        state.onTouch = { key, touch -> touched += key to touch }
        state.onKey = { key, _ -> sent += key }
        compose.onNodeWithTag(keyTestTag("Esc"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Esc" to KeyTouch.Down, "Esc" to KeyTouch.Up), touched)
        assertEquals(listOf("Esc"), sent)
    }

    @Test
    fun theHostedBarsFocusDrawsNoRing() {
        // The hosted bar's own window may take the keyboard's first focus target when the input
        // leaves touch mode; its ring would then stand beside the window's shadow ring, so the
        // hosted caps draw none and only the shadow's is seen (#809, P2-5).
        val state = KeyBarSurfaceState()
        state.keys = listOf("Esc", "Backspace")
        state.boost = KeyLiftBoost.None
        lateinit var inputMode: androidx.compose.ui.input.InputModeManager
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides FakeKeyLayoutRules(groups = BoardKeyGroups)) {
                inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
                KeyBarSurfaceContent(state)
            }
        }
        compose.waitForIdle()
        // A hardware keyboard's Tab moves the focus: the caps take it only out of touch mode.
        compose.runOnIdle { inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
        compose.onNodeWithTag(keyTestTag("Backspace"), useUnmergedTree = true).onParent()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val image = compose.onNodeWithTag(keyTestTag("Backspace"), useUnmergedTree = true).captureToImage().toPixelMap()
        val accent = VeloPalettes.dark.chrome.accent
        val ringed = (0 until image.height).any { y -> (0 until image.width).any { x -> image[x, y] == accent } }
        assertTrue("the hosted cap draws no ring with the focus", !ringed)
    }
}
