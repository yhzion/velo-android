package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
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
import kotlin.math.abs

/**
 * The room of the rail's free strip (#536) and what its wheel shows there. Measured in this suite on main, at the
 * shapes the issue is about: the Velvet on its side (the rail 8 from the screen's edges, its status bar 28 and
 * hidden) keeps the strip 3.3 dp with the keyboard down and none with it up, since #548; the Fold8 open in
 * landscape keeps it about 321, or about 71 with a 250 keyboard. A strip that cannot hold the drum's front title
 * whole ([TitleHeight] above the count's room, 76) draws none of it — no titles and no lens — and the overview's
 * drum, which the wheel opens anyway, carries the wheel; the strip's gestures, its pick and its slider stay. The
 * Fold8's scenes here are its rail column's dp at the Velvet's density: the rail's lengths are the board's dp, so
 * only its pixels round differently.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w895dp-h900dp-440dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailStripRoomTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View

    private val windows = listOf(
        WheelWindow("c", "Assistant", "claude"),
        WheelWindow("x", "Review the patch", "codex"),
        WheelWindow("v", "notes.md", "vim"),
    )
    private val picked = mutableListOf<WheelWindow>()
    private var ground = Color.Transparent

    private fun settle() {
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /**
     * The rail in a screen [height] dp tall, [rim] dp of screen above and under it, the status bar [bar] dp tall
     * and hidden, as Velo keeps it, and a keyboard [ime] dp up.
     */
    private fun rail(height: Int, rim: Int = 0, ime: Int = 0, bar: Int = 0) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            ground = VeloTheme.surface.surface
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    // As the workspace keeps clear of the keyboard: its inset is the only one over the hidden bar.
                    val box = Modifier.size(895.dp, height.dp).then(if (ime > 0) Modifier.imePadding() else Modifier)
                    Box(box) { Box(Modifier.padding(vertical = rim.dp)) {
                        RailColumn(clock = "12:34", battery = BatteryState(50, charging = false, powerSave = false),
                            network = DeviceNetwork.Wifi,
                            mark = ConnectionMark(ConnectionLevel.Up, "Connected", canReconnect = false), remote = "velo", failure = null,
                            keyboard = false, onReconnect = {}, menuEnabled = true, fix = null, onCopyCommand = {},
                            overviewOpen = false, sidebarOpen = false, keepScreenOn = false, onKeepScreenOn = {},
                            keyboardAvailable = true, onMenu = {}, onKeyboard = {}, onSidebar = {}, onOverview = {}, menu = {},
                            page = RailPage(2, 4), icon = "",
                            strip = { RailScrubber(windows, shown = 0, scrolls = false, turns = true, haptics = false,
                                pane = { null }, touchEpoch = { 0 }, pressed = { false }, onScroll = { _, _ -> false },
                                onOpen = { windows }, onTurn = { _, _ -> }, onPick = { picked.add(it); false }, onSelect = {},
                                modifier = Modifier.weight(1f).testTag("rail-strip")) })
                    } }
                }
            }
        }
        settle()
        compose.runOnIdle {
            val d = view.resources.displayMetrics.density
            val top = Insets.of(0, (bar * d).toInt(), 0, 0)
            ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), if (bar > 0) top else Insets.NONE)
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars(), top)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (ime * d).toInt())).setVisible(WindowInsetsCompat.Type.ime(), ime > 0)
                .build())
        }
        settle()
    }

    /** The wheel held open on the strip, as a long press opens it. The held wheel never rests: the clock is moved by hand. */
    private fun holdWheel() {
        compose.onNodeWithTag("rail-strip").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun letGo() {
        compose.onNodeWithTag("rail-strip").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun height(b: DpRect) = (b.bottom - b.top).value
    private fun titles(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
    private val buttons = listOf("rail-clock", "rail-keyboard", "rail-keep-screen-on", "rail-overview", "rail-sidebar")

    /** How far apart two colours are: the largest difference of a channel, of 255. */
    private fun apart(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) * 255f

    /** The drum's front title stands inside the strip's bounds: nothing of it is cut by the strip's clip. */
    private fun assertFrontTitleInsideTheStrip() {
        assertTrue(titles("wheel-title-c-tile").isNotEmpty())
        val strip = bounds("rail-strip")
        val tile = bounds("wheel-title-c-tile")
        val name = bounds("wheel-title-c-name")
        val cut = maxOf(0f, strip.top.value - minOf(tile.top, name.top).value) +
            maxOf(0f, maxOf(tile.bottom, name.bottom).value - strip.bottom.value)
        assertTrue("the front title is cut by $cut: $tile, $name in $strip", cut <= 0.5f)
    }

    /** Nothing of the rail's buttons moved while the wheel opened. */
    private fun assertButtonsUnmoved(before: List<DpRect>) {
        buttons.zip(before).forEach { (tag, was) -> assertEquals("$tag moved", was, bounds(tag)) }
    }

    /** The Velvet on its side as #548 measured it: the strip keeps 3.3 dp, less than a title, and shows none of the wheel. */
    @Test fun aStripWithNoRoomForATitleDrawsNoneOfItsDrum() {
        rail(393, rim = 8, bar = 28)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 3.3, ${height(strip)}", height(strip) in 2f..5f)
        assertFalse("the squeezed rail hides the counter", titles("rail-page-counter").isNotEmpty())
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertTrue("the strip should still keep about 3.3 with the wheel held, ${height(bounds("rail-strip"))}",
            height(bounds("rail-strip")) in 2f..5f)
        assertTrue("a strip too short for a title lays out none of the drum",
            titles("wheel-title-c-tile").isEmpty() && titles("wheel-divider-0").isEmpty())
        assertButtonsUnmoved(before)
        letGo()
        assertEquals("the wheel turned blind on the strip and picked the front window", listOf("c"), picked.map { it.id })
    }

    /** The Fold8 open in landscape: the strip has room, and the wheel's front title stands whole inside it. */
    @Test fun aStripWithRoomKeepsItsFrontTitleInsideItself() {
        rail(821, rim = 8, bar = 28)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 321, ${height(strip)}", height(strip) in 315f..325f)
        assertTrue("the roomy rail keeps its counter", titles("rail-page-counter").isNotEmpty())
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertFrontTitleInsideTheStrip()
        assertButtonsUnmoved(before)
        letGo()
        assertEquals(listOf("c"), picked.map { it.id })
    }

    /** The same with the keyboard up: the strip is short of a title's room by a few, and shows neither a title nor the lens. */
    @Test fun aStripShortOfARoomByAFewShowsNeitherATitleNorTheLens() {
        rail(821, rim = 8, bar = 28, ime = 250)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 71, ${height(strip)}", height(strip) in 68f..74f)
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertTrue("a strip short of a title's room lays out none of the drum", titles("wheel-title-c-tile").isEmpty())
        assertButtonsUnmoved(before)
        // The lens is drawn behind the front title, across the drum's middle ((the strip less the count's room) / 2):
        // with none of the drum, the strip's middle shows the rail's ground, not the lens's glass.
        val middle = (((height(strip) - 26f) / 2) * view.resources.displayMetrics.density).toInt()
        val map = compose.onNodeWithTag("rail-strip", useUnmergedTree = true).captureToImage().toPixelMap()
        val at = map[map.width / 2, middle.coerceIn(0, map.height - 1)]
        assertTrue("the strip's middle should be the ground $ground, drawn $at", apart(at, ground) <= 12f)
    }

    /** With the keyboard up on the Velvet the strip is gone outright, and the rail still scrolls to its last control. */
    @Test fun withTheKeyboardUpOnTheVelvetTheStripHasNoRoomAtAll() {
        rail(393, rim = 8, ime = 250)
        val r = bounds("rail")
        assertTrue("the keyboard should leave the rail about 127, ${height(r)}", height(r) in 120f..135f)
        assertEquals("the strip has nothing left", 0f, height(bounds("rail-strip")), 0.6f)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("rail-sidebar").performScrollTo()
        compose.waitForIdle()
        assertTrue(bounds("rail-sidebar").bottom.value <= r.bottom.value + 0.5f)
    }
}
