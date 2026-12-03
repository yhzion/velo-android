package io.github.yhzion.velo

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class StyleGlyphTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val renderer = GlyphRasterizer(context.assets)

    private fun glyph(bold: Boolean, italic: Boolean) = requireNotNull(
        renderer.rasterize("g".toByteArray(), bold, italic, 22, 42, 1)
    )

    @Test fun eachSlotDrawsItsExactFaceWithoutChangingNormalMetricsOrTheOtherSlots() {
        val normal = glyph(false, false)
        val bold = glyph(true, false)
        val italic = glyph(false, true)
        val both = glyph(true, true)
        val height = renderer.lineHeight
        val faces = TerminalFont.JETBRAINS.faceChoices()
        val selections = mapOf(FontSlot.Bold to faces[2], FontSlot.Italic to faces[3], FontSlot.BoldItalic to faces[0])
        assertFalse(normal.contentEquals(both))
        assertFalse(bold.contentEquals(italic))
        renderer.setStyleFaces(selections)
        assertArrayEquals(normal, glyph(false, false))
        assertArrayEquals(italic, glyph(true, false))
        assertArrayEquals(both, glyph(false, true))
        assertArrayEquals(normal, glyph(true, true))
        assertEquals(height, renderer.lineHeight, 0f)
        renderer.setStyleFaces(selections - FontSlot.Italic)
        assertArrayEquals(italic, glyph(false, true))
        assertArrayEquals(normal, glyph(true, true))
    }

    @Test fun separatelyImportedFaceRestoresAndMissingCopyReturnsToAutomatic() {
        val catalog = TerminalFonts(context)
        val source = File.createTempFile("style", ".ttf", context.cacheDir)
        try {
            context.assets.open(TerminalFont.CASCADIA_CODE.assets[2]).use { input -> source.outputStream().use(input::copyTo) }
            val face = catalog.importFile(Uri.fromFile(source)).single().faceChoices().single()
            val prefs = FakePrefs()
            Settings(prefs, catalog::find).saveFace(FontSlot.Bold, face)
            val automatic = glyph(true, false)
            val restored = Settings(prefs, catalog::find)
            assertEquals(face.id, restored.styleFaces.getValue(FontSlot.Bold).id)
            renderer.setStyleFaces(restored.styleFaces)
            assertFalse(automatic.contentEquals(glyph(true, false)))
            check(requireNotNull(face.member?.file).delete())
            renderer.setStyleFaces(Settings(prefs, catalog::find).styleFaces)
            assertArrayEquals(automatic, glyph(true, false))
        } finally { source.delete() }
    }
}
