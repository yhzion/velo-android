package io.github.yhzion.velo.ui

import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.theme.TileBrand
import io.github.yhzion.velo.ui.theme.TileDot
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun tiled(vararg blocks: String): LayoutNode =
    blocks.map { LayoutNode(block = it) }.reduce { a, b -> LayoutNode(dir = "row", first = a, second = b) }

class PaneStashTest {

    @Test
    fun canStash() {
        assertTrue(canStash(WindowInfo("w", layout = tiled("a", "b")), "b"))
        assertFalse(canStash(WindowInfo("w", layout = tiled("a")), "a"))
        val mixed = WindowInfo("w", layout = tiled("a"), floating = listOf(FloatingLayer("b")))
        assertTrue(canStash(mixed, "b"))
        assertTrue(canStash(mixed, "a"))
        assertFalse(canStash(WindowInfo("w", floating = listOf(FloatingLayer("b"))), "b"))
        assertFalse(canStash(WindowInfo("w", layout = tiled("a", "b")), "x"))
    }

    @Test
    fun floatingToggle() {
        assertEquals(true, floatingToggle(WindowInfo("w", layout = tiled("a"), floating = listOf(FloatingLayer("b")))))
        assertNull(floatingToggle(WindowInfo("w", floating = listOf(FloatingLayer("b")))))
        assertEquals(false, floatingToggle(WindowInfo("w", layout = tiled("a"), minimized = true, minimizedLayers = listOf(listOf("c")))))
        assertNull(floatingToggle(WindowInfo("w", layout = tiled("a"))))
    }

    @Test
    fun capsulesListOnePerMinimizedLayerInOrder() {
        val window = WindowInfo("w", layout = tiled("a"), minimizedLayers = listOf(listOf("b"), listOf("c", "d"), emptyList()))
        val blocks = mapOf("b" to BlockInfo(title = "top"), "c" to BlockInfo(title = "", program = "vim"), "d" to BlockInfo(title = "x"))
        val state = UiState(session = "s", windows = listOf(window), blocks = blocks)
        val readState = ActivityReadState()
        assertEquals(
            listOf(
                Capsule("b", "top", 0),
                Capsule("c", "vim", 1, TabTileLook(TileBrand.Vim, panes = 1, dot = null), TabActivity("vim", null, null, null)),
            ),
            capsules(state, window, readState, connected = true),
        )
        assertEquals(emptyList<Capsule>(), capsules(state, WindowInfo("w", layout = tiled("a")), readState, connected = true))
    }

    /** A capsule names its pane as every place does (#208, [paneName]), not by the server's label made from an ID. */
    @Test
    fun aCapsuleNamesItsPaneByTheOneRule() {
        fun named(info: BlockInfo?): String {
            val window = WindowInfo("w", minimizedLayers = listOf(listOf("z")))
            val state = UiState(session = "s", windows = listOf(window), blocks = listOfNotNull(info?.let { "z" to it }).toMap())
            return capsules(state, window, ActivityReadState(), connected = true).single().name
        }
        assertEquals("Terminal", named(null))
        assertEquals("Terminal", named(BlockInfo()))
        assertEquals("Terminal", named(BlockInfo(title = "  ", program = " ")))
        assertEquals("vim", named(BlockInfo(program = "vim")))
        assertEquals("top", named(BlockInfo(title = "top", program = "vim")))
        // The issue's zsh pane: the label before the program said "Block 9ac42573".
        assertEquals("zsh", named(BlockInfo(title = "Block 9ac42573", titleIsLabel = true, program = "/bin/zsh")))
        assertEquals("Terminal", named(BlockInfo(title = "Block 9ac42573", titleIsLabel = true)))
        assertEquals("Claude Code", named(BlockInfo(title = "Block 9ac42573", titleIsLabel = true, icon = "claude")))
    }

    @Test
    fun capsuleTextCountsTheOtherPanes() {
        assertEquals("vim +1", Capsule("c", "vim", 1).text)
        assertEquals("top", Capsule("b", "top", 0).text)
    }

