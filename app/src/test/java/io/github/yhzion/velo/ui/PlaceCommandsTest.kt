package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.Place
import io.github.yhzion.velo.core.PlaceBeing
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val workstation = "remote:w"
private val tabA = TabInfo("window:a")
private val tabB = TabInfo("window:b", active = true)
private val tabC = TabInfo("window:c")
private val tabsUnknown = SessionInfo("session:4", tabs = null)
private val sessions = listOf(
    SessionInfo("session:1", tabs = listOf(tabA, tabB)), SessionInfo("session:2", tabs = listOf(tabC)),
    SessionInfo("session:3", tabs = emptyList()), tabsUnknown,
)
private val windows = listOf(WindowInfo("window:a"), WindowInfo("window:b"))

/** A connected remote that shows the second tab of its first session. */
private val state = UiState(status = "connected", sessions = sessions, session = "session:1", windows = windows, window = "window:b")

class PlaceCommandsTest {

    @Test
    fun theShownPlaceIsTheTabTheStateNames() {
        assertEquals(Place(workstation, "session:1", "window:b"), shownPlace(workstation, state))
        assertEquals(Place(workstation, "session:1", "window:a"), shownPlace(workstation, state.copy(window = "window:a")))
    }

    @Test
    fun withoutANamedTabTheSessionIsShownWithTheTabItDraws() {
        // The tab its session marks active, else the first one it draws ([shownTabId]).
        assertEquals(Place(workstation, "session:1", "window:b"), shownPlace(workstation, state.copy(window = null)))
        val unmarked = listOf(SessionInfo("session:1", tabs = listOf(tabA, TabInfo("window:b"))))
        assertEquals(Place(workstation, "session:1", "window:a"), shownPlace(workstation, state.copy(window = null, sessions = unmarked)))
    }

    @Test
    fun aNamedTabThatClosedIsNoPlaceUntilTheRemoteNamesAnother() {
        // Closing the shown tab leaves its name in the state for a moment; the tab the remote shows next is the place.
        assertNull(shownPlace(workstation, state.copy(window = "window:closed")))
    }

    @Test
    fun aSessionIsShownAsItselfOnlyOnceItsTabsAreKnownToBeNone() {
        assertEquals(Place(workstation, "session:3"), shownPlace(workstation, UiState(status = "connected", sessions = sessions, session = "session:3")))
        // Another session was selected and its view has not arrived: nothing is shown yet.
        assertNull(shownPlace(workstation, UiState(status = "connected", sessions = sessions, session = "session:2")))
        // Its tabs are not known either.
        assertNull(shownPlace(workstation, UiState(status = "connected", sessions = sessions, session = "session:4")))
    }

    @Test
    fun nothingIsShownWhileTheRemoteIsDownOrShowsNoSession() {
        assertNull(shownPlace(workstation, state.copy(status = "reconnecting")))
        assertNull(shownPlace(workstation, state.copy(session = null)))
        assertNull(shownPlace(workstation, UiState(status = "idle")))
    }

    @Test
    fun aPlaceIsThereWhileItsRemoteIsUpAndListsIt() {
        assertEquals(PlaceBeing.There, placeInState(Place(workstation, "session:1", "window:a"), state))
        assertEquals(PlaceBeing.There, placeInState(Place(workstation, "session:2", "window:c"), state))
        assertEquals(PlaceBeing.There, placeInState(Place(workstation, "session:2"), state))
        // A tab that is gone, a session that is gone, and another session's tab.
        assertEquals(PlaceBeing.Gone, placeInState(Place(workstation, "session:1", "window:gone"), state))
        assertEquals(PlaceBeing.Gone, placeInState(Place(workstation, "session:gone"), state))
        assertEquals(PlaceBeing.Gone, placeInState(Place(workstation, "session:2", "window:a"), state))
    }

    @Test
    fun aRemoteThatIsDownDoesNotKnowItsPlaces() {
        val down = state.copy(status = "reconnecting")
        // Not known until it is back, also for a tab that was gone before it went down: passed and kept.
        assertEquals(PlaceBeing.Unknown, placeInState(Place(workstation, "session:1", "window:a"), down))
        assertEquals(PlaceBeing.Unknown, placeInState(Place(workstation, "session:1", "window:gone"), down))
        assertEquals(PlaceBeing.Unknown, placeInState(Place(workstation, "session:gone"), down))
    }

