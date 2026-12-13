package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import android.app.Application
import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.LiveSpeech
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * Settings › Keyboard edits the two-row grid where it shows it (#383): the preview at the width of the last two-row
 * screen with its edge line, the empty cells, a long press that lifts a key and a drop that swaps it, moves it to an
 * empty cell or the extra column, or removes it, a key placed from the list, the grid kept on its own from its first
 * edit and Split one row again, and what a screen reader finds and hears, also after its Remove (#393). Every cell and
 * every grid comes from the rules ([FakeKeyLayoutRules] gives the answers the test chose); these check what the page
 * asks them and does with them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class KeyGridEditorTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val live = LiveSpeech(compose)
    private lateinit var view: View

    private val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("key-grid-editor", Context.MODE_PRIVATE))
    private val bar = Settings.DEFAULT_KEY_BAR.split(',')

    /** The board's grid: Up over Down, and one empty cell at the end of row 1. */
    private val grid = KeyGrid(6, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))
    private val enter = GridCell(1, 2)

    @Before fun screenReaderOn() = live.enableScreenReader()

    /**
     * The page as the settings lay it out: [pageHeight] high where a test wants a view too short for the bar and the
     * list at once, with its scroll offered to what lies on it ([LocalPageScroll], #392); else a plain scrolling column.
     */
    @Composable
    private fun Page(pageHeight: Dp?) {
        if (pageHeight == null) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { KeyboardSettings(settings, BoardTypingSounds, SettingsLevel.KeyBar) }
        else {
            val scroll = rememberPageScroll().also { page = it }
            Column(Modifier.fillMaxWidth().height(pageHeight).pageScroll(scroll)) { CompositionLocalProvider(LocalPageScroll provides scroll) { KeyboardSettings(settings, BoardTypingSounds, SettingsLevel.KeyBar) } }
        }
    }

    private fun show(keyRules: FakeKeyLayoutRules, reorder: FakeReorderRules = FakeReorderRules(), width: Float? = 320f, pageHeight: Dp? = null) {
        width?.let(settings::saveTwoRowWidth)
        compose.setContent {
            view = live.attach(LocalView.current)
            CompositionLocalProvider(
                LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides keyRules, LocalReorderRules provides reorder,
                // The answers chosen for the key feel table (#384): constants, which the view records.
                LocalKeyFeelRules provides FakeKeyFeelRules(byMoment = EditorFeels),
                LocalSettingsOpen provides SettingsOpen(keyBarLayout = KeyBarLayout.TwoRows),
            ) {
                VeloTheme(UiSize.Medium) { Page(pageHeight) }
            }
        }
        compose.waitForIdle()
    }

    private fun fake(drop: BarDrop = BarDrop.Off, saves: String? = null) = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = grid, drop = drop, saves = saves)

    private var page: PageScroll? = null

    /** Where the node tagged [tag] is in the root, px, past what the page's view clips. */
    private fun placeOf(tag: String): Rect {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    private fun longPress(tag: String) {
        compose.onNodeWithTag(tag).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
    }

    /** The held finger moves a little, so that the page asks the rules where the key would drop. */
    private fun nudge() {
        compose.onNodeWithTag(Editor).performTouchInput { moveBy(Offset(9f, 0f)) }
        compose.waitForIdle()
    }

    /** The held finger carries the key down from the grid to the middle of the list's place. */
    private fun carryToList() {
        val from = compose.onNodeWithTag(Editor).getBoundsInRoot()
        val list = compose.onNodeWithTag("keyboard-key-chips").getBoundsInRoot()
        val down = with(compose.density) { ((list.top + list.bottom) / 2 - (from.top + from.bottom) / 2).toPx() }
        compose.onNodeWithTag(Editor).performTouchInput { moveBy(Offset(0f, down)) }
        compose.waitForIdle()
    }

    private fun letGo() {
        compose.onNodeWithTag(Editor).performTouchInput { up() }
        compose.waitForIdle()
    }

    private fun customActions(tag: String) =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun act(tag: String, label: String): Boolean = compose.runOnIdle { customActions(tag).single { it.label == label }.action() }

    /** Lifts Enter (row 2, column 3) of the derived grid. */
    private fun liftEnter(saves: String? = "moved"): FakeKeyLayoutRules {
        val keyRules = fake(drop = BarDrop.OnCell(enter), saves = saves)
        show(keyRules)
        longPress(Editor)
        compose.onNodeWithTag("keyboard-key-lifted").assertExists()
        return keyRules
    }

    // The page.

    @Test fun theDerivedGridSaysHowItStartsAndHasNoWayBack() {
        show(fake())
        compose.onNodeWithTag("keyboard-key-bar-hint").assertTextEquals("Starts as your one row split in half. Move any key and the two rows are kept on their own.")
        compose.onNodeWithTag("keyboard-split-again-button").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-grid-width-note").assertTextEquals("As on your last two-row screen · 320 dp")
        // The keys of the grid, and its empty cell.
        compose.onNodeWithTag(keyTestTag("Esc")).assertContentDescriptionEquals("Escape")
        compose.onNodeWithTag("keyboard-grid-empty-1-6").assertContentDescriptionEquals("Empty, row 1, column 6")
        compose.onAllNodesWithTag("keyboard-grid-extra").fetchSemanticsNodes().let { assertTrue("no extra column while nothing is held", it.isEmpty()) }
    }

    @Test fun aGridKeptOnItsOwnSaysHowToEditItAndSplitOneRowAgainForgetsIt() {
        settings.saveKeyBarGrid("Esc,Ctrl;/,Tab")
        show(fake())
        compose.onNodeWithTag("keyboard-key-bar-hint").assertTextEquals(
            "Drop a key on another to swap them, or on an empty cell to move it. Drag it off the bar to remove it.")
        compose.onNodeWithText("Split one row again").assertExists()
        live.settle()
        val from = live.mark()
        compose.onNodeWithTag("keyboard-split-again-button").performClick()
        compose.onNodeWithText("Split one row again?").assertExists()
        assertEquals("Esc,Ctrl;/,Tab", settings.keyBarGrid)
        compose.onNodeWithTag("keyboard-reset-cancel").performClick()
        assertEquals("Esc,Ctrl;/,Tab", settings.keyBarGrid)
        compose.onNodeWithTag("keyboard-split-again-button").performClick()
        compose.onNodeWithTag("keyboard-reset-confirm").performClick()
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        live.settle()
        assertNull(settings.keyBarGrid)
        compose.onNodeWithTag("keyboard-split-again-button").assertDoesNotExist()
        // The button is gone: the focus is on the first key of the two rows, and a screen reader hears what happened, once.
        compose.onNodeWithTag(keyTestTag("Esc")).assertIsFocused()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Two rows follow the one-row order again")), live.liveEvents(from))
        compose.onNodeWithTag("keyboard-key-bar-hint").assertTextEquals("Starts as your one row split in half. Move any key and the two rows are kept on their own.")
    }

    @Test fun withNoTwoRowScreenYetThePreviewIsThisWindowsBarAndSaysNoWidth() {
        show(fake(), width = null)
        assertNull(settings.twoRowWidth)
        compose.onNodeWithTag("keyboard-grid-width-note").assertDoesNotExist()
        compose.onNodeWithTag(Editor).assertExists()
        compose.onNodeWithTag(keyTestTag("Right")).assertExists()
    }

    @Test fun aGridWiderThanTheLastTwoRowScreenIsDimmedPastThatWidthBehindALine() {
        // Six columns of 36 need 258 dp: more than the 200 the bar had.
        show(fake(), width = 200f)
        val strip = compose.onNodeWithTag("keyboard-key-grid-strip").getBoundsInRoot()
        val edge = compose.onNodeWithTag("keyboard-grid-edge").getBoundsInRoot()
        assertEquals("the line stands at the bar's width", 200f, (edge.left - strip.left).value, 0.5f)
        // 258 dp, each length on whole pixels.
        assertEquals("the strip is as wide as its columns need", 258f, (strip.right - strip.left).value, 2.5f)
        assertEquals("the dimmed part runs to the strip's end", strip.right.value, edge.right.value, 0.5f)
        // The line runs 8 past the strip above and below; the bounds are cut to the preview's, so its own size says it.
        val tall = with(compose.density) { compose.onNodeWithTag("keyboard-grid-edge").fetchSemanticsNode().size.height.toDp() }
        assertEquals(16f, (tall - (strip.bottom - strip.top)).value, 0.5f)
        // Every cap keeps the least width.
        val cap = compose.onNodeWithTag(keyTestTag("Esc")).getBoundsInRoot()
        assertEquals(36f, (cap.right - cap.left).value, 0.5f)
    }

    @Test fun aGridThatFitsTheLastTwoRowScreenHasNoLineAndSharesItsWidth() {
        show(fake())
        compose.onNodeWithTag("keyboard-grid-edge").assertDoesNotExist()
        val strip = compose.onNodeWithTag("keyboard-key-grid-strip").getBoundsInRoot()
        assertEquals(320f, (strip.right - strip.left).value, 0.5f)
        // (320 - 12 - 5 × 6) / 6
        val cap = compose.onNodeWithTag(keyTestTag("Esc")).getBoundsInRoot()
        assertEquals(46.3f, (cap.right - cap.left).value, 1f)
    }

    // The drag.

    @Test fun aLiftedKeyLeavesItsCellEmptyAndAColumnWithAPlusStandsPastTheLast() {
        val keyRules = liftEnter()
        assertEquals(HapticFeedbackConstants.LONG_PRESS, lastHaptic())
        compose.onNodeWithTag(keyTestTag("Enter")).assertDoesNotExist()
        // Held over its own cell: that cell is where it would land.
        compose.onNodeWithTag("keyboard-key-slot").assertContentDescriptionEquals("Empty, row 2, column 3")
        assertEquals(2, compose.onAllNodesWithTag("keyboard-grid-extra").fetchSemanticsNodes().size)
        // The long press asked for the cell on the grid as it is; from then on the extra column is offered.
        val (pressed, _, _) = keyRules.dropsAsked.first()
        assertEquals(6, pressed.columns)
        assertEquals(2, pressed.rows)
        assertFalse(pressed.extra)
        val (lifted, x, y) = keyRules.dropsAsked[1]
        assertTrue(lifted.extra)
        assertEquals(6, lifted.columns)
        assertEquals(0f, lifted.scroll)
        // The lifted cap's middle is asked: the middle of the third cell of row 2, on the cells as they lay at the lift.
        assertEquals(pressed.padding + 2 * (pressed.cellWidth + pressed.gap) + pressed.cellWidth / 2, x, 0.5f)
        assertEquals(pressed.padding + pressed.cellHeight + pressed.gap + pressed.cellHeight / 2, y, 0.5f)
        // Seven columns share the bar from the next layout on, and the cap has settled over its own cell as it lies now:
        // a finger that moves a little still holds it over that cell.
        nudge()
        val (held, nowX, nowY) = keyRules.dropsAsked.last()
        assertTrue("${held.cellWidth} < ${pressed.cellWidth}", held.cellWidth < pressed.cellWidth)
        assertEquals(pressed.width, held.width)
        assertEquals(held.padding + 2 * (held.cellWidth + held.gap) + held.cellWidth / 2 + 9f, nowX, 1f)
        assertEquals(y, nowY, 0.5f)
        letGo()
    }

    @Test fun aKeyOfTheRightHalfStaysOverItsOwnCellWhenTheCellsNarrowUnderIt() {
        // Up, row 1, column 5: its old middle lies over column 6 once seven columns share the bar.
        val up = GridCell(0, 4)
        val keyRules = fake(drop = BarDrop.OnCell(up), saves = null)
        show(keyRules)
        longPress(Editor)
        nudge()
        val (held, x, _) = keyRules.dropsAsked.last()
        val left = held.padding + 4 * (held.cellWidth + held.gap)
        assertTrue("$x lies in column 5, from $left", x >= left && x < left + held.cellWidth)
        // The cap is drawn as large as the cells are now.
        val cap = compose.onNodeWithTag("keyboard-key-lifted").getBoundsInRoot()
        assertEquals(held.cellWidth, with(compose.density) { (cap.right - cap.left).toPx() }, 1.5f)
        letGo()
        assertNull(settings.keyBarGrid)
    }

    @Test fun aKeyHeldNearTheEndOfAGridWiderThanThePreviewScrollsIt() {
        // Ten columns need more than the preview is wide, whatever the bar's width was.
        val wide = KeyGrid(10, Settings.ALL_KEYS.take(20))
        val keyRules = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = wide, drop = BarDrop.OnCell(GridCell(0, 0)))
        val reorder = FakeReorderRules(scrolls = 40f)
        show(keyRules, reorder, width = 200f)
        // A key in view, by which the scroll shows: the strip's own bounds are cut to the view.
        val shown = { compose.onNodeWithTag(keyTestTag("Ctrl")).getBoundsInRoot().left }
        val before = shown()
        longPress(Editor)
        compose.mainClock.advanceTimeBy(200)
        assertTrue("the preview scrolled toward its end", shown() < before)
        // Asked along the preview's view: from its start to its width, the strip's own ends as they lie.
        val first = reorder.scrollAsked.first()
        assertEquals(0f, first[1])
        assertTrue(first[2] > 0f && first[3] > 0f && first[4] > 0f)
        assertEquals("the strip starts at the view's start before it scrolls", 0f, first[5])
        assertTrue("and ends past the view's end", first[6] > first[2])
        val last = reorder.scrollAsked.last()
        assertTrue("once scrolled, its start lies before the view", last[5] < 0f)
        assertEquals("its length stays", first[6] - first[5], last[6] - last[5], 0.5f)
        // The cells are asked in the strip's own px, which the scroll does not change: its geometry has no scroll, and the
        // finger, still in the view, is further along the strip.
        val (geometry, x, _) = keyRules.dropsAsked.last()
        assertEquals(0f, geometry.scroll)
        assertTrue("$x > ${keyRules.dropsAsked[1].second}", x > keyRules.dropsAsked[1].second)
        letGo()
    }

    @Test fun aDropOnAnotherKeySwapsTheTwoAndTheGridIsKeptOnItsOwnFromThenOn() {
        val keyRules = liftEnter(saves = "Esc,Enter,Alt,Backspace,Up,;/,Tab,Ctrl,Left,Down,Right")
        keyRules.drop = BarDrop.OnCell(GridCell(0, 1))
        forgetHaptic()
        nudge()
        // Control is outlined, and Enter's own cell waits empty.
        compose.onNodeWithTag("keyboard-grid-swap").assertExists()
        compose.onNodeWithTag("keyboard-key-slot").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-grid-empty-2-3").assertExists()
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, lastHaptic())
        assertNull("nothing is saved before the drop", settings.keyBarGrid)
        forgetHaptic()
        letGo()
        assertEquals(listOf("gridMove", null, bar, enter, GridCell(0, 1)), keyRules.edits.last())
        assertEquals("Esc,Enter,Alt,Backspace,Up,;/,Tab,Ctrl,Left,Down,Right", settings.keyBarGrid)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        compose.onNodeWithTag("keyboard-key-lifted").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-grid-swap").assertDoesNotExist()
        // Kept on its own now: the hint changes and the way back shows.
        compose.onNodeWithTag("keyboard-split-again-button").assertExists()
    }

    @Test fun aDropOnAnEmptyCellMovesTheKeyThere() {
        val keyRules = liftEnter()
        keyRules.drop = BarDrop.OnCell(GridCell(0, 5))
        nudge()
        compose.onNodeWithTag("keyboard-key-slot").assertContentDescriptionEquals("Empty, row 1, column 6")
        compose.onNodeWithTag("keyboard-grid-swap").assertDoesNotExist()
        letGo()
        assertEquals(listOf("gridMove", null, bar, enter, GridCell(0, 5)), keyRules.edits.last())
        assertEquals("moved", settings.keyBarGrid)
    }

    @Test fun aDropOnTheExtraColumnAsksForTheColumnPastTheLast() {
        val keyRules = liftEnter()
        keyRules.drop = BarDrop.Extra(1)
        nudge()
        // The extra cell of row 2 is marked; row 1's keeps its grey dashes.
        compose.onNodeWithTag("keyboard-key-slot").assertExists()
        assertEquals(1, compose.onAllNodesWithTag("keyboard-grid-extra").fetchSemanticsNodes().size)
        letGo()
        assertEquals(listOf("gridMove", null, bar, enter, GridCell(1, 6)), keyRules.edits.last())
    }

    @Test fun aDropTheRuleLeavesAsItWasKeepsTheGridDerived() {
        val keyRules = liftEnter(saves = null)
        forgetHaptic()
        letGo()
        assertEquals(listOf("gridMove", null, bar, enter, enter), keyRules.edits.last())
        assertNull(settings.keyBarGrid)
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE, lastHaptic())
        compose.onNodeWithTag(keyTestTag("Enter")).assertExists()
    }

    @Test fun aKeyHeldOverTheRemoveZoneIsRemovedAndItsCellStaysEmpty() {
        val keyRules = liftEnter(saves = "Esc,Ctrl,Alt,Backspace,Up,;/,Tab,,Left,Down,Right")
        keyRules.drop = BarDrop.Off
        carryToList()
        compose.onNodeWithTag("keyboard-remove-zone").assertExists()
        compose.onNodeWithTag("keyboard-chip-alt").assertDoesNotExist()
        forgetHaptic()
        letGo()
        assertEquals(listOf("gridRemove", null, bar, "Enter"), keyRules.edits.last())
        assertEquals("Esc,Ctrl,Alt,Backspace,Up,;/,Tab,,Left,Down,Right", settings.keyBarGrid)
        assertEquals(HapticFeedbackConstants.REJECT, lastHaptic())
        compose.onNodeWithTag("keyboard-remove-zone").assertDoesNotExist()
    }

    @Test fun aKeyLetGoOffTheBarOutsideTheRemoveZoneStays() {
        val keyRules = liftEnter()
        keyRules.drop = BarDrop.Off
        nudge()
        compose.onNodeWithTag("keyboard-remove-zone").assertExists()
        letGo()
        assertTrue(keyRules.edits.isEmpty())
        assertNull(settings.keyBarGrid)
        compose.onNodeWithTag(keyTestTag("Enter")).assertExists()
    }

    @Test fun aKeyOfTheListIsPlacedInTheCellItIsDroppedOn() {
        val keyRules = fake(saves = "placed")
        show(keyRules)
        longPress("keyboard-chip-home")
        compose.onNodeWithTag("keyboard-key-lifted").assertExists()
        assertEquals(2, compose.onAllNodesWithTag("keyboard-grid-extra").fetchSemanticsNodes().size)
        // Over Up: a drop puts Home there and Up leaves the bar, which the rule knows; the page asks for the cell.
        keyRules.drop = BarDrop.OnCell(GridCell(0, 4))
        nudge()
        compose.onNodeWithTag("keyboard-grid-swap").assertExists()
        letGo()
        assertEquals(listOf("gridPlace", null, bar, "Home", GridCell(0, 4)), keyRules.edits.last())
        assertEquals("placed", settings.keyBarGrid)
        assertTrue(keyRules.edits.none { it.first() == "gridToggle" })
    }

    @Test fun aKeyOfTheListThatIsInTheGridShowsNoSwapOverItsOwnCell() {
        val keyRules = fake(saves = null)
        show(keyRules)
        longPress("keyboard-chip-esc")
        // Held over Escape's own cell: a drop there changes nothing, and nothing is outlined.
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        nudge()
        compose.onNodeWithTag("keyboard-grid-swap").assertDoesNotExist()
        letGo()
        assertEquals(listOf("gridPlace", null, bar, "Esc", GridCell(0, 0)), keyRules.edits.last())
        assertNull(settings.keyBarGrid)
    }

    @Test fun aKeyOfTheListLetGoOffTheBarChangesNothing() {
        val keyRules = fake(saves = "placed")
        show(keyRules)
        longPress("keyboard-chip-home")
        nudge()
        letGo()
        assertTrue(keyRules.edits.isEmpty())
        assertNull(settings.keyBarGrid)
    }

    // The list.

    @Test fun theListTicksTheKeysOfTheGridAndATapAsksTheRuleForTheGrid() {
        val keyRules = fake(saves = "Esc,Ctrl,Alt,Backspace,Up,Home;/,Tab,Enter,Left,Down,Right")
        show(keyRules)
        // The grid's keys, not the one row's: Alt and Enter are in the grid and not on the default row.
        for (key in listOf("Esc", "Alt", "Enter", "Right")) compose.onNodeWithTag("keyboard-chip-${keyTagId(key)}").assertIsSelected()
        for (key in listOf("Home", "Shift", "Space")) compose.onNodeWithTag("keyboard-chip-${keyTagId(key)}").assertIsNotSelected()
        compose.onNodeWithTag("keyboard-chip-home").performClick()
        compose.waitForIdle()
        assertEquals(listOf("gridToggle", null, bar, "Home"), keyRules.edits.last())
        assertEquals("Esc,Ctrl,Alt,Backspace,Up,Home;/,Tab,Enter,Left,Down,Right", settings.keyBarGrid)
    }

    // A screen reader.

    @Test fun aGridKeyHasTheMovesTheGridHasACellFor() {
        show(fake())
        assertEquals(listOf("Move up", "Move left", "Move right", "Remove"), customActions(keyTestTag("Tab")).map { it.label })
        assertEquals(listOf("Move down", "Move right", "Remove"), customActions(keyTestTag("Esc")).map { it.label })
        assertEquals(listOf("Move up", "Move left", "Remove"), customActions(keyTestTag("Right")).map { it.label })
        val tab = compose.onNodeWithTag(keyTestTag("Tab")).fetchSemanticsNode().config
        assertNull(tab.getOrNull(SemanticsProperties.Role))
        assertNull(tab.getOrNull(SemanticsActions.OnClick))
    }

    @Test fun theGridSOnlyKeyHasNoRemoveAndGoesBackWhenItIsLetGoOverTheRemoveZone() {
        // The core keeps one key on the bar: it refuses the removal (null).
        val keyRules = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = KeyGrid(1, listOf("Esc", null)), drop = BarDrop.OnCell(GridCell(0, 0)), saves = null)
        show(keyRules)
        assertEquals(listOf("Move down"), customActions(keyTestTag("Esc")).map { it.label })
        longPress(Editor)
        keyRules.drop = BarDrop.Off
        carryToList()
        compose.onNodeWithTag("keyboard-remove-zone").assertExists()
        forgetHaptic()
        letGo()
        assertEquals(listOf("gridRemove", null, bar, "Esc"), keyRules.edits.last())
        assertNull(settings.keyBarGrid)
        assertEquals(HapticFeedbackConstants.REJECT, lastHaptic())
        compose.onNodeWithTag(keyTestTag("Esc")).assertExists()
        compose.onNodeWithTag("keyboard-last-key").assertExists()
    }

    @Test fun tappingTheOnlyGridKeyKeepsItAndAnnouncesWhy() {
        val keyRules = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = KeyGrid(1, listOf("Esc", null)), saves = null)
        show(keyRules)
        compose.onNodeWithTag("keyboard-last-key").assertDoesNotExist()
        live.settle()
        val from = live.mark()
        forgetHaptic()
        compose.onNodeWithTag("keyboard-chip-esc").performClick()
        live.settle()
        assertEquals(listOf("gridToggle", null, bar, "Esc"), keyRules.edits.last())
        assertEquals(HapticFeedbackConstants.REJECT, lastHaptic())
        compose.onNodeWithTag("keyboard-chip-esc").assertIsSelected()
        compose.onNodeWithText("Keep at least one key on the bar.").assertIsDisplayed()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Keep at least one key on the bar.")), live.liveEvents(from))
        assertNull(settings.keyBarGrid)
    }

    @Test fun theGridDoesNotScrollUnderAKeyBeforeTheRuleSaysTheFingerHasMoved() {
        val wide = KeyGrid(10, Settings.ALL_KEYS.take(20))
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(groups = BoardKeyGroups, shown = wide, drop = BarDrop.OnCell(GridCell(0, 0))), reorder, width = 200f)
        // The answers chosen: a step toward the grid's end for a lift that is armed, none for one that is not.
        reorder.scrollOf = { if (reorder.scrollArmedAsked.last()) 40f else 0f }
        reorder.arms = false
        val shown = { compose.onNodeWithTag(keyTestTag("Ctrl")).getBoundsInRoot().left }
        val before = shown()
        longPress(Editor)
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        assertTrue(reorder.scrollArmedAsked.isNotEmpty())
        assertTrue(reorder.scrollArmedAsked.none { it })
        assertEquals("the grid stays under a key that was lifted and not moved", before, shown())
        reorder.arms = true
        nudge()
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals(false, reorder.armAsked.last()[0])
        assertEquals(9f, reorder.armAsked.last()[1] as Float, 0.01f)
        assertTrue(reorder.scrollArmedAsked.last())
        // The grid's view is told how far along it the finger has just come.
        assertTrue("asked with: ${reorder.driftAsked}", reorder.driftAsked.any { (drift, _) -> kotlin.math.abs(drift - 9f) < 0.01f })
        assertTrue("the grid scrolls under the armed lift", shown() < before)
        letGo()
    }

    // The page under a held key (#392), as under one of the one row.

    @Test fun aListKeyHeldNearTheTopOfAShortPageScrollsItUntilTheGridIsInViewAndDropsThere() {
        val keyRules = fake()
        val reorder = FakeReorderRules()
        show(keyRules, reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        compose.onNodeWithTag("keyboard-chip-page-down").performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithTag(Editor).assertIsNotDisplayed()
        val from = page!!.state.value
        // The answers chosen for the page (the list asked along a view this high): twelve steps toward its top, then none.
        var steps = 12
        reorder.scrollOf = { asked -> if (asked[2] == view && steps-- > 0) -PageStep else 0f }
        val finger = placeOf("keyboard-chip-page-down").center
        longPress("keyboard-chip-page-down")
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertEquals(from - 12 * PageStep.toInt(), page!!.state.value)
        compose.onNodeWithTag(Editor).assertIsDisplayed()
        val cap = placeOf("keyboard-key-lifted").center
        assertEquals(finger.x, cap.x, 1f)
        assertEquals(finger.y, cap.y, 1f)
        // And from there it is carried onto the empty cell.
        keyRules.drop = BarDrop.OnCell(GridCell(0, 5))
        keyRules.saves = "Esc,Ctrl,Alt,Backspace,Up,PgDn;/,Tab,Enter,Left,Down,Right"
        nudge()
        letGo()
        assertEquals(listOf("gridPlace", null, bar, "PgDn", GridCell(0, 5)), keyRules.edits.last())
        assertEquals("Esc,Ctrl,Alt,Backspace,Up,PgDn;/,Tab,Enter,Left,Down,Right", settings.keyBarGrid)
    }

    @Test fun theRowsAreAGridAScreenReaderCanCount() {
        show(fake())
        val tab = compose.onNodeWithTag(keyTestTag("Tab")).fetchSemanticsNode().id
        val empty = compose.onNodeWithTag("keyboard-grid-empty-1-6").fetchSemanticsNode().id
        compose.runOnIdle {
            // As a service gets them: Compose sets a direct child's place itself, so each row is a node of its own.
            Speech.node(view, tab).collectionItemInfo.let { assertEquals(1 to 1, it.rowIndex to it.columnIndex) }
            Speech.node(view, empty).collectionItemInfo.let { assertEquals(0 to 5, it.rowIndex to it.columnIndex) }
        }
        compose.onNodeWithTag("keyboard-grid-row-1").assertExists()
        compose.onNodeWithTag("keyboard-grid-row-2").assertExists()
    }

    @Test fun moveUpSavesTheRuleSGridAndSaysTheKeySNewCellReadAgain() {
        val keyRules = fake(saves = "Esc,Tab,Alt,Backspace,Up,;/,Ctrl,Enter,Left,Down,Right")
        show(keyRules)
        live.settle()
        val from = live.mark()
        // What the grid is once saved: the page reads it again for the key's place.
        keyRules.shown = KeyGrid(6, listOf("Esc", "Tab", "Alt", "Backspace", "Up", null, "/", "Ctrl", "Enter", "Left", "Down", "Right"))
        assertTrue(act(keyTestTag("Tab"), "Move up"))
        live.settle()
        assertEquals(listOf("gridStep", null, bar, GridCell(1, 1), GridMove.Up), keyRules.edits.last())
        assertEquals("Esc,Tab,Alt,Backspace,Up,;/,Ctrl,Enter,Left,Down,Right", settings.keyBarGrid)
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Tab, row 1, column 2")), live.liveEvents(from))
    }

    @Test fun aKeyMovedToTheOtherRowKeepsItsNodeSoThatAScreenReaderSFocusStaysOnIt() {
        val keyRules = fake(saves = "moved")
        show(keyRules)
        val before = compose.onNodeWithTag(keyTestTag("Tab")).fetchSemanticsNode().id
        val other = compose.onNodeWithTag(keyTestTag("Ctrl")).fetchSemanticsNode().id
        // Tab goes up to row 1 and Control comes down to row 2.
        keyRules.shown = KeyGrid(6, listOf("Esc", "Tab", "Alt", "Backspace", "Up", null, "/", "Ctrl", "Enter", "Left", "Down", "Right"))
        assertTrue(act(keyTestTag("Tab"), "Move up"))
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithTag(keyTestTag("Tab")).fetchSemanticsNode().id)
        assertEquals(other, compose.onNodeWithTag(keyTestTag("Ctrl")).fetchSemanticsNode().id)
        // It is in row 1 now, with the moves of its new cell.
        assertEquals(listOf("Move down", "Move left", "Move right", "Remove"), customActions(keyTestTag("Tab")).map { it.label })
    }

    @Test fun theNewCellIsReadFromTheGridAsSavedNotReckonedFromTheMove() {
        // Slash alone in column 1 moves right into an empty cell: its old column is trimmed, and it is in column 1 still.
        val keyRules = fake(saves = "trimmed")
        show(keyRules)
        keyRules.shown = KeyGrid(5, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "/", "Tab", "Enter", "Left", "Down"))
        assertTrue(act(keyTestTag("/"), "Move right"))
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-key-moved-note").assertContentDescriptionEquals("Slash, row 2, column 1")
    }

    @Test fun theExtraColumnAndTheBarSEdgeSayNothing() {
        val keyRules = liftEnter()
        for (node in compose.onAllNodesWithTag("keyboard-grid-extra").fetchSemanticsNodes()) {
            assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
        }
        compose.onNodeWithTag("keyboard-key-lifted").fetchSemanticsNode().let { assertNull(it.config.getOrNull(SemanticsProperties.ContentDescription)) }
        letGo()
        assertTrue(keyRules.edits.isNotEmpty())
    }

    @Test fun aMoveOffTheGridSavesAndSaysNothing() {
        val keyRules = fake(saves = null)
        show(keyRules)
        assertFalse(act(keyTestTag("Tab"), "Move left"))
        compose.waitForIdle()
        assertEquals(listOf("gridStep", null, bar, GridCell(1, 1), GridMove.Left), keyRules.edits.last())
        assertNull(settings.keyBarGrid)
        compose.onNodeWithTag("keyboard-key-moved-note").assertDoesNotExist()
    }

    @Test fun removeEmptiesTheCellSaysSoWithItsRowAndSendsTheFocusToTheKeyBefore() {
        val keyRules = fake(saves = "Esc,Ctrl,Alt,Backspace,Up,;/,,Enter,Left,Down,Right")
        show(keyRules)
        live.settle()
        val from = live.mark()
        keyRules.shown = KeyGrid(6, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", null, "/", null, "Enter", "Left", "Down", "Right"))
        assertTrue(act(keyTestTag("Tab"), "Remove"))
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        live.settle()
        assertEquals(listOf("gridRemove", null, bar, "Tab"), keyRules.edits.last())
        assertEquals("Esc,Ctrl,Alt,Backspace,Up,;/,,Enter,Left,Down,Right", settings.keyBarGrid)
        // Its cell stays, empty; the key before it in the grid has the focus, and the removal is said once, politely.
        compose.onNodeWithTag("keyboard-grid-empty-2-2").assertExists()
        compose.onNodeWithTag(keyTestTag("/")).assertIsFocused()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Tab removed, row 2")), live.liveEvents(from))
    }

    @Test fun removingAKeyWhoseColumnIsTrimmedSendsTheFocusToTheKeyThatCameIntoItsCell() {
        // Alt's cell is empty, so Enter is alone in its column: without it the column goes, and Left comes into row 2, column 3.
        val holed = KeyGrid(6, listOf("Esc", "Ctrl", null, "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))
        val keyRules = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = holed, saves = "Esc,Ctrl,Backspace,Up,;/,Tab,Left,Down,Right")
        show(keyRules)
        keyRules.shown = KeyGrid(5, listOf("Esc", "Ctrl", "Backspace", "Up", null, "/", "Tab", "Left", "Down", "Right"))
        assertTrue(act(keyTestTag("Enter"), "Remove"))
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        compose.waitForIdle()
        assertEquals("Esc,Ctrl,Backspace,Up,;/,Tab,Left,Down,Right", settings.keyBarGrid)
        // Not Tab, the key before it: the cell it left is not empty.
        compose.onNodeWithTag(keyTestTag("Left")).assertIsFocused()
        compose.onNodeWithTag("keyboard-key-moved-note").assertContentDescriptionEquals("Enter removed, row 2")
    }

    @Test fun removingTheFirstKeyOfATrimmedColumnKeepsTheFocusInTheGrid() {
        // Escape is alone in the first column: without it Ctrl comes into row 1, column 1, and no key is before it.
        val keyRules = FakeKeyLayoutRules(groups = BoardKeyGroups, shown = KeyGrid(2, listOf("Esc", "Ctrl", null, "Tab")), saves = "Ctrl;Tab")
        show(keyRules)
        keyRules.shown = KeyGrid(1, listOf("Ctrl", "Tab"))
        assertTrue(act(keyTestTag("Esc"), "Remove"))
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        compose.waitForIdle()
        assertEquals("Ctrl;Tab", settings.keyBarGrid)
        compose.onNodeWithTag(keyTestTag("Ctrl")).assertIsFocused()
    }

    @Test fun removingTheFirstKeySendsTheFocusToTheListSHeading() {
        val keyRules = fake(saves = ",Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right")
        show(keyRules)
        keyRules.shown = KeyGrid(6, listOf(null, "Ctrl", "Alt", "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))
        assertTrue(act(keyTestTag("Esc"), "Remove"))
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-chip-group-modifiers").assertIsFocused()
        compose.onNodeWithTag("keyboard-key-moved-note").assertContentDescriptionEquals("Escape removed, row 1")
    }

    @Test fun theWordsOfTheGrid() {
        assertEquals("Empty, row 1, column 6", emptyCellNote(GridCell(0, 5)))
        assertEquals("Tab, row 2, column 2", gridMovedNote("Tab", GridCell(1, 1)))
        assertEquals("Tab removed, row 2", keyRemovedNote("Tab", 1))
        assertEquals("Control removed", keyRemovedNote("Ctrl"))
        assertEquals("As on your last two-row screen · 407 dp", lastTwoRowNote(407.4f))
        assertEquals(listOf("Move up", "Move down", "Move left", "Move right"), GridMove.entries.map(::gridMoveAction))
        assertEquals(GridCell(1, 1), grid.cellOf("Tab"))
        assertNull(grid.cellOf("Home"))
    }

    private companion object {
        const val Editor = "keyboard-key-grid-editor"
        /** No haptic played: Robolectric's shadow starts at -1. */
        const val NoHaptic = -1

        /** A page's view too short for the grid and the whole list (#392), and the step a test's rule gives it, px. */
        val PageHeight = 320.dp
        const val PageStep = 50f

        /** The answers chosen for the editor's moments (#384), as the one row's tests choose them. */
        val EditorFeels = mapOf(
            KeyMoment.Lift to Haptic.Constant(HapticFeedbackConstants.LONG_PRESS),
            KeyMoment.Cross to Haptic.Constant(HapticFeedbackConstants.SEGMENT_TICK),
            KeyMoment.Drop to Haptic.Constant(HapticFeedbackConstants.CONFIRM),
            KeyMoment.Remove to Haptic.Constant(HapticFeedbackConstants.REJECT),
        )
    }
}
