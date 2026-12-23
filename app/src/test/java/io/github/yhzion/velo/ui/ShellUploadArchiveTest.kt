package io.github.yhzion.velo.ui

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

/** One item as a ustar archive (#1057): its headers, its bounds, and what it refuses. */
class ShellUploadArchiveTest {
    private var opened = 0
    private fun file(bytes: ByteArray, size: Long? = bytes.size.toLong(), modified: Long = 0L) =
        UploadNode.File(size, modified) { opened++; ByteArrayInputStream(bytes) }
    private fun folder(vararg children: Pair<String, UploadNode>, modified: Long = 0L) = UploadNode.Folder(modified) { children.toList() }

    /** One header of an archive, as an extractor reads it. */
    private class Entry(val block: ByteArray) {
        fun text(at: Int, len: Int) = String(block, at, len, Charsets.UTF_8).substringBefore('\u0000')
        val name = text(0, 100)
        val prefix = text(345, 155)
        val path get() = if (prefix.isEmpty()) name else "$prefix/$name"
        val type = block[156].toInt().toChar()
        val mode = text(100, 8)
        val size = text(124, 12).toLong(8)
        val modified = text(136, 12).toLong(8)

        /** The stored checksum against the header's byte sum, with the checksum's own field as spaces. */
        fun checksumHolds(): Boolean {
            val sum = (0 until 512).sumOf { if (it in 148..155) 32 else block[it].toInt() and 0xff }
            return text(148, 8).toInt(8) == sum && block[154] == 0.toByte() && block[155] == ' '.code.toByte()
        }
    }

    /** Every entry with its data; fails unless two empty blocks end the archive with nothing after them. */
    private fun entries(archive: ShellArchive): List<Pair<Entry, ByteArray>> {
        val out = mutableListOf<Pair<Entry, ByteArray>>()
        var at = 0
        while (archive.bytes.copyOfRange(at, at + 512).any { it != 0.toByte() }) {
            val entry = Entry(archive.bytes.copyOfRange(at, at + 512))
            val size = entry.size.toInt()
            out += entry to archive.bytes.copyOfRange(at + 512, at + 512 + size)
            at += 512 + (size + 511) / 512 * 512
        }
        assertTrue("the end's two empty blocks", at + 1024 <= archive.bytes.size)
        assertTrue("nothing after the end", archive.bytes.drop(at).all { it == 0.toByte() })
        return out
    }

    private fun failure(block: () -> Unit): String? = assertThrows(IOException::class.java, block).message

    @Test fun aFileIsOneEntryWithACheckedHeaderAndItsBytes() {
        val archive = archiveUpload("a.txt", file("hello".toByteArray(), modified = 1_700_000_000L))
        assertEquals("a.txt", archive.name)
        assertEquals(1, archive.entries)
        assertEquals(5, archive.size)
        assertEquals(512 + 512 + 1024, archive.bytes.size)
        val (entry, data) = entries(archive).single()
        assertEquals("a.txt", entry.path)
        assertEquals("", entry.prefix)
        assertEquals('0', entry.type)
        assertEquals("0000644", entry.mode)
        assertEquals(5L, entry.size)
        assertEquals(1_700_000_000L, entry.modified)
        assertEquals("0000000", entry.text(108, 8))
        assertEquals("0000000", entry.text(116, 8))
        assertEquals("0000000", entry.text(329, 8))
        assertEquals("0000000", entry.text(337, 8))
        assertEquals("", entry.text(157, 100))
        assertEquals("ustar\u0000", String(entry.block, 257, 6, Charsets.ISO_8859_1))
        assertEquals("00", String(entry.block, 263, 2, Charsets.ISO_8859_1))
        assertTrue(entry.checksumHolds())
        assertArrayEquals("hello".toByteArray(), data)
        // The bytes after the data are padding, zero to the next block.
        assertTrue(archive.bytes.copyOfRange(512 + 5, 1024).all { it == 0.toByte() })
    }

