package io.github.yhzion.velo

import android.Manifest
import android.content.Intent
import android.os.Looper
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The service that sends an answer rings when it fails and stays up for the sound, which goes with the app's controller (#1301). */
@RunWith(RobolectricTestRunner::class)
@Config(application = VeloApplication::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneReplyServiceSoundTest {
    private val context = RuntimeEnvironment.getApplication()

    /** An answer that cannot be sent: whether the service has ended at once, and after the sound's time. */
    private fun endsAfterAFailure(sounds: Boolean): Pair<Boolean, Boolean> {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules(),
            replyRules = FakeReplyRules())
        try {
            app.addRemote("Build", "https://build.example.com")
            app.settings.savePlays(PaneAlertKind.Blocked, sounds)
            app.notifications.createChannels()
            val target = ReplyTarget(app.saved.single().id, PaneAddress("s", "tab", "b"), "record", "question", "2026-12-23T00:00:00Z",
                "claude", null, "token", PaneAlertKind.Blocked.ordinal, "Build")
            val service = Robolectric.buildService(PaneReplyService::class.java).create()
            // The process's own controller loads the core, which a JVM test does not have.
            PaneReplyService::class.java.getDeclaredField("controller").apply { isAccessible = true }.set(service.get(), app)
            service.get().onStartCommand(target.into(Intent(context, PaneReplyService::class.java).setAction(ReplyAction.Answer.intentAction)), 0, 1)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val atOnce = shadowOf(service.get()).isStoppedBySelf
            main.idleFor(Duration.ofSeconds(4))
            return atOnce to shadowOf(service.get()).isStoppedBySelf
        } finally {
            app.destroy()
        }
    }

    @Test fun aFailedAnswerKeepsTheServiceUpForItsSoundAndThenEndsIt() {
        val (atOnce, later) = endsAfterAFailure(sounds = true)
        assertFalse(atOnce)
        assertTrue(later)
    }

    @Test fun aFailedAnswerThatRingsForNobodyEndsTheServiceAtOnce() {
        val (atOnce, _) = endsAfterAFailure(sounds = false)
        assertTrue(atOnce)
    }
}
