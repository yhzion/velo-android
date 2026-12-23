package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * How opening a file the remote hands over ends, for a caller that waits for it (#791): a file a Rex user asked this
 * phone to open, whose request [UrlOpens] answers with [FileOpen]. The download's answer, the question before an app
 * package and the person's answer are driven through [RemoteFileOpener] over [ShadowVeloCore]'s download calls, so
 * each branch here is the one a request of Rex takes (the review of round 1 of #811: no branch that answers a
 * request was tested).
 *
 * The copy the question is about is the cached one: `not_modified` answers with it, so no bytes are fetched and the
 * copy's name alone decides whether the question before an app package is asked ([asksBeforeOpening]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RemoteFileOpensTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private var conn: HostConnection? = null

    /**
     * The process's opener, made now: Robolectric shares the object across test classes, and one an earlier
     * class made holds that class's cache folder ([RemoteFileOpener.resetForTests]).
     */
    private val opener: RemoteFileOpener
        get() = RemoteFileOpener.of(context)

    @Before fun ownOpener() {
        RemoteFileOpener.resetForTests()
        // FileProvider keeps its path rules for an authority in a static cache, and Robolectric makes a new cache
        // folder for each test method. A rule made in an earlier test names no root of this test's copy, so
        // `getUriForFile` would throw and the opener would say the copy could not be opened. Forget the rules with
        // the folder, so each test reads its own.
        @Suppress("UNCHECKED_CAST")
        (ReflectionHelpers.getStaticField(FileProvider::class.java, "sCache") as MutableMap<String, Any>).clear()
    }

    @After fun clear() {
        opener.question?.let { opener.dismiss(it) }
        ShadowVeloCore.downloadBegin = { _, _, _, _ -> """{"status":"error","code":"not_found"}""" }
        ShadowVeloCore.downloadFetch = { _, _, _, _ -> -2L }
        ShadowVeloCore.downloadRelease = { _, _ -> false }
        ShadowVeloCore.downloads.clear()
        conn?.destroy()
        RemoteFileOpener.resetForTests()
    }

    private fun connection(): HostConnection =
        fakeConnection(context, UiState(status = "connected", server = "velo", session = "s", window = "w", focused = "block:one"))
            .also { conn = it }

    /** A copy already kept for [path] of [conn], as an earlier download leaves it, and a core that says it is current. */
    private fun keep(conn: HostConnection, path: String, name: String) {
        val dir = File(File(context.cacheDir, RemoteFileOpener.ROOT), cacheKey(conn.url, path))
        File(dir, "version").apply { parentFile?.mkdirs(); writeText("v1") }
        val copy = File(File(dir, "file"), name)
        copy.parentFile?.mkdirs()
        copy.writeText("not an app package; only its name is looked at")
        ShadowVeloCore.downloadBegin = { _, _, _, _ -> """{"status":"not_modified"}""" }
    }

    /**
     * The main thread's turns until [holds]: the download runs on a thread of its own and posts its end to the main
     * thread, which a paused looper runs only when the test asks. It gives up after six seconds.
     */
    private fun idleUntil(what: String, holds: () -> Boolean) {
        repeat(600) {
            shadowOf(Looper.getMainLooper()).idle()
            if (holds()) return
            Thread.sleep(10)
        }
        fail("$what did not come")
    }

    /** The path of a tap can hold spaces (#1334): the remote is asked for it once, as the terminal shows it. */
    @Test
    fun aPathWithSpacesIsAskedForAsItIs() {
        val conn = connection()
        var ended = false
        opener.open(conn, "block:one", "/home/me/My Docs/a b.txt", done = { ended = true })
        idleUntil("the answer") { ended }
        assertEquals(listOf("begin block:one /home/me/My Docs/a b.txt - 1"), ShadowVeloCore.downloads)
    }

    /** A copy of the server's own file is none of the same path on another machine it shows panes of (#1343). */
    @Test
    fun aCopyIsKeptForTheMachineOfThePane() {
        val conn = fakeConnection(context, UiState(status = "connected", server = "velo", session = "s", window = "w", focused = "block:one",
            blocks = mapOf("block:one" to BlockInfo(), "block:there" to BlockInfo(rexHost = "host:b")))).also { this.conn = it }
        keep(conn, "/home/u/notes.pdf", "notes.pdf")
        ShadowVeloCore.downloadBegin = { _, _, _, _ -> """{"status":"error","code":"Timeout"}""" }
        for (block in listOf("block:one", "block:there")) {
            var ended = false
            opener.open(conn, block, "/home/u/notes.pdf", done = { ended = true })
            idleUntil("the answer for $block") { ended }
        }
        assertEquals(listOf("begin block:one /home/u/notes.pdf v1", "begin block:there /home/u/notes.pdf -"),
            ShadowVeloCore.downloads.map { it.substringBeforeLast(' ') })
    }

    @Test
    fun aDownloadThePersonStoppedIsAnsweredDeclined() {
        val conn = connection()
        val heard = mutableListOf<FileOpen>()
        ShadowVeloCore.downloadBegin = { _, _, _, _ -> """{"status":"error","code":"Canceled"}""" }
        opener.open(conn, "block:one", "/home/u/tool.apk", done = { heard += it })
        idleUntil("the stop's answer") { heard.isNotEmpty() }
        assertEquals(listOf<FileOpen>(FileOpen.Declined), heard)
    }

    @Test
    fun aDownloadThatFailedAnswersTheNoticesWords() {
        val conn = connection()
        val heard = mutableListOf<FileOpen>()
        ShadowVeloCore.downloadBegin = { _, _, _, _ -> """{"status":"error","code":"Timeout","message":"no"}""" }
        opener.open(conn, "block:one", "/home/u/tool.apk", done = { heard += it })
        idleUntil("the failure's answer") { heard.isNotEmpty() }
        // The words the person reads are the words the asking client hears, as a forward's failure carries them.
        val said = "Could not open the file: the remote did not answer."
        assertEquals(listOf<FileOpen>(FileOpen.Failed(said)), heard)
        assertEquals(said, conn.error)
    }

    @Test
    fun aFileThatAsksNoQuestionIsOpenedAndTheRequestHearsHow() {
        // The copy is no app package: the opener opens it at once (`finish`'s `Outcome.Open` without a question),
        // and the request hears how that ended: the app for the copy took it, not a refusal.
        val conn = connection()
        keep(conn, "/home/u/notes.pdf", "notes.pdf")
        val heard = mutableListOf<FileOpen>()
        opener.open(conn, "block:one", "/home/u/notes.pdf", done = { heard += it })
        idleUntil("the opened copy's answer") { heard.isNotEmpty() }
        assertNull(opener.question)
        assertEquals(listOf<FileOpen>(FileOpen.Launched(LinkLaunch.Opened)), heard)
        assertNull(conn.error)
        // The viewer of a PDF took the copy's own URI, under the authority Velo shares it by.
        val started = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started?.action)
        assertEquals("${context.packageName}.updates", started?.data?.authority)
        assertEquals("content", started?.data?.scheme)
        assertTrue("${started?.type}", started?.type?.contains("pdf") == true)
    }

    @Test
    fun theQuestionBeforeAnAppPackageAnsweredOpensTheCopyAndTheRequestHearsHow() {
        // Open on the question on screen (`answer`, not one another replaced) opens the copy and answers the
        // request with how that ended: the app for the copy took it, not a refusal.
        val conn = connection()
        keep(conn, "/home/u/tool.apk", "tool.apk")
        val heard = mutableListOf<FileOpen>()
        opener.open(conn, "block:one", "/home/u/tool.apk", done = { heard += it })
        idleUntil("the question before an app package") { opener.question != null }
        assertEquals(emptyList<FileOpen>(), heard)
        opener.answer(opener.question!!)
        assertNull(opener.question)
        assertEquals(listOf<FileOpen>(FileOpen.Launched(LinkLaunch.Opened)), heard)
        assertNull(conn.error)
    }

    @Test
    fun aQuestionAnotherReplacedIsAnsweredReplacedAndNeitherAnswerOfItTellsAnybody() {
        val conn = connection()
        keep(conn, "/home/u/tool.apk", "tool.apk")
        keep(conn, "/home/u/other.apk", "other.apk")
        val first = mutableListOf<FileOpen>()
        opener.open(conn, "block:one", "/home/u/tool.apk", done = { first += it })
        idleUntil("the question before an app package") { opener.question != null }
        val asked = opener.question!!
        assertEquals("tool.apk", asked.file.name)
        assertEquals(PRINTED_PATH, asked.why)
        assertEquals(emptyList<FileOpen>(), first)

        // A second file's question takes the screen: the first caller hears that nobody answered its question.
        val second = mutableListOf<FileOpen>()
        opener.open(conn, "block:one", "/home/u/other.apk", done = { second += it })
        idleUntil("the replacing question") { opener.question != null && opener.question !== asked }
        assertEquals(listOf<FileOpen>(FileOpen.Replaced), first)
        val replacing = opener.question!!

        // The replaced question is no longer on screen: answering or dismissing it opens nothing and tells nobody.
        opener.answer(asked)
        opener.dismiss(asked)
        assertEquals(listOf<FileOpen>(FileOpen.Replaced), first)
        assertEquals(emptyList<FileOpen>(), second)
        assertSame(replacing, opener.question)

        // The question on screen: the person's dismiss is a decline, told once.
        opener.dismiss(replacing)
        assertNull(opener.question)
        assertEquals(listOf<FileOpen>(FileOpen.Declined), second)
        opener.dismiss(replacing)
        assertEquals(listOf<FileOpen>(FileOpen.Declined), second)
    }

    @Test
    fun aFileOfARemoteThatIsNoFileThereAnswersNoFile() {
        val conn = connection()
        val heard = mutableListOf<FileOpen>()
        ShadowVeloCore.downloadBegin = { _, _, _, _ -> """{"status":"error","code":"not_found"}""" }
        opener.open(conn, "block:one", "/home/u/tool.apk", done = { heard += it })
        idleUntil("the missing file's answer") { heard.isNotEmpty() }
        assertEquals(listOf<FileOpen>(FileOpen.NoFile), heard)
    }
}
