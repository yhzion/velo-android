package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import io.github.yhzion.velo.ComposerFailure
import io.github.yhzion.velo.HostConnection
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The palette's Insert File… and Insert Photo… (#656): the read on its worker, its limit, and what the notices say. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InsertDocumentTest {
    private val main = Handler(Looper.getMainLooper())
    private val photo = ComposerAttachment("photo.png", byteArrayOf(1, 2))

    /** A connection's upload notice, error notice and send, as [insertDocument] sees them. */
    private class Host(var answer: ComposerFailure? = null) : InsertHost {
        var running = false
        override val busy get() = uploading != null || running
        override var uploading: String? = null
        override var uploadOwner: Any? = null
        override var error: String? = null
        val sends = mutableListOf<Pair<String, List<ComposerAttachment>>>()
        override fun send(text: String, files: List<ComposerAttachment>, done: (ComposerFailure?) -> Unit): Boolean {
            sends += text to files
            done(answer)
            return answer == null
        }
    }

    @Test fun aReadThatNeverReturnsEndsTheNoticeAtTheLimitAndALaterInsertIsTaken() {
        val host = Host()
        val release = CountDownLatch(1)
        insertDocument(host, { release.await(30, TimeUnit.SECONDS); photo }, main)
        assertEquals("Uploading file…", host.uploading)
        shadowOf(Looper.getMainLooper()).idleFor(READ_LIMIT_MS, TimeUnit.MILLISECONDS)
        // The read is still blocked: main alone ended the notice.
        assertEquals(1L, release.count)
        assertNull(host.uploading)
        assertNull(host.uploadOwner)
        assertEquals("Could not read the file.", host.error)
        // The notice no longer refuses: the next insert is taken and sent.
        host.error = null
        val other = ComposerAttachment("notes.txt", byteArrayOf(3))
        insertDocument(host, { other }, main)
        awaitMain()
        assertNull(host.error)
        assertEquals(listOf("" to listOf(other)), host.sends)
        // The first read returns at last: its result is dropped, and nothing more is sent.
        release.countDown()
        awaitMain()
        assertEquals(listOf("" to listOf(other)), host.sends)
        assertNull(host.uploading)
        assertNull(host.error)
    }

    @Test fun aSentFileEndsTheNoticeWithNoError() {
        val host = Host()
        insertDocument(host, { photo }, main)
        awaitMain()
        assertEquals(listOf("" to listOf(photo)), host.sends)
        assertNull(host.uploading)
        assertNull(host.error)
        // The limit was taken away with the result.
        shadowOf(Looper.getMainLooper()).idleFor(READ_LIMIT_MS, TimeUnit.MILLISECONDS)
        assertNull(host.error)
    }

    @Test fun anUnreadableDocumentShowsItsReasonAndSendsNothing() {
        val host = Host()
        insertDocument(host, { throw IOException("Could not open the selected file.") }, main)
        awaitMain()
        assertEquals("Could not open the selected file.", host.error)
        assertNull(host.uploading)
        assertTrue(host.sends.isEmpty())
    }

    @Test fun aDocumentOverTheLimitIsRefusedBeforeTheSend() {
        val host = Host()
        val big = ByteArray(8 * 1024 * 1024 + 1)
        insertDocument(host, { ComposerAttachment("big.bin", readComposerBytes(ByteArrayInputStream(big), null)) }, main)
        awaitMain()
        assertEquals("Choose a file of 8 MiB or less.", host.error)
        assertNull(host.uploading)
        assertTrue(host.sends.isEmpty())
    }

    @Test fun aChangedTargetNamesTheFileInTheErrorNotice() {
        val host = Host(answer = HostConnection.composerFailure("TargetChangedBeforeWrite"))
        insertDocument(host, { photo }, main)
        awaitMain()
        assertEquals(listOf("" to listOf(photo)), host.sends)
        assertEquals("photo.png was not sent. The original pane or connection changed. Check it before sending again.", host.error)
        assertNull(host.uploading)
    }

    @Test fun aBusyConnectionRefusesTheInsertWithoutReading() {
        val host = Host().apply { running = true }
        var read = false
        insertDocument(host, { read = true; photo }, main)
        assertEquals("Another send is still in progress.", host.error)
        assertNull(host.uploading)
        assertTrue(!read && host.sends.isEmpty())
    }

    @Test fun aNoticeTakenAwayDuringTheReadSendsNothing() {
        val host = Host()
        val release = CountDownLatch(1)
        insertDocument(host, { release.await(30, TimeUnit.SECONDS); photo }, main)
        // The connection was destroyed: it cleared the notice.
        host.uploading = null
        host.uploadOwner = null
        release.countDown()
        awaitMain()
        assertTrue(host.sends.isEmpty())
        assertNull(host.error)
    }

    /** Waits for the worker to post its result to main, then runs it. */
    private fun awaitMain() {
        val looper = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (looper.isIdle && System.nanoTime() < end) Thread.sleep(5)
        looper.idle()
    }
}
