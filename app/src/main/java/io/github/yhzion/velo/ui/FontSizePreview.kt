package io.github.yhzion.velo.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import io.github.yhzion.velo.cellLineHeight
import io.github.yhzion.velo.effectiveLineHeight
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded
import kotlin.math.ceil

/** The colour of the branch in the sample: a prompt's own (canvas SetAppearance block). */
private val BranchColour = Color(0xFFC792EA)

/** The margin around a terminal grid in dp, which keeps text off the pane's rounded corners (HostConnection.pushDisplay). */
fun panePaddingDp(paneStyle: String): Float = if (paneStyle == "compact") 6f else 10f

/** What the terminal takes from a face: the advance of 'M' in em, and the cell height in em of the font size. */
private class FaceMetrics(val advance: Float, val lineHeight: Float)

private fun faceMetrics(face: Typeface): FaceMetrics {
    val paint = Paint().apply { typeface = face; textSize = 100f }
    // The width the rasterizer fits a glyph to, and its line height (GlyphRasterizer.lineHeight).
    return FaceMetrics(paint.measureText("M") / 100f, cellLineHeight(face))
}

// Two cells at size 24 and 3× pinch, with a small inset on each side.
internal val ZoomSampleWidth = 96.dp

/**
 * Under the Font size slider or beside [controls]: a few terminal lines in the terminal's font at the chosen size, as
 * the terminal draws them (each cell 0.6 of the size wide and as high as the font's line at the
 * size its 'M' fills that width, times the Line height factor, on the pane's black with its
 * padding), and how many columns and rows the focused pane holds at them.
 * Both follow the focused pane's pinch scale, so they show what that pane will show.
 */
