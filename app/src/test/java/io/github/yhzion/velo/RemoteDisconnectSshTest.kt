package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * What a Disconnect (#630) leaves behind of an ssh login, and what must not come of it: a read of the pool's questions
 * that began before the Disconnect is dropped, not asked or answered afterwards; the phone key the closed login asked
 * to install is not installed, as that would be a new connection to the remote; and a remote is not opened again before
 * the pool ended dropping the old login, so that drop cannot reach the new one.
 *
 * The first rules are [SshQuestions]' own, on a scripted pool; the others run on [AppController] with the pool
 * ([PoolStandIn]) and the core ([ShadowVeloCore]) as stand-ins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class, PoolStandIn::class], instrumentedPackages = [CorePackage])
class RemoteDisconnectSshTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var app: AppController
    private lateinit var remote: Remote

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main thread's work until [done], for the other threads' too, or fails after 5 s. */
    private fun await(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (true) {
            idle()
            if (done()) return
            if (System.currentTimeMillis() > until) fail("$what did not happen in 5 s")
            Thread.sleep(10)
        }
    }

    /** The app with one saved ssh login, its connection made and its first dial sent. */
    private fun sshApp() {
        val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
        HostStore(prefs).also { it.migrate() }.saveRemote("Lab", SSH)
        PoolStandIn.events.clear()
        ShadowVeloCore.onConnect = { PoolStandIn.events += "connect" }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        remote = app.saved.single()
        await("the pool's setup and the dial") { app.sshPoolReady && PoolStandIn.events.contains("connect") }
    }

    @After fun end() {
        PoolStandIn.holdForget = null
        ShadowVeloCore.onConnect = null
        if (::app.isInitialized) app.destroy()
        idle()
    }

    // The rules of SshQuestions, on a scripted pool.

    @Test fun aListReadBeforeTheLoginWasClosedIsNeitherAskedNorAnsweredAfterwards() {
        val pool = RecordingPool()
        val secrets = SshSecrets(FakePrefs(), FakeSealer(), FakeKeys())
        val notices = RecordingNotices()
        val questions = SshQuestions(pool, secrets, notices)
        val unknown = SshQuestion(1, "hostkey", LOGIN, HOST_PORT, keyType = "ssh-ed25519", fingerprint = "new")
        pool.queue = json(unknown)
        val atRead = questions.loginsNow()
        // The remote is disconnected between the read and its handling: the user is not asked.
        questions.disconnected(LOGIN)
        questions.handle(parseQuestions(pool.queue)!!, atRead)
        assertNull(questions.pending.value)
        assertTrue(notices.asked.isEmpty())
        assertTrue(pool.answers.isEmpty())
        // A read that began after the Disconnect is dropped too: no new login was opened.
        questions.poll()
        assertNull(questions.pending.value)
        assertTrue(pool.answers.isEmpty())

        // The same for a remote removed meanwhile.
        val atRemovedRead = questions.loginsNow()
        questions.removed(LOGIN)
        questions.handle(parseQuestions(pool.queue)!!, atRemovedRead)
        assertNull(questions.pending.value)

        // And for one the stores would have answered: nothing is sent for a closed login.
        secrets.trustHostKey(HOST_PORT, "ssh-ed25519 other")
        val known = SshQuestion(2, "hostkey", LOGIN, HOST_PORT, keyType = "ssh-ed25519", fingerprint = "other")
        pool.queue = json(known)
        val atKnownRead = questions.loginsNow()
        questions.disconnected(LOGIN)
        questions.handle(parseQuestions(pool.queue)!!, atKnownRead)
        assertTrue(pool.answers.isEmpty())

        // A new login of the remote: its questions are handled again.
        questions.opened(LOGIN)
        pool.queue = json(SshQuestion(3, "prompt", LOGIN, "Verification code:"))
        questions.poll()
        assertEquals(SshQuestion(3, "prompt", LOGIN, "Verification code:"), questions.pending.value)
        pool.queue = json(SshQuestion(4, "hostkey", LOGIN, HOST_PORT, keyType = "ssh-ed25519", fingerprint = "other"))
        questions.poll()
        assertEquals(listOf(4L to SSH_TRUST), pool.answers.map { it.first to it.second })
    }

    @Test fun thePhoneKeyOfALoginClosedBeforeItsInstallIsNotInstalledAndANewLoginsIs() {
        val pool = RecordingPool()
        val secrets = SshSecrets(FakePrefs(), FakeSealer(), FakeKeys())
        secrets.trustHostKey(HOST_PORT, "ssh-ed25519 other")
        val installs = mutableListOf<Runnable>()
        val questions = SshQuestions(pool, secrets, RecordingNotices(), background = { installs += it })
        fun password(id: Long, retry: Boolean) = SshQuestion(id, "password", LOGIN, "Enter the SSH password for alice on studio.example.", retry = retry, loginId = id + 100)
        fun logIn(id: Long, retry: Boolean = false) {
            pool.queue = json(password(id, retry))
            questions.poll()
            assertEquals(password(id, retry), questions.pending.value)
            questions.answer(id.toLong(), "123456", ok = true, savePassword = true, installKey = true)
            // The login connects: the phone key is read, then installed, off the main thread.
            questions.connected(LOGIN)
            assertEquals(1, installs.size)
        }
        logIn(1)
        // The remote is disconnected before that ran.
        questions.disconnected(LOGIN)
        installs.removeAt(0).run()
        assertTrue("a closed login gets no key", pool.installs.isEmpty())
        assertTrue("and what the phone remembers for the login stays", secrets.hasPassword(LOGIN))

        questions.opened(LOGIN)
        // A retry is the user's again, so the second login asks too, although a password is saved.
        logIn(2, retry = true)
        installs.removeAt(0).run()
        assertEquals("the install carries the authorizing handshake, not the question ID", listOf(LOGIN to 102L), pool.installs)
    }

    // The same through the app's controller.

    @Test fun aReadOfThePoolThatBeganBeforeADisconnectIsNotAskedAfterIt() {
        sshApp()
        checkNotNull(app.connectionOf(remote))
        reader(app).poll()
        await("the read") { readerIdle() }
        val reads = PoolStandIn.events.count { it == "read" }
        // Nothing of main runs from here until the Disconnect: what the reader posts is handled after it.
        PoolStandIn.queue = json(SshQuestion(7, "hostkey", SSH, HOST_PORT, keyType = "ssh-ed25519", fingerprint = "new"))
        reader(app).poll()
        awaitUnrun("the read of the question") { PoolStandIn.events.count { it == "read" } > reads }
        // The list was read, and posted to main, before the remote is disconnected.
        app.disconnectRemote(remote.id)
        idle()
        await("the pool's drop of the login") { PoolStandIn.events.any { it.startsWith("forget-ended") } }
        await("the reads after it") { readerIdle() }
        idle()
        assertNull("no SSH question is shown for a remote the user disconnected", app.sshQuestions.pending.value)
        assertFalse(SSH in app.sshQuestions.needsAnswer.value)
        assertFalse(PoolStandIn.events.any { it.startsWith("answer") })
        assertFalse(PoolStandIn.events.any { it.startsWith("install") })
    }

    @Test fun theRemoteIsOpenedAgainOnlyOnceThePoolDroppedTheOldLogin() {
        sshApp()
        val hold = CountDownLatch(1)
        PoolStandIn.holdForget = hold
        app.disconnectRemote(remote.id)
        await("the drop began") { PoolStandIn.events.any { it.startsWith("forget-began") } }
        val dials = PoolStandIn.events.count { it == "connect" }

        val firstClose = app.sshQuestions.loginsNow()
        app.disconnectRemote(remote.id)
        assertEquals("a repeat Disconnect must not start another close", firstClose, app.sshQuestions.loginsNow())
        app.connectRemote(remote.id, makeActive = true)
        // Still disconnected, and nothing was dialed: the pool still drops the old login.
        assertTrue(app.saved.single().disconnected)
        assertNull(app.connectionOf(remote))
        assertEquals(dials, PoolStandIn.events.count { it == "connect" })

        hold.countDown()
        await("the remote is opened again and dialed") { app.connectionOf(remote) != null && PoolStandIn.events.count { it == "connect" } > dials }
        val all = PoolStandIn.events.toList()
        assertFalse(app.saved.single().disconnected)
        assertSame(app.connectionOf(remote), app.active)
        assertTrue("the dial follows the end of the drop", all.indexOfFirst { it.startsWith("forget-ended") } < all.lastIndexOf("connect"))
    }

    @Test fun aReadStartedWhileClosedRedeliversTheSameQuestionAfterReopen() {
        val q = SshQuestion(7, "prompt", LOGIN, "Verification code:")
        val pool = ScriptedPool(json(q))
        val questions = SshQuestions(pool, SshSecrets(FakePrefs(), FakeSealer(), FakeKeys()))
        val posted = ArrayDeque<Runnable>()
        val reader = SshQuestionReader(pool, background = { it.run() }, post = { posted.addLast(it) }, handle = {},
            loginsNow = questions::loginsNow, handleOf = questions::handle)
        questions.disconnected(LOGIN)
        reader.poll()
        questions.opened(LOGIN)
        posted.removeFirst().run()
        assertNull(questions.pending.value)
        reader.poll()
        posted.removeFirst().run()
        assertEquals(q, questions.pending.value)
        reader.poll()
        assertTrue("an unchanged snapshot in the same login is still deduplicated", posted.isEmpty())
        reader.close()
    }

    /** Waits for the reader's thread, running nothing of main meanwhile (the looper is paused between the test's own runs). */
    private fun awaitUnrun(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            if (System.currentTimeMillis() > until) fail("$what did not happen in 5 s")
            Thread.sleep(10)
        }
    }

    private fun reader(app: AppController): SshQuestionReader =
        app.javaClass.getDeclaredField("sshQuestionReader").apply { isAccessible = true }.get(app) as SshQuestionReader

    /** The app's question reader has no read running or waiting (its own flag, under its lock). */
    private fun readerIdle(): Boolean {
        fun field(of: Any, name: String): Any = of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)
        val reader = field(app, "sshQuestionReader")
        return synchronized(field(reader, "lock")) { !(field(reader, "reading") as Boolean) }
    }

    private class RecordingPool : SshPool {
        var queue = "[]"
        val answers = mutableListOf<Triple<Long, String, Boolean>>()
        val installs = mutableListOf<Pair<String, Long>>()
        override fun questions(): String = queue
        override fun answer(id: Long, answer: String, ok: Boolean): Boolean { answers += Triple(id, answer, ok); return true }
        override fun installKeyForLogin(target: String, loginId: Long, publicLine: String, timeoutMs: Int): Int { installs += target to loginId; return 0 }
    }

    private class RecordingNotices : SshQuestions.Notices {
        val asked = mutableListOf<SshQuestion>()
        override fun ask(question: SshQuestion) { asked += question }
        override fun clear(target: String) {}
    }

    private companion object {
        const val LOGIN = "ssh://alice@studio.example:2222"
        const val HOST_PORT = "studio.example:2222"
        const val SSH = "ssh://lab@127.0.0.1:18630"
        fun json(vararg questions: SshQuestion): String = Json.encodeToString(questions.toList())
    }
}

