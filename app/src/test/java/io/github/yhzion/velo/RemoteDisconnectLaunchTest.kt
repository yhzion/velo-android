package io.github.yhzion.velo

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.sessionGroups
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A remote the user disconnected (#630) over the app's controller, on the core's shadow: nothing reaches the remote
 * again, the remote, its token and its choice survive a restart, and a home-screen shortcut or a pane notification
 * that names it offers Connect instead of opening it. What the real core sends on a connection is its own tests'.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class RemoteDisconnectLaunchTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var context: Context
    private lateinit var app: AppController
    private lateinit var remote: Remote
    /** Each dial to a remote, with the reconnect token it was given. A dial can come from another thread. */
    private val dials = CopyOnWriteArrayList<Pair<String, String?>>()

    /** What the core's `PaneOpen.open` answers here: nothing to open, so a connected remote's gate ends at once. */
    private val openRules = object : PaneOpenRules {
        override fun open(input: PaneOpenInput): OpenPaneStep? = OpenPaneStep.Gone
    }

    @Before fun start() {
        context = ApplicationProvider.getApplicationContext()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        dials.clear()
        // The remote's first dial comes before the controller is assigned: it is cleared below, with its null token.
        ShadowVeloCore.onConnect = { url -> dials += url to if (::app.isInitialized) app.store.token(url) else null }
        val (a, r) = appWithOneRemote(context)
        app = a
        remote = r
        awaitDial(checkNotNull(app.connectionOf(remote)))
        app.store.saveToken(remote.url, Token)
        dials.clear()
        ShadowVeloCore.commands.clear()
    }

    @After fun stop() {
        ShadowVeloCore.onConnect = null
        app.destroy()
    }

    @Test fun aDisconnectedRemoteIsSentNothingAndKeepsItsRowAndItsToken() {
        disconnect()

        // Kept: its row in its place and its token; gone: its connection, so there is nothing to send with.
        assertTrue(app.saved.single().disconnected)
        assertEquals(listOf(remote.copy(disconnected = true)), app.rows)
        assertEquals(Token, app.store.token(remote.url))
        assertNull(app.connectionOf(remote))
        assertNull(app.active)
        // Nothing was dialed, and what every core is told (a setting, the display, the font) reached no core of it.
        app.setting("onScreen", true)
        app.pushDisplay()
        app.pushFont()
        settle()
        assertTrue(dials.isEmpty())
        assertTrue(ShadowVeloCore.commands.isEmpty())
        assertTrue(ShadowVeloCore.selected.isEmpty())
    }

    @Test fun askingForADisconnectedRemoteOffersToConnectItAndSendsNothingUntilThen() {
        disconnect()

        // As its row or the palette does: the app is asked to show the remote.
        app.activate(remote.url)
        settle()

        assertEquals(remote.copy(disconnected = true), app.connectOffer)
        assertNull(app.connectionOf(remote))
        assertTrue(dials.isEmpty())
        // Not now.
        app.dismissConnectOffer()
        assertNull(app.connectOffer)
        assertTrue(dials.isEmpty())
        // Connect, as the offer's button does: opened with the token kept for it, and drawn.
        app.activate(remote.url)
        val offered = checkNotNull(app.connectOffer)
        app.connectRemote(offered.id, makeActive = true)
        val conn = checkNotNull(app.connectionOf(remote))
        awaitDial(conn)

        assertEquals(listOf(remote.url to Token), dials)
        assertSame(conn, app.active)
        assertFalse(app.saved.single().disconnected)
        assertNull(app.connectOffer)
    }

    @Test fun afterARestartTheRemoteIsStillDisconnectedAndConnectReachesItWithItsSessionsListed() {
        disconnect()
        app.destroy()
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        settle()

        // A start opens nothing for it, and there is nothing to draw.
        assertNull(app.connectionOf(remote))
        assertTrue(app.saved.single().disconnected)
        assertNull(app.active)
        assertTrue(dials.isEmpty())

        app.connectRemote(remote.id, makeActive = true)
        val conn = checkNotNull(app.connectionOf(remote))
        awaitDial(conn)

        // With the token the phone kept for it, and as the remote the workspace draws.
        assertEquals(listOf(remote.url to Token), dials)
        assertSame(conn, app.active)
        assertFalse(app.saved.single().disconnected)
        compose.runOnIdle {
            conn.publish(UiState(status = "connected", server = "studio", sessions = listOf(SessionInfo("session:agents", "agents"), SessionInfo("session:ci"))))
        }
        compose.waitForIdle()
        assertEquals(listOf("session:agents", "session:ci"),
            sessionGroups(conn.state, active = true, collapsed = emptySet(), activityOnly = false, query = "").map { it.id })
    }

    @Test fun aShortcutToADisconnectedRemoteOffersConnectAndSendsNothing() {
        disconnect()
        val rules = shortcutRules()
        var left = false
        show(Address, shortcut = true, rules = rules, leave = { left = true })

        compose.onNodeWithText("\"Studio\" is disconnected.").assertExists()
        compose.onNodeWithTag("disconnected-connect").assertExists()
        compose.onNodeWithTag("disconnected-leave").assertExists()
        // Not the opening's own notice: the launch was not started.
        compose.onNodeWithTag("shortcut-notice").assertDoesNotExist()
        compose.onNodeWithTag("shortcut-retry").assertDoesNotExist()
        assertTrue(rules.inputs.isEmpty())
        assertTrue(dials.isEmpty())
        assertTrue(ShadowVeloCore.selected.isEmpty())
        assertTrue(ShadowVeloCore.commands.isEmpty())

        compose.onNodeWithTag("disconnected-leave").performClick()
        compose.waitForIdle()

        assertTrue(left)
        assertNull(app.connectionOf(remote))
        assertTrue(dials.isEmpty())
    }

    @Test fun aNotificationOfADisconnectedRemoteOffersConnectAndSendsNothing() {
        disconnect()
        val target = PaneAddress("session:agents", "window:agents", "block:a1")
        app.paneAlerts.customize(remote.id, target, "Studio · agents · a1", { true })
        val token = checkNotNull(app.paneAlerts.find(remote.id, target)).token
        show(token, shortcut = false, leave = {})

        compose.onNodeWithText("\"Studio\" is disconnected.").assertExists()
        compose.onNodeWithTag("disconnected-connect").assertExists()
        compose.onNodeWithTag("disconnected-notice").assertExists()
        compose.onNodeWithTag("shortcut-notice").assertDoesNotExist()
        assertTrue(dials.isEmpty())
        assertTrue(ShadowVeloCore.selected.isEmpty())
        assertTrue(ShadowVeloCore.commands.isEmpty())
    }

    @Test fun connectOnTheNoticeOpensTheRemoteWithItsTokenAndTheLaunchGoesOn() {
        disconnect()
        val rules = shortcutRules()
        show(Address, shortcut = true, rules = rules, leave = {})

        compose.onNodeWithTag("disconnected-connect").performClick()
        compose.waitForIdle()

        val conn = checkNotNull(app.connectionOf(remote))
        awaitDial(conn)
        assertEquals(listOf(remote.url to Token), dials)
        assertSame(conn, app.active)
        // The opening's own notice took over from the offer: it asks its rule what to do next.
        compose.onNodeWithTag("disconnected-notice").assertDoesNotExist()
        compose.onNodeWithTag("shortcut-notice").assertExists()
        assertTrue(rules.inputs.isNotEmpty())
    }

    @Test fun aLaunchWhoseRemoteIsNotDisconnectedIsOpenedAsBefore() {
        var gate: PaneNotificationGate? = null
        compose.setContent { VeloTheme { gate = disconnectedLaunchGate(app, Address, true, shortcutRules(), {}) } }
        compose.waitForIdle()

        assertNull(gate)
        assertFalse(app.saved.single().disconnected)
        // The remote a launch names is looked up by its id, among the saved remotes only.
        assertEquals(remote, launchRemote(app.saved, remote.id))
        assertNull(launchRemote(app.saved, "remote:gone"))
        assertNull(launchRemote(app.saved, null))
    }

    @Test fun aReplyFromANotificationIsNotSentToADisconnectedRemoteAndSaysSo() {
        disconnect()

        // No connection to write through, and the remote is still saved: the reply says it is disconnected.
        assertNull(app.savedConnection(remote.id))
        assertEquals("Not sent: the remote is disconnected. Open Velo to connect it.", replyWithoutConnection(app.saved, remote.id))
        assertTrue(dials.isEmpty())
        assertTrue(ShadowVeloCore.commands.isEmpty())

        // A remote removed meanwhile is said so, as before, and nothing is written either.
        app.removeRemote(remote.id)
        assertNull(app.savedConnection(remote.id))
        assertEquals("Not sent: the remote is no longer saved on this phone.", replyWithoutConnection(app.saved, remote.id))
        assertTrue(dials.isEmpty())
        assertTrue(ShadowVeloCore.commands.isEmpty())
    }

    /** Waits until [conn]'s first dial is in [dials]: the connection counts it before the core, and so this test, is told of it. */
    private fun awaitDial(conn: HostConnection) {
        awaitFirstDial(conn)
        val until = System.currentTimeMillis() + 5_000
        while (dials.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(5)
        check(dials.isNotEmpty()) { "the core was not told of the first dial" }
    }

    private fun shortcutRules() = RecordingShortcutRules({ ShortcutTarget(remote.id, "session:agents") }) { ShortcutOpening(ShortcutStep.Wait) }

    /** The remote is disconnected, and what the app still had to do after it has had its time. */
    private fun disconnect() {
        app.disconnectRemote(remote.id)
        settle()
    }

    /** Lets what the app posted to main, and the threads that dial or tear a core down, run. */
    private fun settle() {
        compose.waitForIdle()
        ShadowLooper.idleMainLooper()
        Thread.sleep(400)
        compose.waitForIdle()
        ShadowLooper.idleMainLooper()
    }

    /**
     * What the activity composes for a launch of [token] ([Address] of a shortcut, a notification's token): the offer
     * for a remote the user disconnected, else the launch's own gate, and the notice it shows.
     */
    private fun show(token: String, shortcut: Boolean, rules: ShortcutRules = shortcutRules(), leave: () -> Unit) {
        compose.setContent {
            VeloTheme(size = UiSize.Medium) {
                (disconnectedLaunchGate(app, token, shortcut, rules, leave)
                    ?: if (shortcut) homeShortcutGate(app, token, rules, leave) else paneNotificationGate(app, token, leave, openRules))
                    .notice?.invoke()
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        const val Token = "token-kept"
        const val Address = "velo-shortcut://open/studio"
    }
}
