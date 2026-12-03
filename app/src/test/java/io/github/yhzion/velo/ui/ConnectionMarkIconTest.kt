package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.R
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The connection mark draws the active remote's chosen icon (#325, RailMark board): the icon as is while connected,
 * at [ConnectingAlpha] while it connects, and with a slash from (3,3) to (21,21) when down, the icon's lines cut
 * away 1.5 on each side of it so that the ground shows through. The capsule over paused panes draws the same mark;
 * the overview's remote name cell draws the chosen icon with no slash. The rules are fixed answers
 * ([FakeRemoteIconRules]): the core's own tests hold what a saved value means.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ConnectionMarkIconTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Every id of the set reads as itself; anything else (none chosen) is the laptop, as the core says. */
    private val iconRules = FakeRemoteIconRules(parsed = FakeRemoteIconRules.DesignIcons.associate { it.id to it.id })

    private val up = connectionMark("connected", removed = false)
    private val busy = connectionMark("reconnecting", removed = false)
    private val down = connectionMark("error", removed = false)

    /** The ink, and a ground no part of the mark is painted in: where the ground shows, the mark is transparent. */
    private val ink = Color.White
    private val ground = Color(0xFFFF0000)
    /** Large enough that a point of the 24 grid falls well inside a stroke or well outside one. */
    private val big = 96.dp

    private var slot by mutableStateOf<@Composable () -> Unit>({})

    private var conn: HostConnection? = null
    private var app: AppController? = null

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides iconRules) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.background(ground).padding(8.dp)) { Box(Modifier.testTag("slot")) { slot() } }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun drawn(content: @Composable () -> Unit): PixelMap {
        slot = content
        compose.waitForIdle()
        return compose.onNodeWithTag("slot", useUnmergedTree = true).captureToImage().toPixelMap()
    }

    private fun reference(@androidx.annotation.DrawableRes icon: Int, size: Dp = big): PixelMap =
        drawn { Icon(painterResource(icon), null, Modifier.size(size), tint = ink) }

    private fun PixelMap.argb() = IntArray(width * height) { this[it % width, it / width].toArgb() }

    /** The pixel at ([x], [y]) of the icon's 24 grid. */
    private fun PixelMap.at(x: Float, y: Float): Color = this[(x / 24f * width).toInt(), (y / 24f * height).toInt()]

    private fun assertColour(what: String, want: Color, got: Color, within: Float = 0.02f) = assertTrue("$what: want $want, got $got",
        kotlin.math.abs(want.red - got.red) <= within && kotlin.math.abs(want.green - got.green) <= within &&
            kotlin.math.abs(want.blue - got.blue) <= within)

    @Test fun theMarkDrawsTheChosenIcon() {
        show()
        val server = reference(R.drawable.ic_remote_server)
        val mark = drawn { ConnectionMarkIcon(up, "server", ink = ink, size = big) }
        assertArrayEquals("connected, the mark is the server icon as is", server.argb(), mark.argb())
        assertTrue("the mark asks the rules about the remote's value", "server" to false in iconRules.asked)
        val globe = drawn { ConnectionMarkIcon(up, "globe", ink = ink, size = big) }
        assertArrayEquals(reference(R.drawable.ic_remote_globe).argb(), globe.argb())
    }

    @Test fun aRemoteWithNoIconChosenDrawsTheLaptop() {
        show()
        val laptop = reference(R.drawable.ic_remote_laptop)
        assertArrayEquals(laptop.argb(), drawn { ConnectionMarkIcon(up, "", ink = ink, size = big) }.argb())
        assertTrue("" to false in iconRules.asked)
    }

    @Test fun connectingDimsTheIconTo45Percent() {
        show()
        // The middle of the laptop's base line, a stroke 1.8 wide at y 18.5.
        val solid = drawn { ConnectionMarkIcon(up, "laptop", ink = ink, size = big) }.at(12f, 18.5f)
        assertColour("connected", ink, solid)
        val dim = drawn { ConnectionMarkIcon(busy, "laptop", ink = ink, size = big) }.at(12f, 18.5f)
        // White at 45% over the red ground.
        assertColour("connecting", Color(1f, ConnectingAlpha, ConnectingAlpha), dim)
        // Not cut: the dimmed icon has no slash.
        assertColour("connecting, no slash", ground, drawn { ConnectionMarkIcon(busy, "laptop", ink = ink, size = big) }.at(12f, 12f))
    }

    @Test fun downCutsTheIconAroundTheSlash() {
        show()
        val whole = drawn { ConnectionMarkIcon(up, "laptop", ink = ink, size = big) }
        val cut = drawn { ConnectionMarkIcon(down, "laptop", ink = ink, size = big) }
        // The base line where the band crosses it: 1.75 from the slash's middle, inside the band (2.4), clear of the slash (0.9).
        assertColour("connected, the base line is there", ink, whole.at(21f, 18.5f))
        assertColour("down, the band shows the ground through the base line", ground, cut.at(21f, 18.5f))
        // The slash itself, in the empty screen of the laptop.
        assertColour("connected, the screen is empty", ground, whole.at(12f, 12f))
        assertColour("down, the slash is the ink", ink, cut.at(12f, 12f))
        // Away from the band the icon is untouched: the screen's top edge 2.8 from the slash's middle, just outside the band.
        assertColour("down, the base line away from the band", ink, cut.at(8f, 18.5f))
        assertColour("down, the screen's top edge beside the band", ink, cut.at(9f, 5f))
        // The slash ends at (21,21): past its round end, where no line of the laptop runs either, is the ground.
        assertColour("down, past the slash's end", ground, cut.at(22.2f, 22.2f))
    }

    @Test fun theMarkSaysTheConnectionNotTheIcon() {
        show()
        slot = { ConnectionMarkIcon(down, "server", ink = ink, size = big) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Connection: Connection failed").assertExists()
        compose.onNodeWithContentDescription("Server", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test fun theCapsuleDrawsTheChosenIconAtTheSmallIconSize() {
        show()
        val laptop = drawn { InputPausedCapsule(busy, "laptop", "reconnecting") }
        val server = drawn { InputPausedCapsule(busy, "server", "reconnecting") }
        assertFalse("the capsule's mark follows the remote's icon", laptop.argb().contentEquals(server.argb()))
        assertTrue("server" to false in iconRules.asked)
        compose.onNodeWithTag("input-paused-mark", useUnmergedTree = true).assertWidthIsEqualTo(17.dp).assertHeightIsEqualTo(17.dp)
    }

    @Test fun theOverviewNameDrawsTheChosenIconAt18() {
        show()
        val remote = StripRemote("remote:nas", "home-nas", active = false, connected = true, chips = emptyList(), icon = "server")
        val server = drawn { StripRemoteName(remote) }
        val laptop = drawn { StripRemoteName(remote.copy(icon = "")) }
        assertFalse("the name cell follows the remote's icon", laptop.argb().contentEquals(server.argb()))
        assertTrue("server" to false in iconRules.asked)
        compose.onNodeWithTag("strip-remote-icon-home-nas", useUnmergedTree = true).assertWidthIsEqualTo(18.dp).assertHeightIsEqualTo(18.dp)
    }

    /** The workspace passes the active remote's icon to the rail: a change of icon changes the rail's mark. */
    @Test fun theRailDrawsTheActiveRemotesIcon() {
        val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
            .also { this.app = it }
        app.addRemote("velo", "https://velo.example.ts.net")
        val id = checkNotNull(app.activeRemote).id
        app.setRemoteIcon(id, "server")
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides iconRules, LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        compose.waitForIdle()
        // The workspace opens popup windows, which a capture of its nodes cannot read: the rules' questions tell what the
        // mark draws, and the tests above tell that the mark draws what the rules answer. Neither the sidebar nor the
        // overview is open, so only the rail asks.
        compose.onNodeWithTag("rail-connection").assertExists()
        // The rail's mark keeps its words (#343): only the capsule's mark, beside a text that says the state, is silent.
        compose.onNodeWithTag("rail-connection").assert(hasContentDescription("Connection: ${statusText("connected")}"))
        assertEquals(listOf("server" to false), iconRules.asked.distinct())
        iconRules.asked.clear()
        app.setRemoteIcon(id, "globe")
        compose.waitForIdle()
        assertEquals("the rail's mark follows the active remote's icon", listOf("globe" to false), iconRules.asked.distinct())
    }
}
