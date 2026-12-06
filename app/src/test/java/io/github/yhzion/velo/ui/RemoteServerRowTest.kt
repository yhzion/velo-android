package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.RemoteServer
import io.github.yhzion.velo.ServerMark
import io.github.yhzion.velo.ServerSeen
import io.github.yhzion.velo.StableRex
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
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
 * Settings › Remotes › Saved (#620): a remote whose Rex server is older than the latest Stable has a third line under
 * its address, a caution dot and both versions, read as one item. A remote not connected says the version its server
 * had when last seen. A row whose server is current, or not known, keeps its look and height. A note under the group
 * says when the latest Stable is read, and that it is not while Velo's automatic update check is off.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RemoteServerRowTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val stable = StableRex("1.0.1", "fd6318a")
    private val remotes = listOf(
        Remote("w", "workstation", "https://rex.example.ts.net"),
        Remote("m", "macbook-pro-rex", "https://macbook-pro-rex.example.ts.net"),
        Remote("f", "fold8", "ssh://u0_a321@z-fold8:8022"),
        Remote("v", "velvet", "https://velvet-rex.example.ts.net"),
    )
    private val servers = mapOf(
        "w" to RemoteServer(ServerSeen("1.0.0-snapshot.2913", "a5d5ccb", 31L, "linux_amd64"), live = true, stable, ServerMark.Older),
        "m" to RemoteServer(ServerSeen("1.0.2-preview.1", "e4ea822", 37L, "darwin_arm64"), live = true, stable, ServerMark.Current),
        "f" to RemoteServer(ServerSeen("1.0.0", "", 31L, "linux_arm64", seenAt = 1L), live = false, stable, ServerMark.Older),
    )

    private fun show(automatic: Boolean = true) {
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                val fake = FakeSettingsHost(context).also { it.saved = remotes }
                object : SettingsHost by fake {
                    override fun remoteServer(remote: Remote) = servers[remote.id]
                    override val checksUpdates = automatic
                    override fun ago(epochMs: Long) = "2 days ago"
                }
            }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun spoken(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single()

    @Test fun onlyAnOlderServerHasAThirdLineWithBothVersionsReadAsOne() {
        show()
        compose.onNodeWithTag("saved-remote-server-workstation", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("saved-remote-server-text-workstation", useUnmergedTree = true).assertTextEquals("Rex 1.0.0-snapshot.2913 · 1.0.1\u00A0available")
        assertEquals("Rex server 1.0.0-snapshot.2913, 1.0.1 available", spoken("saved-remote-server-workstation"))
        compose.onAllNodesWithTag("saved-remote-server-macbook-pro-rex", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag("saved-remote-server-velvet", useUnmergedTree = true).assertCountEquals(0)
        // The dot is the line's, said by its words.
        compose.onNodeWithTag("saved-remote-server-dot-workstation", useUnmergedTree = true).assertExists()
    }

    @Test fun aRemoteNotConnectedSaysTheVersionLastSeen() {
        show()
        compose.onNodeWithTag("saved-remote-server-text-fold8", useUnmergedTree = true).assertTextEquals("Rex 1.0.0 (last seen 2 days ago) · 1.0.1\u00A0available")
        assertEquals("Rex server 1.0.0, last seen 2 days ago, 1.0.1 available", spoken("saved-remote-server-fold8"))
    }

    /** As the mockup: on a narrow phone the line goes on to a second, whole, with the Stable kept in one piece. */
    @Config(qualifiers = "w340dp-h740dp-420dpi")
    @Test fun onANarrowPhoneTheLineWrapsAndIsNotCut() {
        show()
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("saved-remote-server-text-fold8", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val layout = results.single()
        assertEquals(2, layout.lineCount)
        assertFalse(layout.hasVisualOverflow)
        val text = layout.layoutInput.text.text
        assert(text.substring(layout.getLineStart(1), layout.getLineEnd(1)).trim().endsWith("· 1.0.1\u00A0available"))
    }

    @Test fun aRowWithoutTheLineKeepsItsHeight() {
        show()
        val height = { name: String -> compose.onNodeWithTag("saved-remote-row-$name").fetchSemanticsNode().size.height }
        assertEquals(height("velvet"), height("macbook-pro-rex"))
        assert(height("workstation") > height("velvet"))
    }

    @Test fun theNoteSaysWhenTheLatestStableIsRead() {
        show()
        compose.onNodeWithTag("remotes-saved-note").performScrollTo().assertTextEquals(SAVED_NOTE_CHECKING)
    }

    @Test fun theNoteSaysTheListIsNotReadWhileAutomaticChecksAreOff() {
        show(automatic = false)
        compose.onNodeWithTag("remotes-saved-note").performScrollTo().assertTextEquals(SAVED_NOTE_NOT_CHECKING)
    }
}