    @Test
    fun capsuleDescriptionNamesActionProgramAndStatusOnce() {
        assertEquals("Show top", capsuleDescription(Capsule("b", "top", 0)))
        // Brand already matches the name (or its command alias): not repeated.
        val claudeNamed = Capsule("c", "Claude Code", 1, TabTileLook(TileBrand.Claude, 1, null), TabActivity("claude", null, null, null))
        assertEquals("Show Claude Code +1", capsuleDescription(claudeNamed))
        val nvimNamed = Capsule("n", "nvim", 0, TabTileLook(TileBrand.Neovim, 1, null), TabActivity("nvim", null, null, null))
        assertEquals("Show nvim", capsuleDescription(nvimNamed))
        // Titled pane with unread permission: program and unread reason included.
        val unreadPerm = Capsule(
            "p", "Fix #460", 0,
            TabTileLook(TileBrand.Claude, 1, TileDot.Waiting),
            TabActivity("claude", TabIndicator.Permission, TabIndicator.Permission, null),
        )
        assertEquals("Show Fix #460, Claude Code, Unread, Waiting for approval", capsuleDescription(unreadPerm))
        // Working with progress pie: progress percent included once.
        val workingPie = Capsule(
            "w", "Build", 0,
            TabTileLook(TileBrand.Claude, 1, null, progress = 45),
            TabActivity("claude", TabIndicator.Working, null, null),
        )
        assertEquals("Show Build, Claude Code, Working, 45%", capsuleDescription(workingPie))
        // CodexActive already contains "Codex": program is not repeated.
        val codexActive = Capsule(
            "x", "Thread", 0,
            TabTileLook(TileBrand.Codex, 1, null),
            TabActivity("codex", TabIndicator.CodexActive, null, null),
        )
        assertEquals("Show Thread, Codex is active", capsuleDescription(codexActive))
        // A capsule already named Codex does not say Codex again in its status.
        assertEquals("Show Codex, Working", capsuleDescription(codexActive.copy(name = "Codex")))
        assertEquals(
            "Show Codex, Working, 40%",
            capsuleDescription(codexActive.copy(name = "Codex", tile = TabTileLook(TileBrand.Codex, 1, null, progress = 40))),
        )
        // "omp" appears inside "Completed" as a substring, not as a word: program name must stay.
        val ompDone = Capsule(
            "m", "Build", 0,
            TabTileLook(TileBrand.Omp, 1, TileDot.Unread),
            TabActivity("omp", TabIndicator.Done, TabIndicator.Done, null),
        )
        assertEquals("Show Build, omp, Unread, Completed", capsuleDescription(ompDone))
        // Disconnected active pane.
        val offline = Capsule(
            "o", "Build", 0,
            TabTileLook(TileBrand.Zsh, 1, null),
            TabActivity("zsh", TabIndicator.Offline, null, null),
        )
        assertEquals("Show Build, zsh, Disconnected", capsuleDescription(offline))
    }

