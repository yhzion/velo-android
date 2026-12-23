package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** A link of the terminal handed to another app: what that app gets, and what the connection's notice says when none does. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TerminalLinkLaunchTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val conn = fakeConnection(app, UiState(status = "connected"))

    @Test fun anAppThatTakesLinksFromABrowserGetsTheLink() {
        assertEquals(LinkLaunch.Opened, launchTerminalLink(app, conn, "HTTPS://Example.org/Approve"))
        val sent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, sent.action)
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), sent.categories)
        assertEquals("https://Example.org/Approve", sent.dataString)
        assertNull(conn.error)
    }

    @Test fun theNoticeSaysThatNoAppOpensTheLink() {
        shadowOf(app).checkActivities(true)
        assertEquals(LinkLaunch.NoApp, launchTerminalLink(app, conn, "SSH://me@example.org"))
        assertEquals("No app on this phone opens ssh links.", conn.error)
    }

    @Test fun theNoticeSaysThatThePhoneRefusedTheLinkAndAPrivateOneIsNotLogged() {
        val refusing: Context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) = throw SecurityException("not allowed: ${intent.dataString}")
        }
        assertEquals(LinkLaunch.Refused, launchTerminalLink(refusing, conn, "https://example.org/approve", privateLink = true))
        assertEquals("This phone did not let Velo open the link.", conn.error)
        assertEquals(emptyList<String>(), ShadowLog.getLogs().map { "${it.msg} ${it.throwable}" }.filter { "example.org" in it })
    }
}
