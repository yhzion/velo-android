package io.github.yhzion.velo.fidelity

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.SessionBlock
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
import org.robolectric.annotation.Config

/**
 * What a [io.github.yhzion.velo.HostConnection] does with the streams its owners want (#506): the
 * union reaches the core, the core hears it again when the remote connects again, and a
 * connection that ends gives back the surfaces of the blocks it only looked at, which are not in
 * its state's `blocks`. The union itself is `StreamDemandTest`'s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class StreamDemandWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val q1 = SessionBlock("s2", "q1")
    private val q2 = SessionBlock("s2", "q2")
    private val shown = UiState(
        status = "connected", session = "s1",
        sessions = listOf(
            SessionInfo("s1", tabs = listOf(TabInfo(id = "w1", terminalBlocks = listOf("a")))),
            SessionInfo("s2", tabs = listOf(TabInfo(id = "w2", terminalBlocks = listOf("q1", "q2")))),
        ),
        blocks = mapOf("a" to BlockInfo()),
    )

    @Before fun clear() {
        ShadowVeloCore.demands.clear()
        ShadowVeloCore.events.clear()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun json(vararg blocks: SessionBlock) =
        blocks.joinToString(",", """{"blocks":[""", "]}") { """{"session":"${it.session}","block":"${it.block}"}""" }

    @Test
    fun `the core hears the union of what the owners want`() {
        val conn = fakeConnection(context, shown)
        idle()
        val row = Any()
        val wheel = Any()
        conn.wantStreams(row, setOf(q1))
        conn.wantStreams(wheel, setOf(q1, q2))
        conn.dropStreams(row)
        conn.dropStreams(wheel)
        assertEquals(listOf(json(q1), json(q1, q2), json()), ShadowVeloCore.demands)
    }

    @Test
    fun `a remote that connects again hears the set once more`() {
        val conn = fakeConnection(context, shown)
        idle()
        conn.wantStreams(Any(), setOf(q1))
        ShadowVeloCore.demands.clear()

        conn.publish(shown.copy(status = "connecting"))
        idle()
        assertEquals(emptyList<String>(), ShadowVeloCore.demands)
        conn.publish(shown)
        idle()
        assertEquals(listOf(json(q1)), ShadowVeloCore.demands)
        // A state of a remote that stayed connected says nothing again.
        conn.publish(shown.copy(focused = "a"))
        idle()
        assertEquals(listOf(json(q1)), ShadowVeloCore.demands)
    }

    @Test
    fun `a connection that ends gives back the surfaces of the blocks it looked at, and asks for no more`() {
        val conn = fakeConnection(context, shown)
        idle()
        conn.wantStreams(this, setOf(q1, q2))
        ShadowVeloCore.demands.clear()
        ShadowVeloCore.events.clear()

        conn.destroy()
        assertEquals(setOf("surface a", "surface q1", "surface q2"), ShadowVeloCore.events.filter { it.startsWith("surface ") }.toSet())
        conn.wantStreams(this, setOf(q1))
        conn.dropStreams(this)
        assertEquals(emptyList<String>(), ShadowVeloCore.demands)
    }
}
