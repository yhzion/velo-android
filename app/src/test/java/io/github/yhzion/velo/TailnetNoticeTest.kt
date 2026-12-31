package io.github.yhzion.velo

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.ui.RecordingNode
import io.github.yhzion.velo.ui.RexLink
import io.github.yhzion.velo.ui.RexLinks
import io.github.yhzion.velo.ui.SettingsCategory
import io.github.yhzion.velo.ui.SettingsLevel
import io.github.yhzion.velo.ui.SettingsRoute
import io.github.yhzion.velo.ui.rexSettingsRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The notification of the app's own Tailscale node, through the real [AppController]: which changes of the node's
 * state post it, which do not, and what removes it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = VeloApplication::class,
    shadows = [RecordingNode::class, ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TailnetNoticeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = context.getSharedPreferences("velo", Context.MODE_PRIVATE)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val publish = Tailnet::class.java.getDeclaredMethod("publish", TailnetState::class.java).apply { isAccessible = true }
    private lateinit var app: AppController

    private val running = TailnetState.Running("phone", emptyList())
    private val needsLogin = TailnetState.NeedsLogin("https://login.tailscale.com/a/sample")
    private val stopped = parseTailnetStatus("""{"status":{"BackendState":"Stopped"}}""")
    private val unapproved = parseTailnetStatus("""{"status":{"BackendState":"NeedsMachineAuth"}}""")

    @Before fun allowNotifications() {
        RecordingNode.reset()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun stop() {
        app.destroy()
        TailnetNotice.stopWatching()
        Tailnet.stop()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun controller() = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        .also { app = it }

    /** A controller whose node is switched on, with no node behind it: the test says each state ([node]). */
    private fun switchedOn() {
        controller()
        app.settings.saveTailnet(true)
    }

    private fun node(vararg states: TailnetState) = states.forEach { publish.invoke(Tailnet, it) }

    private fun posted(): List<Notification> = manager.activeNotifications.map { it.notification }

    private fun titles() = posted().map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    @Test fun aRunningNodeThatNeedsALoginOffScreenPostsOnceAndOpensItsPage() {
        switchedOn()
        node(running)
        assertTrue(posted().isEmpty())
        node(needsLogin)
        assertEquals(listOf(TailnetTrouble.LogIn.title), titles())

        val intent = shadowOf(posted().single().contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device), rexSettingsRoute(RexLinks.target(intent) as RexLink.Settings))

        // Dismissed, it does not come back for the same need: another login page, or the node starting again.
        manager.cancelAll()
        node(TailnetState.NeedsLogin("https://login.tailscale.com/a/other"), TailnetState.Starting, needsLogin)
        assertTrue(posted().isEmpty())
    }

    @Test fun aNodeWhoseLoginEndedWithoutAPagePostsToo() {
        switchedOn()
        node(running, TailnetState.LoggedOut)
        assertEquals(listOf(TailnetTrouble.LogIn.title), titles())
    }

    @Test fun aStoppedNodeAndOneThatNeedsApprovalPostOnceForEachState() {
        switchedOn()
        node(running, stopped)
        assertEquals(listOf(TailnetTrouble.Stopped.title), titles())
        manager.cancelAll()
        node(TailnetState.Starting, stopped)
        assertTrue("the same state is told once", posted().isEmpty())
        node(unapproved)
        assertEquals(listOf(TailnetTrouble.Approval.title), titles())
    }

    @Test fun aNodeThatRanBeforeTheProcessRestartedPostsAndANewProcessDoesNotRepeatIt() {
        prefs.edit().putBoolean("tailnetRan", true).putBoolean("tailnetControlLocked", true).commit()
        switchedOn()
        node(TailnetState.Starting, stopped)
        assertEquals(listOf(TailnetTrouble.Stopped.title), titles())
        manager.cancelAll()

        app.destroy()
        controller()
        node(TailnetState.Starting, stopped)
        assertTrue(posted().isEmpty())
    }

    @Test fun onScreenNothingIsPostedAndAnEarlierNoticeGoes() {
        switchedOn()
        node(running, stopped)
        assertEquals(1, posted().size)
        app.resumedActivities++
        node(needsLogin)
        assertTrue("the notice of the earlier state is out of date", posted().isEmpty())
        node(running, needsLogin)
        assertTrue(posted().isEmpty())
        app.resumedActivities--
        assertTrue(posted().isEmpty())
    }

    @Test fun turningTheNodeOffPostsNothingAndRemovesTheNotice() {
        switchedOn()
        node(running)
        app.setTailnet(false)
        assertEquals(TailnetState.Off, Tailnet.state)
        assertTrue(posted().isEmpty())

        // A node that closed by itself is Off with its switch on.
        app.settings.saveTailnet(true)
        node(running, TailnetState.Off)
        assertEquals(listOf(TailnetTrouble.Stopped.title), titles())
        app.setTailnet(false)
        assertTrue(posted().isEmpty())
    }

    @Test fun loggingOutInVeloPostsNothing() {
        prefs.edit().putBoolean("tailnet", true).commit()
        RecordingNode.running = true
        controller()
        await("the node to run") { Tailnet.state is TailnetState.Running }
        app.logoutTailnet()
        await("the node to ask for a new login") { Tailnet.state is TailnetState.NeedsLogin }
        assertFalse(app.settings.tailnetControlLocked)
        assertTrue(posted().isEmpty())
    }

    @Test fun aNodeThatNeverRanPostsNothing() {
        switchedOn()
        node(TailnetState.Starting, needsLogin)
        assertTrue(posted().isEmpty())
        // Its first login came through, and the tailnet does not let it in yet.
        node(TailnetState.LockedOut("nodekey:sample"))
        assertTrue(app.settings.tailnetControlLocked)
        assertTrue(posted().isEmpty())
    }

    @Test fun aNodeThatRunsAgainRemovesTheNoticeAndMayPostAnew() {
        switchedOn()
        node(running, needsLogin)
        assertEquals(1, posted().size)
        node(TailnetState.Starting)
        assertEquals("a node that only starts is not back yet", 1, posted().size)
        node(running)
        assertTrue(posted().isEmpty())
        node(needsLogin)
        assertEquals(1, posted().size)
    }

    @Test fun aNodeThatOutlivesItsControllerIsStillToldAndTakenBack() {
        switchedOn()
        node(running)
        app.destroy()
        node(needsLogin)
        assertEquals(1, posted().size)
        node(running)
        assertTrue(posted().isEmpty())
        controller()
    }

    @Test fun aNodeThatLoggedInAgainAfterItsControllerIsToldWhenItStops() {
        switchedOn()
        node(running, needsLogin)
        app.destroy()
        node(running, stopped)
        assertEquals(listOf("Velo's Tailscale node stopped"), titles())
        controller()
    }

    @Test fun aNodeThatCameBackWhileNothingListenedLeavesNoNotice() {
        switchedOn()
        node(running, stopped)
        app.destroy()
        TailnetNotice.stopWatching()
        node(running)
        assertEquals(1, posted().size)
        controller()
        assertTrue(posted().isEmpty())
    }

    @Test fun withoutTheNotificationPermissionNothingIsPosted() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        switchedOn()
        node(running, needsLogin)
        assertTrue(posted().isEmpty())
    }

    /** Until [done], with what the node's worker posts to the main thread meanwhile. */
    private fun await(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 15_000_000_000L
        while (!done() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        if (!done()) fail("timed out waiting for $what")
    }
}
