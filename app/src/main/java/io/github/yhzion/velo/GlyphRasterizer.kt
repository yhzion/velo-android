package io.github.yhzion.velo

import android.content.SharedPreferences
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.graphics.fonts.SystemFonts
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.graphics.text.TextRunShaper
import android.os.Build
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.ceil
import java.util.Locale

/**
 * Renders one grapheme into a bitmap for the core's glyph atlas.
 * Returns a 4-byte little-endian header (`w: u16`, `offsetX: i16`) followed by A8 (`w*h` bytes) for
 * text glyphs or premultiplied RGBA8888 (`w*h*4` bytes) for color emoji, or null when no face covers
 * the grapheme. Italic glyphs may widen past the cell so overhanging strokes are not clipped (#352).
 * The core distinguishes formats by pixel payload length.
 *
 * The bundled font files and the faces of every selectable font are read and made once per process and shared by every
 * rasterizer, the terminal's and the font list's (#482). Android keeps a typeface that drew text in its own
 * caches after Velo drops it, so a file read again for a later selection only added a copy, and switching fonts
 * grew the heap until it ran out. What stays is bounded by the fonts on the list.
 *
 * Font size and baseline depend only on (cellW, cellH) and come from the terminal font's
 * regular face, so Latin, Hangul, symbols and emoji share one size and one baseline. A glyph
 * from a fallback face is centered in its cell and scaled down when it is wider than the cell.
 *
 * A glyph the terminal font lacks is looked for in the stock fallback of the text's style, JetBrains Mono's face of
 * the same weight and slant, and then in the system's fonts. When the face that draws it has no design of the text's
 * style, the paint emboldens or slants it as it does a terminal font without that style; an installed or imported
 * font leaves its missing styles to Typeface.create (#858).
 */
class GlyphRasterizer(private val assets: AssetManager) {
    /** Which styles a face set draws with its own designs; the paint emboldens or slants the rest. */
    private data class Designs(val bold: Boolean, val italic: Boolean)

    /**
     * The faces of one font by Typeface style bits (NORMAL, BOLD, ITALIC, BOLD_ITALIC), each made when first asked
     * for: the first frame needs only the regular face, for the line height, and a bundled face reads its file (#336).
     */
    private class Faces(private val make: (style: Int) -> Typeface) {
        private val made = arrayOfNulls<Typeface>(4)

        @Synchronized
        operator fun get(style: Int): Typeface = made[style] ?: make(style).also { made[style] = it }
    }

    /** A bundled font file, read once per process: [files] is shared by every rasterizer, and other callers wait for that read ([prefetch], #336). */
    private fun file(path: String): Font = file(assets, path)

    // Keep Hangul coverage stable across vendors. Select these faces only for Hangul,
    // since their Latin and symbol glyphs overlap with the user's preferred code font.
    // Loaded on first use: the font list's own rasterizer may never draw Hangul.
    private val korean: Faces get() = faces(TerminalFont.D2CODING)
    private val koreanDesigns = designs(TerminalFont.D2CODING)

    private var mono: Faces = faces(TerminalFont.JETBRAINS)
    private var monoDesigns = designs(TerminalFont.JETBRAINS)

    private class Override(val face: TerminalFace, make: () -> Typeface) {
        // If Android cannot open this face, use Automatic until the next selection.
        val typeface by lazy { try { make() } catch (_: Exception) { null } }
    }
    private val overrides = arrayOfNulls<Override>(4)

    @Synchronized
    fun setStyleFaces(selected: Map<FontSlot, TerminalFace>) {
        for (slot in FontSlot.entries) {
            val face = selected[slot]
            if (face !== overrides[slot.style]?.face) overrides[slot.style] = face?.let {
                Override(it) { exactFace(it) }
            }
        }
    }

    private fun exactFace(face: TerminalFace): Typeface = when {
        // The slot draws the chosen design as it is, so a glyph it lacks takes the stock fallback of that design.
        face.asset != null -> bundledFace(assets, face.asset, face.style)
        face.member != null -> memberFaces.computeIfAbsent(face.id) {
            withFallbacks(assets, FontFamily.Builder(face.member).build(), SYMBOL_FALLBACK[face.style])
        }
        else -> faces(TerminalFont.SYSTEM)[Typeface.NORMAL]
    }

    // Drawn only for an emoji, on the render thread: made then from the shared file, one typeface per rasterizer.
    private val emoji: Typeface by lazy {
        Typeface.CustomFallbackBuilder(FontFamily.Builder(file(EMOJI)).build()).setSystemFallback("sans-serif").build()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        fontFeatureSettings = "'calt' 1, 'liga' 1"
        // Han and Hangul share code points across CJK faces; pick the Korean one.
        textLocale = Locale.KOREAN
    }

