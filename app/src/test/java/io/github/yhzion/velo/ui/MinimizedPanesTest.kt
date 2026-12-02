package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI regression coverage for [MinimizedPanes] driven by real [capsules] (#460):
 * - Live status transitions on a minimized Claude capsule isolated from the visible shell, preserving unread receipts until restore
 * - Program, shell, unidentified/missing fallback, and multi-pane "+N" isolation
 * - Corner placement (including RTL and top clearance), tap restore, long-press drag, and TalkBack speech checks
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class MinimizedPanesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val insets = CapsuleInsets(side = 16.dp, top = 64.dp)
    private val session = "session:main"
    private val tabId = "window:work"
    private val shellBlock = "block:shell"
    private val claudeBlock = "block:claude"
    private val zshBlock = "block:zsh"
    private val unknownBlock = "block:unknown"
    private val shellAddr = PaneAddress(session, tabId, shellBlock)
    private val claudeAddr = PaneAddress(session, tabId, claudeBlock)
    private val t1 = "2026-12-02T09:00:00.000001Z"
    private val t2 = "2026-12-02T09:00:01.000001Z"
    private val t3 = "2026-12-02T09:00:02.000001Z"

    private fun tabState(
        blocks: Map<String, BlockInfo>,
        layers: List<List<String>>,
        floating: List<FloatingLayer> = emptyList(),
    ): Pair<UiState, WindowInfo> {
        val window = WindowInfo(
            id = tabId,
            label = "dev",
            layout = LayoutNode(block = shellBlock),
            minimized = layers.any { it.isNotEmpty() },
            floating = floating,
            minimizedBlocks = layers.flatten(),
            minimizedLayers = layers,
        )
        return UiState(
            status = "connected",
            session = session,
            window = tabId,
            focused = shellBlock,
            windows = listOf(window),
            blocks = blocks,
        ) to window
    }

    @Test
    fun realCapsuleRendersStatusTransitionsWithoutMixingShellOrMarkingRead() {
        val readState = ActivityReadState()
        val owner = Any()
        // Claude runs inside node: only reports/icon identify it as Claude Code.
        val baseClaude = BlockInfo(title = "Review #460", icon = "claude", program = "node")
        val initialBlocks = mapOf(
            shellBlock to BlockInfo(title = "alice@host:~", program = "/bin/zsh"),
            claudeBlock to baseClaude,
        )
        var pair by mutableStateOf(tabState(initialBlocks, layers = listOf(listOf(claudeBlock))))
        var connected by mutableStateOf(true)
        val shown = mutableListOf<Capsule>()

        // Visible shell is shown on screen; minimized Claude is excluded from keyboardPaneBlocks.
        assertEquals(listOf(shellBlock), keyboardPaneBlocks(pair.second))
        readState.show(owner, mapOf(shellAddr to initialBlocks[shellBlock]))
        // Visible shell error/agent must never leak onto minimized Claude's capsule.
        readState.update(shellAddr, mapOf("sh" to SeenReport("error", t1, agent = "codex")))

        // WorkingDots animates continuously; step the virtual frame clock explicitly.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                Box(Modifier.fillMaxSize()) {
                    val (state, window) = pair
                    MinimizedPanes(
                        capsules = capsules(state, window, readState, connected),
                        enabled = connected,
                        onShow = { shown += it },
                        corner = CapsuleCorner.BottomLeft,
                        onMoveTo = {},
                        haptics = false,
                        insets = insets,
                        modifier = Modifier.align(CapsuleCorner.BottomLeft.alignment()),
                    )
                }
            }
        }

        val tag = "minimized-capsule-$claudeBlock"
        fun settle() {
            compose.runOnIdle {}
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle {}
        }
        fun exists(suffix: String) = compose.onNodeWithTag("$tag$suffix", useUnmergedTree = true).assertExists()
        fun absent(suffix: String) = compose.onNodeWithTag("$tag$suffix", useUnmergedTree = true).assertDoesNotExist()
        fun desc() = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()

        // 1. Idle Claude capsule: Claude logo tile (not terminal letter), no badges/marks.
        settle()
        exists("-tile-logo")
        absent("-tile-letter")
        absent("-tile-pie")
        absent("-tile-badge")
        absent("-working")
        absent("-attention")
        absent("-offline")
        assertEquals("Show Review #460, Claude Code", desc())

        // 2. Working (no progress) -> working dots appear.
        pair = tabState(initialBlocks + (claudeBlock to baseClaude.copy(activity = "working")), listOf(listOf(claudeBlock)))
        readState.update(claudeAddr, mapOf("turn" to SeenReport("working", t1, agent = "claude")))
        settle()
        exists("-tile-logo")
        exists("-working")
        absent("-tile-pie")
        absent("-tile-badge")
        assertEquals("Show Review #460, Claude Code, Working", desc())

        // 3. Working with progress (45%) -> pie replaces logo and working dots.
        pair = tabState(initialBlocks + (claudeBlock to baseClaude.copy(activity = "working", progress = 45)), listOf(listOf(claudeBlock)))
        settle()
        exists("-tile-pie")
        absent("-tile-logo")
        absent("-working")
        assertEquals("Show Review #460, Claude Code, Working, 45%", desc())

        // 4. Permission approval arrives while minimized -> logo returns, unread dot and attention mark appear.
        pair = tabState(
            initialBlocks + (claudeBlock to baseClaude.copy(activity = "blocked", kind = "permission", progress = 45)),
            listOf(listOf(claudeBlock)),
        )
        readState.update(claudeAddr, mapOf("turn" to SeenReport("blocked", t2, kind = "permission", agent = "claude")))
        settle()
        exists("-tile-logo")
        exists("-tile-badge")
        exists("-attention")
        absent("-tile-pie")
        absent("-working")
        assertEquals("Show Review #460, Claude Code, Unread, Waiting for approval", desc())

        // Rendering the capsule must NOT mark the permission report read.
        assertEquals(
            TabIndicator.Permission,
            readState.activity(pair.second.paneRow(pair.first, session, claudeBlock), connected = true).badge,
        )

        // 5. Error -> failed dot on tile, no attention dot.
        pair = tabState(initialBlocks + (claudeBlock to baseClaude.copy(activity = "error")), listOf(listOf(claudeBlock)))
        readState.update(claudeAddr, mapOf("turn" to SeenReport("error", t3, agent = "claude")))
        settle()
        exists("-tile-badge")
        absent("-attention")
        assertEquals("Show Review #460, Claude Code, Unread, Error", desc())

        // 6. Done -> unread dot on tile, no trailing mark.
        pair = tabState(initialBlocks + (claudeBlock to baseClaude.copy(activity = "done")), listOf(listOf(claudeBlock)))
        readState.update(claudeAddr, mapOf("done" to SeenReport("done", t3, agent = "claude")))
        settle()
        exists("-tile-badge")
        absent("-working")
        absent("-attention")
        assertEquals("Show Review #460, Claude Code, Unread, Completed", desc())

        // 7. Offline -> offline mark shown, badge cleared, tap ignored.
        connected = false
        settle()
        exists("-offline")
        absent("-tile-badge")
        assertEquals("Show Review #460, Claude Code, Disconnected", desc())
        compose.onNodeWithTag(tag).performClick()
        settle()
        assertTrue("Offline capsule must ignore taps", shown.isEmpty())

        // 8. Reconnect and tap to restore -> invokes onShow; once restored and shown on screen, receipt clears badge.
        connected = true
        settle()
        compose.onNodeWithTag(tag).performClick()
        settle()
        assertEquals(listOf(claudeBlock), shown.map { it.block })
        val restoredBlocks = initialBlocks + (claudeBlock to baseClaude.copy(activity = "done"))
        val (restoredState, restoredWindow) = tabState(restoredBlocks, layers = emptyList(), floating = listOf(FloatingLayer(claudeBlock)))
        assertTrue(claudeBlock in keyboardPaneBlocks(restoredWindow))
        readState.show(owner, keyboardPaneBlocks(restoredWindow).associate { PaneAddress(session, tabId, it) to restoredState.blocks[it] })
        assertNull(readState.activity(restoredWindow.paneRow(restoredState, session, claudeBlock), connected = true).badge)
    }

    @Test
    fun programShellUnidentifiedMissingAndMultiPaneCapsulesIsolateIconsAndStatuses() {
        val readState = ActivityReadState()
        val extraBlock = "block:extra"
        val missingBlock = "block:missing"
        val blocks = mapOf(
            shellBlock to BlockInfo(title = "main", program = "/bin/zsh"),
            // Multi-pane layer: Claude first (unread permission), extra pane second (error/codex).
            claudeBlock to BlockInfo(title = "Plan", icon = "claude", program = "node", activity = "blocked", kind = "permission"),
            extraBlock to BlockInfo(title = "broken", program = "codex", activity = "error"),
            // Single zsh shell pane: idle.
            zshBlock to BlockInfo(title = "shell", titleIsLabel = true, program = "/bin/zsh"),
            // Unidentified pane: no program/icon -> Terminal letter ">_"; missingBlock absent from blocks.
            unknownBlock to BlockInfo(title = "Block 9ac42573", titleIsLabel = true),
        )
        readState.update(claudeAddr, mapOf("p" to SeenReport("blocked", t1, kind = "permission", agent = "claude")))
        readState.update(PaneAddress(session, tabId, extraBlock), mapOf("e" to SeenReport("error", t2, agent = "codex")))

        val (state, window) = tabState(
            blocks,
            layers = listOf(listOf(claudeBlock, extraBlock), listOf(zshBlock), listOf(unknownBlock), listOf(missingBlock)),
        )
        val shown = mutableListOf<Capsule>()

        compose.setContent {
            VeloTheme(UiSize.Medium) {
                Box(Modifier.fillMaxSize()) {
                    MinimizedPanes(
                        capsules = capsules(state, window, readState, connected = true),
                        enabled = true,
                        onShow = { shown += it },
                        corner = CapsuleCorner.BottomLeft,
                        onMoveTo = {},
                        haptics = false,
                        insets = insets,
                        modifier = Modifier.align(CapsuleCorner.BottomLeft.alignment()),
                    )
                }
            }
        }
        compose.waitForIdle()

        // Multi-pane Claude capsule: "+1" count, Claude logo, permission badge & attention dot (not extraBlock's error).
        val claudeTag = "minimized-capsule-$claudeBlock"
        assertEquals(
            "Plan +1",
            compose.onNodeWithTag("$claudeTag-title", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString(""),
        )
        assertEquals(
            "Show Plan +1, Claude Code, Unread, Waiting for approval",
            compose.onNodeWithTag(claudeTag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
        )
        compose.onNodeWithTag("$claudeTag-tile-logo", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("$claudeTag-tile-badge", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("$claudeTag-attention", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("$claudeTag-tile-layer-2", useUnmergedTree = true).assertDoesNotExist()

        // Zsh capsule: zsh logo tile, no badge/attention leaked from Claude or extraBlock.
        val zshTag = "minimized-capsule-$zshBlock"
        assertEquals("Show zsh", compose.onNodeWithTag(zshTag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        compose.onNodeWithTag("$zshTag-tile-logo", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("$zshTag-tile-letter", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("$zshTag-tile-badge", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("$zshTag-attention", useUnmergedTree = true).assertDoesNotExist()

        // Unidentified and missing-block capsules: Terminal letter ">_", no logo/badge.
        for (block in listOf(unknownBlock, missingBlock)) {
            val fallbackTag = "minimized-capsule-$block"
            assertEquals("Show Terminal", compose.onNodeWithTag(fallbackTag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
            compose.onNodeWithTag("$fallbackTag-tile-letter", useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("$fallbackTag-tile-logo", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("$fallbackTag-tile-badge", useUnmergedTree = true).assertDoesNotExist()
        }

        // Tapping multi-pane capsule restores the layer by its first block.
        compose.onNodeWithTag(claudeTag).performClick()
        assertEquals(listOf(claudeBlock), shown.map { it.block })
        assertEquals(listOf(1), shown.map { it.others })
    }

    @Test
    fun cornerPlacementLongPressDragAndAccessibilityPreserveBehaviorWithoutDoubleSpeech() {
        var corner by mutableStateOf(CapsuleCorner.BottomLeft)
        var direction by mutableStateOf(LayoutDirection.Ltr)
        val movedTo = mutableListOf<CapsuleCorner>()
        val shown = mutableListOf<Capsule>()
        val readState = ActivityReadState()
        val workingBlock = "block:work"
        val blocks = mapOf(
            shellBlock to BlockInfo(program = "/bin/zsh"),
            claudeBlock to BlockInfo(title = "Review #460", icon = "claude", program = "node", activity = "blocked", kind = "permission"),
            workingBlock to BlockInfo(title = "Claude Code", icon = "claude", program = "node", activity = "working", progress = 45),
        )
        readState.update(claudeAddr, mapOf("p" to SeenReport("blocked", t1, kind = "permission", agent = "claude")))
        val (state, window) = tabState(blocks, layers = listOf(listOf(claudeBlock, "block:other"), listOf(workingBlock)))
        val built = capsules(state, window, readState, connected = true)
        val claudeTag = "minimized-capsule-$claudeBlock"
        lateinit var view: View

        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.fillMaxSize()) {
                        MinimizedPanes(
                            capsules = built,
                            enabled = true,
                            onShow = { shown += it },
                            corner = corner,
                            onMoveTo = { movedTo += it },
                            haptics = false,
                            insets = insets,
                            modifier = Modifier.align(corner.alignment()),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        // Corner placement: BottomLeft stays at the visual left even in RTL (the two capsules flip order inside the row).
        val bottomLeft = compose.onNodeWithTag(claudeTag).getBoundsInRoot()
        assertEquals(16f, bottomLeft.left.value, 1f)
        assertTrue("Expected near bottom, got $bottomLeft", bottomLeft.top > 700.dp)
        direction = LayoutDirection.Rtl
        compose.waitForIdle()
        assertEquals(0f, compose.onNodeWithTag("minimized-panes").getBoundsInRoot().left.value, 1f)
        assertEquals(16f, compose.onNodeWithTag("minimized-capsule-$workingBlock").getBoundsInRoot().left.value, 1f)
        direction = LayoutDirection.Ltr
        compose.waitForIdle()

        // Accessibility: traversal group, single non-duplicated speech per capsule, and custom corner move actions.
        val group = compose.onNodeWithTag("minimized-panes").fetchSemanticsNode()
        assertEquals(true, group.config.getOrNull(SemanticsProperties.IsTraversalGroup))
        assertEquals(listOf("Minimized panes"), group.config.getOrNull(SemanticsProperties.ContentDescription))
        for (block in listOf(claudeBlock, workingBlock)) {
            val node = compose.onNodeWithTag("minimized-capsule-$block").fetchSemanticsNode()
            val said = compose.runOnIdle { Speech.saidAt(view, node.id) }
            assertEquals("capsule $block: $said", 1, said.size)
            assertFalse("Double speech on $block: $said", Speech.saysTwice(said))
        }
        val actions = compose.onNodeWithTag(claudeTag).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(
            listOf(moveCornerLabel(CapsuleCorner.TopLeft), moveCornerLabel(CapsuleCorner.TopRight), moveCornerLabel(CapsuleCorner.BottomRight)),
            actions.map { it.label },
        )
        assertTrue(actions.first { it.label == moveCornerLabel(CapsuleCorner.TopRight) }.action())
        assertEquals(listOf(CapsuleCorner.TopRight), movedTo)

        // Move to TopRight visually and verify top clearance.
        corner = CapsuleCorner.TopRight
        compose.waitForIdle()
        assertEquals(64f, compose.onNodeWithTag(claudeTag).getBoundsInRoot().top.value, 1f)

        // Back to BottomLeft: long-press release in place stays put; long-press drag moves to TopRight without restoring.
        corner = CapsuleCorner.BottomLeft
        movedTo.clear()
        compose.waitForIdle()
        val node = compose.onNodeWithTag(claudeTag)
        node.performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
            up()
        }
        compose.waitForIdle()
        assertTrue(movedTo.isEmpty())
        assertTrue(shown.isEmpty())

        node.performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
            moveBy(Offset(250.dp.toPx(), -600.dp.toPx()))
            advanceEventTime(50L)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(CapsuleCorner.TopRight), movedTo)
        assertTrue("Long-press drag must not trigger restore tap", shown.isEmpty())
    }
}
