package io.github.yhzion.velo

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Paint
import android.os.Bundle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * The glyph rasterizer reads its font files when they are first needed, and [GlyphRasterizer.prefetch] may read them
 * on another thread meanwhile (#336). What it draws must stay what one made and used on a single thread draws.
 *
 * - Made, it has read no file; its line height reads the regular face's file alone.
 * - Every glyph below, in every style, with the files read ahead on a thread of their own while three threads draw,
 *   comes out byte for byte as from a rasterizer that read everything on one thread, and so does the line height.
 * - After a change of font, and back, it draws as a rasterizer made for that font, and keeps no file of the fonts it
 *   left, also when the font changes while the files are read ahead.
 *
 * The reference is this same code on one thread: that it draws as before #336 rests on the same builders and fallback
 * chains, and on screens of the same terminal compared before and after.
 *
 * Run on an emulator: `adb shell am instrument -w io.github.yhzion.velo.test/io.github.yhzion.velo.GlyphRasterizerInstrumentation`
 */
class GlyphRasterizerInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = runCatching {
            readsNothingUntilAsked()
            cellsKeepTheProportionsOfTheirFont()
            italicStrokesAreNotClipped()
            wideGlyphsFitOneCell()
            drawsAsOneThreadWould(TerminalFont.JETBRAINS)
            drawsAsOneThreadWould(TerminalFont.CASCADIA_CODE)
            followsAChangeOfFont()
            leavesNoFileOfAFontLeftDuringAPrefetch()
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", result.exceptionOrNull()?.stackTraceToString() ?: "GlyphRasterizer regression passed\n")
        })
    }

    /** A grapheme as the core asks for it: its bytes, its style and the cells it spans. */
    private data class Glyph(val text: String, val bold: Boolean, val italic: Boolean, val columns: Int)

    private val glyphs = buildList {
        for (bold in listOf(false, true)) for (italic in listOf(false, true)) {
            for (text in listOf("M", "g", "0", "@", "─", "▒", "\uF120", "\uE0B0")) add(Glyph(text, bold, italic, 1))
            add(Glyph("한", bold, italic, 2))
            add(Glyph("=>", bold, italic, 2))
        }
        add(Glyph("😀", false, false, 2))
        add(Glyph("👍🏽", false, false, 2))
    }

    private fun draw(r: GlyphRasterizer, g: Glyph): ByteArray? = r.rasterize(g.text.toByteArray(), g.bold, g.italic, 18, 38, g.columns)

    @Suppress("UNCHECKED_CAST")
    private fun readFiles(r: GlyphRasterizer): Set<String> {
        val field = GlyphRasterizer::class.java.getDeclaredField("files").apply { isAccessible = true }
        return (field.get(r) as Map<String, Lazy<*>>).filterValues { it.isInitialized() }.keys
    }

    private fun readsNothingUntilAsked() {
        val r = GlyphRasterizer(targetContext.assets)
        check(readFiles(r).isEmpty()) { "Made, the rasterizer read ${readFiles(r)}" }
        r.lineHeight
        check(readFiles(r) == setOf(TerminalFont.JETBRAINS.assets[0])) { "The line height read ${readFiles(r)}" }
    }

    private fun reference(font: TerminalFont): Pair<Float, List<ByteArray?>> {
        val r = GlyphRasterizer(targetContext.assets).also { it.font = font }
        return r.lineHeight to glyphs.map { draw(r, it) }
    }

    private fun same(a: ByteArray?, b: ByteArray?) = if (a == null || b == null) a == b else a.contentEquals(b)

    private fun drawsAsOneThreadWould(font: TerminalFont) {
        val (height, expected) = reference(font)
        check(expected.count { it != null } >= glyphs.size - 2) { "${font.id}: the reference drew too little: $expected" }
        val r = GlyphRasterizer(targetContext.assets).also { it.font = font }
        val go = CountDownLatch(1)
        val drawn = ConcurrentHashMap<Int, ByteArray>()
        val failures = ConcurrentHashMap<String, Throwable>()
        val threads = listOf(thread(name = "prefetch") { go.await(); r.prefetch(font.assets) }) + (0 until 3).map { n ->
            thread(name = "draw-$n") {
                go.await()
                try {
                    // Each thread in its own order, so that styles are first asked for from different threads.
                    for (i in glyphs.indices.shuffled(kotlin.random.Random(n))) {
                        val out = draw(r, glyphs[i]) ?: ByteArray(0)
                        val before = drawn.putIfAbsent(i, out)
                        check(before == null || before.contentEquals(out)) { "${glyphs[i]} drew differently on two threads" }
                    }
                } catch (e: Throwable) {
                    failures["draw-$n"] = e
                }
            }
        }
        go.countDown()
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(60)) }
        failures.values.firstOrNull()?.let { throw it }
        for ((i, g) in glyphs.withIndex()) {
            val got = drawn.getValue(i).takeIf { it.isNotEmpty() }
            check(same(got, expected[i])) { "${font.id}: $g differs from the one-thread rasterizer" }
        }
        check(r.lineHeight == height) { "${font.id}: line height ${r.lineHeight}, one-thread ${height}" }
    }

    /** The files a rasterizer of [font] may keep: its own, plus the Powerline, emoji and Hangul fallbacks. */
    private fun keeps(font: TerminalFont) =
        font.assets.toSet() + TerminalFont.JETBRAINS.assets[0] + "fonts/Noto-COLRv1.ttf" + TerminalFont.D2CODING.assets

    private fun followsAChangeOfFont() {
        val r = GlyphRasterizer(targetContext.assets)
        for (font in listOf(TerminalFont.FIRA_CODE, TerminalFont.D2CODING, TerminalFont.JETBRAINS, TerminalFont.CASCADIA_CODE)) {
            r.font = font
            val (height, expected) = reference(font)
            for ((i, g) in glyphs.withIndex()) check(same(draw(r, g), expected[i])) { "after a change to ${font.id}: $g differs" }
            check(r.lineHeight == height) { "after a change to ${font.id}: line height differs" }
            val extra = readFiles(r) - keeps(font)
            check(extra.isEmpty()) { "after a change to ${font.id} the rasterizer keeps $extra" }
        }
    }

    private fun leavesNoFileOfAFontLeftDuringAPrefetch() {
        val r = GlyphRasterizer(targetContext.assets)
        val reading = thread(name = "prefetch") { r.prefetch(TerminalFont.JETBRAINS.assets) }
        r.font = TerminalFont.FIRA_CODE
        reading.join(TimeUnit.SECONDS.toMillis(60))
        val extra = readFiles(r) - keeps(TerminalFont.FIRA_CODE)
        check(extra.isEmpty()) { "a font left during a prefetch stays read: $extra" }
    }

    /**
     * The core makes a cell 0.6 of the font size wide and [GlyphRasterizer.lineHeight] of it high, and the rasterizer
     * fills the width with the face's 'M'. A cell must then be as many widths high as the face's line is 'M' advances,
     * or a face narrower than 0.6 em is drawn larger than its row and squeezed into it: D2Coding's 'M' is 0.5 em.
     */
    private fun cellsKeepTheProportionsOfTheirFont() {
        val r = GlyphRasterizer(targetContext.assets)
        for (font in listOf(TerminalFont.JETBRAINS, TerminalFont.FIRA_CODE, TerminalFont.CASCADIA_CODE, TerminalFont.D2CODING,
            TerminalFont.OPENMONO, TerminalFont.OPENMONO_NERD)) {
            r.font = font
            r.rasterize("한".toByteArray(), false, false, 18, 38, 2) // Leaves a stretched paint behind.
            val paint = Paint().apply { typeface = r.regularFaceOf(font); textSize = 100f }
            val fm = paint.fontMetrics
            val face = (fm.descent - fm.ascent + fm.leading) / paint.measureText("M")
            val cell = r.lineHeight / 0.6f
            check(abs(cell - face) < 0.001f) { "${font.id}: a cell is $cell widths high, the face's line $face 'M' advances" }
        }
    }

    /**
     * OpenMono draws some symbols two cells wide (the arrows, the em dash, the ellipsis, the geometric shapes) and the
     * core asks for one column, so the rasterizer shrinks the glyph to its cell: its bitmap is one cell wide, starts at
     * the cell's left edge and has ink. OpenMono Nerd draws the same symbols one cell wide.
     */
    private fun wideGlyphsFitOneCell() {
        val r = GlyphRasterizer(targetContext.assets)
        for (font in listOf(TerminalFont.OPENMONO, TerminalFont.OPENMONO_NERD)) {
            r.font = font
            for (text in listOf("→", "—", "…", "▲", "┌")) for (bold in listOf(false, true)) {
                val d = Decoded(checkNotNull(draw(r, Glyph(text, bold, false, 1))) { "${font.id}: $text drew nothing" }, 38)
                check(d.width == 18 && d.offsetX == 0) { "${font.id}: $text covers ${d.offsetX}..${d.offsetX + d.width}, not its cell" }
                check(d.pixels.any { it != 0.toByte() }) { "${font.id}: $text has no ink" }
            }
        }
    }

    /**
     * A rasterizer's answer as the core reads it (#352): a 4-byte little-endian header, the bitmap's width and
     * its offset from the left edge of the cell, then tightly packed A8 or RGBA pixels.
     */
    private class Decoded(bytes: ByteArray, val height: Int) {
        val width = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        val offsetX = ((bytes[2].toInt() and 0xFF) or ((bytes[3].toInt() and 0xFF) shl 8)).toShort().toInt()
        val color = bytes.size - 4 == width * height * 4
        val pixels = bytes.copyOfRange(4, bytes.size)

        init { check(pixels.size == width * height * (if (color) 4 else 1)) { "${pixels.size} pixels for ${width}x$height" } }
    }

    /**
     * A leaning glyph may leave its cell on either side (#352): the core takes the bitmap's width and offset
     * before its pixels, so no stroke ends where the cell does. A font without an italic face leans its upright
     * one around the middle of a capital, so the top bar of a 'T' crosses the right edge of the cell and is as
     * long as upright. Upright glyphs and operator runs keep exactly their cells.
     */
    private fun italicStrokesAreNotClipped() {
        fun ink(d: Decoded, rows: IntRange): IntRange {
            val cols = (0 until d.width).filter { col -> rows.any { row -> d.pixels[row * d.width + col] != 0.toByte() } }
            return cols.first()..cols.last()
        }
        // The columns of the ink in the top fifth of the glyph: the bar of a 'T'.
        fun topBar(d: Decoded): IntRange {
            val rows = (0 until d.height).filter { row -> (0 until d.width).any { d.pixels[row * d.width + it] != 0.toByte() } }
            return ink(d, rows.first()..(rows.first() + (rows.last() - rows.first()) / 5))
        }
        fun drawn(r: GlyphRasterizer, g: Glyph) = Decoded(checkNotNull(draw(r, g)) { "${r.font.id}: $g drew nothing" }, 38)
        for (font in TerminalFont.bundled.filter { it.assets.isNotEmpty() }) {
            val r = GlyphRasterizer(targetContext.assets).also { it.font = font }
            for (g in listOf(Glyph("T", false, false, 1), Glyph("=>", false, true, 2), Glyph("=>", true, true, 2)))
                with(drawn(r, g)) { check(width == 18 * g.columns && offsetX == 0) { "${font.id}: $g covers ${offsetX}..${offsetX + width}, not its ${g.columns} cells" } }
            check(drawn(r, Glyph("😀", false, true, 2)).color) { "${font.id}: an emoji lost its colour" }
            for (bold in listOf(false, true)) {
                val leaned = drawn(r, Glyph("T", bold, true, 1))
                check(leaned.offsetX <= 0 && leaned.offsetX + leaned.width >= 18) { "${font.id}: an italic T covers ${leaned.offsetX}..${leaned.offsetX + leaned.width}, not the cell" }
                if (font.assets.size < 4) {
                    val bar = topBar(leaned)
                    val upright = topBar(drawn(r, Glyph("T", bold, false, 1)))
                    check(bar.last + leaned.offsetX >= 18) { "${font.id}: the top bar of an italic T ends at ${bar.last + leaned.offsetX}, inside the cell" }
                    check(bar.last - bar.first >= upright.last - upright.first - 1) { "${font.id}: the top bar of an italic T is ${bar.last - bar.first + 1} px wide, upright ${upright.last - upright.first + 1}" }
                }
            }
        }
    }
}
