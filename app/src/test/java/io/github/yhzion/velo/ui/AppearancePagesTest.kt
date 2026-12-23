package io.github.yhzion.velo.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaletteSlot
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.cellLineHeight
import io.github.yhzion.velo.effectiveLineHeight
import io.github.yhzion.velo.terminalPresets
import kotlin.math.ceil
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.provider.Settings.Global
import android.view.KeyEvent
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import io.github.yhzion.velo.AppAppearance
import io.github.yhzion.velo.AppColorScheme
import io.github.yhzion.velo.LocalAppAppearance
import io.github.yhzion.velo.ui.theme.VeloPalettes

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w900dp-h894dp-420dpi")
class AppearancePagesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext())
    private var width by mutableIntStateOf(FoldedWidth)
    private lateinit var session: SettingsSession
    private val pushes = mutableListOf<Pair<String, Any>>()

    private val padding = mutableListOf<Float>()

    private var paneScale by mutableStateOf<Float?>(1f)
    private var textScale by mutableFloatStateOf(1f)

    private fun show(category: SettingsCategory = SettingsCategory.Workspace) {
        val density = compose.density
        val host = object : SettingsHost by fake {
            override fun pushDisplay() { padding += panePaddingDp(fake.settings.paneStyle) }
            override fun pushSetting(key: String, value: Any) { pushes += key to value }
            override fun focusedPaneText(): PaneText? {
                val zoom = paneScale ?: return null
                val px = fake.settings.fontSize * (density.density * textScale)
                return PaneText(px * zoom, IntSize(840, 1230))
            }
        }
        compose.setContent {
            session = rememberSettingsSession(SettingsRoute(category))
            CompositionLocalProvider(LocalDensity provides Density(density.density, textScale)) {
                SettingsShellFrame(host, fake, width, session)
            }
        }
    }

    /** 720 until New Sessions joined the Terminal page (#1335): a heading and a field with two lines under it, 180 dp. */
    private val TerminalLimit = 860.dp

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    private fun checkPage(page: String, endTag: String, first: String, vararg others: String) {
        fun height(group: String) = tag("$group-header").getUnclippedBoundsInRoot().height
        for (group in others) assertEquals(group, 8f, (height(group) - height(first)).value, .5f)
        val content = tag("$page-content").getUnclippedBoundsInRoot()
        val last = tag(endTag).getUnclippedBoundsInRoot().bottom
        assertEquals("$page bottom margin", 24f, (content.bottom - last).value, .5f)
        println("$page at 393dp Medium: ${content.height}")
        // 960 until Tint with theme added its row to the Appearance card (#1115), 1030 until Confirm before closing
        // added its own above Undo Close lasts (#1333).
        val limit = if (page == "workspace") 1090.dp else TerminalLimit
        assertTrue("$page $content", content.height <= limit)
    }

    private fun uncut(options: String, names: List<String>) {
        for (name in names) {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag(options)), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            assertFalse("$name in $options", layout.isLineEllipsized(layout.lineCount - 1))
        }
    }

    @Test fun bothPagesFitAtCoverWidthWithTheirShortChoicesBesideTheLabel() {
        show()
        fun beside(name: String, control: String = "options") {
            val label = tag("$name-label").getUnclippedBoundsInRoot()
            val end = tag("$name-$control").getUnclippedBoundsInRoot()
            println("$name: $label beside $end")
            assertTrue(name, label.right <= end.left && label.top < end.bottom && label.bottom > end.top)
        }
        compose.runOnIdle {
            fake.settings.saveRailSwitchAction(RailSwitchAction.LongPressSidebar)
            fake.settings.saveRailPosition(RailPosition.Dynamic)
        }
        checkPage("workspace", "workspace-undo-group", "appearance-interface", "workspace-layout", "workspace-overview", "workspace-panes", "workspace-undo")
        tag("workspace-rail-switch-action-row").assertIsDisplayed()
        beside("appearance-size")
        beside("appearance-pane-style")
        beside("workspace-rail-position")
        uncut("workspace-undo-close-menu", listOf(fake.settings.undoCloseLasts.label))
        tag("appearance-highlight-row").assertDoesNotExist()
        compose.onNodeWithText("Highlight color").assertDoesNotExist()
        beside("workspace-overview")
        tag("workspace-overview-row").assertExists()
        tag("workspace-minimized-row").assertDoesNotExist()
        tag("workspace-keep-screen-on-row").assertDoesNotExist()
        compose.onNodeWithContentDescription("Grid").performClick()
        assertEquals(OverviewLayout.Grid, fake.settings.overviewLayout)
        tag("workspace-customize-tabs-row").performClick()
        tag("workspace-overview").assertDoesNotExist()
        beside("appearance-icon-color", "menu")
        beside("appearance-shell-theme", "menu")
        uncut("appearance-icon-color-menu", listOf(fake.settings.tabIconColorMode.label))
        uncut("appearance-shell-theme-menu", listOf(fake.settings.shellIconTheme.label))
        beside("workspace-last-tab")
        uncut("workspace-last-tab-options", LastTabClose.entries.map { it.label })
        compose.onNode(isSelectable() and hasContentDescription("Keep")).assertIsSelected()
        compose.onNode(isSelectable() and hasContentDescription("Close")).performClick()
        assertEquals(OverviewLayout.Grid, fake.settings.overviewLayout)
        assertEquals(LastTabClose.CloseSession, fake.settings.lastTabClose)
        tag("settings-back").performClick()
        tag("workspace-customize-panes-row").performClick()
        beside("workspace-minimized", "menu")
        tag("workspace-auto-balance-row").assertIsDisplayed()
        tag("settings-back").performClick()
        tag("settings-page-title").assertTextEquals("Interface")
        compose.runOnIdle { session.select(SettingsCategory.About) }
        val kept = fake.settings.keepScreenOn
        tag("workspace-keep-screen-on-row").performScrollTo().performClick()
        assertEquals(!kept, fake.settings.keepScreenOn)
        compose.runOnIdle {
            fake.settings.saveCursorStyle(CursorStyle.Underline)
            fake.settings.saveFont(TerminalFont.bundled.maxBy { it.label.length })
            fake.settings.saveBoldBright(BoldBright.Light)
            session.select(SettingsCategory.Terminal)
        }
        checkPage("terminal", "terminal-new-sessions-group", "appearance-terminal", "terminal-colors", "terminal-cursor", "terminal-new-sessions")
        tag("remotes-program-copy-row").assertDoesNotExist()
        // Device and imported font names can be longer than any of the bundled families.
        compose.runOnIdle { fake.settings.saveFont(fake.settings.font.copy(label = "Monospace Extended ".repeat(7))) }
        tag("appearance-font-value").assertTextEquals(fake.settings.font.label)
        checkPage("terminal", "terminal-new-sessions-group", "appearance-terminal", "terminal-colors", "terminal-cursor", "terminal-new-sessions")
        beside("appearance-bold-bright", "menu")
        uncut("appearance-bold-bright-menu", listOf(fake.settings.boldBright.label))
        tag("appearance-font-grid").assertExists()
        beside("appearance-font-size", "slider")
        beside("appearance-line-height", "slider")
        assertTrue(pushes.isEmpty())
        assertTrue(padding.isEmpty())
    }

    @Test fun terminalFitsAtMaximumFontSizeWithAndWithoutAFocusedPane() {
        fake.settings.saveFontSize(24f)
        fake.settings.saveCursorStyle(CursorStyle.Underline)
        fake.settings.saveBoldBright(BoldBright.Light)
        show(SettingsCategory.Terminal)
        val density = compose.density
        assertEquals(2.625f, density.density, 0f)
        assertEquals(1f, density.fontScale, 0f)
        val font = TerminalFont.JETBRAINS
        val line = cellLineHeight(fake.rasterizer.regularFaceOf(font))
        val targets = listOf("appearance-font-row", "appearance-font-size-slider", "appearance-line-height-slider",
            "appearance-terminal-palette-row", "appearance-text-contrast-row", "appearance-bold-bright-menu", "appearance-cursor-row")
        for (long in listOf(false, true)) {
            val areas = mutableMapOf<String, Int>()
            for (zoom in listOf(null, 1f, 2f, HostConnection.MAX_SCALE)) {
                compose.runOnIdle {
                    paneScale = zoom
                    fake.settings.saveFont(if (long) font.copy(label = "Monospace Extended ".repeat(7)) else font)
                }
                val name = "Terminal 393dp Medium at 24, zoom=$zoom long=$long"
                tag("appearance-font-value").assertTextEquals(fake.settings.font.label)
                val preview = tag("appearance-font-sample").assertContentDescriptionEquals("Preview of ${fake.settings.font.label} at 24")
                if (zoom == null) tag("appearance-font-grid").assertDoesNotExist()
                else tag("appearance-font-grid").assertIsDisplayed()
                val sample = compose.textLayout("appearance-font-lines")
                assertEquals(2, sample.lineCount)
                assertFalse(name, sample.hasVisualOverflow)
                val px = 24f * density.density * (zoom ?: 1f)
                assertEquals(name, ceil(px * effectiveLineHeight(line, 1f)), with(density) { sample.layoutInput.style.lineHeight.toPx() }, .01f)
                val height = tag("terminal-content").getUnclippedBoundsInRoot().height
                println("$name: $height, preview ${preview.getUnclippedBoundsInRoot().height}")
                assertTrue("$name: $height", height <= TerminalLimit)
                for (id in targets) {
                    val target = tag(id).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).fetchSemanticsNode()
                    assertEquals("$name $id clipped", target.size.height.toFloat(), target.boundsInRoot.height, 1f)
                    assertEquals("$name $id clipped", target.size.width.toFloat(), target.boundsInRoot.width, 1f)
                    val area = target.size.width * target.size.height
                    assertTrue("$name $id lost tap area", area >= areas.getOrPut(id) { area })
                }
            }
        }
        assertTrue(pushes.isEmpty())
    }

    @Test fun zoomedSlidersKeepKeyboardFocusAcrossTheWidthBoundary() = changePlacement(resize = true)

    @Test fun zoomedSlidersKeepKeyboardFocusWhenTextGrowsAndShrinks() = changePlacement(resize = false)

    private fun changePlacement(resize: Boolean) {
        paneScale = 2f
        show()
        tag("settings-back").performClick()
        tag("settings-nav-terminal").performClick()
        fun checkPlacement(beside: Boolean) {
            val sample = tag("appearance-font-sample").getUnclippedBoundsInRoot()
            val group = tag("appearance-terminal-group").getUnclippedBoundsInRoot()
            assertEquals(beside, sample.left >= group.right)
            if (!beside) {
                assertTrue(sample.top >= tag("appearance-font-size-slider").getUnclippedBoundsInRoot().bottom)
                assertTrue(sample.bottom <= tag("appearance-line-height-slider").getUnclippedBoundsInRoot().top)
            }
        }
        checkPlacement(true)
        for (font in listOf(true, false)) {
            val slider = tag(if (font) "appearance-font-size-slider" else "appearance-line-height-slider")
            slider.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            for (beside in listOf(false, true)) {
                compose.runOnIdle {
                    if (resize) width = if (beside) 393 else 391
                    else textScale = if (beside) 1f else 1.1f
                }
                checkPlacement(beside)
                val before = if (font) fake.settings.fontSize else fake.settings.lineHeightScale
                val count = pushes.size
                slider.assertIsFocused().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                slider.performKeyPress(hardwareKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                slider.performKeyPress(hardwareKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
                compose.waitForIdle()
                assertEquals(count + 1, pushes.size)
                if (font) {
                    assertEquals(before + 1f, fake.settings.fontSize, 0f)
                    assertEquals("fontSize" to fake.settings.fontSize, pushes.last())
                } else {
                    assertEquals(before + .1f, fake.settings.lineHeightScale, .001f)
                    assertEquals("fontLineHeight" to effectiveLineHeight(fake.rasterizer.lineHeight, fake.settings.lineHeightScale), pushes.last())
                }
            }
        }
    }

    @Test fun zoomedTypographyKeepsTheTracksStillAndShowsBothLinesAtMaximumSpacing() {
        paneScale = HostConnection.MAX_SCALE
        show(SettingsCategory.Terminal)
        val size = tag("appearance-font-size-slider")
        val start = size.getUnclippedBoundsInRoot()
        for (value in listOf(8f, 24f)) {
            size.performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
            assertEquals(start, size.getUnclippedBoundsInRoot())
            assertEquals("fontSize" to value, pushes.last())
        }
        val spacing = tag("appearance-line-height-slider")
        val before = spacing.getUnclippedBoundsInRoot()
        spacing.performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
        assertEquals(before, spacing.getUnclippedBoundsInRoot())
        val sample = compose.textLayout("appearance-font-lines")
        assertEquals(2, sample.lineCount)
        assertFalse(sample.hasVisualOverflow)
        val height = tag("terminal-content").getUnclippedBoundsInRoot().height
        println("Terminal 393dp Medium at max spacing: $height")
        assertTrue("Terminal at max spacing: $height", height <= TerminalLimit)
    }

    @Test fun terminalGroupsUseTheSharedHeadingsAndThePaletteIsARowOfItsCard() {
        show(SettingsCategory.Terminal)
        val sample = tag("appearance-font-sample").getUnclippedBoundsInRoot()
        val lines = tag("appearance-font-lines").getUnclippedBoundsInRoot()
        assertEquals("glyph sample vertical padding", 6f, (lines.top - sample.top).value, 0.8f)
        // The first heading is the page's shorter one (35 dp at Medium) and the others the shared 43 dp, as on every
        // other category; each heading sits right over its own card (#1150).
        val first = tag("appearance-terminal-header").getUnclippedBoundsInRoot().height
        assertEquals("first heading", 35f, first.value, .5f)
        for (group in listOf("terminal-colors", "terminal-cursor", "terminal-new-sessions")) {
            val heading = tag("$group-header").getUnclippedBoundsInRoot()
            val card = tag("$group-group").getUnclippedBoundsInRoot()
            assertEquals("$group heading", 43f, heading.height.value, .5f)
            assertEquals("$group card under its heading", heading.bottom.value, card.top.value, .5f)
        }
        val colors = tag("terminal-colors-group").getUnclippedBoundsInRoot()
        val palette = tag("appearance-terminal-palette-row").getUnclippedBoundsInRoot()
        assertEquals("palette is the first row of Colors", colors.top.value, palette.top.value, .5f)
        assertEquals("palette row starts at the card's edge", colors.left.value, palette.left.value, .5f)
        assertEquals("palette row ends at the card's edge", colors.right.value, palette.right.value, .5f)
        assertTrue("palette row keeps a full row: ${palette.height}", palette.height >= 48.dp)
        tag("appearance-terminal-palette-value").assertTextEquals("Server colors")
    }

    @Test fun theExistingPaneStylePushesPaddingAndAllFourCornersRemainLocal() {
        show()
        assertTrue(padding.isEmpty())
        for (style in listOf("compact", "comfortable")) {
            compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag("appearance-pane-style-$style")), true).performClick()
            assertEquals(style, fake.settings.paneStyle)
        }
        assertEquals(listOf(6f, 10f), padding)
        tag("workspace-customize-panes-row").performClick()
        assertTrue(BalanceNoticeText.contains("Customize panes"))
        assertNull(fake.settings.capsuleCorner)
        for (corner in listOf(DefaultCapsuleCorner) + CapsuleCorner.entries.filter { it != DefaultCapsuleCorner }) {
            tag("workspace-minimized-menu").performClick()
            compose.onNode(isSelectable() and hasText(corner.label)).performClick()
            if (corner == DefaultCapsuleCorner) assertNull(fake.settings.capsuleCorner)
            else assertEquals(corner, fake.settings.capsuleCorner)
        }
        assertTrue(pushes.isEmpty())
    }

    @Test fun theFontSizeTrackHoldsStillAcrossNineAndTenAtTheWrappingBoundary() {
        var scale by mutableFloatStateOf(1.5f)
        compose.setContent {
            val route = rememberSettingsSession(SettingsRoute(SettingsCategory.Terminal))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale), LocalSettingsSession provides route) {
                VeloTheme(UiSize.Medium) {
                    Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) { TerminalSettings(fake) }
                }
            }
        }
        val slider = tag("appearance-font-size-slider")
        fun at(size: Int) = slider.performSemanticsAction(SemanticsActions.SetProgress) { it(size.toFloat()) }
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, size.toString())).getUnclippedBoundsInRoot().also {
                println("Font size $size at ${scale}x: $it")
            }
        // At the boundary, a single digit would leave room alongside the label but two would not.
        for (factor in listOf(1.5f, 1.45f, 1f)) {
            compose.runOnIdle { scale = factor }
            val nine = at(9)
            assertEquals("9 to 10 at $factor", nine, at(10))
            assertEquals("10 to 9 at $factor", nine, at(9))
            val label = tag("appearance-font-size-label").getUnclippedBoundsInRoot()
            if (factor == 1f) assertTrue(nine.left >= label.right)
            else assertTrue("$factor: $label above $nine", nine.top >= label.bottom)
        }
    }

    @Test fun bothSlidersUseTheWholeLineAtDoubleTextSize() {
        var size by mutableStateOf(UiSize.Medium)
        compose.setContent {
            val route = rememberSettingsSession(SettingsRoute(SettingsCategory.Terminal))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f), LocalSettingsSession provides route) {
                VeloTheme(size) {
                    Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) { TerminalSettings(fake) }
                }
            }
        }
        for (ui in listOf(UiSize.Medium, UiSize.Large)) {
            compose.runOnIdle { size = ui }
            uncut("appearance-bold-bright-menu", listOf(fake.settings.boldBright.label))
            val sample = tag("appearance-font-sample").getUnclippedBoundsInRoot()
            for (part in listOf("font-size", "line-height")) {
                val slider = tag("appearance-$part-slider").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
                println("$ui 2x $part ${slider.right - slider.left} $slider")
                assertEquals(sample.left, slider.left)
                assertEquals(sample.right, slider.right)
                assertTrue(slider.right - slider.left >= 320.dp)
                for (word in listOf("label", "value")) {
                    assertTrue(tag("appearance-$part-$word").getUnclippedBoundsInRoot().bottom <= slider.top)
                }
            }
        }
    }

    @Test fun theSessionAndUndoChoicesStayReadableAtDoubleTextSize() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                VeloTheme(UiSize.Medium) {
                    Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) {
                        InterfaceSettings(fake, rememberSettingsSession())
                        CustomizeTabs(fake.settings)
                    }
                }
            }
        }
        uncut("workspace-last-tab-options", LastTabClose.entries.map { it.label })
        uncut("workspace-undo-close-menu", listOf(fake.settings.undoCloseLasts.label))
    }

    @Test fun theSmallWorkspaceChoicesKeepFullTouchTargets() {
        compose.setContent {
            VeloTheme(UiSize.Small) {
                Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) {
                    InterfaceSettings(fake, rememberSettingsSession())
                    CustomizeTabs(fake.settings)
                }
            }
        }
        tag("workspace-undo-close-menu").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        for (group in listOf("overview", "rail-position", "last-tab")) {
            val cells = compose.onAllNodes(isSelectable() and hasAnyAncestor(hasTestTag("workspace-$group-options")), useUnmergedTree = true)
            val count = cells.fetchSemanticsNodes().size
            assertTrue(count >= 2)
            for (i in 0 until count) {
                println("Small $group $i: ${cells[i].getUnclippedBoundsInRoot()}")
                cells[i].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            }
        }
    }

    @Test fun iconMenusStayLocalAndKeepBothChoicesAfterFolding() {
        show()
        compose.onNodeWithContentDescription("Grid").performClick()
        assertEquals(OverviewLayout.Grid, fake.settings.overviewLayout)
        tag("workspace-customize-tabs-row").performClick()
        tag("appearance-icon-color-menu").performScrollTo().performClick()
        tag("appearance-icon-color-activePanes").performClick()
        tag("appearance-shell-theme-menu").performScrollTo().performClick()
        tag("appearance-shell-theme-accent").performClick()
        assertTrue(pushes.isEmpty())
        for (w in listOf(UnfoldedWidth, FoldedWidth)) {
            compose.runOnIdle { width = w }
            assertEquals(OverviewLayout.Grid, fake.settings.overviewLayout)
            tag("appearance-icon-color-menu").performScrollTo().assertIsDisplayed()
            tag("appearance-shell-theme-menu").performScrollTo().assertIsDisplayed()
            uncut("appearance-icon-color-menu", listOf("For active panes"))
            uncut("appearance-shell-theme-menu", listOf("Accent color"))
        }
        assertEquals("activePanes", fake.settings.tabIconColorMode.saved)
        assertEquals("accent", fake.settings.shellIconTheme.saved)
        assertTrue(pushes.isEmpty())
    }

    @Test fun overviewVisibilitySwitchesDefaultOffAndToggleLocally() {
        show()
        tag("workspace-overview-new-tab-card-row").performScrollTo().assertIsOff().performClick()
        tag("workspace-overview-new-tab-card-row").assertIsOn()
        assertEquals(true, fake.settings.overviewNewTabCard)
        assertEquals(false, fake.settings.overviewNewSessionChip)
        tag("workspace-overview-new-session-chip-row").performScrollTo().assertIsOff().performClick()
        tag("workspace-overview-new-session-chip-row").assertIsOn()
        assertEquals(true, fake.settings.overviewNewSessionChip)
        assertTrue(pushes.isEmpty())
    }

    /** #1115, #1188: the switch saves on this phone alone, is disabled and shows off while the appearance uses Server colors, and names why. */
    @Test fun tintWithThemeSavesLocallyAndNamesServerColors() {
        show()
        val settings = fake.settings
        assertTrue(settings.tintWithTheme)
        val row = "appearance-tint-with-theme-row"
        tag(row).performScrollTo().assertIsOff().assertIsNotEnabled()
        tag("appearance-tint-with-theme-label").assertTextEquals("Tint with theme")
        // A new installation has Server colors in both slots: the look has no colors to give, and the switch does not flip.
        tag("appearance-tint-with-theme-caption").assertTextEquals(TintServerColorsNote)
        tag(row).performClick().assertIsOff()
        assertTrue(settings.tintWithTheme)
        // The row follows the slot of the appearance the app resolves to now: Dark, as a composition without one starts.
        assertTrue(settings.applyTerminalPalette(PaletteSlot.Light, terminalPresets.single { it.id == "linen" }))
        tag("appearance-tint-with-theme-caption").assertTextEquals(TintServerColorsNote)
        tag(row).assertIsOff().assertIsNotEnabled()
        assertTrue(settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.id == "eclipse" }))
        tag(row).assertIsOn().assertIsEnabled()
        tag("appearance-tint-with-theme-caption").assertTextEquals(TintCaption)
        tag(row).performClick().assertIsOff()
        assertFalse(settings.tintWithTheme)
        tag(row).performClick().assertIsOn()
        assertTrue(settings.tintWithTheme)
        assertTrue(pushes.isEmpty())
        assertTrue(settings.undoTerminalPalette(PaletteSlot.Dark))
        tag("appearance-tint-with-theme-caption").assertTextEquals(TintServerColorsNote)
        // The saved choice stays on, but the disabled switch shows what applies now: off, as Server colors has nothing to tint.
        tag(row).assertIsOff().assertIsNotEnabled()
        assertEquals(true, settings.tintWithTheme)
    }
    @Test fun openingCursorSendsNothingAndChangingMotionPushesTheEffectiveSwitch() {
        val resolver = fake.context.contentResolver
        Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        show(SettingsCategory.Terminal)
        tag("appearance-cursor-row").performClick()
        tag("appearance-cursor-smooth-row").assertIsOn()
        assertTrue(pushes.isEmpty())
        compose.runOnIdle {
            Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 0f)
            resolver.notifyChange(Global.getUriFor(Global.ANIMATOR_DURATION_SCALE), null)
        }
        compose.waitForIdle()
        assertEquals(listOf(CURSOR_SETTING to cursorSetting(fake.settings, 0f)), pushes)
        assertTrue(fake.settings.cursorSmooth)
        tag("appearance-cursor-smooth-row").performSemanticsAction(SemanticsActions.RequestFocus)
        tag("appearance-cursor-smooth-row").pressEscape()
        tag("appearance-cursor-row").assertIsDisplayed()
        tag("settings-page-title").assertTextEquals("Terminal")
    }

    @Test fun aFailedFontPreviewSaysWhyInsteadOfAnnouncingASample() {
        fake.settings.saveFont(TerminalFont("missing", "Lost", true, assets = listOf("missing.ttf")))
        show(SettingsCategory.Terminal)
        val node = tag("appearance-font-sample").assertContentDescriptionEquals("Velo couldn't load the preview of Lost.")
        assertEquals(LiveRegionMode.Polite, node.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
    }

    @Test fun theFontSizePreviewStaysOnTheTerminalsBlackInLight() {
        // The preview is a pane on the terminal's black, which the app's appearance never changes (#1113).
        compose.setContent {
            session = rememberSettingsSession(SettingsRoute(SettingsCategory.Terminal))
            CompositionLocalProvider(LocalAppAppearance provides AppAppearance(AppColorScheme.Light, isDark = false)) {
                SettingsShellFrame(fake, fake, width, session)
            }
        }
        val sample = tag("appearance-font-sample").captureToImage().toPixelMap().buffer
        val fill = sample.toList().groupingBy { it }.eachCount().maxBy { it.value }.key
        assertEquals(VeloPalettes.dark.backdrop.surface.toArgb(), fill)
    }
}
