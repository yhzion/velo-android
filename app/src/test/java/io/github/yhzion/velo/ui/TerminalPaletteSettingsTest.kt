package io.github.yhzion.velo.ui

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import io.github.yhzion.velo.AppAppearance
import io.github.yhzion.velo.AppColorScheme
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.LocalAppAppearance
import io.github.yhzion.velo.PaletteSlot
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TerminalPalette
import io.github.yhzion.velo.TerminalPaletteSlot
import io.github.yhzion.velo.TerminalPalettes
import io.github.yhzion.velo.TerminalRole
import io.github.yhzion.velo.VeloApplication
import io.github.yhzion.velo.terminalContrast
import io.github.yhzion.velo.terminalPresets
import io.github.yhzion.velo.ui.theme.ShownText
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.fidelity.Devices
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class PaletteHost(
    private val base: FakeSettingsHost, override val settings: Settings = base.settings,
) : SettingsHost by base {
    val pushes = mutableListOf<Pair<String, Any>>()
    var forbidTerminalText = false
    /** Runs before a push is recorded: a test checks there what is stored at that moment. */
    var onPush: (Any) -> Unit = {}
    override fun pushSetting(key: String, value: Any) { onPush(value); pushes += key to value }
    override fun pushDisplay() = error("Unexpected display change")
    override fun pushFont() = error("Unexpected font change")
    override fun focusedPaneText(): PaneText? {
        if (forbidTerminalText) error("Unexpected terminal text read")
        return null
    }
}

private fun ComposeContentTestRule.openPalettes(
    fake: FakeSettingsHost, host: SettingsHost, width: Int = 393, height: Int = 894,
    direct: Boolean = true, fontScale: Float = 1f, restoration: StateRestorationTester? = null,
    tall: androidx.compose.runtime.IntState? = null, onFocusManager: (androidx.compose.ui.focus.FocusManager) -> Unit = {},
    appearance: AppAppearance? = null,
    onView: (View) -> Unit = {}, onInputMode: (InputModeManager) -> Unit = {},
) {
    val start = if (direct) SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette) else SettingsRoute()
    if (direct && host is PaletteHost) host.forbidTerminalText = true
    val content: @Composable () -> Unit = {
        val density = LocalDensity.current
        onInputMode(LocalInputModeManager.current)
        onView(LocalView.current)
        onFocusManager(androidx.compose.ui.platform.LocalFocusManager.current)
        val page = @Composable {
            SettingsShellFrame(host, fake, width, rememberSettingsSession(start), start = start, height = height,
                keyboard = height - (tall?.intValue ?: height))
        }
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            // The page and the Terminal row read the slot of the appearance the app resolves to (#1116); none given, Dark.
            if (appearance == null) page() else CompositionLocalProvider(LocalAppAppearance provides appearance) { page() }
        }
    }
    if (restoration != null) restoration.setContent(content) else setContent(content)
    waitForIdle()
    if (!direct) {
        drawn("settings-nav-terminal").performScrollTo().assertIsDisplayed().performClick()
        drawn("settings-page-title").assertTextEquals("Terminal")
        drawn("appearance-terminal-palette-row").performScrollTo().assertIsDisplayed().performClick()
    }
    drawn("settings-page-title").assertTextEquals("Terminal palette")
    if (host is PaletteHost) host.forbidTerminalText = true
}

private fun ComposeContentTestRule.tap(tag: String) {
    drawn(tag).assertIsDisplayed().performClick()
    waitForIdle()
}

private fun ComposeContentTestRule.tapScrolled(tag: String) {
    drawn(tag).performScrollTo().assertIsDisplayed().performClick()
    waitForIdle()
}

/** The Light or Dark segment of the page's slot choice ([name] in lower case), as the one node a screen reader reads (#1116). */
private fun ComposeContentTestRule.segment(name: String) =
    onNode(hasText(name.replaceFirstChar(Char::uppercaseChar)) and hasAnyAncestor(hasTestTag("palette-slots")))

private fun ComposeContentTestRule.tapSegment(name: String) {
    segment(name).assertIsDisplayed().performClick()
    waitForIdle()
}

private fun ComposeContentTestRule.scrollTap(tag: String) = tapScrolled(tag)

private fun ComposeContentTestRule.hasScrollAncestor(tag: String): Boolean {
    var node = drawn(tag).fetchSemanticsNode().parent
    while (node != null) {
        if (SemanticsActions.ScrollBy in node.config) return true
        node = node.parent
    }
    return false
}

/**
 * Scrolls every scrolling ancestor of [tag], innermost first, by the least amount that brings the node inside its
 * viewport, as moving focus there would; [performScrollTo] moves only the closest one.
 */
private fun ComposeContentTestRule.revealThroughScrollers(tag: String) {
    repeat(8) {
        val node = drawn(tag).fetchSemanticsNode()
        val target = androidx.compose.ui.geometry.Rect(node.positionInRoot, node.size.toSize())
        var ancestor = node.parent
        while (ancestor != null) {
            val scroll = ancestor.config.getOrNull(SemanticsActions.ScrollBy)?.action
            if (scroll != null) {
                val viewport = androidx.compose.ui.geometry.Rect(ancestor.positionInRoot, ancestor.size.toSize())
                fun shift(start: Float, end: Float, from: Float, to: Float) = when {
                    end - start > to - from || start < from -> start - from
                    end > to -> end - to
                    else -> 0f
                }
                val dx = shift(target.left, target.right, viewport.left, viewport.right)
                val dy = shift(target.top, target.bottom, viewport.top, viewport.bottom)
                if (kotlin.math.abs(dx) >= 1f || kotlin.math.abs(dy) >= 1f) {
                    runOnIdle { scroll(dx, dy) }
                    waitForIdle()
                    return@repeat
                }
            }
            ancestor = ancestor.parent
        }
        return
    }
}

/** Brings [tag] into view through every scroller, then no ancestor may clip it: it is drawn whole, not only partly. */
private fun ComposeContentTestRule.assertWhole(tag: String, where: String) {
    revealThroughScrollers(tag)
    waitForIdle()
    val node = drawn(tag).fetchSemanticsNode()
    val shown = node.boundsInRoot
    assertTrue("$tag has a size on $where: ${node.size}", node.size.width > 0 && node.size.height > 0)
    assertEquals("$tag shown whole across on $where", node.size.width.toFloat(), shown.width, 1f)
    assertEquals("$tag shown whole down on $where", node.size.height.toFloat(), shown.height, 1f)
}

private fun ComposeContentTestRule.boundsOf(tag: String) = drawn(tag).fetchSemanticsNode().boundsInRoot

/** No part of [tag], as it is drawn now, lies under [cover] ([what]), which is drawn above it. */
private fun ComposeContentTestRule.assertNotUnder(tag: String, cover: androidx.compose.ui.geometry.Rect, what: String, where: String) {
    val shown = boundsOf(tag)
    assertFalse("$tag $shown lies under $what $cover on $where", shown.overlaps(cover))
}

/** [tag] is drawn whole where it is now, without scrolling, and no part of it lies under the snackbar. */
private fun ComposeContentTestRule.assertClearOfSnackbar(tag: String, where: String) {
    val node = drawn(tag).fetchSemanticsNode()
    assertEquals("$tag shown whole down on $where", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    assertNotUnder(tag, boundsOf("palette-snackbar"), "the snackbar", where)
}

/** Where [tag] is laid out, whether or not a scroller or the window shows it there. */
private fun ComposeContentTestRule.laidOut(tag: String) = drawn(tag).fetchSemanticsNode().let {
    androidx.compose.ui.geometry.Rect(it.positionInRoot, it.size.toSize())
}

/**
 * Fold8 F1 and B1: the 16 cells of the sample's color grid, as laid out, lie inside the sample card and are equally
 * wide (to a pixel of rounding), each at least [min] dp wide and tall (48 while adjusting, 24 otherwise).
 */
private fun ComposeContentTestRule.assertGridInsideSample(min: Float, where: String) {
    val card = laidOut("palette-preview")
    val d = density.density
    val widths = cellTags.map { tag ->
        val cell = laidOut(tag)
        assertTrue(
            "$tag $cell lies inside the sample card $card on $where",
            cell.left >= card.left - 0.5f && cell.right <= card.right + 0.5f &&
                cell.top >= card.top - 0.5f && cell.bottom <= card.bottom + 0.5f,
        )
        assertTrue("$tag is ${cell.width / d} dp wide on $where", cell.width / d >= min - 0.6f)
        assertTrue("$tag is ${cell.height / d} dp tall on $where", cell.height / d >= min - 0.6f)
        cell.width
    }
    assertTrue("the cells are equally wide on $where: $widths px", widths.max() - widths.min() <= 1f)
}

/**
 * Amendment 1 (B1): while adjusting, each of the 20 roles has a control of at least 48 × 48 dp that can be tapped:
 * the Text, Background, Cursor and Selection chips and the 16 cells of the strip.
 */
private fun ComposeContentTestRule.assertEveryRoleHasA48dpControl(where: String) {
    val d = density.density
    for (role in TerminalRole.entries) {
        val controls = listOf("palette-chip-${role.key}", "palette-cell-${role.key}").flatMap {
            onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes()
        }
        val sizes = controls.map { "${it.size.width / d}x${it.size.height / d}" }
        assertTrue(
            "${role.label} has no control of at least 48 x 48 dp on $where: $sizes dp",
            controls.any {
                SemanticsActions.OnClick in it.config && SemanticsProperties.Disabled !in it.config &&
                    it.size.width / d >= 48f - 0.6f && it.size.height / d >= 48f - 0.6f
            },
        )
    }
}

private fun ComposeContentTestRule.lineCount(tag: String): Int {
    val layouts = mutableListOf<TextLayoutResult>()
    drawn(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    return layouts.single().lineCount
}

private fun ComposeContentTestRule.tapReveal(tag: String) {
    if (hasScrollAncestor(tag)) drawn(tag).performScrollTo()
    drawn(tag).assertIsDisplayed().performClick()
    waitForIdle()
}

/** Types into the hex field; [commit] presses Done, which is when a value that is not a color shows its error. */
private fun ComposeContentTestRule.hexField(value: String, commit: Boolean = true) {
    drawn("palette-hex-field").performScrollTo().performTextReplacement(value)
    if (commit) drawn("palette-hex-field").performImeAction()
    waitForIdle()
}

private fun ComposeContentTestRule.nameInput(): SemanticsNodeInteraction =
    onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("palette-name-field")), useUnmergedTree = true)

private fun ComposeContentTestRule.setName(value: String) {
    nameInput().performTextReplacement(value)
    waitForIdle()
}

private fun ComposeContentTestRule.textInside(tag: String, text: String): SemanticsNodeInteraction =
    onNode(hasText(text) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)

private fun ComposeContentTestRule.boundsDp(tag: String) = drawn(tag).fetchSemanticsNode().let {
    val d = density
    (it.size.width / d.density).toFloat() to (it.size.height / d.density).toFloat()
}

private fun ComposeContentTestRule.scrollRange(tag: String) =
    drawn(tag).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]

private fun ComposeContentTestRule.scrollValue(tag: String) = scrollRange(tag).value()
private fun ComposeContentTestRule.scrollMax(tag: String) = scrollRange(tag).maxValue()

private fun ComposeContentTestRule.pixels(tag: String) =
    drawn(tag).captureToImage().toPixelMap().buffer

