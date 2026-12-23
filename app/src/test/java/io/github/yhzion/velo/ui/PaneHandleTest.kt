package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a screen reader hears of a pane's handle, which it can tap but not drag (#1299). */
@RunWith(RobolectricTestRunner::class)
class PaneHandleTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theHandleIsNamedForTheMenuThatADoubleTapOpensAndMovesThePaneByAnAction() {
        val done = mutableListOf<String>()
        compose.setContent {
            VeloTheme {
                Box(Modifier.size(200.dp)) {
                    PaneHandle("Pane 1", haptics = false, onTap = { done += "menu" }, onLongPress = { done += "press" }, onMoveToTab = { done += "tab" })
                }
            }
        }
        val said = compose.onNodeWithContentDescription("Pane 1 menu").fetchSemanticsNode().config
        // TalkBack says "Double-tap to" before the label.
        assertEquals("Open menu", said[SemanticsActions.OnClick].label)
        val moves = said.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf("Move Pane to Tab…"), moves.map { it.label })
        compose.runOnIdle {
            said[SemanticsActions.OnClick].action!!()
            moves.single().action()
        }
        assertEquals(listOf("menu", "tab"), done)
        assertEquals(Role.Button, said[SemanticsProperties.Role])
    }
}
