package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Reset Terminal asks before it clears a terminal whose program goes on running (#647). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ResetTerminalDialogTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun cancelSendsNothingAndResetAsksForThePaneOnceThenTheQuestionCloses() {
        var resets = 0
        var dismisses = 0
        compose.setContent {
            VeloTheme {
                ResetTerminalDialog(onDismiss = { dismisses++ }, onReset = { resets++ })
            }
        }
        compose.onNodeWithTag("reset-terminal-title").assertIsDisplayed()
        compose.onNodeWithText(ResetTerminalTitle).assertIsDisplayed()
        compose.onNodeWithText(ResetTerminalText).assertIsDisplayed()
        // A question, not a warning: Cancel has the focus, so a key that confirms by accident does nothing.
        compose.onNodeWithTag("reset-terminal-cancel").assertIsFocused()

        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertEquals(0, resets)
            assertEquals(1, dismisses)
        }

        compose.onNodeWithText(ResetTerminalConfirm).performClick()
        compose.runOnIdle {
            assertEquals(1, resets)
            assertEquals(2, dismisses)
        }
    }
}