    @Test
    fun capsuleIconsMapAgentsShellsToolsAndUnidentifiedOrMissingBlocks() {
        val cases = listOf(
            "claude" to BlockInfo(title = "Fix #460", icon = "claude", program = "node") to TileBrand.Claude,
            "claudeCli" to BlockInfo(program = "/usr/local/bin/claude-code") to TileBrand.Claude,
            "codex" to BlockInfo(program = "codex") to TileBrand.Codex,
            "gemini" to BlockInfo(icon = "gemini-cli", program = "node") to TileBrand.Gemini,
            "zsh" to BlockInfo(program = "/bin/zsh") to TileBrand.Zsh,
            "loginZsh" to BlockInfo(program = "-zsh") to TileBrand.Zsh,
            "bash" to BlockInfo(program = "bash") to TileBrand.Bash,
            "fish" to BlockInfo(program = "/usr/bin/fish") to TileBrand.Fish,
            "vim" to BlockInfo(program = "vim") to TileBrand.Vim,
            "nodeAgent" to BlockInfo(title = "agent", program = "node") to TileBrand.Claude,
            "versionOnly" to BlockInfo(program = "2.1.329") to TileBrand.Terminal,
            "blank" to BlockInfo(title = "Block 9ac42573", titleIsLabel = true) to TileBrand.Terminal,
            "empty" to BlockInfo() to TileBrand.Terminal,
        )
        val window = WindowInfo(
            "w",
            layout = tiled("shell"),
            minimized = true,
            minimizedLayers = cases.map { listOf(it.first.first) } + listOf(listOf("missing")),
        )
        val state = UiState(
            status = "connected",
            session = "s",
            window = "w",
            windows = listOf(window),
            blocks = mapOf("shell" to BlockInfo(program = "/bin/zsh")) + cases.associate { it.first },
        )
        val readState = ActivityReadState()
        // A node pane with no block icon adopts the agent named by its live report online, and falls back to Node offline.
        readState.update(PaneAddress("s", "w", "nodeAgent"), mapOf("turn" to SeenReport("working", "2026-12-02T09:00:00Z", agent = "claude")))
        val built = capsules(state, window, readState, connected = true).associateBy { it.block }
        for ((entry, expectedBrand) in cases) {
            assertEquals(entry.first, expectedBrand, built.getValue(entry.first).tile.brand)
        }
        assertEquals(TileBrand.Node, capsules(state, window, readState, connected = false).associateBy { it.block }.getValue("nodeAgent").tile.brand)
        assertEquals(TileBrand.Terminal, built.getValue("missing").tile.brand)
        assertEquals("Terminal", built.getValue("missing").name)
    }

    @Test
    fun wireSnapshotBeforeRecordsKeepsMinimizedCapsuleUnreadUntilRestored() {
        val t1 = "2026-12-02T09:00:00.000001Z"
        val t2 = "2026-12-02T09:00:01.000001Z"
        val ms = Instant.parse(t1).toEpochMilli()
        val decoded = UiState.decode(
            """{
                "status":"connected","session":"s","window":"w","focused":"sh",
                "windows":[{"id":"w","layout":{"block":"sh"},"minimized":true,
                    "minimizedBlocks":["cl"],"minimizedLayers":[["cl"]]}],
                "blocks":{
                    "sh":{"title":"alice@host:~","program":"/bin/zsh","activity":"idle"},
                    "cl":{"title":"Review","icon":"claude","program":"node",
                        "activity":"blocked","kind":"permission","since":$ms}
                }
            }""",
        )
        val window = decoded.windows.single()
        val readState = ActivityReadState()
        val owner = Any()
        val shellAddr = PaneAddress("s", "w", "sh")
        val claudeAddr = PaneAddress("s", "w", "cl")

        // Only visible panes enter ActivityReadState.show; snapshot keeps minimized capsule unread.
        assertEquals(listOf("sh"), keyboardPaneBlocks(window))
        readState.show(owner, mapOf(shellAddr to decoded.blocks["sh"]))
        val before = capsules(decoded, window, readState, connected = true).single()
        assertEquals(TileBrand.Claude, before.tile.brand)
        assertEquals(TabIndicator.Permission, before.activity.badge)
        assertEquals(TileDot.Waiting, before.tile.dot)

        // Restore -> visible -> show reads the snapshot; matching initial record stays read, newer record is unread.
        val restoredWindow = window.copy(
            minimized = false, minimizedBlocks = emptyList(), minimizedLayers = emptyList(),
            floating = listOf(FloatingLayer("cl")),
        )
        val restoredState = decoded.copy(windows = listOf(restoredWindow))
        assertTrue("cl" in keyboardPaneBlocks(restoredWindow))
        readState.show(owner, mapOf(shellAddr to restoredState.blocks["sh"], claudeAddr to restoredState.blocks["cl"]))
        readState.hide(owner)
        readState.update(claudeAddr, mapOf("req" to SeenReport("blocked", t1, kind = "permission", agent = "claude")))
        assertNull(readState.activity(restoredWindow.paneRow(restoredState, "s", "cl"), connected = true).badge)
        readState.update(claudeAddr, mapOf("req" to SeenReport("blocked", t2, kind = "permission", agent = "claude")))
        assertEquals(TabIndicator.Permission, capsules(decoded, window, readState, connected = true).single().activity.badge)
    }

