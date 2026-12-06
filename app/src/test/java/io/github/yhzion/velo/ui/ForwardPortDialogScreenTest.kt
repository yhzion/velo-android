package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Forward Port dialog over a real [io.github.yhzion.velo.HostConnection], whose core answers what [ShadowVeloCore.ports] says. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ForwardPortDialogScreenTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Each link the dialog handed its host, and whether it was typed rather than picked. */
    private val chosen = mutableListOf<Pair<LoopbackLink, Boolean>>()
    private var dismissed = 0
    /** Whether the pane, its session and the link are still the picker's; what the host is asked before any work. */
    private var current = true

    @After fun noPortsAnswerRemains() {
        ShadowVeloCore.ports = null
    }

    /** Opens the dialog for a pane while the core answers [ports] to its question. */
    private fun open(ports: String?) {
        ShadowVeloCore.ports = ports
        compose.setContent {
            val conn = rememberFakeConnection(UiState(status = "connected"))
            VeloTheme {
                ForwardPortDialog(ForwardTarget(0, "session:a", "block:one"), ports = conn::panePorts, current = { current },
                    onDismiss = { dismissed++ }, onForward = { port, typed -> chosen += port to typed })
            }
        }
    }

    /** Runs what the connection's worker posts to main, until [text] is on screen. */
    private fun awaitText(text: String) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun confirm() = compose.onNodeWithTag("forward-port-confirm")
    private fun field() = compose.onNode(hasSetTextAction())

    @Test fun eachEndpointTheCoreListedIsARowThatHandsItsOwnLinkToTheHost() {
        open(
            """{"status":"ok","total":3,"ports":[{"port":8765,"address":"127.0.0.1","target":"127.0.0.1","process":"python3"},""" +
                """{"port":5173,"address":"0.0.0.0","target":"127.0.0.1","process":"vite"},{"port":5173,"address":"::1","target":"::1","process":"vite"}]}""",
        )
        awaitText("8765")
        // The program is the row's second line, with the bind after it where that is not 127.0.0.1.
        compose.onNodeWithTag("forward-port-row-127.0.0.1-8765").performScrollTo()
        compose.onNodeWithText("python3").assertExists()
        compose.onNodeWithText("vite · 0.0.0.0").assertExists()
        compose.onNodeWithText("vite · ::1").assertExists()
        compose.onNodeWithText(NoListeningPortText).assertDoesNotExist()
        compose.onNodeWithText(portsCut(3, 3)).assertDoesNotExist()
        // One port number on two addresses is two rows, and each hands the endpoint it names.
        compose.onNodeWithTag("forward-port-row-::1-5173").performScrollTo().performClick()
        compose.onNodeWithTag("forward-port-row-127.0.0.1-5173").performClick()
        compose.onNodeWithTag("forward-port-row-127.0.0.1-8765").performClick()
        assertEquals(
            listOf("http://[::1]:5173", "http://127.0.0.1:5173", "http://127.0.0.1:8765").map { it to false },
            chosen.map { it.first.url to it.second },
        )
        assertEquals(0, dismissed)
    }

    @Test fun aPaneWithNoListenerSaysSoAndItsFieldTakesAPort() {
        open("""{"status":"ok","total":0,"ports":[],"processes":[]}""")
        awaitText(NoListeningPortText)
        confirm().assertIsNotEnabled()
        field().performTextInput("0")
        confirm().assertIsNotEnabled()
        compose.onNodeWithText(PortRangeText).assertExists()
        // What is typed or pasted stays as it came: a number that is no port is never cut down to one.
        field().performTextReplacement("655359")
        field().assert(hasText("655359"))
        confirm().assertIsNotEnabled()
        compose.onNodeWithText(PortRangeText).assertExists()
        field().performTextReplacement("9o000")
        field().assert(hasText("9o000"))
        confirm().assertIsNotEnabled()
        // The whole string, trimmed, names the port.
        field().performTextReplacement(" 8765 ")
        field().assert(hasText(" 8765 "))
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf("http://localhost:8765" to true), chosen.map { it.first.url to it.second })
    }

    @Test fun partialInventoryWithAnApparentlyUsableListenerOffersOnlyManualEntry() {
        open("""{"status":"partial","total":1,"ports":[{"port":8765,"address":"0.0.0.0","target":"127.0.0.1","process":"python3"}]}""")
        awaitText(PortsPartialText)
        compose.onNodeWithTag("forward-port-row-127.0.0.1-8765").assertDoesNotExist()
        confirm().assertIsNotEnabled()
        field().performTextInput("8765")
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf(portLink(8765) to true), chosen)
    }

    @Test fun completeInventoryWithALocalDisplayLimitKeepsTheRowsAndManualEntry() {
        val rows = (3000..3007).joinToString(",") { """{"port":$it,"address":"127.0.0.1","target":"127.0.0.1"}""" }
        open("""{"status":"ok","total":53,"ports":[$rows]}""")
        awaitText(portsCut(8, 53))
        compose.onNodeWithTag("forward-port-row-127.0.0.1-3007").performScrollTo().assertIsDisplayed()
        // The way to a port that is not listed stays: the field.
        field().performScrollTo().performTextInput("9000")
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf("http://localhost:9000" to true), chosen.map { it.first.url to it.second })
    }

    @Test fun aPaneTheServerNoLongerKnowsDismissesThePicker() {
        open("""{"status":"error","code":"not_found","message":"block not found: block:one"}""")
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); dismissed == 1 }
        assertEquals(emptyList<Pair<LoopbackLink, Boolean>>(), chosen)
    }

    @Test fun aRemoteThatDidNotAnswerIsSaidAndNoPortIsInvented() {
        open(null)
        awaitText("The remote did not answer.")
        compose.onNodeWithText(NoListeningPortText).assertDoesNotExist()
        confirm().assertIsNotEnabled()
        compose.onNodeWithTag("forward-port-cancel").performClick()
        assertEquals(emptyList<Pair<String, Boolean>>(), chosen.map { it.first.url to it.second })
        assertEquals(1, dismissed)
    }

    @Test fun aPickerWhosePaneSessionOrLinkWentClosesWithoutAsking() {
        current = false
        open("""{"status":"ok","total":1,"ports":[{"port":8765,"address":"127.0.0.1","target":"127.0.0.1","process":"python3"}]}""")
        compose.waitForIdle()
        assertEquals(1, dismissed)
        // The picker did not ask the remote for its ports, so no row came.
        repeat(3) { shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle() }
        compose.onAllNodesWithText("8765").fetchSemanticsNodes(atLeastOneRootRequired = false).also { assertEquals(0, it.size) }
        assertEquals(emptyList<Pair<String, Boolean>>(), chosen.map { it.first.url to it.second })
    }
}
