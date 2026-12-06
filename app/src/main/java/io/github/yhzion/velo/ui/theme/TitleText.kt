package io.github.yhzion.velo.ui.theme

import android.content.res.AssetManager
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.TerminalFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The code points of the Nerd Fonts icon sets: the Private Use Area blocks the patcher fills in OpenMono Nerd
 * (fonts/openmono-nerd/NERD-FONTS.md). The interface font has none of them.
 */
private val NerdFontIconBlocks = arrayOf(
    0xE000..0xE00A, // Pomicons
    0xE0A0..0xE0A3, 0xE0B0..0xE0C8, 0xE0CA..0xE0CA, 0xE0CC..0xE0D7, // Powerline and its extra symbols
    0xE200..0xE2A9, // Font Awesome Extension
    0xE300..0xE3E3, // Weather Icons
    0xE5FA..0xE6BB, // Seti-UI and Nerd Fonts' own
    0xE700..0xE958, // Devicons
    0xEA60..0xEC84, // Codicons
    0xED00..0xF2FF, // Font Awesome, with Fira Code's progress indicators
    0xF300..0xF385, // Font Logos
    0xF400..0xF533, // Octicons
    0xF0001..0xF1AF0, // Material Design Icons
)

/** Whether [codePoint] is a Nerd Fonts icon, which a title draws in the terminal's Nerd Font (#670). */
fun isNerdFontIcon(codePoint: Int): Boolean = NerdFontIconBlocks.any { codePoint in it }

/** The runs of Nerd Fonts icons in [text] as char ranges, one run for icons that follow each other. */
fun nerdFontIconRuns(text: String): List<IntRange> {
    val runs = mutableListOf<IntRange>()
    var i = 0
    while (i < text.length) {
        val point = text.codePointAt(i)
        val next = i + Character.charCount(point)
        if (isNerdFontIcon(point)) {
            val last = runs.lastOrNull()
            if (last != null && last.last + 1 == i) runs[runs.size - 1] = last.first until next else runs += i until next
        }
        i = next
    }
    return runs
}

/**
 * [text] without its Nerd Fonts icons, and without the spaces after each run of them: a tab's name for the places
 * that cannot draw them (strings, menus, what a screen reader says, a launcher's shortcut label), as omp's title was
 * named before #670. A text that is only icons gives "".
 */
fun withoutNerdFontIcons(text: String): String {
    val runs = nerdFontIconRuns(text)
    if (runs.isEmpty()) return text
    return buildString {
        var from = 0
        for (run in runs) {
            append(text, from, run.first)
            from = run.last + 1
            while (from < text.length && text[from].isWhitespace()) from++
        }
        append(text, from, text.length)
    }.trim()
}

/**
 * [title] with each run of Nerd Fonts icons in [icons] (the terminal's Nerd Font, as Rex draws them): the interface
 * font has no such icons. A title without one is the plain text, and [icons] is not asked for.
 */
fun titleText(title: String, icons: () -> SpanStyle): AnnotatedString {
    val runs = nerdFontIconRuns(title)
    if (runs.isEmpty()) return AnnotatedString(title)
    val style = icons()
    return buildAnnotatedString {
        append(title)
        for (run in runs) addStyle(style, run.first, run.last + 1)
    }
}

/**
 * A tab's or session's [title] as [titleText] makes it, for the title places of the sidebar, the overview and the
 * caption. The icons' font is read off the main thread the first time a title has an icon; until it is there, the
 * title is drawn plain.
 */
@Composable
fun rememberTitleText(title: String): AnnotatedString {
    val icons = if (remember(title) { nerdFontIconRuns(title).isNotEmpty() }) titleIcons(LocalContext.current.assets) else null
    return remember(title, icons) { if (icons == null) AnnotatedString(title) else titleText(title) { icons } }
}

/** The icons' style from [assets] ([readTitleIcons], read on an IO thread once per process), null until it is read. */
@Composable
private fun titleIcons(assets: AssetManager): SpanStyle? =
    produceState(titleIconsOf?.takeIf { it.first === assets }?.second, assets) {
        if (value == null) value = withContext(Dispatchers.IO) { readTitleIcons(assets) }
    }.value

@Volatile private var titleIconsOf: Pair<AssetManager, SpanStyle>? = null
private val titleIconsLock = Any()

/**
 * The icons' style from [assets], kept for the next caller with the same assets: OpenMono Nerd's regular face, from
 * the file the terminal shares (#482), no taller than the interface font so an icon leaves the title's line as it is.
 * Reads a 3 MB file the first time: never on the main thread. Titles that ask at once wait for one read.
 */
private fun readTitleIcons(assets: AssetManager): SpanStyle = synchronized(titleIconsLock) {
    titleIconsOf?.takeIf { it.first === assets }?.let { return@synchronized it.second }
    val face = GlyphRasterizer(assets).regularFaceOf(TerminalFont.OPENMONO_NERD)
    val text = Paint().apply { typeface = android.graphics.Typeface.DEFAULT; textSize = 1000f }.fontMetrics
    val icon = Paint().apply { typeface = face; textSize = 1000f }.fontMetrics
    val fit = minOf(1f, text.ascent / icon.ascent, text.descent / icon.descent)
    val style = SpanStyle(fontFamily = FontFamily(Typeface(face)), fontSize = if (fit < 1f) fit.em else TextUnit.Unspecified)
    titleIconsOf = assets to style
    style
}