    @Test
    fun capsulesAreShownOnlyOutsideTheOverviewAndAPaneMove() {
        val window = WindowInfo("w", layout = tiled("a"), minimizedLayers = listOf(listOf("b")))
        assertTrue(hasShownCapsules(window, overviewShown = false, paneMoving = false))
        assertFalse(hasShownCapsules(null, overviewShown = false, paneMoving = false))
        assertFalse(hasShownCapsules(window, overviewShown = true, paneMoving = false))
        // A pane move has begun and the overview has not yet moved: no capsule for that frame.
        assertFalse(hasShownCapsules(window, overviewShown = false, paneMoving = true))
        assertFalse(hasShownCapsules(WindowInfo("w", layout = tiled("a")), overviewShown = false, paneMoving = false))
        assertFalse(hasShownCapsules(WindowInfo("w", minimizedLayers = listOf(emptyList())), overviewShown = false, paneMoving = false))
        // Every pane of the tab is minimized, so nothing is drawn: the capsules stay.
        val allMinimized = WindowInfo("w", minimizedLayers = listOf(listOf("b")))
        assertTrue(hasShownCapsules(allMinimized, overviewShown = false, paneMoving = false))
    }

    @Test
    fun theStageStaysBlankForACapsuleToBringAPaneBack() {
        assertTrue(blankStage(WindowInfo("w", minimizedLayers = listOf(listOf("b")))))
        assertFalse(blankStage(null))
        assertFalse(blankStage(WindowInfo("w")))
        assertFalse(blankStage(WindowInfo("w", layout = tiled("a"), minimizedLayers = listOf(listOf("b")))))
    }

    @Test
    fun theRowSitsInTheChosenCornerWhateverTheTextDirection() {
        assertEquals(AbsoluteAlignment.TopLeft, CapsuleCorner.TopLeft.alignment())
        assertEquals(AbsoluteAlignment.TopRight, CapsuleCorner.TopRight.alignment())
        assertEquals(AbsoluteAlignment.BottomLeft, CapsuleCorner.BottomLeft.alignment())
        assertEquals(AbsoluteAlignment.BottomRight, CapsuleCorner.BottomRight.alignment())
        assertEquals(listOf(false, false, true, true), CapsuleCorner.entries.map { it.bottom })
    }

    @Test
    fun theNoticesRiseOnlyForARowAtABottomCorner() {
        val row = 48.dp
        val gap = 10.dp
        for (corner in listOf(CapsuleCorner.BottomLeft, CapsuleCorner.BottomRight)) {
            assertEquals(58.dp, noticeLift(true, corner, row, gap))
            assertEquals(0.dp, noticeLift(false, corner, row, gap))
        }
        for (corner in listOf(CapsuleCorner.TopLeft, CapsuleCorner.TopRight)) {
            assertEquals(0.dp, noticeLift(true, corner, row, gap))
            assertEquals(0.dp, noticeLift(false, corner, row, gap))
        }
    }

    @Test
    fun aRowAtATopCornerStartsBelowWhatLiesAtTheTop() {
        val insets = CapsuleInsets(side = 16.dp, top = 64.dp)
        for (corner in CapsuleCorner.entries) {
            val padding = insets.padding(corner)
            // Absolute, as the corners are: the same in a right-to-left layout.
            for (direction in LayoutDirection.entries) {
                assertEquals(16.dp, padding.calculateLeftPadding(direction))
                assertEquals(16.dp, padding.calculateRightPadding(direction))
            }
            assertEquals(16.dp, padding.calculateBottomPadding())
            assertEquals(if (corner.bottom) 16.dp else 64.dp, padding.calculateTopPadding())
        }
    }

