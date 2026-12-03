package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TransferTabDialogTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun aVanishedChoiceIsNotRetargetedToAnotherSessionWithTheSameLabel() {
        val other = SessionInfo("session:b", "Work")
        val choices = mutableStateOf(listOf(SessionInfo("session:a", "Work"), other))
        val moved = mutableListOf<String>()
        compose.setContent { VeloTheme { TransferTabDialog("Live", choices.value, {}, moved::add) } }
        val confirm = compose.onNodeWithText("Move")
        confirm.assertIsNotEnabled()
        compose.onNodeWithText("Work (session:a)").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), moved); choices.value = listOf(other) }
        confirm.assertIsNotEnabled()
        compose.onNodeWithText("Work").performClick()
        confirm.performClick()
        compose.runOnIdle { assertEquals(listOf(other.id), moved) }
    }
}
