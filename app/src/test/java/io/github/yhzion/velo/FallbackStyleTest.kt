package io.github.yhzion.velo

import android.app.Application
import android.graphics.Typeface
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * A glyph the terminal font lacks keeps the style of its text (#858): it comes from the stock fallback's face of that
 * style, or is emboldened or slanted when the face that draws it has no such design. A rasterization is read by its
 * ink and its lean, and two are called the same drawing when they disagree on little of their ink, not bit for bit.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class FallbackStyleTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val renderer = GlyphRasterizer(context.assets)

    /** A Han character only D2Coding has among the bundled fonts: the system's face draws it for the others. */
    private val han = "漢"

    /** A character JetBrains Mono has in four designs and Cascadia Code lacks. */
    private val turnedDigit = "\u218A"

    private val styles = listOf(false to false, true to false, false to true, true to true)

    /** What a rasterized A8 glyph looks like. Its header is `u16 width`, `i16 offsetX`, then `width` bytes a row (#352). */
    private class Drawing(glyph: ByteArray, private val rows: Int) {
        private val width = (glyph[0].toInt() and 0xFF) or ((glyph[1].toInt() and 0xFF) shl 8)
        private val pixels = glyph.copyOfRange(4, glyph.size)

        private fun alpha(x: Int, y: Int) = pixels[y * width + x].toInt() and 0xFF

        /** The alpha of every pixel that is more than faint. */
        val ink = pixels.sumOf { (it.toInt() and 0xFF).takeIf { it > 20 }?.toLong() ?: 0L }

        /** Where the ink of a row band has its centre, in pixels from the left. */
        private fun centre(band: IntRange): Float {
            var weighted = 0f
            var weight = 0L
            for (y in band) for (x in 0 until width) alpha(x, y).takeIf { it > 20 }?.let { weighted += x * it; weight += it }
            return if (weight == 0L) Float.NaN else weighted / weight
        }

        /** How far the ink of the upper third of the glyph's rows stands to the right of that of the lower third, in pixels. */
        val lean = run {
            val inked = (0 until rows).filter { y -> (0 until width).any { alpha(it, y) > 20 } }
            val first = inked.first()
            val last = inked.last()
            val third = (last - first) / 3
            centre(first..first + third) - centre(last - third..last)
        }

        /** How much this drawing and [other] disagree, pixel by pixel from the left, as a share of their ink: 0 for the same drawing. */
        fun differenceFrom(other: Drawing): Float {
            var disagree = 0L
            var ink = 0L
            for (i in 0 until rows * minOf(width, other.width)) {
                val a = alpha(i % width, i / width)
                val b = other.alpha(i % other.width, i / other.width)
                disagree += abs(a - b)
                ink += maxOf(a, b)
            }
            return disagree.toFloat() / ink
        }
    }

    private fun drawing(text: String, bold: Boolean = false, italic: Boolean = false, columns: Int = 1): Drawing {
        val glyph = requireNotNull(renderer.rasterize(text.toByteArray(), bold, italic, 22, 42, columns)) {
            "'$text' bold=$bold italic=$italic drew nothing"
        }
        return Drawing(glyph, 42)
    }

    /** The two drawings are called the same when they disagree on at most a twentieth of their ink. */
    private fun assertSameDrawing(what: String, expected: Drawing, actual: Drawing) {
        val differ = expected.differenceFrom(actual)
        assertTrue("$what: the drawings differ on ${"%.3f".format(differ)} of their ink", differ <= 0.05f)
    }

    @Test fun aHanCharacterInBoldTextIsEmboldenedBesideTheBoldLatinOfAFontWithABoldFace() {
        for (font in listOf(TerminalFont.JETBRAINS, TerminalFont.CASCADIA_CODE, TerminalFont.OPENMONO)) {
            renderer.font = font
            val latin = drawing("M", bold = true).ink.toFloat() / drawing("M").ink
            val cjk = drawing(han, bold = true, columns = 2).ink.toFloat() / drawing(han, columns = 2).ink
            assertTrue("${font.label}: its Latin gained only ${"%.2f".format(latin)} in bold", latin > 1.1f)
            assertTrue("${font.label}: its Han character gained only ${"%.2f".format(cjk)} in bold", cjk > 1.2f)
        }
    }

    @Test fun aHanCharacterInItalicTextLeansBesideTheItalicLatinOfAFontWithAnItalicFace() {
        for (font in listOf(TerminalFont.JETBRAINS, TerminalFont.CASCADIA_CODE, TerminalFont.OPENMONO)) {
            renderer.font = font
            val latin = drawing("M", italic = true).lean - drawing("M").lean
            val cjk = drawing(han, italic = true, columns = 2).lean - drawing(han, columns = 2).lean
            assertTrue("${font.label}: its Latin leans only ${"%.1f".format(latin)} px in italic", latin > 1f)
            assertTrue("${font.label}: its Han character leans only ${"%.1f".format(cjk)} px in italic", cjk > 2f)
        }
    }

    @Test fun aCharacterTheFontLacksIsWhatTheStockFallbackDrawsInThatStyle() {
        renderer.font = TerminalFont.JETBRAINS
        val stock = styles.map { (bold, italic) -> drawing(turnedDigit, bold, italic) }
        assertTrue("the stock font's bold drew an ink of ${stock[1].ink} against regular ${stock[0].ink}", stock[1].ink > stock[0].ink * 1.2f)
        assertTrue("the stock font's italic leans only ${"%.2f".format(stock[2].lean - stock[0].lean)} px",
            stock[2].lean - stock[0].lean > 2f)
        renderer.font = TerminalFont.CASCADIA_CODE
        for (i in styles.indices) {
            val (bold, italic) = styles[i]
            assertSameDrawing("bold=$bold italic=$italic", stock[i], drawing(turnedDigit, bold, italic))
        }
    }

    @Test fun aGlyphTheFontItselfDrawsKeepsItsDesignAndTheSynthesisOfAStyleItLacks() {
        // A design of the text's style is drawn as it is: as the slot draws it when that design is chosen for it.
        renderer.font = TerminalFont.CASCADIA_CODE
        val faces = TerminalFont.CASCADIA_CODE.faceChoices()
        for ((slot, design) in listOf(FontSlot.Bold to "Bold", FontSlot.Italic to "Italic")) {
            val bold = slot.style and Typeface.BOLD != 0
            val italic = slot.style and Typeface.ITALIC != 0
            val automatic = drawing("g", bold, italic)
            renderer.setStyleFaces(mapOf(slot to faces.first { it.design.equals(design, ignoreCase = true) }))
            assertSameDrawing(design, automatic, drawing("g", bold, italic))
        }
        // A style the font lacks is still synthesized for its own glyphs: the system's monospace has neither.
        renderer.setStyleFaces(emptyMap())
        renderer.font = TerminalFont.SYSTEM
        val regular = drawing("g")
        val bold = drawing("g", bold = true)
        val italic = drawing("g", italic = true)
        assertTrue("bold drew an ink of ${bold.ink} against regular ${regular.ink}", bold.ink > regular.ink * 1.2f)
        assertTrue("italic leans ${"%.1f".format(italic.lean)} px against regular ${"%.1f".format(regular.lean)} px",
            italic.lean - regular.lean > 2f)
    }

    @Test fun hangulIsStillTheBundledHangulFaceInEveryStyle() {
        val other = TerminalFont.IOSEVKA // Without Hangul of its own, and with D2Coding's advance of M, so both draw a syllable at one size.
        for ((bold, italic) in styles) {
            renderer.font = TerminalFont.D2CODING
            val own = drawing("한", bold, italic, columns = 2)
            renderer.font = other
            assertSameDrawing("${other.label} bold=$bold italic=$italic", own, drawing("한", bold, italic, columns = 2))
        }
    }

    @Test fun anImportedFontsFallbackGlyphIsWhatTheStockFallbackDrawsInThatStyle() {
        val source = File.createTempFile("face", ".ttf", context.cacheDir)
        try {
            // Cascadia Code Bold on its own: an imported family of one file, with JetBrains Mono's advance of M, so that
            // both draw a character of the stock fallback at one size.
            context.assets.open(TerminalFont.CASCADIA_CODE.assets[1]).use { input -> source.outputStream().use(input::copyTo) }
            val imported = TerminalFonts(context).importFile(Uri.fromFile(source)).single()
            renderer.font = TerminalFont.JETBRAINS
            val stock = styles.map { (bold, italic) -> drawing(turnedDigit, bold, italic) }
            renderer.font = imported
            for (i in styles.indices) {
                val (bold, italic) = styles[i]
                assertSameDrawing("imported bold=$bold italic=$italic", stock[i], drawing(turnedDigit, bold, italic))
            }
        } finally {
            source.delete()
        }
    }

    @Test fun anExplicitFaceGivesTheCharactersItLacksItsOwnDesignNotTheStyleOfTheText() {
        renderer.font = TerminalFont.CASCADIA_CODE
        val faces = TerminalFont.CASCADIA_CODE.faceChoices()
        val regular = drawing(turnedDigit)
        val boldItalic = drawing(turnedDigit, bold = true, italic = true)
        // The slot draws the design chosen as it is, so a character it lacks follows that design, not the text's style.
        renderer.setStyleFaces(mapOf(FontSlot.BoldItalic to faces.first { it.design.equals("Regular", ignoreCase = true) }))
        assertSameDrawing("an upright design behind bold italic text", regular, drawing(turnedDigit, bold = true, italic = true))
        renderer.setStyleFaces(mapOf(FontSlot.BoldItalic to faces.first { it.design.equals("Bold Italic", ignoreCase = true) }))
        assertSameDrawing("a bold italic design behind bold italic text", boldItalic, drawing(turnedDigit, bold = true, italic = true))
    }
}
