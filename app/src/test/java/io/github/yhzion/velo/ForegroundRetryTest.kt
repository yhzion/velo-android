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
 * Opening the app starts a remote's tries over from the first gap (#801), also while the background
 * connection kept the process and its cores alive: [AppController.retryOnForeground] dials the
 * remote that is waiting out a backoff, and leaves alone the ones a returning network leaves alone.
 * The core is [ShadowVeloCore], whose `connect` is the dial counted here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ForegroundRetryTest {
    private var app: AppController? = null
    private val dialed = CopyOnWriteArrayList<String>()

    @After fun destroy() {
        // What the test queued on [SystemCalls] ends before anything is taken apart, so that nothing of it lands later.
        finishSystemCalls()
        app?.destroy()
        idle()
        ShadowVeloCore.onConnect = null
        dialed.clear()
    }

    @Test fun comingToTheForegroundDialsARemoteWaitingOutABackoffAndLeavesAConnectedOneAlone() {
        ShadowVeloCore.onConnect = { dialed += it }
        app = controller()
        val controller = app!!
        await("both saved remotes' first dials") { dialed.size == 2 }
        val work = controller.saved.single { it.url == "https://work.example.ts.net" }
        val lab = controller.saved.single { it.url == "https://lab.example.ts.net" }
        val waiting = checkNotNull(controller.connectionOf(work))
        // The process was kept alive while the app was away, and the core waits out a long gap.
        waiting.publish(UiState(server = "work.example.ts.net", status = "reconnecting"))
        idle()
        assertEquals("reconnecting", waiting.state.status)

        controller.retryOnForeground()

        // The waiting remote dials again, the connected one does not: the same calls a returning
        // network makes, so opening the app starts the tries over from 1 second as a new process does.
        await("the foreground dial") { dialed.size >= 3 }
        assertEquals(listOf(work.url, lab.url).toSet(), dialed.take(2).toSet())
        assertEquals(work.url, dialed[2])
        assertEquals(3, dialed.size)
    }

    /** A controller with two saved remotes, which connect as they are made. */
    private fun controller(): AppController {
        val context = context()
        val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
        val store = HostStore(prefs)
        store.saveRemote("Work", "https://work.example.ts.net")
        store.saveRemote("Lab", "https://lab.example.ts.net")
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