    @Test
    fun theRowHasAPlaceAtEachCorner() {
        // A 250 by 48 row in a 411 by 700 box, 16 from the sides and the bottom, 64 from the top at a top corner.
        val row = Size(250f, 48f)
        val box = Size(411f, 700f)
        assertEquals(Offset(16f, 64f), capsulePlace(CapsuleCorner.TopLeft, row, box, side = 16f, top = 64f))
        assertEquals(Offset(145f, 64f), capsulePlace(CapsuleCorner.TopRight, row, box, side = 16f, top = 64f))
        assertEquals(Offset(16f, 636f), capsulePlace(CapsuleCorner.BottomLeft, row, box, side = 16f, top = 64f))
        assertEquals(Offset(145f, 636f), capsulePlace(CapsuleCorner.BottomRight, row, box, side = 16f, top = 64f))
    }

    @Test
    fun theFarPlaceOfARowTooLargeForTwoIsTheNearOne() {
        // Wider than the box between its sides: right is left. Taller than the box below the top inset: bottom is top.
        assertEquals(Offset(16f, 636f), capsulePlace(CapsuleCorner.BottomRight, Size(400f, 48f), Size(411f, 700f), side = 16f, top = 64f))
        assertEquals(Offset(145f, 64f), capsulePlace(CapsuleCorner.BottomRight, Size(250f, 48f), Size(411f, 100f), side = 16f, top = 64f))
    }

    @Test
    fun theMoveToACornerLabelsNameTheCorner() {
        assertEquals("Move Minimized Windows to Top Left", moveCornerLabel(CapsuleCorner.TopLeft))
        assertEquals("Move Minimized Windows to Bottom Right", moveCornerLabel(CapsuleCorner.BottomRight))
    }

    @Test
    fun aFingerOnACapsuleHoldsTapsOrMovesBeforeTheLongPress() {
        val slop = 8f
        // Still within the slop, the slop itself included: the long press may yet come.
        assertEquals(CapsuleFinger.Holding, capsuleFinger(3f, -3f, slop, pressed = true, fingers = 1, consumed = false))
        assertEquals(CapsuleFinger.Holding, capsuleFinger(8f, 0f, slop, pressed = true, fingers = 1, consumed = false))
        // Lifted first: the capsule's tap, which shows its pane.
        assertEquals(CapsuleFinger.Tap, capsuleFinger(3f, 3f, slop, pressed = false, fingers = 0, consumed = false))
        // Past the slop in any direction: no long press; sideways, the row scrolls.
        assertEquals(CapsuleFinger.Moved, capsuleFinger(9f, 0f, slop, pressed = true, fingers = 1, consumed = false))
        assertEquals(CapsuleFinger.Moved, capsuleFinger(0f, -9f, slop, pressed = true, fingers = 1, consumed = false))
        assertEquals(CapsuleFinger.Moved, capsuleFinger(6f, 6f, slop, pressed = true, fingers = 1, consumed = false))
    }

    @Test
    fun anotherFingerOrATakenChangeEndsTheWaitForTheLongPress() {
        val slop = 8f
        assertEquals(CapsuleFinger.Taken, capsuleFinger(0f, 0f, slop, pressed = true, fingers = 2, consumed = false))
        // A scroll that began took the change.
        assertEquals(CapsuleFinger.Taken, capsuleFinger(0f, 0f, slop, pressed = true, fingers = 1, consumed = true))
        // The system's cancel comes as a lift already taken: it is no tap.
        assertEquals(CapsuleFinger.Taken, capsuleFinger(0f, 0f, slop, pressed = false, fingers = 0, consumed = true))
    }

