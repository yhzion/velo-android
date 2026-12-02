package io.github.yhzion.velo.fidelity

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.Surface
import android.graphics.SurfaceTexture
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A pane's text scale belongs to its block, not to the tab it happens to show (#473): a visit to a
 * tab of another session keeps it, and the pane's next surface gives it back to the core. A close
 * or a destroyed session drops it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneScaleRestoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clear() {
        ShadowVeloCore.paneScales.clear()
        ShadowVeloCore.commands.clear()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    private fun session(id: String, vararg blocks: String) =
        SessionInfo(id, tabs = listOf(TabInfo(id = "w-$id", terminalBlocks = blocks.toList())))

    private fun state(shown: String?, blocks: Set<String>, sessions: List<SessionInfo>) =
        UiState(status = "connected", session = shown, sessions = sessions, blocks = blocks.associateWith { BlockInfo() })

    @Test
    fun `a scale survives another session's tab and comes back to the core with the surface`() {
        val s1 = session("s1", "a")
        val s2 = session("s2", "b")
        val conn = fakeConnection(context, state("s1", setOf("a"), listOf(s1, s2)))
        settle()
        conn.scale("a", 2f)
        settle()
        assertEquals(listOf(Triple("a", 2f, false)), ShadowVeloCore.paneScales)

        // Another session's tab is shown: s1 is not in the view, its tab still lists a.
        conn.publish(state("s2", setOf("b"), listOf(s1, s2)))
        settle()
        assertEquals("s2", conn.state.session)
        assertEquals(setOf("b"), conn.state.blocks.keys)
        assertEquals(2f, conn.scaleOf("a"))

        val surface = Surface(SurfaceTexture(0))
        conn.surface("a", surface, 1000, 600)
        settle()
        assertTrue(ShadowVeloCore.paneScales.last() == Triple("a", 2f, false))
        assertTrue(ShadowVeloCore.commands.any { it.contains("\"op\":\"fit\"") && it.contains("\"block\":\"a\"") })
        assertEquals(2f, conn.scaleOf("a"))
        surface.release()
        conn.destroy()
    }

    @Test
    fun `a closed block's scale is dropped and not given back`() {
        val s1 = session("s1", "a")
        val conn = fakeConnection(context, state("s1", setOf("a"), listOf(s1)))
        settle()
        conn.scale("a", 2f)
        settle()

        // a closes: its tab no longer lists it, and the session stays.
        conn.publish(state("s1", emptySet(), listOf(session("s1"))))
        settle()
        assertEquals(emptySet<String>(), conn.state.blocks.keys)
        assertEquals(1f, conn.scaleOf("a"))

        val surface = Surface(SurfaceTexture(0))
        conn.surface("a", surface, 1000, 600)
        settle()
        assertEquals(listOf(Triple("a", 2f, false)), ShadowVeloCore.paneScales)
        assertFalse(ShadowVeloCore.commands.any { it.contains("\"op\":\"fit\"") && it.contains("\"block\":\"a\"") })
        surface.release()
        conn.destroy()
    }
}