    private val textBounds = Rect()
    private var metricsKey = -1L
    private var textSize = 0f
    private var baseline = 0f
    private var capHeight = 0f

    var font: TerminalFont = TerminalFont.JETBRAINS
        @Synchronized set(value) {
            if (field == value) return
            field = value
            mono = faces(value)
            monoDesigns = designs(value)
            metricsKey = -1L
        }

    val regularFace: Typeface get() = mono[Typeface.NORMAL]

    /** The regular face [font] would draw with, without making it the terminal's font: a font list shows each font in itself. */
    fun regularFaceOf(font: TerminalFont): Typeface = faces(font)[Typeface.NORMAL]

    /** The cell height the core should use, in em of its font size: see [cellLineHeight]. */
    val lineHeight: Float
        @Synchronized get() = cellLineHeight(mono[Typeface.NORMAL])

    /**
     * Reads ahead the selected regular face (needed for line height), then the Powerline and emoji fallbacks
     * and the other styles. A file already read, by this or another rasterizer, is not read again. Failed reads
     * are left to fail at use time.
     */
    fun prefetch(fontAssets: List<String>) {
        for (path in (fontAssets.take(1) + SYMBOL_FALLBACK + EMOJI + fontAssets.drop(1)).distinct()) runCatching { file(path) }
    }

    /** A bundled font has the styles it ships; an installed or imported one is completed by Typeface.create. */
    private fun designs(font: TerminalFont) = when {
        font.assets.isNotEmpty() -> Designs(bold = font.assets.size >= 2, italic = font.assets.size >= 4)
        font.faces.isNotEmpty() -> Designs(bold = true, italic = true)
        else -> Designs(bold = false, italic = false)
    }

    /**
     * The faces of [font] by style, made once per process and shared by every rasterizer, whatever the font: a
     * bundled one from its files, the system's monospace from its own file, and an installed or imported one from
     * its [TerminalFont.faces]. A set outlives the rasterizer that made it, so its builders are the companion's and
     * take the application's [assets] alone: nothing a set keeps leads back to a rasterizer.
     */
    private fun faces(font: TerminalFont): Faces {
        val appAssets = assets
        return faceSets.computeIfAbsent(font.id) {
            when {
                font.assets.isNotEmpty() -> bundledFaces(appAssets, font)
                font == TerminalFont.SYSTEM -> systemFaces(appAssets)
                else -> installedFaces(appAssets, font)
            }
        }
    }