    @Test fun aFolderIsItsEntryThenEverythingUnderIt() {
        val root = folder("empty" to folder(), "notes.txt" to file(byteArrayOf(1, 2, 3)), "사진.jpg" to file(byteArrayOf(9, 9)),
            "sub" to folder("deep.bin" to file(ByteArray(0))), modified = 1_700_000_000L)
        val archive = archiveUpload("docs", root)
        assertEquals("docs", archive.name)
        assertEquals(6, archive.entries)
        assertEquals(5, archive.size)
        val entries = entries(archive)
        assertEquals(listOf("docs/", "docs/empty/", "docs/notes.txt", "docs/사진.jpg", "docs/sub/", "docs/sub/deep.bin"), entries.map { it.first.path })
        assertEquals("550050", entries.joinToString("") { it.first.type.toString() })
        assertEquals(listOf(0L, 0L, 3L, 2L, 0L, 0L), entries.map { it.first.size })
        assertEquals("0000755", entries[0].first.mode)
        assertEquals(1_700_000_000L, entries[0].first.modified)
        assertArrayEquals(byteArrayOf(1, 2, 3), entries[2].second)
        assertArrayEquals(byteArrayOf(9, 9), entries[3].second)
        assertArrayEquals(byteArrayOf(), entries[5].second)
        assertTrue(entries.all { it.first.checksumHolds() })
        // Six headers, the two files' blocks, and the end.
        assertEquals(6 * 512 + 2 * 512 + 1024, archive.bytes.size)
        // An empty folder is its one entry.
        val bare = archiveUpload("empty", folder())
        assertEquals(listOf("empty/"), entries(bare).map { it.first.path })
        assertEquals(0, bare.size)
    }

    @Test fun aTimeTooLargeForItsFieldIsCappedAndASizeThatLiesIsNotTrusted() {
        val archive = archiveUpload("a", file(byteArrayOf(1, 2, 3), size = 100, modified = Long.MAX_VALUE))
        assertEquals(3, archive.size)
        val entry = entries(archive).single().first
        assertEquals(8589934591L, entry.modified)
        assertEquals(3L, entry.size)
        assertTrue(entry.checksumHolds())
    }

    @Test fun aLongPathIsSplitBetweenThePrefixAndTheNameAndAKoreanNameIsItsOwnBytes() {
        val deep = folder("a".repeat(34) to folder("b".repeat(40) to folder("c".repeat(30) to file(byteArrayOf(1)))))
        val entry = entries(archiveUpload("r", deep)).last().first
        assertEquals("r/" + "a".repeat(34) + "/" + "b".repeat(40), entry.prefix)
        assertEquals("c".repeat(30), entry.name)
        assertEquals("r/" + "a".repeat(34) + "/" + "b".repeat(40) + "/" + "c".repeat(30), entry.path)
        // 33 Korean characters are 99 bytes: alone they are a name field whole.
        val korean = "한".repeat(33)
        val whole = entries(archiveUpload(korean, file(byteArrayOf()))).single().first
        assertEquals("", whole.prefix)
        assertEquals(korean, whole.name)
        // Under a root they are 101 bytes, so the root goes to the prefix field.
        val split = entries(archiveUpload("r", folder(korean to file(byteArrayOf())))).last().first
        assertEquals("r", split.prefix)
        assertEquals(korean, split.name)
        // One character more, 102 bytes, is past what any split leaves in the name field.
        assertEquals(UPLOAD_NAME_TOO_LONG, failure { archiveUpload("r", folder("한".repeat(34) to file(byteArrayOf()))) })
        // A folder's own long entry keeps its slash.
        val longFolder = entries(archiveUpload("r", folder("a".repeat(60) to folder("b".repeat(60) to folder()))))[2].first
        assertEquals("r/" + "a".repeat(60), longFolder.prefix)
        assertEquals("b".repeat(60) + "/", longFolder.name)
    }

    @Test fun aNameNoSlashCanSplitIsRefused() {
        assertEquals(UPLOAD_NAME_TOO_LONG, failure { archiveUpload("r", folder("a".repeat(101) to file(byteArrayOf()))) })
        // A path of exactly 100 bytes is the name field whole.
        val edge = entries(archiveUpload("r", folder("a".repeat(98) to file(byteArrayOf())))).last().first
        assertEquals("", edge.prefix)
        assertEquals("r/" + "a".repeat(98), edge.name)
    }

