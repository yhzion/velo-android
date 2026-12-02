package io.github.yhzion.velo.fidelity

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.Surface
import android.graphics.SurfaceTexture
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlinx.serialization.json.Json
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
        ShadowVeloCore.events.clear()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    private var generation = 1L
    private val json = Json { encodeDefaults = true }
    /** The next state after the one [fakeConnection] published: a later generation, so the core takes it. */
    private fun HostConnection.sends(state: UiState) {
        onState(++generation, true, json.encodeToString(UiState.serializer(), state))
    }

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
        conn.sends(state("s2", setOf("b"), listOf(s1, s2)))
        settle()
        assertEquals("s2", conn.state.session)
        assertEquals(setOf("b"), conn.state.blocks.keys)
        assertEquals(2f, conn.scaleOf("a"))

        val surface = Surface(SurfaceTexture(0))
        ShadowVeloCore.events.clear()
        conn.surface("a", surface, 1000, 600)
        settle()
        // The kept scale goes in before the surface, and the fit after it.
        assertEquals(listOf("scale a", "surface a", "fit a"), ShadowVeloCore.events)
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
        conn.sends(state("s1", emptySet(), listOf(session("s1"))))
        settle()
        assertEquals(emptySet<String>(), conn.state.blocks.keys)
        assertEquals(1f, conn.scaleOf("a"))

        val surface = Surface(SurfaceTexture(0))
        ShadowVeloCore.events.clear()
        conn.surface("a", surface, 1000, 600)
        settle()
        assertEquals(listOf(Triple("a", 2f, false)), ShadowVeloCore.paneScales)
        assertEquals(listOf("surface a"), ShadowVeloCore.events)
        surface.release()
        conn.destroy()
    }
}
