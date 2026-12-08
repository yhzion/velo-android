package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.FakePaneMoveRules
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
 * Copy Pane ID puts the focused pane's `block:…` ID on the clipboard, and Rename Pane… names the pane through the
 * core's `renameBlock` (#665). The core sends a given name beside the terminal's title ([BlockInfo.givenName]), so the
 * caption, the minimap and the overview keep saying it while the program titles the terminal, and the title still gives
 * its signs; an empty name gives the naming back to the terminal.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RenamePaneTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val one = "block:01a24b00-660b-7b32-ae87-4003e357d5f9"
    private val two = "block:01a24b00-660b-7b32-ae87-4003e3570002"
    private val window = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = one), second = LayoutNode(block = two)))

    /** The shown session with [one] focused and its block as the core sends it. */
    private fun state(block: BlockInfo) = UiState(status = "connected", server = "velo", sessions = listOf(SessionInfo("s", "s")),
        session = "s", window = "w", focused = one, windows = listOf(window), blocks = mapOf(one to block, two to BlockInfo(program = "htop")))

    /** What the core sends for a pane someone named "Build log" whose program titles its terminal (`model.givenLabel`). */
    private val named = BlockInfo(program = "zsh", title = "make test", givenName = "Build log")

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test fun thePaneMenuAndThePaletteOfferBothItemsOnlyWhileConnected() {
        val online = paneMenu(floating = false, zoomed = false, paneCount = 2, canRename = true)
        val actions = online.map { it.action }
        assertEquals(CopyPaneIdCommand, online.single { it.action == PaneAction.CopyId }.label)
        assertEquals(RenamePaneCommand, online.single { it.action == PaneAction.Rename }.label)
        assertEquals("Copy Pane ID", CopyPaneIdCommand)
        assertEquals("Rename Pane…", RenamePaneCommand)
        // Beside what they copy and name the pane by.
        assertEquals(actions.indexOf(PaneAction.Copy) + 1, actions.indexOf(PaneAction.CopyId))
        assertEquals(actions.indexOf(PaneAction.Mute) + 1, actions.indexOf(PaneAction.Rename))
        assertTrue(online.filter { it.action == PaneAction.CopyId || it.action == PaneAction.Rename }.all { it.enabled })
        val offline = paneMenu(floating = false, zoomed = false, paneCount = 2, connected = false, canRename = true)
        assertFalse(offline.single { it.action == PaneAction.CopyId }.enabled)
        assertFalse(offline.single { it.action == PaneAction.Rename }.enabled)
        // A caller without the dialog lists no Rename Pane….
        assertTrue(paneMenu(floating = false, zoomed = false, paneCount = 2).none { it.action == PaneAction.Rename })

        val units = PaletteUnits(saved = emptyList(), removable = true, connected = true, session = true, tab = true, pane = true,
            paneCount = 2, floating = false, zoomed = false)
        fun enabled(u: PaletteUnits) = paletteItems(u).filter { it.enabled }.map { it.action }.toSet()
        val palette = paletteItems(units)
        assertEquals(CopyPaneIdCommand, palette.single { it.action == PaletteAction.CopyPaneId }.label)
        assertEquals(RenamePaneCommand, palette.single { it.action == PaletteAction.RenamePane }.label)
        assertTrue(enabled(units).containsAll(listOf(PaletteAction.CopyPaneId, PaletteAction.RenamePane)))
        for (off in listOf(units.copy(connected = false), units.copy(pane = false, paneCount = 0))) {
            assertTrue(enabled(off).none { it == PaletteAction.CopyPaneId || it == PaletteAction.RenamePane })
        }
    }

    @Test fun aGivenNameNamesThePaneAndItsTabOverWhatItsProgramReports() {
        // An agent that reports a thread and a summary: the name still goes first, in the minimap and in the caption's row.
        val reporting = named.copy(icon = "claude", program = "/usr/bin/claude", statusTitle = "Fix login", statusSummary = "Reading files")
        val s = state(reporting)
        assertEquals("Build log", zoomPaneName(s, window, one))
        assertEquals("Build log", tabTitle(s, window))
        assertEquals("Build log", renameText(RenameTarget.OfPane("s", one), emptyList(), s))
        // Rex's "shell" and the server's ID-made default are no names: nothing to start the dialog with, and the
        // program names the pane.
        for (label in listOf("shell", "Block e357d5f9")) {
            val unnamed = state(BlockInfo(program = "zsh", title = label, titleIsLabel = true))
            assertEquals(label, "", renameText(RenameTarget.OfPane("s", one), emptyList(), unnamed))
            assertEquals(label, "zsh", zoomPaneName(unnamed, window, one))
        }
        // A title the terminal reports is not a name either.
        assertEquals("", renameText(RenameTarget.OfPane("s", one), emptyList(), state(BlockInfo(program = "zsh", title = "make test"))))
    }

    @Test fun aRenamedPaneKeepsTheSignsItsTitleGives() {
        // Codex spins in its OSC title: the row keeps the spinner's mark and the Activity group it puts the tab in.
        val s = state(BlockInfo(icon = "codex", program = "codex", title = "⠋ QA64 Local thread", givenName = "Build log"))
        for (row in listOf(window.paneRow(s, "s", one), window.row(s, "s", shown = true))) {
            assertEquals("Build log", row.name)
            assertEquals(TabIndicator.CodexActive, row.indicator)
            assertEquals("Codex is active", row.indicator?.description)
            assertEquals(ActivityPriority.Working, activityPriority(row, ActivityReadState().activity(row, connected = true)))
        }
        assertEquals("Build log", zoomPaneName(s, window, one))
        assertEquals("Build log", tabTitle(s, window))
    }

    @Test fun aPaneNamedShellIsCalledShell() {
        // Only Rex's own "shell" is a default (the core sends no name for it); a person's "Shell" is a name.
        val s = state(BlockInfo(program = "zsh", title = "~/src/velo", givenName = "Shell"))
        assertEquals("Shell", zoomPaneName(s, window, one))
        assertEquals("Shell", tabTitle(s, window))
        assertEquals("Shell", renameText(RenameTarget.OfPane("s", one), emptyList(), s))
    }

    @Test fun copyPaneIdAndRenamePaneFromThePaneMenuAndThePalette() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val conn = fakeConnection(context, state(named))
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        lateinit var ctx: Context
        try {
            compose.setContent {
                ctx = LocalContext.current
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalPaneMoveRules provides FakePaneMoveRules(),
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, conn, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
            settle()
            // The caption names the tab by its focused pane's given name.
            compose.onNodeWithTag("pane-caption-title").assertTextContains("Build log", substring = true)

            compose.onNodeWithTag("rail-pane-menu").performClick()
            compose.onNodeWithText(CopyPaneIdCommand).performScrollTo().performClick()
            settle()
            assertEquals(one, clipboardText(ctx))

            ShadowVeloCore.commands.clear()
            compose.onNodeWithTag("rail-pane-menu").performClick()
            compose.onNodeWithText(RenamePaneCommand).performScrollTo().performClick()
            settle()
            // The dialog starts from the name the pane has, not from what the caption draws for it.
            val field = compose.onNode(hasSetTextAction())
            field.assertTextContains("Build log")
            field.performTextReplacement("  Deploy  ")
            compose.onNodeWithText("Rename").performClick()
            settle()
            assertEquals(listOf("""{"op":"renameBlock","session":"s","block":"$one","label":"Deploy"}"""),
                ShadowVeloCore.commands.filter { it.contains("\"op\":\"rename") })

            // The program titles its terminal again: the core sends the name beside the new title, and the caption keeps it.
            conn.publish(state(named.copy(givenName = "Deploy", title = "vim notes")))
            settle()
            compose.onNodeWithTag("pane-caption-title").assertTextContains("Deploy", substring = true)

            // An empty name from the palette gives the naming back to the terminal.
            ShadowVeloCore.commands.clear()
            compose.onNodeWithTag("rail-sidebar").performClick()
            settle()
            compose.onNodeWithTag("command-palette-button").performClick()
            settle()
            compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("Rename Pane")
            settle()
            compose.onNodeWithText(RenamePaneCommand).performClick()
            settle()
            compose.onNode(hasSetTextAction()).performTextReplacement("")
            compose.onNodeWithText("Rename").performClick()
            settle()
            assertEquals(listOf("""{"op":"renameBlock","session":"s","block":"$one","label":""}"""),
                ShadowVeloCore.commands.filter { it.contains("\"op\":\"rename") })
            // The core's view then names the block "Block e357d5f9": the terminal's title names the pane again.
            conn.publish(state(BlockInfo(program = "zsh", title = "make test")))
            settle()
            compose.onNodeWithTag("pane-caption-title").assertTextContains("make test", substring = true)

            // The palette's Copy Pane ID copies the focused pane's ID too.
            copyToClipboard(ctx, "previous clip")
            compose.onNodeWithTag("rail-sidebar").performClick()
            settle()
            compose.onNodeWithTag("command-palette-button").performClick()
            settle()
            compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("Pane ID")
            settle()
            compose.onNodeWithText(CopyPaneIdCommand).performClick()
            settle()
            assertEquals(one, clipboardText(ctx))
        } finally {
            ShadowVeloCore.commands.clear()
            conn.destroy()
            app.destroy()
        }
    }
}