    private companion object {
        val exactDesign = Designs(bold = true, italic = true) // Never synthesize styles on an explicit face.
        /**
         * The stock fallback for symbols, one face for each Typeface style: JetBrains Mono's Regular, Bold, Italic and
         * BoldItalic, so that a glyph the terminal font lacks is looked for in a design of the text's own weight and
         * slant (#858).
         */
        val SYMBOL_FALLBACK = TerminalFont.JETBRAINS.assets
        const val EMOJI = "fonts/Noto-COLRv1.ttf"
        /**
         * Each bundled font file, read once per process by whichever rasterizer asks first (#336, #482). It stays
         * read: Android keeps a typeface that drew text in its own caches, so reading the file again adds a copy.
         */
        private val files = ConcurrentHashMap<String, Lazy<Font>>()

        /** The faces of each font by [TerminalFont.id], made once per process and shared by every rasterizer (#482). */
        private val faceSets = ConcurrentHashMap<String, Faces>()

        // Shared by automatic styles and explicit overrides; switching slots must not rebuild a typeface.
        private val bundledTypefaces = ConcurrentHashMap<Pair<String, Int>, Typeface>()
        private val memberFaces = ConcurrentHashMap<String, Typeface>()

        /**
         * [path]'s typeface: its file, then the stock fallback face of [fallbackStyle] unless that is [path] itself,
         * then the system's fonts.
         */
        private fun bundledFace(assets: AssetManager, path: String, fallbackStyle: Int): Typeface =
            bundledTypefaces.computeIfAbsent(path to fallbackStyle) {
                withFallbacks(assets, FontFamily.Builder(file(assets, path)).build(), SYMBOL_FALLBACK[fallbackStyle].takeUnless { it == path })
            }

        private fun file(assets: AssetManager, path: String): Font = files.computeIfAbsent(path) { lazy { Font.Builder(assets, path).build() } }.value

        /** [family] first, then the stock fallback face [symbolFallback] when there is one, then the system's fonts. */
        private fun withFallbacks(assets: AssetManager, family: FontFamily, symbolFallback: String?): Typeface =
            Typeface.CustomFallbackBuilder(family)
                .apply { if (symbolFallback != null) addCustomFallback(FontFamily.Builder(file(assets, symbolFallback)).build()) }
                .setSystemFallback("sans-serif").build()

        /**
         * The faces of a bundled [font] by style. A missing italic reuses the upright face of the same weight,
         * and each asset is loaded once however many styles share it. The stock fallback a face carries is chosen
         * by [fallbackStyle].
         */
        private fun bundledFaces(assets: AssetManager, font: TerminalFont): Faces {
            return Faces { style ->
                val own = when (font.assets.size) {
                    4 -> style
                    2 -> style and Typeface.BOLD
                    else -> 0
                }
                bundledFace(assets, font.assets[own], fallbackStyle(own, style))
            }
        }

        /**
         * The style of the stock fallback a face of design [own] carries for text of [style]: the text's own, so that
         * a glyph the face lacks keeps the text's weight and slant. API 30 cannot say which face drew a glyph, so there
         * the paint gives a terminal font's missing styles to every glyph it draws, and a font without the style asked
         * for carries the fallback of the design it draws with.
         */
        private fun fallbackStyle(own: Int, style: Int) =
            if (own == style || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) style else own

        /** The system's monospace from its own file: vendors replace what the "monospace" family name resolves to. */
        private fun systemFaces(assets: AssetManager): Faces {
            val mono by lazy { SystemFonts.getAvailableFonts().firstOrNull { it.file?.name == "DroidSansMono.ttf" } }
            // DroidSansMono has one regular face, so the stock fallback of a style is chosen as for a font without it.
            return Faces { style ->
                val file = mono
                if (file == null) Typeface.MONOSPACE
                else withFallbacks(assets, FontFamily.Builder(file).build(), SYMBOL_FALLBACK[fallbackStyle(Typeface.NORMAL, style)])
            }
        }

        /** An installed or imported font, whose files [Typeface.create] completes with the styles it lacks. */
        private fun installedFaces(assets: AssetManager, font: TerminalFont): Faces {
            val members by lazy { font.faces.distinctBy { it.style } }
            return Faces { style ->
                val builder = FontFamily.Builder(members.first())
                members.drop(1).forEach(builder::addFont)
                // A file that lacks the style is completed by Typeface.create, so the stock fallback keeps the style asked for.
                Typeface.create(withFallbacks(assets, builder.build(), SYMBOL_FALLBACK[style]), style)
            }
        }

        /** 4-byte little-endian header: `u16 width`, `i16 offsetX` (#352). */
        const val HEADER_BYTES = 4
        /** Largest glyph width `Atlas.Plane.place` accepts (`page_size - 1`). */
        private const val MAX_GLYPH_WIDTH = 1023

        fun writeHeader(dst: ByteArray, width: Int, offsetX: Int) {
            dst[0] = (width and 0xFF).toByte()
            dst[1] = ((width ushr 8) and 0xFF).toByte()
            dst[2] = (offsetX and 0xFF).toByte()
            dst[3] = ((offsetX ushr 8) and 0xFF).toByte()
        }
    }

    /** One size per cell: the 'M' advance equals cellW; ascent+descent is centered in cellH. */
    private fun cellMetrics(cellW: Int, cellH: Int) {
        val key = (cellW.toLong() shl 32) or cellH.toLong()
        if (key == metricsKey) return
        paint.typeface = mono[Typeface.NORMAL]
        paint.textSkewX = 0f
        paint.isFakeBoldText = false
        paint.textScaleX = 1f
        paint.textSize = 100f
        textSize = 100f * cellW / paint.measureText("M")
        paint.textSize = textSize
        val fm = paint.fontMetrics
        baseline = (cellH - (fm.descent - fm.ascent)) / 2f - fm.ascent
        paint.getTextBounds("H", 0, 1, textBounds)
        capHeight = if (textBounds.height() > 0) textBounds.height().toFloat() else -fm.ascent * 0.7f
        metricsKey = key
    }

