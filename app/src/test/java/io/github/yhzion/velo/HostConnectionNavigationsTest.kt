package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What moves [HostConnection.navigations] (#642): each request of the person's that says what the remote shows, and
 * nothing else, so that an Activity row's opening ends at a tab, a session, a new one of either, a pane shown again,
 * focused, zoomed, unzoomed, moved, split off or brought back, and goes on through a request that shows no other
 * place. What an opening sends for its own step is not the person's ([HostConnection.openingStep]). What each path
 * of the workspace sends is `ui/ActivityOpenWorkspaceTest`. The core is [ShadowVeloCore].
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionNavigationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val conns = mutableListOf<HostConnection>()

    @After fun clear() {
        conns.forEach { it.destroy() }
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
        ShadowVeloCore.openWaiting.clear()
    }

    private fun connection(): HostConnection {
        val prefs = context.getSharedPreferences("navigations", Context.MODE_PRIVATE)
        val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs))
        return HostConnection("https://velo.example.ts.net", env, initiallyParked = false, waitForNode = false, onConnectivityChanged = {})
            .also { conns += it }
    }

    @Test fun eachRequestThatSaysWhatTheRemoteShowsMovesTheCount() {
        val conn = connection()
        val made = conn.navigations
        val shown = listOf("selectWindow", "newWindow", "newSession", "restorePane", "focus", "zoom", "unzoom",
            "movePane", "swapPanes", "moveToNewTab", "restoreInNewTab", "undoMove", "split", "newFloating", "undoClose")
        conn.selectSession("s2")
        for (op in shown) conn.op(op, "session" to "s1", "window" to "w1", "block" to "p1")

        assertEquals(made + 1 + shown.size, conn.navigations)
    }

    @Test fun aSessionChosenWhileTheRowIsParkedMovesTheCount() {
        val conn = connection()
        val made = conn.navigations
        // Parked, nothing is asked of the remote; the session is kept for when the row shows again.
        conn.park()
        conn.selectSession("s2")

        assertEquals(made + 1, conn.navigations)
    }

    @Test fun aRequestThatShowsNoOtherPlaceMovesNothing() {
        val conn = connection()
        val made = conn.navigations
        conn.fit("p1")
        conn.touched("p1")
        conn.setting("display", 1)
        conn.op("rename", "session" to "s1", "name" to "Work")

        assertEquals(made, conn.navigations)
    }

    @Test fun anOpeningStepIsNoRequestOfThePersons() {
        val conn = connection()
        val made = conn.navigations
        conn.openingStep {
            conn.op("focus", "block" to "p1")
            conn.selectSession("s2")
            conn.op("newWindow", "session" to "s1")
        }

        assertEquals(made, conn.navigations)
        // Once the opening's step is sent, a request of the person's moves the count again.
        conn.op("focus", "block" to "p1")
        assertEquals(made + 1, conn.navigations)
    }

    @Test fun onlyThePersonsSwitchOpensAWaitingTab() {
        val conn = connection()
        ShadowVeloCore.openWaiting.clear()
        conn.selectSession("s2")
        conn.openingStep { conn.selectSession("s3") }

        assertEquals(listOf(true, false), ShadowVeloCore.openWaiting)
    }
}
