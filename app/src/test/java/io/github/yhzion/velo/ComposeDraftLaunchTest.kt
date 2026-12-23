package io.github.yhzion.velo

import android.os.Bundle
import android.provider.Settings.Global
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.ComposerTarget
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.ui.ShellUploadTarget
import io.github.yhzion.velo.ui.SplashSeen
import io.github.yhzion.velo.updates.UpdateSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** What waited behind a draft or an upload when no workspace is left to show it in the activity made again (#1312, #1359). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = VeloApplication::class, qualifiers = "w393dp-h894dp-420dpi", instrumentedPackages = [CorePackage],
    shadows = [ShadowVeloCore::class, MainWindowAppearanceTest.RemoteIcons::class, MainWindowAppearanceTest.NoBlur::class])
class ComposeDraftLaunchTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<VeloApplication>()
    private val seen = SplashSeen.inProcess
    private lateinit var host: AppController
    private lateinit var conn: HostConnection

    @Before fun start() {
        UpdateSettings.setAutomatic(app, false)
        Global.putFloat(app.contentResolver, Global.ANIMATOR_DURATION_SCALE, 0f)
        host = AppController(app, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        ReflectionHelpers.setField(app.controller, "value", host)
        app.controller.acquire(this)
        SplashSeen.inProcess = true
        conn = fakeConnection(app, UiState(status = "connected", server = "studio"))
    }

    @After fun release() {
        SplashSeen.inProcess = seen
        conn.destroy()
        app.controller.release(this, forGood = true)
    }

    @Test fun theDraftOfARemoteThatWentIsClosedAndTheLaunchBehindItOpens() = opensBehind {
        host.openComposer(ComposerTarget(conn, "s", "pane", 1L, "studio · build"))
    }

    @Test fun theUploadOfARemoteThatWentIsClosedAndTheLaunchBehindItOpens() = opensBehind {
        host.openShellUpload(ShellUploadTarget(conn, "s", "pane", 1L, "studio · build"))
    }

    private fun opensBehind(open: () -> Unit) {
        val saved = Bundle()
        PaneNotificationLaunches().apply { draftOpened(); open("token") }.saveTo(saved, received = null)
        open()
        val activity = Robolectric.buildActivity(MainActivity::class.java).create(saved)
        // Nothing is drawn yet: the activity knows of the draft, and the launch goes on waiting behind it.
        assertEquals("token", ReflectionHelpers.getField<PaneNotificationLaunches>(activity.get(), "notificationLaunches").pending)
        activity.start().postCreate(null).resume().visible().topActivityResumed(true)
        compose.waitForIdle()
        assertFalse(host.drafting)
        // The pane of the notification is on a remote that is not saved any more: its notice says so.
        compose.onNodeWithText("The original pane is unavailable.").assertExists()
        activity.pause().stop().destroy()
    }
}