private val partTags = listOf(
    "palette-part-background", "palette-part-red", "palette-part-green", "palette-part-yellow",
    "palette-part-selection", "palette-part-foreground-changes", "palette-part-bright-black",
    "palette-part-cyan", "palette-part-blue", "palette-part-magenta", "palette-part-foreground-push",
    "palette-part-cursor",
)
private val cellTags = TerminalRole.entries.drop(TerminalRole.Black.ordinal).map { "palette-cell-${it.key}" }
private val chipTags = listOf("foreground", "background", "cursor", "selection").map { "palette-chip-$it" }

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class, qualifiers = "w393dp-h894dp-420dpi")
class TerminalPaletteSettingsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(RuntimeEnvironment.getApplication())
    private val prefs = fake.context.getSharedPreferences("fidelity-settings", Context.MODE_PRIVATE)

    private fun host(settings: Settings = fake.settings) = PaletteHost(fake, settings)
    /** The look applied in [slot], in the settings and as stored: Dark, the appearance the page is drawn in. */
    private fun active(name: String, slot: PaletteSlot = PaletteSlot.Dark): List<Int> {
        val choice = fake.settings.terminalPalettes.activeFor(slot)
        assertEquals(name, choice.name)
        assertEquals(if (name == "Server colors") 0 else 20, choice.colors.size)
        val restored = Settings(prefs).terminalPalettes.activeFor(slot)
        assertEquals(name, restored.name)
        assertEquals(choice.colors, restored.colors)
        return choice.colors
    }
    private fun wire(colors: List<Int>) = "terminalPalette" to JsonArray(colors.map { JsonPrimitive(it) })

    @Test fun navigationThroughTerminalPageShowsServerColorsAndKeepsPreviewIsolated() {
        val h = host()
        val before = prefs.all
        compose.openPalettes(fake, h, direct = false)
        h.forbidTerminalText = true
        compose.drawn("palette-remote").assertIsSelected()
            .assertContentDescriptionEquals("Server colors, default, in use")
        compose.drawn("palette-status").assertTextEquals("In use. Each pane shows its server’s own colors")
        compose.drawn("palette-apply").assertIsNotEnabled()
        compose.drawn("palette-adjust").assertIsNotEnabled()
        compose.textInside("palette-apply", "In use").assertExists()
        active("Server colors")
        assertEquals(before, prefs.all)
        assertTrue(h.pushes.isEmpty())

        compose.tapScrolled("palette-harbor")
        compose.drawn("palette-harbor").assertIsSelected()
        compose.drawn("palette-remote").assertIsNotSelected()
        compose.drawn("palette-current-name").assertTextEquals("Harbor")
        compose.drawn("palette-status").assertTextEquals("Trying on. Panes still use Server colors")
        compose.drawn("palette-show-in-use").assertIsDisplayed()
        compose.drawn("palette-apply").assertIsEnabled()
        compose.textInside("palette-apply", "Use this look").assertExists()
        compose.drawn("palette-adjust").assertIsEnabled()
        val sample = compose.pixels("palette-preview")
        assertTrue("Preview paints Harbor's background", 0xFF0D1B2A.toInt() in sample)
        active("Server colors")
        assertEquals(before, prefs.all)
        assertTrue(h.pushes.isEmpty())

        h.forbidTerminalText = false
        compose.drawn("settings-back").performClick()
        compose.drawn("settings-page-title").assertTextEquals("Terminal")
        compose.drawn("appearance-terminal-palette-value").assertTextEquals("Server colors")
        compose.drawn("appearance-terminal-palette-row").performScrollTo().performClick()
        compose.waitForIdle()
        h.forbidTerminalText = true
        // The uncommitted preview is kept as a draft; it still did not change the active palette.
        compose.drawn("palette-harbor").assertIsSelected()
        compose.drawn("palette-status").assertTextEquals("Trying on. Panes still use Server colors")
        active("Server colors")
        assertEquals(before, prefs.all)
        assertTrue(h.pushes.isEmpty())
        compose.tap("palette-show-in-use")
        compose.drawn("palette-remote").assertIsSelected()
        compose.drawn("palette-harbor").assertIsNotSelected()

        compose.tapScrolled("palette-harbor")
        compose.tap("palette-apply")
        val harbor = active("Harbor")
        assertEquals(listOf(wire(harbor)), h.pushes)
        compose.drawn("palette-apply").assertIsNotEnabled()
        compose.drawn("palette-remote").assertContentDescriptionEquals("Server colors, default, previous look")
        compose.drawn("palette-snackbar-message").assertTextEquals("Harbor is now on every pane")
        compose.drawn("palette-undo").assertIsDisplayed()
        compose.tap("palette-undo")
        assertEquals(listOf(wire(harbor), wire(active("Server colors"))), h.pushes)
        compose.drawn("palette-status").assertTextEquals("In use. Each pane shows its server’s own colors")
        compose.drawn("palette-undo").assertDoesNotExist()
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to Server colors")
        assertTrue(fake.settings.terminalPalettes.custom.isEmpty())
    }

    @Test fun serverColorsSampleIsLockedExampleAndHintsToTryOnALook() {
        val h = host()
        compose.openPalettes(fake, h)
        compose.drawn("palette-example-tag").assertExists()
        compose.drawn("palette-adjust").assertIsNotEnabled()
        compose.drawn("palette-part-red").assertIsNotEnabled()
            .assertContentDescriptionEquals("Red, removed lines and errors, #CC0000")
        compose.drawn("palette-part-background").assertIsNotEnabled()
        compose.tap("palette-part-red")
        compose.drawn("palette-hint").assertContentDescriptionEquals("Try on a look to change colors")
        compose.drawn("settings-page-title").assertTextEquals("Terminal palette")
        compose.drawn("palette-current-name").assertTextEquals("Server colors")
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
        assertEquals(fake.settings.terminalPalettes, Settings(prefs).terminalPalettes)
    }

    @Test fun twoTapAdjustChangesAColorAndCancelDiscardsTheCopy() {
        val h = host()
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Harbor")
        compose.drawn("palette-role-name").assertTextEquals("Red")
        compose.drawn("palette-role-what").assertTextEquals("Removed lines and errors · ANSI 1")
        compose.drawn("palette-hex-field").assertTextContains("#FF8689")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF8689, selected")
        compose.drawn("palette-cell-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF8689, selected")
        // Second tap: the same role from another look changes it at once.
        compose.scrollTap("palette-from-orchard")
        compose.drawn("palette-hex-field").assertTextContains("#FA9683")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FA9683, selected")
        compose.drawn("palette-adjust-caption").assertTextEquals("Tap the sample to pick a color · 1 changed")
        compose.drawn("palette-reset").assertExists()
            .assertContentDescriptionEquals("Reset Red to #FF8689")
        // Chips and strip cells select roles too.
        compose.scrollTap("palette-chip-background")
        compose.drawn("palette-role-name").assertTextEquals("Background")
        compose.drawn("palette-role-what").assertTextEquals("Behind all text · Background")
        compose.drawn("palette-hex-field").assertTextContains("#0D1B2A")
        compose.tap("palette-cell-bright-black")
        compose.drawn("palette-role-name").assertTextEquals("Gray")
        compose.drawn("palette-role-what").assertTextEquals("Comments and dimmed text · ANSI 8, bright black")
        compose.drawn("palette-part-bright-black").assertContentDescriptionEquals(
            "Gray, comments and dimmed text, #A1B0C3, selected",
        )
        compose.tap("palette-cancel")
        compose.drawn("palette-adjust-title").assertDoesNotExist()
        compose.drawn("palette-current-name").assertTextEquals("Harbor")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF8689")
        compose.drawn("palette-status").assertTextEquals("Trying on. Panes still use Server colors")
        assertTrue(fake.settings.terminalPalettes.custom.isEmpty())
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun adjustHexAndContrastRulesBoundariesWarningsAndSuggestions() {
        val h = host()
        compose.openPalettes(fake, h, appearance = lightAppearance)
        compose.tapScrolled("palette-paper")
        compose.tap("palette-adjust") // opens on Text (Foreground)
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Paper")
        compose.drawn("palette-role-name").assertTextEquals("Text")
        compose.drawn("palette-role-what").assertTextEquals("Normal text · Foreground")
        // Typing a value that is not a color shows no error yet; the sample keeps the last valid color.
        compose.hexField("#FF89", commit = false)
        compose.drawn("palette-note-block").assertDoesNotExist()
        compose.drawn("palette-role-note").assertTextEquals(
            "Readable on this background: ${ratioText(terminalContrast(0x181818, 0xFFFFFF))}",
        )
        compose.drawn("palette-save").assertIsEnabled()
        // Save commits the field first: the error shows and no sheet opens.
        compose.tap("palette-save")
        compose.drawn("palette-sheet-title").assertDoesNotExist()
        compose.drawn("palette-role-note").assertTextEquals(
            "Enter 6 hex digits, like #181818. The sample keeps the last valid color.",
        )
        compose.drawn("palette-note-block").assertExists()
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.hexField("#777777")
        compose.drawn("palette-role-note").assertTextEquals("Too hard to read: 4.4:1. Text needs 4.5:1 to save.")
        compose.drawn("palette-note-block").assertExists()
        compose.drawn("palette-note-warn").assertDoesNotExist()
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.drawn("palette-part-foreground-push").assertContentDescriptionEquals(
            "Text, normal text, #777777, too hard to read, selected",
        )
        // Blocked Text while another role is selected offers Fix Text to save.
        compose.scrollTap("palette-chip-background")
        compose.drawn("palette-role-note").assertTextEquals("Text on this background: 4.4:1. Needs 4.5:1 to save.")
        compose.drawn("palette-fix-text").assertIsDisplayed()
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.tap("palette-fix-text")
        compose.drawn("palette-role-name").assertTextEquals("Text")
        // Make readable never applies silently and reaches 4.5:1 in one tap.
        compose.scrollTap("palette-fix")
        val readableHex = parseHex(compose.drawn("palette-hex-field").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)!!
        assertTrue(terminalContrast(readableHex, 0xFFFFFF) >= 4.5)
        compose.drawn("palette-role-note").assertTextEquals(
            "Readable on this background: ${ratioText(terminalContrast(readableHex, 0xFFFFFF))}",
        )
        compose.drawn("palette-save").assertIsEnabled()
        // Text at the exact 4.5:1 boundary (0x767676 is 4.54:1) can save.
        compose.hexField("#767676")
        compose.drawn("palette-role-note").assertTextEquals("Readable on this background: 4.5:1")
        compose.drawn("palette-save").assertIsEnabled()
        compose.hexField("#777777")
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.hexField("#181818")
        // Non-text roles warn below 3:1 but still save.
        compose.tap("palette-cell-red")
        compose.hexField("#A0A0A0")
        compose.drawn("palette-role-note").assertTextEquals(
            "Hard to see on this background: 2.6:1. You can still save.",
        )
        compose.drawn("palette-note-warn").assertExists()
        compose.drawn("palette-note-block").assertDoesNotExist()
        compose.drawn("palette-cell-red").assertContentDescriptionEquals(
            "Red, removed lines and errors, #A0A0A0, hard to see, selected",
        )
        compose.drawn("palette-save").assertIsEnabled()
        compose.scrollTap("palette-fix")
        val clearer = parseHex(compose.drawn("palette-hex-field").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)!!
        assertTrue(terminalContrast(clearer, 0xFFFFFF) >= 3.0)
        compose.drawn("palette-note-warn").assertDoesNotExist()
        // Boundary: 0x949494 is just over 3:1 (no warning); 0x989898 is under 3:1 (warning).
        compose.hexField("#949494")
        compose.drawn("palette-role-note").assertTextEquals("Readable on this background: 3.0:1")
        compose.drawn("palette-note-warn").assertDoesNotExist()
        compose.hexField("#989898")
        compose.drawn("palette-role-note").assertTextEquals(
            "Hard to see on this background: ${ratioText(terminalContrast(0x989898, 0xFFFFFF))}. You can still save.",
        )
        compose.drawn("palette-save").assertIsEnabled()
        compose.tap("palette-save")
        compose.drawn("palette-sheet-title").assertTextEquals("Save look")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        val saved = fake.settings.terminalPalettes.custom.single()
        assertEquals("Paper copy", saved.name)
        assertEquals(0x989898, saved.colors[TerminalRole.Red.ordinal])
        assertEquals("Paper copy", Settings(prefs).terminalPalettes.custom.single().name)
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun saveSheetValidatesNamesAndSaveKeepsPanesUntilUseThisLook() {
        val h = host()
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.scrollTap("palette-from-orchard")
        compose.tap("palette-save")
        compose.drawn("palette-sheet-title").assertTextEquals("Save look")
        compose.drawn("palette-sheet-mini").assertExists()
        compose.nameInput().assertTextContains("Harbor copy")
        compose.drawn("palette-sheet-confirm").assertIsEnabled()
        for ((value, error) in listOf(
            "" to "Enter a name",
            "  Sea  " to "Remove the spaces at the start or end",
            "a".repeat(33) to "Use 32 characters or fewer (33 now)",
            "Harbor" to "“Harbor” is already a look",
            "Server colors" to "“Server colors” is already a look",
            "glacier" to "“glacier” is already a look",
        )) {
            compose.setName(value)
            compose.drawn("palette-name-error").assertTextEquals(error)
            compose.drawn("palette-sheet-confirm").assertIsNotEnabled()
        }
        compose.setName("Sea glass")
        compose.drawn("palette-name-error").assertDoesNotExist()
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.drawn("palette-sheet-title").assertDoesNotExist()
        val saved = fake.settings.terminalPalettes.custom.single()
        assertEquals("Sea glass", saved.name)
        assertEquals(0xFA9683, saved.colors[TerminalRole.Red.ordinal])
        assertEquals("Sea glass", Settings(prefs).terminalPalettes.custom.single().name)
        compose.drawn("palette-current-name").assertTextEquals("Sea glass")
        compose.drawn("palette-status").assertTextEquals("Trying on. Panes still use Server colors")
        compose.drawn("palette-snackbar-message").assertTextEquals(
            "Saved “Sea glass”. Panes keep their colors until you choose Use this look",
        )
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
        // Choosing the saved look and applying it works like any other look.
        compose.tapScrolled("palette-saved-0")
        compose.tap("palette-apply")
        assertEquals(listOf(wire(saved.colors)), h.pushes)
        active("Sea glass")
    }

    @Test fun savedLookAdjustKeepsNameToReplaceAndAnotherNameAddsALook() {
        val h = host()
        val base = terminalPresets.single { it.name == "Harbor" }
        val first = TerminalPalette("A", base.colors)
        assertTrue(fake.settings.saveTerminalPalette(first))
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-saved-0")
        compose.tap("palette-adjust")
        compose.hexField("#DCEAF6")
        compose.tap("palette-save")
        compose.nameInput().assertTextContains("A")
        compose.setName("B")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("A", "B"), fake.settings.terminalPalettes.custom.map { it.name })
        compose.drawn("palette-saved-0").assertExists()
        compose.drawn("palette-saved-1").assertExists()
        compose.drawn("palette-current-name").assertTextEquals("B")
        // Adjust B and keep its name: replaces in place, no extra look.
        compose.tapScrolled("palette-saved-1")
        compose.tap("palette-adjust")
        compose.hexField("#DCEAF6")
        compose.tap("palette-save")
        compose.nameInput().assertTextContains("B")
        compose.drawn("palette-sheet-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("A", "B"), Settings(prefs).terminalPalettes.custom.map { it.name })
        assertEquals(2, fake.settings.terminalPalettes.custom.size)
    }

    @Test fun editingTheLookInUseKeepsPanesOnTheEarlierVersionUntilUseThisLook() {
        val h = host()
        val base = terminalPresets.single { it.name == "Harbor" }
        val original = TerminalPalette("A", base.colors)
        assertTrue(fake.settings.saveTerminalPalette(original))
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-saved-0")
        compose.tap("palette-apply")
        assertEquals(listOf(wire(base.colors)), h.pushes)
        compose.drawn("palette-harbor").assertExists()
        compose.drawn("palette-saved-0").assertIsSelected()
        // Edit and save the applied look under the same name.
        compose.tap("palette-adjust")
        compose.tap("palette-cell-red")
        compose.hexField("#FF5C5C")
        compose.tap("palette-save")
        compose.nameInput().assertTextContains("A")
        compose.drawn("palette-sheet-confirm").performClick()
        compose.waitForIdle()
        val pending = Settings(prefs).terminalPalettes
        assertEquals(base.colors, pending.dark.active.colors)
        assertEquals(0xFF5C5C, pending.custom.single().colors[TerminalRole.Red.ordinal])
        compose.drawn("palette-status").assertTextEquals(
            "In use: earlier version. Panes keep it until you choose Use this look",
        )
        compose.drawn("palette-saved-0").assertContentDescriptionEquals("A, saved look, in use in an earlier version")
        compose.textInside("palette-pill-palette-saved-0", "Earlier version in use").assertExists()
        compose.drawn("palette-snackbar-message").assertTextEquals(
            "Saved “A”. Panes keep the earlier version until you choose Use this look",
        )
        compose.drawn("palette-apply").assertIsEnabled()
        compose.textInside("palette-apply", "Use this look").assertExists()
        assertEquals(listOf(wire(base.colors)), h.pushes)

        compose.tap("palette-apply")
        assertEquals(2, h.pushes.size)
        assertEquals(wire(pending.custom.single().colors), h.pushes[1])
        assertEquals(0xFF5C5C, Settings(prefs).terminalPalettes.dark.active.colors[TerminalRole.Red.ordinal])
        compose.drawn("palette-apply").assertIsNotEnabled()
        compose.drawn("palette-status").assertTextEquals("In use on every pane")
        // Undo restores the exact earlier version and says so.
        compose.tap("palette-undo")
        assertEquals(base.colors, Settings(prefs).terminalPalettes.dark.active.colors)
        assertEquals(wire(base.colors), h.pushes[2])
        compose.drawn("palette-status").assertTextEquals(
            "In use: earlier version. Panes keep it until you choose Use this look",
        )
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to the earlier version of A")
    }

    @Test fun deleteIsImmediateWithUndoAndRestoresTheLookAndItsPlace() {
        val h = host()
        val harbor = terminalPresets.single { it.name == "Harbor" }
        val ember = terminalPresets.single { it.name == "Ember" }
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("A", harbor.colors)))
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("B", ember.colors)))
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-saved-0")
        compose.tapScrolled("palette-more-0")
        compose.drawn("palette-sheet-title").assertTextEquals("A")
        compose.drawn("palette-sheet-menu").assertExists()
        compose.drawn("palette-menu-rename").assertIsDisplayed()
        compose.drawn("palette-menu-delete").assertIsDisplayed()
        compose.drawn("palette-menu-cancel").assertIsDisplayed()
        compose.tap("palette-menu-delete")
        compose.drawn("palette-sheet-title").assertDoesNotExist()
        assertEquals(listOf("B"), fake.settings.terminalPalettes.custom.map { it.name })
        assertEquals(listOf("B"), Settings(prefs).terminalPalettes.custom.map { it.name })
        compose.drawn("palette-saved-0").assertExists()
        compose.drawn("palette-saved-1").assertDoesNotExist()
        compose.drawn("palette-current-name").assertTextEquals("Server colors")
        compose.drawn("palette-snackbar-message").assertTextEquals("Deleted “A”")
        compose.tap("palette-undo")
        assertEquals(listOf("A", "B"), fake.settings.terminalPalettes.custom.map { it.name })
        assertEquals(listOf("A", "B"), Settings(prefs).terminalPalettes.custom.map { it.name })
        compose.drawn("palette-saved-0").assertExists()
        compose.drawn("palette-saved-1").assertExists()
        compose.drawn("palette-snackbar-message").assertTextEquals("Restored “A”")
        compose.drawn("palette-undo").assertDoesNotExist()
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun renameValidatesCollisionsAndUpdatesCardsSnapshotsAndPersistence() {
        val h = host()
        val harbor = terminalPresets.single { it.name == "Harbor" }
        val ember = terminalPresets.single { it.name == "Ember" }
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("A", harbor.colors)))
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("B", ember.colors)))
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-saved-0")
        compose.tap("palette-apply")
        assertEquals(1, h.pushes.size)
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-rename")
        compose.drawn("palette-sheet-title").assertTextEquals("Rename look")
        compose.nameInput().assertTextContains("A")
        for ((value, error) in listOf(
            "b" to "“b” is already a look",
            "Harbor" to "“Harbor” is already a look",
            "Server colors" to "“Server colors” is already a look",
            " A " to "Remove the spaces at the start or end",
            "" to "Enter a name",
        )) {
            compose.setName(value)
            compose.drawn("palette-name-error").assertTextEquals(error)
            compose.drawn("palette-sheet-confirm").assertIsNotEnabled()
        }
        compose.setName("A′")
        compose.drawn("palette-name-error").assertDoesNotExist()
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.drawn("palette-sheet-title").assertDoesNotExist()
        val renamed = Settings(prefs).terminalPalettes
        assertEquals(listOf("A′", "B"), renamed.custom.map { it.name })
        assertEquals("A′", renamed.dark.active.name)
        assertEquals(harbor.colors, renamed.dark.active.colors)
        assertEquals(renamed.dark.active, fake.settings.terminalPalettes.dark.active)
        compose.drawn("palette-current-name").assertTextEquals("A′")
        compose.textInside("palette-saved-0", "A′").assertExists()
        compose.drawn("palette-snackbar-message").assertTextEquals("Renamed to “A′”")
        assertEquals(1, h.pushes.size)
    }

    @Test fun failedCommitShowsBannerWithPoliteLiveRegionAndBroadcastsNothing() {
        val failing = FakePrefs()
        val settings = Settings(failing)
        val h = host(settings)
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.scrollTap("palette-from-orchard")
        failing.commitsFail = true
        compose.tap("palette-save")
        compose.drawn("palette-sheet-confirm").performClick()
        compose.waitForIdle()
        val banner = compose.drawn("palette-failed").assertIsDisplayed()
        banner.assertTextEquals("Couldn’t save the palette. Try again.")
        assertEquals(LiveRegionMode.Polite, banner.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
        compose.drawn("palette-adjust-title").assertExists()
        assertTrue(settings.terminalPalettes.custom.isEmpty())
        assertNull(failing.all["terminalPalettesV1"])
        assertTrue(h.pushes.isEmpty())
        // Apply failure keeps the active palette and pushes nothing.
        failing.commitsFail = false
        compose.tap("palette-cancel")
        compose.tapScrolled("palette-harbor")
        failing.commitsFail = true
        compose.tap("palette-apply")
        compose.drawn("palette-failed").assertIsDisplayed()
        assertEquals("Server colors", settings.terminalPalettes.dark.active.name)
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun recreationKeepsPreviewDraftAndFailedBanner() {
        val failing = FakePrefs()
        val settings = Settings(failing)
        val h = host(settings)
        val restoration = StateRestorationTester(compose)
        val start = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)
        restoration.setContent {
            SettingsShellFrame(h, fake, 393, rememberSettingsSession(start), start = start, height = 894)
        }
        compose.waitForIdle()
        h.forbidTerminalText = true
        compose.drawn("settings-page-title").assertTextEquals("Terminal palette")
        compose.tapScrolled("palette-orchard")
        compose.drawn("palette-orchard").assertIsSelected()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("settings-page-title").assertTextEquals("Terminal palette")
        compose.drawn("palette-orchard").performScrollTo().assertIsSelected()
        compose.drawn("palette-current-name").assertTextEquals("Orchard")
        assertEquals("Server colors", settings.terminalPalettes.dark.active.name)
        // Draft survives inside adjust.
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.hexField("#FF5C5C")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Harbor")
        compose.drawn("palette-role-name").assertTextEquals("Red")
        compose.drawn("palette-hex-field").assertTextContains("#FF5C5C")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF5C5C, selected")
        // Failed banner survives too.
        compose.hexField("#FF8689")
        compose.tap("palette-cancel")
        compose.tapScrolled("palette-harbor")
        failing.commitsFail = true
        compose.tap("palette-apply")
        compose.drawn("palette-failed").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("palette-failed").assertIsDisplayed()
        compose.drawn("palette-failed").assertTextEquals("Couldn’t save the palette. Try again.")
        compose.drawn("palette-harbor").performScrollTo().assertIsSelected()
        assertEquals("Server colors", settings.terminalPalettes.dark.active.name)
    }

    // (No extra helper: StateRestorationTester composes the restored screen under the same rule.)

    @Test fun hardwareKeyboardActivatesLookAndSamplePartAndTalkBackLabelsEveryControl() {
        var inputMode: InputModeManager? = null
        val h = host()
        compose.openPalettes(fake, h) { inputMode = it }
        compose.runOnIdle { inputMode!!.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
        compose.drawn("palette-harbor").performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.drawn("palette-harbor").assertIsFocused()
        compose.drawn("palette-harbor").performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.drawn("palette-harbor").assertIsSelected()
        compose.drawn("palette-current-name").assertTextEquals("Harbor")
        compose.drawn("palette-part-red").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.drawn("palette-part-red").assertIsFocused()
        compose.drawn("palette-part-red").performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Harbor")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF8689, selected")
        compose.drawn("palette-part-selection").assertContentDescriptionEquals("Selection, text you highlight, #80BDF1")
        compose.drawn("palette-part-cursor").assertContentDescriptionEquals("Cursor, where your typing goes, #7DF4DA")
        compose.drawn("palette-part-background").assertContentDescriptionEquals("Background, behind all text, #0D1B2A")
        compose.drawn("palette-chip-foreground").assertContentDescriptionEquals("Text, normal text, #DCEAF6")
        compose.drawn("palette-cell-bright-white").assertContentDescriptionEquals("Bright white, brightest text, #F3FBFF")
        compose.drawn("palette-from-orchard").performScrollTo()
            .assertContentDescriptionEquals("Orchard’s red, #FA9683")
        compose.drawn("palette-shade-3").assertContentDescriptionEquals("Red, current, #FF8689, selected")
        compose.drawn("palette-reset").assertDoesNotExist()
        compose.drawn("palette-role-note").assertExists()
        compose.drawn("palette-fix").assertDoesNotExist()
        compose.drawn("palette-cancel").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.drawn("palette-cancel").assertIsFocused()
        compose.drawn("palette-cancel").performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        compose.drawn("palette-current-name").assertTextEquals("Harbor")
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun focusRingIsDrawnOnFocusedLookCardAndSamplePart() {
        var inputMode: InputModeManager? = null
        val h = host()
        compose.openPalettes(fake, h) { inputMode = it }
        compose.runOnIdle { inputMode!!.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
        compose.drawn("palette-harbor").performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.drawn("palette-harbor").assertIsFocused()
        val focusColors = listOf(
            VeloPalettes.dark.sheet.focus.toArgb(), VeloPalettes.light.sheet.focus.toArgb(),
        )
        val cardPixels = compose.pixels("palette-harbor")
        assertTrue("Focused look card draws the focus ring", focusColors.any { it in cardPixels })
        compose.tap("palette-harbor")
        compose.tap("palette-part-red")
        compose.runOnIdle { inputMode!!.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
        compose.drawn("palette-cell-red").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.drawn("palette-cell-red").assertIsFocused()
        val cellPixels = compose.pixels("palette-cell-red")
        assertTrue("Focused sample part draws the focus ring", focusColors.any { it in cellPixels })
    }

    @Test fun tryOnDoesNotScrollTheLookList() {
        val h = host()
        compose.openPalettes(fake, h, width = 555, height = 876, appearance = lightAppearance)
        compose.drawn("palette-scroller").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.drawn("palette-petal").performScrollTo().assertIsDisplayed()
        val before = compose.scrollValue("palette-scroller")
        assertTrue("list scrolled before trying on", before > 0f)
        compose.tap("palette-petal")
        assertEquals(before, compose.scrollValue("palette-scroller"), 0.5f)
        compose.drawn("palette-petal").assertIsDisplayed().assertIsSelected()
        compose.drawn("palette-current-name").assertTextEquals("Petal")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #B12051")
        compose.tap("palette-paper")
        assertEquals(before, compose.scrollValue("palette-scroller"), 0.5f)
        compose.drawn("palette-paper").assertIsSelected()
        compose.drawn("palette-current-name").assertTextEquals("Paper")
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
    }

    private val harbor get() = terminalPresets.single { it.name == "Harbor" }

    /** A is applied, then saved again with another red: panes keep the earlier A until Use this look. */
    private fun earlierVersionState(): Pair<List<Int>, List<Int>> {
        val first = TerminalPalette("A", harbor.colors)
        assertTrue(fake.settings.saveTerminalPalette(first))
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, first))
        val edited = harbor.colors.toMutableList().also { it[TerminalRole.Red.ordinal] = 0xFF5C5C }
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("A", edited), first))
        return harbor.colors to edited
    }

    /** Status, card tag, the sample of the saved version and an enabled Use this look (brief: earlier version in use). */
    private fun assertEarlierVersionInUse() {
        compose.drawn("palette-status").assertTextEquals("In use: earlier version. Panes keep it until you choose Use this look")
        compose.drawn("palette-saved-0").assertContentDescriptionEquals("A, saved look, in use in an earlier version")
        compose.textInside("palette-pill-palette-saved-0", "Earlier version in use").assertExists()
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF5C5C")
        compose.drawn("palette-apply").assertIsEnabled()
        compose.textInside("palette-apply", "Use this look").assertExists()
    }

    private fun applySavedVersion(h: PaletteHost, saved: List<Int>) {
        val before = h.pushes.size
        compose.tap("palette-apply")
        compose.drawn("palette-failed").assertDoesNotExist()
        assertEquals(before + 1, h.pushes.size)
        assertEquals(wire(saved), h.pushes.last())
        assertEquals(saved, Settings(prefs).terminalPalettes.dark.active.colors)
        compose.drawn("palette-status").assertTextEquals("In use on every pane")
        compose.drawn("palette-apply").assertIsNotEnabled()
    }

    @Test fun anEarlierVersionInUseIsAppliedAfterReopeningShowInUseUndoAndARestoredDelete() {
        val (earlier, saved) = earlierVersionState()
        val h = host()
        h.onPush = { value -> assertEquals("stored before it is sent", value, Settings(prefs).terminalPalettes.dark.active.wire()) }
        // (a) The page opened afresh, as after closing Settings or a restart.
        compose.openPalettes(fake, h)
        assertEarlierVersionInUse()
        applySavedVersion(h, saved)
        // (c) Use this look, then Undo.
        compose.tap("palette-undo")
        assertEquals(wire(earlier), h.pushes.last())
        assertEarlierVersionInUse()
        applySavedVersion(h, saved)
        // (b) Another look tried on, then Show in use.
        compose.tap("palette-undo")
        compose.tapScrolled("palette-ember")
        compose.drawn("palette-status").assertTextEquals("Trying on. Panes still use A (earlier version)")
        compose.tap("palette-show-in-use")
        assertEarlierVersionInUse()
        applySavedVersion(h, saved)
        // (d) A deleted while panes use its earlier version (they keep it, nothing is sent), then the delete undone.
        compose.tap("palette-undo")
        val sent = h.pushes.size
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-delete")
        compose.drawn("palette-status").assertTextEquals("In use on every pane")
        compose.drawn("palette-apply").assertIsNotEnabled()
        assertEquals(earlier, Settings(prefs).terminalPalettes.dark.active.colors)
        assertEquals(sent, h.pushes.size)
        compose.tap("palette-undo")
        assertEarlierVersionInUse()
        applySavedVersion(h, saved)
    }

    @Test fun aBuiltInRetunedSinceItWasAppliedIsAnEarlierVersionUntilUseThisLook() {
        val ember = terminalPresets.single { it.name == "Ember" }
        // Harbor's snapshot as an earlier release shipped it.
        assertTrue(TerminalPalettes(dark = TerminalPaletteSlot(active = harbor.copy(colors = ember.colors))).write(prefs))
        val h = host(Settings(prefs))
        compose.openPalettes(fake, h)
        compose.drawn("palette-harbor").assertContentDescriptionEquals("Harbor, dark look, in use in an earlier version")
        compose.textInside("palette-pill-palette-harbor", "Earlier version in use").assertExists()
        compose.drawn("palette-status").assertTextEquals("In use: earlier version. Panes keep it until you choose Use this look")
        compose.drawn("palette-part-red").assertContentDescriptionEquals("Red, removed lines and errors, #FF8689")
        compose.drawn("palette-apply").assertIsEnabled()
        compose.tap("palette-apply")
        compose.drawn("palette-failed").assertDoesNotExist()
        assertEquals(listOf(wire(harbor.colors)), h.pushes)
        assertEquals(harbor, Settings(prefs).terminalPalettes.dark.active)
        compose.drawn("palette-status").assertTextEquals("In use on every pane")
        compose.drawn("palette-harbor").assertContentDescriptionEquals("Harbor, dark look, in use")
    }

    @Test fun aBuiltInSnapshotStoredUnderAnEarlierNameIsStillThatBuiltIn() {
        val ember = terminalPresets.single { it.name == "Ember" }
        // Built-ins keep their identity by id: a later release may rename one that panes use.
        assertTrue(TerminalPalettes(dark = TerminalPaletteSlot(active = harbor.copy(name = "Old Harbor", colors = ember.colors))).write(prefs))
        val h = host(Settings(prefs))
        compose.openPalettes(fake, h)
        compose.drawn("palette-harbor").assertContentDescriptionEquals("Harbor, dark look, in use in an earlier version")
        compose.drawn("palette-current-name").assertTextEquals("Harbor")
        compose.drawn("palette-status").assertTextEquals("In use: earlier version. Panes keep it until you choose Use this look")
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun aSavedLookNamedLikeABuiltInIsRestoredByUndoAndRenamedWithoutTouchingTheBuiltIn() {
        val ember = terminalPresets.single { it.name == "Ember" }
        // Kept on read after a release added a built-in of the same name.
        assertTrue(TerminalPalettes(custom = listOf(TerminalPalette("Harbor", ember.colors))).write(prefs))
        val settings = Settings(prefs)
        val h = host(settings)
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-harbor")
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-delete")
        assertTrue(settings.terminalPalettes.custom.isEmpty())
        compose.tap("palette-undo")
        compose.drawn("palette-failed").assertDoesNotExist()
        compose.drawn("palette-snackbar-message").assertTextEquals("Restored “Harbor”")
        assertEquals(listOf(TerminalPalette("Harbor", ember.colors)), Settings(prefs).terminalPalettes.custom)
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-rename")
        compose.setName("Bay")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("Bay"), Settings(prefs).terminalPalettes.custom.map { it.name })
        compose.drawn("palette-current-name").assertTextEquals("Harbor")
        compose.drawn("palette-harbor").assertIsSelected()
        compose.tap("palette-apply")
        compose.drawn("palette-failed").assertDoesNotExist()
        assertEquals(harbor, Settings(prefs).terminalPalettes.dark.active)
        assertEquals(listOf(wire(harbor.colors)), h.pushes)
    }

    @Test fun backToThePreviousLookStaysAfterLeavingThePageAndARestartAndUndoesLikeUndo() {
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, harbor))
        val restarted = Settings(prefs)
        val h = host(restarted)
        h.onPush = { value -> assertEquals("stored before it is sent", value, Settings(prefs).terminalPalettes.dark.active.wire()) }
        compose.openPalettes(fake, h, direct = false)
        compose.drawn("palette-snackbar").assertDoesNotExist()
        compose.drawn("palette-status").assertTextEquals("In use on every pane")
        compose.drawn("palette-back").assertIsDisplayed()
            .assertContentDescriptionEquals("Back to Server colors, the look panes used before")
        compose.textInside("palette-back", "Back to Server colors").assertExists()
        val (w, hgt) = compose.boundsDp("palette-back")
        assertTrue("Back to is ${w}x$hgt dp", w >= 48f - 0.6f && hgt >= 48f - 0.6f)
        // Leaving the page and coming back keeps it.
        h.forbidTerminalText = false
        compose.drawn("settings-back").performClick()
        compose.drawn("settings-page-title").assertTextEquals("Terminal")
        compose.drawn("appearance-terminal-palette-row").performScrollTo().performClick()
        compose.waitForIdle()
        h.forbidTerminalText = true
        compose.tap("palette-back")
        assertEquals(TerminalPalette.Remote, restarted.terminalPalettes.dark.active)
        assertNull(restarted.terminalPalettes.dark.previous)
        assertEquals(TerminalPalettes(), Settings(prefs).terminalPalettes)
        assertEquals(listOf(wire(emptyList())), h.pushes)
        compose.drawn("palette-status").assertTextEquals("In use. Each pane shows its server’s own colors")
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to Server colors")
        compose.drawn("palette-back").assertDoesNotExist()
    }

    @Test fun backToNamesTheEarlierVersionWhenPanesUseANewerVersionOfTheSameLook() {
        val (earlier, saved) = earlierVersionState()
        val h = host()
        compose.openPalettes(fake, h)
        compose.drawn("palette-back").assertContentDescriptionEquals("Back to Server colors, the look panes used before")
        applySavedVersion(h, saved)
        compose.drawn("palette-back").assertContentDescriptionEquals("Back to the earlier version of A, the look panes used before")
        compose.textInside("palette-back", "Back to the earlier version of A").assertExists()
        compose.tap("palette-back")
        assertEquals(earlier, Settings(prefs).terminalPalettes.dark.active.colors)
        assertEquals(wire(earlier), h.pushes.last())
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to the earlier version of A")
        compose.drawn("palette-back").assertDoesNotExist()
    }

    @Test fun applyUndoOutlastsTryingOnAnotherLookWhileAPlainNoticeDoesNot() {
        val h = host()
        compose.openPalettes(fake, h)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-apply")
        compose.tapScrolled("palette-ember")
        compose.drawn("palette-snackbar-message").assertTextEquals("Harbor is now on every pane")
        compose.tap("palette-undo")
        active("Server colors")
        assertEquals(listOf(wire(harbor.colors), wire(emptyList())), h.pushes)
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to Server colors")
        compose.tapScrolled("palette-orchard")
        compose.drawn("palette-snackbar").assertDoesNotExist()
    }

    @Test fun recreationKeepsOpenSheetsTheirTypedNamesAndTheUndoSnackbar() {
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("A", harbor.colors)))
        val h = host()
        val restoration = StateRestorationTester(compose)
        val start = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)
        restoration.setContent {
            SettingsShellFrame(h, fake, 393, rememberSettingsSession(start), start = start, height = 894)
        }
        compose.waitForIdle()
        h.forbidTerminalText = true
        // The Save sheet with a typed name; the restored draft saves its colors.
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.scrollTap("palette-from-orchard")
        compose.tap("palette-save")
        compose.setName("Sea glass")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("palette-sheet-title").assertTextEquals("Save look")
        compose.nameInput().assertTextContains("Sea glass")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        val saved = Settings(prefs).terminalPalettes.custom.last()
        assertEquals("Sea glass", saved.name)
        assertEquals(0xFA9683, saved.colors[TerminalRole.Red.ordinal])
        // The Rename sheet with a typed name.
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-rename")
        compose.setName("Bay")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("palette-sheet-title").assertTextEquals("Rename look")
        compose.nameInput().assertTextContains("Bay")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("Bay", "Sea glass"), Settings(prefs).terminalPalettes.custom.map { it.name })
        // The Undo snackbar after Use this look.
        compose.tapScrolled("palette-ember")
        compose.tap("palette-apply")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
        compose.tap("palette-undo")
        assertEquals("Server colors", Settings(prefs).terminalPalettes.dark.active.name)
        assertEquals(2, h.pushes.size)
        assertEquals(wire(emptyList()), h.pushes.last())
    }

    @Test fun recreationKeepsTheDeleteUndoWithTheLookItsColorsAndItsPlace() {
        val ember = terminalPresets.single { it.name == "Ember" }
        val a = TerminalPalette("A", harbor.colors)
        val sea = TerminalPalette("Sea", ember.colors)
        assertTrue(fake.settings.saveTerminalPalette(a))
        assertTrue(fake.settings.saveTerminalPalette(sea))
        val h = host()
        val restoration = StateRestorationTester(compose)
        val start = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)
        restoration.setContent {
            SettingsShellFrame(h, fake, 393, rememberSettingsSession(start), start = start, height = 894)
        }
        compose.waitForIdle()
        h.forbidTerminalText = true
        // The second look, so that Undo has to put it back in its own place.
        compose.tapScrolled("palette-more-1")
        compose.tap("palette-menu-delete")
        assertEquals(listOf(a), Settings(prefs).terminalPalettes.custom)
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.drawn("palette-snackbar-message").assertTextEquals("Deleted “Sea”")
        compose.tap("palette-undo")
        compose.drawn("palette-failed").assertDoesNotExist()
        compose.drawn("palette-snackbar-message").assertTextEquals("Restored “Sea”")
        assertEquals(listOf(a, sea), Settings(prefs).terminalPalettes.custom)
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun linksUndoMoreAndMenuRowsMeetTheTouchMinimumAndCancelsChangeNothing() {
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("A", harbor.colors)))
        val h = host()
        compose.openPalettes(fake, h)
        fun atLeast48(tag: String) {
            val (w, hgt) = compose.boundsDp(tag)
            assertTrue("$tag is ${w}x$hgt dp", w >= 48f - 0.6f && hgt >= 48f - 0.6f)
        }
        compose.tapScrolled("palette-harbor")
        atLeast48("palette-show-in-use")
        compose.tap("palette-apply")
        atLeast48("palette-undo")
        atLeast48("palette-back")
        compose.tapScrolled("palette-more-0")
        atLeast48("palette-more-0")
        for (tag in listOf("palette-menu-rename", "palette-menu-delete", "palette-menu-cancel")) atLeast48(tag)
        compose.tap("palette-menu-cancel")
        compose.drawn("palette-sheet-menu").assertDoesNotExist()
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-rename")
        compose.setName("Z")
        compose.tap("palette-sheet-cancel")
        compose.drawn("palette-sheet-rename").assertDoesNotExist()
        assertEquals(listOf(TerminalPalette("A", harbor.colors)), Settings(prefs).terminalPalettes.custom)
        assertEquals(1, h.pushes.size)
    }

    @Test fun theTerminalRowNamesTheLookInUseAndTheSaveSheetsCancelSavesNothing() {
        val h = host()
        compose.openPalettes(fake, h, direct = false)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.scrollTap("palette-from-orchard")
        compose.tap("palette-save")
        compose.drawn("palette-sheet-title").assertTextEquals("Save look")
        compose.tap("palette-sheet-cancel")
        compose.drawn("palette-sheet-save").assertDoesNotExist()
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Harbor")
        assertTrue(Settings(prefs).terminalPalettes.custom.isEmpty())
        compose.tap("palette-cancel")
        compose.tap("palette-apply")
        h.forbidTerminalText = false
        compose.drawn("settings-back").performClick()
        compose.drawn("settings-page-title").assertTextEquals("Terminal")
        compose.drawn("appearance-terminal-palette-value").assertTextEquals("Harbor")
        assertEquals(listOf(wire(harbor.colors)), h.pushes)
    }

    @Test fun tryOnInTheWideLayoutKeepsBothScrollPlacesAndAStripCellOpensItsRole() {
        val h = host()
        RuntimeEnvironment.setQualifiers("w876dp-h555dp-420dpi")
        compose.openPalettes(fake, h, width = 876, height = 555, fontScale = 1.5f)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-apply")
        compose.drawn("palette-stage-scroller").performTouchInput { swipeUp() }
        compose.drawn("palette-scroller").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.drawn("palette-eclipse").performScrollTo().assertIsDisplayed()
        val stage = compose.scrollValue("palette-stage-scroller")
        val list = compose.scrollValue("palette-scroller")
        assertTrue("stage scrolled before trying on ($stage)", stage > 0f)
        assertTrue("list scrolled before trying on ($list)", list > 0f)
        compose.tap("palette-eclipse")
        compose.drawn("palette-current-name").assertTextEquals("Eclipse")
        assertEquals(stage, compose.scrollValue("palette-stage-scroller"), 0.5f)
        assertEquals(list, compose.scrollValue("palette-scroller"), 0.5f)
        compose.tapScrolled("palette-cell-green")
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Eclipse")
        compose.drawn("palette-role-name").assertTextEquals("Green")
        compose.drawn("palette-cell-green").assertContentDescriptionEquals("Green, added lines and success, #4AE896, selected")
        assertEquals(1, h.pushes.size)
    }

    /**
     * T7d D1 on the Fold8 cover in landscape at 150 %: a two-line notice, then a try-on that takes it away, then Use
     * this look with the stage at its end. The one-line snackbar is measured anew, so Adjust colors and In use stay
     * whole and tappable above it.
     */
    @Test fun useThisLookAfterATallerNoticeKeepsAdjustAndInUseClearOfTheSnackbar() {
        val where = "fold8-cover-landscape at 1.5x"
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, harbor))
        val h = host()
        RuntimeEnvironment.setQualifiers("w751dp-h475dp-420dpi")
        compose.openPalettes(fake, h, width = 751, height = 475, fontScale = 1.5f)
        compose.tapReveal("palette-adjust")
        compose.tap("palette-save")
        compose.setName("Harbor for the late night shift")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.drawn("palette-snackbar-message")
            .assertTextEquals("Saved “Harbor for the late night shift”. Panes keep their colors until you choose Use this look")
        assertEquals("the notice's lines", 2, compose.lineCount("palette-snackbar-message"))
        val notice = compose.boundsOf("palette-snackbar").height
        compose.tapScrolled("palette-ember")
        compose.drawn("palette-snackbar").assertDoesNotExist()
        compose.drawn("palette-stage-scroller").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        compose.waitForIdle()
        assertTrue("the stage scrolls on $where", compose.scrollMax("palette-stage-scroller") > 0f)
        assertEquals("the stage is at its end", compose.scrollMax("palette-stage-scroller"), compose.scrollValue("palette-stage-scroller"), 0.5f)
        // Frame by frame from the tap: the stage keeps clear of the snackbar shown now, never of the taller notice.
        // Before the new snackbar is measured the stage keeps its full height; after, it ends where the snackbar starts.
        compose.mainClock.autoAdvance = false
        compose.drawn("palette-apply").assertIsDisplayed().performClick()
        repeat(6) { frame ->
            compose.mainClock.advanceTimeByFrame()
            val bottom = compose.boundsOf("palette-scroller").bottom
            val room = bottom - compose.boundsOf("palette-stage").bottom
            val snackbar = compose.onAllNodesWithTag("palette-snackbar", useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
            val box = snackbar?.let { bottom - it.boundsInRoot.top + 16 * compose.density.density } ?: 0f
            assertTrue("frame $frame: the stage keeps $room px clear of a $box px snackbar", room < 0.5f || kotlin.math.abs(room - box) < 1f)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
        assertEquals("the snackbar's lines", 1, compose.lineCount("palette-snackbar-message"))
        assertTrue("the notice was the taller", notice > compose.boundsOf("palette-snackbar").height)
        compose.textInside("palette-apply", "In use").assertExists()
        for (tag in listOf("palette-adjust", "palette-apply")) compose.assertClearOfSnackbar(tag, where)
        compose.drawn("palette-adjust").performClick()
        compose.waitForIdle()
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Ember")
        assertEquals(listOf(wire(terminalPresets.single { it.name == "Ember" }.colors)), h.pushes)
    }

    /** T8d D2: when the snackbar goes, the wide stage reaches down to the bottom of the look list again. */
    @Test fun theWideStageGetsItsFullHeightBackWhenTheSnackbarGoes() {
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, harbor))
        val h = host()
        RuntimeEnvironment.setQualifiers("w751dp-h475dp-420dpi")
        compose.openPalettes(fake, h, width = 751, height = 475)
        val full = compose.boundsOf("palette-stage")
        assertEquals("the stage ends with the look list", compose.boundsOf("palette-scroller").bottom, full.bottom, 0.5f)
        compose.tapScrolled("palette-ember")
        compose.revealThroughScrollers("palette-apply")
        compose.tap("palette-apply")
        val snackbar = compose.boundsOf("palette-snackbar")
        assertTrue("the stage ends above the snackbar", compose.boundsOf("palette-stage").bottom <= snackbar.top)
        // Undo leaves a notice, which trying on a look takes away.
        compose.tap("palette-undo")
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to Harbor")
        compose.tapScrolled("palette-orchard")
        compose.drawn("palette-snackbar").assertDoesNotExist()
        val stage = compose.boundsOf("palette-stage")
        assertEquals("the stage's full height", full.height, stage.height, 0.5f)
        assertEquals("the stage ends with the look list", compose.boundsOf("palette-scroller").bottom, stage.bottom, 0.5f)
        assertEquals(2, h.pushes.size)
    }

    @Test fun aWindowTooShortForTheStageAndARowOfLooksGivesEachHalf() {
        val h = host()
        RuntimeEnvironment.setQualifiers("w555dp-h300dp-420dpi")
        compose.openPalettes(fake, h, width = 555, height = 300)
        fun heightDp(tag: String) = compose.boundsOf(tag).height / compose.density.density
        val stage = heightDp("palette-stage-scroller")
        // The look list with the divider above it.
        val looks = heightDp("palette-scroller") + 1f
        assertTrue("the stage keeps half of the room: $stage dp over $looks dp", stage >= looks - 1f)
        val name = compose.drawn("palette-current-name").fetchSemanticsNode()
        assertEquals("the stage shows its name whole", name.size.height.toFloat(), name.boundsInRoot.height, 1f)
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun theWarningLineWrapsAtDoubleSizeTextSoNoPartIsCut() {
        val h = host()
        RuntimeEnvironment.setQualifiers("w360dp-h780dp-420dpi")
        compose.openPalettes(fake, h, width = 360, height = 780, fontScale = 2f)
        compose.tapScrolled("palette-ember")
        for (tag in listOf("palette-part-yellow", "palette-part-selection", "palette-part-foreground-changes")) {
            compose.assertWhole(tag, "phone-360 at 2.0x")
            val (w, hgt) = compose.boundsDp(tag)
            assertTrue("$tag is ${w}x$hgt dp", w >= 24f - 0.6f && hgt >= 24f - 0.6f)
        }
        assertTrue(h.pushes.isEmpty())
    }

    /**
     * Fold8 F1 and B1 from the narrowest phone the app supports: the grid fits the sample card at every width, at 1x
     * and 1.5x, and in Adjust each cell and each role's control is at least 48 dp each way.
     */
    @Test fun theSampleGridFitsItsCardFrom320dpUp() {
        RuntimeEnvironment.setQualifiers("w480dp-h780dp-420dpi")
        val h = host()
        val size = androidx.compose.runtime.mutableStateOf(320 to 1f)
        val start = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, size.value.second)) {
                SettingsShellFrame(h, fake, size.value.first, rememberSettingsSession(start), start = start, height = 780)
            }
        }
        compose.waitForIdle()
        fun sweep(view: String, title: String, min: Float) {
            for (scale in listOf(1f, 1.5f)) for (w in listOf(320, 333, 347, 360, 375, 393, 411, 432, 456, 480, 544, 555)) {
                compose.runOnIdle { size.value = w to scale }
                compose.waitForIdle()
                compose.drawn(if (view == "Adjust") "palette-adjust-title" else "palette-current-name").assertTextEquals(title)
                compose.assertGridInsideSample(min, "$view at $w dp, ${scale}x")
                if (view == "Adjust") compose.assertEveryRoleHasA48dpControl("$view at $w dp, ${scale}x")
            }
        }
        compose.tapScrolled("palette-ember")
        sweep("Try-on", "Ember", 24f)
        compose.tapReveal("palette-adjust")
        sweep("Adjust", "Adjusting a copy of Ember", 48f)
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun contrastMarksShowOnSuggestionsChipsStripAndAlsoCheckWithTheirSpokenNames() {
        val h = host()
        compose.openPalettes(fake, h, appearance = lightAppearance)
        compose.tapScrolled("palette-paper")
        compose.tap("palette-adjust")
        fun inside(tag: String, mark: String) =
            compose.onNode(hasTestTag(mark) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
        fun said(tag: String) = compose.drawn(tag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        // The untouched copy: Harbor's light text is too hard to read on Paper's white; no warning anywhere.
        compose.drawn("palette-from-harbor").performScrollTo()
            .assertContentDescriptionEquals("Harbor’s text, #DCEAF6, too hard to read")
        inside("palette-from-harbor", "palette-mark-block").assertExists()
        compose.drawn("palette-legend-warn").assertDoesNotExist()
        compose.drawn("palette-chip-mark-foreground").assertDoesNotExist()
        compose.drawn("palette-cell-warn-red").assertDoesNotExist()
        val alsoCheck = SemanticsMatcher("an Also check link") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("palette-also-") == true
        }
        compose.onAllNodes(alsoCheck, useUnmergedTree = true).assertCountEquals(0)
        // Blocked text marks its chip.
        compose.hexField("#777777")
        inside("palette-chip-foreground", "palette-chip-mark-foreground").assertExists()
        compose.drawn("palette-chip-foreground").assertContentDescriptionEquals("Text, normal text, #777777, too hard to read, selected")
        compose.hexField("#181818")
        compose.drawn("palette-chip-mark-foreground").assertDoesNotExist()
        // A hard-to-see red marks its strip cell, its lighter shades with the legend, and other looks' reds.
        compose.tap("palette-cell-red")
        compose.hexField("#A0A0A0")
        inside("palette-cell-red", "palette-cell-warn-red").assertExists()
        compose.drawn("palette-cell-red").assertContentDescriptionEquals("Red, removed lines and errors, #A0A0A0, hard to see, selected")
        compose.drawn("palette-legend-warn").performScrollTo().assertIsDisplayed()
        compose.textInside("palette-legend-warn", "Hard to see").assertExists()
        inside("palette-shade-6", "palette-mark-warn").assertExists()
        assertTrue(said("palette-shade-6"), said("palette-shade-6").let { it.startsWith("Red, lighter 3, #") && it.endsWith(", hard to see") })
        inside("palette-shade-0", "palette-mark-warn").assertDoesNotExist()
        inside("palette-from-harbor", "palette-mark-warn").assertExists()
        compose.drawn("palette-from-harbor").assertContentDescriptionEquals("Harbor’s red, #FF8689, hard to see")
        // Another hard-to-see role is offered under Also check, by name and ratio, and selects that role.
        compose.scrollTap("palette-chip-cursor")
        compose.hexField("#EEEEEE")
        inside("palette-chip-cursor", "palette-chip-mark-cursor").assertExists()
        compose.drawn("palette-chip-cursor").assertContentDescriptionEquals("Cursor, where your typing goes, #EEEEEE, hard to see, selected")
        compose.drawn("palette-also-red").performScrollTo()
            .assertContentDescriptionEquals("Red, hard to see, ${ratioText(terminalContrast(0xA0A0A0, 0xFFFFFF))}")
        compose.tap("palette-also-red")
        compose.drawn("palette-role-name").assertTextEquals("Red")
        compose.drawn("palette-also-cursor").performScrollTo()
            .assertContentDescriptionEquals("Cursor, hard to see, ${ratioText(terminalContrast(0xEEEEEE, 0xFFFFFF))}")
        compose.drawn("palette-also-red").assertDoesNotExist()
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun nameFieldsTakeAnyScriptWhileTheHexFieldAsksForAscii() {
        lateinit var view: View
        val h = host()
        compose.openPalettes(fake, h, onView = { view = it })
        fun editor(): EditorInfo = compose.runOnIdle {
            EditorInfo().also { assertNotNull("an input session is open", view.onCreateInputConnection(it)) }
        }
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.drawn("palette-hex-field").performScrollTo().performClick()
        compose.waitForIdle()
        assertNotEquals("the hex field asks for ASCII", 0, editor().imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII)
        compose.tap("palette-save")
        compose.nameInput().performClick()
        compose.waitForIdle()
        val save = editor()
        assertEquals(InputType.TYPE_CLASS_TEXT, save.inputType and InputType.TYPE_MASK_CLASS)
        assertEquals("the Save name asks for no ASCII keyboard", 0, save.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII)
        compose.setName("바다")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.tapScrolled("palette-more-0")
        compose.tap("palette-menu-rename")
        compose.nameInput().performClick()
        compose.waitForIdle()
        val rename = editor()
        assertEquals(InputType.TYPE_CLASS_TEXT, rename.inputType and InputType.TYPE_MASK_CLASS)
        assertEquals("the Rename name asks for no ASCII keyboard", 0, rename.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII)
        assertEquals(listOf("바다"), Settings(prefs).terminalPalettes.custom.map { it.name })
    }

    private val paper get() = terminalPresets.single { it.name == "Paper" }
    private val linen get() = terminalPresets.single { it.name == "Linen" }
    /** The app resolving to Light, as Auto does on a light system: the page opens on the Light slot (#1116). */
    private val lightAppearance get() = AppAppearance(AppColorScheme.Light, isDark = false)

    /** Each slot holds a look of its family, so the two name different looks. */
    private fun bothSlotsHoldALook() {
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Light, paper))
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, harbor))
    }

    @Test fun theSegmentsNameEachSlotsLookAndTheListShowsOnlyTheShownSlotsFamily() {
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("Day", paper.colors)))
        assertTrue(fake.settings.saveTerminalPalette(TerminalPalette("Night", harbor.colors)))
        bothSlotsHoldALook()
        val h = host()
        // The app resolves to Dark, so the page opens on the Dark slot.
        compose.openPalettes(fake, h)
        compose.segment("dark").assertIsSelected()
        compose.segment("light").assertIsNotSelected()
        // Each segment's look is named under it for the eye; a screen reader hears a slot's look from the stage's heading.
        for ((choice, name) in listOf("dark" to "Harbor", "light" to "Paper")) {
            val caption = compose.drawn("palette-slot-look-$choice").fetchSemanticsNode().config
            assertEquals("$choice caption", name, caption[ShownText])
            assertFalse("$choice caption is silent", caption.contains(SemanticsProperties.Text) || caption.contains(SemanticsProperties.ContentDescription))
        }
        compose.drawn("palette-section-default").assertExists()
        compose.drawn("palette-section-dark").assertExists()
        compose.drawn("palette-section-light").assertDoesNotExist()
        compose.drawn("palette-harbor").assertContentDescriptionEquals("Harbor, dark look, in use")
        compose.drawn("palette-eclipse").assertExists()
        compose.drawn("palette-paper").assertDoesNotExist()
        compose.drawn("palette-linen").assertDoesNotExist()
        compose.drawn("palette-saved-0").assertContentDescriptionEquals("Night, saved look")
        compose.drawn("palette-saved-1").assertDoesNotExist()
        compose.drawn("palette-server-note").assertDoesNotExist()

        compose.tapSegment("light")
        compose.segment("light").assertIsSelected()
        compose.segment("dark").assertIsNotSelected()
        compose.drawn("palette-current-name").assertTextEquals("Paper")
        compose.drawn("palette-status").assertTextEquals("In use on every pane when the app is Light")
        compose.drawn("palette-section-light").assertExists()
        compose.drawn("palette-section-dark").assertDoesNotExist()
        compose.drawn("palette-paper").assertContentDescriptionEquals("Paper, light look, in use")
        compose.drawn("palette-harbor").assertDoesNotExist()
        compose.drawn("palette-saved-0").assertContentDescriptionEquals("Day, saved look")
        compose.drawn("palette-saved-1").assertDoesNotExist()
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun aNoteUnderTheListExplainsServerColorsWhileTheShownSlotHoldsThem() {
        val h = host()
        compose.openPalettes(fake, h)
        compose.drawn("palette-server-note").assertTextEquals(
            "Uses the colors the Rex server sends for each pane, which may not match this appearance.",
        )
        assertTrue("the note is under the list's looks", compose.laidOut("palette-server-note").top >= compose.laidOut("palette-section-dark").bottom)
        compose.tapScrolled("palette-ember")
        compose.tap("palette-apply")
        compose.drawn("palette-server-note").assertDoesNotExist()
        compose.tapSegment("light")
        compose.drawn("palette-status").assertTextEquals("In use when the app is Light. Each pane shows its server’s own colors")
        compose.drawn("palette-server-note").assertExists()
        // Back to returns Dark to Server colors, and the note is back under its list.
        compose.tapSegment("dark")
        compose.tap("palette-back")
        compose.drawn("palette-server-note").assertExists()
        assertEquals(listOf(wire(terminalPresets.single { it.name == "Ember" }.colors), wire(emptyList())), h.pushes)
    }

    @Test fun aNoteUnderTheListSaysProgramsWithTheirOwnBackgroundKeepTheirColorsForEveryLook() {
        val note = "Programs that set their own background, like btop with its theme background on, keep their colors."
        val h = host()
        compose.openPalettes(fake, h)
        // While the shown slot holds Server colors, it is under the note about them.
        compose.drawn("palette-program-note").assertTextEquals(note)
        assertTrue("the note is under the Server colors note", compose.laidOut("palette-program-note").top >= compose.laidOut("palette-server-note").bottom)
        // A slot that holds a Velo look shows it too, under the list's looks.
        compose.tapScrolled("palette-ember")
        compose.tap("palette-apply")
        compose.drawn("palette-server-note").assertDoesNotExist()
        compose.drawn("palette-program-note").assertTextEquals(note)
        assertTrue("the note is under the list's looks", compose.laidOut("palette-program-note").top >= compose.laidOut("palette-section-dark").bottom)
    }

    @Test fun useThisLookBackToAndUndoActOnTheShownSlotAndOnlyTheAppsOwnSlotReachesThePanes() {
        val h = host()
        compose.openPalettes(fake, h)
        compose.tapSegment("light")
        compose.drawn("palette-status").assertTextEquals("In use when the app is Light. Each pane shows its server’s own colors")
        compose.tapScrolled("palette-paper")
        compose.drawn("palette-status").assertTextEquals("Trying on. Light still uses Server colors")
        compose.tap("palette-apply")
        // Stored for Light alone: the panes draw with Dark's look, so nothing is sent.
        active("Paper", PaletteSlot.Light)
        active("Server colors")
        assertTrue(h.pushes.isEmpty())
        compose.drawn("palette-status").assertTextEquals("In use on every pane when the app is Light")
        compose.drawn("palette-snackbar-message").assertTextEquals("Paper is set for Light")
        compose.drawn("palette-back").assertContentDescriptionEquals("Back to Server colors, the look Light used before")
        compose.tap("palette-back")
        active("Server colors", PaletteSlot.Light)
        compose.drawn("palette-back").assertDoesNotExist()
        assertTrue(h.pushes.isEmpty())
        // The snackbar's Undo goes with the apply it names, whichever slot is shown when it is tapped.
        compose.tapScrolled("palette-paper")
        compose.tap("palette-apply")
        compose.tapSegment("dark")
        compose.drawn("palette-snackbar-message").assertTextEquals("Paper is set for Light")
        compose.tap("palette-undo")
        active("Server colors", PaletteSlot.Light)
        compose.drawn("palette-snackbar-message").assertTextEquals("Back to Server colors")
        assertTrue(h.pushes.isEmpty())
        // Dark is the app's appearance: applying there reaches the panes, and its Undo does too.
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-apply")
        assertEquals(listOf(wire(harbor.colors)), h.pushes)
        compose.drawn("palette-snackbar-message").assertTextEquals("Harbor is now on every pane")
        compose.tap("palette-undo")
        assertEquals(listOf(wire(harbor.colors), wire(emptyList())), h.pushes)
        active("Server colors")
        active("Server colors", PaletteSlot.Light)
    }

    @Test fun inALightAppThePageOpensOnLightAndWhatIsAppliedThereReachesThePanes() {
        val h = host()
        compose.openPalettes(fake, h, appearance = lightAppearance)
        compose.segment("light").assertIsSelected()
        compose.drawn("palette-section-light").assertExists()
        compose.drawn("palette-section-dark").assertDoesNotExist()
        compose.tapScrolled("palette-linen")
        compose.tap("palette-apply")
        assertEquals(listOf(wire(linen.colors)), h.pushes)
        active("Linen", PaletteSlot.Light)
        compose.drawn("palette-snackbar-message").assertTextEquals("Linen is now on every pane")
        // Dark is the other slot here: its look is set without reaching the panes.
        compose.tapSegment("dark")
        compose.drawn("palette-status").assertTextEquals("In use when the app is Dark. Each pane shows its server’s own colors")
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-apply")
        assertEquals(listOf(wire(linen.colors)), h.pushes)
        compose.drawn("palette-snackbar-message").assertTextEquals("Harbor is set for Dark")
        compose.drawn("palette-back").assertContentDescriptionEquals("Back to Server colors, the look Dark used before")
        active("Harbor", PaletteSlot.Dark)
    }

    @Test fun theTerminalRowNamesTheLookOfTheSlotsOfTheAppsOwnAppearance() {
        bothSlotsHoldALook()
        val h = host()
        compose.openPalettes(fake, h, direct = false, appearance = lightAppearance)
        compose.segment("light").assertIsSelected()
        h.forbidTerminalText = false
        compose.drawn("settings-back").performClick()
        compose.drawn("settings-page-title").assertTextEquals("Terminal")
        compose.drawn("appearance-terminal-palette-value").assertTextEquals("Paper")
    }

    @Test fun anEditedLookThatTurnsToTheOtherFamilySaysSoAndIsSavedIntoThatFamilysList() {
        val day = TerminalPalette("Day", paper.colors)
        assertTrue(fake.settings.saveTerminalPalette(day))
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Light, day))
        val h = host()
        compose.openPalettes(fake, h)
        compose.tapSegment("light")
        compose.tapScrolled("palette-saved-0")
        compose.tap("palette-adjust")
        compose.drawn("palette-family-note").assertDoesNotExist()
        compose.textInside("palette-save", "Save…").assertExists()
        // Paper's white behind Ember's text is a dark look.
        compose.scrollTap("palette-chip-foreground")
        compose.hexField("#FFE7D1")
        compose.scrollTap("palette-chip-background")
        compose.hexField("#271819")
        compose.drawn("palette-family-note").assertTextEquals("This theme is now Dark")
        compose.textInside("palette-save", "Save as Dark theme").assertExists()
        compose.tap("palette-save")
        compose.nameInput().assertTextContains("Day")
        compose.drawn("palette-sheet-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        // Saved in place as a dark look: the page follows it into Dark's list, and Light keeps the look it had.
        compose.segment("dark").assertIsSelected()
        compose.drawn("palette-status").assertTextEquals("Trying on. Panes still use Server colors")
        compose.textInside("palette-saved-0", "Day").assertExists()
        val turned = Settings(prefs).terminalPalettes.custom.single()
        assertEquals("Day", turned.name)
        assertEquals(0x271819, turned.colors[TerminalRole.Background.ordinal])
        assertEquals(paper.colors, Settings(prefs).terminalPalettes.light.active.colors)
        compose.tapSegment("light")
        compose.drawn("palette-saved-0").assertDoesNotExist()
        compose.drawn("palette-current-name").assertTextEquals("Day")
        // The earlier Day is still Light's look, and nothing offers the dark Day to Light.
        compose.drawn("palette-status").assertTextEquals("In use on every pane when the app is Light")
        compose.drawn("palette-apply").assertIsNotEnabled()
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun recreationKeepsTheSlotThePersonPicked() {
        val h = host()
        val restoration = StateRestorationTester(compose)
        val start = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)
        restoration.setContent {
            SettingsShellFrame(h, fake, 393, rememberSettingsSession(start), start = start, height = 894)
        }
        compose.waitForIdle()
        h.forbidTerminalText = true
        compose.tapSegment("light")
        compose.tapScrolled("palette-linen")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.segment("light").assertIsSelected()
        compose.drawn("palette-linen").performScrollTo().assertIsSelected()
        compose.drawn("palette-current-name").assertTextEquals("Linen")
        compose.drawn("palette-section-dark").assertDoesNotExist()
        active("Server colors")
    }

    // #1313: closing the settings asks first while colors were changed and not saved.

    private val paletteStart = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.TerminalPalette)

    private fun openToClose(width: Int, inSheet: Boolean = false): () -> Int {
        var closes = 0
        val h = host()
        compose.setContent {
            SettingsShellFrame(h, fake, width, rememberSettingsSession(paletteStart), start = paletteStart, onClose = { closes++ }, inSheet = inSheet)
        }
        compose.waitForIdle()
        return { closes }
    }

    private fun changeRed() {
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.hexField("#FF5C5C")
    }

    private fun asks() = compose.onAllNodesWithTag("settings-discard-title", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun theCloseButtonAsksBeforeItDropsChangedColorsAndDiscardCloses() {
        val closes = openToClose(393)
        changeRed()
        compose.tap("settings-close")
        assertTrue(asks())
        assertEquals(0, closes())
        compose.tap("settings-discard-cancel")
        assertFalse(asks())
        compose.drawn("palette-hex-field").assertTextContains("#FF5C5C")
        compose.tap("settings-close")
        compose.tap("settings-discard-confirm")
        assertEquals(1, closes())
        assertFalse(asks())
    }

    @Test fun nothingChangedOrCanceledClosesWithoutAQuestion() {
        val closes = openToClose(393)
        compose.tapScrolled("palette-harbor")
        compose.tap("palette-part-red")
        compose.tap("settings-close")
        assertEquals(1, closes())
        compose.hexField("#FF5C5C")
        compose.tap("palette-cancel")
        compose.tap("settings-close")
        assertEquals(2, closes())
        assertFalse(asks())
    }

    @Test fun changedColorsAreAskedAboutFromAnotherPageTooAndKeepEditingReturnsToThem() {
        val closes = openToClose(393)
        changeRed()
        compose.onAllNodes(isRoot()).onFirst().pressEscape()
        compose.waitForIdle()
        compose.drawn("settings-page-title").assertTextEquals("Terminal")
        assertFalse(asks())
        compose.tap("settings-close")
        assertTrue(asks())
        assertEquals(0, closes())
        compose.tap("settings-discard-cancel")
        compose.drawn("settings-page-title").assertTextEquals("Terminal palette")
        compose.drawn("palette-hex-field").assertTextContains("#FF5C5C")
    }

    @Test fun escapeAtTheTopOfTheSettingsAsksToo() {
        var closes = 0
        compose.setContent {
            SettingsShellFrame(host(), fake, 393, rememberSettingsSession(SettingsRoute()).apply { unsavedColors = true }, onClose = { closes++ })
        }
        compose.waitForIdle()
        compose.onAllNodes(isRoot()).onFirst().pressEscape()
        compose.waitForIdle()
        assertTrue(asks())
        assertEquals(0, closes)
        compose.tap("settings-discard-confirm")
        assertEquals(1, closes)
    }

    @Config(qualifiers = "w900dp-h894dp-420dpi")
    @Test fun aTapBesideTheSheetAndBackAtTheTopAskToo() {
        val closes = openToClose(UnfoldedWidth, inSheet = true)
        changeRed()
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        // Back in a page goes to its category; at the top it would close.
        repeat(2) { compose.runOnUiThread { (sheet as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
        assertTrue(asks())
        assertEquals(0, closes())
        compose.tap("settings-discard-cancel")
        compose.onNode(isRoot() and hasAnyDescendant(hasTestTag("settings-sheet"))).performTouchInput { click(androidx.compose.ui.geometry.Offset(4f, centerY)) }
        compose.waitForIdle()
        assertTrue(asks())
        assertEquals(0, closes())
    }

    @Test fun aRestoredSettingsStillAsksWhileAnotherPageIsOpen() {
        val restoration = StateRestorationTester(compose)
        var closes = 0
        val h = host()
        restoration.setContent { SettingsShellFrame(h, fake, 393, rememberSettingsSession(paletteStart), start = paletteStart, onClose = { closes++ }) }
        compose.waitForIdle()
        changeRed()
        compose.onAllNodes(isRoot()).onFirst().pressEscape()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.tap("settings-close")
        assertTrue(asks())
        assertEquals(0, closes)
    }
}

/** The approved mockup postures at 100%: adjust fits without scrolling; hit areas meet 24/48 dp. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class)
class TerminalPaletteLayoutTest(private val posture: String, private val width: Int, private val height: Int) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(RuntimeEnvironment.getApplication())

    private fun open(fontScale: Float = 1f): PaletteHost {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-420dpi")
        val h = PaletteHost(fake)
        compose.openPalettes(fake, h, width, height, fontScale = fontScale)
        return h
    }

    @Test fun adjustFitsWithoutScrollingAtNormalType() {
        open()
        val root = compose.onRoot().fetchSemanticsNode()
        assertEquals(width * compose.density.density, root.size.width.toFloat(), 1f)
        assertEquals(height * compose.density.density, root.size.height.toFloat(), 1f)
        compose.tapScrolled("palette-ember")
        compose.tap("palette-adjust")
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Ember")
        compose.drawn("palette-adjust-scroll").assertExists()
        assertEquals("details fit without scrolling on $posture", 0f, compose.scrollMax("palette-adjust-scroll"), 0.5f)
        if (compose.onAllNodesWithTag("palette-adjust-left", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
            assertEquals("sample and chips fit without scrolling on $posture", 0f, compose.scrollMax("palette-adjust-left"), 0.5f)
        }
        for (tag in listOf("palette-preview", "palette-chip-foreground", "palette-role-name", "palette-role-note", "palette-shades-label", "palette-from-label", "palette-cancel", "palette-save")) {
            compose.drawn(tag).assertIsDisplayed()
        }
        compose.drawn("palette-from-paper").assertIsDisplayed()
    }

    @Test fun samplePartsCardsAndAdjustControlsMeetMinimumHitAreas() {
        open()
        val minPart = 24.dp.value
        val minTouch = 48.dp.value
        for (tag in partTags + cellTags) {
            val (w, hgt) = compose.boundsDp(tag)
            assertTrue("$tag width $w dp on $posture", w >= minPart - 0.6f)
            assertTrue("$tag height $hgt dp on $posture", hgt >= minPart - 0.6f)
        }
        val (cardW, cardH) = compose.boundsDp("palette-remote")
        assertTrue("look card ${cardW}x$cardH", cardW >= minTouch - 0.6f && cardH >= minTouch - 0.6f)
        compose.tapScrolled("palette-ember")
        compose.tap("palette-adjust")
        for (tag in chipTags + cellTags) {
            val (w, hgt) = compose.boundsDp(tag)
            assertTrue("$tag ${w}x$hgt dp on $posture", w >= minTouch - 0.6f && hgt >= minTouch - 0.6f)
        }
        compose.scrollTap("palette-from-orchard")
        val (sw, sh) = compose.boundsDp("palette-shade-3")
        assertTrue("shade swatch ${sw}x$sh", sw >= minTouch - 0.6f && sh >= minTouch - 0.6f)
        val (rw, rh) = compose.boundsDp("palette-reset")
        assertTrue("reset swatch ${rw}x$rh", rw >= minTouch - 0.6f && rh >= minTouch - 0.6f)
        for (tag in listOf("palette-cancel", "palette-save")) {
            val (_, hgt) = compose.boundsDp(tag)
            assertTrue("$tag height $hgt", hgt >= minTouch - 0.6f)
        }
    }

    @Test fun largeTypeKeepsActionsPinnedAndSampleVisible() {
        open(fontScale = 1.5f)
        compose.tapScrolled("palette-ember")
        compose.tap("palette-adjust")
        compose.drawn("palette-preview").assertIsDisplayed()
        compose.drawn("palette-cancel").assertIsDisplayed()
        compose.drawn("palette-save").assertIsDisplayed()
        val cancelBefore = compose.drawn("palette-cancel").getUnclippedBoundsInRoot()
        val previewBefore = compose.drawn("palette-preview").getUnclippedBoundsInRoot()
        assertTrue("actions stay inside the window", cancelBefore.bottom.value <= height + 0.5f)
        compose.drawn("palette-adjust-scroll").performTouchInput { swipeUp() }
        compose.waitForIdle()
        val cancelAfter = compose.drawn("palette-cancel").getUnclippedBoundsInRoot()
        val previewAfter = compose.drawn("palette-preview").getUnclippedBoundsInRoot()
        assertEquals("Cancel stays pinned at 150% on $posture", cancelBefore.top.value, cancelAfter.top.value, 0.5f)
        assertEquals("Save stays pinned at 150% on $posture", cancelBefore.bottom.value, cancelAfter.bottom.value, 0.5f)
        assertEquals("Sample stays visible at 150% on $posture", previewBefore.top.value, previewAfter.top.value, 0.5f)
        compose.drawn("palette-preview").assertIsDisplayed()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}x{2}dp")
        fun postures(): List<Array<Any>> = listOf(
            arrayOf<Any>("cover-portrait", 555, 876), arrayOf<Any>("cover-landscape", 876, 555),
            arrayOf<Any>("inner-portrait", 520, 1000), arrayOf<Any>("inner-landscape", 535, 780),
        )
    }
}

/** The palette page at 150% text on a phone portrait and the short landscape viewport (T8-20). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class)
class TerminalPaletteLargeTypeTest(private val name: String, private val width: Int, private val height: Int) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(RuntimeEnvironment.getApplication())

    @Test fun largeTypeFlowStaysReachableAndPinned() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-420dpi")
        val h = PaletteHost(fake)
        compose.openPalettes(fake, h, width, height, fontScale = 1.5f)
        val minTouch = 48.dp.value
        val (cardW, cardH) = compose.boundsDp("palette-remote")
        assertTrue("card ${cardW}x$cardH", cardW >= minTouch - 0.6f && cardH >= minTouch - 0.6f)
        compose.drawn("palette-preview").assertIsDisplayed()
        compose.drawn("palette-apply").assertExists()
        compose.drawn("palette-adjust").assertExists()
        // Try on and adjust.
        compose.tapScrolled("palette-ember")
        compose.drawn("palette-preview").assertIsDisplayed()
        compose.tapReveal("palette-adjust")
        // Chips and the strip's cells are 48 dp each way.
        for (tag in chipTags + cellTags) {
            val (w, hgt) = compose.boundsDp(tag)
            assertTrue("$tag ${w}x$hgt on $name", w >= minTouch - 0.6f && hgt >= minTouch - 0.6f)
        }
        compose.assertEveryRoleHasA48dpControl(name)
        compose.drawn("palette-preview").assertIsDisplayed()
        compose.drawn("palette-cancel").assertIsDisplayed()
        compose.drawn("palette-save").assertIsDisplayed()
        val cancelTop = compose.drawn("palette-cancel").getUnclippedBoundsInRoot().top
        // Pick Red from the strip, enter an invalid hex, see the error node.
        compose.tapReveal("palette-cell-red")
        compose.hexField("#12345")
        compose.drawn("palette-role-note").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Enter 6 hex digits, like #FF897B. The sample keeps the last valid color.")
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.hexField("#FF5C5C")
        compose.drawn("palette-role-note").assertTextEquals("Readable on this background: 5.6:1")
        compose.drawn("palette-save").assertIsEnabled()
        // Blocked Text and Fix Text to save stay reachable at large type.
        compose.scrollTap("palette-chip-foreground")
        compose.hexField("#6E5550")
        compose.drawn("palette-role-note").performScrollTo().assertIsDisplayed()
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.scrollTap("palette-chip-background")
        compose.drawn("palette-fix-text").assertIsDisplayed()
        compose.tap("palette-fix-text")
        compose.scrollTap("palette-fix")
        compose.drawn("palette-save").assertIsEnabled()
        // Cancel and Save stay pinned while the details scroll at 150%.
        compose.drawn("palette-adjust-scroll").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertEquals("Cancel stays pinned at 150% on $name", cancelTop.value,
            compose.drawn("palette-cancel").getUnclippedBoundsInRoot().top.value, 0.5f)
        compose.drawn("palette-preview").assertIsDisplayed()
        // Save sheet stays usable at 150%.
        compose.tap("palette-save")
        compose.drawn("palette-sheet-title").assertTextEquals("Save look")
        compose.drawn("palette-name-field").performScrollTo().assertIsDisplayed()
        compose.drawn("palette-name-error").assertDoesNotExist()
        compose.drawn("palette-sheet-cancel").assertIsDisplayed()
        compose.drawn("palette-sheet-confirm").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals("Ember copy", Settings(fake.context.getSharedPreferences("fidelity-settings", Context.MODE_PRIVATE)).terminalPalettes.custom.single().name)
        // Apply and Undo at 150% landscape and portrait.
        compose.tapScrolled("palette-ember")
        compose.tapReveal("palette-apply")
        compose.waitForIdle()
        compose.drawn("palette-snackbar").assertIsDisplayed()
        assertEquals("Ember", fake.settings.terminalPalettes.dark.active.name)
        compose.drawn("palette-undo").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals("Server colors", fake.settings.terminalPalettes.dark.active.name)
        assertTrue(h.pushes.isNotEmpty())
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}x{2}dp")
        fun windows(): List<Array<Any>> = listOf(
            arrayOf<Any>("phone-portrait", 393, 894), arrayOf<Any>("landscape", 780, 360),
        )
    }
}

/**
 * Real windows the mockup postures miss (T8b N5, T7b R6 and R7, T7c C1, Fold8 F1 and F2), at 100% and 150% text: the
 * Fold8 cover in landscape, a 360 dp phone, a top/bottom split on the cover, a phone in landscape and a bar phone
 * (411 x 914 dp) both ways. Every stage and adjust control can be brought into view whole and clear of what is drawn
 * over it, no sample part is cut to nothing, the look list keeps room for a row and Cancel and Save stay pinned.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class)
class TerminalPaletteWindowTest(
    private val name: String, private val width: Int, private val height: Int, private val fontScale: Float,
) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(RuntimeEnvironment.getApplication())
    private val where get() = "$name at ${fontScale}x"

    /** Brings [tag] into view, then no ancestor may clip it: it is drawn whole, not only partly. */
    private fun whole(tag: String) = compose.assertWhole(tag, where)

    /** [tag] is drawn whole where it is now, without scrolling, and no part of it lies under the snackbar. */
    private fun clearOfSnackbar(tag: String) = compose.assertClearOfSnackbar(tag, where)

    /** [tag] is at least [min] dp wide and at least [tall] dp tall. */
    private fun atLeast(tag: String, min: Float, tall: Float = min) {
        val (w, h) = compose.boundsDp(tag)
        assertTrue("$tag is ${w}x$h dp on $where", w >= min - 0.6f && h >= tall - 0.6f)
    }

    /**
     * Fold8 F2, the wide layout, without scrolling: the stage shows [look]'s name whole, at least a line of its
     * sample, and Adjust colors and Use this look whole (bounds in the root are clipped to the window), at least
     * 48 dp tall and clear of the snackbar when one shows.
     */
    private fun stageShowsTheLookAndItsActions(look: String, step: String) {
        val at = "$step on $where"
        compose.drawn("palette-current-name").assertTextEquals(look)
        val snackbar = compose.onAllNodesWithTag("palette-snackbar", useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
        for (tag in listOf("palette-current-name", "palette-adjust", "palette-apply")) {
            val node = compose.drawn(tag).fetchSemanticsNode()
            val shown = node.boundsInRoot
            assertEquals("$tag shown whole across, $at", node.size.width.toFloat(), shown.width, 1f)
            assertEquals("$tag shown whole down, $at", node.size.height.toFloat(), shown.height, 1f)
            if (snackbar != null) compose.assertNotUnder(tag, snackbar.boundsInRoot, "the snackbar", at)
        }
        for (tag in listOf("palette-adjust", "palette-apply")) atLeast(tag, 48f)
        val sample = compose.boundsOf("palette-preview").height / compose.density.density
        assertTrue("the sample shows $sample dp, $at", sample >= 24f)
    }

    @Test fun stageAndAdjustControlsAreReachableWholeAndTheLooksKeepARow() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-420dpi")
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.name == "Harbor" }))
        val h = PaletteHost(fake)
        compose.openPalettes(fake, h, width, height, fontScale = fontScale)
        compose.tapScrolled("palette-ember")
        compose.drawn("palette-current-name").assertTextEquals("Ember")
        // The look list keeps room for a row of looks, and the look just tried stays tappable.
        val list = compose.drawn("palette-scroller").fetchSemanticsNode().boundsInRoot.height / compose.density.density
        assertTrue("the look list is $list dp tall on $where", list >= 140f)
        val card = compose.drawn("palette-ember").fetchSemanticsNode().boundsInRoot.height / compose.density.density
        assertTrue("the tried look shows $card dp on $where", card >= 48f)
        for (tag in listOf("palette-current-name", "palette-status", "palette-show-in-use", "palette-back", "palette-adjust", "palette-apply")) {
            whole(tag)
        }
        for (tag in partTags - "palette-part-background" + cellTags) {
            whole(tag)
            atLeast(tag, 24f)
        }
        compose.tapReveal("palette-adjust")
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Ember")
        whole("palette-cancel")
        whole("palette-save")
        val cancelTop = compose.drawn("palette-cancel").fetchSemanticsNode().boundsInRoot.top
        // Cancel and Save are drawn over whatever scrolls under them: a control brought into view is clear of them.
        val cancel = compose.boundsOf("palette-cancel")
        val save = compose.boundsOf("palette-save")
        val bar = androidx.compose.ui.geometry.Rect(
            minOf(cancel.left, save.left), minOf(cancel.top, save.top), maxOf(cancel.right, save.right), maxOf(cancel.bottom, save.bottom),
        )
        for (tag in listOf("palette-adjust-title", "palette-hex-field", "palette-role-note", "palette-shades-label", "palette-from-label", "palette-from-paper")) {
            whole(tag)
            compose.assertNotUnder(tag, bar, "Cancel and Save", where)
        }
        for (tag in partTags - "palette-part-background") {
            whole(tag)
            atLeast(tag, 24f)
            compose.assertNotUnder(tag, bar, "Cancel and Save", where)
        }
        for (tag in chipTags + cellTags) {
            whole(tag)
            atLeast(tag, 48f)
            compose.assertNotUnder(tag, bar, "Cancel and Save", where)
        }
        compose.assertEveryRoleHasA48dpControl(where)
        whole("palette-cancel")
        whole("palette-save")
        assertEquals("Cancel stays pinned on $where", cancelTop, compose.drawn("palette-cancel").fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals("Harbor", fake.settings.terminalPalettes.dark.active.name)
        assertTrue(h.pushes.isEmpty())
    }

    @Test fun aSecondUseThisLookKeepsAdjustAndUseThisLookClearOfTheSnackbar() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-420dpi")
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.name == "Harbor" }))
        val h = PaletteHost(fake)
        compose.openPalettes(fake, h, width, height, fontScale = fontScale)
        compose.tapScrolled("palette-ember")
        compose.revealThroughScrollers("palette-apply")
        compose.tap("palette-apply")
        compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
        // Right after the tap, without scrolling: both buttons stay whole and clear of the snackbar.
        for (tag in listOf("palette-adjust", "palette-apply")) clearOfSnackbar(tag)
        // Trying on another look keeps the Undo snackbar. Back to, Adjust colors and Use this look can each be brought
        // into view whole beside it, with their labels uncut, and they work.
        compose.tapScrolled("palette-orchard")
        compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
        for (tag in listOf("palette-back", "palette-adjust", "palette-apply")) {
            whole(tag)
            clearOfSnackbar(tag)
        }
        for ((tag, label) in listOf("palette-adjust" to "Adjust colors", "palette-apply" to "Use this look")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.textInside(tag, label).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            // Centred text is laid out across the whole width, so `hasVisualOverflow` reports a narrower label as
            // cut; what cuts a label is an ellipsis or a line that does not fit down.
            val text = layouts.single()
            assertFalse(
                "$label is cut on $where: ${text.lineCount} lines in ${text.size}, down ${text.didOverflowHeight}",
                text.didOverflowHeight || (0 until text.lineCount).any { text.isLineEllipsized(it) },
            )
        }
        compose.drawn("palette-apply").performClick()
        compose.waitForIdle()
        assertEquals("Orchard", fake.settings.terminalPalettes.dark.active.name)
        compose.drawn("palette-snackbar-message").assertTextEquals("Orchard is now on every pane")
        whole("palette-adjust")
        clearOfSnackbar("palette-adjust")
        compose.drawn("palette-adjust").performClick()
        compose.waitForIdle()
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Orchard")
        assertEquals(2, h.pushes.size)
    }

    /** T8d D3: a page restored with the snackbar showing keeps the stage where it was; it is not scrolled again. */
    @Test fun recreationWithTheSnackbarShowingKeepsTheStageWhereItWas() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-420dpi")
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.name == "Harbor" }))
        val h = PaletteHost(fake)
        val restoration = StateRestorationTester(compose)
        compose.openPalettes(fake, h, width, height, fontScale = fontScale, restoration = restoration)
        compose.tapScrolled("palette-ember")
        compose.revealThroughScrollers("palette-apply")
        compose.tap("palette-apply")
        fun restoredInPlace(tag: String) {
            val stage = compose.scrollValue("palette-stage-scroller")
            val before = compose.boundsOf(tag)
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
            assertEquals("the stage's scroll place on $where", stage, compose.scrollValue("palette-stage-scroller"), 0.5f)
            val after = compose.boundsOf(tag)
            assertEquals("$tag top after recreation on $where", before.top, after.top, 0.5f)
            assertEquals("$tag bottom after recreation on $where", before.bottom, after.bottom, 0.5f)
        }
        // Right after Use this look, and again with the stage scrolled back to its top.
        restoredInPlace("palette-apply")
        compose.revealThroughScrollers("palette-current-name")
        restoredInPlace("palette-current-name")
        compose.tap("palette-undo")
        assertEquals("Harbor", fake.settings.terminalPalettes.dark.active.name)
        assertEquals(2, h.pushes.size)
    }

    /**
     * Fold8 F1, F2 and B1. In Browse, Try-on and Adjust, also with the last cell selected and marked and with Text
     * blocked, the sample's 16 colors lie inside its card, equally wide and at least 24 dp each way (48 dp while
     * adjusting, where each role also keeps a 48 dp control). In the wide layout, after each look tapped, with and
     * without a snackbar, the stage shows the look's name, part of its sample and both actions whole without
     * scrolling, and they work from there.
     */
    @Test fun theGridFitsTheSampleAndAWideStageShowsTheLookWithItsActions() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-420dpi")
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.name == "Harbor" }))
        val h = PaletteHost(fake)
        compose.openPalettes(fake, h, width, height, fontScale = fontScale)
        val wide = width >= 700
        fun action(tag: String) = if (wide) compose.tap(tag) else compose.tapReveal(tag)
        compose.assertGridInsideSample(24f, "Browse on $where")
        if (wide) stageShowsTheLookAndItsActions("Harbor", "Browse")
        compose.tapScrolled("palette-ember")
        compose.assertGridInsideSample(24f, "Try-on on $where")
        if (wide) stageShowsTheLookAndItsActions("Ember", "Try-on")
        // Use this look leaves an Undo snackbar, which trying on another look keeps.
        action("palette-apply")
        compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
        if (wide) stageShowsTheLookAndItsActions("Ember", "after Use this look")
        compose.tapScrolled("palette-orchard")
        compose.drawn("palette-snackbar-message").assertTextEquals("Ember is now on every pane")
        compose.assertGridInsideSample(24f, "Try-on with the snackbar on $where")
        if (wide) stageShowsTheLookAndItsActions("Orchard", "Try-on with the snackbar")
        action("palette-adjust")
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Orchard")
        compose.assertGridInsideSample(48f, "Adjust on $where")
        compose.assertEveryRoleHasA48dpControl("Adjust on $where")
        // The last column selected, with its ring and its hard-to-see mark.
        compose.tapReveal("palette-cell-bright-white")
        compose.hexField("#556655")
        compose.drawn("palette-cell-bright-white").assertContentDescriptionEquals("Bright white, brightest text, #556655, hard to see, selected")
        val mark = compose.laidOut("palette-cell-warn-bright-white")
        val card = compose.laidOut("palette-preview")
        assertTrue("the mark $mark lies inside the sample card $card on $where", card.contains(mark.topLeft) && card.contains(mark.bottomRight))
        compose.assertGridInsideSample(48f, "Adjust with the last cell selected on $where")
        compose.assertEveryRoleHasA48dpControl("Adjust with the last cell selected on $where")
        // Text too hard to read blocks saving, as in the Fold8 capture.
        compose.scrollTap("palette-chip-foreground")
        compose.hexField("#11201B")
        compose.drawn("palette-save").assertIsNotEnabled()
        compose.assertGridInsideSample(48f, "Adjust with Text blocked on $where")
        compose.assertEveryRoleHasA48dpControl("Adjust with Text blocked on $where")
        assertEquals("Ember", fake.settings.terminalPalettes.dark.active.name)
        assertEquals(1, h.pushes.size)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}x{2}dp at {3}x")
        fun windows(): List<Array<Any>> = listOf(
            Triple("fold8-cover-landscape", 751, 475), Triple("phone-360", 360, 780), Triple("cover-top-bottom-split", 555, 430),
            Triple("phone-landscape", 780, 360), Triple("bar-portrait", 411, 914), Triple("bar-landscape", 914, 411),
        ).flatMap { (name, w, h) -> listOf(1f, 1.5f).map { arrayOf<Any>(name, w, h, it) } }
    }
}

