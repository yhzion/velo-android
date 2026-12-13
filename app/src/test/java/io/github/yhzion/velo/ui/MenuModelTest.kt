package io.github.yhzion.velo.ui

import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.PaneJump
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val workstation = Remote("remote:1", "workstation", "https://workstation.tailnet.example")
private val mac = Remote("remote:2", "mac", "https://lab-laptop.tailnet.example")

/** A connected remote showing a session, a tab and a split pane. */
private val full = PaletteUnits(
    saved = listOf(workstation, mac), removable = true, connected = true,
    session = true, tab = true, pane = true, paneCount = 2, floating = false, zoomed = false,
)

private fun PaletteUnits.enabled() = paletteItems(this).filter { it.enabled }.map { it.action }.toSet()
private fun PaletteUnits.listed() = paletteItems(this).map { it.action }

class MenuModelTest {

    @Test
    fun autoSplitKeepsBothChildrenUsable() {
        assertEquals(PaneSplit.Right, automaticSplit(250f, 250f, 4f))
        assertEquals(PaneSplit.Below, automaticSplit(200f, 260f, 4f))
        assertEquals(PaneSplit.Below, automaticSplit(195f, 148f, 4f))
        assertEquals(PaneSplit.Right, automaticSplit(196f, 72f, 4f))
        assertNull(automaticSplit(195f, 147f, 4f))
        assertNull(automaticSplit(300f, 71f, 4f))
        assertNull(automaticSplit(95f, 300f, 4f))
    }

    @Test
    fun aRemotesMenuHoldsOnlyWhatActsOnTheRemote() {
        val menu = remoteMenu("connected", removed = false, up = true, down = true)

        assertEquals(listOf(RemoteAction.NewSession, RemoteAction.Rename, RemoteAction.ChangeIcon, RemoteAction.MoveUp, RemoteAction.MoveDown,
            RemoteAction.Details, RemoteAction.Disconnect, RemoteAction.Remove), menu.map { it.action })
        assertTrue(menu.all { it.enabled })
    }

    @Test
    fun aRemoteThatIsNotConnectedCannotMakeASessionButCanBeRenamedAndRemoved() {
        for (status in listOf("idle", "connecting", "reconnecting", "error")) {
            val menu = remoteMenu(status, removed = false, up = true, down = true).associate { it.action to it.enabled }
            // Its place is the phone's: it moves offline too (#317).
            assertEquals(status, mapOf(RemoteAction.NewSession to false, RemoteAction.Rename to true, RemoteAction.ChangeIcon to true,
                RemoteAction.MoveUp to true, RemoteAction.MoveDown to true, RemoteAction.Details to true, RemoteAction.Disconnect to true,
                RemoteAction.Remove to true), menu)
        }
    }

    @Test
    fun theRemovedRemoteHasNoMenu() {
        // It is gone from the phone: nothing is left to do on it.
        assertTrue(remoteMenu("connected", removed = true).isEmpty())
        assertTrue(remoteMenu("connected", removed = true, ssh = true).isEmpty())
    }