    @Test
    fun aTabsListNotArrivedIsNotAnEmptyOne() {
        // The tabs of session 4 have not arrived: its tab is not known, not gone.
        assertEquals(PlaceBeing.Unknown, placeInState(Place(workstation, "session:4", "window:d"), state))
        // Session 3 has no tabs: a tab of it is gone.
        assertEquals(PlaceBeing.Gone, placeInState(Place(workstation, "session:3", "window:d"), state))
    }

    @Test
    fun aTabIsLookedForWhereItsSessionKeepsItsTabs() {
        // The shown session's tabs are read from what it draws while its own list is not known.
        val unlisted = state.copy(sessions = sessions.map { if (it.id == "session:1") it.copy(tabs = null) else it })
        assertEquals(PlaceBeing.There, placeInState(Place(workstation, "session:1", "window:a"), unlisted))
        assertEquals(PlaceBeing.Gone, placeInState(Place(workstation, "session:1", "window:gone"), unlisted))
        // Shown without its view, it draws none: not known.
        val noView = unlisted.copy(windows = emptyList(), window = null)
        assertEquals(PlaceBeing.Unknown, placeInState(Place(workstation, "session:1", "window:a"), noView))
        // A session that is not shown and whose tabs are not known has none to show.
        assertEquals(PlaceBeing.Unknown, placeInState(Place(workstation, "session:4", "window:d"), state))
    }

    @Test
    fun showingAPlaceAsksOnlyForWhatIsNotShownAlready() {
        // The place shown already: nothing is asked, and the pane a notification opened stays.
        assertEquals(PlaceSteps(leavePane = false, activate = false, selectSession = false, selectWindow = false), placeSteps(here = true, state, Place(workstation, "session:1", "window:b")))
        assertEquals(PlaceSteps(false, false, false, false), placeSteps(here = true, state, Place(workstation, "session:1")))
        // Another tab of the shown session: it is selected, and the pane a notification opened is left.
        assertEquals(PlaceSteps(true, false, false, true), placeSteps(here = true, state, Place(workstation, "session:1", "window:a")))
        // A tab of another session: one selection names the session and the tab, as the sidebar's tab row does.
        assertEquals(PlaceSteps(true, false, false, true), placeSteps(here = true, state, Place(workstation, "session:2", "window:c")))
        // A session without a tab: the session is selected.
        assertEquals(PlaceSteps(true, false, true, false), placeSteps(here = true, state, Place(workstation, "session:3")))
    }

    @Test
    fun aListedPlaceWhoseViewIsMissingIsSelectedAgainToAskForTheView() {
        // The tab is named, but the session's view has not arrived and it draws no tab: the tab is selected again.
        val noView = state.copy(windows = emptyList())
        assertEquals(PlaceSteps(false, false, false, true), placeSteps(here = true, noView, Place(workstation, "session:1", "window:b")))
        assertEquals(PlaceSteps(true, false, false, true), placeSteps(here = true, noView, Place(workstation, "session:1", "window:a")))
        // A session without a tab, shown without its view: the session is selected again, which asks for it.
        assertEquals(
            PlaceSteps(false, false, true, false),
            placeSteps(here = true, UiState(status = "connected", sessions = sessions, session = "session:4"), Place(workstation, "session:4")),
        )
        // The session itself, shown again with its tab listed but no view arrived to draw it: selected again too.
        assertEquals(PlaceSteps(false, false, true, false), placeSteps(here = true, state.copy(session = "session:2", windows = emptyList()), Place(workstation, "session:2")))
    }

    @Test
    fun aPlaceOfAnotherRemoteMakesItsRemoteTheActiveOneFirst() {
        assertEquals(PlaceSteps(true, true, false, true), placeSteps(here = false, state, Place("remote:m", "session:2", "window:c")))
        assertEquals(PlaceSteps(true, true, false, false), placeSteps(here = false, state, Place("remote:m", "session:1", "window:b")))
        assertTrue(placeSteps(here = false, state, Place("remote:m", "session:3")).selectSession)
    }

    @Test
    fun whileARequestOfThePersonsMayStillMoveTheScreenAPlaceIsAskedForThoughItLooksShown() {
        // The tab shown already, and the session itself: asked for again, to be the last one asked.
        assertEquals(PlaceSteps(false, false, false, true), placeSteps(here = true, state, Place(workstation, "session:1", "window:b"), inFlight = true))
        assertEquals(PlaceSteps(false, false, true, false), placeSteps(here = true, state, Place(workstation, "session:1"), inFlight = true))
        // A place of another remote: as ever.
        assertEquals(PlaceSteps(true, true, false, true), placeSteps(here = false, state, Place("remote:m", "session:1", "window:b"), inFlight = true))
    }
}
