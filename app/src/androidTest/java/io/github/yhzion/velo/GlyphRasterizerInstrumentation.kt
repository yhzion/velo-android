package io.github.yhzion.velo

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Paint
import android.graphics.fonts.Font
import android.os.Bundle
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.concurrent.thread

/**
 * The glyph rasterizer reads its font files when they are first needed, and [GlyphRasterizer.prefetch] may read them
 * on another thread meanwhile (#336). What it draws must stay what one made and used on a single thread draws.
 *
 * - Made, it has read no file; its line height reads the regular face's file alone.
 * - Every glyph below, in every style, with the files read ahead on a thread of their own while three threads draw,
 *   comes out byte for byte as from a rasterizer that read everything on one thread, and so does the line height.
 * - After a change of font, and back, it draws as a rasterizer made for that font, and so it does for every bundled font chosen after every other one.
 * - The files and faces of a font are made once per process and shared by every rasterizer (#482): drawing the bundled
 *   fonts again reads nothing, two rasterizers show one face of one font, a prefetch of a font left meanwhile changes
 *   nothing, and nothing a shared set keeps leads back to a rasterizer, its not-yet-made faces included.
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
            sharedSetsKeepNoRasterizer()
            // The thread checks come first for the fonts whose faces they race to make: a font drawn before already has its faces.
            drawsAsOneThreadWould(TerminalFont.CASCADIA_CODE)
            drawsAsOneThreadWould(TerminalFont.OPENMONO_NERD)
            drawsAsOneThreadWould(TerminalFont.JETBRAINS)
            cellsKeepTheProportionsOfTheirFont()
            italicStrokesAreNotClipped()
            wideGlyphsFitOneCell()
            followsAChangeOfFont()
            drawsAfterEveryFont()
            facesAreSharedBetweenRasterizers()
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

    /** A private property of [GlyphRasterizer]'s companion by name: the compiler keeps it in the outer class or in the companion itself. */
    private fun companionValue(name: String): Any {
        val owner = GlyphRasterizer::class.java
        val companion = owner.getDeclaredField("Companion").apply { isAccessible = true }.get(null)
        val field = owner.declaredFields.find { it.name == name } ?: companion.javaClass.declaredFields.single { it.name == name }
        field.isAccessible = true
        return field.get(companion)!!
    }

    /**
     * The bundled font files read so far in this process, each with the font its read made: every rasterizer shares
     * them (#482).
     */
    @Suppress("UNCHECKED_CAST")
    private fun readFonts(): Map<String, Any> =
        (companionValue("files") as Map<String, Lazy<*>>).filterValues { it.isInitialized() }.mapValues { it.value.value as Any }

    private fun readsNothingUntilAsked() {
        val before = readFonts().keys
        val r = GlyphRasterizer(targetContext.assets)
        check(readFonts().keys == before) { "Made, a rasterizer read ${readFonts().keys - before}" }
        r.lineHeight
        check(readFonts().keys == before + TerminalFont.JETBRAINS.assets.take(1)) { "The line height read ${readFonts().keys - before}" }
    }

    private fun reference(font: TerminalFont): Pair<Float, List<ByteArray?>> {
        val r = GlyphRasterizer(targetContext.assets).also { it.font = font }
        return r.lineHeight to glyphs.map { draw(r, it) }
    }

    private fun same(a: ByteArray?, b: ByteArray?) = if (a == null || b == null) a == b else a.contentEquals(b)

    /**
     * Three threads draw while a fourth reads the files ahead, each thread in its own order, so that the faces of
     * [font] are first asked for from different threads. The reference is taken afterwards: the faces are shared, so
     * it is the settled state the threads raced to make.
     */
    private fun drawsAsOneThreadWould(font: TerminalFont) {
        val r = GlyphRasterizer(targetContext.assets).also { it.font = font }
        val go = CountDownLatch(1)
        val drawn = ConcurrentHashMap<Int, ByteArray>()
        val failures = ConcurrentHashMap<String, Throwable>()
        val threads = listOf(thread(name = "prefetch") { go.await(); r.prefetch(font.assets) }) + (0 until 3).map { n ->
            thread(name = "draw-$n") {
                go.await()
                try {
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
        val (height, expected) = reference(font)
        check(expected.count { it != null } >= glyphs.size - 2) { "${font.id}: the reference drew too little: $expected" }
        for ((i, g) in glyphs.withIndex()) {
            val got = drawn.getValue(i).takeIf { it.isNotEmpty() }
            check(same(got, expected[i])) { "${font.id}: $g differs from the one-thread rasterizer" }
        }
        check(r.lineHeight == height) { "${font.id}: line height ${r.lineHeight}, one-thread $height" }
    }

    private fun followsAChangeOfFont() {
        val r = GlyphRasterizer(targetContext.assets)
        for (font in listOf(TerminalFont.FIRA_CODE, TerminalFont.D2CODING, TerminalFont.JETBRAINS, TerminalFont.CASCADIA_CODE,
            TerminalFont.OPENMONO, TerminalFont.OPENMONO_NERD, TerminalFont.IOSEVKA)) {
            r.font = font
            val (height, expected) = reference(font)
            for ((i, g) in glyphs.withIndex()) check(same(draw(r, g), expected[i])) { "after a change to ${font.id}: $g differs" }
            check(r.lineHeight == height) { "after a change to ${font.id}: line height differs" }
        }
    }

    /**
     * Every bundled font chosen right after every other one, on the one rasterizer the panes share (#492): [after] is
     * chosen and draws first, then comes [font]. Every glyph of [font] comes out byte for byte as from a rasterizer made
     * for it, and the line height is its own. A font chosen in Settings follows whichever was chosen before it, which
     * [followsAChangeOfFont] tries in one order only.
     */
    private fun drawsAfterEveryFont() {
        val fonts = listOf(TerminalFont.JETBRAINS, TerminalFont.FIRA_CODE, TerminalFont.CASCADIA_CODE, TerminalFont.D2CODING,
            TerminalFont.OPENMONO, TerminalFont.OPENMONO_NERD, TerminalFont.IOSEVKA, TerminalFont.SYSTEM)
        val r = GlyphRasterizer(targetContext.assets)
        for (after in fonts) for (font in fonts) if (font != after) {
            r.font = after
            for (g in glyphs) draw(r, g)
            r.font = font
            val (height, expected) = reference(font)
            for ((i, g) in glyphs.withIndex()) check(same(draw(r, g), expected[i])) { "${font.id} after ${after.id}: $g differs" }
            check(r.lineHeight == height) { "${font.id} after ${after.id}: line height differs" }
        }
    }

    /**
     * Every rasterizer shares the files and faces of a font (#482). A font drawn before is not read again, by this
     * rasterizer or by a new one, and two rasterizers show one face of one font: Android keeps each typeface that drew
     * text in its own caches, so a second face of one font would only stay there as a second copy. A prefetch of a
     * font left meanwhile changes nothing.
     */
    private fun facesAreSharedBetweenRasterizers() {
        val r = GlyphRasterizer(targetContext.assets)
        val reading = thread(name = "prefetch") { r.prefetch(TerminalFont.JETBRAINS.assets) }
        r.font = TerminalFont.FIRA_CODE
        reading.join(TimeUnit.SECONDS.toMillis(60))
        val (height, expected) = reference(TerminalFont.FIRA_CODE)
        check(r.lineHeight == height) { "after a prefetch of a font left: line height differs" }
        for ((i, g) in glyphs.withIndex()) check(same(draw(r, g), expected[i])) { "after a prefetch of a font left: $g differs" }

        val bundled = TerminalFont.bundled.filter { it.assets.isNotEmpty() }
        for (font in bundled) reference(font)
        val read = readFonts()
        val other = GlyphRasterizer(targetContext.assets)
        for (font in bundled) {
            // As AppController.pushFont does: select the font, read its files ahead, then draw.
            r.font = font
            r.prefetch(font.assets)
            for (g in glyphs) draw(r, g)
            check(r.regularFace === other.regularFaceOf(font)) { "The terminal and a font list made two faces of ${font.id}" }
        }
        val again = readFonts()
        val reread = again.filter { (path, file) -> read[path] !== file }.keys
        check(again.keys == read.keys && reread.isEmpty()) { "Drawing the bundled fonts again read $reread and ${again.keys - read.keys}" }
    }

    /**
     * What [root] keeps: every object reachable from it through instance fields, array elements and the entries of
     * collections and maps, as far as Velo's own classes, Kotlin's and the Java collections go: a lambda's captured
     * values and a lazy value's initializer are among them. Anything else is kept as a leaf and not opened: what a
     * framework object holds is not ours.
     */
    private fun keeps(root: Any): Set<Any> {
        val kept = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        fun walk(any: Any) {
            if (!kept.add(any)) return
            val name = any.javaClass.name
            val open = any is Array<*> || any is Collection<*> || any is Map<*, *> ||
                name.startsWith("io.github.yhzion.velo") || name.startsWith("kotlin.")
            if (!open) return
            when (any) {
                is Array<*> -> any.filterNotNull().forEach(::walk)
                is Collection<*> -> any.filterNotNull().forEach(::walk)
                is Map<*, *> -> { any.keys.filterNotNull().forEach(::walk); any.values.filterNotNull().forEach(::walk) }
                else -> generateSequence(any.javaClass as Class<*>) { it.superclass }.takeWhile { it != Any::class.java }.forEach { c ->
                    c.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.forEach { f ->
                        f.isAccessible = true
                        f.get(any)?.let(::walk)
                    }
                }
            }
        }
        walk(root)
        return kept
    }

    /**
     * A shared set outlives the rasterizer that made it (#482), so nothing it keeps may lead back to one. A
     * rasterizer selects the system's font, an installed one and each bundled font, which makes their sets and asks
     * for no face yet, so the faces not made before are still lazy initializers. The font files read so far are
     * walked the same way. The walk itself must find the rasterizer that a lambda and an unmade lazy value keep.
     */
    @Suppress("UNCHECKED_CAST")
    private fun sharedSetsKeepNoRasterizer() {
        val assets = targetContext.assets
        val maker = GlyphRasterizer(assets)
        val installed = TerminalFont("probe-installed", "Probe", true, faces = listOf(Font.Builder(assets, TerminalFont.OPENMONO.assets.first()).build()))
        val fonts = listOf(TerminalFont.SYSTEM, installed) + TerminalFont.bundled.filter { it.assets.isNotEmpty() }
        for (font in fonts) maker.font = font
        val ids = fonts.map { it.id }
        val sets = companionValue("faceSets") as Map<String, Any>
        check(sets.keys.containsAll(ids)) { "No shared set for ${ids - sets.keys}" }
        val held = GlyphRasterizer(assets)
        val holds: () -> Any = { held }
        check(keeps(holds).any { it === held } && keeps(lazy { held }).any { it === held }) { "The walk missed the rasterizer a lambda and an unmade lazy value keep" }
        val files = companionValue("files") as Map<String, Any>
        check(files.isNotEmpty()) { "No font file was read: the files are not checked" }
        val shared: List<Pair<String, Any>> = ids.map { it to sets.getValue(it) } + files.map { "file ${it.key}" to it.value }
        for ((what, thing) in shared) {
            val kept = keeps(thing)
            check(kept.none { it is GlyphRasterizer }) { "The shared faces of $what keep ${kept.count { it is GlyphRasterizer }} rasterizer(s)" }
        }
    }

    /**
     * The core makes a cell 0.6 of the font size wide and [GlyphRasterizer.lineHeight] of it high, and the rasterizer
     * fills the width with the face's 'M'. A cell must then be as many widths high as the face's line is 'M' advances,
     * or a face narrower than 0.6 em is drawn larger than its row and squeezed into it: D2Coding's 'M' is 0.5 em.
     */
    private fun cellsKeepTheProportionsOfTheirFont() {
        val r = GlyphRasterizer(targetContext.assets)
        for (font in listOf(TerminalFont.JETBRAINS, TerminalFont.FIRA_CODE, TerminalFont.CASCADIA_CODE, TerminalFont.D2CODING,
            TerminalFont.OPENMONO, TerminalFont.OPENMONO_NERD, TerminalFont.IOSEVKA)) {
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
     * OpenMono and Iosevka draw some symbols two cells wide (the arrows, the em dash, the ellipsis, the geometric shapes)
     * and the core asks for one column, so the rasterizer shrinks the glyph to its cell: its bitmap is one cell wide,
     * starts at the cell's left edge and has ink. OpenMono Nerd draws the same symbols one cell wide.
     */
    private fun wideGlyphsFitOneCell() {
        val r = GlyphRasterizer(targetContext.assets)
        for (font in listOf(TerminalFont.OPENMONO, TerminalFont.OPENMONO_NERD, TerminalFont.IOSEVKA)) {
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
