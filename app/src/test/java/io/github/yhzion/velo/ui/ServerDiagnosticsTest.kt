package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import io.github.yhzion.velo.RemoteServer
import io.github.yhzion.velo.ServerMark
import io.github.yhzion.velo.ServerSeen
import io.github.yhzion.velo.StableRex
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lines a remote's Details panel opens with (#544, #620): the Rex Server version it runs, the latest Stable, and
 * the server's own API revision. Each is named, says [NOT_KNOWN_YET] for what is not known, and is read by a screen
 * reader as "name, value". A server older than the latest Stable has a caution dot and a note on how to update it on
 * that device; a remote that is not connected says what its server said when it last was, and when.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ServerDiagnosticsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var server: RemoteServer? by mutableStateOf(null)
    private var stable: StableRex? by mutableStateOf(null)

    private fun show() {
        compose.setContent { VeloTheme(UiSize.Medium) { Column { ServerDiagnostics(server, stable, ago = { "2 days ago" }) } } }
        compose.waitForIdle()
    }

    private fun server(version: String, mark: ServerMark, live: Boolean = true, platform: String = "linux_amd64") =
        RemoteServer(ServerSeen(version, "a5d5ccb", 31L, platform, seenAt = 1L), live, STABLE, mark)

    /** What a screen reader says of the lines, by the name each starts with. */
    private fun spoken(): List<String> = listOf("Rex Server version", LATEST_STABLE, "Control API revision").map { label ->
        val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        // The lines clear their children's semantics and speak as one: the node holding the label is the line itself.
        checkNotNull(node.parent?.config?.getOrNull(SemanticsProperties.ContentDescription)).single()
    }

    @Test
    fun aCurrentServerShowsItsVersionTheLatestStableAndItsOwnApiRevision() {
        stable = STABLE
        server = server("1.0.1", ServerMark.Current)
        show()
        assertEquals(listOf("Rex Server version, 1.0.1", "Latest Stable, 1.0.1", "Control API revision, 31"), spoken())
        compose.onAllNodesWithTag("server-older-mark", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag("server-update-note").assertCountEquals(0)
    }

    @Test
    fun aMacsPreviewOnANewerVersionIsNotMarked() {
        stable = STABLE
        server = server("1.0.2-preview.1", ServerMark.Current, platform = "darwin_arm64")
        show()
        assertEquals("Rex Server version, 1.0.2-preview.1", spoken()[0])
        compose.onAllNodesWithTag("server-update-note").assertCountEquals(0)
    }

    @Test
    fun anOlderServerIsMarkedAndSaysHowToUpdateIt() {
        stable = STABLE
        server = server("1.0.0", ServerMark.Older)
        show()
        assertEquals(listOf("Rex Server version, 1.0.0, older than the latest Stable", "Latest Stable, 1.0.1", "Control API revision, 31"), spoken())
        compose.onNodeWithTag("server-older-mark", useUnmergedTree = true).assertExists()
        val note = compose.onNodeWithTag("server-update-note").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("")
        assertEquals("A newer Rex server is out. Update it on that device: Rex install guide.", note)
    }

    @Test
    fun anOlderMacServerIsUpdatedInTheRexApp() {
        stable = STABLE
        server = server("1.0.0-preview.2", ServerMark.Older, platform = "darwin_arm64")
        show()
        val note = compose.onNodeWithTag("server-update-note").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("")
        assertEquals("A newer Rex server is out. This server runs with the Rex app on that Mac: update it there, in " +
            "Rex › Settings › Server › Rex Server. Programs running on it stop when it restarts.", note)
    }

    @Test
    fun aRemoteNotConnectedSaysWhatItsServerSaidWhenLastSeen() {
        stable = STABLE
        server = server("1.0.0", ServerMark.Older, live = false)
        show()
        assertEquals(listOf("Rex Server version, 1.0.0, last seen 2 days ago, older than the latest Stable", "Latest Stable, 1.0.1",
            "Control API revision, 31, last seen 2 days ago"), spoken())
        compose.onNodeWithText("1.0.0 · last seen 2 days ago", useUnmergedTree = true).assertExists()
        val note = compose.onNodeWithTag("server-update-note").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("")
        assertTrue(note, note.startsWith("When this remote was last connected, its server was older than the latest Stable. "))
    }

    @Test
    fun whatIsNotKnownSaysSoAndFollowsTheState() {
        show()
        assertEquals(listOf("Rex Server version, Not known yet", "Latest Stable, Not known yet", "Control API revision, Not known yet"), spoken())
        compose.onAllNodesWithText(NOT_KNOWN_YET, useUnmergedTree = true).fetchSemanticsNodes().also { assertEquals(3, it.size) }
        // A server that has not said its revision; the lines change as the state does.
        stable = STABLE
        server = RemoteServer(ServerSeen("1.0.1"), live = true, stable = STABLE, mark = ServerMark.Current)
        compose.waitForIdle()
        assertEquals(listOf("Rex Server version, 1.0.1", "Latest Stable, 1.0.1", "Control API revision, Not known yet"), spoken())
    }

    private companion object {
        val STABLE = StableRex("1.0.1", "fd6318a")
    }
}