/**
 * The SSH pool, absent from a JVM test: it is made at once ([init]), answers what it is asked, and keeps what was done
 * to it in [events], in order: each read, answer, install and forget. When [holdForget] is set, the next forget waits
 * on it between its two lines.
 * A worker of the pool adds to [events] while the test reads it with `any`, `count` or `toList`, so the list's
 * iteration runs on a copy: a synchronized list throws [java.util.ConcurrentModificationException] in that read (#850).
 */
@Implements(SshNative::class)
class PoolStandIn {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        val events = CopyOnWriteArrayList<String>()
        @Volatile var queue = "[]"
        @Volatile var holdForget: CountDownLatch? = null

        @JvmStatic @Implementation fun init(stateDir: String): Int = 0

        @JvmStatic @Implementation fun questions(): String { events += "read"; return queue }

        @JvmStatic @Implementation fun answer(id: Long, answer: String, ok: Boolean): Boolean { events += "answer $id"; return true }

        @JvmStatic @Implementation fun installKeyForLogin(locator: String, loginId: Long, publicLine: String, timeoutMs: Int): Int { events += "install $locator"; return 0 }

        @JvmStatic @Implementation fun setIdentities(pems: Array<String>): Int = 0

        @JvmStatic @Implementation fun forget(locator: String): Int {
            events += "forget-began $locator"
            holdForget?.let { holdForget = null; it.await() }
            events += "forget-ended $locator"
            return 0
        }
    }
}
