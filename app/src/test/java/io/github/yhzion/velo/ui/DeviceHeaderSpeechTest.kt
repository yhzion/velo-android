package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The This Device row tells a screen reader the node's state once, in the dot's word, in every
 * state (#134). It reads what an accessibility service gets for the row ([Speech]): the words and
 * states of the row's node and of its descendants in the Compose view's AccessibilityNodeInfo tree.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class DeviceHeaderSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theRowSaysItsNameItsAddressAndTheDotsWordOnce() {
        var device by mutableStateOf(deviceRow(TailnetState.Off, paused = false, nodeName = ""))
        lateinit var view: View
        compose.setContent { view = LocalView.current; CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) { VeloTheme(UiSize.Medium) { DeviceHeader(device, onClick = {}) } } }
        val states = listOf(
            TailnetState.Off, TailnetState.Starting, TailnetState.NeedsLogin("https://login.example/abc"), TailnetState.LoggedOut,
            TailnetState.LockedOut("nodekey:abc"),
            TailnetState.Error("the node is stopped"), TailnetState.Running("", emptyList()),
            TailnetState.Running("velo.tailnet.example", emptyList()), TailnetState.Running("velo.tailnet.example", listOf("192.0.2.40")),
        )
        for (nodeName in listOf("", "velo")) for (state in states) for (paused in listOf(false, true)) {
            device = deviceRow(state, paused, nodeName = nodeName)
            compose.waitForIdle()
            val row = compose.onNodeWithTag("this-device-row").fetchSemanticsNode().id
            val words = compose.runOnIdle { Speech.saidAt(view, row) }
            // One description that says a part twice ("velo, velo") is said twice too (#167).
            assertFalse("$state paused=$paused nodeName=$nodeName: $words", Speech.saysTwice(words))
            val said = words.joinToString(", ")
            val running = state as? TailnetState.Running
            val expected = listOfNotNull("This Device", nodeName.ifEmpty { null }, running?.ips?.firstOrNull(),
                tailnetChip(state, paused).text).joinToString(", ")
            assertEquals("$state paused=$paused nodeName=$nodeName", expected, said)
        }
    }

    @Test fun theRowDisplaysTheConfigurableNodeNameAndUpdatesWhenRenamed() {
        var state by mutableStateOf<TailnetState>(TailnetState.Running("velo.tail12345.ts.net", listOf("192.0.2.40")))
        var nodeName by mutableStateOf("velo")
        compose.setContent { CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) { VeloTheme(UiSize.Medium) { DeviceHeader(deviceRow(state, paused = false, nodeName = nodeName), onClick = {}) } } }
        compose.onNodeWithTag("this-device-name", useUnmergedTree = true).assertTextEquals("velo")

        nodeName = "my-velvet"
        state = TailnetState.Starting
        compose.waitForIdle()
        compose.onNodeWithTag("this-device-name", useUnmergedTree = true).assertTextEquals("my-velvet")

        state = TailnetState.Running("my-velvet.tail12345.ts.net", listOf("192.0.2.40"))
        compose.waitForIdle()
        compose.onNodeWithTag("this-device-name", useUnmergedTree = true).assertTextEquals("my-velvet")
    }
}