@Composable
internal fun FontSizePreview(
    host: SettingsHost, pane: PaneText?, beside: Boolean,
    controls: @Composable (inlinePreview: (@Composable () -> Unit)?) -> Unit,
) {
    val settings = host.settings
    val font = settings.font
    val rasterizer = host.rasterizer
    val loaded by key(font.id) {
        produceState<Result<Typeface>?>(null) {
            value = offMain(host.io) { runCatching { synchronized(rasterizer) { rasterizer.regularFaceOf(font) } } }
        }
    }
    val face = loaded?.getOrNull()
    val failure = if (loaded?.isFailure == true) "Velo couldn't load the preview of ${font.label}." else null
    val metrics = remember(face) { face?.let(::faceMetrics) }
    val density = LocalDensity.current
    // A pane on the terminal's black, which the app's appearance never changes (#1113 moves only the backdrop).
    val backdrop = VeloPalettes.dark.backdrop
    val sizes = VeloTheme.sizes
    val pad = panePaddingDp(settings.paneStyle)
    val shown = fontSizeValue(settings.fontSize)
    // The focused pane's text size in px, its pinch scale with it, else the setting's; in the
    // terminal's own linear sp ([AppController] pxPerSp), not Compose's, which grows large text less.
    val fontPx = pane?.fontPx ?: (settings.fontSize * density.density * density.fontScale).coerceAtLeast(4f)
    // The line height the core uses: the face's own, or the rasterizer's while the face loads or failed to, scaled by
    // the person's Line height factor (#907) as every core is sent it.
    val fontLineHeight = metrics?.lineHeight ?: remember(font.id) { rasterizer.lineHeight }
    val lineHeight = effectiveLineHeight(fontLineHeight, settings.lineHeightScale)
    val cellW = ceil(fontPx * 0.6f)
    val cellH = ceil(fontPx * lineHeight)
    val inset = VeloTheme.space.s6
    val shape = rounded(VeloTheme.radii.small)
    // As tall as two sample lines at the top of the Line height slider's range (#907), so that the box keeps
    // its height and the rows under it hold still while the slider moves; the lines in it keep the terminal's own height.
    val tallest = ceil(fontPx * effectiveLineHeight(fontLineHeight, LineHeightScaleRange.endInclusive))
    val least = with(density) { (tallest * 2).toDp() } + inset * 2
    val sampleBox = @Composable {
        val side = if (beside) VeloTheme.space.s4 else VeloTheme.space.s14
        BoxWithConstraints(
            Modifier.fillMaxWidth().testTag("appearance-font-sample").heightIn(min = least).clip(shape).background(backdrop.surface)
                .border(sizes.edge, VeloTheme.surface.divider, shape).padding(horizontal = side, vertical = inset)
                .clearAndSetSemantics {
                    if (failure != null) liveRegion = LiveRegionMode.Polite
                    contentDescription = failure ?: if (face == null) "Loading preview…" else "Preview of ${font.label} at $shown"
                },
            contentAlignment = if (beside) Alignment.Center else Alignment.TopStart,
        ) {
            if (failure != null) {
                Text(failure, style = VeloTheme.type.caption, color = VeloPalettes.dark.sheet.dangerText)
            } else if (face != null && metrics != null) {
                val accent = VeloPalettes.dark.chrome.accent // Sample content on terminal black.
                val style = TextStyle(
                    fontFamily = remember(face) { FontFamily(face) },
                    // As the rasterizer does: the face's 'M' fills a cell, and a line is a cell high.
                    // px.toSp() undoes Compose's own scaling, so the px come out as the terminal's.
                    fontSize = with(density) { (cellW / metrics.advance.coerceAtLeast(0.1f)).toSp() },
                    lineHeight = with(density) { cellH.toSp() },
                )
                // Shorten the example, keeping the actual face and cell size. Wrapping to a third
                // line would move the slider below it while the line height is being adjusted.
                val measure = rememberTextMeasurer()
                val available = constraints.maxWidth
                val sample = remember(available, measure, style, accent, backdrop.secondary) {
                    fun example(dir: String, branch: String, names: String, glyphs: String) = buildAnnotatedString {
                        withStyle(SpanStyle(color = accent)) { append(dir) }
                        withStyle(SpanStyle(color = BranchColour)) { append(branch) }
                        withStyle(SpanStyle(color = backdrop.secondary)) { append("$ ") }
                        append("ls\n")
                        withStyle(SpanStyle(color = accent)) { append(names) }
                        append(glyphs)
                    }
                    sequenceOf(
                        example("~/src/web", " main", "app  docs  native", "  0O 1lI 한글"),
                        example("~/src", " main", "app", "  0O 1lI 한글"),
                        example("~", "", "app", "  0O"),
                        example("", "", "app", ""),
                        buildAnnotatedString { append("ls\n0O") },
                    ).firstOrNull { measure.measure(it, style, softWrap = false).size.width <= available }
                        ?: buildAnnotatedString { append("0\nO") }
                }
                Text(sample, Modifier.testTag("appearance-font-lines"), color = backdrop.text,
                    maxLines = 2, softWrap = false, style = style)
            }
        }
    }
    val gridSize = @Composable {
        val paneSize = pane?.paneSize
        if (paneSize != null) {
            val grid = gridFit(paneSize.width, paneSize.height, fontPx, lineHeight, pad * density.density)
            Text(
                "About ${grid.cols} columns × ${grid.rows} rows in the current pane",
                Modifier.padding(top = VeloTheme.space.s2).testTag("appearance-font-grid"), style = VeloTheme.type.caption,
                color = VeloTheme.surface.secondary,
            )
        }
    }
    val inlinePreview = @Composable {
        Column(Modifier.fillMaxWidth()) {
            sampleBox()
            gridSize()
        }
    }
    // Only the sample moves. The controls keep the same composition and the focused slider
    // stays attached when a resize or larger type puts the sample back between the sliders.
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f).padding(end = if (beside) VeloTheme.space.s8 else 0.dp)) {
                controls(if (beside) null else inlinePreview)
                // Beside the preview the control column has room under its last row; keeping the caption there
                // instead of under the whole row saves the page a caption's height in the no-scroll budget.
                if (beside) gridSize()
            }
            if (beside) Column(Modifier.width(ZoomSampleWidth).align(Alignment.CenterVertically)) { sampleBox() }
        }
    }
}
