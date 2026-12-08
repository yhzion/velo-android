package io.github.yhzion.velo

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.ManualUnread
import io.github.yhzion.velo.ui.UnreadTarget
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TerminalAlertsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = app.getSharedPreferences("terminal-alert-test", Context.MODE_PRIVATE)
    private val hosts = HostStore(prefs)
    private val remote = hosts.saveRemote("Build", "https://build.example")!!
    private val store = PaneAlertStore(prefs, hosts)
    private val system = PaneNotifications(app, hosts, FakeReplyRules())
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val kind = PaneAlertKind.Terminal
    private val settings = Settings(prefs)
    private val sounds = mutableListOf<ActivitySound>()
    private var marks = emptySet<UnreadTarget>()
    private val unread = ManualUnread { marks = Json.decodeFromString(it) }

    private fun receive(event: String, answer: Int, muted: Boolean = false, title: String = "Done",
                        foreground: Boolean = true, visible: Boolean = true, sessions: List<SessionInfo> = emptyList()) {
        val report = requireNotNull(decodePaneReport("""{"target":{"session":"s","window":"tab","block":"b"},"terminal":"$event","title":"$title","msg":"Build finished"}"""))
        // A resolved core report can arrive ahead of the matching UI snapshot.
        val alert = PaneAlertTargets(remote.id, store).receive("Build", sessions, report).single()
        assertEquals(kind, alert.kind)
        val notices = store.find(remote.id, report.target)?.enabled(kind) ?: settings.posts(kind)
        val previous = ShadowVeloCore.terminalEffectsAnswer
        ShadowVeloCore.terminalEffectsAnswer = { bell, tabMuted ->
            assertEquals(event == "bell", bell)
            assertEquals(muted, tabMuted)
            answer
        }
        try {
            system.deliverTerminal(alert, settings, notices, unread, foreground, visible, ring = { actual, sound, _ ->
                assertEquals(kind, actual)
                sounds += sound
            }) { store.rememberRoute(alert.subscription, system.activeTokens()) }
        } finally {
            ShadowVeloCore.terminalEffectsAnswer = previous
        }
    }

    @Test fun desktopNoticeIsOptInEvenWithOlderPreferencesAndReplacesItsOwnPaneNotice() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        prefs.edit().putStringSet("hiddenActivityStatuses", emptySet()).putStringSet("mutedActivityStatuses", emptySet()).apply()
        val upgraded = Settings(prefs)
        assertFalse(upgraded.posts(kind))
        assertFalse(upgraded.plays(kind))
        receive("desktop_notification", 3)
        assertTrue(manager.activeNotifications.isEmpty())
        assertTrue(sounds.isEmpty())
        settings.savePosts(kind, true)
        assertTrue(Settings(prefs).posts(kind))
        repeat(2) { receive("desktop_notification", 3) }
        val posted = manager.activeNotifications.single()
        assertEquals(kind.channel, posted.notification.channelId)
        assertEquals("Done", posted.notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Build finished", posted.notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(PaneAddress("s", "tab", "b"), store.byToken(posted.tag)!!.target)
        assertTrue(sounds.isEmpty())
    }

    @Test fun visibleForegroundBellRingsWithoutMarkingItsTab() = checkBell(true, true, emptySet())

    @Test fun hiddenForegroundBellRingsAndMarksItsTab() = checkBell(true, false, setOf(UnreadTarget("s", "tab")))

    @Test fun backgroundBellRingsAndMarksItsTab() = checkBell(false, true, setOf(UnreadTarget("s", "tab")))

    private fun checkBell(foreground: Boolean, visible: Boolean, expectedMarks: Set<UnreadTarget>) {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        settings.savePlays(kind, true)
        settings.savePosts(kind, true)
        settings.saveSound(kind, ActivitySound.Warning)
        receive("bell", 6, foreground = foreground, visible = visible)
        assertEquals(expectedMarks, marks)
        assertEquals(listOf(ActivitySound.Warning), sounds)
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun osc9PostsWithTheChannelLabelEvenWhenBackgroundNoticesAreOff() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        settings.savePosts(kind, true)
        settings.saveActivityNotices(false)
        receive("desktop_notification", 3, title = "", foreground = false)
        assertEquals(0, manager.activeNotifications.size)
        val tab = TabInfo("tab", label = "Tests", terminalBlocks = listOf("b"))
        receive("desktop_notification", 3, title = "", sessions = listOf(SessionInfo("s", "Deploy", listOf(tab))))
        assertEquals(1, manager.activeNotifications.size)
        val note = manager.activeNotifications.single().notification
        assertEquals(manager.getNotificationChannel(kind.channel).name, note.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Build finished", note.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Build finished\n\nBuild · Deploy · Tests", note.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun backgroundBellMarkFollowsOnlyTheKindSwitch() {
        receive("bell", 6, foreground = false)
        assertTrue(marks.isEmpty())
        assertTrue(sounds.isEmpty())
        settings.saveActivityNotices(false)
        settings.savePosts(kind, true)
        receive("bell", 6, foreground = false)
        assertEquals(setOf(UnreadTarget("s", "tab")), marks)
        assertTrue(sounds.isEmpty())
    }

    @Test fun backgroundBellRequiresAndroidAccessButForegroundBellDoesNot() {
        settings.savePlays(kind, true)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        receive("bell", 6, foreground = false)
        assertEquals(emptyList<ActivitySound>(), sounds)
        receive("bell", 6)
        assertEquals(listOf(ActivitySound.Ready), sounds)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        receive("bell", 6, foreground = false)
        assertEquals(listOf(ActivitySound.Ready, ActivitySound.Ready), sounds)
        assertTrue(marks.isEmpty())
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun desktopSoundRequiresAPostAndDoesNotRingForAVisibleForegroundPane() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        settings.savePlays(kind, true)
        receive("desktop_notification", 3, visible = false)
        assertEquals(0, manager.activeNotifications.size)
        assertTrue(sounds.isEmpty())
        settings.savePosts(kind, true)
        receive("desktop_notification", 3)
        assertEquals(1, manager.activeNotifications.size)
        assertTrue(sounds.isEmpty())
        receive("desktop_notification", 3, visible = false)
        assertEquals(listOf(ActivitySound.Ready), sounds)
        receive("desktop_notification", 3, foreground = false)
        assertEquals(listOf(ActivitySound.Ready, ActivitySound.Ready), sounds)
    }

    @Test fun mutedTabKeepsBellMarkButNeitherEventPostsOrRings() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        settings.savePlays(kind, true)
        settings.savePosts(kind, true)
        hosts.mutedTabs.mute(remote.id, "tab")
        receive("bell", 4, muted = true, visible = false)
        receive("desktop_notification", 0, muted = true)
        assertEquals(setOf(UnreadTarget("s", "tab")), marks)
        assertTrue(sounds.isEmpty())
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
