package io.github.yhzion.velo

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The sound for an answer from a notification that did not surely arrive (#1301): the person's own, and none where they silenced it. */
@RunWith(RobolectricTestRunner::class)
class PaneReplyFailureSoundTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = app.getSharedPreferences("reply-failure-test", Context.MODE_PRIVATE)
    private val hosts = HostStore(prefs)
    private val remote = hosts.saveRemote("Build", "https://build.example")!!
    private val notes = PaneNotifications(app, hosts, FakeReplyRules())
    private val settings = Settings(prefs)
    private val rung = mutableListOf<Triple<PaneAlertKind, ActivitySound, Float>>()
    private val target = ReplyTarget(remote.id, PaneAddress("s", "tab", "b"), "record", "question", "2026-12-23T00:00:00Z", "claude", null,
        "token", PaneAlertKind.Blocked.ordinal, "Build")

    private fun fails(): Boolean = notes.replyFailed(target, settings) { kind, sound, volume -> rung += Triple(kind, sound, volume) }

    private fun allowed() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notes.createChannels()
    }

    @Test fun aFailedAnswerRingsWithTheSoundAndVolumeChosenForAPaneThatWaits() {
        allowed()
        settings.saveSound(PaneAlertKind.Blocked, ActivitySound.Warning)
        settings.saveActivityVolume(.4f)
        assertTrue(fails())
        assertEquals(listOf(Triple(PaneAlertKind.Blocked, ActivitySound.Warning, .4f)), rung)
    }

    @Test fun aSilencedKindOrTabAndNotificationsThatAreOffStaySilent() {
        assertFalse("notifications are not allowed", fails())
        allowed()
        settings.savePlays(PaneAlertKind.Blocked, false)
        assertFalse("the kind plays no sound", fails())
        settings.savePlays(PaneAlertKind.Blocked, true)
        hosts.mutedTabs.mute(remote.id, "tab")
        assertFalse("the tab is muted", fails())
        hosts.mutedTabs.unmute(remote.id, "tab")
        assertEquals(emptyList<Any>(), rung)
        assertTrue(fails())
        app.getSystemService(NotificationManager::class.java).cancelAll()
    }
}
