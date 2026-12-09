package io.github.yhzion.velo

import android.app.Application
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontStyle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class IosevkaFontTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val renderer = GlyphRasterizer(context.assets)

    private fun glyph(text: String, bold: Boolean = false, italic: Boolean = false, columns: Int = 1) = requireNotNull(
        renderer.rasterize(text.toByteArray(), bold, italic, 22, 42, columns)
    ) { "${renderer.font.id}: '$text' bold=$bold italic=$italic drew nothing" }

    private fun hasInk(glyph: ByteArray) = glyph.copyOfRange(4, glyph.size).any { it != 0.toByte() }

    @Test fun itsFourFacesLoadFromTheAssetsWithTheWeightsAndSlantsTheirNamesSay() {
        // The rasterizer selects Regular, Bold, Italic and BoldItalic by position, so each file must be the face its name says.
        val styles = listOf(
            400 to FontStyle.FONT_SLANT_UPRIGHT, 700 to FontStyle.FONT_SLANT_UPRIGHT,
            400 to FontStyle.FONT_SLANT_ITALIC, 700 to FontStyle.FONT_SLANT_ITALIC,
        )
        for ((asset, style) in TerminalFont.IOSEVKA.assets.zip(styles)) {
            val face = Font.Builder(context.assets, asset).build()
            assertEquals(asset, style.first, face.style.weight)
            assertEquals(asset, style.second, face.style.slant)
        }
    }

    @Test fun aGlyphOfEachStyleRasterizesFromTheFaceItsSlotNames() {
        renderer.font = TerminalFont.IOSEVKA
        val faces = TerminalFont.IOSEVKA.faceChoices()
        assertEquals(listOf("Regular", "Bold", "Italic", "Bold Italic"), faces.map { it.design })
        val automatic = listOf(glyph("g"), glyph("g", bold = true), glyph("g", italic = true), glyph("g", bold = true, italic = true))
        for (glyph in automatic) assertTrue("a glyph without ink", hasInk(glyph))
        assertEquals(4, automatic.map { it.contentHashCode() }.toSet().size)
        // Bold, Italic and Bold Italic drawn automatically are what their own faces draw when they are chosen for the slot.
        for (slot in FontSlot.entries) {
            val bold = slot.style and Typeface.BOLD != 0
            val italic = slot.style and Typeface.ITALIC != 0
            val drawn = glyph("g", bold = bold, italic = italic)
            renderer.setStyleFaces(mapOf(slot to faces.first { it.design.equals(slot.label, ignoreCase = true) }))
            assertArrayEquals(slot.name, drawn, glyph("g", bold = bold, italic = italic))
        }
    }

    @Test fun hangulIsDrawnFromTheBundledHangulFace() {
        // Iosevka has no Hangul: a syllable is D2Coding's, drawn as it is when D2Coding is the terminal font.
        for (bold in listOf(false, true)) {
            renderer.font = TerminalFont.IOSEVKA
            val syllable = glyph("한", bold = bold, columns = 2)
            assertTrue(hasInk(syllable))
            renderer.font = TerminalFont.D2CODING
            assertArrayEquals(syllable, glyph("한", bold = bold, columns = 2))
        }
    }
}
