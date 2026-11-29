package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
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
import kotlin.math.abs

/**
 * The ticker under a width it is not given (#322): an unbounded or intrinsic width must not overflow its measure, and a
 * right to left layout mirrors the words, which start at the right end inside the right fade.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class TitleTickerLayoutTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val short = "Allow edits to Sidebar.kt?"
    private val long = "Allow agy to edit app/src/main/java/io/github/yhzion/velo/ui/Sidebar.kt and run the tests?"

    private fun show(content: @Composable () -> Unit) {
        // The running words never rest: the clock moves only when the test moves it.
        compose.mainClock.autoAdvance = false
        compose.setContent { VeloTheme(UiSize.Medium) { content() } }
        compose.mainClock.advanceTimeBy(500)
    }

    @Composable private fun Ticker(message: String) =
        TitleTicker("agy", message, VeloTheme.type.body.naturalLines(), VeloTheme.surface.text, animatorScale = 1f)

    @Test fun anUnboundedWidthMeasures() {
        show {
            Row(Modifier.horizontalScroll(rememberScrollState()).testTag("place")) { Ticker(long) }
        }
        compose.onNodeWithTag("place").assertExists()
    }

    @Test fun anIntrinsicWidthMeasures() {
        show {
            Column(Modifier.width(IntrinsicSize.Max).testTag("place")) { Ticker(short) }
        }
        compose.onNodeWithTag("place").assertExists()
    }

    /** Left to right and right to left tickers, short and long, and a right to left plain title, in one scene. */
    private fun rows(message: String = short) = show {
        Column(Modifier.width(320.dp).background(VeloTheme.surface.surface)) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                TabListRow("agy", {}, id = "ltr", titleContent = { Ticker(message) }, tile = {})
                TabListRow("agy", {}, id = "ltr-long", titleContent = { Ticker(long) }, tile = {})
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                TabListRow("agy", {}, id = "rtl", titleContent = { Ticker(message) }, tile = {})
                TabListRow("agy", {}, id = "plain", tile = {})
                TabListRow("agy", {}, id = "rtl-long", titleContent = { Ticker(long) }, tile = {})
            }
        }
    }

    private fun title(id: String): PixelMap = compose.onNodeWithTag("tab-title-$id", useUnmergedTree = true).captureToImage().toPixelMap()

    /** The columns that hold ink: those with a pixel unlike the place's top corner, which the words never reach. */
    private fun PixelMap.inkColumns(): List<Int> {
        val ground = this[0, 0]
        return (0 until width).filter { x -> (0 until height).any { y -> this[x, y] != ground } }
    }

    /**
     * The fades lie past the title place on each side, so words inside them begin at the place's own edge: left to right
     * at its left, right to left at its right. Words pushed into a fade lose their end to it and to the clip.
     */
    @Test fun rightToLeftWordsStartAtTheRightEndInsideTheFade() {
        rows(short)
        val ltrInk = title("ltr").inkColumns()
        val rtl = title("rtl")
        val ink = rtl.inkColumns()
        assertTrue("no words drawn", ink.isNotEmpty())
        assertTrue("words start at ${ink.first()}, not at the right end", ink.first() > rtl.width / 3)
        // A mirror of the left to right words: as wide, with the same gap on the other side, give or take a glyph's bearing.
        val ltrSpan = ltrInk.last() - ltrInk.first()
        val rtlSpan = ink.last() - ink.first()
        assertTrue("spans $ltrSpan and $rtlSpan", abs(ltrSpan - rtlSpan) <= 3)
        val ltrGap = ltrInk.first()
        val rtlGap = rtl.width - 1 - ink.last()
        assertTrue("gaps $ltrGap and $rtlGap", abs(ltrGap - rtlGap) <= 3)
    }

    /** A running message starts where standing words stand: its end at the right edge. */
    @Test fun rightToLeftRunningWordsStartWhereStandingWordsStand() {
        rows()
        val standing = title("rtl").inkColumns()
        val running = title("rtl-long").inkColumns()
        assertTrue("no words drawn", running.isNotEmpty())
        // Both end in "?"; the texts' widths round apart by a pixel.
        assertTrue("ends ${standing.last()} and ${running.last()}", abs(standing.last() - running.last()) <= 2)
    }

    /** The widest run of empty columns: between running copies, the gap that follows the message. */
    private fun PixelMap.widestGap(): IntRange {
        val ink = inkColumns().toSet()
        var best = IntRange.EMPTY
        var start = -1
        for (x in 0..width) {
            val empty = x < width && x !in ink
            if (empty && start < 0) start = x
            if (!empty && start >= 0) {
                if (x - start > best.count()) best = start until x
                start = -1
            }
        }
        return best
    }

    /**
     * Right to left the words run right and the next copy follows on their left: well into a run, the gap between the
     * copies stands where the left to right gap stands, mirrored.
     */
    @Test fun rightToLeftRunningWordsRunRightWithTheNextCopyOnTheirLeft() {
        rows()
        compose.mainClock.advanceTimeBy(TickerPauseMs + 15_000)
        val ltr = title("ltr-long")
        val rtl = title("rtl-long")
        val ltrGap = ltr.widestGap()
        val rtlGap = rtl.widestGap()
        // The gap is TickerGap wide, far wider than a space between words.
        assertTrue("no gap left to right: $ltrGap", ltrGap.count() > (TickerGap * compose.density.density).toInt() / 2)
        val mirror = (ltr.width - 1 - ltrGap.last)..(ltr.width - 1 - ltrGap.first)
        assertTrue("gap $rtlGap, mirror of $ltrGap is $mirror",
            abs(rtlGap.first - mirror.first) <= 3 && abs(rtlGap.last - mirror.last) <= 3)
    }

    @Test fun rightToLeftNameStandsWhereALatinTitleStands() {
        rows(short)
        // The short words hold for TickerMessageMinMs, then fade to the name.
        compose.mainClock.advanceTimeBy(TickerMessageMinMs + TickerFadeMs + 500)
        val name = title("rtl")
        val plain = title("plain")
        assertEquals(plain.width to plain.height, name.width to name.height)
        assertEquals(plain.inkColumns(), name.inkColumns())
    }
}
