package io.github.yhzion.velo.ui

import android.app.Application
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
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.TerminalFont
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextLayoutResult

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
class AppearancePagesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext())
    private var width by mutableIntStateOf(FoldedWidth)
    private lateinit var session: SettingsSession
    private val pushes = mutableListOf<Pair<String, Any>>()

    private fun show() {
        val host = object : SettingsHost by fake {
            override fun pushSetting(key: String, value: Any) { pushes += key to value }
            override fun focusedPaneText() = PaneText(34f, IntSize(840, 1230))
        }
        compose.setContent {
            session = rememberSettingsSession(SettingsRoute(SettingsCategory.Appearance))
            SettingsShellFrame(host, fake, width, session)
        }
    }

    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true)

    private fun spacing(page: String, first: String, vararg others: String) {
        fun height(group: String) = tag("$page-$group-header").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        for (group in others) assertEquals(group, 8f, (height(group) - height(first)).value, .5f)
        val end = tag("$page-content").getUnclippedBoundsInRoot().bottom
        val last = tag("$page-${others.last()}-group").getUnclippedBoundsInRoot().bottom
        assertEquals("$page bottom margin", 24f, (end - last).value, .5f)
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
        for (part in listOf("font-size-row", "line-height-row", "font-sample", "text-contrast-row", "bold-bright-row", "bold-bright-options")) {
            println("$part: ${tag("appearance-$part").getUnclippedBoundsInRoot()}")
        }
        val appearance = tag("appearance-content").getUnclippedBoundsInRoot()
        println("Appearance ${appearance.bottom - appearance.top} $appearance")
        spacing("appearance", "interface", "terminal")
        val bold = tag("appearance-bold-bright-row").getUnclippedBoundsInRoot()
        val above = tag("appearance-bold-bright-label").getUnclippedBoundsInRoot().top - bold.top
        val below = bold.bottom - tag("appearance-bold-bright-options").getUnclippedBoundsInRoot().bottom
        println("Bold text insets: $above above, $below below")
        assertEquals("Bold text top inset", 4f, above.value, .5f)
        assertEquals("Bold text bottom inset", above.value, below.value, .01f)
        uncut("appearance-bold-bright-options", BoldBright.entries.map { it.label })
        tag("appearance-font-grid").assertExists()
        tag("workspace-overview-row").assertDoesNotExist()
        beside("appearance-size")
        beside("appearance-pane-style")
        beside("appearance-font-size", "slider")
        beside("appearance-line-height", "slider")
        compose.runOnIdle { session.select(SettingsCategory.Workspace) }
        compose.runOnIdle { fake.settings.saveRailPosition(RailPosition.Dynamic) }
        tag("workspace-rail-switch-action-row").assertIsDisplayed()
        val workspace = tag("workspace-content").getUnclippedBoundsInRoot()
        println("Workspace ${workspace.bottom - workspace.top} $workspace")
        spacing("workspace", "layout", "tabs", "device")
        uncut("workspace-last-tab-options", LastTabClose.entries.map { it.label })
        uncut("workspace-undo-close-options", UndoCloseLasts.entries.map { it.label })
        beside("workspace-overview")
        beside("workspace-rail-position")
        beside("workspace-minimized", "menu")
        beside("workspace-last-tab")
        assertTrue("Appearance $appearance", appearance.bottom - appearance.top <= 720.dp)
        assertTrue("Workspace $workspace", workspace.bottom - workspace.top <= 700.dp)
        compose.onNodeWithContentDescription("Grid").performClick()
        compose.onNode(isSelectable() and hasContentDescription("Keep the session")).assertIsSelected()
        compose.onNode(isSelectable() and hasContentDescription("Close the session")).performClick()
        val kept = fake.settings.keepScreenOn
        tag("workspace-keep-screen-on-row").performClick()
        assertEquals(!kept, fake.settings.keepScreenOn)
        assertEquals(OverviewLayout.Grid, fake.settings.overviewLayout)
        assertEquals(LastTabClose.CloseSession, fake.settings.lastTabClose)
    }

    @Test fun theFontSizeTrackHoldsStillAcrossNineAndTenAtTheWrappingBoundary() {
        var scale by mutableFloatStateOf(1.5f)
        compose.setContent {
            val route = rememberSettingsSession(SettingsRoute(SettingsCategory.Appearance))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale), LocalSettingsSession provides route) {
                VeloTheme(UiSize.Medium) {
                    Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) { AppearanceSettings(fake) {} }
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
            val route = rememberSettingsSession(SettingsRoute(SettingsCategory.Appearance))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f), LocalSettingsSession provides route) {
                VeloTheme(size) {
                    Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) { AppearanceSettings(fake) {} }
                }
            }
        }
        for (ui in listOf(UiSize.Medium, UiSize.Large)) {
            compose.runOnIdle { size = ui }
            uncut("appearance-bold-bright-options", BoldBright.entries.map { it.label })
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
                    Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) { WorkspaceSettings(fake) }
                }
            }
        }
        uncut("workspace-last-tab-options", LastTabClose.entries.map { it.label })
        uncut("workspace-undo-close-options", UndoCloseLasts.entries.map { it.label })
    }

    @Test fun theSmallWorkspaceChoicesKeepFullTouchTargets() {
        compose.setContent {
            VeloTheme(UiSize.Small) {
                Column(Modifier.width(361.dp).verticalScroll(rememberScrollState())) { WorkspaceSettings(fake) }
            }
        }
        for (group in listOf("overview", "rail-position", "last-tab", "undo-close")) {
            val cells = compose.onAllNodes(isSelectable() and hasAnyAncestor(hasTestTag("workspace-$group-options")), useUnmergedTree = true)
            val count = cells.fetchSemanticsNodes().size
            assertTrue(count >= 2)
            for (i in 0 until count) {
                println("Small $group $i: ${cells[i].getUnclippedBoundsInRoot()}")
                cells[i].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            }
        }
    }

    @Test fun openingCursorSendsNothingAndChangingMotionPushesTheEffectiveSwitch() {
        val resolver = fake.context.contentResolver
        Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        show()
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
    }

    @Test fun anUnfinishedHexSurvivesFoldingAndLeavingAndBlackIsAnnounced() {
        show()
        tag("appearance-highlight-row").performClick()
        tag("appearance-highlight-custom").performClick()
        val hex = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("highlight-hex-field")))
        hex.performTextReplacement("#000000")
        assertEquals(LiveRegionMode.Polite, compose.onNodeWithText(HighlightLowContrastNote).fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
        hex.performTextReplacement("#AB")
        width = UnfoldedWidth
        hex.assertTextContains("#AB")
        compose.runOnIdle { session.select(SettingsCategory.Workspace) }
        compose.runOnIdle { session.openLevel(SettingsLevel.Highlight) }
        width = FoldedWidth
        hex.assertTextContains("#AB")
        assertEquals(0, fake.settings.paneHighlight.rgb)
    }

    @Test fun aVerticalDragChangesOnlyTheColourInsideTheSquareAndOnlyScrollsOutsideIt() {
        fake.settings.savePaneHighlight(PaneHighlight(null, 0xFF0000))
        val scroll = androidx.compose.foundation.ScrollState(0)
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                Box(Modifier.size(393.dp, 340.dp)) {
                    Column(Modifier.verticalScroll(scroll)) { PaneHighlightSettings(fake.settings) }
                }
            }
        }
        val square = tag("highlight-sv").performScrollTo()
        val bounds = square.getUnclippedBoundsInRoot()
        val hue = compose.onNodeWithContentDescription("Hue").getUnclippedBoundsInRoot()
        assertEquals(bounds.left, hue.left)
        assertEquals(bounds.right, hue.right)
        val before = scroll.value
        square.performTouchInput { swipe(Offset(centerX, height * .9f), Offset(centerX, height * .1f)) }
        assertEquals(before, scroll.value)
        val picked = fake.settings.paneHighlight.rgb
        assertNotEquals(0xFF0000, picked)
        square.performTouchInput { swipe(Offset(-15f, height * .9f), Offset(-15f, height * .1f)) }
        assertEquals(picked, fake.settings.paneHighlight.rgb)
        assertTrue(scroll.value > before)
    }

    @Test fun aFailedFontPreviewSaysWhyInsteadOfAnnouncingASample() {
        fake.settings.saveFont(TerminalFont("missing", "Lost", true, assets = listOf("missing.ttf")))
        show()
        val node = tag("appearance-font-sample").assertContentDescriptionEquals("Could not load the preview of Lost.")
        assertEquals(LiveRegionMode.Polite, node.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
    }
}
