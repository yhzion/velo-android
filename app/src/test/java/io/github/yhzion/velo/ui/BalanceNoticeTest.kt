package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The notice of auto-balance (#859): the core's state counts a balance that evened out a split's own ratio, the
 * workspace shows the notice for that count, and it leaves by its time as the error notice does (#280): counted only
 * while it is on screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class BalanceNoticeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))
    private var conn: HostConnection? = null
    private var app: AppController? = null

    @After fun destroy() { conn?.destroy(); app?.destroy() }

    /** The workspace over a remote whose core's state is [initial]: its connection, once that state is in. */
    private fun workspace(initial: UiState): HostConnection {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val a = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app = a
        a.addRemote("one", "https://one.example.ts.net")
        val c = checkNotNull(a.active).also { conn = it }
        c.publish(initial)
        shadowOf(Looper.getMainLooper()).idle()
        compose.setContent {
            val ctx = LocalContext.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(a, c, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        // From here a notice's time runs only as the test moves the clock.
        compose.mainClock.autoAdvance = false
        return c
    }

    /** The main thread's posted state applied, and [ms] of the clock gone, a frame at a time. */
    private fun settled(ms: Long = 200) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    /** The notice's words as they are laid out. */
    private fun laid(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(BalanceNoticeText, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    @Test fun theWorkspaceShowsTheNoticeForACountAndItLeavesAfterItsTimeOnScreen() {
        val c = workspace(state)
        compose.onNodeWithText(BalanceNoticeText).assertDoesNotExist()
        c.publish(state.copy(balanceNoticeId = 1))
        settled()
        compose.onNodeWithText(BalanceNoticeText).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(3_500)
        compose.onNodeWithText(BalanceNoticeText).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(BalanceNoticeText).assertDoesNotExist()
        assertNull(c.balanceNotice)
        // The count the state already had is no notice; a later one is.
        c.publish(state.copy(balanceNoticeId = 1))
        settled()
        compose.onNodeWithText(BalanceNoticeText).assertDoesNotExist()
        c.publish(state.copy(balanceNoticeId = 2))
        settled()
        compose.onNodeWithText(BalanceNoticeText).assertIsDisplayed()
    }

    @Test fun withTheSidebarOverThePanesTheNoticeShowsThere() {
        val c = workspace(state)
        compose.onNodeWithTag("rail-sidebar").performClick()
        settled(500)
        compose.onNodeWithTag("sidebar").assertIsDisplayed()
        c.publish(state.copy(balanceNoticeId = 1))
        settled()
        compose.onNodeWithText(BalanceNoticeText).assertIsDisplayed()
        // The sidebar's slot is under its Filter field, as the other notices' is.
        val notice = compose.onNodeWithText(BalanceNoticeText).getBoundsInRoot()
        val field = compose.onNodeWithTag("sidebar-filter").getBoundsInRoot()
        val sidebar = compose.onNodeWithTag("sidebar").getBoundsInRoot()
        assertTrue("the notice $notice under the Filter field $field", notice.top >= field.bottom - 0.5.dp)
        assertTrue("the notice $notice in the sidebar $sidebar", notice.left >= sidebar.left && notice.right <= sidebar.right && notice.bottom <= sidebar.bottom)
    }

    /** Robolectric draws a text wider than a phone does, so what is whole here is whole on the phone. */
    @Test fun theWordsAreWholeOnTheBarPhone() {
        val c = workspace(state)
        c.publish(state.copy(balanceNoticeId = 1))
        settled()
        val text = laid()
        assertFalse("cut with an ellipsis: ${text.layoutInput.text}", text.isLineEllipsized(text.lineCount - 1))
        assertTrue("${text.lineCount} lines for ${text.layoutInput.text}", text.lineCount <= 3)
    }

    /** Whether the notice tagged [tag] is on screen: a waiting one is not placed. */
    private fun placed(tag: String): Boolean {
        val nodes = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
        assertEquals("one node tagged $tag", 1, nodes.size)
        return nodes.single().layoutInfo.isPlaced
    }

    @Test
    @Config(qualifiers = "w1200dp-h393dp-land-420dpi")
    fun itsTimeRunsOnlyWhileItShows() {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules()) {
                val density = LocalDensity.current
                // At twice the text size over a one-line pane, two notices do not fit: the older waits (#192).
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    VeloTheme {
                        val heard = remember { HeardNotices() }
                        Box(Modifier.width(1088.dp).height(137.dp)) {
                            val px = LocalDensity.current.density
                            PaneNotices({ Rect(0f, 0f, 1088 * px, 32 * px) }, keyBar = { Rect(0f, 83 * px, 1088 * px, 120 * px) },
                                padding = 16.dp, gap = 8.dp, lift = 0.dp, modifier = Modifier.fillMaxSize()) {
                                BalanceNotice(c, heard, waits = true, Modifier.testTag("balance"))
                                UploadToast(c, heard, waits = true, Modifier.testTag("upload"))
                            }
                        }
                        BalanceNoticeTimer(c, heard)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        c.publish(state.copy(balanceNoticeId = 1))
        settled()
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("the notice shows", placed("balance"))
        c.uploading = "Uploading report.pdf…"
        settled()
        compose.mainClock.advanceTimeBy(200)
        assertTrue("the newer toast shows", placed("upload"))
        assertTrue("the balance notice waits", !placed("balance"))
        compose.mainClock.advanceTimeBy(10_000)
        assertEquals("its time stood still while it waited", 1L, c.balanceNotice)
        c.uploading = null
        settled()
        compose.mainClock.advanceTimeBy(200)
        assertTrue("the notice is back", placed("balance"))
        // At most 1.4 s counted so far: shown 1 s, the steps as the upload came, and these 0.2 s.
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("it keeps the rest of its time", 1L, c.balanceNotice)
        compose.mainClock.advanceTimeBy(1_500)
        assertNull("and goes at its end", c.balanceNotice)
    }
}
