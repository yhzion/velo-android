package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.PaneJump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pane of another creator than Rex's terminal (#1220): its menu and the palette drop what works through that
 * creator alone, and keep the layout, the local copy and search, Rename and Paste. Its menu lists what its block can do
 * instead (#1388). A plugin that cannot run keeps its menu, with what goes to the block greyed out.
 */
class PluginPaneMenuTest {
    private val shellOnlyPaneItems = setOf(PaneAction.Compose, PaneAction.ForwardPort)

    @Test fun aPluginPaneMenuIsTheShellMenuWithBlockActionsInPlaceOfComposeAndForwardPort() {
        for (floating in listOf(false, true)) {
            val shell = paneMenu(floating, zoomed = false, paneCount = 2, canMoveToNewTab = true, canMoveToTab = true, canStash = true,
                tiledPanes = 2, otherPanes = 1, canRename = true, canNewFloating = true)
            val plugin = paneMenu(floating, zoomed = false, paneCount = 2, canMoveToNewTab = true, canMoveToTab = true, canStash = true,
                tiledPanes = 2, otherPanes = 1, canRename = true, canNewFloating = true, shell = false)
            assertTrue(shell.map { it.action }.containsAll(shellOnlyPaneItems))
            // Everything else stays, in its place, enabled as it is for a shell; what the block does comes first, after the splits.
            assertEquals(shell.filter { it.action !in shellOnlyPaneItems }, plugin.filter { it.action != PaneAction.BlockActions })
            assertEquals(PaneSplit.entries.size, plugin.indexOfFirst { it.action == PaneAction.BlockActions })
            assertTrue(shell.none { it.action == PaneAction.BlockActions })
        }
    }

    @Test fun aPluginThatCannotRunOrBeReachedGreysOutWhatGoesToItsBlock() {
        val toTheBlock = setOf(PaneAction.Paste, PaneAction.BlockActions)
        val available = paneMenu(floating = false, zoomed = false, paneCount = 2, canRename = true, otherPanes = 1, shell = false)
        val unavailable = paneMenu(floating = false, zoomed = false, paneCount = 2, canRename = true, otherPanes = 1, shell = false, available = false)
        assertTrue(available.filter { it.action in toTheBlock }.let { items -> items.size == 2 && items.all { it.enabled } })
        assertTrue(unavailable.filter { it.action in toTheBlock }.none { it.enabled })
        assertEquals(available.filter { it.action !in toTheBlock }, unavailable.filter { it.action !in toTheBlock })
        val offline = paneMenu(floating = false, zoomed = false, paneCount = 2, otherPanes = 1, shell = false, connected = false)
        assertFalse(offline.single { it.action == PaneAction.BlockActions }.enabled)
    }

    @Test fun thePaletteOfAFocusedPluginHasNoShellCommands() {
        val units = PaletteUnits(saved = emptyList(), removable = true, connected = true, session = true, tab = true, pane = true,
            paneCount = 2, floating = false, zoomed = false, tiledPanes = 2, canNewFloating = true,
            canClearTerminal = true, canResetTerminal = true, canUploadToShellFolder = true)
        val shell = paletteItems(units)
        val plugin = paletteItems(units.copy(shellPane = false))
        val shellOnly = setOf(InsertPhotoCommand, InsertFileCommand, UploadToShellFolderCommand, ClearTerminalCommand, ResetTerminalCommand,
            ForwardPortCommand, jumpLabel(PaneJump.PromptPrevious), jumpLabel(PaneJump.PromptNext))
        assertTrue(shell.map { it.label }.containsAll(shellOnly))
        assertEquals(shell.filter { it.label !in shellOnly }, plugin)
        // What the phone keeps of any pane, and the pane's place, stay.
        assertTrue(plugin.filter { it.enabled }.map { it.label }.containsAll(listOf(jumpLabel(PaneJump.Top), jumpLabel(PaneJump.Bottom), "Copy Mode",
            RenamePaneCommand, CopyPaneIdCommand, "Text Size Larger", "Close Pane", BalanceSplitsCommand, NewFloatingPaneCommand)))
    }

    @Test fun anUnavailablePaneSaysTheServersWordsOrAPlainFallback() {
        assertEquals("The Files plugin stopped.", paneUnavailableText(" The Files plugin stopped. "))
        assertEquals(PaneUnavailableText, paneUnavailableText(""))
        assertEquals(PaneUnavailableText, paneUnavailableText(" \n "))
    }
}
