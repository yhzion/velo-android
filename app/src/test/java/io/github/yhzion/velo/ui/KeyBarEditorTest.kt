package io.github.yhzion.velo.ui

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.platform.LocalViewConfiguration
import kotlinx.coroutines.runBlocking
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
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.LiveSpeech
import io.github.yhzion.velo.ui.theme.SegmentMarkTag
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
import kotlin.math.ceil

/**
 * Settings › Keyboard edits the key bar where it shows it (#382): the Layout switch and what it says of this screen, a
 * long press that lifts a key of the preview or of the list and a drop that saves the row, the remove zone, a screen
 * reader's actions and what it hears, and the list's ticks. Every place and every row comes from the rules
 * ([FakeKeyLayoutRules] gives the answers the test chose); these check what the page asks them and does with them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class KeyBarEditorTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val live = LiveSpeech(compose)
    private lateinit var view: View
    private var back: OnBackPressedDispatcher? = null
    private var page: PageScroll? = null
    /** The platform's touch slop here, px. */
    private var slop = 0f

    private val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("key-bar-editor", Context.MODE_PRIVATE))
    private val bar = Settings.DEFAULT_KEY_BAR.split(',')

    /** A screen reader is on before anything is composed: Compose sends its events only then. */
    @Before fun screenReaderOn() = live.enableScreenReader()

    /**
     * The page as the settings lay it out: [pageHeight] high where a test wants a view too short for the bar and the
     * list at once, with its scroll offered to what lies on it ([LocalPageScroll], #392); else a plain scrolling column.
     */
    @Composable
    private fun Page(pageHeight: Dp?, offered: Boolean, level: SettingsLevel) {
        if (pageHeight == null) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { KeyboardSettings(settings, BoardTypingSounds, level) }
        else {
            val scroll = rememberPageScroll().also { page = it }
            // A page that scrolls and does not offer its scroll is one the editor cannot scroll.
            Column(Modifier.fillMaxWidth().height(pageHeight).pageScroll(scroll)) {
                CompositionLocalProvider(LocalPageScroll provides scroll.takeIf { offered }) { KeyboardSettings(settings, BoardTypingSounds, level) }
            }
        }
    }

    /** The page is scrolled to [px] from its top. */
    private fun scrollPageTo(px: Int) {
        compose.runOnIdle { runBlocking { page!!.state.scrollTo(px) } }
        compose.waitForIdle()
    }

    private fun show(
        keyRules: KeyLayoutRules, reorder: FakeReorderRules = FakeReorderRules(), opens: KeyBarLayout? = KeyBarLayout.OneRow, pageHeight: Dp? = null,
        offered: Boolean = true, level: SettingsLevel = SettingsLevel.KeyBar,
    ) {
        compose.setContent {
            view = live.attach(LocalView.current)
            slop = LocalViewConfiguration.current.touchSlop
            back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CompositionLocalProvider(
                LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides keyRules, LocalReorderRules provides reorder,
                LocalSettingsOpen provides SettingsOpen(keyBarLayout = opens),
                // The answers chosen for the key feel table (#384): constants, which the view records.
                LocalKeyFeelRules provides FakeKeyFeelRules(byMoment = EditorFeels),
            ) {
                VeloTheme(UiSize.Medium) { Page(pageHeight, offered, level) }
            }
        }
        compose.waitForIdle()
    }

    /** Where the node tagged [tag] is in the root, px, past what the page's view clips. */
    private fun placeOf(tag: String): Rect {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private fun forgetHaptic() = ReflectionHelpers.setField(shadowOf(view), "hapticFeedbackPerformed", NoHaptic)
    private fun lastHaptic() = shadowOf(view).lastHapticFeedbackPerformed()

    /** A finger comes down on the node tagged [tag] and stays past the long-press timeout. */
    private fun longPress(tag: String) {
        compose.onNodeWithTag(tag).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
    }

    /** The held finger moves a little, so that the page asks the rules where the key would drop. */
    private fun nudge() {
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { moveBy(Offset(12f, 0f)) }
        compose.waitForIdle()
    }

    /** The held finger carries the key down from the bar to the middle of the list's place. */
    private fun carryToList() {
        val bar = compose.onNodeWithTag("keyboard-key-bar-editor").getBoundsInRoot()
        val list = compose.onNodeWithTag("keyboard-key-chips").getBoundsInRoot()
        val down = with(compose.density) { ((list.top + list.bottom) / 2 - (bar.top + bar.bottom) / 2).toPx() }
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { moveBy(Offset(0f, down)) }
        compose.waitForIdle()
    }

    private fun mark(choice: String) =
        compose.onNode(hasTestTag(SegmentMarkTag) and hasAnyAncestor(hasContentDescription(choice)), useUnmergedTree = true)

    private fun letGo() {
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { up() }
        compose.waitForIdle()
    }

    /** The preview's keys from the start of the row, by their caps' tags; the slot is "slot". */
    private fun previewOrder(keys: List<String>): List<String> {
        val caps = keys.mapNotNull { key ->
            runCatching { compose.onNodeWithTag(keyTestTag(key)).getBoundsInRoot().left.value }.getOrNull()?.let { it to keyTestTag(key) }
        }
        val slot = runCatching { compose.onNodeWithTag("keyboard-key-slot").getBoundsInRoot().left.value }.getOrNull()?.let { it to "slot" }
        return (caps + listOfNotNull(slot)).sortedBy { it.first }.map { it.second }
    }

    private fun customActions(tag: String) =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun act(tag: String, label: String): Boolean = compose.runOnIdle { customActions(tag).single { it.label == label }.action() }

    // The page.

    @Test fun theLayoutRowOpensOnTheLayoutThisScreenUsesAndSaysWhichItIs() {
        val keyRules = FakeKeyLayoutRules(grid = false)
        show(keyRules, opens = null)
        compose.onNodeWithTag("keyboard-layout-label", useUnmergedTree = true).assertTextEquals("Layout")
        compose.onNodeWithTag("keyboard-layout-caption").assertTextEquals("This screen uses one row.")
        // The captions are set on the canvas's line of 18: what the screen uses, and the list's group names.
        // A group's name has 10 above it inside its box.
        for ((tag, tall) in listOf("keyboard-layout-caption" to 18f, "keyboard-chip-group-modifiers" to 28f, "keyboard-chip-group-editing" to 28f,
            "keyboard-chip-group-navigation" to 28f)) {
            val box = compose.onNodeWithTag(tag).getBoundsInRoot()
            assertEquals(tag, tall, (box.bottom - box.top).value, 0.5f)
        }
        // The one row is chosen and marked; its editor shows.
        mark("One row").assertExists()
        mark("Two rows").assertDoesNotExist()
        compose.onNodeWithContentDescription("One row").assertIsSelected()
        compose.onNodeWithContentDescription("Two rows").assertIsNotSelected()
        compose.onNodeWithTag("keyboard-key-bar-editor").assertExists()
        compose.onNodeWithTag("keyboard-key-bar-hint").assertTextEquals("Long-press a key to move it. Drag it off the bar to remove it.")
        // An upright window, and the nine keys do not fit its bar in one row: the rule was asked so.
        assertEquals(true to false, keyRules.usesGridAsked.last())
    }

    @Test fun aScreenThatUsesTwoRowsOpensOnThemAndKeepsItsMarkWhenTheOneRowIsChosen() {
        show(FakeKeyLayoutRules(grid = true), opens = null)
        compose.onNodeWithTag("keyboard-layout-caption").assertTextEquals("This screen uses two rows.")
        compose.onNodeWithContentDescription("Two rows").assertIsSelected()
        compose.onNodeWithTag("keyboard-key-grid-editor").assertExists()
        compose.onNodeWithTag("keyboard-key-bar-editor").assertDoesNotExist()
        mark("Two rows").assertExists()
        compose.onNodeWithContentDescription("One row").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("One row").assertIsSelected()
        compose.onNodeWithTag("keyboard-key-bar-editor").assertExists()
        // What this screen uses did not change with the choice: the dot stays on the two rows.
        compose.onNodeWithTag("keyboard-layout-caption").assertTextEquals("This screen uses two rows.")
        mark("Two rows").assertExists()
        mark("One row").assertDoesNotExist()
    }

    @Test fun anEditThatChangesTheLayoutThisScreenUsesMovesTheDotAndLeavesTheEditorOpen() {
        // Three keys fit the bar in one row; the row the tap saves does not.
        settings.saveKeyBar(listOf("Esc", "Tab", "Up"))
        val many = listOf("/", "Ctrl", "Alt", "Shift", "Esc", "Tab", "Left", "Down", "Up", "Right", "Home", "End", "Backspace")
        val fake = FakeKeyLayoutRules(row = many)
        // The layout follows the fit, as the core's rule has it for an upright window.
        val keyRules = object : KeyLayoutRules by fake {
            override fun usesGrid(upright: Boolean, oneRowFits: Boolean) = upright && !oneRowFits
        }
        show(keyRules, opens = null)
        compose.onNodeWithTag("keyboard-layout-caption").assertTextEquals("This screen uses one row.")
        compose.onNodeWithTag("keyboard-key-bar-editor").assertExists()
        compose.onNodeWithTag("keyboard-chip-alt").performClick()
        compose.waitForIdle()
        assertEquals(many, settings.keyBar)
        // The screen uses two rows now, and says so; the page stays on the one row the hand is editing.
        compose.onNodeWithTag("keyboard-layout-caption").assertTextEquals("This screen uses two rows.")
        mark("Two rows").assertExists()
        compose.onNodeWithContentDescription("One row").assertIsSelected()
        compose.onNodeWithTag("keyboard-key-bar-editor").assertExists()
        compose.onNodeWithTag("keyboard-key-chips").assertExists()
        compose.onNodeWithTag("keyboard-key-grid-editor").assertDoesNotExist()
    }

    @Test fun aRowThatFitsTheBarIsAskedAsOneThatFits() {
        settings.saveKeyBar(listOf("Esc", "Tab", "Up"))
        val keyRules = FakeKeyLayoutRules()
        show(keyRules, opens = null)
        assertEquals(true to true, keyRules.usesGridAsked.last())
    }

    @Test fun thereIsNoOrderRowAndNoArrowList() {
        show(FakeKeyLayoutRules())
        compose.onNodeWithText("Order").assertDoesNotExist()
        compose.onNodeWithText("Edit order").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-edit-order-button").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-order-list").assertDoesNotExist()
    }

    @Test fun typingHasKeySoundsOnUntilTurnedOffAndSaysWhatEachSwitchDoes() {
        show(FakeKeyLayoutRules(), level = SettingsLevel.KeyFeel)
        compose.onNodeWithTag("keyboard-haptics-caption", useUnmergedTree = true).assertTextEquals("Each key clicks as it goes down and comes back up.")
        compose.onNodeWithTag("keyboard-key-sounds-caption", useUnmergedTree = true).assertTextEquals("Only while your phone's sound is on.")
        assertTrue(settings.keySounds)
        compose.onNodeWithTag("keyboard-key-sounds-row").performScrollTo().assertIsOn().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-key-sounds-row").assertIsOff()
        assertFalse(settings.keySounds)
    }

    // The list.

    @Test fun aKeyOfTheListIsACheckboxTickedWhileItIsOnTheBar() {
        show(FakeKeyLayoutRules())
        for (key in listOf("Esc", "Ctrl", "Backspace")) {
            val tag = "keyboard-chip-${keyTagId(key)}"
            compose.onNodeWithTag(tag).assertIsSelected().assertContentDescriptionEquals(spokenKeyName(key))
            compose.onNode(hasTestTag("keyboard-chip-badge") and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertExists()
        }
        for (key in listOf("Alt", "Home", "Space")) {
            val tag = "keyboard-chip-${keyTagId(key)}"
            compose.onNodeWithTag(tag).assertIsNotSelected()
            compose.onNode(hasTestTag("keyboard-chip-badge") and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertDoesNotExist()
        }
        assertEquals(androidx.compose.ui.semantics.Role.Checkbox,
            compose.onNodeWithTag("keyboard-chip-alt").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
    }

    @Test fun aTapOnAKeyOfTheListSavesTheRowTheRuleGives() {
        val row = bar.dropLast(1) + "Alt" + "Backspace"
        val keyRules = FakeKeyLayoutRules(row = row)
        show(keyRules)
        compose.onNodeWithTag("keyboard-chip-alt").performClick()
        compose.waitForIdle()
        assertEquals(listOf("rowToggle", bar, "Alt"), keyRules.edits.last())
        assertEquals(row, settings.keyBar)
        compose.onNodeWithTag("keyboard-chip-alt").assertIsSelected()
        compose.onNodeWithTag(keyTestTag("Alt")).assertExists()
    }

    @Test fun aTapTheRuleRefusesSavesNothing() {
        val keyRules = FakeKeyLayoutRules(row = null)
        show(keyRules)
        compose.onNodeWithTag("keyboard-chip-alt").performClick()
        compose.waitForIdle()
        assertEquals(bar, settings.keyBar)
    }

    // The drag.

    @Test fun aLongPressLiftsAKeyOfThePreviewAndADropSavesTheMoveTheRuleGives() {
        // The rule says the press is on the fourth cell: Tab.
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)))
        show(keyRules)
        forgetHaptic()
        longPress("keyboard-key-bar-editor")
        compose.onNodeWithTag("keyboard-key-lifted").assertExists()
        compose.onNodeWithTag("keyboard-key-slot").assertExists()
        compose.onNodeWithTag(keyTestTag("Tab")).assertDoesNotExist()
        assertEquals(HapticFeedbackConstants.LONG_PRESS, lastHaptic())
        // Its own place: nothing moved yet.
        assertEquals(listOf("key-slash", "key-ctrl", "key-esc", "slot", "key-left"), previewOrder(bar).take(5))
        // Held over the second cell: the preview shows the row the rule gives for that drop.
        val moved = listOf("/", "Tab", "Ctrl", "Esc", "Left", "Down", "Up", "Right", "Backspace")
        keyRules.drop = BarDrop.OnCell(GridCell(0, 1))
        keyRules.row = moved
        forgetHaptic()
        nudge()
        compose.mainClock.advanceTimeBy(KeySlideMillis + 50L)
        assertEquals(listOf("rowMove", bar, 3, 1), keyRules.edits.last())
        assertEquals(listOf("key-slash", "slot", "key-ctrl", "key-esc", "key-left"), previewOrder(bar).take(5))
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, lastHaptic())
        // The list stays while the key is over the bar.
        compose.onNodeWithTag("keyboard-remove-zone").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-chip-alt").assertExists()
        assertEquals("nothing is saved before the drop", bar, settings.keyBar)
        forgetHaptic()
        letGo()
        assertEquals(listOf("rowMove", bar, 3, 1), keyRules.edits.last())
        assertEquals(moved, settings.keyBar)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        compose.onNodeWithTag("keyboard-key-lifted").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-key-slot").assertDoesNotExist()
        assertEquals(listOf("key-slash", "key-tab", "key-ctrl"), previewOrder(moved).take(3))
    }

    @Test fun thePlacesOfABarKeyAreAskedOnTheRowAsItIsWithNoPlacePastItsEnd() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)))
        show(keyRules)
        longPress("keyboard-key-bar-editor")
        // The long press was asked where the finger is, in px of the bar: its middle.
        val size = compose.onNodeWithTag("keyboard-key-bar-editor").getBoundsInRoot().let { with(compose.density) { Offset((it.right - it.left).toPx(), (it.bottom - it.top).toPx()) } }
        val (g, pressedX, pressedY) = keyRules.dropsAsked.first()
        assertEquals(size.x / 2, pressedX, 1.5f)
        assertEquals(size.y / 2, pressedY, 1.5f)
        // From then on the lifted cap's middle is asked: the middle of the fourth cell, wherever in the cell the finger holds it.
        val capX = g.padding + 3 * (g.cellWidth + g.gap) + g.cellWidth / 2
        val capY = g.padding + g.cellHeight / 2
        assertEquals(capX, keyRules.dropsAsked[1].second, 0.5f)
        assertEquals(capY, keyRules.dropsAsked[1].third, 0.5f)
        nudge()
        val (geometry, x, y) = keyRules.dropsAsked.last()
        assertEquals("the cap moved as far as the finger", capX + 12f, x, 0.5f)
        assertEquals(capY, y, 0.5f)
        assertEquals(bar.size, geometry.columns)
        assertEquals(1, geometry.rows)
        assertFalse(geometry.extra)
        assertEquals(0f, geometry.scroll)
        assertEquals(geometry.gap, geometry.padding)
        assertTrue("the cells are as wide as a key at least", geometry.cellWidth >= 36 * 2.625f - 1)
        letGo()
    }

    @Test fun aDropAtItsOwnPlaceSavesNothing() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)), row = null)
        show(keyRules)
        longPress("keyboard-key-bar-editor")
        forgetHaptic()
        letGo()
        assertEquals(bar, settings.keyBar)
        // Put back, as a threshold crossed back.
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE, lastHaptic())
        compose.onNodeWithTag(keyTestTag("Tab")).assertExists()
    }

    @Test fun aBarKeyLetGoOffTheBarOutsideTheRemoveZoneStaysOnTheBar() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)))
        show(keyRules)
        longPress("keyboard-key-bar-editor")
        // Off the bar by the rule, and still beside it: over the zone's place it is not.
        keyRules.drop = BarDrop.Off
        keyRules.row = bar - "Tab"
        nudge()
        // The zone shows where a drop would remove it, and its own place waits for it on the bar.
        compose.onNodeWithTag("keyboard-remove-zone").assertExists()
        compose.onNodeWithTag("keyboard-key-slot").assertExists()
        assertTrue(keyRules.edits.none { it.first() == "rowRemove" })
        forgetHaptic()
        letGo()
        assertEquals(bar, settings.keyBar)
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE, lastHaptic())
        compose.onNodeWithTag("keyboard-remove-zone").assertDoesNotExist()
        compose.onNodeWithTag(keyTestTag("Tab")).assertExists()
    }

    @Test fun aBarKeyHeldOffTheBarTurnsTheListIntoTheRemoveZoneAndADropThereRemovesIt() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)))
        show(keyRules)
        longPress("keyboard-key-bar-editor")
        val without = bar - "Tab"
        keyRules.drop = BarDrop.Off
        keyRules.row = without
        carryToList()
        compose.mainClock.advanceTimeBy(KeySlideMillis + 50L)
        compose.onNodeWithTag("keyboard-remove-zone").assertExists()
        compose.onNodeWithText("Drop to remove").assertExists()
        // The list is neither seen nor said under the zone, and the row closes over the key's place.
        compose.onNodeWithTag("keyboard-chip-alt").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-key-slot").assertDoesNotExist()
        assertEquals(listOf("rowRemove", bar, "Tab"), keyRules.edits.last())
        assertEquals(listOf("key-slash", "key-ctrl", "key-esc", "key-left"), previewOrder(bar).take(4))
        // The zone is as large as the list was, so the page does not move under the finger.
        val zone = compose.onNodeWithTag("keyboard-remove-zone").getBoundsInRoot()
        // Its words stand 40 under its middle, clear of a key held there.
        val words = compose.onNodeWithText("Drop to remove").getBoundsInRoot()
        assertEquals(40f, ((words.top + words.bottom) / 2 - (zone.top + zone.bottom) / 2).value, 1f)
        val list = compose.onNodeWithTag("keyboard-key-chips").getBoundsInRoot()
        assertTrue("the zone lies inside the list's place", zone.top >= list.top && zone.bottom <= list.bottom && zone.left >= list.left && zone.right <= list.right)
        forgetHaptic()
        letGo()
        assertEquals(without, settings.keyBar)
        assertEquals(HapticFeedbackConstants.REJECT, lastHaptic())
        compose.onNodeWithTag("keyboard-remove-zone").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-chip-alt").assertExists()
        compose.onNodeWithTag("keyboard-chip-tab").assertIsNotSelected()
    }

    @Test fun aKeyOfTheListIsLiftedAndDroppedOnTheBarWhereTheRuleSays() {
        // The press is on no key of the bar.
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off)
        show(keyRules)
        longPress("keyboard-chip-alt")
        compose.onNodeWithTag("keyboard-key-lifted").assertExists()
        // Dashes show where it was; the list stays, and no remove zone comes for a key that is not on the bar.
        compose.onNode(hasTestTag("keyboard-chip-origin") and hasAnyAncestor(hasTestTag("keyboard-chip-alt")), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("keyboard-remove-zone").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-key-slot").assertDoesNotExist()
        // Held past the last key.
        val added = bar + "Alt"
        keyRules.drop = BarDrop.Extra(0)
        keyRules.row = added
        nudge()
        compose.mainClock.advanceTimeBy(KeySlideMillis + 50L)
        assertEquals(listOf("rowInsert", bar, "Alt", bar.size), keyRules.edits.last())
        compose.onNodeWithTag("keyboard-key-slot").assertExists()
        // A key that is not on the bar may also go past its end.
        val geometry = keyRules.dropsAsked.last().first
        assertEquals(bar.size, geometry.columns)
        assertTrue(geometry.extra)
        // Held over the first cell.
        val first = listOf("Alt") + bar
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        keyRules.row = first
        nudge()
        assertEquals(listOf("rowInsert", bar, "Alt", 0), keyRules.edits.last())
        forgetHaptic()
        letGo()
        assertEquals(first, settings.keyBar)
        assertEquals(HapticFeedbackConstants.CONFIRM, lastHaptic())
        compose.onNodeWithTag("keyboard-chip-alt").assertIsSelected()
        compose.onNodeWithTag("keyboard-chip-origin", useUnmergedTree = true).assertDoesNotExist()
        // The long press was no tap: the key was not ticked on by the list's own rule.
        assertTrue(keyRules.edits.none { it.first() == "rowToggle" })
    }

    @Test fun aKeyOfTheListLetGoOffTheBarChangesNothing() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off, row = bar + "Alt")
        show(keyRules)
        longPress("keyboard-chip-alt")
        nudge()
        letGo()
        assertEquals(bar, settings.keyBar)
        assertTrue(keyRules.edits.isEmpty())
        compose.onNodeWithTag("keyboard-key-lifted").assertDoesNotExist()
    }

    @Test fun aKeyOfTheListThatIsOnTheBarMovesWithNoPlacePastTheEnd() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off)
        show(keyRules)
        longPress("keyboard-chip-esc")
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        keyRules.row = listOf("Esc") + (bar - "Esc")
        nudge()
        assertEquals(listOf("rowInsert", bar, "Esc", 0), keyRules.edits.last())
        assertFalse(keyRules.dropsAsked.last().first.extra)
        letGo()
        assertEquals(listOf("Esc") + (bar - "Esc"), settings.keyBar)
    }

    private fun liftTab(): FakeKeyLayoutRules {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)))
        show(keyRules)
        longPress("keyboard-key-bar-editor")
        keyRules.drop = BarDrop.OnCell(GridCell(0, 1))
        keyRules.row = listOf("/", "Tab", "Ctrl", "Esc", "Left", "Down", "Up", "Right", "Backspace")
        nudge()
        compose.onNodeWithTag("keyboard-key-lifted").assertExists()
        return keyRules
    }

    private fun assertPutBack() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(KeySlideMillis + 50L)
        assertEquals(bar, settings.keyBar)
        compose.onNodeWithTag("keyboard-key-lifted").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-key-slot").assertDoesNotExist()
        assertEquals(listOf("key-slash", "key-ctrl", "key-esc", "key-tab"), previewOrder(bar).take(4))
    }

    @Test fun aTouchTheWindowLosesPutsTheKeyBack() {
        liftTab()
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { cancel() }
        assertPutBack()
    }

    @Test fun aSecondFingerPutsTheKeyBack() {
        liftTab()
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { down(1, center) }
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-key-lifted").assertDoesNotExist()
        compose.onRoot().performTouchInput {
            up(1)
            up(0)
        }
        assertPutBack()
    }

    @Test fun backPutsTheKeyBack() {
        liftTab()
        compose.runOnIdle { back!!.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-key-lifted").assertDoesNotExist()
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { up() }
        assertPutBack()
    }

    @Test fun aKeyHeldNearTheEndOfABarWithMoreKeysBeyondScrollsIt() {
        // More keys than the preview is wide.
        val many = listOf("/", "Ctrl", "Alt", "Shift", "Esc", "Tab", "Left", "Down", "Up", "Right", "Home", "End", "Backspace")
        settings.saveKeyBar(many)
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 0)), row = null)
        val reorder = FakeReorderRules(scrolls = 40f)
        show(keyRules, reorder)
        val before = compose.onNodeWithTag("key-ctrl").getBoundsInRoot().left
        longPress("keyboard-key-bar-editor")
        compose.mainClock.advanceTimeBy(200)
        assertTrue("the bar scrolled toward its end", compose.onNodeWithTag("key-ctrl").getBoundsInRoot().left < before)
        // The places are asked along the scrolled row from then on.
        assertTrue(keyRules.dropsAsked.last().first.scroll > 0f)
        // Asked along the bar: from its start to its width, the row's own ends as they lie.
        val (_, top, bottom, edge, max) = reorder.scrollAsked.first()
        assertEquals(0f, top)
        assertTrue(bottom > 0f && edge > 0f && max > 0f)
        assertEquals("the row starts at the bar's start before it scrolls", 0f, reorder.scrollAsked.first()[5])
        assertTrue("and ends past the bar's end", reorder.scrollAsked.first()[6] > bottom)
        letGo()
        assertEquals(many, settings.keyBar)
    }

    // The page under a held key (#392).

    @Test fun aListKeyHeldNearTheTopOfAShortPageScrollsItUntilTheBarIsInViewAndDropsThere() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.Off)
        val reorder = FakeReorderRules()
        show(keyRules, reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        // The page shows the end of the list: the bar is above its view.
        compose.onNodeWithTag("keyboard-chip-page-down").performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-key-bar-editor").assertIsNotDisplayed()
        val from = page!!.state.value
        // Scroll until the top of the preview is visible, however many rows the offered keys occupy.
        val steps = ceil(-placeOf("keyboard-key-bar-editor").top / PageStep).toInt()
        var remaining = steps
        reorder.scrollOf = { asked -> if (asked[2] == view && remaining-- > 0) -PageStep else 0f }
        val finger = placeOf("keyboard-chip-page-down").center
        val editor = placeOf("keyboard-key-bar-editing")
        longPress("keyboard-chip-page-down")
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertEquals("the page scrolled what the rule gave", from - steps * PageStep.toInt(), page!!.state.value)
        compose.onNodeWithTag("keyboard-key-bar-editor").assertIsDisplayed()
        // Asked along the page's view with the cap's middle, between the editor's top and bottom as they lie in it.
        val asked = reorder.scrollAsked.first { it[2] == view }
        assertEquals(finger.y, asked[0], 1f)
        assertEquals(0f, asked[1])
        assertEquals(with(compose.density) { KeyScrollEdge.toPx() }, asked[3], 0.01f)
        assertEquals(with(compose.density) { KeyScrollStep.toPx() }, asked[4], 0.01f)
        assertEquals("the editor's top is above the view", editor.top, asked[5], 1f)
        assertTrue(asked[5] < 0f)
        assertEquals(editor.bottom, asked[6], 1f)
        // Each next ask is of the page as it lies then: the editor's top is one step nearer.
        val next = reorder.scrollAsked.filter { it[2] == view }[1]
        assertEquals(asked[5] + PageStep, next[5], 0.01f)
        assertEquals("the finger did not move", asked[0], next[0], 0.01f)
        // The cap stayed under the finger, which did not move, while the page moved under both.
        val cap = placeOf("keyboard-key-lifted").center
        assertEquals(finger.x, cap.x, 1f)
        assertEquals(finger.y, cap.y, 1f)
        // And from there it is carried onto the bar.
        val first = listOf("PgDn") + bar
        keyRules.drop = BarDrop.OnCell(GridCell(0, 0))
        keyRules.row = first
        compose.onNodeWithTag("key-slash").performTouchInput { moveTo(center) }
        compose.waitForIdle()
        assertEquals(listOf("rowInsert", bar, "PgDn", 0), keyRules.edits.last())
        letGo()
        assertEquals(first, settings.keyBar)
    }

    @Test fun aStepTowardThePageSEndScrollsItDownUnderAHeldBarKey() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)), row = null)
        val reorder = FakeReorderRules()
        show(keyRules, reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        // Where the key is held is the rule's to weigh: the answer chosen here is four steps toward the page's end.
        var steps = 4
        reorder.scrollOf = { asked -> if (asked[2] == view && steps-- > 0) PageStep else 0f }
        longPress("keyboard-key-bar-editor")
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertEquals(4 * PageStep.toInt(), page!!.state.value)
        // The list's end is below the view, as the rule is told.
        val asked = reorder.scrollAsked.first { it[2] == view }
        assertTrue("the editor ends below the view: ${asked[6]} > $view", asked[6] > view)
        letGo()
        assertEquals(bar, settings.keyBar)
    }

    @Test fun thePageScrolledLessThanTheRuleGaveKeepsTheCapUnderTheFingerAndTheRuleIsAskedWithTheCapSMiddle() {
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)), row = null)
        val reorder = FakeReorderRules()
        show(keyRules, reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        // The page is 20 px from its top, and the rule gives it 50 toward it.
        scrollPageTo(20)
        reorder.scrollOf = { asked -> if (asked[2] == view) -PageStep else 0f }
        val tab = placeOf(keyTestTag("Tab"))
        // The finger comes down near the key's top: the cap's middle is well below it.
        compose.onNodeWithTag(keyTestTag("Tab")).performTouchInput { down(Offset(center.x, 4f)) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        assertEquals(0, page!!.state.value)
        val asked = reorder.scrollAsked.first { it[2] == view }
        assertEquals("asked with the cap's middle", tab.center.y, asked[0], 2f)
        assertTrue("which is not where the finger is: ${asked[0]} against ${tab.top + 4f}", asked[0] - (tab.top + 4f) > 20f)
        // The page moved 20 px under a finger that did not move: the cap is where it was on the screen.
        val cap = placeOf("keyboard-key-lifted").center
        assertEquals(tab.center.x, cap.x, 2f)
        assertEquals(tab.center.y, cap.y, 2f)
        letGo()
        assertEquals(bar, settings.keyBar)
    }

    @Test fun thePageStopsWhenTheKeyIsLetGoOrPutBackWhileItScrolls() {
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(drop = BarDrop.Off), reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        compose.onNodeWithTag("keyboard-chip-page-down").performScrollTo()
        compose.waitForIdle()
        val from = page!!.state.value
        // A small step each frame, for as long as the page is asked.
        reorder.scrollOf = { asked -> if (asked[2] == view) -4f else 0f }
        // The clock goes on only as far as this says, or waiting for the page to be still would let it scroll to its top.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("keyboard-chip-page-down").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(700)
        val held = page!!.state.value
        assertTrue("the page scrolls under the held key: $held < $from", held in 1 until from)
        compose.onNodeWithTag("keyboard-chip-page-down").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        assertEquals("the page stops where the key was let go", held, page!!.state.value)
        // And when Back puts the key back.
        compose.onNodeWithTag("keyboard-chip-page-down").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(700)
        val again = page!!.state.value
        assertTrue("the page scrolls again: $again < $held", again in 1 until held)
        compose.runOnIdle { back!!.onBackPressed() }
        compose.mainClock.advanceTimeBy(300)
        assertEquals("the page stops where the key was put back", again, page!!.state.value)
        compose.onNodeWithTag("keyboard-chip-page-down").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(bar, settings.keyBar)
    }

    @Test fun theBarAndThePageScrollInTheSameFrameUnderOneKey() {
        // More keys than the preview is wide, on a page too short for the editor.
        val many = listOf("/", "Ctrl", "Alt", "Shift", "Esc", "Tab", "Left", "Down", "Up", "Right", "Home", "End", "Backspace")
        settings.saveKeyBar(many)
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 0)), row = null)
        val reorder = FakeReorderRules()
        show(keyRules, reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        // One step for each, given the first time each is asked: the bar toward its end, the page toward its end.
        var across = 1
        var down = 1
        reorder.scrollOf = { asked -> if (asked[2] == view) { if (down-- > 0) PageStep else 0f } else if (across-- > 0) 40f else 0f }
        val before = placeOf(keyTestTag("Ctrl")).left
        longPress("keyboard-key-bar-editor")
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertEquals(before - 40f, placeOf(keyTestTag("Ctrl")).left, 1f)
        assertEquals(PageStep.toInt(), page!!.state.value)
        // Neither waited for the other: the next time each was asked, both had moved.
        val ofBar = reorder.scrollAsked.filter { it[2] != view }
        val ofPage = reorder.scrollAsked.filter { it[2] == view }
        assertEquals("the bar's row starts one step before the bar's start", -40f, ofBar[1][5])
        assertEquals("the editor's top is one step up the view", ofPage[0][5] - PageStep, ofPage[1][5], 0.01f)
        assertEquals("they were asked in turn: ${reorder.scrollAsked.map { it[2] == view }}", listOf(false, true, false, true), reorder.scrollAsked.take(4).map { it[2] == view })
        letGo()
        assertEquals(many, settings.keyBar)
    }

    // Nothing scrolls under a key before the finger has moved from where it lifted it: the rule says when it has.

    @Test fun thePageDoesNotScrollUnderAKeyBeforeTheRuleSaysTheFingerHasMoved() {
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(drop = BarDrop.Off), reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        compose.onNodeWithTag("keyboard-chip-page-down").performScrollTo()
        compose.waitForIdle()
        val from = page!!.state.value
        // The answers chosen: a step toward the page's top for a lift that is armed, none for one that is not; and the
        // finger has not moved enough, however far it went.
        reorder.scrollOf = { asked -> if (asked[2] == view && reorder.scrollArmedAsked.last()) -PageStep else 0f }
        reorder.arms = false
        longPress("keyboard-chip-page-down")
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        // Lifted and still: the page is asked for a lift that is not armed, and nothing asked whether it is.
        assertTrue(reorder.scrollArmedAsked.isNotEmpty())
        assertTrue(reorder.scrollArmedAsked.none { it })
        assertTrue(reorder.armAsked.isEmpty())
        assertEquals(from, page!!.state.value)
        // The finger moves: the rule is given how far it is from where it lifted the key, and the touch slop.
        nudge()
        assertEquals(listOf(false, 12f, 0f, slop), reorder.armAsked.last())
        assertTrue(slop > 0f)
        assertTrue(reorder.scrollArmedAsked.none { it })
        assertEquals("the rule said the finger has not moved enough", from, page!!.state.value)
        // It moves on and the rule says it has: the distance is still from the lift, and the page scrolls.
        reorder.arms = true
        nudge()
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals(listOf(false, 24f, 0f, slop), reorder.armAsked.last())
        assertTrue(reorder.scrollArmedAsked.last())
        assertTrue("the page scrolls under the armed lift: ${page!!.state.value} < $from", page!!.state.value < from)
        // Armed, the lift is not weighed again.
        val asks = reorder.armAsked.size
        nudge()
        assertEquals(asks, reorder.armAsked.size)
        letGo()
    }

    @Test fun theBarDoesNotScrollUnderAKeyBeforeTheRuleSaysTheFingerHasMoved() {
        val many = listOf("/", "Ctrl", "Alt", "Shift", "Esc", "Tab", "Left", "Down", "Up", "Right", "Home", "End", "Backspace")
        settings.saveKeyBar(many)
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 0)), row = null), reorder)
        // The answers chosen: a step toward the bar's end for a lift that is armed, none for one that is not.
        reorder.scrollOf = { if (reorder.scrollArmedAsked.last()) 40f else 0f }
        reorder.arms = false
        val before = placeOf(keyTestTag("Ctrl")).left
        longPress("keyboard-key-bar-editor")
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        assertTrue(reorder.scrollArmedAsked.isNotEmpty())
        assertTrue(reorder.scrollArmedAsked.none { it })
        assertEquals("the bar stays under a key that was lifted and not moved", before, placeOf(keyTestTag("Ctrl")).left)
        reorder.arms = true
        nudge()
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals(listOf(false, 12f, 0f, slop), reorder.armAsked.last())
        assertTrue(reorder.scrollArmedAsked.last())
        assertTrue("the bar scrolls under the armed lift", placeOf(keyTestTag("Ctrl")).left < before)
        letGo()
    }

    @Test fun theRulesAreToldHowFarTheFingerHasJustComeAlongTheBarAndDownThePage() {
        val many = listOf("/", "Ctrl", "Alt", "Shift", "Esc", "Tab", "Left", "Down", "Up", "Right", "Home", "End", "Backspace")
        settings.saveKeyBar(many)
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 0)), row = null), reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        longPress("keyboard-key-bar-editor")
        compose.waitForIdle()
        // Lifted and still: the finger has come nowhere, and the touch slop goes with each ask.
        assertTrue(reorder.driftAsked.isNotEmpty())
        assertTrue("asked with: ${reorder.driftAsked}", reorder.driftAsked.all { it == 0f to slop })
        val seen = reorder.scrollAsked.size
        // One move: 20 px along the bar, 30 down the page.
        compose.onNodeWithTag("keyboard-key-bar-editor").performTouchInput { moveBy(Offset(20f, 30f)) }
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        val asks = reorder.scrollAsked.drop(seen).map { it[2] == view }.zip(reorder.driftAsked.drop(seen).map { it.first })
        val ofBar = asks.filter { (page, _) -> !page }.map { it.second }
        val ofPage = asks.filter { (page, _) -> page }.map { it.second }
        // Each list is told the finger's way along itself: the bar the 20 across, the page the 30 down.
        assertEquals("the bar was asked with: $ofBar", 20f, ofBar.first(), 0.01f)
        assertEquals("the page was asked with: $ofPage", 30f, ofPage.first(), 0.01f)
        // And each is asked again once the finger has rested, when it has come nowhere: what the rules held back for a
        // finger on its way, they may give one that stopped.
        assertEquals(0f, ofBar.last())
        assertEquals(0f, ofPage.last())
        assertTrue("asked while the finger's way was still within the moment: $ofPage", ofPage.size > 2)
        letGo()
    }

    @Test fun theFingerSWayStartsWhereItLiftedTheKeyHoweverSoonItMoves() {
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(drop = BarDrop.Off), reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        compose.onNodeWithTag("keyboard-chip-alt").performScrollTo()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("keyboard-chip-alt").performTouchInput { down(center) }
        // The long press has just lifted the key, and the finger is off at once, before the lift is laid out.
        var frames = 0
        while (compose.onAllNodesWithTag("keyboard-key-lifted").fetchSemanticsNodes().isEmpty() && frames++ < 80) compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("keyboard-key-lifted").assertExists()
        assertTrue("nothing asked yet: ${reorder.scrollAsked}", reorder.scrollAsked.isEmpty())
        compose.onNodeWithTag("keyboard-chip-alt").performTouchInput { moveBy(Offset(0f, -45f)) }
        compose.mainClock.advanceTimeBy(100)
        // The first time the page is asked it is told the 45 px the finger has come up it, not that it is at rest.
        val first = reorder.scrollAsked.indexOfFirst { it[2] == view }
        assertEquals("asked with: ${reorder.driftAsked}", -45f, reorder.driftAsked[first].first, 0.01f)
        compose.onNodeWithTag("keyboard-chip-alt").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test fun aPageThatMovesUnderAStillFingerIsNoMoveOfTheFinger() {
        val reorder = FakeReorderRules()
        show(FakeKeyLayoutRules(drop = BarDrop.Off), reorder, pageHeight = PageHeight)
        val view = with(compose.density) { PageHeight.toPx() }
        compose.onNodeWithTag("keyboard-chip-page-down").performScrollTo()
        compose.waitForIdle()
        // The page scrolls four steps under the key, and the finger stays where it is.
        var steps = 4
        reorder.scrollOf = { asked -> if (asked[2] == view && steps-- > 0) -PageStep else 0f }
        longPress("keyboard-chip-page-down")
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        assertTrue(steps < 0)
        // The finger's place in the editor went on with the page; its way on the screen is none.
        assertTrue("asked with: ${reorder.driftAsked}", reorder.driftAsked.all { it.first == 0f })
        letGo()
    }

    @Test fun aHeldKeyScrollsNoPageThatDoesNotOfferItsScroll() {
        // Whatever asks is told to scroll.
        val reorder = FakeReorderRules(scrolls = -PageStep)
        show(FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 3)), row = null), reorder, pageHeight = PageHeight, offered = false)
        val view = with(compose.density) { PageHeight.toPx() }
        scrollPageTo(100)
        longPress("keyboard-key-bar-editor")
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        assertEquals("the page stayed", 100, page!!.state.value)
        // The bar asked along its own width; nothing asked along the page's view.
        assertTrue(reorder.scrollAsked.isNotEmpty())
        assertTrue(reorder.scrollAsked.none { it[2] == view })
        letGo()
    }

    // A screen reader.

    @Test fun aPreviewKeyIsNoButtonAndHasTheMovesItCanMakeAsActions() {
        show(FakeKeyLayoutRules())
        val tab = compose.onNodeWithTag(keyTestTag("Tab")).assertContentDescriptionEquals("Tab").fetchSemanticsNode().config
        assertNull(tab.getOrNull(SemanticsProperties.Role))
        assertNull(tab.getOrNull(SemanticsActions.OnClick))
        assertEquals(listOf("Move earlier", "Move later", "Remove"), customActions(keyTestTag("Tab")).map { it.label })
        // A move past an end is left out.
        assertEquals(listOf("Move later", "Remove"), customActions(keyTestTag("/")).map { it.label })
        assertEquals(listOf("Move earlier", "Remove"), customActions(keyTestTag("Backspace")).map { it.label })
    }

    @Test fun moveLaterSavesTheRuleSRowAndSaysTheNewPlaceOncePolitely() {
        val moved = listOf("/", "Ctrl", "Esc", "Left", "Tab", "Down", "Up", "Right", "Backspace")
        val keyRules = FakeKeyLayoutRules(row = moved)
        show(keyRules)
        live.settle()
        val from = live.mark()
        assertTrue(act(keyTestTag("Tab"), "Move later"))
        live.settle()
        assertEquals(listOf("rowStep", bar, 3, true), keyRules.edits.last())
        assertEquals(moved, settings.keyBar)
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Tab, position 5 of 9")), live.liveEvents(from))
        // The words go once they were said.
        compose.mainClock.advanceTimeBy(MOVED_NOTE_MS + 100)
        compose.onNodeWithTag("keyboard-key-moved-note").assertDoesNotExist()
    }

    @Test fun moveEarlierAsksTheRuleForTheKeySPlaceAndAMoveItRefusesSaysNothing() {
        val keyRules = FakeKeyLayoutRules(row = null)
        show(keyRules)
        assertFalse(act(keyTestTag("Esc"), "Move earlier"))
        compose.waitForIdle()
        assertEquals(listOf("rowStep", bar, 2, false), keyRules.edits.last())
        assertEquals(bar, settings.keyBar)
        compose.onNodeWithTag("keyboard-key-moved-note").assertDoesNotExist()
    }

    @Test fun removeTakesTheKeyOffTheBar() {
        val keyRules = FakeKeyLayoutRules(row = bar - "Esc")
        show(keyRules)
        assertTrue(act(keyTestTag("Esc"), "Remove"))
        compose.waitForIdle()
        assertEquals(listOf("rowRemove", bar, "Esc"), keyRules.edits.last())
        assertEquals(bar - "Esc", settings.keyBar)
        compose.onNodeWithTag(keyTestTag("Esc")).assertDoesNotExist()
        compose.onNodeWithTag("keyboard-chip-esc").assertIsNotSelected()
    }

    @Test fun removeSaysSoAndSendsTheFocusToTheKeyThatCameIntoItsPlace() {
        val keyRules = FakeKeyLayoutRules(row = bar - "Esc")
        show(keyRules)
        live.settle()
        val from = live.mark()
        assertTrue(act(keyTestTag("Esc"), "Remove"))
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        live.settle()
        // Tab stands where Escape stood: it has the focus, and the removal is said once, politely (#393).
        compose.onNodeWithTag(keyTestTag("Tab")).assertIsFocused()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Escape removed")), live.liveEvents(from))
    }

    @Test fun removingTheLastKeySendsTheFocusToTheKeyBeforeIt() {
        show(FakeKeyLayoutRules(row = bar - "Backspace"))
        assertTrue(act(keyTestTag("Backspace"), "Remove"))
        compose.mainClock.advanceTimeBy(3 * FocusStepMillis)
        compose.waitForIdle()
        compose.onNodeWithTag(keyTestTag("Right")).assertIsFocused()
        compose.onNodeWithTag("keyboard-key-moved-note").assertContentDescriptionEquals("Backspace removed")
    }

    @Test fun theBarSOnlyKeyHasNoRemoveAndGoesBackWhenItIsLetGoOverTheRemoveZone() {
        settings.saveKeyBar(listOf("Esc"))
        // The core keeps one key on the bar: it refuses the removal (null).
        val keyRules = FakeKeyLayoutRules(drop = BarDrop.OnCell(GridCell(0, 0)), row = null)
        show(keyRules)
        assertTrue("the only key has no action: ${customActions(keyTestTag("Esc")).map { it.label }}", customActions(keyTestTag("Esc")).isEmpty())
        longPress("keyboard-key-bar-editor")
        keyRules.drop = BarDrop.Off
        carryToList()
        compose.onNodeWithTag("keyboard-remove-zone").assertExists()
        // Its place waits for it on the bar: the rule gives no row without it.
        compose.onNodeWithTag("keyboard-key-slot").assertExists()
        forgetHaptic()
        letGo()
        assertEquals(listOf("rowRemove", listOf("Esc"), "Esc"), keyRules.edits.last())
        assertEquals(listOf("Esc"), settings.keyBar)
        // The hand is told no, as for a removal.
        assertEquals(HapticFeedbackConstants.REJECT, lastHaptic())
        compose.onNodeWithTag(keyTestTag("Esc")).assertExists()
        compose.onNodeWithTag("keyboard-last-key").assertExists()
    }

    @Test fun tappingTheOnlyKeyKeepsItAndAnnouncesWhy() {
        settings.saveKeyBar(listOf("Esc"))
        val keyRules = FakeKeyLayoutRules(row = null)
        show(keyRules)
        compose.onNodeWithTag("keyboard-last-key").assertDoesNotExist()
        live.settle()
        val from = live.mark()
        forgetHaptic()
        compose.onNodeWithTag("keyboard-chip-esc").performClick()
        live.settle()
        assertEquals(HapticFeedbackConstants.REJECT, lastHaptic())
        compose.onNodeWithTag("keyboard-last-key").assertIsDisplayed()
        assertEquals(listOf(View.ACCESSIBILITY_LIVE_REGION_POLITE to listOf("Keep at least one key on the bar.")), live.liveEvents(from))
        assertEquals(listOf("rowToggle", listOf("Esc"), "Esc"), keyRules.edits.last())
        assertEquals(listOf("Esc"), settings.keyBar)
        compose.onNodeWithTag("keyboard-chip-esc").assertIsSelected()
    }

    @Test fun aKeyTakesNoFocusUntilARemovalSendsItThere() {
        show(FakeKeyLayoutRules())
        // No Tab stop: a keyboard passes the preview's keys, which have no action of their own.
        val tab = compose.onNodeWithTag(keyTestTag("Tab")).fetchSemanticsNode().config
        assertEquals(false, tab.getOrNull(SemanticsProperties.Focused))
    }

    @Test fun theWordsOfThePage() {
        assertEquals("Tab, position 2 of 12", keyMovedNote("Tab", 2, 12))
        assertEquals("Control, position 1 of 3", keyMovedNote("Ctrl", 1, 3))
        assertEquals("This screen uses one row.", usedLayoutNote(KeyBarLayout.OneRow))
        assertEquals("This screen uses two rows.", usedLayoutNote(KeyBarLayout.TwoRows))
        assertEquals(listOf("One row", "Two rows"), KeyBarLayout.entries.map { it.label })
    }

    private companion object {
        /** No haptic played: Robolectric's shadow starts at -1. */
        const val NoHaptic = -1

        /** A page's view too short for the bar and the whole list (#392), and the step a test's rule gives it, px. */
        val PageHeight = 320.dp
        const val PageStep = 50f

        /** The answers chosen for the editor's moments (#384): the constants this page played before the table. */
        val EditorFeels = mapOf(
            KeyMoment.Lift to Haptic.Constant(HapticFeedbackConstants.LONG_PRESS),
            KeyMoment.Cross to Haptic.Constant(HapticFeedbackConstants.SEGMENT_TICK),
            KeyMoment.Drop to Haptic.Constant(HapticFeedbackConstants.CONFIRM),
            KeyMoment.Remove to Haptic.Constant(HapticFeedbackConstants.REJECT),
        )
    }
}