    @Test fun anArchiveIsEightMibAtMostWithItsHeadersAndItsEnd() {
        val room = UPLOAD_LIMIT - 512 - 1024
        val fullest = archiveUpload("big.bin", file(ByteArray(room)))
        assertEquals(UPLOAD_LIMIT, fullest.bytes.size)
        assertEquals(room, fullest.size)
        opened = 0
        assertEquals(UPLOAD_TOO_LARGE, failure { archiveUpload("big.bin", file(ByteArray(room + 1))) })
        assertEquals("the announced size refuses it before anything is read", 0, opened)
        // A size that lies low is not trusted: the read stops at the bound.
        assertEquals(UPLOAD_TOO_LARGE, failure { archiveUpload("big.bin", file(ByteArray(room + 1), size = 1)) })
        assertEquals(1, opened)
        // In a folder the first file leaves room for one empty file, and for no byte more.
        val first = room - 1024
        assertEquals(UPLOAD_TOO_LARGE, failure { archiveUpload("docs", folder("first" to file(ByteArray(first)), "then" to file(byteArrayOf(1)))) })
        assertEquals(UPLOAD_LIMIT, archiveUpload("docs", folder("first" to file(ByteArray(first)), "empty" to file(ByteArray(0)))).bytes.size)
    }

    @Test fun aFolderHolds256EntriesAtMost() {
        val full = (1..255).map { "f$it" to file(ByteArray(0)) }
        assertEquals(256, archiveUpload("docs", folder(*full.toTypedArray())).entries)
        val oneMore = (1..256).map { "f$it" to file(ByteArray(0)) }
        assertEquals(UPLOAD_TOO_MANY, failure { archiveUpload("docs", folder(*oneMore.toTypedArray())) })
    }

    @Test fun nothingIsListedTwiceUnderOneFolder() {
        assertEquals(UPLOAD_DUPLICATE, failure { archiveUpload("docs", folder("a" to file(byteArrayOf()), "a" to file(byteArrayOf()))) })
        assertEquals(UPLOAD_DUPLICATE, failure { archiveUpload("docs", folder("a" to file(byteArrayOf()), "a" to folder())) })
        // The same name under two folders is two paths.
        val twice = archiveUpload("docs", folder("sub" to folder("x" to file(byteArrayOf())), "other" to folder("x" to file(byteArrayOf()))))
        assertEquals(5, twice.entries)
    }

    @Test fun namesThatCannotBeAnEntryAreRefused() {
        for (bad in listOf("..", ".", "a/b", "", "a\\b", "a\u0001b", " ", "a".repeat(256))) {
            assertEquals("$bad", UPLOAD_CHILD_NAME, failure { archiveUpload("docs", folder(bad to file(byteArrayOf()))) })
        }
        for (bad in listOf("..", "a/b", "", "a\\b", "a\u0001b")) {
            assertEquals(UPLOAD_BAD_NAME, failure { archiveUpload(bad, file(byteArrayOf())) })
        }
        // A dot at the start of a name is a name.
        val hidden = archiveUpload(".hidden", folder(".gitignore" to file(byteArrayOf(1))))
        assertEquals(listOf(".hidden/", ".hidden/.gitignore"), entries(hidden).map { it.first.path })
    }

    @Test fun aFolderIsNested64LevelsAtMost() {
        /** [levels] folders in all, the root's own entry counted, the deepest holding one file. */
        fun chain(levels: Int): UploadNode.Folder {
            var node: UploadNode.Folder = folder("leaf" to file(byteArrayOf(1)))
            repeat(levels - 1) { node = folder("d" to node) }
            return node
        }
        assertEquals(UPLOAD_MAX_DEPTH + 1, archiveUpload("docs", chain(UPLOAD_MAX_DEPTH)).entries)
        assertEquals(UPLOAD_TOO_DEEP, failure { archiveUpload("docs", chain(UPLOAD_MAX_DEPTH + 1)) })
    }

    @Test fun progressHearsTheBytesOfFilesReadSoFar() {
        val heard = mutableListOf<Long>()
        archiveUpload("docs", folder("a" to file(ByteArray(10)), "b" to folder("c" to file(ByteArray(5))))) { heard += it }
        assertEquals(listOf(10L, 15L), heard)
    }

