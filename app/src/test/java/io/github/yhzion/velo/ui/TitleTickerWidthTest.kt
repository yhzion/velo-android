package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.TabListRow
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.naturalLines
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
 * A waiting tab's words use the row's whole title place, not the width of its name (#320): a tab named `agy` ran its
 * words through a window three letters wide, with the fade edges on both sides of that window.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class TitleTickerWidthTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun show(message: String) {
        // The running words never rest: the clock moves only when the test moves it.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val style = VeloTheme.type.body.naturalLines()
                Column(Modifier.width(320.dp).background(VeloTheme.surface.surface)) {
                    TabListRow("agy", {}, id = "ticker", titleContent = {
                        TitleTicker("agy", message, style, VeloTheme.surface.text, animatorScale = 1f)
                    }, tile = {})
                    TabListRow("agy", {}, id = "plain", tile = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    private fun title(id: String): PixelMap = compose.onNodeWithTag("tab-title-$id", useUnmergedTree = true).captureToImage().toPixelMap()

    /** The columns that hold ink: those with a pixel unlike the place's top left corner, which the words never reach. */
    private fun PixelMap.inkColumns(): List<Int> {
        val ground = this[0, 0]
        return (0 until width).filter { x -> (0 until height).any { y -> this[x, y] != ground } }
    }

    @Test fun longWordsRunAcrossTheWholeTitlePlace() {
        show("Allow agy to edit app/src/main/java/io/github/yhzion/velo/ui/Sidebar.kt and run the tests?")
        val words = title("ticker")
        val ink = words.inkColumns()
        assertTrue("no words drawn", ink.isNotEmpty())
        // Before #320 the ink stopped a fade's width past "agy": about a sixth of the place.
        assertTrue("words end at ${ink.last()} of ${words.width}", ink.last() > words.width * 9 / 10)
    }

    @Test fun wordsThatFitTheTitlePlaceStandStill() {
        // Wider than "agy", narrower than the place: before #320 they ran.
        show("Allow edits to Sidebar.kt?")
        val first = title("ticker")
        compose.mainClock.advanceTimeBy(2_500)
        val later = title("ticker")
        assertEquals(first.width to first.height, later.width to later.height)
        for (y in 0 until first.height) for (x in 0 until first.width) assertEquals("($x,$y)", first[x, y], later[x, y])
    }

    @Test fun theNameStandsWhereTheTitleStands() {
        show("Allow edits to Sidebar.kt?")
        // The short words hold for TickerMessageMinMs, then fade to the name.
        compose.mainClock.advanceTimeBy(TickerMessageMinMs + TickerFadeMs + 500)
        val name = title("ticker")
        val plain = title("plain")
        assertEquals(plain.width to plain.height, name.width to name.height)
        assertEquals(plain.inkColumns(), name.inkColumns())
    }
}