/**
 * Fold8 F3. With the keyboard up the window is short ([down] dp tall shrunk to [up] dp, as `adjustResize` does). While
 * the hex field has focus and its value blocks saving or earns a warning, the role row, the reason and its fix stay
 * whole in view above Cancel and Save: as typed, after Done, and when the keyboard rises over a field focused on such
 * a value.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class)
class TerminalPaletteKeyboardTest(
    private val name: String, private val width: Int, private val down: Int, private val up: Int, private val fontScale: Float,
) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(RuntimeEnvironment.getApplication())
    private val where get() = "$name at ${fontScale}x"

    /**
     * Without scrolling: the field keeps focus, and the role row, [reason] and [fix] are drawn whole above Cancel and
     * Save; the sample's 16 colors still fit its card (Fold8 F1).
     */
    private fun reasonInView(step: String, reason: String, fix: String) {
        val at = "$step on $where"
        compose.drawn("palette-hex-field").assertIsFocused()
        assertTrue("the reason on $at: ${compose.drawn("palette-role-note").fetchSemanticsNode().config[SemanticsProperties.Text]}",
            compose.drawn("palette-role-note").fetchSemanticsNode().config[SemanticsProperties.Text].single().text.startsWith(reason))
        compose.textInside("palette-fix", fix).assertExists()
        val bar = minOf(compose.boundsOf("palette-cancel").top, compose.boundsOf("palette-save").top)
        for (tag in listOf("palette-role-row", "palette-role-note", "palette-fix")) {
            val node = compose.drawn(tag).fetchSemanticsNode()
            val shown = node.boundsInRoot
            assertEquals("$tag shown whole across, $at", node.size.width.toFloat(), shown.width, 1f)
            assertEquals("$tag shown whole down, $at", node.size.height.toFloat(), shown.height, 1f)
            assertTrue("$tag $shown ends above Cancel and Save at $bar, $at", shown.bottom <= bar + 0.5f)
        }
        compose.assertGridInsideSample(48f, at)
        compose.assertEveryRoleHasA48dpControl(at)
    }

    @Test fun theReasonSaveIsOffAndItsFixStayInViewWhileTyping() {
        RuntimeEnvironment.setQualifiers("w${width}dp-h${down}dp-420dpi")
        assertTrue(fake.settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.name == "Ember" }))
        val h = PaletteHost(fake)
        val tall = androidx.compose.runtime.mutableIntStateOf(down)
        var focus: androidx.compose.ui.focus.FocusManager? = null
        compose.openPalettes(fake, h, width, down, fontScale = fontScale, tall = tall, onFocusManager = { focus = it })
        fun keyboard(shown: Boolean) {
            tall.intValue = if (shown) up else down
            compose.waitForIdle()
        }
        val field = compose.drawn("palette-hex-field")
        compose.tapReveal("palette-adjust")
        compose.drawn("palette-adjust-title").assertTextEquals("Adjusting a copy of Ember")
        compose.drawn("palette-role-name").assertTextEquals("Text")
        // Typed with the keyboard up: Text as dark as the background blocks saving.
        field.performScrollTo().requestFocus()
        keyboard(shown = true)
        field.performTextReplacement("#271819")
        compose.waitForIdle()
        compose.drawn("palette-save").assertIsNotEnabled()
        reasonInView("typing", "Too hard to read", "Make readable")
        field.performImeAction()
        compose.waitForIdle()
        reasonInView("after Done", "Too hard to read", "Make readable")
        // The keyboard goes and the field loses focus; focused again, the keyboard rises over it.
        compose.runOnIdle { focus!!.clearFocus() }
        keyboard(shown = false)
        compose.revealThroughScrollers("palette-chip-foreground")
        field.performScrollTo().requestFocus()
        keyboard(shown = true)
        reasonInView("focused again", "Too hard to read", "Make readable")
        // A Cursor as dark as the background earns a warning; it can still be saved.
        compose.runOnIdle { focus!!.clearFocus() }
        keyboard(shown = false)
        compose.tapReveal("palette-chip-foreground")
        compose.hexField("#FFE7D1")
        compose.runOnIdle { focus!!.clearFocus() }
        compose.tapReveal("palette-chip-cursor")
        compose.revealThroughScrollers("palette-chip-cursor")
        field.performScrollTo().requestFocus()
        keyboard(shown = true)
        field.performTextReplacement("#3A2A2B")
        compose.waitForIdle()
        compose.drawn("palette-save").assertIsEnabled()
        reasonInView("a Cursor warning", "Hard to see", "Make clearer")
        assertEquals("Ember", fake.settings.terminalPalettes.dark.active.name)
        assertTrue(h.pushes.isEmpty())
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}x{2}dp keyboard up {3}dp at {4}x")
        fun windows(): List<Array<Any>> = listOf(
            // The tablet's Settings dialog as captured (818 dp wide, 443 dp tall over the keyboard), a 600 x 360 dp
            // window the keyboard has already shrunk, and the Fold8 cover in landscape under a 200 dp keyboard.
            listOf<Any>("tablet-dialog", 818, 760, 443), listOf<Any>("short-600x360", 600, 360, 360),
            listOf<Any>("fold8-cover-landscape", 751, 475, 275),
        ).flatMap { w -> listOf(1f, 1.5f).map { (w + it).toTypedArray() } }
    }
}
