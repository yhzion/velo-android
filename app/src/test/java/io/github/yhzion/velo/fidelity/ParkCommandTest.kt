package io.github.yhzion.velo.fidelity

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Parking a remote tells the core to show no session and to stay attached to them all (#505). The
 * core drops an op it does not know without a word, so the name the app sends is checked here: a
 * parked remote that sent another one would go on streaming its panes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ParkCommandTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clear() = ShadowVeloCore.commands.clear()

    private fun ops() = ShadowVeloCore.commands.map { it.substringAfter("\"op\":\"").substringBefore('"') }

    @Test
    fun `parking sends park, and coming back sends resumeSession, never detach`() {
        val s1 = SessionInfo("s1", tabs = listOf(TabInfo(id = "w1", terminalBlocks = listOf("a"))))
        val conn = fakeConnection(context, UiState(status = "connected", session = "s1", sessions = listOf(s1), blocks = mapOf("a" to BlockInfo())))
        shadowOf(Looper.getMainLooper()).idle()
        ShadowVeloCore.commands.clear()

        conn.park()
        assertEquals(listOf("park"), ops())
        // Parked already: nothing more is sent.
        conn.park()
        assertEquals(listOf("park"), ops())

        conn.unpark()
        assertEquals(listOf("park", "resumeSession"), ops())
        assertTrue(ShadowVeloCore.commands.none { "detach" in it })
    }
}
