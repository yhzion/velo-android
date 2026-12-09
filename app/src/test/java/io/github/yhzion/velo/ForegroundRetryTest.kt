package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Opening the app wakes a core that is waiting between two tries (#801), also while the background connection kept the
 * process and its cores alive. The wake is the core's own ([VeloCore.wake]): it ends that wait only, and leaves a dial
 * in progress, a connected link, a stopped login and a stream's own wait as they are, replacing nothing and clearing
 * no notice. The core is [ShadowVeloCore], which records each `wake` and each `connect`; a `connect` is what a dial
 * and an SSH host's waiting notice would be replaced by, so none of these tests may see a second one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class, ShadowSshNative::class],
    instrumentedPackages = [CorePackage])
class ForegroundRetryTest {
    private var app: AppController? = null
    private val dialed = CopyOnWriteArrayList<String>()

    @After fun destroy() {
        // What the test queued on [SystemCalls] ends before anything is taken apart, so that nothing of it lands later.
        finishSystemCalls()
        app?.destroy()
        idle()
        ShadowVeloCore.onConnect = null
        ShadowVeloCore.wakes.clear()
        dialed.clear()
    }

    @Test fun aForegroundWakeWakesTheCoreAndDoesNotConnectAgain() {
        ShadowVeloCore.onConnect = { dialed += it }
        app = controller("https://work.example.ts.net")
        val controller = app!!
        await("the saved remote's first dial") { dialed.size == 1 }
        val work = controller.saved.single()
        // The process was kept alive while the app was away, and the core waits between two tries.
        checkNotNull(controller.connectionOf(work)).publish(UiState(server = "work.example.ts.net", status = "reconnecting"))
        idle()

        controller.retryOnForeground()

        // The core is woken, and nothing dials again: the tries start over from the first gap inside the
        // core, where a wait between two of them ends, not by a connect that would replace a dial or note.
        assertEquals(1, ShadowVeloCore.wakes.size)
        assertEquals(1, dialed.size)
    }

    @Test fun aForegroundWakeLeavesADialInProgressAlone() {
        // Held inside connect: the app's one dial is still under way while the app comes to the foreground.
        val dialing = CountDownLatch(1)
        ShadowVeloCore.onConnect = { url -> dialed += url; dialing.await(10, TimeUnit.SECONDS) }
        try {
            app = controller("https://work.example.ts.net")
            await("the saved remote's dial") { dialed.size == 1 }

            app!!.retryOnForeground()

            // The core decides whether it waits between tries; a dial under way is not one, so no second
            // dial replaces it.
            assertEquals(1, ShadowVeloCore.wakes.size)
            assertEquals(1, dialed.size)
        } finally {
            dialing.countDown()
        }
    }

    @Test fun aForegroundWakeKeepsAnSshHostsWaitingNotice() {
        ShadowVeloCore.onConnect = { dialed += it }
        app = controller("ssh://me@example")
        val controller = app!!
        await("the saved remote's first dial") { dialed.size == 1 }
        val remote = controller.saved.single()
        // A login that failed and waits between its tries: the state `reconnectingSince`'s stand-in answers.
        checkNotNull(controller.connectionOf(remote)).publish(UiState(server = "me@example", status = "error"))
        // The pool's own reads land first, then the host's notice, where one from the pool would go.
        Thread.sleep(50)
        idle()
        controller.sshQuestions.handle(listOf(SshQuestion(
            id = 9, kind = "notice", target = remote.url, text = "Approve elsewhere: https://example.test/approve",
        )))
        assertEquals(9L, controller.sshQuestions.pending.value?.id)

        controller.retryOnForeground()

        // No main-thread turn between the two reads: the host is still waiting for its approval's answer,
        // and nothing dialled again. A connect would have cleared the notice (`SshQuestions.retry`).
        assertEquals(9L, controller.sshQuestions.pending.value?.id)
        assertEquals(1, ShadowVeloCore.wakes.size)
        assertEquals(1, dialed.size)
    }

    /** A controller with one saved remote at [url], which connects as it is made. */
    private fun controller(url: String): AppController {
        val context = context()
        val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
        HostStore(prefs).saveRemote("Work", url)
        return AppController(
            context,
            FakeRailRules(onLeft = false),
            FakeRailTapJudges()::make,
            FakeRailShake(),
            FakeKeySoundCore(),
            FakeGlobalTabRules(),
        ).also { app = it }
    }

    private fun context() = ApplicationProvider.getApplicationContext<Application>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun finishSystemCalls() {
        val ran = CountDownLatch(1)
        SystemCalls.submit { ran.countDown() }
        check(ran.await(5, TimeUnit.SECONDS))
    }

    /** Until [done], with what the main thread's posts run meanwhile. */
    private fun await(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 15_000_000_000L
        while (!done() && System.nanoTime() < until) {
            idle()
            Thread.sleep(20)
        }
        if (!done()) fail("timed out waiting for $what")
    }
}