    @Synchronized
    fun rasterize(utf8: ByteArray, bold: Boolean, italic: Boolean, cellW: Int, cellH: Int, columns: Int): ByteArray? {
        val text = String(utf8, Charsets.UTF_8)
        if (text.isEmpty() || cellW <= 0 || cellH <= 0 || columns !in 1..3) return null
        val w = cellW * columns
        if (w > 0xFFFF) return null // wider than the header's u16
        cellMetrics(cellW, cellH)
        val style = (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
        val cps = text.codePoints().toArray()
        val color = 0xFE0E !in cps && (0xFE0F in cps || 0x20E3 in cps ||
            cps.any { UCharacter.hasBinaryProperty(it, UProperty.EMOJI_PRESENTATION) })
        // Ghostty supplies each grapheme separately, except for adjacent ASCII operator cells.
        val operatorRun = columns > 1 && text.length == columns && text.all { it.code in 33..126 }
        paint.textScaleX = 1f
        val hangul = cps.any { Character.UnicodeScript.of(it) == Character.UnicodeScript.HANGUL }
        val selected = if (color) null else overrides[style]
        val chosen = selected?.typeface
        val family = if (chosen != null) selected.face.family else font
        val koreanFace = hangul && !family.hangul && family.faces.isEmpty()
        paint.typeface = when {
            color -> emoji
            koreanFace -> korean[style]
            chosen != null -> chosen
            else -> mono[style]
        }
        // The paint keeps the synthesis of the glyph drawn before: the faces that answer a text are asked without one.
        paint.isFakeBoldText = false
        paint.textSkewX = 0f
        paint.textSize = textSize
        val shaped = if (color || hangul) null else shape(text)
        val designs = when {
            color -> Designs(bold = false, italic = false)
            koreanFace -> koreanDesigns
            chosen != null -> exactDesign
            else -> shaped?.designs ?: monoDesigns
        }
        paint.isFakeBoldText = bold && !designs.bold
        paint.textSkewX = if (italic && !designs.italic) -0.2f else 0f
        if (operatorRun) {
            // hasGlyph(String) requires one glyph. JetBrains Mono's calt substitutions
            // can produce two ligature components occupying the original two cells.
            if (text.any { !paint.hasGlyph(it.toString()) }) return null
        } else if (!paint.hasGlyph(text)) return null

        var adv = paint.measureText(text)
        if (adv > w) {
            paint.textSize = textSize * w / adv
            adv = paint.measureText(text)
        }
        // A fallback face (Hangul, emoji) has its own vertical metrics; keep its ink inside the cell.
        var y = baseline
        if (color || hangul || shaped?.covers != true) {
            val fm = paint.fontMetrics
            if (fm.descent - fm.ascent > cellH) paint.textSize *= cellH / (fm.descent - fm.ascent)
            adv = paint.measureText(text)
            val m = paint.fontMetrics
            y = (cellH - (m.descent - m.ascent)) / 2f - m.ascent
        }
        // D2Coding's Korean syllables advance one em. The grid reserves
        // two Latin advances (1.2 em in JetBrains Mono). Fit the Korean advance
        // horizontally while retaining its baseline, height and side bearings.
        if (columns == 2 && hangul && adv > 0f) {
            paint.textScaleX = w / adv
            adv = paint.measureText(text)
        }
        // Pivot synthetic italic around mid cap-height rather than the baseline so upper strokes
        // stay centered in the cell instead of lurching rightward (#352).
        val skewShift = if (paint.textSkewX != 0f && textSize > 0f) {
            paint.textSkewX * capHeight * (paint.textSize / textSize) * 0.5f
        } else 0f
        val x = (w - adv) / 2f + skewShift
        val bpp = if (color) 4 else 1
        val alphaOff = if (color) 3 else 0
        // Italic glyphs (dedicated faces or synthetic shear) may extend past their cell edges.
        // Draw into a horizontally padded bitmap and trim back to the union of the cell and ink;
        // operator ligatures keep exact cell width for per-cell UV slicing in the renderer (#352).
        val pad = if ((italic || (chosen != null && selected.face.style and Typeface.ITALIC != 0)) && !operatorRun) {
            val maxPad = ((MAX_GLYPH_WIDTH - w) / 2).coerceAtLeast(0)
            maxOf(ceil(cellW * 0.5f).toInt(), ceil(abs(paint.textSkewX) * cellH).toInt(), 1).coerceAtMost(maxPad)
        } else 0
        val bufW = w + 2 * pad

        val bmp = Bitmap.createBitmap(bufW, cellH, if (color) Bitmap.Config.ARGB_8888 else Bitmap.Config.ALPHA_8)
        Canvas(bmp).drawText(text, x + pad, y, paint)
        val raw = ByteBuffer.allocate(bmp.byteCount)
        bmp.copyPixelsToBuffer(raw)
        val stride = bmp.rowBytes
        val bmpH = bmp.height
        bmp.recycle()
        val src = raw.array()

        var cropLeft = pad
        var cropRight = pad + w
        if (pad > 0) {
            for (row in 0 until bmpH) {
                val rowBase = row * stride
                var col = 0
                while (col < cropLeft) {
                    if (src[rowBase + col * bpp + alphaOff] != 0.toByte()) {
                        cropLeft = col
                        break
                    }
                    col++
                }
                var rcol = bufW - 1
                while (rcol >= cropRight) {
                    if (src[rowBase + rcol * bpp + alphaOff] != 0.toByte()) {
                        cropRight = rcol + 1
                        break
                    }
                    rcol--
                }
            }
        }
        val outW = cropRight - cropLeft
        val offsetX = cropLeft - pad
        val outRowLen = outW * bpp
        val packed = ByteArray(HEADER_BYTES + outRowLen * bmpH)
        writeHeader(packed, outW, offsetX)
        for (row in 0 until bmpH) {
            System.arraycopy(src, row * stride + cropLeft * bpp, packed, HEADER_BYTES + row * outRowLen, outRowLen)
        }
        return packed
    }

    /** What [shape] reads of the faces that draw a text. */
    private data class Shaped(val covers: Boolean, val designs: Designs?)

    /**
     * Shapes [text] with the current paint and reads which faces answer. [Shaped.covers] is whether the terminal font
     * itself drew every glyph, not a fallback that has its own vertical metrics. [Shaped.designs] is which styles the
     * faces have designs for: a face that answers with less weight than a bold's, or upright, is emboldened or slanted
     * by the paint, as a terminal font without the style is (#858). It is null for an installed or imported font, whose
     * files Typeface.create completes, and on API 30, which can shape runs with Canvas.drawText but cannot inspect which
     * family supplied each glyph: there a selected face is fitted to its cell.
     */
    private fun shape(text: String): Shaped? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val glyphs = TextRunShaper.shapeTextRun(text, 0, text.length, 0, text.length, 0f, 0f, false, paint)
        if (glyphs.glyphCount() == 0) return null
        var covers = true
        var bold = true
        var italic = true
        for (i in 0 until glyphs.glyphCount()) {
            val face = glyphs.getFont(i)
            // Asset fonts have no file; every system fallback has one.
            covers = covers && face.file?.name.let { n -> n == null || n == "DroidSansMono.ttf" }
            bold = bold && face.style.weight >= BOLD_WEIGHT
            italic = italic && face.style.slant == FontStyle.FONT_SLANT_ITALIC
        }
        return Shaped(covers, if (font.faces.isEmpty()) Designs(bold = bold, italic = italic) else null)
    }
}

