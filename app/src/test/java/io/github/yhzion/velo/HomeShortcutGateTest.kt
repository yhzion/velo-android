package io.github.yhzion.velo

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A home-screen shortcut's gate (#545, recheck of PR #555) over a real [AppController] and connection: what its Try
 * Again and its choices dial, and the first dial each attempt counts a failure of. The rule is a fake that answers by
 * the remote's state ([RecordingShortcutRules]); the core's own is tested in `Shortcut.zig`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class HomeShortcutGateTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var app: AppController
    private lateinit var remote: Remote
    private lateinit var conn: HostConnection
    private val reconnects = mutableListOf<HostConnection>()

    @Before fun start() {
        val (a, r) = appWithOneRemote(ApplicationProvider.getApplicationContext<Application>())
        app = a
        remote = r
        conn = checkNotNull(app.connectionOf(r))
        // Its first dial runs once the CA export ends, on the export's thread: the count is still from then on.
        awaitFirstDial(conn)
    }

    @After fun stop() = app.destroy()

    private fun show(rules: ShortcutRules) = compose.setContent {
        VeloTheme(size = UiSize.Medium) {
            homeShortcutGate(app, "velo-shortcut://open/test", rules, leave = {}, reconnect = { reconnects += it }).notice?.invoke()
        }
    }

    /** Down, it is offline; up, its target did not show: both offer Try Again. */
    private fun retryRules(tab: String? = null) = RecordingShortcutRules({ ShortcutTarget(remote.id, "session:a", tab) }) {
        ShortcutOpening(if (it.connected) ShortcutStep.Stalled else ShortcutStep.Offline)
    }

    @Test fun tryAgainOnARemoteThatIsDownDialsThroughTheAppAndCountsFromThatDial() {
        val rules = retryRules()
        show(rules)
        assertEquals(0L, rules.inputs.last().sinceDial)
        compose.onNodeWithTag("shortcut-retry").performClick()
        compose.waitForIdle()
        // The app's Reconnect (an ssh login gets its keys first), not the connection's own.
        assertEquals(listOf(conn), reconnects)
        // Its dial is the next one: a failure of it counts, one of the dial before does not.
        assertEquals(conn.dials + 1, rules.inputs.last().sinceDial)
    }

    @Test fun tryAgainOnAConnectedRemoteAsksForNoDialAndCountsOn() {
        compose.runOnIdle { conn.publish(UiState(status = "connected")) }
        val rules = retryRules()
        show(rules)
        compose.waitForIdle()
        assertTrue(rules.inputs.last().connected)
        val asked = rules.inputs.size
        compose.onNodeWithTag("shortcut-retry").performClick()
        compose.waitForIdle()
        assertTrue(rules.inputs.size > asked)
        assertEquals(emptyList<HostConnection>(), reconnects)
        // No dial was asked for: a failure of the core's own redial, should the link drop now, still counts.
        assertEquals(0L, rules.inputs.last().sinceDial)
    }

    @Test fun tryAgainOnAShownSessionWithoutItsScreenSelectsItAgain() {
        compose.runOnIdle { conn.publish(UiState(status = "connected", session = "session:a")) }
        // As the core's rule (Shortcut.zig, #558): a shown session whose tabs are not known is selected again, and
        // late it stalls. The core asks the server for its screen when none is on its way.
        var late = true
        val rules = RecordingShortcutRules({ ShortcutTarget(remote.id, "session:a") }) {
            ShortcutOpening(if (late) ShortcutStep.Stalled else ShortcutStep.SelectSession)
        }
        ShadowVeloCore.selected.clear()
        show(rules)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), ShadowVeloCore.selected)
        late = false
        compose.onNodeWithTag("shortcut-retry").performClick()
        compose.waitForIdle()
        assertEquals(listOf("session:a"), ShadowVeloCore.selected)
        // Late once more (a state comes, the rule is asked again), and the next Try Again asks again.
        late = true
        compose.runOnIdle { conn.publish(UiState(status = "connected", session = "session:a", window = "window:x")) }
        compose.waitForIdle()
        late = false
        compose.onNodeWithTag("shortcut-retry").performClick()
        compose.waitForIdle()
        assertEquals(listOf("session:a", "session:a"), ShadowVeloCore.selected)
        assertEquals(emptyList<HostConnection>(), reconnects)
    }

    @Test fun aChoiceAsksForNoDialAndCountsOn() {
        compose.runOnIdle { conn.publish(UiState(status = "connected")) }
        val rules = RecordingShortcutRules({ ShortcutTarget(remote.id, "session:a", "window:gone") }) {
            if (it.target.tab == "window:gone") ShortcutOpening(ShortcutStep.TabGone, listOf(ShortcutChoice("session:a", "window:b")))
            else ShortcutOpening(ShortcutStep.Wait)
        }
        show(rules)
        compose.onNodeWithTag("shortcut-choice-0").performClick()
        compose.waitForIdle()
        assertEquals("window:b", rules.inputs.last().target.tab)
        assertEquals(emptyList<HostConnection>(), reconnects)
        assertEquals(0L, rules.inputs.last().sinceDial)
    }
}
