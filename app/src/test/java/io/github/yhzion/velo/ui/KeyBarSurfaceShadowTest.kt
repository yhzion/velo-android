package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The surface bar's shadow layer holds to the bar itself (#809): the same keys in the same order,
 * the same words, the same state descriptions (the armed key selected, the locked key `Locked`),
 * the same click to send, and the Arrows key heard as the stick hears it — the four arrows as its
 * actions. The shadow is what a screen reader and the hardware keyboard use while the faces are
 * drawn on the surface, so it must say exactly what the in-window bar says. The cells the shadow
 * lays its nodes at are fed here the way the hosted bar reports them ([KeyBarCells.placed]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarSurfaceShadowTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val keys = Settings.DEFAULT_KEY_BAR.split(',')
    private val cells = KeyBarCells()
    private val focus = ShadowFocus()
    private val layouts = FakeKeyLayoutRules(groups = BoardKeyGroups)

    /** The bar and its shadow, side by side: the shadow fed the keys' cells in the bar's own order. */
    private fun show(keys: List<String> = this.keys, grid: KeyGrid? = null, armed: Set<String> = emptySet(), locked: Set<String> = emptySet(), barCells: Boolean = false) {
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides layouts) {
                VeloTheme(UiSize.Medium) {
                    Row {
                        KeyBar(keys, armed, Modifier.width(390.5.dp), locked = locked, upright = true, grid = grid,
                            cellRects = if (barCells) cells else null) { _, _ -> }
                        if (!barCells) {
                            // The cells stand in a plain row of 92 px, one per key: their geometry is
                            // the hosted bar's to report, and this test holds the words, not the place.
                            val shown = grid?.cells?.filterNotNull() ?: keys
                            cells.placed(shown.associateWith { IntRect(92 * shown.indexOf(it), 0, 92 * shown.indexOf(it) + 90, 72) },
                                92 * shown.size, 72, false) { 0 }
                        }
                        KeyBarShadow(modifier = Modifier, cells = cells, armed = armed, locked = locked, enabled = true, spoken = ::spokenKeyName,
                            focus = focus, onSend = {})
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** The bar's own tag for [key] without its prefix, as a shadow node's tag spells it: `/` is `slash`. */
    private fun tagOf(key: String) = keyTestTag(key).removePrefix("key-")

    private fun bar(key: String) = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true).onParent()
    private fun shadow(key: String) = compose.onNodeWithTag(keyTestTag(key, "surface"), useUnmergedTree = true)
    private fun words(node: androidx.compose.ui.test.SemanticsNodeInteraction): String? =
        node.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.singleOrNull()
    private fun state(node: androidx.compose.ui.test.SemanticsNodeInteraction): String? =
        node.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
    private fun actions(node: androidx.compose.ui.test.SemanticsNodeInteraction) =
        node.fetchSemanticsNode().config[SemanticsActions.CustomActions]?.map { action -> action.label }.orEmpty()
    private fun selected(node: androidx.compose.ui.test.SemanticsNodeInteraction): Boolean? =
        node.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.Selected) { null }
    private fun role(node: androidx.compose.ui.test.SemanticsNodeInteraction): androidx.compose.ui.semantics.Role? =
        node.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.Role) { null }

    @Test fun theShadowSpeaksEachKeyAsTheBarDoes() {
        show()
        for (key in keys) {
            assertEquals("word of $key", words(bar(key)), words(shadow(key)))
            assertEquals("state of $key", state(bar(key)), state(shadow(key)))
            assertEquals("selected of $key", selected(bar(key)), selected(shadow(key)))
            assertNotNull("the shadow's $key sends", shadow(key).fetchSemanticsNode().config[SemanticsActions.OnClick])
            assertEquals("role of $key", role(bar(key)), role(shadow(key)))
        }
    }

    @Test fun theShadowSaysArmedAndLockedAsTheBarDoes() {
        show(armed = setOf("Ctrl"), locked = setOf("Esc"))
        assertTrue("the bar's Ctrl is selected", selected(bar("Ctrl")) == true)
        assertEquals("selected of Ctrl", selected(bar("Ctrl")), selected(shadow("Ctrl")))
        assertEquals("state of Esc", state(bar("Esc")), state(shadow("Esc")))
        assertEquals("Locked", state(shadow("Esc")))
    }

    @Test fun theShadowHasTheKeysInTheBarsOrder() {
        // The grid on the upright phone (WsClosedKeyBar): eleven keys, Up over Down, the sixth cell empty.
        val grid = KeyGrid(6, "Esc,Ctrl,Alt,Backspace,Up,,/,Tab,Enter,Left,Down,Right".split(',').map { it.ifEmpty { null } })
        layouts.grid = true
        show(grid = grid)
        val shown = grid.cells.filterNotNull()
        val barKeys = shown.map { it to compose.onNodeWithTag(keyTestTag(it), useUnmergedTree = true).getBoundsInRoot() }
            .sortedWith(compareBy({ it.second.top }, { it.second.left })).map { tagOf(it.first) }
        val surfaceNode = SemanticsMatcher("a shadow node") { node ->
            node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("surface-") == true
        }
        val shadowKeys = compose.onAllNodes(surfaceNode, useUnmergedTree = true).fetchSemanticsNodes()
            .map { node -> (node.config.getOrElseNullable(SemanticsProperties.TestTag) { null } ?: "").removePrefix("surface-") to node.boundsInRoot }
            .sortedWith(compareBy({ it.second.top }, { it.second.left })).map { it.first }
        assertEquals(barKeys, shadowKeys)
    }

    @Test fun theShadowsNodesAreComposedInTheBarsOwnOrderWithoutSortingThem() {
        // The bar's own order, not the hash order of a map: the screen reader's child order and the
        // hardware keyboard's Tab order follow the order the shadow composes its nodes in (#809). The
        // bar itself reports the cells, and the node order is read as composed, so a HashMap that
        // reorders them — the bar's LinkedHashMap being the fix — fails here where the sorted
        // comparison above cannot.
        val grid = KeyGrid(6, "Esc,Ctrl,Alt,Backspace,Up,,/,Tab,Enter,Left,Down,Right".split(',').map { it.ifEmpty { null } })
        layouts.grid = true
        show(grid = grid, barCells = true)
        val composed = compose.onAllNodes(SemanticsMatcher("a shadow node") { node ->
            node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("surface-") == true
        }, useUnmergedTree = true).fetchSemanticsNodes()
            .map { node -> (node.config.getOrElseNullable(SemanticsProperties.TestTag) { null } ?: "").removePrefix("surface-") }
        assertEquals(grid.cells.filterNotNull().map { tagOf(it) }, composed)
    }

    @Test fun theShadowsRingLeavesWithTheFocus() {
        // A focus that leaves the bar drops the ring (#809, P2-3): Tab away or a tap in the pane
        // clears the node's focus, and the shadow's onFocusChanged must clear the ring with it.
        lateinit var focusManager: FocusManager
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides layouts) {
                VeloTheme(UiSize.Medium) {
                    focusManager = LocalFocusManager.current
                    Row {
                        val shown = keys
                        cells.placed(shown.associateWith { IntRect(92 * shown.indexOf(it), 0, 92 * shown.indexOf(it) + 90, 72) },
                            92 * shown.size, 72, false) { 0 }
                        KeyBarShadow(modifier = Modifier, cells = cells, armed = emptySet(), locked = emptySet(), enabled = true,
                            spoken = ::spokenKeyName, focus = focus, onSend = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(keyTestTag("Backspace", "surface"), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        assertEquals("the focus lands on Backspace", "Backspace", focus.key)
        assertTrue("the ring is drawn on Backspace", ringOnBackspace())
        compose.runOnIdle { focusManager.clearFocus() }
        compose.waitForIdle()
        assertTrue("the focus left the bar", focus.key == null)
        assertTrue("the ring is gone once the focus left", !ringOnBackspace())
    }

    /** Whether a border of the accent stands around Backspace's shadow node: the ring, drawn in the window. */
    private fun ringOnBackspace(): Boolean {
        val image = compose.onNodeWithTag(keyTestTag("Backspace", "surface"), useUnmergedTree = true).captureToImage().toPixelMap()
        val accent = VeloPalettes.dark.chrome.accent
        return (0 until image.height).any { y -> (0 until image.width).any { x -> image[x, y] == accent } }
    }

    @Test fun theShadowHearsTheArrowsKeyAsTheStickIsHeard() {
        // A bar without its own arrow keys: the Arrows key takes their place (#669), the four arrows
        // heard as its actions.
        val grid = KeyGrid(6, "Esc,Ctrl,Alt,Backspace,Arrows,,Tab,Enter,,,,".split(',').map { it.ifEmpty { null } })
        layouts.grid = true
        show(grid = grid)
        val stick = bar(ArrowsKey)
        val shadowArrows = shadow(ArrowsKey)
        assertEquals(words(stick), words(shadowArrows))
        assertEquals(ArrowKeys.map { spokenKeyName(it) }, actions(shadowArrows))
        assertEquals(ArrowKeys.map { spokenKeyName(it) }, actions(stick))
    }

    @Test fun theShadowSitsInTheSlotsRoomWhenTheBarIsWiderThanIt() {
        // A bar wider than its slot — a one-row layout of many keys, a Large UI size, a larger
        // system font — reports the whole scroll content's width as its size. Laid out at that
        // width inside the slot's fixed constraints, the shadow was coerced and centred: every node
        // shifted left by half the difference while the hosted caps move only by the scroll, so
        // touch exploration read a node for another key's cap than the one under the finger (#809,
        // round 3's P2-B). The shadow lays out at the slot's room, so every node's bounds are its
        // own cap's — clipped at the room's edge exactly where the strip clips the cap, and a cell
        // wholly past the room exposing none of it.
        val wide = listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "/", "Tab", "Enter", "Left", "Down", "Right", "Home")
        cells.placed(wide.associateWith { IntRect(92 * wide.indexOf(it), 0, 92 * wide.indexOf(it) + 90, 72) },
            92 * wide.size, 72, false) { 0 }
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                // The slot: 300 dp, narrower than the cells' 1104 px total, as a scrolling bar's is.
                Box(Modifier.width(300.dp).height(80.dp)) {
                    KeyBarShadow(modifier = Modifier.fillMaxSize(), cells = cells, armed = emptySet(),
                        locked = emptySet(), enabled = true, spoken = ::spokenKeyName, focus = focus, onSend = {})
                }
            }
        }
        compose.waitForIdle()
        val slotWidth = with(compose.density) { 300.dp.roundToPx() }
        val byTag = wide.associate { tagOf(it) to it }
        val nodes = compose.onAllNodes(SemanticsMatcher("a shadow node") { node ->
            node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("surface-") == true
        }, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("a node per cell", wide.size, nodes.size)
        for (node in nodes) {
            val key = byTag.getValue(node.config[SemanticsProperties.TestTag]!!.removePrefix("surface-"))
            val rect = cells.cells().getValue(key)
            val bounds = node.boundsInRoot
            if (rect.left >= slotWidth) {
                assertTrue(
                    "the node of $key, scrolled past the slot's room, exposes none of the room ($bounds)",
                    bounds.width <= 0 || bounds.left >= slotWidth,
                )
            } else {
                // The room's edge clips a cell that straddles it, to the part of the cap the strip
                // shows too.
                assertEquals(
                    "the node of $key sits at its cap's cell",
                    IntRect(rect.left, rect.top, minOf(rect.right, slotWidth), rect.bottom),
                    IntRect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt()),
                )
            }
        }
    }
}
