package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.MadeSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Which session the app keeps for the sidebar to show (#1332): the last one a core says its server made for this
 * phone, on any remote, not a tab made in one, whatever number the request had. The core is [ShadowVeloCore].
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionMadeSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val env = context.getSharedPreferences("made", Context.MODE_PRIVATE).let { prefs ->
        CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs))
    }
    private fun connection(url: String) = HostConnection(url, env, initiallyParked = false, waitForNode = false, onConnectivityChanged = {})
    private val velo = connection("https://velo.example.ts.net")
    private val pi = connection("https://pi.example.ts.net")

    @After fun clear() {
        velo.destroy()
        pi.destroy()
    }

    private fun HostConnection.tells(session: String, window: String, tag: Long): MadeSession.Made? {
        onCreated(session, window, tag)
        shadowOf(Looper.getMainLooper()).idle()
        return env.madeSession.last
    }

    @Test fun itIsTheLastSessionMadeHereAndNoTab() {
        assertNull(env.madeSession.last)
        assertNull("a tab of a session that was there", velo.tells("session:1", "window:1", -1))
        val second = MadeSession.Made(velo.url, "session:2")
        assertEquals(second, velo.tells("session:2", "", -1))
        assertEquals("a tab made after it", second, velo.tells("session:1", "window:2", 7))
        assertEquals("a newer one, asked for with a number", MadeSession.Made(velo.url, "session:3"), velo.tells("session:3", "", 8))
        assertEquals("one on another remote", MadeSession.Made(pi.url, "session:3"), pi.tells("session:3", "", 9))
    }

    @Test fun aConnectionThatWasTakenAwayKeepsNone() {
        velo.destroy()
        assertNull(velo.tells("session:1", "", -1))
    }
}
