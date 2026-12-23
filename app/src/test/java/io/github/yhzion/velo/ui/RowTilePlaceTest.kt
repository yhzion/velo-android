package io.github.yhzion.velo.ui

import android.content.Context
import android.provider.Settings.Global
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.mediumAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where a tab's tile stands in its row of the sidebar's list and of Activity, for tabs of one to twelve panes at each
 * Size setting: its face is at the middle of the row's two lines, and neither the layers behind it, nor its pane count,
 * nor its jump leaves the row. A tile was centred with the room it keeps above the face for its layers, which put the
 * face of every tab 5.5 dp too low.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi")
class RowTilePlaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val actions = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
    )

    private var size by mutableStateOf(UiSize.Medium)
    private var ui by mutableStateOf(UiState())
    /** Whether the sidebar shows Activity's list in the place of its own. */
    private var activity by mutableStateOf(false)

    @Before fun animationsRun() {
        Global.putFloat(ApplicationProvider.getApplicationContext<Context>().contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    /** One tab per count of [panes], tagged by it (`w4` has four), each reporting [activity]; [shown] is the one the panes show. */
    private fun tabs(panes: List<Int>, shown: Int, activity: String, kind: String? = null): UiState {
        fun blocks(n: Int) = (1..n).map { "w$n-$it" }
        fun layout(ids: List<String>): LayoutNode =
            if (ids.size == 1) LayoutNode(block = ids[0]) else LayoutNode(dir = "row", first = LayoutNode(block = ids[0]), second = layout(ids.drop(1)))
        return UiState(
            status = "connected", server = "live", session = "s", window = "w$shown", focused = "w$shown-1",
            sessions = listOf(SessionInfo("s", "live", panes.map { n ->
                TabInfo("w$n", label = "deploy", block = "w$n-1", panes = n, terminalBlocks = blocks(n), program = "zsh", cwd = "~/src",
                    activity = activity, kind = kind, since = 1_000)
            })),
            windows = listOf(WindowInfo("w$shown", layout = layout(blocks(shown)))),
            blocks = blocks(shown).withIndex().associate { (i, id) ->
                id to if (i == 0) BlockInfo(program = "zsh", cwd = "~/src", activity = activity, kind = kind, since = 1_000)
                    else BlockInfo(program = "zsh", cwd = "~/src")
            },
        )
    }

    private fun show() {
        // The working dots and a jumping tile never rest: the clock moves only when the test moves it.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteTapRules provides FakeRemoteTapRules(tap = RemoteTap.Collapse),
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                // Each Size, state and list starts anew, as after the app opens: no row keeps another one's jump.
                key(size, ui, activity) {
                    val read = remember { ActivityReadState() }
                    VeloTheme(size) {
                        observeActivity(ui, read, 10_000)
                        Sidebar(deviceRow(TailnetState.Running("velo-phone.tailnet.example", listOf("100.101.12.7")), paused = false, nodeName = "velo-phone"),
                            listOf(SidebarHost(Remote("r", "a", "https://a.example.ts.net"), ui, read, active = true, removed = false)),
                            Modifier, actions, state = remember { SidebarState().apply { activityOnly = activity } })
                    }
                }
            }
        }
    }

    private fun draw(size: UiSize, ui: UiState, activity: Boolean = false) {
        this.size = size
        this.ui = ui
        this.activity = activity
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        compose.waitForIdle()
    }

    private fun node(tag: String): SemanticsNode = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()

    private val SemanticsNode.top get() = positionInRoot.y
    private val SemanticsNode.bottom get() = positionInRoot.y + size.height
    private val SemanticsNode.middle get() = positionInRoot.y + size.height / 2f

    /** [units] of a board's length, given at Medium, in px at [size]. */
    private fun px(units: Float): Float = with(compose.density) { mediumAt(size, units.dp).toPx() }

    @Test fun aTabRowsFaceStandsAtItsMiddleAndAStackThatNeedsTheRoomALittleLower() {
        show()
        val lower = mapOf(1 to 0f, 2 to 0f, 3 to 0f, 4 to 2f, 5 to 4f, 12 to 4f)
        for (size in UiSize.entries) {
            draw(size, tabs(lower.keys.toList(), shown = 1, activity = "working"))
            for ((panes, drop) in lower) {
                val row = node("tab-row-w$panes")
                val face = node("tab-tile-w$panes-face")
                assertEquals("$size, $panes panes: the face's middle below the row's", px(drop), face.middle - row.middle, 1f)
            }
        }
    }

    @Test fun anActivityRowsFaceStandsAtTheMiddleOfItsLinesWhateverItsPanes() {
        show()
        for (size in UiSize.entries) {
            draw(size, tabs(listOf(1, 2, 3, 4, 5, 12), shown = 1, activity = "done"), activity = true)
            for (panes in listOf(1, 2, 3, 4, 5, 12)) {
                val id = "r/s/w$panes"
                val row = node("activity-row-$id")
                val face = node("tab-tile-$id-face")
                val lines = (node("activity-title-$id").top + node("activity-session-$id").bottom) / 2
                assertEquals("$size, $panes panes: the face's middle below the row's", 0f, face.middle - row.middle, 1f)
                assertEquals("$size, $panes panes: the face's middle below the lines'", 0f, face.middle - lines, 1f)
            }
        }
    }

    @Test fun aStackAndItsCountStayInsideTheirActivityRow() {
        show()
        for (size in UiSize.entries) {
            draw(size, tabs(listOf(4, 5), shown = 1, activity = "done"), activity = true)
            for ((panes, part) in listOf(4 to "layer-4", 5 to "layer-4", 5 to "pane-count")) {
                val above = node("tab-tile-r/s/w$panes-$part").top - node("activity-row-r/s/w$panes").top
                assertTrue("$size, $panes panes: $part's top below the row's: $above", above >= 0f)
            }
        }
    }

    @Test fun aRowsTitleKeepsTheRoomBesideTheFaceThatTheDotTakes() {
        show()
        for (activity in listOf(false, true)) for (size in UiSize.entries) {
            draw(size, tabs(listOf(1, 5), shown = 1, activity = "done"), activity)
            for (panes in listOf(1, 5)) {
                val id = if (activity) "r/s/w$panes" else "w$panes"
                val face = node("tab-tile-$id-face")
                val title = node(if (activity) "activity-title-$id" else "tab-title-$id")
                // The tile's box is 41 across, 11 more than its face, and the row's gap is 12.
                assertEquals("$size, $panes panes, Activity $activity", px(11f + 12f),
                    title.positionInRoot.x - (face.positionInRoot.x + face.size.width), 1.5f)
            }
        }
    }

    @Test fun aGapStaysBetweenTheShownTabsOutlineAndItsTile() {
        show()
        val touching = mutableListOf<String>()
        for (size in UiSize.entries) for (panes in listOf(1, 3, 4, 5, 12)) {
            draw(size, tabs(listOf(panes), shown = panes, activity = "idle"))
            val at = touchesOutline(compose.onNodeWithTag("tab-row-w$panes").captureToImage().toPixelMap())
            // One pixel of the smoothed curve can differ by itself at some densities; a part of a tile is wider.
            if (at.size > 2) touching += "$size, $panes panes: x ${at.first()} to ${at.last()}"
        }
        assertEquals("where a tile reaches the outline, or goes under it", emptyList<String>(), touching)
    }

    private fun differs(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) > 0.1f

    /**
     * The x, over the tile, at which something other than the row's fill lies just inside the shown tab's outline, 2 dp wide
     * along the row's round start. The outline is drawn over the tile, so a part that goes under it shows there too. The
     * tile stands in the upper half there: the place as far inside the outline's lower half has the fill alone. The two
     * differ by up to 12 of 255 where the curve's edge is smoothed, and by 43 or more under a layer or the count.
     */
    private fun touchesOutline(row: PixelMap): List<Int> {
        val radius = row.height / 2f
        val r = radius - 2.7f * compose.density.density
        return (px(6f).roundToInt()..px(12f + 41f).roundToInt()).filter { x ->
            val across = (radius - x - 0.5f).coerceAtLeast(0f)
            val y = (radius - sqrt((r * r - across * across).coerceAtLeast(0f))).toInt()
            y < row.height / 2 && differs(row[x, y], row[x, row.height - 1 - y])
        }
    }

    @Test fun aWaitingTabsFaceStaysInItsRowAsItJumps() {
        show()
        for (activity in listOf(false, true)) for (size in UiSize.entries) {
            draw(size, tabs(listOf(1, 2), shown = 1, activity = "blocked", kind = "question"), activity)
            val face = if (activity) "tab-tile-r/s/w2-face" else "tab-tile-w2-face"
            val row = node(if (activity) "activity-row-r/s/w2" else "tab-row-w2").top
            val tops = (1..60).map {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                node(face).top - row
            }
            val rest = tops.last()
            assertTrue("$size, Activity $activity: it jumps, from $rest to ${tops.min()}", tops.min() < rest - px(8f))
            // Up to a pixel is the rounding of the row's padding and height.
            assertTrue("$size, Activity $activity: its top at the highest, below the row's: ${tops.min()}", tops.min() > -1f)
        }
    }

    /** The row's round corners cut the icon's own, and its dot, at the top of the jump: nothing of the tile may be lost there. */
    @Test fun aWaitingTabsTileIsDrawnWholeAtTheTopOfItsJump() {
        show()
        val cut = mutableListOf<String>()
        for (activity in listOf(false, true)) for (size in UiSize.entries) {
            // The tab above, of two panes, is not the shown one: nothing but the surface is behind the jump.
            draw(size, tabs(listOf(3, 2, 1), shown = 3, activity = "blocked", kind = "question"), activity)
            val tag = if (activity) "tab-tile-r/s/w1" else "tab-tile-w1"
            val face = node("$tag-face")
            val list = compose.onNodeWithTag("sidebar")
            val rest = list.captureToImage().toPixelMap()
            val origin = list.fetchSemanticsNode().positionInRoot
            val row = (node(if (activity) "activity-row-r/s/w1" else "tab-row-w1").top - origin.y).roundToInt()
            val left = (face.positionInRoot.x - origin.x).roundToInt() - px(2f).roundToInt()
            val across = left..left + face.size.width + px(8f).roundToInt()
            val bottom = (face.bottom - origin.y).roundToInt() + px(1f).roundToInt()
            val fill = rest[left, (face.middle - origin.y).roundToInt()]
            // The tile covers what differs from the row's fill, and above the row from what was there at rest.
            fun covered(image: PixelMap) = across.sumOf { x ->
                (row - px(8f).roundToInt()..bottom).count { y -> differs(image[x, y], if (y < row) rest[x, y] else fill) }
            }
            val whole = covered(rest)
            var highest = face.top
            var least = whole
            for (frame in 1..30) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val top = node("$tag-face").top
                if (top >= highest) continue
                highest = top
                least = minOf(least, covered(list.captureToImage().toPixelMap()))
            }
            assertTrue("$size, Activity $activity: it jumps", highest < face.top - px(8f))
            // Smoothed edges differ by a few pixels where the jump stands between two of them.
            if (least < whole * 0.985f) cut += "$size, Activity $activity: $least of $whole px"
        }
        assertEquals("where a part of the tile is cut", emptyList<String>(), cut)
    }

    /**
     * The row cuts none of its parts, so the mark of a press has to keep to the row's round corners by itself. A mouse over
     * the row draws the same mark; a press is drawn by the system, which leaves it out of a picture here.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test fun aPressShowsInsideTheRowsRoundCornersAlone() {
        show()
        for (activity in listOf(false, true)) {
            draw(UiSize.Medium, tabs(listOf(2, 1), shown = 2, activity = "done"), activity)
            val row = compose.onNodeWithTag(if (activity) "activity-row-r/s/w1" else "tab-row-w1")
            val rest = row.captureToImage().toPixelMap()
            row.performMouseInput { enter(center) }
            repeat(40) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
            val marked = row.captureToImage().toPixelMap()
            row.performMouseInput { exit(center) }
            fun changed(x: Int, y: Int) = rest[x, y] != marked[x, y]
            // An Activity row's tag stands around the 8 dp beside it.
            val left = if (activity) px(8f).roundToInt() else 0
            assertTrue("Activity $activity: the mark shows", changed(rest.width / 2, 3))
            for (x in listOf(left, rest.width - 1 - left)) for (y in listOf(0, rest.height - 1))
                assertTrue("Activity $activity: the mark shows in the corner at $x, $y", !changed(x, y))
        }
    }
}
