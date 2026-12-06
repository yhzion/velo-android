package io.github.yhzion.velo.ui

import io.github.yhzion.velo.ComposerFailure
import io.github.yhzion.velo.HostConnection
import org.junit.Assert.*
import org.junit.Test

/** A draft of several files, and the palette's Insert Photo… and Insert File… (#656). */
class ComposerFilesTest {
    private val one = ComposerAttachment("one.png", byteArrayOf(1))
    private val two = ComposerAttachment("two.png", byteArrayOf(2))
    private val three = ComposerAttachment("three.pdf", byteArrayOf(3))

    @Test fun aDraftKeepsEveryFileInOrderAndEachRemoveTakesOnlyItsOwn() {
        val draft = ComposerDraft().apply { text = "compare these" }
        draft.attach(one)
        draft.attach(two)
        draft.attach(three)
        assertEquals(listOf(one, two, three), draft.attachments)
        draft.removeAttachment(two)
        assertEquals(listOf(one, three), draft.attachments)
        // A second file of the same name is a file of its own: Remove takes only the one it is drawn for.
        val sameName = ComposerAttachment("one.png", byteArrayOf(9))
        draft.attach(sameName)
        draft.removeAttachment(one)
        assertEquals(listOf(three, sameName), draft.attachments)
        assertTrue(draft.ready)
    }

    @Test fun aFailedUploadLeavesItAndTheLaterFilesInTheDraftAndNamesIt() {
        val draft = ComposerDraft().apply { text = "compare these"; attach(one); attach(two); attach(three) }
        assertTrue(draft.beginSend(true))
        // The first file went and its path is in the pane; the second one's upload was not confirmed.
        draft.finish(HostConnection.composerResult("UploadNotConfirmed 1 1"))
        assertEquals(listOf(two, three), draft.attachments)
        assertEquals("compare these", draft.text)
        assertTrue(draft.problem(current = true)!!.startsWith("two.png was not sent. "))
        // The upload may have reached the pane: as before, that draft is not sent again by itself.
        assertTrue(draft.mayHaveWritten)
    }

    @Test fun aFileRefusedBeforeAnythingWentKeepsTheWholeDraftToSendAgain() {
        val draft = ComposerDraft().apply { text = "compare these"; attach(one); attach(two) }
        assertTrue(draft.beginSend(true))
        draft.finish(HostConnection.composerResult("BadFileName 0 1"))
        assertEquals(listOf(one, two), draft.attachments)
        assertEquals("two.png was not sent. Choose a file with a valid file name.", draft.problem(current = true))
        assertTrue(draft.editable)
    }

    @Test fun aTextThatFailsAfterEveryFileWentKeepsOnlyTheText() {
        val draft = ComposerDraft().apply { text = "two\nlines"; attach(one); attach(two) }
        assertTrue(draft.beginSend(true))
        // The terminal left bracketed paste while the files went: the text was not written.
        draft.finish(HostConnection.composerResult("PasteModeRequired 2 -1"))
        assertTrue(draft.attachments.isEmpty())
        assertEquals("two\nlines", draft.text)
        assertEquals("The terminal must have bracketed paste enabled for line breaks or tabs.", draft.problem(current = true))
        assertTrue(draft.editable)
    }

    @Test fun theCoresAnswerSaysHowManyFilesWentAndWhichOneFailed() {
        assertNull(HostConnection.composerResult("OK"))
        val refused = HostConnection.composerResult("ServerRefused 2 2")!!
        assertEquals(2, refused.sent)
        assertEquals(2, refused.failedFile)
        assertFalse(refused.wroteNothing)
        val text = HostConnection.composerResult("TextTooLarge 0 -1")!!
        assertEquals(0, text.sent)
        assertNull(text.failedFile)
        assertTrue(text.wroteNothing)
        // No answer at all may follow a write, and says nothing of the files.
        val none = HostConnection.composerResult(null)!!
        assertFalse(none.wroteNothing)
        assertNull(none.failedFile)
    }

    @Test fun insertSendsTheOneFileWithNoTextAndNamesItWhenItFails() {
        val sends = mutableListOf<Pair<String, List<ComposerAttachment>>>()
        var ended: String? = "not yet"
        sendInsert(one, { text, files, done -> sends += text to files; done(null); true }) { ended = it }
        assertEquals(listOf("" to listOf(one)), sends)
        assertNull(ended)
        sendInsert(two, { _, _, done -> done(ComposerFailure("Choose a file of 8 MiB or less.", wroteNothing = true, failedFile = 0)); false }) { ended = it }
        assertEquals("two.png was not sent. Choose a file of 8 MiB or less.", ended)
    }

    @Test fun insertPhotoAndInsertFileNeedAFocusedPaneOnALiveConnection() {
        val live = PaletteUnits(saved = emptyList(), removable = true, connected = true, session = true, tab = true, pane = true,
            paneCount = 1, floating = false, zoomed = false)
        val inserts = listOf(PaletteAction.InsertPhoto, PaletteAction.InsertFile)
        fun enabled(u: PaletteUnits) = paletteItems(u).filter { it.action in inserts }.associate { it.label to it.enabled }
        assertEquals(mapOf("Insert Photo…" to true, "Insert File…" to true), enabled(live))
        for (missing in listOf(live.copy(connected = false), live.copy(pane = false, paneCount = 0), live.copy(tab = false), live.copy(session = false))) {
            assertEquals(mapOf("Insert Photo…" to false, "Insert File…" to false), enabled(missing))
        }
    }

    @Test fun insertPhotoAsksForAnImageAndInsertFileForAnyDocument() {
        assertEquals("image/*", insertMime(PaletteAction.InsertPhoto))
        assertEquals("*/*", insertMime(PaletteAction.InsertFile))
        val live = PaletteUnits(saved = emptyList(), removable = true, connected = true, session = true, tab = true, pane = true,
            paneCount = 1, floating = false, zoomed = false)
        val others = paletteItems(live).map { it.action }.filter { it != PaletteAction.InsertPhoto && it != PaletteAction.InsertFile }
        assertTrue(others.isNotEmpty())
        for (action in others) assertNull("$action", insertMime(action))
    }
}
