package io.github.yhzion.velo

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontStyle
import android.graphics.fonts.SystemFonts
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.ByteOrder
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * A terminal font. A bundled font names its asset files in [assets]: Regular, then Bold, then Italic and BoldItalic
 * when it has them. A font with [hangul] draws its own Hangul; the others take Hangul from [D2CODING].
 */
data class TerminalFont(
    val id: String,
    val label: String,
    val fixedPitch: Boolean,
    val faces: List<Font> = emptyList(),
    val assets: List<String> = emptyList(),
    val hangul: Boolean = false,
) {
    companion object {
        private fun files(name: String, vararg styles: String) = styles.map { "fonts/$name-$it.ttf" }

        val JETBRAINS = TerminalFont("jetbrains", "JetBrains Mono", true,
            assets = files("JetBrainsMono", "Regular", "Bold", "Italic", "BoldItalic"))
        val FIRA_CODE = TerminalFont("fira-code", "Fira Code", true, assets = files("FiraCode", "Regular", "Bold"))
        val CASCADIA_CODE = TerminalFont("cascadia-code", "Cascadia Code", true,
            assets = files("CascadiaCode", "Regular", "Bold", "Italic", "BoldItalic"))
        val D2CODING = TerminalFont("d2coding", "D2Coding", true, assets = files("D2CodingLigature", "Regular", "Bold"), hangul = true)
        // OpenMono draws 341 symbols two cells wide (the arrows, the em dash, the ellipsis, the geometric shapes); the
        // rasterizer scales a glyph wider than its cells down to fit. OpenMono Nerd adds the Nerd Font icons, one cell each.
        val OPENMONO = TerminalFont("openmono", "OpenMono", true,
            assets = files("OpenMono", "Regular", "Bold", "Italic", "BoldItalic"))
        val OPENMONO_NERD = TerminalFont("openmono-nerd", "OpenMono Nerd", true,
            assets = files("OpenMonoNerd", "Regular", "Bold", "Italic", "BoldItalic"))
        // Iosevka, like OpenMono (a build of it), draws many symbols two cells wide (all its arrows, the em dash, the
        // ellipsis, the check marks, the stars, 94 of its 96 geometric shapes and 95 of its 102 Dingbats); the rasterizer
        // scales a glyph wider than its cells down to fit. These are upstream's Default-spacing files: its Terminal
        // variant keeps only 23 glyphs, all long arrows, two cells wide. It has no Hangul.
        val IOSEVKA = TerminalFont("iosevka", "Iosevka", true, assets = files("Iosevka", "Regular", "Bold", "Italic", "BoldItalic"))
        val SYSTEM = TerminalFont("system", "System monospace", true)
        val bundled = listOf(JETBRAINS, FIRA_CODE, CASCADIA_CODE, D2CODING, OPENMONO, OPENMONO_NERD, IOSEVKA, SYSTEM)

        internal fun bundledFor(id: String?): TerminalFont? =
            if (id == "jetendard") D2CODING else bundled.firstOrNull { it.id == id }
    }
}

/** Normal has no override. The other slots use Android's glyph style bits. */
enum class FontSlot(val label: String, val preference: String, val style: Int) {
    Bold("Bold", "fontBoldFace", Typeface.BOLD),
    Italic("Italic", "fontItalicFace", Typeface.ITALIC),
    BoldItalic("Bold italic", "fontBoldItalicFace", Typeface.BOLD_ITALIC),
}

/** A design of this weight or more is a bold one. */
internal const val BOLD_WEIGHT = 600

/**
 * One concrete design, not a family to which the rasterizer should apply weight or slant. [style] is the design's own
 * style bits: they name the stock fallback face that matches it.
 */
class TerminalFace internal constructor(
    val family: TerminalFont, key: String, val design: String, internal val style: Int,
    internal val asset: String? = null, internal val member: Font? = null,
) {
    // Only the first slash separates the member key from the (possibly user-named) family.
    val id = "$key/${family.id}"
    val label = "${family.label} $design"
}