/** The width of every cell in em of the core's font size, whatever the font (Pane.cellSizeLocked). */
internal const val CELL_ADVANCE = 0.6f

/**
 * [face]'s line height in em of the core's font size. The rasterizer draws a face so that its 'M' fills a cell
 * [CELL_ADVANCE] wide, so a face whose 'M' is narrower, such as D2Coding's 0.5 em, is drawn larger than the font size
 * and needs a taller cell; with the face's own line height it would be squeezed into its row.
 */
internal fun cellLineHeight(face: Typeface): Float {
    // A paint of its own: the rasterizer's keeps the last glyph's horizontal scale, which changes the advance.
    val paint = Paint().apply { typeface = face; textSize = 100f }
    val fm = paint.fontMetrics
    return (fm.descent - fm.ascent + fm.leading) / paint.measureText("M") * CELL_ADVANCE
}

/**
 * The cell height the core is sent as `fontLineHeight` (#907): the font's own line height scaled by the person's
 * Line height factor, clamped to [1, 2] as the core's `Pane.setFont` clamps it. A factor that would push a very
 * tall font past 2 is capped, which is why the slider's top can look inert on such a font.
 */
internal fun effectiveLineHeight(fontLineHeight: Float, scale: Float): Float =
    (fontLineHeight * scale).coerceIn(1f, 2f)

/** Starts [GlyphRasterizer.prefetch] on a thread of its own, for the files [fontAssets] gives there (#336). */
internal fun prefetchFonts(rasterizer: GlyphRasterizer, fontAssets: () -> List<String>) {
    thread(name = "velo-fonts", isDaemon = true) { rasterizer.prefetch(fontAssets()) }
}

/**
 * The files of the terminal font saved in [prefs] ([Settings.font]): JetBrains Mono's when none is saved, and none for
 * a font that is not bundled (a device's or an imported one), whose faces are no assets.
 */
internal fun savedFontAssets(prefs: SharedPreferences): List<String> {
    val id = prefs.getString("font", null) ?: return TerminalFont.JETBRAINS.assets
    return TerminalFont.bundledFor(id)?.assets.orEmpty()
}
