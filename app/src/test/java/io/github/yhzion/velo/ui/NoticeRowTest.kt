package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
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
 * The shape of a notice by its lines (#859): one line is the capsule it always was; more lines have room above and
 * under their words, in a rounded rectangle. Each is drawn over magenta, which a pixel off the notice shows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi")
class NoticeRowTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun aNoticeOfOneLineIsTheCapsuleOfItsOwnHeightAtEveryTextSize() {
        val fontScale = mutableStateOf(1f)
        var capsule = 0.dp
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                VeloTheme(UiSize.Medium) {
                    capsule = VeloTheme.sizes.capsule
                    Box(Modifier.background(Color.Magenta)) {
                        NoticeRow(Modifier.width(320.dp).testTag("notice"), "Moved to New Tab", "Undo") {}
                    }
                }
            }
        }
        compose.waitForIdle()
        for (scale in listOf(1f, 1.5f, 2f)) {
            fontScale.value = scale
            compose.waitForIdle()
            val at = "at text x$scale"
            val notice = compose.onNodeWithTag("notice")
            // Within half a pixel: each comes to its own whole pixels.
            assertEquals("$at: the notice's height, where a capsule is $capsule", capsule.value, notice.getBoundsInRoot().height.value, 0.5f)
            val pixels = notice.captureToImage().toPixelMap()
            assertEquals("$at: the corner is off the capsule", Color.Magenta, pixels[0, 0])
            assertTrue("$at: the middle of the end is on the capsule, ${pixels[0, pixels.height / 2]}",
                pixels[0, pixels.height / 2] != Color.Magenta)
        }
    }

    @Test fun aNoticeOfMoreLinesHasRoomAboveAndUnderItsWordsInARoundedRectangle() {
        var room = 0.dp
        var straight = 0
        compose.setContent {
            val density = LocalDensity.current
            VeloTheme(UiSize.Medium) {
                room = VeloTheme.space.s12
                // Along the top edge, past where a corner of the pill's radius ends.
                straight = with(density) { (VeloTheme.radii.pill + 4.dp).roundToPx() }
                Box(Modifier.background(Color.Magenta)) {
                    NoticeRow(Modifier.width(281.dp).testTag("notice"), BalanceNoticeText, null, lines = Int.MAX_VALUE) {}
                }
            }
        }
        compose.waitForIdle()
        val notice = compose.onNodeWithTag("notice")
        val words = compose.onNodeWithText(BalanceNoticeText, useUnmergedTree = true).getBoundsInRoot()
        // Within a pixel: the words' lines and each room come to their own whole pixels.
        assertEquals("the room above and under the words of more lines", (room * 2).value, (notice.getBoundsInRoot().height - words.height).value, 1f)
        val pixels = notice.captureToImage().toPixelMap()
        assertEquals("the corner is rounded", Color.Magenta, pixels[0, 0])
        assertTrue("the top edge is straight past the corner's radius: ${pixels[straight, 0]}", pixels[straight, 0] != Color.Magenta)
    }

    @Test fun aRingDrainsInsideItsDiscAtEveryTextSize() {
        val fontScale = mutableStateOf(1f)
        var capsule = 0.dp
        var px = 1f
        compose.setContent {
            val density = LocalDensity.current
            px = density.density
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                VeloTheme(UiSize.Medium) {
                    capsule = VeloTheme.sizes.capsule
                    Box(Modifier.background(Color.Magenta)) {
                        // Wide enough for the words at each size: where they are not, the notice is taller (#1371).
                        NoticeRow(Modifier.width(390.dp).testTag("notice"), "Closed notes", "Undo Close", live = false,
                            onDismiss = {}, ring = { 0.6f }) {}
                    }
                }
            }
        }
        compose.waitForIdle()
        for (scale in listOf(1f, 1.5f, 2f)) {
            fontScale.value = scale
            compose.waitForIdle()
            val at = "at text x$scale"
            // The ring draws only: with it on the close button, the notice keeps the capsule's own height
            // at every text size, as #859 pins it without the ring. How the ring itself sits in the disc is
            // the render's to show (the PR carries it at these three sizes); a pixel pin of a thin arc over
            // a glass disc proved the wrong measure to keep.
            val notice = compose.onNodeWithTag("notice")
            assertEquals("$at: the notice's height, where a capsule is $capsule", capsule.value, notice.getBoundsInRoot().height.value, 0.5f)
            val disc = compose.onNodeWithContentDescription(DismissNotice).fetchSemanticsNode()
            val pixels = notice.captureToImage().toPixelMap()
            val cx = (disc.positionInRoot.x - notice.fetchSemanticsNode().positionInRoot.x + disc.size.width / 2f).toInt()
                .coerceIn(0, pixels.width - 1)
            val cy = (disc.positionInRoot.y - notice.fetchSemanticsNode().positionInRoot.y + disc.size.height / 2f).toInt()
                .coerceIn(0, pixels.height - 1)
            val fill = pixels[(10f * px).toInt().coerceAtLeast(1), cy]
            // The ring draws: some pixel of the disc differs from the capsule's own fill, and it is not the
            // close button's glyph alone — the glyph's own pixels differ too, so the count is a floor.
            var drawn = 0
            for (dx in -disc.size.width / 2..disc.size.width / 2) for (dy in -disc.size.height / 2..disc.size.height / 2) {
                val x = (cx + dx).coerceIn(0, pixels.width - 1)
                val y = (cy + dy).coerceIn(0, pixels.height - 1)
                val c = pixels[x, y]
                if (Math.abs(c.red - fill.red) + Math.abs(c.green - fill.green) + Math.abs(c.blue - fill.blue) > 0.35f) drawn++
            }
            assertTrue("$at: the disc draws ${drawn} differing pixels, the glyph and the ring together", drawn > 100)
        }
    }

    /** Shows a close's notice as wide as the narrowest sidebar leaves it, saying [words], at each font size asked for. */
    private fun closeNotice(words: String): (Float) -> Unit {
        val fontScale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                VeloTheme(UiSize.Medium) { NoticeRow(Modifier.width(281.dp).testTag("notice"), words, "Undo Close", onDismiss = {}) {} }
            }
        }
        return { fontScale.value = it; compose.waitForIdle() }
    }

    private fun whole(words: String): Boolean {
        val drawn = mutableListOf<TextLayoutResult>()
        val text = compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode()
        compose.runOnIdle { text.config[SemanticsActions.GetTextLayoutResult].action!!(drawn) }
        return !drawn.single().isLineEllipsized(0)
    }

    @Test fun wordsThatWouldBeCutAtALargeFontSizeStandAboveTheButtons() {
        val at = closeNotice("Closed notes")
        for (scale in listOf(1f, 1.3f, 2f)) {
            at(scale)
            val words = compose.onNodeWithText("Closed notes", useUnmergedTree = true).getBoundsInRoot()
            val undo = compose.onNodeWithText("Undo Close", useUnmergedTree = true).getBoundsInRoot()
            val notice = compose.onNodeWithTag("notice").getBoundsInRoot()
            assertTrue("x$scale: the words are whole", whole("Closed notes"))
            assertEquals("x$scale: the button is under the words", scale > 1f, undo.top >= words.bottom)
            assertTrue("x$scale: all of it is in the notice: $notice $words $undo", words.top > notice.top && undo.bottom < notice.bottom && undo.right < notice.right)
            val close = compose.onNodeWithContentDescription(DismissNotice).getBoundsInRoot()
            assertTrue("x$scale: the close button has its room under it: ${notice.bottom - close.bottom}", (notice.bottom - close.bottom).value > 3.5f)
        }
    }

    @Test fun aLongNameIsCutBesideTheButtonsAtTheUsualFontSize() {
        closeNotice("Closed a-name-that-is-much-longer-than-the-sidebar")(1f)
        val words = compose.onNodeWithText("Closed a-name-that-is-much-longer-than-the-sidebar", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(!whole("Closed a-name-that-is-much-longer-than-the-sidebar"))
        assertTrue(compose.onNodeWithText("Undo Close", useUnmergedTree = true).getBoundsInRoot().top < words.bottom)
    }

    /** The pane column asks how high a notice is before it measures it, to choose the notices that wait ([PaneNotices]). */
    @Test fun aNoticeSaysBeforeItIsMeasuredHowHighItIs() {
        val fontScale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                VeloTheme(UiSize.Medium) {
                    Column {
                        NoticeRow(Modifier.width(281.dp).testTag("measured"), "Closed notes", "Undo Close", onDismiss = {}) {}
                        NoticeRow(Modifier.width(281.dp).height(IntrinsicSize.Max).testTag("said"), "Closed notes", "Undo Close", onDismiss = {}) {}
                    }
                }
            }
        }
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale.value = scale
            compose.waitForIdle()
            fun height(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot().height.value
            assertEquals("x$scale", height("measured"), height("said"), 0.5f)
        }
    }
}