internal fun TerminalFont.faceChoices(): List<TerminalFace> = when {
    // A bundled font lists its assets Regular, Bold, Italic and BoldItalic, so an asset's place is its style.
    assets.isNotEmpty() -> assets.mapIndexed { style, path ->
        val name = path.substringAfterLast('/')
        val design = name.substringAfterLast('-').removeSuffix(".ttf").replace("BoldItalic", "Bold Italic")
        TerminalFace(this, name, design, style, asset = path)
    }
    this == TerminalFont.SYSTEM -> listOf(TerminalFace(this, "regular", "Regular", Typeface.NORMAL))
    else -> faces.sortedWith(compareBy({ it.style.weight }, { it.style.slant })).map { font ->
        val weight = font.style.weight
        val italic = font.style.slant == FontStyle.FONT_SLANT_ITALIC
        val design = when (weight) {
            400 -> if (italic) "Italic" else "Regular"
            700 -> if (italic) "Bold Italic" else "Bold"
            else -> if (italic) "$weight Italic" else weight.toString()
        }
        val key = "${font.file?.name.orEmpty()}:${font.ttcIndex}:$weight:${font.style.slant}"
        val style = (if (weight >= BOLD_WEIGHT) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
        TerminalFace(this, key, design, style, member = font)
    }.distinctBy { it.id }
}

internal fun restoreFace(id: String, findFont: (String?) -> TerminalFont?): TerminalFace? {
    val separator = id.indexOf('/')
    if (separator <= 0) return null
    return findFont(id.substring(separator + 1))?.faceChoices()?.firstOrNull { it.id == id }
}

/** What [describe] reads of a face: its family name, whether it is fixed-pitch, and whether it draws in color. */
private data class FaceInfo(val name: String, val fixedPitch: Boolean, val color: Boolean)

/** Tables that hold color glyphs (CBDT, COLR, sbix, SVG): an emoji font, whose letters are not drawn in its own style. */
private val ColorTables = setOf(0x43424454, 0x434f4c52, 0x73626978, 0x53564720)

/** Read the OpenType family name, fixed-pitch flag and color tables of this face, including faces in collections. */
private fun describe(font: Font): FaceInfo {
    val data = font.buffer.duplicate().order(ByteOrder.BIG_ENDIAN)
    fun u16(pos: Int) = data.getShort(pos).toInt() and 0xffff
    val face = if (data.getInt(0) == 0x74746366) data.getInt(12 + 4 * font.ttcIndex) else 0
    val signature = data.getInt(face)
    require(signature == 0x00010000 || signature == 0x4f54544f || signature == 0x74727565)

    var fixed = false
    var color = false
    var label: String? = null
    var best = -1
    for (i in 0 until u16(face + 4)) {
        val table = face + 12 + i * 16
        val base = data.getInt(table + 8)
        val tag = data.getInt(table)
        if (tag in ColorTables) color = true
        when (tag) {
            0x706f7374 -> fixed = data.getInt(base + 12) != 0 // post.isFixedPitch
            0x6e616d65 -> { // name: prefer typographic family, then legacy family.
                for (j in 0 until u16(base + 2)) {
                    val rec = base + 6 + j * 12
                    val platform = u16(rec)
                    val id = u16(rec + 6)
                    if ((platform != 0 && platform != 3) || (id != 1 && id != 16)) continue
                    val score = (if (id == 16) 2 else 0) + (if (u16(rec + 4) == 0x0409) 1 else 0)
                    if (score <= best) continue
                    val offset = base + u16(base + 4) + u16(rec + 10)
                    val length = u16(rec + 8)
                    require(offset >= 0 && length <= data.limit() - offset)
                    val bytes = ByteArray(length)
                    data.duplicate().apply { position(offset) }.get(bytes)
                    val name = bytes.toString(Charsets.UTF_16BE).trim()
                    if (name.isNotBlank()) { label = name; best = score }
                }
            }
        }
    }
    return FaceInfo(label ?: font.file?.nameWithoutExtension ?: error("Unnamed font"), fixed, color)
}

internal const val MaxFontBytes = 32L * 1024 * 1024
internal class FontTooLarge : IllegalArgumentException()

private val Digest = Regex("[a-f0-9]{64}")

/** Only the digest names a file. A collection's family names may themselves contain colons or slashes. */
internal fun importDigest(id: String): String? {
    if (!id.startsWith("import:")) return null
    val rest = id.removePrefix("import:")
    if (rest.substringAfter(':', "").isBlank()) return null
    return rest.substringBefore(':').takeIf(Digest::matches)
}

class TerminalFonts(private val context: Context) {
    private val directory = File(context.filesDir, "terminal-fonts")
    private val device by lazy {
        SystemFonts.getAvailableFonts().mapNotNull { font ->
            runCatching { describe(font) to font }.getOrNull()
        }.filterNot { it.first.color }.groupBy { it.first.name }.map { (name, group) ->
            TerminalFont("device:$name", name, group.any { it.first.fixedPitch }, group.map { it.second })
        }.sortedBy { it.label.lowercase() }
    }

    private fun imported(file: File, digest: String, newImport: Boolean = false): List<TerminalFont> {
        val first = Font.Builder(file).build()
        val data = first.buffer.duplicate().order(ByteOrder.BIG_ENDIAN)
        val count = if (data.getInt(0) == 0x74746366) data.getInt(8) else 1
        require(count in 1..(data.limit() - 12) / 4)
        // Bound the work a new document can request without dropping a previously accepted collection.
        if (newImport) require(count <= 256)
        val faces = (0 until count).map { index ->
            val font = if (index == 0) first else Font.Builder(file).setTtcIndex(index).build()
            describe(font) to font
        }
        require(faces.any { !it.first.color }) { "Emoji fonts cannot be the terminal font" }
        return faces.filterNot { it.first.color }.groupBy { it.first.name }.map { (name, group) ->
            TerminalFont("import:$digest:$name", name, group.any { it.first.fixedPitch }, group.map { it.second })
        }
    }

    fun available() = TerminalFont.bundled + directory.listFiles().orEmpty()
        .filter { it.extension == "font" && Digest.matches(it.nameWithoutExtension) && stored(it) }.flatMap { runCatching { imported(it, it.nameWithoutExtension) }.getOrDefault(emptyList()) } + device

    fun find(id: String?): TerminalFont? {
        TerminalFont.bundledFor(id)?.let { return it }
        if (id?.startsWith("device:") == true) return device.firstOrNull { it.id == id }
        val digest = id?.let(::importDigest) ?: return null
        val file = File(directory, "$digest.font")
        if (!stored(file)) return null
        return runCatching { imported(file, digest).firstOrNull { it.id == id } }.getOrNull()
    }

    private fun stored(file: File): Boolean = file.isFile && file.canonicalFile == File(directory.canonicalFile, file.name) &&
        directory.canonicalFile == File(context.filesDir.canonicalFile, directory.name)

    /** One imported file may supply several families. Deleting any one removes that whole file. */
    fun deleteImported(id: String): Boolean {
        val digest = importDigest(id) ?: return false
        val file = File(directory, "$digest.font")
        return runCatching { stored(file) && file.delete() }.getOrDefault(false)
    }

    private fun reportedSize(uri: Uri): Long? {
        if (uri.scheme == "file") return uri.path?.let { File(it).length() }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val col = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (col >= 0 && cursor.moveToFirst() && !cursor.isNull(col)) cursor.getLong(col) else null
            }
        }.getOrNull()
    }

    /** The private copy keeps a selection usable after the document provider goes offline. */
    fun importFile(uri: Uri): List<TerminalFont> {
        if ((reportedSize(uri) ?: 0L) > MaxFontBytes) throw FontTooLarge()
        directory.mkdirs()
        check(directory.canonicalFile == File(context.filesDir.canonicalFile, directory.name))
        val temp = File.createTempFile("incoming-", ".tmp", directory)
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            requireNotNull(context.contentResolver.openInputStream(uri)).use { source ->
                // Providers can omit the size or report a shorter stream. Never write the excess byte.
                val input = DigestInputStream(source, sha)
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var left = MaxFontBytes
                temp.outputStream().use { target ->
                    while (true) {
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left + 1).toInt())
                        if (n < 0) break
                        if (n > left) throw FontTooLarge()
                        check(n > 0)
                        target.write(buffer, 0, n)
                        left -= n
                    }
                }
            }
            val digest = sha.digest().joinToString("") { "%02x".format(it) }
            val dest = File(directory, "$digest.font")
            if (!dest.exists()) {
                imported(temp, digest, newImport = true) // Validate every face before publishing it.
                check(temp.renameTo(dest))
            }
            check(stored(dest))
            return imported(dest, digest)
        } finally { temp.delete() }
    }
}
