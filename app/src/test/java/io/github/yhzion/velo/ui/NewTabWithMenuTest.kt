package io.github.yhzion.velo.ui

import io.github.yhzion.velo.TabStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** New Tab with… (#672): offered by the tab menu and the palette only for a remote with saved shells or commands. */
class NewTabWithMenuTest {
    private val fish = TabStart("Fish", TabStart.Kind.Shell, "fish")
    private val dev = TabStart("Dev server", TabStart.Kind.Command, "npm run dev")
    private val units = PaletteUnits(saved = emptyList(), removable = true, connected = true, session = true, tab = true, pane = true,
        paneCount = 1, floating = false, zoomed = false)

    @Test fun withNoEntryTheTabMenuHasNothingNew() {
        val menu = tabMenu(connected = true, forward = true, backward = true)
        assertFalse(menu.any { it.action == TabAction.NewTabWith })
    }

    @Test fun withEntriesTheTabMenuOffersNewTabWithFirstWhileConnected() {
        val menu = tabMenu(connected = true, forward = false, backward = false, newTabWith = true)
        assertEquals(MenuItem(TabAction.NewTabWith, "New Tab with…", true), menu.first())
        assertEquals(menu.drop(1), tabMenu(connected = true, forward = false, backward = false))
        assertFalse(tabMenu(connected = false, forward = false, backward = false, newTabWith = true).first().enabled)
    }

    @Test fun withNoEntryThePaletteHasNothingNew() {
        assertFalse(paletteItems(units).any { it.action is PaletteAction.NewTabWith })
    }

    @Test fun thePaletteListsEachEntryInOrderRightAfterNewTab() {
        val items = paletteItems(units.copy(tabStarts = listOf(fish, dev)))
        val at = items.indexOfFirst { it.action == PaletteAction.NewTab }
        assertEquals(
            listOf(MenuItem<PaletteAction>(PaletteAction.NewTabWith(fish), "New Tab with: Fish"),
                MenuItem(PaletteAction.NewTabWith(dev), "New Tab with: Dev server")),
            items.subList(at + 1, at + 3),
        )
        // Like New Tab, they need a session on a connected remote.
        val offline = paletteItems(units.copy(tabStarts = listOf(fish), connected = false))
        assertTrue(offline.filter { it.action is PaletteAction.NewTabWith }.none { it.enabled })
        assertEquals(paletteItems(units).map { it.label }, items.filter { it.action !is PaletteAction.NewTabWith }.map { it.label })
    }

    @Test fun twoEntriesWithOneNameSayTheirKind() {
        val shell = TabStart("npm run dev", TabStart.Kind.Shell, "npm run dev")
        val command = TabStart("npm run dev", TabStart.Kind.Command, "npm run dev")
        val all = listOf(fish, shell, command, dev)
        // The picker's line under each: the kind only where the name repeats, else the value where it is not the name.
        assertEquals(listOf("fish", "Shell · npm run dev", "Command · npm run dev", "npm run dev"), all.map { tabStartNote(it, all) })
        // A name said once keeps its plain line, even with the same value as another entry's.
        assertEquals(null, tabStartNote(command, listOf(fish, command)))
        // The palette's rows likewise.
        val labels = paletteItems(units.copy(tabStarts = all)).filter { it.action is PaletteAction.NewTabWith }.map { it.label }
        assertEquals(listOf("New Tab with: Fish", "New Tab with: npm run dev (Shell)", "New Tab with: npm run dev (Command)",
            "New Tab with: Dev server"), labels)
    }
}