    // "SSH details" takes the place of the separate Forget host key and Forget password items.
    @Test
    fun bothRemoteMenusOpenDetailsEvenWithoutAConnection() {
        val ssh = remoteMenu("connected", removed = false, ssh = true, up = true, down = true)
        assertEquals(listOf(RemoteAction.NewSession, RemoteAction.Rename, RemoteAction.ChangeIcon, RemoteAction.MoveUp, RemoteAction.MoveDown,
            RemoteAction.Details, RemoteAction.Disconnect, RemoteAction.Remove), ssh.map { it.action })
        assertEquals(listOf("New Session", "Rename…", "Change Icon…", "Move Up", "Move Down", "SSH details", "Disconnect", "Remove Remote…"), ssh.map { it.label })
        for (status in listOf("idle", "connecting", "reconnecting", "error")) {
            for (overSsh in listOf(false, true)) {
                val details = remoteMenu(status, removed = false, ssh = overSsh).single { it.action == RemoteAction.Details }
                assertTrue(status, details.enabled)
                assertEquals(if (overSsh) "SSH details" else "Details", details.label)
            }
        }
        // The saved list in Settings: the same items but New Session.
        val saved = savedRemoteMenu(ssh = true, up = true, down = true)
        assertEquals(listOf(RemoteAction.Rename, RemoteAction.ChangeIcon, RemoteAction.MoveUp, RemoteAction.MoveDown, RemoteAction.Details,
            RemoteAction.Disconnect, RemoteAction.Remove), saved.map { it.action })
        assertEquals(listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "SSH details", "Disconnect", "Remove Remote…"), saved.map { it.label })
        val savedOther = savedRemoteMenu(ssh = false, up = true, down = true)
        assertEquals(listOf(RemoteAction.Rename, RemoteAction.ChangeIcon, RemoteAction.MoveUp, RemoteAction.MoveDown, RemoteAction.Details,
            RemoteAction.Disconnect, RemoteAction.Remove), savedOther.map { it.action })
        assertEquals(listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "Details", "Disconnect", "Remove Remote…"), savedOther.map { it.label })
        assertTrue((ssh + saved + savedOther).all { it.enabled })
        // No menu forgets anything itself any more.
        assertTrue((ssh + saved + savedOther).none { it.label.startsWith("Forget") })
    }

    @Test
    fun aSessionsAndATabsMenuRenameAndCloseTheirOwnUnit() {
        assertEquals(listOf(SessionAction.Rename, SessionAction.Close), sessionMenu().map { it.action })
        val tab = tabMenu(true, true, true)
        assertEquals(listOf(TabAction.Rename, TabAction.MarkUnread, TabAction.Mute, TabAction.MoveForward, TabAction.MoveBackward, TabAction.Close), tab.map { it.action })
        assertEquals(listOf("Rename…", "Mark as Unread", "Mute", "Move Tab Forward", "Move Tab Backward", "Close Tab"), tab.map { it.label })
        assertTrue((sessionMenu() + tab).all { it.enabled })
    }

    @Test
    fun tabAndPaneMenusOfferMuteOrUnmuteAfterMarkAsUnread() {
        val unmutedTab = tabMenu(true, true, true, muted = false)
        assertEquals(unmutedTab.indexOfFirst { it.action == TabAction.MarkUnread } + 1, unmutedTab.indexOfFirst { it.action == TabAction.Mute })
        assertEquals("Mute", unmutedTab.single { it.action == TabAction.Mute }.label)
        assertTrue(unmutedTab.none { it.action == TabAction.Unmute })

        val mutedTab = tabMenu(false, true, true, muted = true)
        assertEquals(mutedTab.indexOfFirst { it.action == TabAction.MarkUnread } + 1, mutedTab.indexOfFirst { it.action == TabAction.Unmute })
        val tabUnmute = mutedTab.single { it.action == TabAction.Unmute }
        assertEquals("Unmute", tabUnmute.label)
        assertTrue(tabUnmute.enabled)
        assertTrue(mutedTab.none { it.action == TabAction.Mute })

        val unmutedPane = paneMenu(false, false, 2, muted = false)
        assertEquals(unmutedPane.indexOfFirst { it.action == PaneAction.MarkUnread } + 1, unmutedPane.indexOfFirst { it.action == PaneAction.Mute })
        assertEquals("Mute", unmutedPane.single { it.action == PaneAction.Mute }.label)
        assertTrue(unmutedPane.none { it.action == PaneAction.Unmute })

        val mutedPane = paneMenu(false, false, 2, connected = false, muted = true)
        assertEquals(mutedPane.indexOfFirst { it.action == PaneAction.MarkUnread } + 1, mutedPane.indexOfFirst { it.action == PaneAction.Unmute })
        val paneUnmute = mutedPane.single { it.action == PaneAction.Unmute }
        assertEquals("Unmute", paneUnmute.label)
        assertTrue(paneUnmute.enabled)
        assertTrue(mutedPane.none { it.action == PaneAction.Mute })
    }

    @Test fun transferOffersOnlyOtherListedSessionsWhileTheSourceStillOwnsTheTab() {
        val from = SessionInfo("from", tabs = listOf(TabInfo("w")))
        val to = SessionInfo("to")
        val live = UiState(status = "connected", canTransferWindow = true, sessions = listOf(from, to))
        fun choices(s: UiState) = transferDestinations(s, "from", "w")
        assertEquals(listOf(to), choices(live))
        assertTrue(tabMenu(true, false, false, canTransferTab(live, "from", "w")).any { it.action == TabAction.Transfer })
        for (invalid in listOf(live.copy(status = "reconnecting"), live.copy(canTransferWindow = false),
                live.copy(sessions = listOf(from)), live.copy(sessions = listOf(to)),
                live.copy(sessions = listOf(from.copy(tabs = emptyList()), to.copy(tabs = from.tabs))))) {
            assertTrue(choices(invalid).isEmpty())
        }
    }

    @Test
    fun aSessionHeadersMenuMovesItsSessionOnePlaceButNotPastAnEnd() {
        val menu = sessionMenu(connected = true, up = false, down = true)
        assertEquals(listOf(SessionAction.Rename, SessionAction.MoveUp, SessionAction.MoveDown, SessionAction.Close), menu.map { it.action })
        assertEquals(listOf("Rename…", "Move Up", "Move Down", "Close Session"), menu.map { it.label })
        assertEquals(listOf(SessionAction.MoveUp), menu.filter { !it.enabled }.map { it.action })
        // Offline nothing is enabled, a move with a place included.
        assertTrue(sessionMenu(connected = false, up = true, down = true).none { it.enabled })
    }

    @Test
    fun aTabMenuCannotMoveATabPastAnEnd() {
        assertEquals(listOf(TabAction.MoveForward), tabMenu(true, forward = false, backward = true).filter { !it.enabled }.map { it.action })
        assertEquals(listOf(TabAction.MoveBackward), tabMenu(true, true, false).filter { !it.enabled }.map { it.action })
    }

    @Test
    fun thePaletteMovesTheShownTabOnePlace() {
        val items = paletteItems(full.copy(tabForward = true, tabBackward = false))
        val labels = items.map { it.label }
        val forward = items.single { it.label == "Move Tab Forward" }
        val backward = items.single { it.label == "Move Tab Backward" }
        assertEquals(PaletteAction.MoveTabForward, forward.action)
        assertEquals(PaletteAction.MoveTabBackward, backward.action)
        assertTrue(forward.enabled)
        assertFalse(backward.enabled)
        assertEquals(labels.indexOf("Move Tab Forward") + 1, labels.indexOf("Move Tab Backward"))
        assertTrue(labels.indexOf("Rename Tab…") < labels.indexOf("Move Tab Forward"))
        assertTrue(labels.indexOf("Move Tab Backward") < labels.indexOf("Close Tab"))
        val noTab = paletteItems(full.copy(tab = false, tabForward = true, tabBackward = true))
        assertFalse(noTab.single { it.label == "Move Tab Forward" }.enabled)
        assertFalse(noTab.single { it.label == "Move Tab Backward" }.enabled)
    }

    @Test
    fun thePalettesCopyModeNeedsAFocusedPaneOnALiveConnection() {
        assertEquals("Copy Mode", paletteItems(full).single { it.action == PaletteAction.CopyMode }.label)
        assertTrue(PaletteAction.CopyMode in full.enabled())
        assertFalse(PaletteAction.CopyMode in full.copy(pane = false).enabled())
        assertFalse(PaletteAction.CopyMode in full.copy(connected = false).enabled())
        assertTrue(PaletteAction.CopyMode in full.copy(connected = false).listed())
    }

    @Test
    fun aSessionAndATabOfARemoteThatIsOfflineCannotBeRenamedOrClosed() {
        // Its rows may still be listed from before it went away; both items ask the remote.
        assertEquals(listOf(SessionAction.Rename, SessionAction.Close), sessionMenu(connected = false).map { it.action })
        assertEquals(listOf(TabAction.MarkUnread, TabAction.Mute), (sessionMenu(connected = false) + tabMenu(false, true, true)).filter { it.enabled }.map { it.action })
    }

    @Test
    fun aPanesMenuHoldsOnlyWhatActsOnThePane() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 2)

        assertEquals(
            listOf(
                PaneSplit.Right, PaneSplit.Below, PaneSplit.Left, PaneSplit.Above, PaneSplit.Auto, PaneAction.Float, PaneAction.Minimize, PaneAction.Zoom, PaneAction.MarkUnread, PaneAction.Mute, PaneAction.Copy, PaneAction.CopyId, PaneAction.Paste,
                PaneAction.ForwardPort, PaneAction.Compose, PaneAction.TextLarger, PaneAction.TextSmaller, PaneAction.TextReset, PaneAction.Close,
            ),
            menu.map { it.action },
        )
        assertEquals("Mark as Unread", menu.single { it.action == PaneAction.MarkUnread }.label)
        // The same words as the palette's commands for the same pane.
        assertEquals(
            listOf("Text Size Larger", "Text Size Smaller", "Text Size Reset"),
            menu.filter { it.action in setOf(PaneAction.TextLarger, PaneAction.TextSmaller, PaneAction.TextReset) }.map { it.label },
        )
        // Stashing needs a pane that is not the last one on screen: disabled until the caller says it can.
        assertTrue(menu.filter { it.action != PaneAction.Minimize }.all { it.enabled })
        assertFalse(menu.single { it.action == PaneAction.Minimize }.enabled)
        assertFalse(paneMenu(false, false, 2, canCompose = false).single { it.action == PaneAction.Compose }.enabled)
    }

    @Test
    fun forwardPortFollowsPasteAndIsLeftOutOnAConnectedServerWithoutTunnels() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 2)
        val item = menu.single { it.action == PaneAction.ForwardPort }
        assertEquals("Forward Port…", item.label)
        val actions = menu.map { it.action }
        assertEquals(actions.indexOf(PaneAction.Paste) + 1, actions.indexOf(PaneAction.ForwardPort))
        assertTrue(item.enabled)
        assertNull(item.note)
        // Not connected: listed and disabled, as every command that asks the server is.
        val offline = paneMenu(floating = false, zoomed = false, paneCount = 2, connected = false).single { it.action == PaneAction.ForwardPort }
        assertFalse(offline.enabled)
        assertNull(offline.note)
        // Connected to a server below revision 14: it has no tunnel blocks, so no port can be forwarded. The item is left out.
        val old = paneMenu(floating = false, zoomed = false, paneCount = 2, tunnels = false)
        assertTrue(old.none { it.action == PaneAction.ForwardPort })
        assertEquals(actions - PaneAction.ForwardPort, old.map { it.action })
    }

    @Test
    fun thePaletteOffersForwardPortAfterTheTextSizeOnlyForAFocusedPaneOfAConnectedRemoteWithTunnels() {
        val listed = full.listed()
        assertEquals(listed.indexOf(PaletteAction.TextReset) + 1, listed.indexOf(PaletteAction.ForwardPort))
        assertEquals("Forward Port…", paletteItems(full).single { it.action == PaletteAction.ForwardPort }.label)
        assertTrue(PaletteAction.ForwardPort in full.enabled())
        // Without a pane it stays listed and disabled, as every command does.
        val noPane = full.copy(pane = false, paneCount = 0)
        assertFalse(PaletteAction.ForwardPort in noPane.enabled())
        assertEquals(listed, noPane.listed())
        // Not connected, the server's revision is unknown: listed and disabled, as the remote's other commands are.
        val offline = full.copy(connected = false)
        assertFalse(PaletteAction.ForwardPort in offline.enabled())
        assertEquals(listed, offline.listed())
        // Connected to a server below revision 14: not listed.
        val old = full.copy(tunnels = false)
        assertTrue(PaletteAction.ForwardPort !in old.listed())
        assertEquals(listed - PaletteAction.ForwardPort, old.listed())
    }

    @Test
    fun withoutTheConnectionAPanesMenuKeepsItsItemsAndOnlyLocalOnesRun() {
        // The same items are listed; those that send the server a command are disabled.
        val online = paneMenu(floating = false, zoomed = false, paneCount = 2)
        val offline = paneMenu(floating = false, zoomed = false, paneCount = 2, connected = false)
        assertEquals(online.map { it.action }, offline.map { it.action })
        assertEquals(
            setOf(PaneAction.MarkUnread, PaneAction.Mute, PaneAction.Copy, PaneAction.TextLarger, PaneAction.TextSmaller, PaneAction.TextReset),
            offline.filter { it.enabled }.map { it.action }.toSet(),
        )
        // Every state of the pane: float, dock, restore in a new tab, full screen, the last pane.
        for (menu in listOf(paneMenu(true, true, 3, connected = false), paneMenu(true, false, 1, hasTiledPane = false, connected = false))) {
            assertTrue(menu.filter { it.action !in setOf(PaneAction.MarkUnread, PaneAction.Mute, PaneAction.Copy, PaneAction.TextLarger, PaneAction.TextSmaller, PaneAction.TextReset) }
                .none { it.enabled })
        }
    }

    @Test
    fun aTabOfTwoOrMoreTiledPanesBalancesItsSplitsFromThePaneMenu() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 3, tiledPanes = 3)
        val actions = menu.map { it.action }
        // Right after Zoom, with the palette's words.
        assertEquals(actions.indexOf(PaneAction.Zoom) + 1, actions.indexOf(PaneAction.Balance))
        val balance = menu.single { it.action == PaneAction.Balance }
        assertEquals(BalanceSplitsCommand, balance.label)
        assertEquals("Balance Splits", balance.label)
        assertTrue(balance.enabled)
        // A zoomed tab shows one pane, so nothing would change; a lost connection cannot send it.
        assertFalse(paneMenu(false, true, 3, tiledPanes = 3).single { it.action == PaneAction.Balance }.enabled)
        assertFalse(paneMenu(false, false, 3, tiledPanes = 3, connected = false).single { it.action == PaneAction.Balance }.enabled)
        // One tiled pane and a floating one: nothing to balance.
        assertTrue(PaneAction.Balance !in paneMenu(true, false, 2, tiledPanes = 1).map { it.action })
        // A floating pane drawn over a zoomed tab is not zoomed itself, but its tab is.
        val overZoomed = paneMenu(floating = true, zoomed = false, paneCount = 3, tiledPanes = 2, tabZoomed = true)
        assertFalse(overZoomed.single { it.action == PaneAction.Balance }.enabled)
    }

    @Test
    fun thePaletteBalancesTheShownTabsSplits() {
        val units = full.copy(tiledPanes = 2)
        val listed = units.listed()
        assertEquals(listed.indexOf(PaletteAction.Zoom) + 1, listed.indexOf(PaletteAction.BalanceSplits))
        assertEquals(BalanceSplitsCommand, paletteItems(units).single { it.action == PaletteAction.BalanceSplits }.label)
        assertTrue(PaletteAction.BalanceSplits in units.enabled())
        // The focused pane is zoomed, so its tab is too: `copy` keeps the default it was made with.
        assertTrue(PaletteAction.BalanceSplits in units.copy(zoomed = true, tabZoomed = true).listed())
        assertFalse(PaletteAction.BalanceSplits in units.copy(zoomed = true, tabZoomed = true).enabled())
        assertFalse(PaletteAction.BalanceSplits in units.copy(connected = false).enabled())
        // The tab is zoomed while the focused pane is not (a floating one over it).
        assertFalse(PaletteAction.BalanceSplits in units.copy(zoomed = false, tabZoomed = true).enabled())
        assertFalse(PaletteAction.BalanceSplits in full.copy(tiledPanes = 1).listed())
    }

    @Test
    fun aFloatingPaneDocksAndAZoomedOneRestores() {
        val actions = paneMenu(floating = true, zoomed = true, paneCount = 3).map { it.action }

        assertTrue(PaneAction.Dock in actions && PaneAction.Float !in actions)
        assertTrue(PaneAction.Restore in actions && PaneAction.Zoom !in actions)
    }

    @Test
    fun theLastPaneOfATabOffersCloseTabFromItsMenu() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 1)

        assertEquals(MenuItem(PaneAction.Close, "Close Tab"), menu.single { it.action == PaneAction.Close })
        assertTrue(menu.filter { it.action != PaneAction.Close && it.action != PaneAction.Minimize }.all { it.enabled })
    }

    @Test
    fun aHiddenPanePreventsTheVisiblePaneFromOfferingCloseTab() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 1, minimized = true)

        assertTrue(menu.none { it.action == PaneAction.Close })
    }

    @Test
    fun aFloatingPaneKeepsItsOwnRestoreAction() {
        val dock = MenuItem(PaneAction.Dock, "Dock Pane in Split Layout")
        val newTab = MenuItem(PaneAction.RestoreInNewTab, "Restore Pane in New Tab")
        assertTrue(dock in paneMenu(true, false, 2))
        assertTrue(newTab in paneMenu(true, false, 1, hasTiledPane = false))
        assertEquals(newTab.label, paletteItems(full.copy(paneCount = 1, floating = true, hasTiledPane = false))
            .single { it.action == PaletteAction.Float }.label)

        val commands = mutableListOf<Pair<String, Map<String, Any?>>>()
        runPaneLayoutAction(newTab.action, "block:original", { name, args -> commands.add(name to args.toMap()) }, {}, {})
        assertEquals(listOf("restoreInNewTab" to mapOf("block" to "block:original")), commands)
    }

    @Test
    fun moveItemsFollowTheFloatItem() {
        val menu = paneMenu(floating = false, zoomed = false, paneCount = 2, canMoveToNewTab = true, canMoveToTab = true)
        val actions = menu.map { it.action }
        val float = actions.indexOf(PaneAction.Float)

        assertEquals(listOf(PaneAction.Float, PaneAction.Minimize, PaneAction.MoveToTab, PaneAction.MoveToNewTab), actions.subList(float, float + 4))
        assertEquals(
            listOf("Move Pane to Tab…", "Move Pane to New Tab"),
            menu.filter { it.action == PaneAction.MoveToTab || it.action == PaneAction.MoveToNewTab }.map { it.label },
        )
        // A docked-able floating pane keeps the move items right after Dock.
        val floating = paneMenu(floating = true, zoomed = false, paneCount = 2, canMoveToNewTab = true, canMoveToTab = true).map { it.action }
        assertEquals(listOf(PaneAction.Dock, PaneAction.Minimize, PaneAction.MoveToTab, PaneAction.MoveToNewTab), floating.subList(floating.indexOf(PaneAction.Dock), floating.indexOf(PaneAction.Dock) + 4))
    }

    @Test
    fun stashingAPaneIsListedAfterFloatAndExplainsWhenItIsRefused() {
        val tiled = paneMenu(floating = false, zoomed = false, paneCount = 2, canStash = true)
        assertEquals(MenuItem(PaneAction.Minimize, "Float and Minimize"), tiled[tiled.indexOfFirst { it.action == PaneAction.Float } + 1])
        val floating = paneMenu(floating = true, zoomed = false, paneCount = 2, canStash = true)
        assertEquals(MenuItem(PaneAction.Minimize, "Minimize Floating Window"), floating[floating.indexOfFirst { it.action == PaneAction.Dock } + 1])

        // Connected, but the server would refuse: disabled, and says why.
        val blocked = paneMenu(floating = false, zoomed = false, paneCount = 1, canStash = false).single { it.action == PaneAction.Minimize }
        assertFalse(blocked.enabled)
        assertEquals("The last pane on screen", blocked.note)
        // Offline: disabled with no note, since the connection is the reason.
        val offline = paneMenu(floating = false, zoomed = false, paneCount = 2, canStash = true, connected = false).single { it.action == PaneAction.Minimize }
        assertFalse(offline.enabled)
        assertNull(offline.note)
    }

    @Test
    fun theStashCommandsOfThePaletteFollowTheFloatItem() {
        val items = paletteItems(full.copy(canStash = true, floatingToggle = true))
        val float = items.indexOfFirst { it.action == PaletteAction.Float }
        assertEquals(MenuItem(PaletteAction.Minimize, "Float and Minimize"), items[float + 1])
        assertEquals(MenuItem(PaletteAction.MinimizeAll, "Minimize Floating Windows"), items[float + 2])

        val floating = paletteItems(full.copy(floating = true, canStash = true))
        assertEquals("Minimize Floating Window", floating.single { it.action == PaletteAction.Minimize }.label)

        val refused = full.copy(canStash = false, floatingToggle = null)
        assertFalse(PaletteAction.Minimize in refused.enabled())
        assertFalse(PaletteAction.MinimizeAll in refused.enabled())
        assertTrue(PaletteAction.Minimize in full.copy(canStash = true).enabled())
        assertTrue(PaletteAction.MinimizeAll in full.copy(floatingToggle = false).enabled())
        assertFalse(PaletteAction.Minimize in full.copy(canStash = true, connected = false).enabled())
        assertFalse(PaletteAction.MinimizeAll in full.copy(floatingToggle = true, tab = false).enabled())
    }

    @Test
    fun theCapsuleCornerCommandsFollowThePaneMovesAndDisableTheShownCorner() {
        val items = paletteItems(full.copy(capsuleCorner = CapsuleCorner.TopRight))
        // The jumps over the history and the two places (#634) stand between the two (#543).
        assertTrue(items.indexOfLast { it.action is PaletteAction.MovePane } < items.indexOfFirst { it.action is PaletteAction.Jump })
        val moves = items.indexOfLast { it.action is PaletteAction.Jump }
        assertEquals(
            CapsuleCorner.entries.map { MenuItem<PaletteAction>(PaletteAction.MoveCapsules(it), "Move Minimized Windows to ${it.label.lowercase()}", it != CapsuleCorner.TopRight) },
            items.subList(moves + 3, moves + 7),
        )
        assertEquals("Move Minimized Windows to top left", items[moves + 3].label)
        assertFalse(PaletteAction.MoveCapsules(CapsuleCorner.TopRight) in full.copy(capsuleCorner = CapsuleCorner.TopRight).enabled())
        assertTrue(PaletteAction.MoveCapsules(CapsuleCorner.TopLeft) in full.copy(capsuleCorner = CapsuleCorner.TopRight).enabled())
        // The unit's default is the app's default corner.
        assertFalse(PaletteAction.MoveCapsules(DefaultCapsuleCorner) in full.enabled())
    }

    @Test
    fun theMoveCommandsOfThePaletteFollowTheStashCommands() {
        val some = setOf(PaneDirection.Left, PaneDirection.Down)
        val items = paletteItems(full.copy(moves = some))
        val all = items.indexOfFirst { it.action == PaletteAction.MinimizeAll }
        assertEquals(
            PaneDirection.entries.map { MenuItem<PaletteAction>(PaletteAction.MovePane(it), it.label, it in some) },
            items.subList(all + 1, all + 5),
        )
        assertEquals(
            some.map { PaletteAction.MovePane(it) }.toSet(),
            full.copy(moves = some).enabled().filterIsInstance<PaletteAction.MovePane>().toSet(),
        )
        assertTrue(full.enabled().none { it is PaletteAction.MovePane })
        val every = PaneDirection.entries.toSet()
        assertTrue(full.copy(moves = every, pane = false).enabled().none { it is PaletteAction.MovePane })
        assertTrue(full.copy(moves = every, connected = false).enabled().none { it is PaletteAction.MovePane })
    }

    @Test
    fun typingMoveRunsAPaneMoveBeforeACornerMove() {
        // The palette runs the first enabled match on Enter: an enabled pane move comes before the corner moves, which
        // are always enabled (#220). `Remove Remote` and the tab moves match "move" too; here they are disabled.
        val items = paletteItems(full.copy(removable = false, moves = setOf(PaneDirection.Down)))
        assertEquals(PaletteAction.MovePane(PaneDirection.Down), items.first { it.enabled && it.label.contains("move", true) }.action)
    }

    @Test
    fun typingTopOrBottomRunsAScrollBeforeACornerMove() {
        // The corner moves name a top and a bottom corner and are always enabled but one; the first match is the scroll (#543).
        val items = paletteItems(full)
        assertEquals(PaletteAction.Jump(PaneJump.Top), items.first { it.enabled && it.label.contains("top", true) }.action)
        assertEquals(PaletteAction.Jump(PaneJump.Bottom), items.first { it.enabled && it.label.contains("bottom", true) }.action)
    }

    @Test
    fun aDisabledStashCommandOfThePaletteSaysWhy() {
        fun note(u: PaletteUnits) = paletteItems(u).single { it.action == PaletteAction.Minimize }.note
        assertEquals("The last pane on screen", note(full.copy(canStash = false)))
        assertNull(note(full.copy(canStash = true)))
        // Offline the connection is the reason: no note.
        assertNull(note(full.copy(canStash = false, connected = false)))
        // No pane to stash: nothing to explain either.
        assertNull(note(full.copy(canStash = false, pane = false)))
    }

    @Test
    fun minimizeSendsMinimizePane() {
        val commands = mutableListOf<Pair<String, Map<String, Any?>>>()
        runPaneLayoutAction(PaneAction.Minimize, "b", { name, args -> commands.add(name to args.toMap()) }, {}, {})
        assertEquals(listOf("minimizePane" to mapOf("block" to "b")), commands)
    }

    @Test
    fun aLoneFloatingPaneKeepsRestorePaneInNewTabAndHasNoMovePaneToNewTab() {
        val actions = paneMenu(true, false, 1, hasTiledPane = false, canMoveToNewTab = true, canMoveToTab = true).map { it.action }

        assertTrue(PaneAction.RestoreInNewTab in actions)
        assertFalse(PaneAction.MoveToNewTab in actions)
    }

    @Test
    fun moveItemsAreDisabledWithoutTheConnection() {
        val menu = paneMenu(false, false, 2, canMoveToNewTab = true, canMoveToTab = true, connected = false)

        for (action in listOf(PaneAction.MoveToTab, PaneAction.MoveToNewTab)) {
            assertFalse(menu.single { it.action == action }.enabled)
        }
    }

    @Test
    fun movePaneToTabIsAbsentWithoutAHandler() {
        // PaneMenu passes canMoveToTab only with a handler; false keeps the item out, and the other one stays.
        val menu = paneMenu(false, false, 2, canMoveToNewTab = true, canMoveToTab = false).map { it.action }

        assertFalse(PaneAction.MoveToTab in menu)
        assertTrue(PaneAction.MoveToNewTab in menu)
        assertTrue(paneMenu(false, false, 2).none { it.action == PaneAction.MoveToTab || it.action == PaneAction.MoveToNewTab })
    }

    @Test
    fun aLonePaneCanFloatButOnlyAnAlreadyZoomedPaneCanExitFullScreen() {
        val soloMenu = paneMenu(false, false, 1)
        assertTrue(soloMenu.single { it.action == PaneAction.Float }.enabled)
        assertTrue(soloMenu.none { it.action == PaneAction.Zoom || it.action == PaneAction.Restore })
        assertEquals("Exit Full Screen", paneMenu(false, true, 1).single { it.action == PaneAction.Restore }.label)
        assertFalse(PaletteAction.Zoom in full.copy(paneCount = 1).listed())
        assertTrue(PaletteAction.Zoom in full.copy(paneCount = 1, zoomed = true).enabled())
        assertTrue(PaletteAction.Zoom in full.enabled())
    }

    @Test
    fun theKeyboardPickerListsBothTiledAndFloatingPanesInDisplayOrder() {
        val window = WindowInfo(
            id = "window:1",
            layout = LayoutNode(
                dir = "row", first = LayoutNode(block = "left"), second = LayoutNode(block = "right"),
            ),
            floating = listOf(FloatingLayer("floating")),
        )

        assertEquals(listOf("left", "right", "floating"), keyboardPaneBlocks(window))
        val zoomed = window.copy(zoomed = "right")
        val visible = keyboardPaneBlocks(zoomed)
        assertEquals(listOf("right", "floating"), visible)
        assertEquals(listOf("Pane 2", "Pane 3"), visible.map { paneLabel(tabBlocks(zoomed), it) })
    }

    @Test
    fun aZoomedFloatingPaneIsDrawnOnceAsTheZoomedPane() {
        val window = WindowInfo(
            id = "window:1",
            layout = LayoutNode(block = "docked"),
            floating = listOf(FloatingLayer("first"), FloatingLayer("second")),
        )

        assertEquals(listOf("first", "second"), drawnFloating(window).map { it.block })
        assertEquals(listOf("second"), drawnFloating(window.copy(zoomed = "first")).map { it.block })
        assertEquals(listOf("first", "second"), drawnFloating(window.copy(zoomed = "docked")).map { it.block })
        assertEquals(emptyList<FloatingLayer>(), drawnFloating(window.copy(floating = listOf(FloatingLayer("first")), zoomed = "first")))
    }

    @Test
    fun onlyAFocusedFloatingPaneDimsTheDockedOnes() {
        val window = WindowInfo(
            id = "window:1",
            layout = LayoutNode(block = "docked"),
            floating = listOf(FloatingLayer("first"), FloatingLayer("second")),
        )

        assertTrue(dimsDocked(drawnFloating(window), "second"))
        assertFalse(dimsDocked(drawnFloating(window), "docked"))
        assertFalse(dimsDocked(drawnFloating(window), null))
        // A zoomed floating pane is drawn as the zoomed pane, with nothing under it to dim.
        assertFalse(dimsDocked(drawnFloating(window.copy(zoomed = "first")), "first"))
        assertFalse(dimsDocked(drawnFloating(window.copy(floating = emptyList())), "docked"))
    }

    /** A tab whose [blocks] are docked side by side, in that order. */
    private fun tiled(vararg blocks: String): WindowInfo = WindowInfo(
        id = "window:1",
        layout = blocks.map { LayoutNode(block = it) }.reduceRight { node, rest -> LayoutNode(dir = "row", first = node, second = rest) },
    )

    @Test
    fun aTabWithOnePaneHasNoFocusCommand() {
        assertEquals(emptyList<FocusPaneCommand>(), focusPaneCommands(tiled("a"), UiState(blocks = mapOf("a" to BlockInfo(title = "zsh"))), focused = "a"))
    }

    @Test
    fun everyPaneButTheFocusedOneGetsAFocusCommandInOrderWithItsLabelAndTitle() {
        val blocks = mapOf("a" to BlockInfo(title = "zsh"), "b" to BlockInfo(title = "vim"), "c" to BlockInfo(title = "htop"))

        assertEquals(
            listOf(FocusPaneCommand("Focus Pane: Pane 1 · zsh", "a"), FocusPaneCommand("Focus Pane: Pane 3 · htop", "c")),
            focusPaneCommands(tiled("a", "b", "c"), UiState(blocks = blocks), focused = "b"),
        )
    }

    @Test
    fun aPaneWithoutATitleIsNamedAsItsRowIs() {
        // The label counts every pane of the tab, the focused one too: the third pane is "Pane 3".
        // With no title, the row names a pane by what runs in it (#172), as the picker and the sidebar do.
        val blocks = mapOf("a" to BlockInfo(title = "zsh"), "b" to BlockInfo(program = "/bin/zsh"), "c" to BlockInfo(program = "htop"))

        assertEquals(
            listOf(FocusPaneCommand("Focus Pane: Pane 2 · zsh", "b"), FocusPaneCommand("Focus Pane: Pane 3 · htop", "c")),
            focusPaneCommands(tiled("a", "b", "c"), UiState(blocks = blocks), focused = "a"),
        )
    }

    @Test
    fun aFocusCommandSaysWhatThatPaneResumes() {
        // The palette's pane commands carry the line the pane's row says, so a touch user meets it there (#800).
        val blocks = mapOf("a" to BlockInfo(title = "zsh"), "b" to BlockInfo(title = "claude", resume = "claude"),
            "c" to BlockInfo(title = "htop"))
        val state = UiState(session = "s", blocks = blocks)
        assertEquals(
            listOf(
                FocusPaneCommand("Focus Pane: Pane 2 · claude", "b", description = "claude resumes after a restart"),
                FocusPaneCommand("Focus Pane: Pane 3 · htop", "c", description = null),
            ),
            focusPaneCommands(tiled("a", "b", "c"), state, focused = "a"),
        )
        val window = tiled("a", "b", "c").copy(zoomed = "a")
        assertEquals(
            listOf(
                FullScreenPaneCommand("Full Screen Pane: Pane 2 · claude", "b", description = "claude resumes after a restart"),
                FullScreenPaneCommand("Full Screen Pane: Pane 3 · htop", "c", description = null),
            ),
            fullScreenPaneCommands(window, state),
        )
    }

    @Test
    fun aPaneWithoutAProgramIsATerminalNotATab() {
        // The server has not reported b's program yet (#181): the tab's fallback name is not the pane's.
        val window = tiled("a", "b").copy(zoomed = "a")
        val state = UiState(session = "s", blocks = mapOf("a" to BlockInfo(program = "zsh"), "b" to BlockInfo()))
        assertEquals("Terminal", zoomPaneName(state, window, "b"))
        assertEquals("Full Screen Pane: ${paneLabel(tabBlocks(window), "b")} · Terminal", fullScreenPaneCommands(window, state).single().label)
        // A tab of one such pane is still a Tab in the sidebar.
        assertEquals("Tab", tabTitle(state, tiled("b")))
    }

    @Test
    fun aPaneTheServerLabelledFromItsIdIsATerminal() {
        // Rex names a block it has no label for "Block <8 hex>" (#198), as it names such a tab "Window <8 hex>".
        val window = tiled("a", "b").copy(zoomed = "a")
        val state = UiState(session = "s", blocks = mapOf(
            "a" to BlockInfo(program = "zsh"),
            "b" to BlockInfo(title = "Block 9ac42573", titleIsLabel = true),
        ))
        assertEquals("Terminal", zoomPaneName(state, window, "b"))
        val label = paneLabel(tabBlocks(window), "b")
        assertEquals("Full Screen Pane: $label · Terminal", fullScreenPaneCommands(window, state).single().label)
        assertEquals("Focus Pane: $label · Terminal", focusPaneCommands(window.copy(zoomed = null), state, focused = "a").single().label)
        // A label the user gave the block still names it.
        val named = state.copy(blocks = state.blocks + ("b" to BlockInfo(title = "Block notes", titleIsLabel = true, givenName = "Block notes")))
        assertEquals("Block notes", zoomPaneName(named, window, "b"))
    }

    @Test
    fun aTabLabelledBlockFromItsIdFallsBackAsAWindowOneDoes() {
        assertEquals("", ownTabLabel("Block 9ac42573"))
        assertEquals("Block 9ac4257", ownTabLabel("Block 9ac4257"))
        for (label in listOf("Window 0b0b0b0b", "Block 0b0b0b0b")) {
            assertEquals(label, "Tab", TabInfo("window:b", label).displayName("s"))
            assertEquals(label, "zsh", TabInfo("window:b", label, program = "zsh").displayName("s"))
            assertEquals(label, "Tab", tabTitle(UiState(session = "s"), WindowInfo("window:b", label, layout = LayoutNode(block = "b"))))
        }
        val window = WindowInfo("window:b", "Window 0b0b0b0b", layout = LayoutNode(block = "b"))
        fun titled(block: BlockInfo) = tabTitle(UiState(session = "s", blocks = mapOf("b" to block)), window)
        assertEquals("Tab", titled(BlockInfo(title = "Block 9ac42573", titleIsLabel = true)))
        assertEquals("zsh", titled(BlockInfo(program = "zsh", title = "Block 9ac42573", titleIsLabel = true)))
        assertEquals("Block 9ac42573", titled(BlockInfo(title = "Block 9ac42573")))
    }

    @Test
    fun thePaletteNamesAPaneAsTheMinimapsPickerDoes() {
        // No title and a version for a program, a pane's label in its title's place, which names it before its
        // program (#236), and a title of two lines (#172).
        val window = tiled("a", "b", "c").copy(zoomed = "a")
        val state = UiState(session = "s", blocks = mapOf(
            "a" to BlockInfo(program = "2.1.3"),
            "b" to BlockInfo(program = "zsh", title = "server", titleIsLabel = true, givenName = "server"),
            "c" to BlockInfo(program = "zsh", title = "build\nlog"),
        ))

        val names = tabBlocks(window).associateWith { zoomPaneName(state, window, it) }
        assertEquals(mapOf("a" to "Terminal", "b" to "server", "c" to "build log"), names)
        val fullScreen = fullScreenPaneCommands(window, state)
        assertEquals(listOf("b", "c"), fullScreen.map { it.block })
        for (command in fullScreen) {
            assertEquals("Full Screen Pane: ${paneLabel(tabBlocks(window), command.block)} · ${names[command.block]}", command.label)
        }
        val focus = focusPaneCommands(window.copy(zoomed = null), state, focused = "a")
        assertEquals(listOf("b", "c"), focus.map { it.block })
        for (command in focus) {
            assertEquals("Focus Pane: ${paneLabel(tabBlocks(window), command.block)} · ${names[command.block]}", command.label)
        }
    }

    @Test
    fun aFocusCommandNamesItsPaneAsThePaneMenuNamesItsTarget() {
        val window = tiled("a", "b", "c")
        val blocks = mapOf("b" to BlockInfo(title = "vim"))

        // The menu's heading is the pane's label; the picker and the palette add the pane's name to it.
        val commands = focusPaneCommands(window, UiState(blocks = blocks), focused = "a")
        assertEquals(listOf("b", "c"), commands.map { it.block })
        for (command in commands) {
            val label = paneLabel(tabBlocks(window), command.block)!!
            assertTrue(command.label, command.label.startsWith("Focus Pane: $label · "))
        }
    }

    @Test
    fun aZoomedTabOffersOnlyThePanesItDrawsNumberedInTheWholeTab() {
        // Zoomed, the tab draws "b" and the floating "f"; the docked "a" is not on screen.
        // The floating pane keeps the number it has in the whole tab, as in the pane menu and the picker.
        val window = tiled("a", "b").copy(floating = listOf(FloatingLayer("f")), zoomed = "b")

        assertEquals(
            listOf(FocusPaneCommand("Focus Pane: Pane 3 · htop", "f")),
            focusPaneCommands(window, UiState(blocks = mapOf("f" to BlockInfo(program = "htop"))), focused = "b"),
        )
        assertEquals(listOf("b", "f"), keyboardPaneBlocks(window))
    }

    @Test
    fun aZoomedTabOffersEveryOtherPaneFullScreenInThePickersOrder() {
        // The keyboard's way to the minimap's picker (#157): the tiled panes the zoom hides, then the floating one.
        val window = tiled("a", "b", "c").copy(floating = listOf(FloatingLayer("f")), zoomed = "b")
        val blocks = mapOf("a" to BlockInfo(title = "zsh"), "c" to BlockInfo(program = "zsh"), "f" to BlockInfo(title = "htop"))

        val commands = fullScreenPaneCommands(window, UiState(blocks = blocks))
        assertEquals(
            listOf(
                FullScreenPaneCommand("Full Screen Pane: Pane 1 · zsh", "a"),
                FullScreenPaneCommand("Full Screen Pane: Pane 3 · zsh", "c"),
                FullScreenPaneCommand("Full Screen Pane: Pane 4 · htop", "f"),
            ),
            commands,
        )
        // In the order of the picker's cells, as the minimap numbers them.
        val map = zoomMap(window, rtl = false, rules = fakeEvenPaneRects()) { null }!!
        assertEquals(map.cells.map { it.block } - "b", commands.map { it.block })
        // A floating pane made full screen offers the tiled ones.
        assertEquals(listOf("a", "b", "c"), fullScreenPaneCommands(window.copy(zoomed = "f"), UiState(blocks = blocks)).map { it.block })
    }

    @Test
    fun aTabNotZoomedHasNoFullScreenPaneCommand() {
        // Zoom Pane makes the focused pane full screen; these switch it once one is.
        assertEquals(emptyList<FullScreenPaneCommand>(), fullScreenPaneCommands(tiled("a", "b"), UiState()))
        assertEquals(emptyList<FullScreenPaneCommand>(), fullScreenPaneCommands(tiled("a", "b").copy(zoomed = "x"), UiState()))
    }

    @Test
    fun menuHeadingAndCommandsUseTheSameTarget() {
        val focused = "block:focused"
        val tapped = "block:tapped"
        val panes = listOf(focused, tapped)
        assertEquals("Pane 1", paneLabel(panes, focused))
        assertEquals("Pane 2", paneLabel(panes, tapped))
        assertEquals(null, paneLabel(panes, "block:removed"))

        val actions = paneMenu(floating = true, zoomed = true, paneCount = panes.size)
        val layoutActions = setOf(PaneSplit.Right, PaneSplit.Below, PaneSplit.Left, PaneSplit.Above, PaneSplit.Auto, PaneAction.Dock, PaneAction.Restore, PaneAction.Close)
        val commands = mutableListOf<Pair<String, Map<String, Any?>>>()
        val closeRequests = mutableListOf<String>()
        for (item in actions.filter { it.action in layoutActions }) {
            assertTrue(item.enabled)
            runPaneLayoutAction(
                item.action, tapped,
                send = { name, args -> commands.add(name to args.toMap()) },
                onClose = { closeRequests.add(it) },
                onAutoSplit = { target -> commands.add("auto" to mapOf("block" to target)) },
            )
        }
        assertEquals(listOf(
            "split" to mapOf("block" to tapped, "dir" to "right"),
            "split" to mapOf("block" to tapped, "dir" to "below"),
            "split" to mapOf("block" to tapped, "dir" to "left"),
            "split" to mapOf("block" to tapped, "dir" to "above"),
            "auto" to mapOf("block" to tapped),
            "dock" to mapOf("block" to tapped),
            "unzoom" to mapOf("block" to tapped),
        ), commands)
        assertEquals(listOf(tapped), closeRequests)
    }

    @Test
    fun aCopyThatReadsNoTextKeepsTheClipboard() {
        // The core gives "" when it cannot read the pane, and for a blank screen or selection
        // (it trims blanks): the clipboard keeps what it had.
        assertNull(paneCopyText(""))
        // What the core returns, it returns trimmed: that is the copy.
        assertEquals("a  b", paneCopyText("a  b"))
        assertEquals("ls -la", paneCopyText("ls -la"))
    }

    @Test
    fun aPasteThatRunsNothingIsNotAskedAbout() {
        // An empty clipboard is not sent at all, so there is nothing to ask.
        assertNull(pasteQuestion("", bracketed = false))
        assertNull(pasteQuestion("ls -la", bracketed = false))
        // A tab completes or indents: it ends no line.
        assertNull(pasteQuestion("ls\t-la", bracketed = false))
    }

    @Test
    fun aPasteOfSeveralLinesAsksWithTheirNumber() {
        assertEquals("Paste 3 lines?", pasteQuestion("ls\npwd\nwhoami", bracketed = false))
        // The line break that ends the text starts no line.
        assertEquals("Paste 3 lines?", pasteQuestion("ls\npwd\nwhoami\n", bracketed = false))
        // A carriage return with its line feed is one line break, and one alone is one too.
        assertEquals("Paste 2 lines?", pasteQuestion("ls\r\npwd", bracketed = false))
        assertEquals("Paste 2 lines?", pasteQuestion("ls\r\npwd\r\n", bracketed = false))
        assertEquals("Paste 2 lines?", pasteQuestion("ls\rpwd", bracketed = false))
    }

    @Test
    fun aPasteOfOneLineThatRunsOrSteersAsksWithoutANumber() {
        // One line ending in a line break arrives with Enter, and the title says so.
        assertEquals("Paste this line and press Enter?", pasteQuestion("ls\n", bracketed = false))
        assertEquals("Paste this line and press Enter?", pasteQuestion("ls\r\n", bracketed = false))
        assertEquals("Paste this line and press Enter?", pasteQuestion("ls\r", bracketed = false))
        // An escape character starts a key or a terminal sequence, also on a line that ends.
        assertEquals("Paste text with control characters?", pasteQuestion("ls\u001b[A", bracketed = false))
        assertEquals("Paste text with control characters?", pasteQuestion("ls\u001b[A\n", bracketed = false))
    }

    @Test
    fun aPasteIntoATerminalWithBracketedPasteIsNeverAskedAbout() {
        // The program gets the text as one paste and runs nothing by itself.
        for (text in listOf("", "ls -la", "ls\n", "ls\npwd\nwhoami", "ls\r\npwd\r\n", "ls\t-la", "ls\u001b[A")) {
            assertNull(text, pasteQuestion(text, bracketed = true))
        }
    }

    @Test
    fun aKeyboardTextWithALineBreakOrAControlCharacterIsAPaste() {
        for (text in listOf("ls\npwd", "ls\r\npwd", "ls\n", "\nls", "ls\u001b[A", "a\u0003", "\n\n")) {
            assertTrue(text, keyboardTextIsPaste(text))
        }
    }

    @Test
    fun typedKeyboardTextAndItsEnterAreNoPaste() {
        // Letters, a syllable, an emoji and a tab are typed; so is the Enter a keyboard commits as one line break.
        for (text in listOf("a", "한", "받아쓰기🙂", "ls -la", "ls\t-la", "\t", "\n", "\r", "\r\n")) {
            assertFalse(text, keyboardTextIsPaste(text))
        }
    }

    @Test
    fun aSessionsAndATabsMenuAddThemToTheHomeScreenWhereTheirCallerOffersIt() {
        // Just before Close, enabled offline too: a shortcut names its target by ids alone (#545).
        val tab = tabMenu(false, true, true, homeScreen = true)
        assertEquals(listOf(TabAction.Rename, TabAction.MarkUnread, TabAction.Mute, TabAction.MoveForward, TabAction.MoveBackward, TabAction.AddToHomeScreen,
            TabAction.Close), tab.map { it.action })
        val session = sessionMenu(connected = false, up = true, down = true, homeScreen = true)
        // Add New Tab to Home Screen (#671) right after it.
        assertEquals(listOf(SessionAction.Rename, SessionAction.MoveUp, SessionAction.MoveDown, SessionAction.AddToHomeScreen,
            SessionAction.AddNewTabToHomeScreen, SessionAction.Close), session.map { it.action })
        for (item in listOf(tab.single { it.action == TabAction.AddToHomeScreen }, session.single { it.action == SessionAction.AddToHomeScreen })) {
            assertEquals(AddToHomeScreenCommand, item.label)
            assertTrue(item.enabled)
            assertNull(item.note)
        }
        // A home screen that pins nothing greys it out and says why.
        val greyed = tabMenu(true, true, true, homeScreen = false).single { it.action == TabAction.AddToHomeScreen }
        assertFalse(greyed.enabled)
        assertEquals(NoHomeShortcutNote, greyed.note)
        assertEquals(NoHomeShortcutNote, sessionMenu(homeScreen = false).single { it.action == SessionAction.AddToHomeScreen }.note)
        // The overview's session chips, and any other caller that does not offer it, leave it out.
        assertTrue(sessionMenu(true).none { it.action == SessionAction.AddToHomeScreen })
        assertTrue(tabMenu(true, true, true).none { it.action == TabAction.AddToHomeScreen })
    }

    @Test
    fun noMenuOfARemoteASessionATabOrAPaneNamesSettings() {
        val labels = remoteMenu("connected", false, ssh = true).map { it.label } + sessionMenu().map { it.label } + tabMenu(true, true, true).map { it.label } +
            paneMenu(false, false, 2).map { it.label }

        assertTrue(labels.toString(), labels.none { it.contains("Settings") })
        // The pane's menu makes no tab and no session.
        assertTrue(paneMenu(false, false, 2).none { it.label.startsWith("New") })
    }

    @Test
    fun thePaletteListsEverySavedRemoteAndEveryUnitsCommands() {
        val listed = full.listed()

        assertTrue(PaletteAction.GoToRemote(workstation) in listed && PaletteAction.GoToRemote(mac) in listed)
        for (action in listOf(
            PaletteAction.AddRemote, PaletteAction.RemoveRemote, PaletteAction.Reconnect, PaletteAction.NewSession, PaletteAction.NewTab,
            PaletteAction.RenameSession, PaletteAction.RenameTab, PaletteAction.MoveTabForward, PaletteAction.MoveTabBackward,
            PaletteAction.CloseTab, PaletteAction.CloseSession,
            PaletteAction.TextLarger, PaletteAction.TextSmaller, PaletteAction.TextReset, PaletteAction.ForwardPort, PaletteAction.Settings,
            PaneSplit.Right, PaneSplit.Below, PaneSplit.Left, PaneSplit.Above, PaneSplit.Auto, PaletteAction.Zoom, PaletteAction.Float, PaletteAction.ClosePane,
            PaletteAction.UndoClose,
            PaletteAction.Minimize, PaletteAction.MinimizeAll,
        ) + PaneJump.entries.map { PaletteAction.Jump(it) } + CapsuleCorner.entries.map { PaletteAction.MoveCapsules(it) } + PaneDirection.entries.map { PaletteAction.MovePane(it) }) assertTrue(action.toString(), action in listed)
        // Connected: every command runs, but Reconnect, which is for a remote that is down. A tab with
        // a place on each side can move either way; `full` alone says nothing of its place. The stash
        // commands run only where the tab allows them (`canStash`, `floatingToggle`), and a pane
        // moves only toward a neighbour (`moves`).
        val moves = PaneDirection.entries.toSet()
        assertEquals(
            listed.toSet() - PaletteAction.Reconnect - PaletteAction.MoveCapsules(DefaultCapsuleCorner) - PaletteAction.UndoClose,
            full.copy(tabForward = true, tabBackward = true, canStash = true, floatingToggle = true, moves = moves, previousPlace = true, nextPlace = true).enabled(),
        )
        assertEquals(
            setOf(PaletteAction.Minimize, PaletteAction.MinimizeAll, PaletteAction.MoveCapsules(DefaultCapsuleCorner)),
            listed.toSet() - full.copy(tabForward = true, tabBackward = true, moves = moves, previousPlace = true, nextPlace = true).enabled() - PaletteAction.Reconnect - PaletteAction.UndoClose,
        )
    }

    @Test
    fun aCommandStaysListedWhenItsUnitIsMissingAndIsDisabled() {
        // Whatever is missing, the same commands are listed: only what can run changes.
        val none = full.copy(connected = false, session = false, tab = false, pane = false, paneCount = 0, removable = false)
        assertEquals(full.listed(), none.listed())
        assertEquals(
            // The corner of the capsules is the phone's own setting, as the text size is: it needs no connection.
            setOf(PaletteAction.GoToRemote(workstation), PaletteAction.GoToRemote(mac), PaletteAction.AddRemote, PaletteAction.Settings) +
                CapsuleCorner.entries.filter { it != DefaultCapsuleCorner }.map { PaletteAction.MoveCapsules(it) },
            none.enabled(),
        )
    }

    @Test
    fun thePaletteReconnectsARemoteThatIsDownWhenTheRailWould() {
        // The keyboard reaches Reconnect through the palette: the rail's menu is not focusable.
        val down = full.copy(connected = false, session = false, tab = false, pane = false, paneCount = 0)
        for (status in listOf("reconnecting", "error", "offline")) {
            assertTrue(status, PaletteAction.Reconnect in down.copy(canReconnect = connectionMark(status, removed = false).canReconnect).enabled())
        }
        // A first attempt that is under way, and the removed remote, are not connected again.
        for ((status, removed) in listOf("connecting" to false, "error" to true)) {
            assertFalse(status, PaletteAction.Reconnect in down.copy(canReconnect = connectionMark(status, removed).canReconnect).enabled())
        }
        assertEquals("Reconnect", paletteItems(down).single { it.action == PaletteAction.Reconnect }.label)
    }

    @Test
    fun withoutTheConnectionThePalettesPaneCommandsStopButTheTextSizeOfAShownPane() {
        // As in the pane's menu: the text size is the phone's own, the rest goes to the server.
        val offline = full.copy(connected = false).enabled()
        for (on in listOf(PaletteAction.TextLarger, PaletteAction.TextSmaller, PaletteAction.TextReset)) assertTrue(on.toString(), on in offline)
        for (off in listOf(PaneSplit.Right, PaletteAction.Zoom, PaletteAction.Float, PaletteAction.ClosePane, PaletteAction.NewTab)) {
            assertFalse(off.toString(), off in offline)
        }
    }

    @Test
    fun thePaletteJumpsOverAShownPanesHistoryUnderRexsNamesWithoutTheConnection() {
        val jumps = PaneJump.entries.map { PaletteAction.Jump(it) }
        // Rex for macOS's titles, in its order: the two prompts, then the two ends of the scrollback.
        assertEquals(
            listOf("Jump to Previous Prompt", "Jump to Next Prompt", "Scroll to Top", "Scroll to Bottom"),
            paletteItems(full).filter { it.action is PaletteAction.Jump }.map { it.label },
        )
        // The native core takes the ordinal (`Pane.Jump`).
        assertEquals(listOf(0, 1, 2, 3), listOf(PaneJump.PromptPrevious, PaneJump.PromptNext, PaneJump.Top, PaneJump.Bottom).map { it.ordinal })
        // The history is on this device, as the text size is: the jumps need a shown pane and no connection.
        assertTrue(full.copy(connected = false).enabled().containsAll(jumps))
        assertTrue(full.copy(pane = false, paneCount = 0).enabled().none { it in jumps })
    }

    @Test
    fun thePaletteListsPreviousAndNextPlaceAfterTheJumpsEachEnabledWhereThereIsSuchAPlace() {
        val items = paletteItems(full)
        val jumps = items.indexOfLast { it.action is PaletteAction.Jump }
        assertEquals(
            listOf(MenuItem<PaletteAction>(PaletteAction.PreviousPlace, "Previous place", false), MenuItem<PaletteAction>(PaletteAction.NextPlace, "Next place", false)),
            items.subList(jumps + 1, jumps + 3),
        )
        // Each only where the history of the places visited has such an entry.
        assertEquals(setOf(PaletteAction.PreviousPlace), full.copy(previousPlace = true).enabled() - full.enabled())
        assertEquals(setOf(PaletteAction.NextPlace), full.copy(nextPlace = true).enabled() - full.enabled())
        // The places are this phone's own, as the jumps and the text size are: no session, pane or connection is needed.
        val bare = full.copy(connected = false, session = false, tab = false, pane = false, paneCount = 0, previousPlace = true, nextPlace = true)
        assertTrue(bare.enabled().containsAll(listOf(PaletteAction.PreviousPlace, PaletteAction.NextPlace)))
        // Typing "place" finds the two and nothing else.
        assertEquals(listOf("Previous place", "Next place"), items.filter { it.label.contains("place", true) }.map { it.label })
    }

    @Test
    fun undoCloseFollowsClosePaneAndIsOfferedOnlyWhileTheRemoteCanBeAskedForIt() {
        val listed = full.listed()
        val at = listed.indexOf(PaletteAction.ClosePane) + 1
        assertEquals(PaletteAction.UndoClose, listed[at])
        assertEquals("Undo Close", paletteItems(full)[at].label)
        // Nothing is held for an undo: listed and greyed out, with a pane shown and without one.
        for (units in listOf(full, full.copy(pane = false, paneCount = 0))) assertFalse(PaletteAction.UndoClose in units.enabled())
        // The state says the server holds what was closed last: offered then, also with no pane left to show.
        for (units in listOf(full, full.copy(pane = false, paneCount = 0))) assertTrue(PaletteAction.UndoClose in units.copy(canUndoClose = true).enabled())
        // With Undo Close lasts at Off no close is held, so the command is not listed at all (#793), whatever the state says.
        assertFalse(PaletteAction.UndoClose in full.copy(undoCloseOffered = false).listed())
        assertFalse(PaletteAction.UndoClose in full.copy(undoCloseOffered = false, canUndoClose = true).listed())
    }

    @Test
    fun withoutAPaneThePaneCommandsAreOffAndTheTabsStayOn() {
        val noPane = full.copy(pane = false, paneCount = 0).enabled()

        for (off in listOf(PaneSplit.Right, PaneSplit.Below, PaneSplit.Left, PaneSplit.Above, PaneSplit.Auto, PaletteAction.Zoom, PaletteAction.Float,
            PaletteAction.ClosePane, PaletteAction.TextLarger, PaletteAction.TextSmaller, PaletteAction.TextReset)) {
            assertFalse(off.toString(), off in noPane)
        }
        for (on in listOf(PaletteAction.NewTab, PaletteAction.RenameTab, PaletteAction.CloseTab, PaletteAction.CloseSession)) {
            assertTrue(on.toString(), on in noPane)
        }
    }

    @Test
    fun withoutATabOnlyTheSessionsAndTheRemotesCommandsRun() {
        val noTab = full.copy(tab = false, pane = false, paneCount = 0).enabled()

        assertFalse(PaletteAction.RenameTab in noTab || PaletteAction.CloseTab in noTab)
        assertTrue(PaletteAction.NewTab in noTab && PaletteAction.RenameSession in noTab && PaletteAction.CloseSession in noTab)
    }

    @Test
    fun withoutASessionOnlyTheRemotesCommandsRun() {
        val noSession = full.copy(session = false, tab = false, pane = false, paneCount = 0).enabled()

        for (off in listOf(PaletteAction.NewTab, PaletteAction.RenameSession, PaletteAction.CloseSession)) assertFalse(off.toString(), off in noSession)
        assertTrue(PaletteAction.NewSession in noSession && PaletteAction.RemoveRemote in noSession)
    }

    @Test
    fun aRemoteThatIsOfflineMakesNothingAndCanStillBeLeftOrRemoved() {
        val offline = full.copy(connected = false).enabled()

        assertFalse(PaletteAction.NewSession in offline || PaletteAction.NewTab in offline)
        assertTrue(PaletteAction.RemoveRemote in offline && PaletteAction.GoToRemote(mac) in offline)
    }

    @Test
    fun theOnlyPaneOfATabOffersOnlyCloseTabInThePalette() {
        val onlyPane = full.copy(paneCount = 1)
        assertFalse(PaletteAction.ClosePane in onlyPane.listed())
        assertTrue(PaletteAction.CloseTab in onlyPane.enabled())
    }

    @Test
    fun theRailsMarkOffersReconnectWhileTheRemoteIsDownAndNoFirstAttemptRuns() {
        assertFalse(connectionMark("connected", removed = false).canReconnect)
        // The first attempt is under way: there is nothing to restart.
        assertFalse(connectionMark("connecting", removed = false).canReconnect)
        assertFalse(connectionMark("idle", removed = false).canReconnect)
        assertTrue(connectionMark("error", removed = false).canReconnect)
        assertTrue(connectionMark("reconnecting", removed = false).canReconnect)
        assertTrue(connectionMark("handshaking", removed = false).canReconnect)
        // The removed remote has no connection left to restart.
        assertFalse(connectionMark("error", removed = true).canReconnect)
    }

    @Test
    fun theRailsMarkSaysWhatTheRemotesRowSays() {
        assertEquals(ConnectionLevel.Up, connectionMark("connected", removed = false).level)
        assertEquals(ConnectionLevel.Busy, connectionMark("connecting", removed = false).level)
        assertEquals(ConnectionLevel.Down, connectionMark("error", removed = false).level)
        // The core is at work on it, as on a first attempt.
        assertEquals(ConnectionLevel.Busy, connectionMark("reconnecting", removed = false).level)
        assertEquals(ConnectionLevel.Down, connectionMark("connected", removed = true).level)
        // Five states read apart.
        assertEquals(5, listOf("connected", "connecting", "reconnecting", "error", "handshaking").map { connectionMark(it, removed = false).word }.toSet().size)
    }

    @Test
    fun aStatusIsOnePhaseWithItsWordsAndItsLevel() {
        val phases = listOf(
            "connected" to ConnectionPhase.Connected,
            "connecting" to ConnectionPhase.Connecting,
            // Before the core's first report.
            "idle" to ConnectionPhase.Connecting,
            "reconnecting" to ConnectionPhase.Reconnecting,
            "error" to ConnectionPhase.Failed,
            // A status this app does not know.
            "handshaking" to ConnectionPhase.Offline,
        )
        for ((status, phase) in phases) {
            assertEquals(status, phase, connectionPhase(status, removed = false))
            // The removed remote is Removed whatever its connection said.
            assertEquals(status, ConnectionPhase.Removed, connectionPhase(status, removed = true))
        }
        assertEquals(
            listOf("Connected", "Connecting…", "Reconnecting…", "Connection failed", "Offline", "No network", "Local network access is off", "Removed"),
            ConnectionPhase.entries.map { it.words },
        )
        assertEquals(
            listOf(ConnectionLevel.Up, ConnectionLevel.Busy, ConnectionLevel.Busy, ConnectionLevel.Down, ConnectionLevel.Down, ConnectionLevel.Down,
                ConnectionLevel.Down, ConnectionLevel.Down),
            ConnectionPhase.entries.map { it.level },
        )
        assertEquals(
            listOf(ConnectionPhase.Reconnecting, ConnectionPhase.Failed, ConnectionPhase.Offline),
            ConnectionPhase.entries.filter { it.canReconnect },
        )
    }

    @Test
    fun theSurfacesNameTheConnectionAlikeForEveryStatus() {
        for (status in listOf("connected", "connecting", "idle", "reconnecting", "error", "handshaking", "local_network")) {
            val phase = connectionPhase(status, removed = false)
            // The rail's mark. The capsule over paused panes and the sidebar's dot draw this mark too.
            assertEquals(status, ConnectionMark(phase.level, phase.words, phase.canReconnect), connectionMark(status, removed = false))
            // The sidebar's second line: the same words in lower case, and nothing while connected.
            assertEquals(status, phase.words.lowercase().takeIf { phase != ConnectionPhase.Connected }, remoteRowNote(status, removed = false))
            if (phase == ConnectionPhase.Connected) continue
            // The empty pane area and the capsule's text, which are seen while the remote is down.
            assertEquals(status, phase.words, emptyText(UiState(status = status), "mac"))
            assertEquals(status, "${phase.words} · Input is paused", inputPausedText(connectionMark(status, removed = false)))
        }
        // The removed remote has no dot, no capsule, and its own sentence in the empty pane area.
        for (status in listOf("connected", "idle", "error")) {
            assertEquals(status, ConnectionMark(ConnectionLevel.Down, "Removed", canReconnect = false), connectionMark(status, removed = true))
            assertEquals(status, "Removed", remoteRowNote(status, removed = true))
        }
    }

    @Test fun absentNetworkHasOneMarkAndNoReconnect() {
        val mark = connectionMark("reconnecting", removed = false, noNetwork = true)
        assertEquals(ConnectionMark(ConnectionLevel.Down, "No network", canReconnect = false), mark)
        assertEquals("No network · Input is paused", inputPausedText(mark))
        assertEquals("no network", remoteRowNote("error", removed = false, noNetwork = true))
        assertEquals("No network", emptyText(UiState(status = "error"), "mac", noNetwork = true))
        assertEquals(listOf(EmptyAction.ShowRemotes), emptyActions(UiState(status = "error"), false, false, noNetwork = true))
        assertEquals(ConnectionPhase.Connected, connectionPhase("connected", false, noNetwork = true))
        assertEquals(ConnectionPhase.Removed, connectionPhase("error", true, noNetwork = true))
    }

    @Test fun aRemoteThatWaitsForTheLocalNetworkLeaveSaysSoAndOffersToAsk() {
        val state = UiState(status = "local_network")
        assertEquals(ConnectionPhase.LocalNetwork, connectionPhase("local_network", removed = false))
        // Nothing to retry: the remote is dialed once the leave is given.
        assertEquals(listOf(EmptyAction.AllowLocalNetwork, EmptyAction.ShowRemotes), emptyActions(state, removed = false, sidebar = false))
        assertEquals(listOf(EmptyAction.AllowLocalNetwork), emptyActions(state, removed = false, sidebar = true))
        // Once the system was asked from this screen, the settings are the other way to the leave.
        assertEquals(listOf(EmptyAction.AllowLocalNetwork, EmptyAction.OpenSettings, EmptyAction.ShowRemotes),
            emptyActions(state, removed = false, sidebar = false, localNetworkAsked = true))
        // The removed remote can only be left, as for every other status.
        assertEquals(listOf(EmptyAction.ShowRemotes), emptyActions(state, removed = true, sidebar = false))
    }

    @Test
    fun theEmptyPaneAreaOffersTheWayOutForThePhase() {
        // Connected: something to show is made here.
        assertEquals(listOf(EmptyAction.NewSession), emptyActions(UiState(status = "connected"), removed = false, sidebar = false))
        assertEquals(listOf(EmptyAction.NewTab), emptyActions(noTabs, removed = false, sidebar = false))
        // Down: try again now where the phase offers it, or go to another remote.
        for (status in listOf("reconnecting", "error", "handshaking")) {
            assertEquals(status, listOf(EmptyAction.Reconnect, EmptyAction.ShowRemotes), emptyActions(noTabs.copy(status = status), removed = false, sidebar = false))
        }
        // The first attempt is under way: there is nothing to restart.
        for (status in listOf("connecting", "idle")) {
            assertEquals(status, listOf(EmptyAction.ShowRemotes), emptyActions(UiState(status = status), removed = false, sidebar = false))
        }
        // The removed remote can only be left.
        assertEquals(listOf(EmptyAction.ShowRemotes), emptyActions(UiState(status = "idle"), removed = true, sidebar = false))
        // The open sidebar already shows the remotes.
        assertEquals(listOf(EmptyAction.Reconnect), emptyActions(UiState(status = "error"), removed = false, sidebar = true))
        assertEquals(emptyList<EmptyAction>(), emptyActions(UiState(status = "idle"), removed = true, sidebar = true))
        // Copy command is offered only for a failure with a one-line fix (SshDialogsTest).
        assertEquals(listOf("New Session", "New Tab", "Reconnect", "Copy command", "Show Remotes", "Allow Local Access", "Open Settings"),
            EmptyAction.entries.map { it.label })
    }

    private val sessionA = SessionInfo("session:a", tabs = listOf(TabInfo("window:a1")))

    /** Connected, with `session:b` selected, [listed] in the list, and [windows] from the core's own view of it. */
    private fun selected(vararg listed: SessionInfo, windows: List<WindowInfo> = emptyList()) =
        UiState(status = "connected", sessions = listed.toList(), session = "session:b", windows = windows, window = windows.firstOrNull()?.id)

    /**
     * The moments after a session is selected, as the core publishes them: before the attach
     * answer `windows` is empty and the session's row has no tabs (none of its views was read),
     * the tabs its follow read, or is not listed yet (a session just made).
     */
    private val waiting = listOf(
        selected(sessionA, SessionInfo("session:b")),
        selected(sessionA, SessionInfo("session:b", tabs = listOf(TabInfo("window:b1"), TabInfo("window:b2")))),
        selected(sessionA),
    )
    /** After the answer, or before it when its follow read it so: the session really has no tab. */
    private val noTabs = selected(sessionA, SessionInfo("session:b", tabs = emptyList()))
    /** After the answer: a docked tab, and a tab whose only pane floats (it has no layout). */
    private val docked = WindowInfo("window:b1", layout = LayoutNode(block = "block:b1"))
    private val allFloating = WindowInfo("window:b1", floating = listOf(FloatingLayer("block:b1", 0.1f, 0.1f, 0.5f, 0.5f)))
    /** After the answer: the session's own view, with a tab. */
    private val shown = selected(sessionA, SessionInfo("session:b", tabs = listOf(TabInfo("window:b1", active = true))), windows = listOf(docked))
    /** The attach was refused, or the user detached: sessions are listed and none is selected. */
    private val unchosen = UiState(status = "connected", sessions = listOf(sessionA, SessionInfo("session:b")))
    private val noSessions = UiState(status = "connected")

    @Test
    fun theEmptyPaneAreaSaysLoadingUntilTheSelectedSessionsOwnViewArrives() {
        for (state in waiting) {
            assertEquals(state.toString(), "Loading…", emptyText(state, "mac"))
            // New Tab would make a real tab in a session that may have some.
            for (sidebar in listOf(false, true)) assertEquals(state.toString(), emptyList<EmptyAction>(), emptyActions(state, removed = false, sidebar = sidebar))
        }
        assertEquals("No tabs in this session", emptyText(noTabs, "mac"))
        assertEquals(listOf(EmptyAction.NewTab), emptyActions(noTabs, removed = false, sidebar = false))
        assertEquals(listOf(EmptyAction.NewTab), emptyActions(noTabs, removed = false, sidebar = true))
    }

    @Test
    fun aShownTabIsDrawnWhetherItsPanesAreDockedOrAllFloating() {
        // The empty text is for a session without a tab, never for a tab that has panes.
        assertTrue(drawsPanes(docked))
        assertTrue(drawsPanes(allFloating))
        // A zoomed floating pane is still a pane of the tab.
        assertTrue(drawsPanes(allFloating.copy(zoomed = "block:b1")))
        // A tab the core lists with no pane at all (no layout, nothing floating) has nothing to draw.
        assertFalse(drawsPanes(WindowInfo("window:b1")))
    }

    @Test
    fun withoutASelectedSessionTheEmptyPaneAreaSaysWhetherThereIsOneToChoose() {
        assertEquals("No sessions on mac", emptyText(noSessions, "mac"))
        assertEquals("No sessions", emptyText(noSessions, ""))
        assertEquals(listOf(EmptyAction.NewSession), emptyActions(noSessions, removed = false, sidebar = false))
        assertEquals(listOf(EmptyAction.NewSession), emptyActions(noSessions, removed = false, sidebar = true))
        // The listed sessions are in the sidebar; Show Remotes opens it.
        assertEquals("Choose a session in the sidebar.", emptyText(unchosen, "mac"))
        assertEquals("Choose a session in the sidebar.", emptyText(unchosen, ""))
        assertEquals(listOf(EmptyAction.ShowRemotes, EmptyAction.NewSession), emptyActions(unchosen, removed = false, sidebar = false))
        assertEquals(listOf(EmptyAction.NewSession), emptyActions(unchosen, removed = false, sidebar = true))
    }

    @Test
    fun aRemoteThatIsDownSaysItsPhaseWhateverItsSessionsSay() {
        for (status in listOf("connecting", "idle", "reconnecting", "error", "handshaking")) {
            val phase = connectionPhase(status, removed = false)
            for (state in waiting + listOf(noTabs, shown, shown.copy(windows = listOf(allFloating)), unchosen, noSessions)) {
                val down = state.copy(status = status)
                assertEquals("$status $state", phase.words, emptyText(down, "mac"))
                assertEquals("$status $state", listOfNotNull(EmptyAction.Reconnect.takeIf { phase.canReconnect }, EmptyAction.ShowRemotes),
                    emptyActions(down, removed = false, sidebar = false))
                // The removed remote can only be left, whatever its core last said.
                assertEquals("$status $state", listOf(EmptyAction.ShowRemotes), emptyActions(down, removed = true, sidebar = false))
            }
        }
    }
    @Test
    fun aRemotesMoveIsGreyedOutAtAnEndAndThereIsNoneOnTheRemovedRow() {
        // #317: Move Up and Move Down stay listed where there is no place on that side.
        val top = remoteMenu("idle", removed = false, up = false, down = true).associate { it.action to it.enabled }
        assertEquals(false, top[RemoteAction.MoveUp])
        assertEquals(true, top[RemoteAction.MoveDown])
        val bottom = savedRemoteMenu(ssh = false, up = true, down = false).associate { it.action to it.enabled }
        assertEquals(true, bottom[RemoteAction.MoveUp])
        assertEquals(false, bottom[RemoteAction.MoveDown])
        assertTrue(remoteMenu("connected", removed = true, up = true, down = true).isEmpty())
    }

    @Test
    fun tabAndPaneMenusOfferMarkAsReadWhenUnreadAndMarkAsUnreadWhenRead() {
        val readTab = tabMenu(connected = true, forward = true, backward = true, unread = false)
        val unreadTab = tabMenu(connected = true, forward = true, backward = true, unread = true)
        assertEquals(
            listOf(TabAction.Rename, TabAction.MarkUnread, TabAction.Mute, TabAction.MoveForward, TabAction.MoveBackward, TabAction.Close),
            readTab.map { it.action },
        )
        assertEquals(
            listOf(TabAction.Rename, TabAction.MarkRead, TabAction.Mute, TabAction.MoveForward, TabAction.MoveBackward, TabAction.Close),
            unreadTab.map { it.action },
        )
        assertEquals(MarkUnreadCommand, readTab[1].label)
        assertEquals("Mark as Unread", readTab[1].label)
        assertEquals(MarkReadCommand, unreadTab[1].label)
        assertEquals("Mark as Read", unreadTab[1].label)
        // Local read state and a mute need no connection: Mark as Read and Mute stay enabled offline too.
        val offlineUnreadTab = tabMenu(connected = false, forward = true, backward = true, unread = true)
        assertEquals(listOf(TabAction.MarkRead, TabAction.Mute), offlineUnreadTab.filter { it.enabled }.map { it.action })

        val readPane = paneMenu(floating = false, zoomed = false, paneCount = 2, unread = false)
        val unreadPane = paneMenu(floating = false, zoomed = false, paneCount = 2, unread = true)
        val markIndex = readPane.indexOfFirst { it.action == PaneAction.MarkUnread }
        assertEquals(PaneAction.MarkRead, unreadPane[markIndex].action)
        assertTrue(unreadPane.none { it.action == PaneAction.MarkUnread })
        assertTrue(readPane.none { it.action == PaneAction.MarkRead })
        assertEquals("Mark as Read", unreadPane[markIndex].label)
        assertEquals(readPane.map { if (it.action == PaneAction.MarkUnread) PaneAction.MarkRead else it.action }, unreadPane.map { it.action })
        val offlineUnreadPane = paneMenu(floating = false, zoomed = false, paneCount = 2, connected = false, unread = true)
        assertEquals(
            setOf(PaneAction.MarkRead, PaneAction.Mute, PaneAction.Copy, PaneAction.TextLarger, PaneAction.TextSmaller, PaneAction.TextReset),
            offlineUnreadPane.filter { it.enabled }.map { it.action }.toSet(),
        )
    }

    @Test
    fun thePaletteAppendsAcrossRemoteCommandsAfterSettingsOnlyWhenPresent() {
        // Empty acrossRemotes leaves the palette's list unchanged, ending with Settings….
        assertEquals(PaletteAction.Settings, paletteItems(full).last().action)

        val extra = listOf(
            MenuItem<PaletteAction>(PaletteAction.GoToSession(mac, "session:m1"), "Go to Session: api · mac"),
            MenuItem<PaletteAction>(PaletteAction.GoToTab(mac, "session:m1", "window:m1"), "Go to Tab: deploy · mac"),
            MenuItem<PaletteAction>(PaletteAction.NewSessionOn(mac), "New Session on › mac"),
        )
        val withAcross = paletteItems(full.copy(acrossRemotes = extra))
        assertEquals(paletteItems(full) + extra, withAcross)
        val settingsAt = withAcross.indexOfLast { it.action == PaletteAction.Settings }
        assertEquals(extra, withAcross.drop(settingsAt + 1))
    }

    @Test
    fun clearTerminalNeedsItsOwnMethodAndAFocusedPane() {
        val clear = PaletteAction.ClearTerminal
        assertFalse(clear in full.copy(canResetTerminal = true).listed())
        val offered = full.copy(canClearTerminal = true)
        assertEquals(MenuItem(clear, "Clear Terminal", enabled = true), paletteItems(offered).single { it.action == clear })
        assertFalse(PaletteAction.ResetTerminal in offered.listed())
        val both = offered.copy(canResetTerminal = true).listed()
        assertEquals(listOf(clear, PaletteAction.ResetTerminal), both.drop(both.indexOf(PaletteAction.TextReset) + 1).take(2))
        for (units in listOf(offered.copy(connected = false), offered.copy(session = false), offered.copy(tab = false), offered.copy(pane = false))) {
            assertFalse(clear in units.enabled())
        }
    }

    @Test
    fun resetTerminalFollowsTheTextSizeAndIsListedOnlyWhereTheServerCanReset() {
        val listed = full.listed()
        // Reset Terminal asks the server: a server whose terminals cannot be reset is not offered it.
        assertFalse(PaletteAction.ResetTerminal in listed)
        val offered = full.copy(canResetTerminal = true)
        assertEquals(listed.indexOf(PaletteAction.TextReset) + 1, offered.listed().indexOf(PaletteAction.ResetTerminal))
        assertEquals(offered.listed().indexOf(PaletteAction.ResetTerminal) + 1, offered.listed().indexOf(PaletteAction.ForwardPort))
        assertEquals(MenuItem(PaletteAction.ResetTerminal, "Reset Terminal", enabled = true), paletteItems(offered).single { it.action == PaletteAction.ResetTerminal })
        assertTrue(PaletteAction.ResetTerminal in offered.enabled())
        // It runs for a focused pane, and is disabled without one.
        for (units in listOf(offered.copy(session = false), offered.copy(tab = false), offered.copy(pane = false, paneCount = 0))) {
            assertFalse("$units", PaletteAction.ResetTerminal in units.enabled())
            assertEquals(offered.listed(), units.listed())
        }
        // The core publishes the flag only on a connection whose server lists `reset`, and takes it back
        // when the link ends: after the link drops the item is not listed at all, and the next bootstrap
        // on a server that lists `reset` offers it again.
        val linkEnded = full.copy(connected = false)
        assertFalse(PaletteAction.ResetTerminal in linkEnded.listed())
        val bootstrapped = linkEnded.copy(connected = true, canResetTerminal = true)
        assertTrue(PaletteAction.ResetTerminal in bootstrapped.enabled())
        // The question it asks first.
        assertEquals("Reset Terminal?", ResetTerminalTitle)
        assertEquals("Reset", ResetTerminalConfirm)
        assertEquals("The screen and the scrollback are cleared and the terminal's modes are put back. A program that is running keeps running.", ResetTerminalText)
    }
}
