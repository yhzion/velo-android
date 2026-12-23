package io.github.yhzion.velo.ui

import android.net.Uri
import android.os.Looper
import io.github.yhzion.velo.HostConnection
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The run of Upload to Shell Folder… (#1057) over a connection of its own: one item at a time,
 * each under a token of its own, the connection claimed meanwhile, and every way an item or the
 * whole run can end. Nothing is sent twice.
 */
@RunWith(RobolectricTestRunner::class)
class ShellUploadQueueTest {
    private class Send(val token: Long, val archive: ShellArchive, val done: (ShellUploadOutcome) -> Unit)

    /** A connection as the queue sees it. A send ends at once with [answer], or waits until the test ends it. */
    private class Host : ShellUploadHost {
        override var busy = false
        override var uploading: String? = null
        override var uploadOwner: Any? = null
        private var tokens = 0L
        var noToken = false
        var sentBytes = 0L
        val canceled = mutableListOf<Long>()
        val sends = mutableListOf<Send>()
        var answer: ShellUploadOutcome? = null
        override fun token(): Long? = if (noToken) null else ++tokens
        override fun sent() = sentBytes
        override fun cancel(token: Long) {
            canceled += token
        }
        override fun upload(token: Long, archive: ShellArchive, done: (ShellUploadOutcome) -> Unit) {
            sends += Send(token, archive, done)
            answer?.let(done)
        }
    }

    private val host = Host()
    private lateinit var scope: CoroutineScope
    /** How the archive of [item] is read; the default is a one-entry archive of three bytes. */
    private var reading: (UploadItem, (Long) -> Unit) -> ShellArchive = { item, read -> read(3); ShellArchive(item.name, ByteArray(1536), 1, 3) }

    @After fun end() {
        if (::scope.isInitialized) scope.cancel()
    }

    private fun item(name: String) = UploadItem(name, Uri.parse("content://test.docs/document/$name"), false)

    private fun queue(vararg names: String): ShellUploadQueue {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return ShellUploadQueue(host, scope) { item, read -> reading(item, read) }.also { q -> names.forEach { q.add(item(it)) } }
    }

    /** Runs what the workers posted to main until [condition] holds, for a few seconds at most. */
    private fun await(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < end) {
            looper.idle()
            if (!condition()) Thread.sleep(5)
        }
        looper.idle()
        assertTrue("the run reached the state the test waits for", condition())
    }

    private fun UploadItem.done(): UploadResult = (state as? UploadState.Done)?.result ?: error("$name is ${state}")

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private class HeldRead {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun waitForRelease() {
            entered.countDown()
            try {
                check(release.await(30, TimeUnit.SECONDS))
            } catch (e: InterruptedException) {
                interrupted.countDown()
                throw e
            }
        }

        fun assertInterrupted() {
            try {
                assertTrue("abandoned provider read was interrupted", interrupted.await(5, TimeUnit.SECONDS))
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun itemsGoOneAtATimeEachUnderItsOwnTokenAndTheConnectionIsClaimedForTheRun() {
        // Held, since a read that ends at once can be sent before start() returns.
        val held = HeldRead()
        reading = { item, read ->
            if (item.name == "a.txt") held.waitForRelease()
            read(3)
            ShellArchive(item.name, ByteArray(1536), 1, 3)
        }
        host.answer = ShellUploadOutcome.Inserted("/srv/a")
        val queue = queue("a.txt", "b.txt")
        assertEquals(2, queue.queued)
        assertNull(host.uploadOwner)
        queue.start()
        try {
            // The first item is read under the claim: nothing is sent before its archive is in, and the claim holds the connection.
            assertTrue(queue.running)
            assertNotNull(host.uploadOwner)
            assertEquals("Uploading a.txt…", host.uploading)
            assertTrue(queue.inFlight === queue.items[0])
            assertTrue(queue.items[0].state is UploadState.Reading)
            assertEquals(UploadState.Queued, queue.items[1].state)
            assertTrue(host.sends.isEmpty())
        } finally {
            held.release.countDown()
        }
        await { !queue.running }
        assertEquals(listOf(1L, 2L), host.sends.map { it.token })
        assertEquals(listOf("a.txt", "b.txt"), host.sends.map { it.archive.name })
        assertEquals(UploadResult.Inserted("/srv/a"), queue.items[0].done())
        assertEquals(UploadResult.Inserted("/srv/a"), queue.items[1].done())
        assertNull(queue.inFlight)
        // The run's end gives the claim back.
        assertNull(host.uploadOwner)
        assertNull(host.uploading)
        assertNull(queue.notice)
        assertTrue(host.canceled.isEmpty())
        // A second Upload has nothing left to send.
        queue.start()
        assertEquals(2, host.sends.size)
    }

    @Test fun aBusyConnectionLeavesTheItemsQueuedAndSaysWhy() {
        host.busy = true
        host.answer = ShellUploadOutcome.Inserted("/srv/a")
        val queue = queue("a.txt")
        queue.start()
        assertFalse(queue.running)
        assertEquals(UPLOAD_BUSY, queue.notice)
        assertEquals(1, queue.queued)
        assertNull(host.uploadOwner)
        // Once the connection is free, the same items go.
        host.busy = false
        queue.start()
        await { !queue.running }
        assertEquals(1, host.sends.size)
        assertNull(queue.notice)
    }

    @Test fun cancelOfAnItemBeingReadDropsItsLateResultAndTheRunGoesOn() {
        val held = HeldRead()
        // Held too, since a read that ends at once can be sent before cancel() returns.
        val next = HeldRead()
        reading = { item, _ ->
            (if (item.name == "slow.txt") held else next).waitForRelease()
            ShellArchive(item.name, ByteArray(1536), 1, 0)
        }
        host.answer = ShellUploadOutcome.Inserted("/srv/fast.txt")
        val queue = queue("slow.txt", "fast.txt")
        val slow = queue.items[0]
        queue.start()
        await { held.entered.count == 0L }
        try {
            queue.cancel(slow)
            assertEquals(UploadResult.NotUploaded(UPLOAD_CANCELED), slow.done())
            assertEquals(UPLOAD_CANCELED, (slow.state as UploadState.Done).result.let { (it as UploadResult.NotUploaded).reason })
            // The next item starts at once; nothing of the slow one is ever sent.
            assertTrue(queue.inFlight === queue.items[1])
            held.assertInterrupted()
        } finally {
            next.release.countDown()
        }
        await { !queue.running }
        assertEquals(listOf("fast.txt"), host.sends.map { it.archive.name })
        assertEquals(UploadResult.Inserted("/srv/fast.txt"), queue.items[1].done())
        assertTrue(host.canceled.isEmpty())
    }

    /** The regression of a cancel during the core's send: the item must still be under way, so its token is the one canceled. */
    @Test fun cancelOfAnItemBeingSentCancelsItsOwnTokenAndTheCoresAnswerEndsIt() {
        val queue = queue("a.txt", "b.txt")
        val first = queue.items[0]
        val second = queue.items[1]
        queue.start()
        await { host.sends.size == 1 }
        assertTrue(queue.inFlight === first)
        assertEquals(UploadState.Sending(1536, 0), first.state)
        queue.cancel(first)
        assertEquals(UploadState.Sending(1536, 0, canceling = true), first.state)
        assertEquals(listOf(1L), host.canceled)
        // A second Cancel changes nothing, and the next item waits for the core's answer.
        queue.cancel(first)
        assertEquals(listOf(1L), host.canceled)
        assertEquals(1, host.sends.size)
        host.sends[0].done(ShellUploadOutcome.Refused("Canceled"))
        assertEquals(UploadResult.NotUploaded(UPLOAD_CANCELED), first.done())
        await { host.sends.size == 2 }
        assertTrue(queue.inFlight === second)
        // Cancelling an ended item asks the core for nothing.
        queue.cancel(first)
        assertEquals(listOf(1L), host.canceled)
        host.sends[1].done(ShellUploadOutcome.Saved("/srv/b.txt"))
        assertEquals(UploadResult.Saved("/srv/b.txt"), second.done())
        assertFalse(queue.running)
        assertNull(host.uploadOwner)
    }

    /** What another machine could not take (#1330) is not the pane's end: the next item is sent, and the list says nothing of a pane that changed. */
    @Test fun anItemThePanesMachineCouldNotTakeDoesNotEndTheRun() {
        val queue = queue("a.txt", "b.txt")
        queue.start()
        await { host.sends.size == 1 }
        host.sends[0].done(HostConnection.shellUploadResult("""{"status":"error","code":"OtherHost"}"""))
        assertEquals(UploadResult.NotUploaded(UPLOAD_OTHER_HOST), queue.items[0].done())
        await { host.sends.size == 2 }
        host.sends[1].done(ShellUploadOutcome.Inserted("/srv/b.txt"))
        assertEquals(UploadResult.Inserted("/srv/b.txt"), queue.items[1].done())
        assertFalse(queue.stopped)
        assertNull(queue.notice)
    }

    @Test fun thePaneChangingUnderASendCancelsItAndUploadsNothingMore() {
        val queue = queue("a.txt", "b.txt", "c.txt")
        val first = queue.items[0]
        queue.start()
        await { host.sends.size == 1 }
        queue.stop()
        assertEquals(listOf(1L), host.canceled)
        assertEquals(UploadState.Sending(1536, 0, canceling = true), first.state)
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[2].done())
        assertEquals(UPLOAD_STOPPED, queue.notice)
        assertTrue(queue.stopped)
        // Until the core answers, the dialog stays open on the item under way.
        assertTrue(queue.running)
        host.sends[0].done(ShellUploadOutcome.Refused("TargetChanged"))
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), first.done())
        assertFalse(queue.running)
        assertEquals(1, host.sends.size)
        assertNull(host.uploadOwner)
        assertNull(host.uploading)
        // Nothing restarts from this list.
        queue.start()
        assertEquals(1, host.sends.size)
    }

    @Test fun thePaneChangingUnderAReadDropsTheReadAndEndsTheRun() {
        val held = HeldRead()
        reading = { item, _ -> held.waitForRelease(); ShellArchive(item.name, ByteArray(1536), 1, 0) }
        val queue = queue("a.txt", "b.txt")
        queue.start()
        await { held.entered.count == 0L }
        queue.stop()
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[0].done())
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        assertFalse(queue.running)
        assertNull(host.uploadOwner)
        held.assertInterrupted()
        assertTrue(host.sends.isEmpty())
    }

    @Test fun aTargetChangeTheCoreReportsEndsTheRun() {
        val queue = queue("a.txt", "b.txt")
        queue.start()
        await { host.sends.size == 1 }
        host.sends[0].done(ShellUploadOutcome.Refused("TargetChanged"))
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[0].done())
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        assertEquals(UPLOAD_STOPPED, queue.notice)
        assertFalse(queue.running)
        assertEquals(1, host.sends.size)
    }

    @Test fun eachEndStaysOnItsRowAndNothingIsSentAgain() {
        val ends = arrayOf(
            ShellUploadOutcome.Inserted("/srv/a"), ShellUploadOutcome.Saved("/srv/b"), ShellUploadOutcome.Refused("FileExists"),
            ShellUploadOutcome.Refused("Timeout"), ShellUploadOutcome.Unconfirmed, ShellUploadOutcome.Refused("Canceled"),
        )
        val queue = queue("a", "b", "c", "d", "e", "f")
        var next = 0
        host.answer = null
        queue.start()
        await { host.sends.size == 1 }
        while (next < ends.size) {
            host.sends[next].done(ends[next])
            next++
            await { host.sends.size == next + 1 || !queue.running }
        }
        await { !queue.running }
        assertEquals(6, host.sends.size)
        val results = queue.items.map { it.done() }.toTypedArray()
        assertEquals(UploadResult.Inserted("/srv/a"), results[0])
        assertEquals(UploadResult.Saved("/srv/b"), results[1])
        assertEquals(UploadResult.NotUploaded(UPLOAD_EXISTS), results[2])
        // A timeout is not known to have published nothing: it says to look, never "Not uploaded".
        assertEquals(UploadResult.Unconfirmed(UPLOAD_UNCONFIRMED), results[3])
        assertEquals(UploadResult.Unconfirmed(UPLOAD_UNCONFIRMED), results[4])
        assertEquals(UploadResult.NotUploaded(UPLOAD_CANCELED), results[5])
        assertEquals(0, queue.queued)
        queue.start()
        assertEquals(6, host.sends.size)
    }

    @Test fun aReadThatFailsOrNeverReturnsEndsItsItemWithTheReason() {
        val held = HeldRead()
        reading = { item, _ ->
            when (item.name) {
                "big" -> throw IOException(UPLOAD_TOO_LARGE)
                "stuck" -> held.waitForRelease()
            }
            ShellArchive(item.name, ByteArray(1536), 1, 0)
        }
        host.answer = ShellUploadOutcome.Inserted("/srv/ok")
        val queue = queue("big", "stuck", "ok")
        queue.start()
        await { held.entered.count == 0L }
        assertEquals(UploadResult.NotUploaded(UPLOAD_TOO_LARGE), queue.items[0].done())
        assertTrue(queue.items[1].state is UploadState.Reading)
        // The limit settles the row and interrupts the worker, rather than leaving it behind.
        idleFor(READ_LIMIT_MS + 1)
        assertEquals(UploadResult.NotUploaded(UPLOAD_UNREADABLE), queue.items[1].done())
        held.assertInterrupted()
        await { !queue.running }
        assertEquals(listOf("ok"), host.sends.map { it.archive.name })
    }

    @Test fun theClaimTakenByADestroyedConnectionEndsTheRun() {
        val queue = queue("a.txt", "b.txt")
        queue.start()
        await { host.sends.size == 1 }
        // destroy() of the connection takes the notice and its owner away while the worker still runs.
        host.uploading = null
        host.uploadOwner = null
        host.sends[0].done(ShellUploadOutcome.Saved("/srv/a.txt"))
        assertEquals(UploadResult.Saved("/srv/a.txt"), queue.items[0].done())
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        assertFalse(queue.running)
        assertEquals(1, host.sends.size)
        assertNull(host.uploading)
    }

    @Test fun aClaimLostUnderAReadSendsNothing() {
        val readingStarted = CountDownLatch(1)
        val finishRead = CountDownLatch(1)
        reading = { item, _ ->
            readingStarted.countDown()
            check(finishRead.await(10, TimeUnit.SECONDS))
            ShellArchive(item.name, ByteArray(1536), 1, 0)
        }
        val queue = queue("a.txt", "b.txt")
        queue.start()
        try {
            assertTrue("the archive read started", readingStarted.await(10, TimeUnit.SECONDS))
            assertTrue(queue.items[0].state is UploadState.Reading)
            host.uploading = null
            host.uploadOwner = null
        } finally {
            finishRead.countDown()
        }
        await { !queue.running }
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[0].done())
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        assertTrue(host.sends.isEmpty())
    }

    @Test fun noTokenFromTheCoreLeavesTheItemNotUploaded() {
        host.noToken = true
        val queue = queue("a.txt", "b.txt")
        queue.start()
        await { !queue.running }
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[0].done())
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        assertEquals(UPLOAD_STOPPED, queue.notice)
        assertTrue(host.sends.isEmpty())
        assertNull(host.uploadOwner)
    }

    @Test fun theDialogGoingCancelsWhatIsUnderWayAndGivesTheClaimBackAtOnce() {
        val queue = queue("a.txt", "b.txt")
        queue.start()
        await { host.sends.size == 1 }
        queue.dispose()
        assertEquals(listOf(1L), host.canceled)
        assertFalse(queue.running)
        assertNull(host.uploadOwner)
        assertNull(host.uploading)
        assertEquals(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED), queue.items[1].done())
        // The core's late answer only ends the row.
        host.sends[0].done(ShellUploadOutcome.Saved("/srv/a.txt"))
        assertEquals(UploadResult.Saved("/srv/a.txt"), queue.items[0].done())
        assertEquals(1, host.sends.size)
    }

    @Test fun theRowHearsHowManyBytesTheTransportTook() {
        val queue = queue("a.txt")
        val only = queue.items[0]
        queue.start()
        await { host.sends.size == 1 }
        host.sentBytes = 300
        idleFor(UPLOAD_POLL_MS * 2)
        assertEquals(UploadState.Sending(1536, 300), only.state)
        // What the core does not report growing is not shown going backward.
        host.sentBytes = 100
        idleFor(UPLOAD_POLL_MS * 2)
        assertEquals(UploadState.Sending(1536, 300), only.state)
        host.sends[0].done(ShellUploadOutcome.Inserted("/srv/a.txt"))
        idleFor(UPLOAD_POLL_MS * 2)
        assertEquals(UploadResult.Inserted("/srv/a.txt"), only.done())
    }

    @Test fun theCoresAnswerIsReadStrictly() {
        assertEquals(ShellUploadOutcome.Inserted("/home/u/a.txt"), HostConnection.shellUploadResult("""{"status":"ok","path":"/home/u/a.txt"}"""))
        assertEquals(ShellUploadOutcome.Saved("/home/u/b"), HostConnection.shellUploadResult("""{"status":"saved","path":"/home/u/b"}"""))
        assertEquals(ShellUploadOutcome.Refused("FileExists"), HostConnection.shellUploadResult("""{"status":"error","code":"FileExists"}"""))
        assertEquals(ShellUploadOutcome.Refused("Timeout"), HostConnection.shellUploadResult("""{"status":"error","code":"Timeout"}"""))
        assertEquals(ShellUploadOutcome.Refused("Unknown"), HostConnection.shellUploadResult("""{"status":"error"}"""))
        // An ok or a saved with no path, a status this app does not know, malformed JSON and no answer confirm nothing.
        for (answer in listOf("""{"status":"ok"}""", """{"status":"saved"}""", """{"status":"done"}""", "not json", "", "null")) {
            assertEquals(answer, ShellUploadOutcome.Unconfirmed, HostConnection.shellUploadResult(answer))
        }
        assertEquals(ShellUploadOutcome.Unconfirmed, HostConnection.shellUploadResult(null))
    }

    @Test fun cancelAllEndsTheItemBeingSentAndTheOnesThatWaitAndGivesTheConnectionBack() {
        val queue = queue("a.txt", "b.txt", "c.txt")
        queue.start()
        await { host.sends.size == 1 }
        assertFalse(queue.canceling)
        queue.cancelAll()
        // The core is asked once to end the one under way; the others end here, and the run waits for the core's answer.
        assertEquals(listOf(1L), host.canceled)
        assertTrue(queue.running)
        assertTrue(queue.canceling)
        for (item in queue.items.drop(1)) assertEquals(UploadResult.NotUploaded(UPLOAD_CANCELED), item.done())
        queue.cancelAll()
        assertEquals(listOf(1L), host.canceled)
        host.sends[0].done(ShellUploadOutcome.Refused("Canceled"))
        assertFalse(queue.running)
        assertFalse(queue.canceling)
        assertEquals(1, host.sends.size)
        assertNull(host.uploadOwner)
        assertFalse("the list is not stopped: more can be added", queue.stopped)
    }

    @Test fun cancelAllDropsTheItemBeingReadAndEndsTheRunAtOnce() {
        val held = HeldRead()
        reading = { item, _ -> held.waitForRelease(); ShellArchive(item.name, ByteArray(1536), 1, 3) }
        val queue = queue("a.txt", "b.txt")
        queue.start()
        assertTrue(held.entered.await(10, TimeUnit.SECONDS))
        queue.cancelAll()
        held.assertInterrupted()
        assertFalse(queue.running)
        for (item in queue.items) assertEquals(UploadResult.NotUploaded(UPLOAD_CANCELED), item.done())
        assertTrue(host.sends.isEmpty())
        assertNull(host.uploadOwner)
    }
}
