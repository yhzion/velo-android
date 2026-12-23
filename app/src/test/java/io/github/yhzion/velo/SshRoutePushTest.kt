package io.github.yhzion.velo

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.FailureReason
import io.github.yhzion.velo.core.ProxyScheme
import io.github.yhzion.velo.core.SshRoute
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

private const val LAB = "ssh://alice@studio.example:2222"
private const val GATE = "ssh://ops@gate.example"
private const val BASTION = "ssh://ops@bastion.example"

/**
 * What the app hands the SSH pool for a login's route (#887), on [AppController] with the pool ([PoolRecorder]) and the
 * core ([ShadowVeloCore]) as stand-ins: each route the pool is given, in order, beside each dial the core was asked for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class, PoolRecorder::class], instrumentedPackages = [CorePackage])
class SshRoutePushTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var app: AppController

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main thread's work until [done], for the other threads' too, or fails after 5 s. */
    private fun await(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (true) {
            idle()
            if (done()) return
            if (System.currentTimeMillis() > until) fail("$what did not happen in 5 s: ${PoolRecorder.events}")
            Thread.sleep(10)
        }
    }

    /** The phone's one remote before the app starts, with [route] kept for its login when given. */
    private fun phone(route: SshRouteDraft?) {
        val store = HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }
        store.saveRemote("Lab", LAB)
        if (route != null) assertTrue(store.saveSshRoute(LAB, route))
    }

    private fun startApp() {
        PoolRecorder.events.clear()
        ShadowVeloCore.onConnect = { url -> PoolRecorder.events += "connect $url" }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
    }

    /** Where in what the pool was given and asked for [event] comes; -1 when it never does. */
    private fun at(event: String) = PoolRecorder.events.indexOfFirst { it == event }

    @After fun end() {
        PoolRecorder.failInit = false
        ShadowVeloCore.onConnect = null
        if (::app.isInitialized) app.destroy()
        idle()
    }

    @Test fun aSavedRouteIsGivenToThePoolBeforeItsRemoteDials() {
        phone(SshRouteDraft(jumps = listOf("ops@bastion")))
        startApp()
        await("the pool's setup and the dial") { at("connect $LAB") >= 0 }
        val events = PoolRecorder.events.toList()
        // The record as the store keeps it, before the connection's first dial.
        val given = events.indexOf("route $LAB {\"jumps\":[\"ops@bastion\"]}")
        assertTrue(events.toString(), given >= 0 && given < events.indexOf("connect $LAB"))
        assertEquals(1, events.count { it.startsWith("route ") })
    }

    @Test fun aRemoteAddedWhileThePoolRunsIsGivenItsRouteBeforeItsConnectionDials() {
        phone(null)
        startApp()
        await("the pool's setup and the first remote's dial") { at("connect $LAB") >= 0 }
        // The first remote goes, so that the one added is the app's only ssh remote.
        app.removeRemote(app.saved.single().id)
        await("the pool is told") { at("forget $LAB") >= 0 }
        idle()
        PoolRecorder.events.clear()

        assertNull(app.pairRemote("Gate", GATE, SshRouteDraft(jumps = listOf("ops@bastion"))))
        await("the dial") { at("connect $GATE") >= 0 }
        val events = PoolRecorder.events.toList()
        val given = events.indexOf("route $GATE {\"jumps\":[\"ops@bastion\"]}")
        assertTrue(events.toString(), given >= 0 && given < events.indexOf("connect $GATE"))
        assertEquals(SshRoute(jumps = listOf("ops@bastion")), app.store.sshRoute(GATE))
    }

    @Test fun aRouteKeptForALoginWhileThePoolRunsIsGivenAtOnce() {
        phone(null)
        startApp()
        // The dial too: it can come after the setup, and would then land in the list compared below.
        await("the pool's setup and the dial") { app.sshPoolReady && at("connect $LAB") >= 0 }
        PoolRecorder.events.clear()

        assertTrue(app.saveSshRoute(LAB, SshRouteDraft(jumps = listOf("ops@bastion", "ops@inner:2222"))))
        assertEquals(listOf("route $LAB {\"jumps\":[\"ops@bastion\",\"ops@inner:2222\"]}"), PoolRecorder.events.toList())
        // The whole record goes, jump hosts and proxy together.
        assertTrue(app.saveSshRoute(LAB, SshRouteDraft(jumps = listOf("ops@inner:2222"), scheme = ProxyScheme.Http, host = "proxy.example", port = "3128")))
        assertEquals("""route $LAB {"jumps":["ops@inner:2222"],"proxy":{"scheme":"http","host":"proxy.example","port":3128}}""", PoolRecorder.events.last())
        // Nothing kept: the login is reached by its own address.
        assertTrue(app.saveSshRoute(LAB, SshRouteDraft()))
        assertEquals("route $LAB ", PoolRecorder.events.last())
        // A draft that cannot be kept gives the pool nothing.
        assertFalse(app.saveSshRoute(LAB, SshRouteDraft(jumps = listOf("-oProxyCommand=x@gate"))))
        assertEquals(3, PoolRecorder.events.size)
    }

    @Test fun aRemovedRemotesRouteIsTakenFromThePoolWithIt() {
        phone(SshRouteDraft(jumps = listOf("ops@bastion")))
        startApp()
        await("the pool's setup and the dial") { at("connect $LAB") >= 0 }
        PoolRecorder.events.clear()

        app.removeRemote(app.saved.single().id)
        await("the pool is told") { at("forget $LAB") >= 0 }
        val events = PoolRecorder.events.toList()
        val cleared = events.indexOf("route $LAB ")
        assertTrue(events.toString(), cleared >= 0 && cleared < events.indexOf("forget $LAB"))
        assertNull(app.store.sshRoute(LAB))
    }

    @Test fun withNoPoolMadeNothingIsGivenToIt() {
        PoolRecorder.failInit = true
        phone(SshRouteDraft(jumps = listOf("ops@bastion")))
        startApp()
        await("the dial, which a failed setup does not hold") { at("connect $LAB") >= 0 }
        assertNull(app.pairRemote("Gate", GATE, SshRouteDraft(jumps = listOf("ops@bastion"))))
        assertTrue(app.saveSshRoute(GATE, SshRouteDraft(jumps = listOf("ops@inner"))))
        idle()
        assertTrue(PoolRecorder.events.toString(), PoolRecorder.events.none { it.startsWith("route ") })
        assertTrue(PoolRecorder.events.toString(), PoolRecorder.events.filterNot { it.startsWith("connect ") }.all { it == "init" })
        // Kept for when a pool is made.
        assertEquals(SshRoute(jumps = listOf("ops@inner")), app.store.sshRoute(GATE))
    }

    @Test fun aRemoteThatConnectedTellsItsJumpHostsLoginSo() {
        phone(SshRouteDraft(jumps = listOf("ops@bastion.example")))
        startApp()
        await("the pool's setup and the dial") { at("connect $LAB") >= 0 }

        // The bastion asks its question, as the pool's questions reach the app, and the user has not answered.
        app.sshQuestions.handle(listOf(SshQuestion(1, "prompt", BASTION, "Verification code:")))
        assertEquals(BASTION, app.sshQuestions.pending.value?.target)
        assertTrue(BASTION in app.sshQuestions.needsAnswer.value)
        // The pool takes the question back, as it does when a login ends: the login stays one that waits for the user.
        app.sshQuestions.handle(emptyList(), app.sshQuestions.loginsNow())
        assertNull(app.sshQuestions.pending.value)
        assertTrue(BASTION in app.sshQuestions.needsAnswer.value)

        // The remote connected, so the bastion's login did too: it is told so, and waits for no answer any more.
        checkNotNull(app.connectionOf(app.saved.single())).publish(UiState(status = "connected"))
        idle()
        assertFalse(app.sshQuestions.needsAnswer.value.toString(), BASTION in app.sshQuestions.needsAnswer.value)
    }

    @Test fun aRemoteThatConnectedLeavesNoChangedJumpHostKeyForItsDetailsToActOn() {
        phone(SshRouteDraft(jumps = listOf("ops@bastion.example")))
        startApp()
        await("the pool's setup and the dial") { at("connect $LAB") >= 0 }
        // Its last failure was the bastion's changed key, as the core reports it (#887).
        ConnectionEnds.recordError(LAB, FailureReason.KeyChanged, BASTION)
        assertEquals(BASTION, ConnectionEnds.changedKeyHost(LAB))

        // Connected, that is no longer what stopped it: its Details show its own key again.
        checkNotNull(app.connectionOf(app.saved.single())).publish(UiState(status = "connected"))
        idle()
        assertNull(ConnectionEnds.changedKeyHost(LAB))
        ConnectionEnds.forget(LAB)
    }

    @Test fun aJumpHostsQuestionIsAskedWhileARemoteUnderWayIsReachedThroughItThoughItsOwnRemoteWasDisconnected() {
        // The bastion is a remote too, which the user disconnects in this run: from then on its own questions are dropped.
        val store = HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }
        val bastion = checkNotNull(store.saveRemote("Bastion", BASTION))
        store.saveRemote("Lab", LAB)
        assertTrue(store.saveSshRoute(LAB, SshRouteDraft(jumps = listOf("ops@bastion.example"))))
        startApp()
        app.disconnectRemote(bastion.id)
        await("the pool's setup and the dial") { at("connect $LAB") >= 0 }

        // The remote under way is reached through the bastion: the question of its chain is the app's to ask.
        app.sshQuestions.handle(listOf(SshQuestion(1, "password", BASTION, "Enter the SSH password for ops on bastion.example.", loginId = 4)))
        assertEquals(BASTION, app.sshQuestions.pending.value?.target)
        app.sshQuestions.handle(emptyList(), app.sshQuestions.loginsNow())
    }

    @Test fun aRemoteTakenAwaySettlesAJumpHostThatOnlyARemoteNotDiallingIsReachedThrough() {
        // Another remote reaches the bastion too, but it is disconnected, and dials nothing.
        val idle = "ssh://carol@inner.example"
        val store = HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }
        val quiet = checkNotNull(store.saveRemote("Idle", idle))
        assertTrue(store.saveSshRoute(idle, SshRouteDraft(jumps = listOf("ops@bastion.example"))))
        store.setRemoteDisconnected(quiet.id, true)
        store.saveRemote("Lab", LAB)
        assertTrue(store.saveSshRoute(LAB, SshRouteDraft(jumps = listOf("ops@bastion.example"))))
        startApp()
        await("the pool's setup and the dial") { at("connect $LAB") >= 0 }
        app.sshQuestions.handle(listOf(SshQuestion(1, "password", BASTION, "Enter the SSH password for ops on bastion.example.", loginId = 4)))
        assertEquals(setOf(BASTION), app.sshQuestions.needsAnswer.value)

        // The remote is disconnected: nobody dials through the bastion, so its question and its wait go.
        app.disconnectRemote(app.saved.first { it.url == LAB }.id)
        idle()
        assertNull(app.sshQuestions.pending.value)
        assertTrue(app.sshQuestions.needsAnswer.value.toString(), app.sshQuestions.needsAnswer.value.isEmpty())
    }
}

