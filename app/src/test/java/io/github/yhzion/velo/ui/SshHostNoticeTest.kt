package io.github.yhzion.velo.ui

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.FakeKeys
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.FakeSealer
import io.github.yhzion.velo.SshPool
import io.github.yhzion.velo.SshQuestion
import io.github.yhzion.velo.SshQuestions
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SshHostNoticeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun copyAndHideAreLocalActionsNotLoginAnswers() {
        val pool = object : SshPool {
            override fun questions(): String? = null
            override fun answer(id: Long, answer: String, ok: Boolean): Boolean = error("notice sent an answer")
            override fun installKeyForLogin(target: String, loginId: Long, publicLine: String, timeoutMs: Int): Int = error("notice installed a key")
        }
        val questions = SshQuestions(pool, SshSecrets(FakePrefs(), FakeSealer(), FakeKeys()))
        val message = "Approve on your other device:\nhttps://example.org/approve"
        questions.handle(listOf(SshQuestion(1, "notice", "ssh://alice@studio", message)))
        compose.setContent { VeloTheme(size = UiSize.Medium) { SshQuestionDialog(questions) } }
        compose.onNodeWithText("alice@studio").assertExists()
        compose.onNodeWithText(message).assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Log in").assertDoesNotExist()
        compose.onNodeWithText("Copy message").performClick()
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        assertEquals(message, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        compose.onNodeWithText("Hide").performClick()
        compose.onNodeWithText(message).assertDoesNotExist()
    }
}
