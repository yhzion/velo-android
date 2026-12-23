package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The ring of the notice after a close (#997) in the workspace: it follows the clock as it runs, moving inside a
 * second where it stepped once a second, while the words a screen reader hears name the hold once and do not move.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class UndoCloseRingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private val shown = Shown()

    /** The screen's lifecycle as the workspace sees it, moved by hand: shown, or behind other apps. */
    private class Shown : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    // Two shell tabs with nothing unread: either closes at once, with no question in the way.
    private val state = UiState(status = "connected", server = "velo", session = "s", window = "w1", focused = "a",
        sessions = listOf(SessionInfo("s", "build", listOf(
            TabInfo("w1", label = "logs", program = "zsh", block = "a", atPrompt = true), TabInfo("w2", label = "notes", program = "zsh", block = "b", atPrompt = true)))),
        windows = listOf(WindowInfo("w1", label = "logs", layout = LayoutNode(block = "a")), WindowInfo("w2", label = "notes", layout = LayoutNode(block = "b"))),
        blocks = mapOf("a" to BlockInfo(title = "logs", program = "zsh", atPrompt = true), "b" to BlockInfo(title = "notes", program = "zsh", atPrompt = true)))

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.receipt = { 0 }
        ShadowVeloCore.commands.clear()
    }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The workspace of a remote with [state], its sidebar open on the tab rows. */
    private fun workspace(): io.github.yhzion.velo.HostConnection {
        val a = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        a.settings.saveUndoCloseLasts(UndoCloseLasts.Minute)
        a.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(a.active)
        c.publish(state)
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides FakeReorderRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules(), LocalLifecycleOwner provides shown) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(a, c, remember { TerminalInputView(view.context) }, FoldInfo(), null,
                            remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        return c
    }

    private fun rowActions(tab: String) =
        compose.onNodeWithTag("tab-row-$tab").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]

    /** Closes the second tab, lands the state that says the server holds that close for a minute, and moves the clock by hand from there. */
    private fun closeWhoseNoticeShows() {
        workspace()
        ShadowVeloCore.receipt = { json -> if ("closeWindow" in json) 42 else 0 }
        compose.runOnIdle { rowActions("w2").first { it.label == "Close" }.action() }
        settle()
        checkNotNull(app?.active).publish(state.copy(undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
        settle()
        compose.onNodeWithText("Closed notes").assertExists()
        // The clock and the frames are moved by hand from here, so the ring's movement is the clock's and nothing else's.
        compose.mainClock.autoAdvance = false
    }

    /** The notice's close disc: the Dismiss button on the row of the notice's words. */
    private fun disc(): Rect {
        val words = compose.onNodeWithText("Closed notes").fetchSemanticsNode().boundsInRoot
        return compose.onAllNodesWithContentDescription(DismissNotice).fetchSemanticsNodes()
            .map { it.boundsInRoot }.first { it.center.y in words.top..words.bottom }
    }

    /** Moves the steady clock and, with it, the steps that read the clock, by [millis]. */
    private fun advance(millis: Long) {
        val was = SystemClock.elapsedRealtime()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        assertTrue("the steady clock moves with the looper", SystemClock.elapsedRealtime() - was >= millis)
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    /** How many pixels of [where] differ between two pictures of the screen. */
    private fun changed(where: Rect, before: PixelMap, after: PixelMap): Int {
        var n = 0
        for (y in where.top.toInt()..where.bottom.toInt()) for (x in where.left.toInt()..where.right.toInt()) {
            val p = before[x, y]
            val q = after[x, y]
            if (Math.abs(p.red - q.red) + Math.abs(p.green - q.green) + Math.abs(p.blue - q.blue) > 0.2f) n++
        }
        return n
    }

    /**
     * How much of the disc's rim the ring covers, in degrees: of 720 points along the ring's own path, the 20dp ring
     * of a 44dp disc at this density, those that are drawn in the ring's bright ink.
     */
    private fun covered(where: Rect, screen: PixelMap): Float {
        val cx = where.center.x
        val cy = where.center.y
        val path = 20 * 2.625f
        var on = 0
        for (step in 0 until 720) {
            val angle = step * PI / 360
            val color = screen[(cx + path * cos(angle)).roundToInt(), (cy + path * sin(angle)).roundToInt()]
            if (color.red > 0.6f) on++
        }
        return on / 2f
    }

    @Test fun theRingMovesWithinASecondAndTheWordsStayStill() {
        closeWhoseNoticeShows()
        compose.onNodeWithText("Closed notes").assertContentDescriptionEquals("Closed notes. Undo Close for 60 seconds")
        // Twenty seconds in, the ring has a third gone: its end is clear of the rounding at twelve o'clock.
        advance(20_000)
        val where = disc()
        // Every quarter of a second moves the ring's end, 1.5 degrees: a ring read once a second would stand still
        // for three of the four.
        var before = compose.onRoot().captureToImage().toPixelMap()
        repeat(4) { quarter ->
            advance(250)
            val after = compose.onRoot().captureToImage().toPixelMap()
            val changed = changed(where, before, after)
            assertTrue("pixels of the disc that changed in quarter ${quarter + 1} of a second: $changed", changed >= 3)
            before = after
        }
        // The words a screen reader hears did not move with the ring.
        compose.onNodeWithText("Closed notes").assertContentDescriptionEquals("Closed notes. Undo Close for 60 seconds")
    }

    @Test fun theRingRestsWhileTheAppIsAwayAndTakesTheClockWhenBack() {
        closeWhoseNoticeShows()
        advance(20_000)
        val where = disc()
        compose.runOnIdle { shown.registry.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        val before = compose.onRoot().captureToImage().toPixelMap()
        advance(5_000)
        val after = compose.onRoot().captureToImage().toPixelMap()
        assertEquals("pixels of the disc that changed while the app was away", 0, changed(where, before, after))
        // Back on screen, the ring shows what the clock says is left, not where it stopped: 25.1 s of a 60 s hold
        // is 209 degrees of ring, and its two round ends add 11 more.
        compose.runOnIdle { shown.registry.currentState = Lifecycle.State.RESUMED }
        advance(100)
        val degrees = covered(where, compose.onRoot().captureToImage().toPixelMap())
        assertTrue("degrees of the rim the ring covers 25.1 s into a 60 s hold, back on screen: $degrees", degrees in 205f..228f)
    }

    @Test fun theRingCoversWhatTheClockSaysIsLeft() {
        closeWhoseNoticeShows()
        // 20.6 s of a 60 s hold: 236 degrees of ring, and its two round ends add 11 more.
        advance(20_600)
        val where = disc()
        val degrees = covered(where, compose.onRoot().captureToImage().toPixelMap())
        assertTrue("degrees of the rim the ring covers 20.6 s into a 60 s hold: $degrees", degrees in 236f..254f)
    }
}
