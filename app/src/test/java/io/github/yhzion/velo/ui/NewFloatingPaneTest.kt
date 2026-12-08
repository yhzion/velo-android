package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * New Floating Pane opens a shell in a new floating layer of the tab through the core's `newFloating`, which names the
 * pane whose directory the shell starts in (#664). A server without `session.new_layer` gets no such item at all
 * ([UiState.canNewFloating] off): the core tells them apart by the server's answer to the method.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class NewFloatingPaneTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val one = "block:01a24b00-660b-7b32-ae87-4003e357d5f9"
    private val two = "block:01a24b00-660b-7b32-ae87-4003e3570002"
    private val window = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = one), second = LayoutNode(block = two)))

    /** The shown session with [one] focused, from a server that has `session.new_layer` when [offered]. */
    private fun state(offered: Boolean) = UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s")),
        session = "s", window = "w", focused = one, windows = listOf(window), canNewFloating = offered,
        blocks = mapOf(one to BlockInfo(program = "zsh"), two to BlockInfo(program = "htop")))

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test fun thePaneMenuAndThePaletteListTheItemOnlyForAServerThatHasTheMethod() {
        assertEquals("New Floating Pane", NewFloatingPaneCommand)
        for (floating in listOf(false, true)) {
            val menu = paneMenu(floating = floating, zoomed = false, paneCount = 2, canNewFloating = true)
            val actions = menu.map { it.action }
            // Right after Float, or Dock for a floating pane.
            val beside = if (floating) PaneAction.Dock else PaneAction.Float
            assertEquals(actions.indexOf(beside) + 1, actions.indexOf(PaneAction.NewFloating))
            assertEquals(NewFloatingPaneCommand, menu.single { it.action == PaneAction.NewFloating }.label)
            assertTrue(menu.single { it.action == PaneAction.NewFloating }.enabled)
            assertTrue(paneMenu(floating = floating, zoomed = false, paneCount = 2).none { it.action == PaneAction.NewFloating })
        }
        assertFalse(paneMenu(floating = false, zoomed = false, paneCount = 2, connected = false, canNewFloating = true)
            .single { it.action == PaneAction.NewFloating }.enabled)

        val units = PaletteUnits(saved = emptyList(), removable = true, connected = true, session = true, tab = true, pane = true,
            paneCount = 2, floating = false, zoomed = false, canNewFloating = true)
        val item = paletteItems(units).single { it.action == PaletteAction.NewFloatingPane }
        assertEquals(NewFloatingPaneCommand, item.label)
        assertTrue(item.enabled)
        // It needs a shown tab of a connected session, not a focused pane: the core then takes the tab's.
        assertTrue(paletteItems(units.copy(pane = false, paneCount = 0)).single { it.action == PaletteAction.NewFloatingPane }.enabled)
        for (off in listOf(units.copy(connected = false), units.copy(tab = false, pane = false, paneCount = 0))) {
            assertFalse(paletteItems(off).single { it.action == PaletteAction.NewFloatingPane }.enabled)
        }
        assertTrue(paletteItems(units.copy(canNewFloating = false)).none { it.action == PaletteAction.NewFloatingPane })
    }

    @Test fun thePaneMenusItemSendsOneIntentThatNamesItsPane() {
        val sent = mutableListOf<Pair<String, List<Pair<String, Any?>>>>()
        runPaneLayoutAction(PaneAction.NewFloating, two, { op, args -> sent += op to args.toList() }, { error("no close") }, { error("no split") })
        assertEquals(listOf("newFloating" to listOf("block" to two)), sent)
    }

    @Test fun newFloatingPaneFromThePaneMenuAndThePaletteAndNotOnAServerWithoutIt() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val conn = fakeConnection(context, state(offered = true))
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        lateinit var ctx: Context
        val intent = """{"op":"newFloating","block":"$one"}"""
        fun newFloating() = ShadowVeloCore.commands.filter { it.contains("\"op\":\"newFloating\"") }
        fun openPalette(query: String) {
            compose.onNodeWithTag("rail-sidebar").performClick()
            settle()
            compose.onNodeWithTag("command-palette-button").performClick()
            settle()
            compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(query)
            settle()
        }
        try {
            compose.setContent {
                ctx = LocalContext.current
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalPaneMoveRules provides fakeEvenPaneRects(),
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, conn, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
            settle()

            ShadowVeloCore.commands.clear()
            compose.onNodeWithTag("rail-pane-menu").performClick()
            compose.onNodeWithText(NewFloatingPaneCommand).performScrollTo().performClick()
            settle()
            assertEquals(listOf(intent), newFloating())

            ShadowVeloCore.commands.clear()
            openPalette("New Floating")
            compose.onNodeWithText(NewFloatingPaneCommand).performClick()
            settle()
            assertEquals(listOf(intent), newFloating())

            // A server without `session.new_layer`: neither the menu nor the palette lists it.
            ShadowVeloCore.commands.clear()
            conn.publish(state(offered = false))
            settle()
            compose.onNodeWithTag("rail-pane-menu").performClick()
            settle()
            compose.onNodeWithText(CopyPaneIdCommand).performScrollTo()
            compose.onNodeWithText(NewFloatingPaneCommand).assertDoesNotExist()
            compose.onNodeWithText(CopyPaneIdCommand).performClick()
            settle()
            openPalette("New Floating")
            compose.onNodeWithText(NewFloatingPaneCommand).assertDoesNotExist()
            assertEquals(emptyList<String>(), newFloating())
        } finally {
            ShadowVeloCore.commands.clear()
            conn.destroy()
            app.destroy()
        }
    }
}
