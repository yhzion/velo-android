package io.github.yhzion.velo.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
 * landscape keeps it about 321, or about 71 with a 250 keyboard. While the wheel is held the rail's keyboard
 * button gives way, as it does in the app (the wheel opens the overview, and there is nothing to type in), and the
 * strip grows by the button and a gap. The drum stands where it was pressed: the strip draws it only while it
 * stands whole there — the front title and, about it, the lens — judged where it draws, against the strip's height
 * as it stands; a strip that grows past its room under a held wheel draws no half title. With no drum the
 * overview's carries the wheel, and the strip's gestures, its pick and its slider stay. The Fold8's scenes here
 * are its rail column's dp at the Velvet's density: the rail's lengths are the board's dp, so only its pixels
 * round differently.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w895dp-h900dp-440dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailStripRoomTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View

    /** Two sessions' windows, so the drum has a divider to hide with it: the second and third of another session. */
    private val windows = listOf(
        WheelWindow("c", "Assistant", "claude"),
        WheelWindow("x", "Review the patch", "codex", group = 1),
        WheelWindow("v", "notes.md", "vim", group = 1),
    )
    private val picked = mutableListOf<WheelWindow>()

    /** The wheel is open, as the workspace knows it from the overview: the keyboard button gives way while it is. */
    private var wheelOpen by mutableStateOf(false)
    private var ground = Color.Transparent
    private var lens = Color.Transparent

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
            lens = VeloTheme.surface.glassSelected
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
                            keyboardAvailable = !wheelOpen || ime > 0, onMenu = {}, onKeyboard = {}, onSidebar = {}, onOverview = {}, menu = {},
                            page = RailPage(2, 4), icon = "",
                            strip = { RailScrubber(windows, shown = 0, turns = true, haptics = false,
                                onOpen = { wheelOpen = true; windows }, onTurn = { _, _ -> },
                                onPick = { picked.add(it); wheelOpen = false; false }, onSelect = {},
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
                // The bar is hidden, as Velo keeps it: its place is told, none of it is shown.
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.NONE)
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars(), if (bar > 0) top else Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (ime * d).toInt())).setVisible(WindowInsetsCompat.Type.ime(), ime > 0)
                .build())
        }
        settle()
    }

    /** The wheel held open on the strip, as a drag past the slop opens it. The held wheel never rests: the clock is moved by hand. */
    private fun holdWheel() {
        compose.onNodeWithTag("rail-strip").performTouchInput { down(center); moveBy(Offset(0f, -viewConfiguration.touchSlop - 1f)) }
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
    private val buttons = listOf("rail-clock", "rail-keep-screen-on", "rail-overview", "rail-sidebar")

    /** How far apart two colours are: the largest difference of a channel, of 255. */
    private fun apart(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) * 255f

    /** The sampled [rows] in dp, each with its pixel at the strip's centre column; a row outside the strip fails. */
    private fun stripPixels(rows: List<Float>): List<Pair<Float, Color>> {
        val map = compose.onNodeWithTag("rail-strip", useUnmergedTree = true).captureToImage().toPixelMap()
        return rows.map { row ->
            val y = (row * compose.density.density).toInt()
            assertTrue("the row $row is outside the strip's ${map.height}px", y in 0 until map.height)
            row to map[map.width / 2, y]
        }
    }

    /** The strip draws none of the drum at these rows: at its centre, each shows the rail's ground. */
    private fun assertGroundAt(rows: List<Float>) {
        for ((row, at) in stripPixels(rows)) {
            assertTrue("the strip's row $row should be the ground $ground, drawn $at", apart(at, ground) <= 12f)
        }
    }

    /** The strip draws its drum at [row]: at its centre, the pixel differs from the ground by more than a tolerance of the ground. */
    private fun assertDrumAt(row: Float) {
        val (_, at) = stripPixels(listOf(row)).first()
        assertTrue("the strip's row $row should be drum, not the ground $ground, drawn $at", apart(at, ground) > 12f)
    }

    /**
     * The strip draws the front title's tile at [row], over the lens that is drawn behind it: the pixel differs
     * from the ground and from the bare lens glass by more than a tolerance of either.
     */
    private fun assertTileAt(row: Float) {
        val (_, at) = stripPixels(listOf(row)).first()
        assertTrue("the strip's row $row should be the tile, not the ground $ground or the lens $lens, drawn $at",
            apart(at, ground) > 12f && apart(at, lens) > 12f)
    }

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

    /** When Keyboard gives way, Overview moves down with the strip but Sidebar stays at the foot of the rail. */
    private fun assertButtonsMovedWithStrip(before: List<DpRect>, grown: Float) {
        buttons.zip(before).forEach { (tag, was) ->
            val now = bounds(tag)
            if (tag == "rail-overview") {
                assertEquals("$tag left", was.left, now.left)
                assertEquals("$tag top", was.top.value + grown, now.top.value, 0.6f)
            } else assertEquals("$tag moved", was, now)
        }
    }

    /**
     * The Velvet on its side as #548 measured it: the strip keeps 3.3 dp, and while the wheel is held the keyboard
     * button gives way and it grows to about 53 — still short of the drum's room, so none of it is drawn.
     */
    @Test fun aStripWithNoRoomForATitleDrawsNoneOfItsDrum() {
        rail(393, rim = 8, bar = 28)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 3.3, ${height(strip)}", height(strip) in 2f..5f)
        assertFalse("the squeezed rail hides the counter", titles("rail-page-counter").isNotEmpty())
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertFalse("the keyboard button gives way while the wheel is held", titles("rail-keyboard").isNotEmpty())
        val grown = height(bounds("rail-strip"))
        assertTrue("the strip should grow to about 53 with the button gone, $grown", grown in 50f..56f)
        // The drum stands where it was pressed, above the strip's top: the rows its lens and its next title would
        // cover show the rail's ground.
        assertGroundAt(listOf(5f, 15f, 30f, 45f))
        assertButtonsMovedWithStrip(before, grown - height(strip))
        letGo()
        assertTrue("the keyboard button comes back with the wheel closed", titles("rail-keyboard").isNotEmpty())
        assertEquals("the strip with no drum still opens the wheel and picks its front window", listOf("c"), picked.map { it.id })
    }

    /** The Fold8 open in landscape: the strip has room, and the wheel's front title stands whole inside it. */
    @Test fun aStripWithRoomKeepsItsFrontTitleInsideItself() {
        rail(821, rim = 8, bar = 28)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 321, ${height(strip)}", height(strip) in 315f..325f)
        assertTrue("the roomy rail keeps its counter", titles("rail-page-counter").isNotEmpty())
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertFalse("the keyboard button gives way while the wheel is held", titles("rail-keyboard").isNotEmpty())
        val grown = height(bounds("rail-strip"))
        assertTrue("the strip should grow to about 379 with the button gone, $grown", grown in 374f..384f)
        assertFrontTitleInsideTheStrip()
        // The drum is drawn, not only composed: a row through the tile's face and a row through the lens above it
        // differ from the ground — the counterpart of the ground asserts on the short strips. Both rows are taken
        // from the tile's bounds as the wheel holds, for the strip and the drum have grown by then.
        val tileCentre = ((bounds("wheel-title-c-tile").top + bounds("wheel-title-c-tile").bottom) / 2 - bounds("rail-strip").top).value
        assertDrumAt(tileCentre - 14f)
        assertTileAt(tileCentre)
        assertButtonsMovedWithStrip(before, grown - height(strip))
        letGo()
        assertEquals(listOf("c"), picked.map { it.id })
    }

    /**
     * The Fold8 with a 242 keyboard: the strip keeps about 80, in the band where the front title would fit whole
     * and the lens about it would not — neither is drawn.
     */
    @Test fun aStripShortOfARoomByAFewShowsNeitherATitleNorTheLens() {
        rail(821, rim = 8, bar = 28, ime = 242)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 80, ${height(strip)}", height(strip) in 77f..83f)
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertTrue("with the keyboard up the rail keeps its keyboard button", titles("rail-keyboard").isNotEmpty())
        assertEquals("the strip keeps its room while the wheel is held", height(strip), height(bounds("rail-strip")), 0.6f)
        assertGroundAt(listOf(3f, 10f, 22f, 40f, 50f))
        assertButtonsMovedWithStrip(before, height(bounds("rail-strip")) - height(strip))
        letGo()
        assertEquals(listOf("c"), picked.map { it.id })
    }

    /** With the keyboard up on the Velvet the strip is gone and the Keyboard button scrolls into view above Sidebar. */
    @Test fun withTheKeyboardUpOnTheVelvetTheStripHasNoRoomAtAll() {
        rail(393, rim = 8, ime = 250, bar = 28)
        val r = bounds("rail")
        assertTrue("the keyboard should leave the rail about 127, ${height(r)}", height(r) in 120f..135f)
        assertEquals("the strip has nothing left", 0f, height(bounds("rail-strip")), 0.6f)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("rail-keyboard").performScrollTo()
        compose.waitForIdle()
        assertEquals(48f, height(bounds("rail-keyboard")), 0.6f)
        assertTrue(bounds("rail-keyboard").bottom < bounds("rail-sidebar").top)
        assertEquals(2f, (r.bottom - bounds("rail-sidebar").bottom).value, 0.6f)
    }

    /**
     * A dense rail whose strip grows past the drum's room while the wheel is held (a 432 dp landscape window:
     * about 42 before the press, about 92 once the keyboard button gives way): the drum stands where it was
     * pressed, too high in the strip, and no half title, lens or divider is drawn.
     */
    @Test fun aStripThatGrowsPastItsRoomWhileTheWheelIsHeldShowsNoHalfTitle() {
        rail(432, rim = 8, bar = 28)
        val strip = bounds("rail-strip")
        assertTrue("the strip should keep about 42, ${height(strip)}", height(strip) in 39f..45f)
        val before = buttons.map { bounds(it) }
        holdWheel()
        assertFalse("the keyboard button gives way while the wheel is held", titles("rail-keyboard").isNotEmpty())
        val grown = height(bounds("rail-strip"))
        assertTrue("the strip should grow to about 92, $grown", grown in 88f..96f)
        // The drum's middle was pressed at about 8 dp of a 42 strip: the front title would stand -17..33, the lens
        // -21..37, and the divider under the front title kept to the lens's edge, at about 38-40 - those rows show
        // the rail's ground.
        assertGroundAt(listOf(3f, 10f, 22f, 32f, 33f, 39f))
        assertButtonsMovedWithStrip(before, grown - height(strip))
        letGo()
        assertEquals(listOf("c"), picked.map { it.id })
    }
}
