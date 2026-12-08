package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.KeyMacro
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.KeyLiftBoost
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.UiSize
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The hosted composition holds to the workspace's own words and sends (#809): a macro key is named
 * by its macro ([LocalMacroKeys], which the app's root provides around the workspace and
 * [KeyBarSurfaceContent] provides around the hosted bar — a legend never draws or speaks the id),
 * a tap on a key goes to the caller's [KeyBarSurfaceState.onKey], and a touch to its `onTouch`.
 */
@RunWith(RobolectricTestRunner::class)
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
}
