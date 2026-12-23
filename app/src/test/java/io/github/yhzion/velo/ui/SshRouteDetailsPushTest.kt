package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.PoolRecorder
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.FailureReason
import io.github.yhzion.velo.core.sshHostPort
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

private const val LAB = "ssh://alice@studio.example:2222"
private const val BASTION = "ops@bastion.example"

/**
 * The Advanced rows of an ssh remote's details keep each change at once (#886), and the SSH pool has each at once too
 * (#887): a connection open meanwhile dials by the route it was last given. On [AppController], with the pool
 * ([PoolRecorder]) and the core ([ShadowVeloCore]) as stand-ins.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, PoolRecorder::class], instrumentedPackages = [CorePackage])
class SshRouteDetailsPushTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController

    @After fun stop() {
        ShadowVeloCore.onConnect = null
        if (::app.isInitialized) app.destroy()
    }

    /** Waits for the Host key row of [hostPort]: Compose can be idle while the panel reads the key on Dispatchers.IO. */
    private fun awaitHostKeyRow(hostPort: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText("$hostPort · ED25519", substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun click(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()

    @Test fun aHopKeptInTheDetailsIsGivenToThePoolAtOnce() {
        HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }.saveRemote("Lab", LAB)
        PoolRecorder.events.clear()
        ShadowVeloCore.onConnect = { }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        val until = System.currentTimeMillis() + 5_000
        while (!app.sshPoolReady) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > until) fail("the pool's setup did not end in 5 s")
            Thread.sleep(10)
        }
        PoolRecorder.events.clear()

        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, app.saved.single()) {} } }
        // Closed while nothing is kept. Opened, a hop typed is added, and the pool has the new route as it is kept.
        click("remote-details-advanced-row")
        compose.onNode(hasSetTextAction() and hasContentDescription("Jump host")).performScrollTo().performTextInput(BASTION)
        click("remote-details-jump-add")
        compose.waitForIdle()
        assertTrue(PoolRecorder.events.toString(), "route $LAB {\"jumps\":[\"$BASTION\"]}" in PoolRecorder.events)

        // Removed again, the pool has that too: the login is reached by its own address once more.
        compose.onNodeWithContentDescription("Remove $BASTION").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("route $LAB ", PoolRecorder.events.last())
    }

    @Test fun theHostKeyForgetForgetsTheKeyOfTheJumpHostWhoseKeyChangedNotTheRemotesOwn() {
        HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }.saveRemote("Lab", LAB)
        PoolRecorder.events.clear()
        ShadowVeloCore.onConnect = { }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        val trusted = "ssh-ed25519 SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"
        val hop = "ssh://$BASTION"
        app.sshSecrets.trustHostKey(sshHostPort(LAB)!!, trusted)
        app.sshSecrets.trustHostKey(sshHostPort(hop)!!, trusted)
        // The core reported the remote's last failure as the jump host's changed key (#887).
        ConnectionEnds.recordError(LAB, FailureReason.KeyChanged, hop)

        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, app.saved.single()) {} } }
        // The Host key row is the hop's while that is the remote's last failure, and its Forget forgets that key.
        awaitHostKeyRow("bastion.example:22")
        compose.onNodeWithContentDescription(SshDetail.HostKey.forgetDescription).performScrollTo().performClick()
        // It asks first, and names the host whose key it would forget: the jump host's, not the remote's own.
        compose.onNodeWithText(hostKeyForgetQuestion("bastion.example:22")).assertExists()
        assertEquals(trusted, app.sshSecrets.hostKey("bastion.example:22"))
        compose.onNodeWithTag("forget-host-key-confirm").performClick()
        val until = System.currentTimeMillis() + 5_000
        while (app.sshSecrets.hostKey("bastion.example:22") != null) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > until) fail("the jump host's key was not forgotten")
            Thread.sleep(10)
        }
        assertEquals("the remote's own key stays", trusted, app.sshSecrets.hostKey("studio.example:2222"))
        ConnectionEnds.forget(LAB)
    }

    @Test fun theHostKeyRowSwitchesToTheJumpHostWhenTheSameHopsFailureTurnsIntoKeyChanged() {
        HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }.saveRemote("Lab", LAB)
        PoolRecorder.events.clear()
        ShadowVeloCore.onConnect = { }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        val trusted = "ssh-ed25519 SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"
        val hop = "ssh://$BASTION"
        app.sshSecrets.trustHostKey(sshHostPort(LAB)!!, trusted)
        app.sshSecrets.trustHostKey(sshHostPort(hop)!!, trusted)
        // First reported at the hop as Unreachable: the Host key row stays the remote's own.
        ConnectionEnds.recordError(LAB, FailureReason.Unreachable, hop)
        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, app.saved.single()) {} } }
        awaitHostKeyRow("studio.example:2222")
        compose.onNodeWithText("studio.example:2222 · ED25519", substring = true).assertExists()

        // While Details stays open, the same hop's failure becomes KeyChanged: the row recomposes to the hop's key
        // (ConnectionEnds.errors is snapshot state, #887's review P3), and Forget forgets the hop's key.
        compose.runOnUiThread { ConnectionEnds.recordError(LAB, FailureReason.KeyChanged, hop) }
        awaitHostKeyRow("bastion.example:22")
        compose.onNodeWithText("bastion.example:22 · ED25519", substring = true).assertExists()
        compose.onNodeWithContentDescription(SshDetail.HostKey.forgetDescription).performScrollTo().performClick()
        // It asks first, and names the host whose key it would forget: the jump host's, not the remote's own.
        compose.onNodeWithText(hostKeyForgetQuestion("bastion.example:22")).assertExists()
        assertEquals(trusted, app.sshSecrets.hostKey("bastion.example:22"))
        compose.onNodeWithTag("forget-host-key-confirm").performClick()
        val until = System.currentTimeMillis() + 5_000
        while (app.sshSecrets.hostKey("bastion.example:22") != null) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > until) fail("the jump host's key was not forgotten after error changed")
            Thread.sleep(10)
        }
        assertEquals("the remote's own key stays", trusted, app.sshSecrets.hostKey("studio.example:2222"))
        ConnectionEnds.forget(LAB)
    }

    @Test fun cancellingTheHostKeyQuestionForgetsNothing() {
        HostStore(context.getSharedPreferences("velo", Context.MODE_PRIVATE)).also { it.migrate() }.saveRemote("Lab", LAB)
        PoolRecorder.events.clear()
        ShadowVeloCore.onConnect = { }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        val trusted = "ssh-ed25519 SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"
        app.sshSecrets.trustHostKey(sshHostPort(LAB)!!, trusted)
        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, app.saved.single()) {} } }
        awaitHostKeyRow("studio.example:2222")
        compose.onNodeWithContentDescription(SshDetail.HostKey.forgetDescription).performScrollTo().performClick()
        // The question names both what goes: the key and the saved passwords (the words say so; nothing is erased yet).
        compose.onNodeWithText(HOST_KEY_FORGET_TITLE).assertExists()
        compose.onNodeWithText(hostKeyForgetQuestion("studio.example:2222")).assertExists()
        compose.onNodeWithTag("forget-host-key-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(HOST_KEY_FORGET_TITLE).assertDoesNotExist()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(trusted, app.sshSecrets.hostKey("studio.example:2222"))
    }
}
