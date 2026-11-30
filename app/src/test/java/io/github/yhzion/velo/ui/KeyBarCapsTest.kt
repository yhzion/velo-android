package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.unit.DpRect
import io.github.yhzion.velo.ui.theme.KeyCapColors
import io.github.yhzion.velo.ui.theme.veloSizes
import org.junit.Assert.assertNotNull
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.InputMode
import io.github.yhzion.velo.ui.theme.VeloPalettes
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The key bar's caps (#142, #218) drawn: one width across the bar, the two-row grid on the upright bar phone (#380) and
 * one scrolling row when it lies on its side, the bar as wide as the pane column, TAB, ENTER, SHIFT and SPACE drawn as
 * icons, taps and holds sent as before, the armed modifier selected and a paused bar taking no tap. [KeyCapLookTest]
 * has the caps' look.
 */
@RunWith(RobolectricTestRunner::class)
// Native graphics: the labels measure as on a phone, which decides whether the caps fit.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarCapsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val keys = Settings.DEFAULT_KEY_BAR.split(',')
    private val sent = mutableListOf<Pair<String, Boolean>>()
    private var enabled by mutableStateOf(true)
    private lateinit var inputMode: InputModeManager

    /** The core's answer whether to take the grid, and the questions the bar asked it. */
    private val layouts = FakeKeyLayoutRules(groups = BoardKeyGroups)

    private fun show(width: Dp, armed: Set<String> = emptySet(), upright: Boolean = true, keys: List<String> = this.keys, grid: KeyGrid? = null) {
        compose.setContent {
            inputMode = LocalInputModeManager.current
            CompositionLocalProvider(LocalKeyLayoutRules provides layouts) {
                VeloTheme(UiSize.Medium) {
                    KeyBar(keys, armed, Modifier.width(width), enabled = enabled, upright = upright, grid = grid) { key, repeat -> sent += key to repeat }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun width(b: DpRect) = (b.right - b.left).value
    private fun height(b: DpRect) = (b.bottom - b.top).value

    // The tag is on the cap, inside the key that takes the taps.
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun key(name: String) = compose.onNodeWithTag(keyTestTag(name), useUnmergedTree = true).onParent()

    @Test fun theFoldedFold8BarHoldsEveryKeyAtOneWidth() {
        // WsClosedTerminal: the key bar is 390.5 wide.
        show(390.5.dp)
        val bar = bounds("key-bar")
        val caps = keys.map { bounds(keyTestTag(it)) }
        assertTrue("${caps.last().right} > ${bar.right}", caps.last().right <= bar.right)
        val widths = caps.map { it.right - it.left }
        for (w in widths) assertEquals(widths.first().value, w.value, 0.5f)
    }

    @Test fun oneRowIsAStripOf56WithTheCapsSixFromItsEdges() {
        show(390.5.dp)
        val bar = bounds("key-bar")
        val caps = keys.map { bounds(keyTestTag(it)) }
        // 6 + 44 + 6 (#218), to the pixel at 420 dpi.
        assertEquals(56f, height(bar), 1f)
        for (cap in caps) assertEquals(44f, height(cap), 0.5f)
        assertEquals(6f, caps.first().top.value - bar.top.value, 0.5f)
        assertEquals(6f, caps.first().left.value - bar.left.value, 0.5f)
        assertEquals(6f, bar.right.value - caps.last().right.value, 0.5f)
        // 6 between two caps.
        assertEquals(6f, caps[1].left.value - caps[0].right.value, 0.5f)
        // The first and the last key take the taps up to the strip's ends.
        assertEquals(bar.left.value, key(keys.first()).getBoundsInRoot().left.value, 0.5f)
        assertEquals(bar.right.value, key(keys.last()).getBoundsInRoot().right.value, 0.5f)
    }

    @Test fun theUprightBarPhoneBarTakesTheGridTheCoreChooses() {
        // The bar phone upright (393 wide): its pane column is 325, under nine caps of 36 (#218). The core takes the grid.
        layouts.grid = true
        show(325.dp, grid = UneditedKeyLayoutRules.halves(keys))
        // The bar asked with the one row, which does not fit an upright window.
        assertEquals(listOf(true to false), layouts.usesGridAsked.distinct())
        val bar = bounds("key-bar")
        val caps = keys.map { bounds(keyTestTag(it)) }
        // 6 + 44 + 6 + 44 + 6.
        assertEquals(106f, height(bar), 1f)
        for (cap in caps) assertEquals(width(caps.first()), width(cap), 0.5f)
        // Five in the first row, four under them, each under the cap above it.
        for (cap in caps.take(5)) assertEquals(caps.first().top.value, cap.top.value, 0.5f)
        for ((i, cap) in caps.drop(5).withIndex()) {
            assertEquals(caps.first().bottom.value + 6f, cap.top.value, 0.5f)
            assertEquals(caps[i].left.value, cap.left.value, 0.5f)
        }
        assertEquals(6f, bar.right.value - caps[4].right.value, 0.5f)
        assertEquals(6f, bar.bottom.value - caps.last().bottom.value, 0.5f)
        // Nothing to scroll: the strip ends where the column does.
        assertEquals(325f, width(bar), 0.5f)
    }

    @Test fun whereTheCoreKeepsOneRowTheGridIsNotDrawn() {
        // The same bar given a grid, with the core's answer the one row: it scrolls in one row, as on a window lying down.
        layouts.grid = false
        show(325.dp, grid = UneditedKeyLayoutRules.halves(keys))
        assertEquals(56f, height(bounds("key-bar")), 1f)
    }

    @Test fun aBarGivenNoGridNeverAsksAndKeepsOneRow() {
        // The Keyboard settings' one-row preview.
        layouts.grid = true
        show(325.dp)
        assertEquals(56f, height(bounds("key-bar")), 1f)
        assertTrue("${layouts.usesGridAsked}", layouts.usesGridAsked.isEmpty())
    }

    @Test fun anEmptyCellTakesItsRoomAndNoTapAndTheKeyBesideItDoesNotGrow() {
        // WsClosedKeyBar's grid: Up over Down, the sixth cell of row 1 empty.
        val grid = KeyGrid(6, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))
        layouts.grid = true
        show(405.dp, grid = grid)
        val bar = bounds("key-bar")
        val cells = grid.cells.filterNotNull().associateWith { bounds(keyTestTag(it)) }
        for (cap in cells.values) assertEquals(width(cells.getValue("Esc")), width(cap), 0.5f)
        // Up stands over Down, and the empty cell keeps the column over Right: Right ends six from the strip's end.
        assertEquals(cells.getValue("Down").left.value, cells.getValue("Up").left.value, 0.5f)
        assertEquals(6f, bar.right.value - cells.getValue("Right").right.value, 0.5f)
        // Up takes the taps to half the gap after it, as any key in the middle of a row, not over the empty cell.
        assertEquals(cells.getValue("Up").right.value + 3f, key("Up").getBoundsInRoot().right.value, 0.5f)
        // Nothing in the empty cell: no key a screen reader can reach, and a tap there sends nothing.
        val keysDrawn = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(11, keysDrawn.size)
        val emptyX = (cells.getValue("Up").right.value + 6f + width(cells.getValue("Right")) / 2) - bar.left.value
        val emptyY = (cells.getValue("Up").top.value + 22f) - bar.top.value
        val density = compose.density.density
        for (node in keysDrawn) assertTrue("${node.boundsInRoot}", !node.boundsInRoot.contains(
            androidx.compose.ui.geometry.Offset((bar.left.value + emptyX) * density, (bar.top.value + emptyY) * density)))
        compose.onNodeWithTag("key-bar").performTouchInput { click(androidx.compose.ui.geometry.Offset(emptyX * density, emptyY * density)) }
        compose.waitForIdle()
        assertTrue("$sent", sent.isEmpty())
    }

    @Test fun aGridWiderThanTheBarScrollsBothRowsAsOneBlock() {
        // WsBarKeyBarScroll: more columns of the least caps than the bar phone's 325 holds.
        val grid = KeyGrid(8, listOf("Esc", "Ctrl", "Alt", "Home", "PgUp", "Backspace", "Up", "Delete",
            "/", "Tab", "Shift", "End", "PgDn", "Left", "Down", "Right"))
        layouts.grid = true
        show(325.dp, grid = grid)
        val bar = bounds("key-bar")
        assertEquals(106f, height(bar), 1f)
        // Where each cap lies, past the bar's end too (its bounds in the root are cut there).
        fun left(key: String) = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x / compose.density.density
        fun lefts() = grid.cells.filterNotNull().associateWith(::left)
        val before = lefts()
        // Each cap at the least width, or the widest legend's: wider together than the bar.
        val esc = bounds(keyTestTag("Esc"))
        assertTrue("${width(esc)}", width(esc) >= 36f - 0.5f)
        assertTrue("${before.getValue("Right")}", before.getValue("Right") + width(esc) > bar.right.value)
        // One swipe moves both rows by the same amount: the columns stay aligned.
        compose.onNodeWithTag("key-bar").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val after = lefts()
        val moved = before.getValue("Esc") - after.getValue("Esc")
        assertTrue("moved $moved", moved > 10f)
        for (k in grid.cells.filterNotNull()) assertEquals(k, moved, before.getValue(k) - after.getValue(k), 0.5f)
        assertEquals(after.getValue("Up"), after.getValue("Down"), 0.5f)
    }

    @Test fun aGridWithNoKeyLeftKeepsTheOneRow() {
        // The two-row editor can take every key out of the grid (its saved form is ";"): the bar does not go empty.
        layouts.grid = true
        show(325.dp, grid = KeyGrid.Empty)
        assertEquals(56f, height(bounds("key-bar")), 1f)
        for (k in keys) compose.onNodeWithTag(keyTestTag(k), useUnmergedTree = true).assertExists()
    }

    @Test fun inTheGridAHoldRepeatsAnArmedModifierIsSelectedAndAPausedBarTakesNoTap() {
        layouts.grid = true
        show(325.dp, armed = setOf("Ctrl"), grid = UneditedKeyLayoutRules.halves(keys))
        assertEquals(106f, height(bounds("key-bar")), 1f)
        key("Ctrl").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        // Down is in row 2.
        compose.mainClock.autoAdvance = false
        key("Down").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        key("Down").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("Down" to false, sent.first())
        assertTrue("$sent", sent.size > 2 && sent.drop(1).all { it == ("Down" to true) })
        sent.clear()
        enabled = false
        compose.waitForIdle()
        key("Esc").performClick()
        key("Backspace").performClick()
        compose.waitForIdle()
        assertTrue("$sent", sent.isEmpty())
    }

    @Test fun theBarTellsItsWidthEachTimeItShowsTheGridAndOnlyThen() {
        val widths = mutableListOf<Float>()
        var barWidth by mutableStateOf(325.dp)
        layouts.grid = true
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides layouts) {
                VeloTheme(UiSize.Medium) {
                    KeyBar(keys, emptySet(), Modifier.width(barWidth), enabled = enabled, upright = true, grid = UneditedKeyLayoutRules.halves(keys),
                        onTwoRows = { widths += it }) { _, _ -> }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, widths.size)
        assertEquals(325f, widths.single(), 0.5f)
        // Drawn again at the same width: nothing more to tell.
        enabled = false
        compose.waitForIdle()
        assertEquals(1, widths.size)
        barWidth = 340.dp
        compose.waitForIdle()
        assertEquals(listOf(325f, 340f), widths.map { Math.round(it).toFloat() })
        // The core keeps one row: the grid is not shown, and nothing is told.
        layouts.grid = false
        barWidth = 341.dp
        compose.waitForIdle()
        assertEquals(2, widths.size)
    }

    @Test fun inCompactStyleTheBarKeepsAGapToTheKeyboardUnderIt() {
        // The workspace's outer margin in Compact style is 4 pixels; under the key bar it is made up to gapCompact, 3.4 at Medium.
        val outer = (4 / compose.density.density).dp
        val gapCompact = veloSizes(UiSize.Medium).gapCompact
        assertEquals(3.4f, gapCompact.value, 0.01f)
        val clearance = keyBarClearance(compact = true, outer = outer, gapCompact = gapCompact)
        compose.setContent {
            BoardTheme {
                Column(Modifier.width(325.dp).testTag("column")) {
                    KeyBar(keys, emptySet(), keyBarSlot(4.dp, clearance), upright = true) { _, _ -> }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(gapCompact.value, (bounds("column").bottom - bounds("key-bar").bottom).value + outer.value, 0.5f)
        // The other style's margin is a whole gap already, and nothing is added.
        assertEquals(0.dp, keyBarClearance(compact = false, outer = 6.8.dp, gapCompact = gapCompact))
    }

    @Test fun theBarPhoneBarOnItsSideScrollsInOneRow() {
        show(325.dp, upright = false)
        val bar = bounds("key-bar")
        val caps = keys.map { bounds(keyTestTag(it)) }
        assertEquals(56f, height(bar), 1f)
        // Every cap at the widest need, wider together than the bar. The bounds are cut at the bar's end:
        // the caps that show whole are of one width, and the last lies beyond the end, out of sight.
        val whole = caps.filter { it.right > it.left && it.right < bar.right }
        assertTrue("$whole", whole.size in 2 until keys.size)
        for (cap in whole) assertEquals(caps.first().top.value, cap.top.value, 0.5f)
        for (cap in whole) assertEquals(width(caps.first()), width(cap), 0.5f)
        assertTrue("${width(caps.first())}", width(caps.first()) >= 36f - 0.5f)
        assertEquals(0f, width(caps.last()), 0.01f)
    }

    @Test fun theBarIsAsWideAsThePaneColumn() {
        // The unfolded Fold8 upright: a pane column of 753, wider than the old 560 the bar stopped at.
        compose.setContent {
            BoardTheme {
                Column(Modifier.width(753.dp).testTag("column")) {
                    KeyBar(keys, emptySet(), keyBarSlot(8.dp), upright = true) { _, _ -> }
                }
            }
        }
        compose.waitForIdle()
        val column = bounds("column")
        val bar = bounds("key-bar")
        assertEquals(column.left.value, bar.left.value, 0.5f)
        assertEquals(column.right.value, bar.right.value, 0.5f)
        val caps = keys.map { bounds(keyTestTag(it)) }
        for (cap in caps) assertEquals(width(caps.first()), width(cap), 0.5f)
        assertEquals(6f, bar.right.value - caps.last().right.value, 0.5f)
    }

    @Test fun tabEnterShiftAndSpaceAreDrawnAsIconsAndSaidInWords() {
        val drawn = listOf("Tab", "Enter", "Shift", "Space")
        for (key in drawn) assertNotNull(key, keyIcon(key))
        // Drawn at 18 at Medium, as the Caps board draws them on a key. ALT stays a word: its ink is wider than an icon's box.
        val icon = veloSizes(UiSize.Medium).keyIcon.value
        assertEquals(18f, icon, 0.01f)
        show(560.dp, keys = drawn + "Alt")
        for (key in drawn) key(key).assertContentDescriptionEquals(key)
        fun ink(key: String): Float {
            val pixels = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true).captureToImage().toPixelMap()
            val legend = (if (key in StickyKeys) KeyCapColors.modifier else KeyCapColors.base).legend
            // The legend's own colour, which no part of the cap under it comes near.
            fun inked(x: Int, y: Int) = pixels[x, y].let { kotlin.math.abs(it.red - legend.red) + kotlin.math.abs(it.green - legend.green) + kotlin.math.abs(it.blue - legend.blue) < 0.2f }
            val xs = (pixels.height / 4 until pixels.height * 3 / 4).flatMap { y -> (0 until pixels.width).filter { inked(it, y) } }
            return if (xs.isEmpty()) 0f else (xs.max() - xs.min() + 1) / compose.density.density
        }
        for (key in drawn) assertTrue("$key inks ${ink(key)} of $icon", ink(key) in 1f..icon + 0.5f)
        assertTrue("ALT inks ${ink("Alt")}", ink("Alt") > icon + 0.5f)
    }

    @Test fun shiftTabDeletePasteAndThePagesAreDrawnAsIconsAndSaidInWords() {
        val drawn = listOf("BackTab", "Delete", "PgUp", "PgDn", "Paste")
        show(560.dp, keys = drawn + "Esc")
        for ((key, said) in drawn.zip(listOf("Shift Tab", "Delete", "Page Up", "Page Down", "Paste"))) {
            key(key).assertContentDescriptionEquals(said)
            compose.onNode(hasTestTag(KeyIconTag) and hasAnyAncestor(hasTestTag(keyTestTag(key))), useUnmergedTree = true).assertExists()
        }
        // ESC stays a word.
        compose.onNode(hasTestTag(KeyIconTag) and hasAnyAncestor(hasTestTag(keyTestTag("Esc"))), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun aHeldDeleteRepeatsAndAHeldPasteDoesNot() {
        show(560.dp, keys = listOf("Delete", "Paste"))
        compose.mainClock.autoAdvance = false
        for (key in listOf("Delete", "Paste")) {
            key(key).performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(1_000)
            key(key).performTouchInput { up() }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("Delete" to false, sent.first())
        assertTrue("$sent", sent.count { it == ("Delete" to true) } > 1)
        assertEquals(listOf("Paste" to false), sent.filter { it.first == "Paste" })
    }

    @Test fun aTapSendsTheKeyAndAHoldRepeatsIt() {
        show(560.dp)
        key("Esc").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Esc" to false), sent)
        sent.clear()
        compose.mainClock.autoAdvance = false
        key("Left").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        key("Left").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("Left" to false, sent.first())
        assertTrue("$sent", sent.size > 2 && sent.drop(1).all { it == ("Left" to true) })
    }

    @Test fun anArmedModifierIsSelectedAndAPausedBarTakesNoTap() {
        show(560.dp, armed = setOf("Ctrl"))
        key("Ctrl").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        enabled = false
        compose.waitForIdle()
        key("Esc").performClick()
        compose.waitForIdle()
        assertTrue("$sent", sent.isEmpty())
    }

    @Test fun theKeyWithTheKeyboardsFocusHasARingOfTheAccent() {
        show(560.dp)
        val accent = VeloPalettes.dark.chrome.accent
        // The ring runs outside the cap, in the room between two caps: the bar is searched, not the cap.
        fun ringed(): Boolean {
            val bar = compose.onNodeWithTag("key-bar").captureToImage().toPixelMap()
            return (0 until bar.height).any { y -> (0 until bar.width).any { x -> bar[x, y] == accent } }
        }
        assertTrue(!ringed())
        // A hardware keyboard's Tab moves the focus: the keys take it only out of touch mode.
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        key("Esc").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        assertTrue(ringed())
    }
}
