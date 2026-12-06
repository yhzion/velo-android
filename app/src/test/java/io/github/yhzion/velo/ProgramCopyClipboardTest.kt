package io.github.yhzion.velo

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A program's copy reaches the phone's clipboard (#650). The core decides which pane may copy (`rex/test_core.zig`);
 * the app writes the report `{"copy":…}` only with the switch on, for the remote on screen, while Velo is resumed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ProgramCopyClipboardTest {
    private lateinit var app: AppController
    private lateinit var conn: HostConnection
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    @Before fun start() {
        ShadowVeloCore.commands.clear()
        val (a, remote) = appWithOneRemote(context)
        app = a
        conn = checkNotNull(app.connectionOf(remote))
        awaitFirstDial(conn)
        clipboard.setPrimaryClip(ClipData.newPlainText("earlier", "earlier"))
    }

    @After fun stop() {
        app.destroy()
        ShadowVeloCore.commands.clear()
    }

    private fun clip(): String = clipboard.primaryClip!!.getItemAt(0).text.toString()

    /** The core reports a copy, as from its own thread; the app takes it on the main thread. */
    private fun copied(from: HostConnection, text: String) {
        from.onPaneReport("{\"copy\":\"$text\"}")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aCopyReachesTheClipboardWithTheSwitchOnForTheRemoteOnScreenWhileVeloIsResumed() {
        app.settings.saveProgramCopy(true)
        app.resumedActivities++
        copied(conn, "from tmux")
        assertEquals("from tmux", clip())
        app.resumedActivities--
    }

    @Test fun withTheSwitchOffNothingIsWritten() {
        app.resumedActivities++
        copied(conn, "from tmux")
        assertEquals("earlier", clip())
        app.resumedActivities--
    }

    @Test fun whileVeloIsNotResumedNothingIsWritten() {
        app.settings.saveProgramCopy(true)
        copied(conn, "from tmux")
        assertEquals("earlier", clip())
    }

    @Test fun aRemoteThatIsNotOnScreenWritesNothing() {
        app.settings.saveProgramCopy(true)
        app.resumedActivities++
        app.addRemote("Garage", "https://garage.example.com")
        val garage = checkNotNull(app.connectionOf(app.saved.single { it.label == "Garage" }))
        check(app.active === conn)
        copied(garage, "from the garage")
        assertEquals("earlier", clip())
        app.resumedActivities--
    }
}
