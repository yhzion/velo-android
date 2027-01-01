package io.github.yhzion.velo.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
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
import org.junit.After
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
 * The rail on a screen too short for its column (#548): the LG Velvet on its side is 895×393 dp. With room the
 * column keeps 10 between its parts, the board's 6 between the status and the controls, and the tab counter; the
 * Velvet's status bar is 28 there (measured on the phone), so the column takes 16 and [RailFullBody] more where the
 * rail has about 357 under the bar, and its Sidebar button was drawn below the screen. A rail that short squeezes, and every control is in full view. A rail that is
 * shorter still (the keyboard up) scrolls above the Sidebar button.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w895dp-h900dp-440dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailSqueezeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View

    /**
     * [RailFullBody] at Medium as the screen draws it: 445 for its parts and up to about 6 for their rounding. Inside
     * `VeloTheme` a length is the Large size's, which Medium draws at [UiSize.Medium.factor] of it.
     */
    private val body = 451.dp
    private var fullBody = 0.dp

    @After fun clearInsets() {
        if (!::view.isInitialized) return
        compose.runOnIdle { ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder().build()) }
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /**
     * The rail in a screen [height] dp tall, with every control it can show: the battery, the keyboard and a tab
     * counter. With [slack] the strip below Keep screen on takes what is left, as the window wheel does in the app
     * ([RailScrubber]); without it the spare room is above Sidebar. [rim] dp of the screen are
     * left above and under the rail, as the workspace leaves them.
     */
    private fun rail(height: Int, underStatusBar: Boolean = false, slack: Boolean = false, rim: Int = 0) {
        compose.setContent {
            view = LocalView.current
            fullBody = RailFullBody
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    val box = Modifier.size(895.dp, height.dp)
                    Box(if (underStatusBar) box.statusBarsPadding().imePadding() else box) { Box(Modifier.padding(vertical = rim.dp)) {
                        RailColumn(clock = "12:34", battery = BatteryState(50, charging = false, powerSave = false),
                            network = DeviceNetwork.Wifi,
                            mark = ConnectionMark(ConnectionLevel.Up, "Connected", canReconnect = false), remote = "velo", failure = null,
                            keyboard = false, onReconnect = {}, menuEnabled = true, fix = null, onCopyCommand = {},
                            overviewOpen = false, sidebarOpen = false, keepScreenOn = false, onKeepScreenOn = {},
                            keyboardAvailable = true, onMenu = {}, onKeyboard = {}, onSidebar = {}, onOverview = {}, menu = {},
                            page = RailPage(2, 4), icon = "", strip = if (slack) ({ Spacer(Modifier.weight(1f)) }) else ({}))
                    } }
                }
            }
        }
        settle()
    }

    /**
     * The system's status bar [bar] dp tall and a keyboard [ime] dp tall over the view, as the window tells it. With
     * [barShown] false the bar is hidden, as Velo hides it, and its place is still told.
     */
    private fun insets(bar: Int = 0, ime: Int = 0, barShown: Boolean = true) {
        compose.runOnIdle {
            val d = view.resources.displayMetrics.density
            val top = Insets.of(0, (bar * d).toInt(), 0, 0)
            ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), if (barShown) top else Insets.NONE)
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars(), top)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (ime * d).toInt())).setVisible(WindowInsetsCompat.Type.ime(), ime > 0)
                .build())
        }
        settle()
    }

    private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun exists(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun gap(from: String, to: String) = (bounds(to).top - bounds(from).bottom).value
    /** How far down the rail the control starts. */
    private fun inset(tag: String) = (bounds(tag).top - bounds("rail").top).value
    private fun height(b: DpRect) = (b.bottom - b.top).value

    /** Every control of the rail, in its order from the clock down. */
    private val everyControl = listOf("rail-clock", "rail-battery", "rail-connection", "rail-pane-menu", "rail-keep-screen-on",
        "rail-overview", "rail-keyboard", "rail-sidebar")
    private fun drawnControls() = everyControl.filter(::exists)

    private fun assertWholeControlInsideTheRail(tag: String, rail: DpRect) {
        val b = bounds(tag)
        assertTrue("$tag starts above the rail: ${b.top}", b.top >= rail.top)
        assertTrue("$tag ends below the rail: ${b.bottom} > ${rail.bottom}", b.bottom <= rail.bottom)
        assertTrue("$tag is cut off to a sliver: $b", height(b) >= 19f && (b.right - b.left).value >= 22f)
    }

    /** Every control is drawn whole inside the rail, and the last is where the app keeps it: at the rail's bottom. */
    private fun assertEveryControlInFullView() {
        val r = bounds("rail")
        assertEquals(everyControl, drawnControls())
        drawnControls().forEach { assertWholeControlInsideTheRail(it, r) }
        val under = (r.bottom - bounds("rail-sidebar").bottom).value
        assertTrue("the Sidebar button should sit 2 to 6 above the rail's bottom edge, $under under it", under in 1.5f..6.5f)
    }

    @Test fun theVelvetOnItsSideShowsEveryRailControlInFullView() {
        rail(393, slack = true)
        assertEquals(393f, height(bounds("rail")), 1f)
        assertEveryControlInFullView()
        // The room the squeezing wins is counted on the Velvet: 2 under the last control, not the roomy rail's 6.
        assertEquals(2f, (bounds("rail").bottom - bounds("rail-sidebar").bottom).value, 0.6f)
        assertEquals(2f, gap("rail-keyboard", "rail-sidebar"), 0.6f)
        // What is left over the squeezed column goes to the strip, as the room it has in the app.
        assertTrue("the strip should have the slack, ${gap("rail-keep-screen-on", "rail-overview")}", gap("rail-keep-screen-on", "rail-overview") >= 1f)
    }

    @Test fun aSqueezedRailKeepsTwoBetweenItsPartsAndGivesUpTheTabCounter() {
        rail(393)
        assertFalse("the tab counter has no room on a short rail", exists("rail-page-counter"))
        everyControl.dropLast(1).zipWithNext { a, b -> assertEquals("$a to $b", 2f, gap(a, b), 0.6f) }
        assertEveryControlInFullView()
        // The roomy rail's 6 between the status and the controls is not there either: that gap is the same as the rest.
        assertEquals(2f, gap("rail-connection", "rail-pane-menu"), 0.6f)
        assertEquals(12f, inset("rail-clock"), 0.6f)
    }

    @Test fun underTheStatusBarOnTheVelvetEveryControlIsStillInFullView() {
        // 393, the status bar's 28: about 365 for the rail.
        rail(393, slack = true, underStatusBar = true)
        insets(bar = 28)
        assertTrue("the rail should start under the status bar, at ${bounds("rail").top}", bounds("rail").top.value >= 27f)
        assertEveryControlInFullView()
        // The clock keeps the status bar's clearance: 12 down, or more where the bar reaches into the rail.
        assertTrue(inset("rail-clock") >= 11.5f)
    }

    /**
     * The Velvet on its side as measured on the phone (2026-12-07): the rail 8 from the screen's top and bottom edges,
     * the status bar 28 tall and hidden, and the rail's clock kept 6 under the bar's place (26 down the rail). The rail
     * has about 2.9 to spare there; a squeezed column that grows by that much puts the Sidebar button below the screen
     * again.
     */
    @Test fun theVelvetOnItsSideAsMeasuredShowsEveryControlInFullView() {
        rail(393, slack = true, rim = 8)
        insets(bar = 28, barShown = false)
        assertEquals(377f, height(bounds("rail")), 1f)
        assertEquals(26f, inset("rail-clock"), 0.6f)
        assertEveryControlInFullView()
        assertFalse(exists("rail-page-counter"))
        val spare = gap("rail-keep-screen-on", "rail-overview") - 4f
        assertTrue("the strip should keep about 2.9 to spare, $spare", spare in 2f..4f)
    }

    @Test fun aRoomyRailKeepsItsGapsItsSixAndItsTabCounter() {
        rail(900, slack = true)
        assertEveryControlInFullView()
        assertEquals(6f, (bounds("rail").bottom - bounds("rail-sidebar").bottom).value, 0.6f)
        assertTrue(exists("rail-page-counter"))
        assertEquals(16f, inset("rail-clock"), 0.6f)
        val gaps = listOf("rail-clock" to "rail-battery", "rail-battery" to "rail-connection", "rail-pane-menu" to "rail-keep-screen-on",
            "rail-page-counter" to "rail-overview", "rail-overview" to "rail-keyboard", "rail-keyboard" to "rail-sidebar")
        gaps.forEach { (a, b) -> assertEquals("$a to $b", 10f, gap(a, b), 0.6f) }
        assertEquals("the board's 6 and a gap on each side", 26f, gap("rail-connection", "rail-pane-menu"), 1f)
    }

    @Test fun theThresholdIsTheRoomyColumnSHeight() {
        // Without a strip the extra space sits between Keyboard and Sidebar. Count just one normal gap there.
        rail(900)
        val counted = (fullBody * UiSize.Medium.factor).value
        assertEquals(body.value, counted, 0.01f)
        val measured = (bounds("rail-keyboard").bottom - bounds("rail-clock").top).value + 10f + height(bounds("rail-sidebar")) + 6f
        // What is measured is no taller than what the implementation counts, and not much shorter.
        assertTrue("the roomy column measured $measured, more than RailFullBody $counted", measured <= counted + 0.01f)
        assertTrue("the roomy column measured $measured, far less than RailFullBody $counted", measured >= counted - 6.5f)
    }

    @Test fun aRailWithJustRoomStaysRoomy() {
        rail(470)
        assertTrue("a rail with just room keeps the tab counter", exists("rail-page-counter"))
        assertTrue("a rail with just room keeps its gaps", gap("rail-clock", "rail-battery") >= 9.5f)
        assertWholeControlInsideTheRail("rail-keyboard", bounds("rail"))
        assertWholeControlInsideTheRail("rail-sidebar", bounds("rail"))
        assertTrue(gap("rail-keyboard", "rail-sidebar") >= 9.5f)
    }

    @Test fun aRailJustShortOfRoomSqueezes() {
        rail(464, slack = true)
        assertFalse(exists("rail-page-counter"))
        assertEveryControlInFullView()
    }

    @Test fun sidebarStaysAtTheBottomAsTheKeyboardOpensAndTheOtherControlsScroll() {
        // 393, the status bar's 28 and a 250 keyboard: about 115 for the rail.
        rail(393, slack = true, underStatusBar = true)
        assertEveryControlInFullView()
        insets(bar = 28, ime = 250)
        val r = bounds("rail")
        assertTrue("the keyboard should leave the rail about 115, left ${height(r)}", height(r) in 100f..130f)
        assertFalse(exists("rail-page-counter"))
        val sidebar = bounds("rail-sidebar")
        assertEquals(48f, height(sidebar), 0.6f)
        assertEquals(2f, (r.bottom - sidebar.bottom).value, 0.6f)
        compose.onNodeWithTag("rail-keyboard").performScrollTo().assertIsDisplayed()
        assertEquals(48f, height(bounds("rail-keyboard")), 0.6f)
        assertTrue(bounds("rail-keyboard").bottom < sidebar.top)
        assertEquals(sidebar, bounds("rail-sidebar"))
        insets(bar = 28)
        assertEveryControlInFullView()
    }

    @Test fun aRailSqueezesOnlyWhenItsRoomyColumnWouldNotFit() {
        assertTrue(railSqueezed(392.7.dp, 16.dp, 451.dp))
        assertTrue(railSqueezed(466.9.dp, 16.dp, 451.dp))
        assertFalse(railSqueezed(467.dp, 16.dp, 451.dp))
        assertFalse(railSqueezed(900.dp, 16.dp, 451.dp))
        // A rail that starts higher, with the status bar reaching into it, has less room still.
        assertTrue(railSqueezed(467.dp, 30.dp, 451.dp))
    }
}
