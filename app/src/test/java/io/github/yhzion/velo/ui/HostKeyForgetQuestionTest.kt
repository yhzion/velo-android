package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.PoolRecorder
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.FailureReason
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.sshHostPort
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val STUDIO = "ssh://alice@studio.example:2222"
private const val OTHER = "ssh://bob@other.example"
private const val JUMP = "ops@bastion.example"
private const val TRUSTED = "ssh-ed25519 SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"

/**
 * The question before the host key's Forget (#922) is about one remote and one host, and it forgets that host and no other: the
 * key and every password saved for it. It stands only while the row is still of that remote and that host, so it never names a
 * key it does not forget; the sidebar's popover and the settings' page are the same panel and keep the same rule.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, PoolRecorder::class], instrumentedPackages = [CorePackage])
class HostKeyForgetQuestionTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController
    private var current by mutableStateOf(Remote("-", "-", "-"))

    @After fun stop() {
        ShadowVeloCore.onConnect = null
        ConnectionEnds.forget(STUDIO)
        ConnectionEnds.forget(OTHER)
        reader = null
        if (::app.isInitialized) app.destroy()
    }

    /** One saved ssh remote, a second that is not saved (the pool's stand-in knows one remote), and their hosts and a jump host trusted. */
    private fun start() {
        val store = HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }
        store.saveRemote("Studio", STUDIO)
        PoolRecorder.events.clear()
        ShadowVeloCore.onConnect = { }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        for (url in listOf(STUDIO, OTHER, "ssh://$JUMP")) app.sshSecrets.trustHostKey(sshHostPort(url)!!, TRUSTED)
        current = remote(STUDIO)
    }

    private fun remote(url: String) = if (url == OTHER) Remote("other-id", "Other", OTHER) else app.saved.first { it.url == url }

    /** The remote's details as the sidebar's popover shows them ([inSettings] false) or as the settings' page. */
    /** What the panel reads the phone keeps ([LocalSshKeptReader]); null: the app's own reader. */
    private var reader: ((String) -> SshKept?)? = null

    private fun show(inSettings: Boolean) = compose.setContent {
        CompositionLocalProvider(LocalSshKeptReader provides reader) { VeloTheme(UiSize.Medium) {
            if (inSettings) {
                val session = rememberSettingsSession()
                CompositionLocalProvider(LocalSettingsSession provides session) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { RemoteDetailsPanel(app, current) {} }
                }
            } else RemoteDetailsPanel(app, current) {}
        } }
    }

    /** Waits until [until]; [advance]: the steps the panel waits between its moves ([delay]) are let pass on the test clock. */
    private fun settle(advance: Boolean = false, until: () -> Boolean) {
        val limit = System.currentTimeMillis() + 5_000
        while (!until()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (advance) compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
            if (System.currentTimeMillis() > limit) fail("the details did not settle in 5 s")
            Thread.sleep(10)
        }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [latch] while idling the main looper: a read hands its result back on the main thread, so the work it starts runs on the main thread's turn. */
    private fun awaitMain(latch: CountDownLatch, seconds: Long = 5): Boolean {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (latch.count > 0L && System.currentTimeMillis() < limit) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return latch.count == 0L
    }

    /** The notice under the rows is a live region that speaks through its content description. */
    private fun noticeShown(words: String) = compose.onAllNodesWithContentDescription(words).fetchSemanticsNodes().isNotEmpty()

    private fun forgetHostKey() {
        compose.onNodeWithContentDescription(SshDetail.HostKey.forgetDescription).performScrollTo().performClick()
    }

    private fun noQuestion() = compose.onAllNodesWithText(HOST_KEY_FORGET_TITLE).assertCountEquals(0)

    private fun hostKeysKept() {
        for (url in listOf(STUDIO, OTHER, "ssh://$JUMP")) assertEquals(url, TRUSTED, app.sshSecrets.hostKey(sshHostPort(url)!!))
    }

    private fun theQuestionFollowsTheHostWhoseKeyChanged(inSettings: Boolean) {
        start()
        val hop = "ssh://$JUMP"
        ConnectionEnds.recordError(STUDIO, FailureReason.KeyChanged, hop)
        show(inSettings)
        settle { shows("bastion.example:22 · ED25519") }
        forgetHostKey()
        compose.onNodeWithText(hostKeyForgetQuestion("bastion.example:22")).assertExists()

        // The changed key goes away while the question is open: the row is the remote's own again and the question
        // about the jump host's key is gone, not left to forget the remote's key under the jump host's name.
        compose.runOnUiThread { ConnectionEnds.recordError(STUDIO, FailureReason.Unreachable, hop) }
        settle { shows("studio.example:2222 · ED25519") }
        noQuestion()
        hostKeysKept()

        // It does not come back with the jump host's key: only a new tap asks again.
        compose.runOnUiThread { ConnectionEnds.recordError(STUDIO, FailureReason.KeyChanged, hop) }
        settle { shows("bastion.example:22 · ED25519") }
        noQuestion()
        hostKeysKept()

        // The new question names the jump host, and its answer forgets that host's key (and the passwords saved for it) and no other.
        forgetHostKey()
        compose.onNodeWithText(hostKeyForgetQuestion("bastion.example:22")).assertExists()
        compose.onNodeWithTag("forget-host-key-confirm").performClick()
        settle { app.sshSecrets.hostKey(sshHostPort(hop)!!) == null }
        assertEquals(TRUSTED, app.sshSecrets.hostKey(sshHostPort(STUDIO)!!))
        assertEquals(TRUSTED, app.sshSecrets.hostKey(sshHostPort(OTHER)!!))
    }

    @Test fun inTheSidebarPopoverTheQuestionFollowsTheHostWhoseKeyChanged() = theQuestionFollowsTheHostWhoseKeyChanged(inSettings = false)

    @Test fun inTheSettingsPageTheQuestionFollowsTheHostWhoseKeyChanged() = theQuestionFollowsTheHostWhoseKeyChanged(inSettings = true)

    private fun anotherRemoteDoesNotInheritTheQuestion(inSettings: Boolean) {
        start()
        show(inSettings)
        settle { shows("studio.example:2222 · ED25519") }
        forgetHostKey()
        compose.onNodeWithText(hostKeyForgetQuestion("studio.example:2222")).assertExists()

        // The panel is given another remote while the question is open: the question is not carried over to it.
        compose.runOnUiThread { current = remote(OTHER) }
        settle { shows("other.example:22 · ED25519") }
        noQuestion()
        hostKeysKept()

        // Its own Forget asks about its own host and forgets that one only; the first remote's key and the jump host's stay.
        forgetHostKey()
        compose.onNodeWithText(hostKeyForgetQuestion("other.example:22")).assertExists()
        compose.onNodeWithTag("forget-host-key-confirm").performClick()
        settle { app.sshSecrets.hostKey(sshHostPort(OTHER)!!) == null }
        assertEquals(TRUSTED, app.sshSecrets.hostKey(sshHostPort(STUDIO)!!))
        assertEquals(TRUSTED, app.sshSecrets.hostKey(sshHostPort("ssh://$JUMP")!!))
    }

    @Test fun inTheSidebarPopoverAnotherRemoteDoesNotInheritTheQuestion() = anotherRemoteDoesNotInheritTheQuestion(inSettings = false)

    @Test fun inTheSettingsPageAnotherRemoteDoesNotInheritTheQuestion() = anotherRemoteDoesNotInheritTheQuestion(inSettings = true)

    private fun aReadThatEndsAfterTheHostChangedDoesNotTakeTheRowsPlace(inSettings: Boolean) {
        start()
        val hop = "ssh://$JUMP"
        ConnectionEnds.recordError(STUDIO, FailureReason.KeyChanged, hop)
        // The reads of the jump host that start once its key is being forgotten wait for the test: they are the Forget's own
        // re-read. [started] and [ended] count them, so the test knows when every one of them has returned.
        val holding = AtomicBoolean(false)
        val started = AtomicInteger()
        val ended = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        reader = { url ->
            if (url == hop && holding.get()) {
                started.incrementAndGet()
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            app.sshKept(url).also { if (url == hop && holding.get()) ended.incrementAndGet() }
        }
        show(inSettings)
        settle { shows("bastion.example:22 · ED25519") }
        forgetHostKey()
        compose.onNodeWithText(hostKeyForgetQuestion("bastion.example:22")).assertExists()
        // Held from here on: nothing started before this answer is the Forget's, and the pool's setup has not changed the row's key.
        holding.set(true)
        compose.onNodeWithTag("forget-host-key-confirm").performClick()
        settle { app.sshSecrets.hostKey(sshHostPort(hop)!!) == null }
        assertTrue("the Forget's re-read did not start", awaitMain(entered))

        // While it waits the connection recovers and the row is the remote's own again, read for it.
        compose.runOnUiThread { ConnectionEnds.recordError(STUDIO, FailureReason.Unreachable, hop) }
        settle { shows("studio.example:2222 · ED25519") }

        // The Forget's re-read of the jump host ends now, late. Its notice comes after the rows were set from it, or refused, so
        // once the notice is shown the late read has been applied or dropped; no time is waited, and the row is then still the remote's own.
        release.countDown()
        settle(advance = true) { noticeShown(SshDetail.HostKey.notice) }
        settle { ended.get() == started.get() }
        assertTrue(shows("studio.example:2222 · ED25519"))
        assertTrue(!shows("bastion.example"))
        assertEquals(TRUSTED, app.sshSecrets.hostKey(sshHostPort(STUDIO)!!))
    }

    @Test fun inTheSidebarPopoverAReadThatEndsAfterTheHostChangedDoesNotTakeTheRowsPlace() = aReadThatEndsAfterTheHostChangedDoesNotTakeTheRowsPlace(inSettings = false)

    @Test fun inTheSettingsPageAReadThatEndsAfterTheHostChangedDoesNotTakeTheRowsPlace() = aReadThatEndsAfterTheHostChangedDoesNotTakeTheRowsPlace(inSettings = true)

    @Test fun aReadIsTheRowsOnlyWhileItIsOfTheHostTheRowShows() {
        val readOfJump = KeptRead("ssh://$JUMP", SshKept("bastion.example:22", TRUSTED, null, false))
        val readOfStudio = KeptRead(STUDIO, SshKept("studio.example:2222", TRUSTED, null, false))
        assertSame(readOfStudio, currentKeptRead(STUDIO, readOfStudio))
        assertNull(currentKeptRead(STUDIO, readOfJump))
        assertNull(currentKeptRead("ssh://$JUMP", readOfStudio))
        assertNull(currentKeptRead(STUDIO, null))
    }

    @Test fun aQuestionIsAskedOnlyOfRowsThatAreOfTheHostItForgets() {
        val studio = Remote("a", "Studio", STUDIO)
        val other = Remote("b", "Other", OTHER)
        val readOfJump = KeptRead("ssh://$JUMP", SshKept("bastion.example:22", TRUSTED, null, false))
        val readOfStudio = KeptRead(STUDIO, SshKept("studio.example:2222", TRUSTED, null, false))

        // The rows still are the jump host's while the key is the remote's now: no question whose words would name the wrong key.
        assertNull(askAboutHostKey(studio, STUDIO, readOfJump))
        assertNull(askAboutHostKey(studio, STUDIO, null))
        val ask = askAboutHostKey(studio, STUDIO, readOfStudio)
        assertNotNull(ask)
        assertEquals(STUDIO, ask!!.host)
        assertEquals("studio.example:2222", ask.shown)
        assertEquals(hostKeyForgetQuestion("studio.example:2222"), hostKeyForgetQuestion(ask.shown))

        // It stands for that remote and that host only.
        assertTrue(ask.stands(studio, STUDIO))
        assertTrue(!ask.stands(studio, "ssh://$JUMP"))
        assertTrue(!ask.stands(other, STUDIO))
        assertTrue(!ask.stands(Remote("a", "Studio", OTHER), STUDIO))
    }
}