/**
 * The SSH pool, absent from a JVM test: it is made at once ([init], failing while [failInit] is set), and keeps what was
 * done to it in [events], in order: each route it was given, with the text it was given, and each forget and key install.
 * The rest of SshNative answers as Robolectric's defaults do.
 */
@Implements(SshNative::class)
class PoolRecorder {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        val events = CopyOnWriteArrayList<String>()

        /** The next init fails, as a library that cannot make the pool would. */
        @Volatile var failInit = false

        @JvmStatic @Implementation fun init(stateDir: String): Int {
            events += "init"
            return if (failInit) 22 else 0 // EINVAL
        }

        @JvmStatic @Implementation fun questions(): String = "[]"

        @JvmStatic @Implementation fun answer(id: Long, answer: String, ok: Boolean): Boolean = true

        @JvmStatic @Implementation fun setIdentities(pems: Array<String>): Int = 0

        @JvmStatic @Implementation fun setRoute(locator: String, json: String): Int {
            events += "route $locator $json"
            return 0
        }

        @JvmStatic @Implementation fun installKeyForLogin(locator: String, loginId: Long, publicLine: String, timeoutMs: Int): Int {
            events += "install $locator $loginId"
            return 0
        }

        @JvmStatic @Implementation fun forget(locator: String): Int {
            events += "forget $locator"
            return 0
        }
    }
}
