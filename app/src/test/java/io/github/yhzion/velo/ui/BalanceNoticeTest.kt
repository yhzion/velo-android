package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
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

    /** The text size the workspace is drawn at, as a phone's font scale sets it. */
    private val fontScale = mutableStateOf(1f)
    /** The width of the box that draws the notice's words whole beside the workspace ([wholeWords]); null draws none. */
    private var whole by mutableStateOf<Dp?>(null)
    /** What the theme gives a notice, read where the workspace is drawn: the room above and under the words of one of more lines. */
    private var room = 0.dp
    /** The inset before the words of any notice. */
    private var inset = 0.dp

    @After fun destroy() { conn?.destroy(); app?.destroy() }

    /**
     * The workspace over a remote whose core's state is [initial], at the text size [fontScale] names: its connection,
     * once that state is in.
     */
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
            val density = LocalDensity.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                LocalDensity provides Density(density.density, fontScale.value)) {
                VeloTheme(UiSize.Medium) {
                    room = VeloTheme.space.s12
                    inset = VeloTheme.sizes.rowPadding
                    Workspace(a, c, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                    // Over the header, where nothing of the notice is.
                    whole?.let { wholeWords(it) }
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

    /** The text of [node], a notice's words, as they are laid out. */
    private fun laid(node: SemanticsNodeInteraction = compose.onNodeWithText(BalanceNoticeText, useUnmergedTree = true)): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    /** The notice's words in the workspace: of the nodes that say them, the first, as it is composed before [wholeWords]. */
    private fun words() = compose.onAllNodesWithText(BalanceNoticeText, useUnmergedTree = true)[0]

    /**
     * The notice's words drawn whole in a box [width] wide: on the notice's glass and with nothing over them. The
     * notice is compared with this pixel for pixel.
     */
    @Composable private fun wholeWords(width: Dp) {
        val sizes = VeloTheme.sizes
        Box(Modifier.width(width).background(VeloTheme.surface.glass)) {
            Text(BalanceNoticeText, Modifier.padding(start = sizes.rowPadding, end = sizes.rowPadding),
                color = VeloTheme.surface.onGlass, style = VeloTheme.type.body, maxLines = Int.MAX_VALUE)
        }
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

    /**
     * The notice is whole on the bar phone at a large text size too (#859): in as many lines as it takes, so its last
     * words, which say where to turn the setting off, are on screen and not in an ellipsis; drawn as its words are
     * drawn whole, so its shape cuts none of them; and no taller than half a pane.
     */
    @Test fun theWordsAreWholeOnTheBarPhoneAtLargeTextSizes() {
        val c = workspace(state)
        var count = 0L
        for (scale in listOf(1f, 1.5f, 2f)) {
            fontScale.value = scale
            c.publish(state.copy(balanceNoticeId = ++count))
            settled()
            val at = "at text x$scale"
            val text = laid(words())
            assertFalse("$at: cut with an ellipsis", text.hasVisualOverflow)
            for (line in 0 until text.lineCount) assertFalse("$at: line $line cut with an ellipsis", text.isLineEllipsized(line))
            // The words on screen end with the sentence that says where to turn the setting off.
            val shownWords = BalanceNoticeText.substring(0, text.getLineEnd(text.lineCount - 1, visibleEnd = true))
            assertEquals("$at: the words on screen", BalanceNoticeText, shownWords)
            val shown = words().getBoundsInRoot()
            val root = compose.onRoot().getBoundsInRoot()
            assertTrue("$at: the words $shown are whole on screen $root",
                shown.top >= 0.dp && shown.bottom <= root.bottom && shown.left >= 0.dp && shown.right <= root.right)
            val pane = compose.onNodeWithTag("pane-1").getBoundsInRoot()
            val notice = DpRect(shown.left, shown.top - room, shown.right, shown.bottom + room)
            assertTrue("$at: the notice $notice leaves half of the pane $pane free", notice.height <= pane.height / 2)
            // The words drawn whole, as wide as the notice's words are laid out.
            val node = words().fetchSemanticsNode()
            whole = with(compose.density) { (node.size.width + 2 * inset.roundToPx()).toDp() }
            settled()
            val drawn = words().captureToImage().toPixelMap()
            val wholePixels = compose.onAllNodesWithText(BalanceNoticeText, useUnmergedTree = true)[1].captureToImage().toPixelMap()
            assertEquals("$at: drawn ${drawn.width}x${drawn.height}, whole ${wholePixels.width}x${wholePixels.height}",
                wholePixels.width to wholePixels.height, drawn.width to drawn.height)
            var cut = 0
            var first: String? = null
            for (y in 0 until wholePixels.height) for (x in 0 until wholePixels.width) {
                if (wholePixels[x, y] == drawn[x, y]) continue
                cut++
                if (first == null) first = "($x, $y): ${drawn[x, y]} in the notice, ${wholePixels[x, y]} drawn whole"
            }
            assertNull("$at: $cut pixels of the notice's words are not as drawn whole, the first at", first)
        }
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