    @Test fun aBoundedReadStopsAtItsLimit() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), readBounded(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5)), null, 5) { IOException("big") })
        assertEquals("big", assertThrows(IOException::class.java) { readBounded(ByteArray(6).inputStream(), null, 5) { IOException("big") } }.message)
        assertEquals("big", assertThrows(IOException::class.java) { readBounded(ByteArray(2).inputStream(), 6, 5) { IOException("big") } }.message)
        // Nothing at all fits an empty file, and one byte does not.
        assertArrayEquals(ByteArray(0), readBounded(ByteArray(0).inputStream(), null, 0) { IOException("big") })
        // A limit under the first buffer still grows to it, past the size announced.
        assertArrayEquals(byteArrayOf(1, 2, 3), readBounded(byteArrayOf(1, 2, 3).inputStream(), 1, 5) { IOException("big") })
        val progress = mutableListOf<Int>()
        readBounded(ByteArray(9).inputStream(), 9, 20, { progress += it }) { IOException("big") }
        assertEquals(listOf(9), progress)
        // The composer's own read is this reader at 8 MiB.
        assertThrows(IOException::class.java) { readComposerBytes(ByteArray(COMPOSER_LIMIT + 1).inputStream(), 12) }
    }

    @Test fun providerStreamsCloseOnSuccessAndWhenTheFileExceedsItsLimit() {
        for (size in listOf(1, UPLOAD_LIMIT)) {
            var closed = false
            val file = UploadNode.File(size = null, modified = 0L) {
                object : ByteArrayInputStream(ByteArray(size)) {
                    override fun close() { closed = true }
                }
            }
            if (size == 1) {
                assertEquals(1, archiveUpload("folder", folder("file" to file)).size)
            } else {
                assertEquals(UPLOAD_TOO_LARGE, failure { archiveUpload("folder", folder("file" to file)) })
            }
            assertTrue("provider stream for $size bytes was closed", closed)
        }
    }

    @Test fun onlyARefusalKnownToSayNothingWasPublishedSaysNotUploaded() {
        assertEquals(UploadResult.Inserted("/tmp/a"), ShellUploadOutcome.Inserted("/tmp/a").toResult())
        assertEquals(UploadResult.Saved("/tmp/a"), ShellUploadOutcome.Saved("/tmp/a").toResult())
        for (code in listOf("Canceled", "TargetChanged", "FileExists", "Unsupported", "Busy", "FileTooLarge", "BadFileName", "BadArchive", "TooManyEntries", "NoMemory", "OtherHost")) {
            assertEquals(code, UploadResult.NotUploaded::class, ShellUploadOutcome.Refused(code).toResult()::class)
        }
        assertEquals(UploadResult.NotUploaded(UPLOAD_EXISTS), ShellUploadOutcome.Refused("FileExists").toResult())
        assertEquals(UploadResult.NotUploaded(UPLOAD_CANCELED), ShellUploadOutcome.Refused("Canceled").toResult())
        assertEquals("Not uploaded. This pane runs on another machine, and that machine could not take the upload.",
            (ShellUploadOutcome.Refused("OtherHost").toResult() as UploadResult.NotUploaded).reason)
        // A timeout, a code this app does not know, or no answer: the folder may hold the item.
        for (code in listOf("Timeout", "Unknown", "Whatever", "")) {
            assertEquals(code, UploadResult.Unconfirmed(UPLOAD_UNCONFIRMED), ShellUploadOutcome.Refused(code).toResult())
        }
        assertEquals(UploadResult.Unconfirmed(UPLOAD_UNCONFIRMED), ShellUploadOutcome.Unconfirmed.toResult())
        assertTrue(UPLOAD_UNCONFIRMED.startsWith("Not confirmed"))
        assertFalse(UPLOAD_UNCONFIRMED.startsWith("Not uploaded"))
    }

    @Test fun theUploadButtonSaysHowManyItemsWait() {
        assertEquals("Upload", uploadButtonLabel(0))
        assertEquals("Upload 1 item", uploadButtonLabel(1))
        assertEquals("Upload 3 items", uploadButtonLabel(3))
    }
}
