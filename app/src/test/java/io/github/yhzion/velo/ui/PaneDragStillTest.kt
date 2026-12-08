package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
 * The ghost of a dragged pane shows the pane's still from its overview card (#673). The stage ([TabStage]) is drawn over a
 * connection of the shadow core with the tab a1 shown (two panes) and a2…a6 beside it. Robolectric's surfaces take no
 * frame, so no real copy is made: a test hands the drag its still through [OverviewState.stills], the cards' own seam.
 * What the ghost shows is read from its pixels: its semantics are cleared, so it is found as the cleared node centred on
 * the finger. A still is a plain magenta picture ([pattern]); a pane's text is lines of M of growing length ([text]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneDragStillTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var conn: HostConnection? = null
    private lateinit var overview: OverviewState

    @After fun destroy() {
        conn?.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.paneText.clear()
    }

    private val ids = listOf("a1", "a2", "a3", "a4", "a5", "a6")
    private val shown = WindowInfo("a1", label = "a1",
        layout = LayoutNode(dir = "row", first = LayoutNode(block = "block:a1"), second = LayoutNode(block = "block:a1b")))
    private fun window(id: String) = WindowInfo(id, label = id, layout = LayoutNode(block = "block:$id"))
    private fun tab(id: String) = TabInfo(id, label = "tab $id", panes = if (id == "a1") 2 else 1, program = "zsh", cwd = "~/src",
        block = "block:$id", active = id == "a1")
    private val state = UiState(status = "connected", server = "one", sessions = listOf(SessionInfo("a", "alpha", ids.map(::tab))),
        session = "a", windows = listOf(shown) + ids.drop(1).map(::window), window = "a1", focused = "block:a1")

    /** Where a handle's long press holds the pane, in root coordinates: a drag, not pick mode. */
    private val handle = Offset(200f, 300f)

    /** A card's still, counting how often the drag asks for it. */
    private class Counting(override val block: String, private val image: suspend () -> ImageBitmap?) : PaneStillSource {
        var asked = 0
        override suspend fun still(width: Dp): ImageBitmap? {
            asked++
            return image()
        }
    }

    /** A still of a [w]×[h] px pane, all magenta: told apart from the ghost's surface and text by its colour. */
    private fun pattern(w: Int, h: Int): ImageBitmap =
        android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFF00FF.toInt()) }.asImageBitmap()

    /** A pane's text of five lines of M, 4, 8, 12, 16 and 20 long: the first three are 1, 2 and 3 times as wide. */
    private val text = (1..5).joinToString("\n") { "M".repeat(4 * it) }

    private var surface = Color.Unspecified
    private var radius = 0f
    private var edge = 0f

    /** Where the finger is, in root px. */
    private fun fingerInRoot(): Offset = compose.runOnIdle { checkNotNull(overview.stageBox).positionInRoot() + checkNotNull(overview.paneFinger) }

    /** The ghost: the node whose semantics are cleared, centred on the finger. */
    private fun ghost(): SemanticsNodeInteraction {
        val at = fingerInRoot()
        return compose.onNode(SemanticsMatcher("the ghost, centred on the finger") {
            it.config.isClearingSemantics && abs(it.boundsInRoot.center.x - at.x) <= 1f
        }, useUnmergedTree = true)
    }

    /**
     * What the ghost shows, from its pixels: [still], the box of the magenta picture's px, null for none; [bands], the
     * width of each band of ink (text) outside the picture, from top to bottom: the header, then each line.
     */
    private class Drawn(val still: IntRect?, val bands: List<Int>)

    private fun drawn(): Drawn {
        val map = ghost().captureToImage().toPixelMap()
        fun magenta(c: Color) = c.red > 0.85f && c.green < 0.15f && c.blue > 0.85f
        fun ink(c: Color) = abs(c.red - surface.red) + abs(c.green - surface.green) + abs(c.blue - surface.blue) > 0.25f
        var still: IntRect? = null
        for (y in 0 until map.height) for (x in 0 until map.width) if (magenta(map[x, y])) {
            val s = still
            still = if (s == null) IntRect(x, y, x, y) else IntRect(minOf(s.left, x), minOf(s.top, y), maxOf(s.right, x), maxOf(s.bottom, y))
        }
        // Inside the rounded corners and the border, and off the picture's scaled edges.
        val side = (2 * edge).toInt() + 1
        val rows = radius.toInt() until map.height - radius.toInt()
        val bands = ArrayList<Int>()
        var band: IntRange? = null
        for (y in rows) {
            val s = still
            val xs = if (s != null && y in s.top - 2..s.bottom + 2) emptyList()
            else (side until map.width - side).filter { ink(map[it, y]) }
            band = when {
                xs.isNotEmpty() -> band?.let { minOf(it.first, xs.first())..maxOf(it.last, xs.last()) } ?: (xs.first()..xs.last())
                band != null -> { bands += band.last - band.first + 1; null }
                else -> null
            }
        }
        band?.let { bands += it.last - it.first + 1 }
        return Drawn(still, bands)
    }

    /** The ghost shows exactly the first three lines of [text] under its header, and no picture. */
    private fun assertFirstThreeLines(look: Drawn) {
        assertNull(look.still)
        assertEquals("the header and three lines: ${look.bands}", 4, look.bands.size)
        val (one, two, three) = look.bands.drop(1)
        assertEquals(2f, two.toFloat() / one, 0.2f)
        assertEquals(3f, three.toFloat() / one, 0.3f)
    }

    /** Starts dragging [block] from the handle and carries the finger to [x], [y] of the stage's size. */
    private fun drag(c: HostConnection, block: String, x: Float = 0.35f, y: Float = 0.6f) {
        compose.runOnIdle { assertTrue(overview.startPaneMove(c.state.windows, c.connected, block, root = handle)) }
        settle()
        compose.runOnIdle {
            val size = checkNotNull(overview.stageBox).size
            overview.paneFinger = Offset(size.width * x, size.height * y)
        }
        settle()
    }

    private fun settle(ms: Long = 700) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** The stage, shut, as the workspace draws it when a pane's handle is pressed. */
    private fun stage(): HostConnection {
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        compose.setContent {
            val context = LocalContext.current
            val input = remember(context) { TerminalInputView(context) }
            overview = rememberOverviewState(c, remember { OverviewCarry() }) {}
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                LocalPaneMoveRules provides FakePaneMoveRules()) {
                VeloTheme(UiSize.Medium) {
                    surface = VeloTheme.colors.overlay.surface
                    with(LocalDensity.current) {
                        radius = VeloTheme.radii.card.toPx()
                        edge = VeloTheme.sizes.edge.toPx()
                    }
                    Box(Modifier.fillMaxSize()) {
                        val now = c.state
                        val selected = shownWindow(now)
                        val strip = remember { StripSource(remotes = { emptyList() }, showElsewhere = { _, _ -> }, rename = { _, _ -> }, close = { _, _ -> }) }
                        if (selected != null) TabStage(c, now, selected, overview, now.focused, VeloTheme.sizes.gap, VeloTheme.radii.pane, input,
                            controls = true, haptics = false, handles = null, strip = strip, onFocus = {}, onDismiss = {}, onMoved = { _, _, _ -> },
                            grid = false, fontSize = 13f)
                    }
                }
            }
        }
        settle()
        return c
    }

    private fun moves(c: HostConnection) = PaneMoves(c, overview, { 0f }, { false }, FakePaneMoveRules(), { false }) { _, _, _ -> }

    @Test fun aDragShowsTheStillOfThePaneOnItsCardTakenOnceAsItStarts() {
        val c = stage()
        val image = ImageBitmap(40, 20)
        val source = Counting("block:a1") { image }
        compose.runOnIdle {
            // The shown tab's card offers its panes' stills.
            assertNotNull(overview.stills.of("block:a1"))
            overview.stills.add(source)
            assertTrue(overview.startPaneMove(c.state.windows, c.connected, "block:a1", root = handle))
            assertSame(image, overview.paneMove?.still)
        }
        // The finger carries the ghost over many frames: the still is not asked for again.
        repeat(6) { step ->
            compose.runOnIdle { overview.paneFinger = Offset(200f + 30f * step, 300f + 10f * step) }
            compose.mainClock.advanceTimeBy(32)
            compose.waitForIdle()
        }
        settle()
        compose.runOnIdle {
            assertEquals(1, source.asked)
            assertSame(image, overview.paneMove?.still)
        }
    }

    @Test fun aDragOfAPaneWithNoCardStartsAtOnceWithItsLines() {
        val c = stage()
        compose.runOnIdle {
            // a6 is far from the shown tab: its card keeps no surface, and gives no still.
            assertNull(overview.stills.of("block:a6"))
            assertTrue(overview.startPaneMove(c.state.windows, c.connected, "block:a6", root = handle))
            // Under way in the same turn, with nothing to wait for.
            assertNotNull(overview.paneMove)
            assertNull(overview.paneMove?.still)
        }
        settle()
        compose.runOnIdle { assertNull(overview.paneMove?.still) }
    }

    @Test fun pickModeTakesNoStill() {
        val c = stage()
        val source = Counting("block:a1") { ImageBitmap(40, 20) }
        compose.runOnIdle {
            overview.stills.add(source)
            assertTrue(overview.startPaneMove(c.state.windows, c.connected, "block:a1", root = null))
        }
        settle()
        compose.runOnIdle {
            assertEquals(0, source.asked)
            assertNull(overview.paneMove?.still)
        }
    }

    @Test fun theStillGoesWhenTheDragLands() {
        val c = stage()
        compose.runOnIdle {
            overview.stills.add(Counting("block:a1") { ImageBitmap(40, 20) })
            overview.startPaneMove(c.state.windows, c.connected, "block:a1", root = handle)
            val move = checkNotNull(overview.paneMove)
            assertNotNull(move.still)
            moves(c).commit(MovePlace.NewTab)
            assertNull(overview.paneMove)
            assertNull(move.still)
        }
    }

    @Test fun theStillGoesWhenTheDragIsCancelled() {
        val c = stage()
        compose.runOnIdle {
            overview.stills.add(Counting("block:a1") { ImageBitmap(40, 20) })
            overview.startPaneMove(c.state.windows, c.connected, "block:a1", root = handle)
            val move = checkNotNull(overview.paneMove)
            assertNotNull(move.still)
            moves(c).cancel()
            assertNull(overview.paneMove)
            assertNull(move.still)
        }
    }

    @Test fun aCopyStillOnItsWayWhenTheDragEndsIsStoppedAndNeverShown() {
        val c = stage()
        val copied = CompletableDeferred<ImageBitmap?>()
        var stopped = false
        val source = Counting("block:a1") {
            try {
                copied.await()
            } catch (e: CancellationException) {
                stopped = true
                throw e
            }
        }
        lateinit var move: PaneMoveSession
        compose.runOnIdle {
            overview.stills.add(source)
            overview.startPaneMove(c.state.windows, c.connected, "block:a1", root = handle)
            move = checkNotNull(overview.paneMove)
            assertNull(move.still)
            moves(c).cancel()
            assertTrue(stopped)
            copied.complete(ImageBitmap(40, 20))
        }
        settle()
        compose.runOnIdle { assertNull(move.still) }
    }

    @Test fun theGhostShowsTheStillInsteadOfTheLines() {
        val lines = listOf("one", "two", "three")
        var still by mutableStateOf<ImageBitmap?>(ImageBitmap(40, 20))
        compose.setContent { VeloTheme(UiSize.Medium) { Column { GhostContent("Pane 1 · zsh", lines, still) } } }
        compose.onNodeWithText("Pane 1 · zsh").assertExists()
        compose.onNodeWithTag(GhostStillTag).assertExists()
        for (line in lines) compose.onNodeWithText(line).assertDoesNotExist()
        compose.runOnIdle { still = null }
        compose.onNodeWithTag(GhostStillTag).assertDoesNotExist()
        for (line in lines) compose.onNodeWithText(line).assertExists()
    }

    @Test fun aStillTheCardKeepsIsReusedWithoutACopy() = runBlocking {
        val last = LastStill<String>()
        var copies = 0
        assertEquals("first", last.orCopy(7, 10 to 20) { copies++; "first" })
        // No frame since, at the same size: the kept still, and no copy.
        assertEquals("first", last.orCopy(7, 10 to 20) { copies++; "second" })
        assertEquals(1, copies)
        // A frame came: copied again, and kept.
        assertEquals("second", last.orCopy(8, 10 to 20) { copies++; "second" })
        assertEquals(2, copies)
        assertEquals("second", last.unchanged(8, 10 to 20))
        // A copy that fails keeps nothing.
        assertNull(last.orCopy(9, 10 to 20) { null })
        assertNull(last.unchanged(9, 10 to 20))
    }

    @Test fun theGhostOfADraggedPaneShowsItsStillAndNotItsLines() {
        val c = stage()
        ShadowVeloCore.paneText["block:a1"] = text
        compose.runOnIdle { overview.stills.add(Counting("block:a1") { pattern(300, 180) }) }
        drag(c, "block:a1")
        val look = drawn()
        val still = checkNotNull(look.still) { "no picture in the ghost" }
        // As wide as the picture's proportions say, under the header alone: no line of the pane's text.
        assertEquals(300f / 180f, (still.width + 1f) / (still.height + 1f), 0.05f)
        assertEquals("the header alone: ${look.bands}", 1, look.bands.size)
    }

    @Test fun theGhostOfAPaneWhoseCardGivesNoStillShowsExactlyItsFirstThreeLines() {
        val c = stage()
        ShadowVeloCore.paneText["block:a1"] = text
        compose.runOnIdle { overview.stills.add(Counting("block:a1") { null }) }
        drag(c, "block:a1")
        assertFirstThreeLines(drawn())
    }

    @Test fun theGhostOfAPaneWithNoCardShowsExactlyItsFirstThreeLines() {
        val c = stage()
        // Another pane's text, which the ghost must not read.
        ShadowVeloCore.paneText["block:a1"] = "W\nW\nW\nW"
        ShadowVeloCore.paneText["block:a6"] = text
        compose.runOnIdle { assertNull(overview.stills.of("block:a6")) }
        drag(c, "block:a6")
        assertFirstThreeLines(drawn())
    }

    @Test fun theDragBeginsBeforeItsStillIsAskedFor() {
        val c = stage()
        ShadowVeloCore.paneText["block:a1"] = text
        val copied = CompletableDeferred<ImageBitmap?>()
        var begun: Boolean? = null
        compose.runOnIdle {
            overview.stills.add(Counting("block:a1") {
                begun = overview.paneMove != null
                copied.await()
            })
        }
        drag(c, "block:a1")
        // Asked once the move was under way; while the copy is on its way the ghost shows the lines.
        assertEquals(true, begun)
        assertFirstThreeLines(drawn())
        compose.runOnIdle { copied.complete(pattern(300, 180)) }
        settle()
        val look = drawn()
        assertNotNull(look.still)
        assertEquals("the header alone: ${look.bands}", 1, look.bands.size)
    }

    @Test fun theStillOfATallNarrowPaneKeepsTheGhostOnTheStageAboveTheFinger() {
        val c = stage()
        // A pane 120 dp wide and 600 dp high: as wide as the ghost, its picture would be five times as high.
        val density = ApplicationProvider.getApplicationContext<Application>().resources.displayMetrics.density
        compose.runOnIdle { overview.stills.add(Counting("block:a1") { pattern((120 * density).toInt(), (600 * density).toInt()) }) }
        drag(c, "block:a1")
        val at = fingerInRoot()
        val stage = compose.runOnIdle { checkNotNull(overview.stageBox).let { it.positionInRoot().y to it.positionInRoot().y + it.size.height } }
        val bounds = ghost().fetchSemanticsNode().boundsInRoot
        assertTrue("the ghost $bounds starts on the stage $stage", bounds.top >= stage.first - 0.5f)
        assertTrue("the ghost $bounds ends above the finger $at", bounds.bottom <= at.y)
        // Fitted to the height, the picture keeps the pane's proportions.
        val still = checkNotNull(drawn().still) { "no picture in the ghost" }
        assertEquals(0.2f, (still.width + 1f) / (still.height + 1f), 0.03f)
    }
}
