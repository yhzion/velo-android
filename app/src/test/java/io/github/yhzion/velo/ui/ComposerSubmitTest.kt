package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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

/** Send and submit (#797): the composer's action that also presses Return, through the connection to the core. */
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

    /** The dialog in a window [height] high, for the short-window check: the screen's own is `h894dp`. */
    private fun dialogIn(height: Dp) = compose.setContent {
        val state = UiState(status = "connected", server = "studio-mac", session = "session:dev", window = "build", focused = "block:build",
            windows = listOf(WindowInfo("build", layout = LayoutNode(block = "block:build"))))
        val conn = rememberFakeConnection(state)
        val target = remember(conn) { ComposerTarget(conn, "session:dev", "block:build", 1L, "studio-mac · build") }
        val layer = remember { OverlayLayer() }
        VeloTheme(UiSize.Medium) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                OverlayLayerBox(layer, Modifier.height(height).fillMaxWidth()) {
                    ComposerDialog(target, notificationPending = false, isCurrent = { true }, onClose = {})
                }
            }
        }
    }

    /** A node's measured height in dp, whether or not the scroll has it on screen. */
    private fun height(node: SemanticsNodeInteraction): Float =
        node.fetchSemanticsNode().size.height / compose.density.density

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

    /**
     * Send keeps the right half of the row it has always had, so a tap at the old place cannot submit the
     * draft (#797's review).
     */
    @Test fun sendKeepsTheRightHalfOfItsRow() {
        dialog {}
        val cancel = compose.onNodeWithText("Cancel").getBoundsInRoot()
        val send = compose.onNodeWithText("Send").getBoundsInRoot()
        val row = send.right.value - cancel.left.value
        // Half the row each, and Send on the right, exactly as before the action was added.
        assertEquals("Send starts at the row's middle", 0.5f * row, send.left.value - cancel.left.value, 6f)
        assertEquals("Send is half the row", 0.5f * row, send.right.value - send.left.value, 6f)
    }

    /**
     * The action that submits stands in the title's row, above the draft, more than a button's height clear of
     * the buttons' row: a tap where Send has always been, or a little high of it, cannot reach it (#797's
     * second review). In the round-2 layout it was a full-width row 6.8 dp above the row and covered the
     * upper 43 % of the old Send place.
     */
    @Test fun theSubmittingActionStandsAButtonAboveTheSendRow() {
        dialog {}
        val send = compose.onNodeWithText("Send").getBoundsInRoot()
        val submit = compose.onNodeWithText("Send and submit").getBoundsInRoot()
        val field = compose.onNode(hasSetTextAction()).getBoundsInRoot()
        assertTrue("the action is ${send.top.value - submit.bottom.value} dp above Send, not a button's height",
            send.top.value - submit.bottom.value >= 40f)
        assertTrue("the action is above the draft, not just above the buttons", submit.bottom.value <= field.top.value)
    }

    /**
     * In a window 130 dp high — a phone on its side with the keyboard up — the buttons keep their height and the
     * dialog scrolls to them: the round-2 dialog was 188 dp of fixed content and squeezed the last row instead
     * (#797's second review).
     */
    @Test fun theButtonsStayWholeInAShortWindow() {
        dialogIn(130.dp)
        compose.onNodeWithText("Cancel").performScrollTo()
        val cancel = height(compose.onNodeWithText("Cancel"))
        val send = height(compose.onNodeWithText("Send"))
        assertEquals("Cancel and Send are one height", cancel, send, 0.5f)
        assertTrue("Cancel is $cancel dp high in a 130 dp window", cancel >= 40f)
    }

    /** Waits for the send's thread to post its result to main, then runs it. */
    private fun awaitMain() {
        val looper = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (looper.isIdle && System.nanoTime() < end) Thread.sleep(5)
        looper.idle()
    }
}
