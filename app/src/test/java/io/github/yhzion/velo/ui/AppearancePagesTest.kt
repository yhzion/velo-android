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
        println("Appearance $appearance")
        tag("appearance-font-grid").assertExists()
        tag("workspace-overview-row").assertDoesNotExist()
        beside("appearance-size")
        beside("appearance-pane-style")
        compose.runOnIdle { session.select(SettingsCategory.Workspace) }
        compose.runOnIdle { fake.settings.saveRailPosition(RailPosition.Dynamic) }
        tag("workspace-rail-switch-action-row").assertIsDisplayed()
        val workspace = tag("workspace-content").getUnclippedBoundsInRoot()
        println("Workspace $workspace")
        beside("workspace-overview")
        beside("workspace-rail-position")
        beside("workspace-minimized", "menu")
        beside("workspace-last-tab")
        assertTrue("Appearance $appearance", appearance.bottom - appearance.top <= 720.dp)
        assertTrue("Workspace $workspace", workspace.bottom - workspace.top <= 700.dp)
        compose.onNodeWithContentDescription("Grid").performClick()
        compose.onNode(isSelectable() and hasContentDescription("Close")).performClick()
        val kept = fake.settings.keepScreenOn
        tag("workspace-keep-screen-on-row").performClick()
        assertEquals(!kept, fake.settings.keepScreenOn)
        assertEquals(OverviewLayout.Grid, fake.settings.overviewLayout)
        assertEquals(LastTabClose.CloseSession, fake.settings.lastTabClose)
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
