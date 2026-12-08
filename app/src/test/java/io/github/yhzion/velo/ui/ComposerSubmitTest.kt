package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Send and submit (#797): the composer's action beside Send, through the connection to the core. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ComposerSubmitTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Before fun noSendFromAnEarlierTest() { ShadowVeloCore.composerSends.clear() }

    /** The Compose dialog of a pane, over a backdrop; the fake core never changes the pane, so the draft stays current. */
    private fun dialog(onClose: () -> Unit) = compose.setContent {
        val state = UiState(status = "connected", server = "studio-mac", session = "session:dev", window = "build", focused = "block:build",
            windows = listOf(WindowInfo("build", layout = LayoutNode(block = "block:build"))))
        val conn = rememberFakeConnection(state)
        val target = remember(conn) { ComposerTarget(conn, "session:dev", "block:build", 1L, "studio-mac · build") }
        val layer = remember { OverlayLayer() }
        VeloTheme(UiSize.Medium) {
            OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                ComposerDialog(target, notificationPending = false, isCurrent = { true }, onClose = onClose)
            }
        }
    }

    @Test fun sendAndSubmitHandsTheCoreTheDraftWithReturnAfterItAndTheDialogClosesAsAfterSend() {
        var closes = 0
        dialog { closes++ }
        compose.onNode(hasSetTextAction()).performTextInput("echo hello")
        compose.onNodeWithText("Send and submit").performClick()
        awaitMain()
        compose.waitForIdle()
        // The one send the core was asked for: the draft's text, with Return after it.
        val send = ShadowVeloCore.composerSends.single()
        assertEquals("block:build", send.block)
        assertEquals("echo hello", send.text)
        assertTrue(send.submit)
        // Confirmed: "Sent" takes the send buttons' place, as after Send, and the dialog then closes by itself.
        compose.onNodeWithText("Sent").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(SENT_SHOWN_MS)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SENT_SHOWN_MS))
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, closes) }
        assertEquals(1, ShadowVeloCore.composerSends.size)
    }

    @Test fun sendStillHandsTheCoreTheDraftWithNoReturnAfterIt() {
        dialog {}
        compose.onNode(hasSetTextAction()).performTextInput("echo hello")
        compose.onNodeWithText("Send").performClick()
        awaitMain()
        compose.waitForIdle()
        val send = ShadowVeloCore.composerSends.single()
        assertEquals("echo hello", send.text)
        assertFalse(send.submit)
    }

    /** Waits for the send's thread to post its result to main, then runs it. */
    private fun awaitMain() {
        val looper = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (looper.isIdle && System.nanoTime() < end) Thread.sleep(5)
        looper.idle()
    }
}