    @Test
    fun aLiftedRowFollowsTheFingerAndDropsWhereItLifts() {
        assertEquals(LiftedFinger.Follow, liftedFinger(pressed = true, consumed = false))
        assertEquals(LiftedFinger.Follow, liftedFinger(pressed = true, consumed = true))
        assertEquals(LiftedFinger.Drop, liftedFinger(pressed = false, consumed = false))
        // The system's cancel: the row goes back, and nothing is saved.
        assertEquals(LiftedFinger.PutBack, liftedFinger(pressed = false, consumed = true))
    }

    /**
     * The corner a [row]-sized row at [shown] goes to when dragged by [dx], [dy] in a 411 by 700 box (16 at the sides,
     * 64 at the top), with a touch slop of 8.
     */
    private fun drop(shown: CapsuleCorner, dx: Float, dy: Float, row: Size = Size(250f, 48f)): CapsuleCorner? =
        dropCorner(shown, Offset(dx, dy), slop = 8f) { capsulePlace(it, row, Size(411f, 700f), side = 16f, top = 64f) }

    @Test
    fun aRowLetGoWhereItStoodSavesNothing() {
        // Nothing is written, so a user who never chose still follows the default.
        assertNull(drop(CapsuleCorner.BottomLeft, 0f, 0f))
        assertNull(drop(CapsuleCorner.BottomLeft, 5f, -5f))
        assertNull(drop(CapsuleCorner.TopRight, -20f, 30f))
    }

    @Test
    fun aRowGoesToTheNearestPlaceOnceItIsPastHalfway() {
        // Left and right places are 129 apart: past 64.5 the right one is nearer, wherever the finger held the row.
        assertNull(drop(CapsuleCorner.BottomLeft, 60f, 0f))
        assertEquals(CapsuleCorner.BottomRight, drop(CapsuleCorner.BottomLeft, 70f, 0f))
        // Bottom and top places are 572 apart: straight up past 286 is the top-left place, not the top-right one.
        assertNull(drop(CapsuleCorner.BottomLeft, 0f, -280f))
        assertEquals(CapsuleCorner.TopLeft, drop(CapsuleCorner.BottomLeft, 0f, -300f))
        // A long diagonal drag: the opposite corner.
        assertEquals(CapsuleCorner.TopRight, drop(CapsuleCorner.BottomLeft, 200f, -600f))
        assertEquals(CapsuleCorner.BottomLeft, drop(CapsuleCorner.TopRight, -200f, 600f))
    }

    @Test
    fun aTieKeepsTheShownCorner() {
        assertNull(drop(CapsuleCorner.BottomLeft, 64.5f, 0f))
    }

    @Test
    fun aRowAsWideAsTheBoxCannotMoveSideways() {
        // 379 fills the box between its sides; 400 is wider still: left and right are one place.
        for (width in listOf(379f, 400f)) {
            assertNull(drop(CapsuleCorner.BottomLeft, 200f, 0f, Size(width, 48f)))
            assertNull(drop(CapsuleCorner.BottomLeft, -200f, 0f, Size(width, 48f)))
            assertNull(drop(CapsuleCorner.BottomRight, -200f, 0f, Size(width, 48f)))
            assertEquals(CapsuleCorner.TopLeft, drop(CapsuleCorner.BottomLeft, 200f, -600f, Size(width, 48f)))
            // Up from the right: still the right, which is the same place, not the left.
            assertEquals(CapsuleCorner.TopRight, drop(CapsuleCorner.BottomRight, -200f, -600f, Size(width, 48f)))
        }
    }

    @Test
    fun aRowLetGoWithinTheTouchSlopSavesNothing() {
        // A 364 wide row: its left and right places are 15 apart, nearer than twice the slop.
        val row = Size(364f, 48f)
        assertNull(drop(CapsuleCorner.BottomLeft, 8f, 0f, row))
        assertEquals(CapsuleCorner.BottomRight, drop(CapsuleCorner.BottomLeft, 9f, 0f, row))
    }
}
