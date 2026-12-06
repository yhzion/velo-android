package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val r1 = "remote:1"
private const val r2 = "remote:2"
private val a = Place(r1, "session:1", "window:a")
private val b = Place(r2, "session:2", "window:b")
private val c = Place(r1, "session:1", "window:c")
private val d = Place(r2, "session:2", "window:d")
private val noTab = Place(r2, "session:3")

private fun always(place: Place) = PlaceBeing.There
private fun never(place: Place) = PlaceBeing.Gone

/** No entries on a side of the history. */
private val none: List<Place> = emptyList()

/** A step on that side as [PlaceVisits] takes it: to the entry [PlaceHistory.wayTo] names, committed as when its place shows. */
private fun PlaceHistory.stepTo(forward: Boolean, being: (Place) -> PlaceBeing = ::always): Place? {
    val way = wayTo(forward, being) ?: return null
    moveTo(way.index)
    return way.place
}

/**
 * The history's entries behind the current one, nearest first, and ahead of it. It is walked as the screen would move
 * it ([PlaceHistory.follow]), so that it is left as it was, the entry the person last came to included.
 */
private fun PlaceHistory.around(): Pair<List<Place>, List<Place>> {
    val start = current
    val behind = mutableListOf<Place>()
    while (true) {
        val way = wayTo(forward = false, being = ::always, drop = false) ?: break
        behind += way.place
        follow(way.index)
    }
    // Back where it was, then on: the start is in neither list.
    follow(behind.size)
    val ahead = mutableListOf<Place>()
    while (true) {
        val way = wayTo(forward = true, being = ::always, drop = false) ?: break
        ahead += way.place
        follow(way.index)
    }
    follow(behind.size)
    assertEquals(start, current)
    return behind to ahead
}

class PlaceHistoryTest {

    @Test
    fun previousGoesBackThroughTheVisitsAndNextForwardAgain() {
        val history = PlaceHistory()
        // Tab A, then a tab of another remote, then tab C.
        history.visit(a)
        history.visit(b)
        history.visit(c)
        assertEquals(b, history.stepTo(forward = false))
        assertEquals(a, history.stepTo(forward = false))
        assertNull(history.stepTo(forward = false))
        assertEquals(b, history.stepTo(forward = true))
        assertEquals(c, history.stepTo(forward = true))
        assertNull(history.stepTo(forward = true))
        assertEquals(c, history.current)
    }

    @Test
    fun aVisitAfterGoingBackDropsTheWayForward() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(b)
        history.visit(c)
        assertEquals(b, history.stepTo(forward = false))
        history.visit(d)
        // C is gone from the history: nothing is ahead of D, and B then A are behind it.
        assertNull(history.neighbour(forward = true, being = ::always))
        assertEquals(b, history.stepTo(forward = false))
        assertEquals(a, history.stepTo(forward = false))
        assertEquals(b, history.stepTo(forward = true))
        assertEquals(d, history.stepTo(forward = true))
        assertNull(history.stepTo(forward = true))
    }

    @Test
    fun theSamePlaceTwiceInARowIsOneEntry() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(a)
        history.visit(b)
        history.visit(b)
        assertEquals(a, history.stepTo(forward = false))
        assertNull(history.stepTo(forward = false))
        assertEquals(b, history.stepTo(forward = true))
        assertNull(history.stepTo(forward = true))
    }

    @Test
    fun thePlaceAStepReturnedToIsNotASecondEntryWhenVisitedAgain() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(b)
        history.visit(c)
        assertEquals(b, history.stepTo(forward = false))
        // The person picks B again where the step put them: the way forward stays.
        assertFalse(history.visit(b))
        assertEquals(c, history.stepTo(forward = true))
        assertNull(history.stepTo(forward = true))
    }

    @Test
    fun aPlacePickedAgainFromWhereItStandsInTheHistoryIsItsNewEnd() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(b)
        assertEquals(a, history.stepTo(forward = false))
        // Back at A, the person picks B again: it is the end once more, not a second entry.
        assertTrue(history.visit(b))
        assertEquals(b, history.current)
        assertEquals(listOf(a) to none, history.around())
    }

    @Test
    fun aStepMovesToItsEntryOnlyWhenItIsCommitted() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(b)
        history.visit(c)
        // Looking where a step would go moves nothing and drops nothing.
        val way = history.wayTo(forward = false, being = ::always)!!
        assertEquals(1, way.index)
        assertEquals(b, way.place)
        assertEquals(c, history.current)
        history.moveTo(way.index)
        assertEquals(b, history.current)
        assertEquals(listOf(a) to listOf(c), history.around())
    }

    @Test
    fun gonePlacesAreSkippedInBothDirectionsAndDropped() {
        val history = PlaceHistory()
        val goneTab = Place(r1, "session:1", "window:gone")
        val goneSession = Place(r2, "session:gone")
        val removedRemote = Place("remote:removed", "session:9", "window:z")
        val there = mutableSetOf(a, b, c)
        fun being(place: Place) = if (place in there) PlaceBeing.There else PlaceBeing.Gone
        for (place in listOf(a, goneTab, b, goneSession, removedRemote, c)) history.visit(place)
        // Back from C: the remote that was removed and the session that is gone are stepped over, then the tab.
        assertEquals(b, history.stepTo(forward = false, being = ::being))
        assertEquals(a, history.stepTo(forward = false, being = ::being))
        assertNull(history.stepTo(forward = false, being = ::being))
        assertEquals(b, history.stepTo(forward = true, being = ::being))
        assertEquals(c, history.stepTo(forward = true, being = ::being))
        assertNull(history.stepTo(forward = true, being = ::being))
        // Dropped, not only skipped: back again they all exist, and none is in the way.
        there += listOf(goneTab, goneSession, removedRemote)
        assertEquals(b, history.stepTo(forward = false, being = ::being))
        assertEquals(a, history.stepTo(forward = false, being = ::being))
        assertNull(history.stepTo(forward = false, being = ::being))
        assertEquals(b, history.stepTo(forward = true, being = ::being))
        assertEquals(c, history.stepTo(forward = true, being = ::being))
        assertNull(history.stepTo(forward = true, being = ::being))
    }

    @Test
    fun aPlaceNotKnownYetIsPassedAndKept() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(b)
        history.visit(c)
        // The remote of B is down, or its tabs are not known: the way back passes B, and B stays.
        val unknown = { place: Place -> if (place == b) PlaceBeing.Unknown else PlaceBeing.There }
        assertEquals(a, history.stepTo(forward = false, being = unknown))
        assertEquals(none to listOf(b, c), history.around())
        // Known again, it is the way forward.
        assertEquals(b, history.stepTo(forward = true))
        assertEquals(c, history.stepTo(forward = true))
        // Passed again going back, it is still there.
        assertEquals(a, history.stepTo(forward = false, being = unknown))
        assertEquals(b, history.neighbour(forward = true, being = ::always))
    }

    @Test
    fun lookingForAPlaceDropsNothing() {
        val history = PlaceHistory()
        val gone = Place(r1, "session:1", "window:gone")
        val there = mutableSetOf(a, c)
        fun being(place: Place) = if (place in there) PlaceBeing.There else PlaceBeing.Gone
        history.visit(a)
        history.visit(gone)
        history.visit(c)
        // The palette asks whether there is a place to go back to: the gone tab is passed, and kept.
        assertEquals(a, history.neighbour(forward = false, being = ::being))
        there += gone
        assertEquals(gone, history.stepTo(forward = false, being = ::being))
        assertEquals(a, history.stepTo(forward = false, being = ::being))
    }

    @Test
    fun everyEntryOnASideGoneMovesNothingAndDropsThem() {
        val history = PlaceHistory()
        val gone = Place(r2, "session:gone")
        history.visit(gone)
        history.visit(a)
        // Every entry behind is gone: none is stepped to, they are dropped, and the current one stays.
        assertNull(history.stepTo(forward = false, being = ::never))
        assertEquals(a, history.current)
        // Dropped: now that it exists again, it is not there to go back to.
        assertNull(history.stepTo(forward = false))
        assertNull(history.neighbour(forward = false, being = ::always))
    }

    @Test
    fun nothingMovesAtAnEndOrBeforeTheFirstVisit() {
        val history = PlaceHistory()
        assertNull(history.current)
        assertNull(history.stepTo(forward = true))
        assertNull(history.stepTo(forward = false))
        history.visit(a)
        assertNull(history.neighbour(forward = false, being = ::always))
        assertNull(history.neighbour(forward = true, being = ::always))
        history.visit(b)
        // Every entry ahead gone: none is stepped to, and the one behind stays.
        assertNull(history.stepTo(forward = false, being = ::never))
        assertEquals(b, history.current)
    }

    @Test
    fun aSessionWithoutATabMatchesAnyTabItShowsLater() {
        assertTrue(noTab.matches(Place(r2, "session:3")))
        assertTrue(noTab.matches(Place(r2, "session:3", "window:new")))
        assertFalse(noTab.matches(Place(r1, "session:3")))
        assertFalse(noTab.matches(d))
        assertFalse(noTab.matches(null))
        assertTrue(b.matches(b))
        assertFalse(b.matches(d))
        assertFalse(b.matches(noTab))
    }

    @Test
    fun pastTheBoundTheOldestGoesAndTheOthersKeepTheirOrder() {
        val history = PlaceHistory(bound = 3)
        history.visit(a)
        history.visit(b)
        history.visit(c)
        history.visit(d)
        assertEquals(d, history.current)
        // A is gone; B, C and D keep their order.
        assertEquals(c, history.stepTo(forward = false))
        assertEquals(b, history.stepTo(forward = false))
        assertNull(history.stepTo(forward = false))
        // After going back there is room ahead: a new visit drops nothing older.
        history.visit(a)
        assertEquals(listOf(b) to none, history.around())
    }

    @Test
    fun theHistoryKeepsSixtyFourPlaces() {
        val history = PlaceHistory()
        val tabs = (1..65).map { Place(r1, "session:1", "window:$it") }
        tabs.forEach(history::visit)
        assertEquals(tabs.last(), history.current)
        // The first tab is gone: back runs from the 64th to the second, then there is nothing.
        val back = generateSequence(history.stepTo(forward = false)) { history.stepTo(forward = false) }.toList()
        assertEquals(tabs.subList(1, 64).reversed(), back)
        assertNull(history.stepTo(forward = false))
    }

    @Test
    fun theListFollowsTheScreenToAnEntryAndAVisitFromThereDropsNothing() {
        val history = PlaceHistory()
        assertTrue(history.isEmpty)
        history.visit(a)
        history.visit(b)
        history.visit(c)
        assertFalse(history.isEmpty)
        // The screen shows A, an entry, without a step: the person is at it. C, where they last came to, is still the place a visit drops from.
        assertTrue(history.follow(0))
        assertEquals(a, history.current)
        assertNull(history.neighbour(forward = false, being = ::always))
        assertEquals(b, history.neighbour(forward = true, being = ::always))
        assertFalse(history.follow(0))
        // So a visit from A is added at the end, and nothing ahead of C is dropped.
        history.visit(d)
        assertEquals(d, history.current)
        assertEquals(listOf(c, b, a) to none, history.around())
        // After a step back of their own, a visit drops the way forward, as after going back.
        assertEquals(c, history.stepTo(forward = false))
        history.visit(b)
        assertEquals(listOf(c, b, a) to none, history.around())
    }

    @Test
    fun theNearestEntryThatIsThePlaceShownIsFoundOnEitherSide() {
        val history = PlaceHistory()
        assertEquals(-1, history.nearest(a))
        history.visit(a)
        history.visit(b)
        history.visit(a)
        history.visit(c)
        // At C: the nearest A is the second one, and B lies between.
        assertEquals(2, history.nearest(a))
        assertEquals(1, history.nearest(b))
        assertEquals(3, history.nearest(c))
        assertEquals(-1, history.nearest(d))
        // The current one itself comes first.
        assertTrue(history.follow(0))
        assertEquals(0, history.nearest(a))
        // A session's entry is any tab of that session shown.
        val sessions = PlaceHistory()
        sessions.visit(Place(r1, "session:9"))
        sessions.visit(b)
        assertEquals(0, sessions.nearest(Place(r1, "session:9", "window:any")))
        assertEquals(-1, sessions.nearest(Place(r2, "session:9", "window:any")))
    }

    @Test
    fun aGoneEntryDroppedKeepsWhereThePersonLastCameTo() {
        val history = PlaceHistory()
        history.visit(a)
        history.visit(b)
        history.visit(c)
        assertTrue(history.follow(0))
        // On from A, B is gone: it is dropped. C, where the person last came to, stays the place a visit drops from.
        val being = { place: Place -> if (place == b) PlaceBeing.Gone else PlaceBeing.There }
        assertEquals(PlaceWay(1, c), history.wayTo(forward = true, being = being))
        assertEquals(a, history.current)
        history.visit(d)
        assertEquals(d, history.current)
        assertEquals(listOf(c, a) to none, history.around())
    }
}

/** A connected remote that lists nothing and shows nothing, for intents that name their session and tab themselves. */
private val listed = UiState(status = "connected")

/** The person went to [place]: a tab by `selectWindow`, a session without a tab by `selectSession`. */
private fun PlaceVisits.wentTo(place: Place) {
    val tab = place.tab
    navigated(place.remote, listed, if (tab == null) "selectSession" else "selectWindow", place.session, tab)
}

/**
 * Whether the intent [op] (with [session] and [window], on a remote in [state]) makes [place] its visit when [place]
 * shows right after it. The list is started on another place first: one that merely appears writes nothing.
 */
private fun lands(op: String, session: String?, window: String?, place: Place, state: UiState = listed): Boolean {
    val visits = PlaceVisits()
    visits.shown(if (place.remote == r2) a else b)
    visits.navigated(r1, state, op, session, window)
    visits.shown(place)
    return visits.history.current == place
}

class PlaceVisitsTest {

    @Test
    fun theListStartsWithThePlaceTheAppShows() {
        val visits = PlaceVisits()
        visits.shown(null)
        assertNull(visits.history.current)
        visits.shown(a)
        assertEquals(a, visits.history.current)
        // Shown again after a reconnect: still the only entry.
        visits.shown(null)
        visits.shown(a)
        assertEquals(none to none, visits.history.around())
    }

    @Test
    fun aPlaceThatMerelyAppearsWritesNothing() {
        val visits = PlaceVisits()
        visits.shown(a)
        // Another client selects a tab and the server's step shows it; a tab closes and another shows.
        visits.shown(b)
        visits.shown(c)
        assertEquals(a, visits.history.current)
        assertEquals(none to none, visits.history.around())
        assertFalse(visits.canStep(forward = false, being = ::always))
    }

    @Test
    fun aNavigationIsAVisitWhenItsPlaceShows() {
        val visits = PlaceVisits()
        visits.shown(a)
        // The way to a tab of another remote: its remote's own tab, then its session's view arriving.
        visits.wentTo(b)
        assertTrue(visits.waiting)
        visits.shown(Place(r2, "session:2", "window:old"))
        assertEquals(a, visits.history.current)
        visits.shown(null)
        assertEquals(a, visits.history.current)
        visits.shown(b)
        assertFalse(visits.waiting)
        assertEquals(listOf(a) to none, visits.history.around())
        // Then a tab of the first remote.
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(listOf(b, a) to none, visits.history.around())
    }

    @Test
    fun aNavigationToAPlaceShownAlreadyIsOverAtOnce() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.shown(b)
        // The server moved to C; the person picks C in the sidebar.
        visits.shown(c)
        assertEquals(a, visits.history.current)
        visits.wentTo(c)
        assertFalse(visits.waiting)
        assertEquals(c, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun aNavigationAfterGoingBackDropsTheWayForward() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        visits.shown(a)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun anOfflineRemoteIsPassedWithoutBeingLost() {
        val visits = PlaceVisits()
        var remote2Up = true
        fun being(place: Place) = if (place.remote == r2 && !remote2Up) PlaceBeing.Unknown else PlaceBeing.There
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        // A on remote 1, B on remote 2, C on remote 1. Remote 2 goes down: Previous place passes B and goes to A.
        remote2Up = false
        assertEquals(a, visits.step(forward = false, being = ::being))
        visits.shown(a)
        assertEquals(none to listOf(b, c), visits.history.around())
        // Remote 2 is back: B is the way forward, as it was.
        remote2Up = true
        assertTrue(visits.canStep(forward = true, being = ::being))
        assertEquals(b, visits.step(forward = true, being = ::being))
        visits.shown(b)
        assertEquals(listOf(a) to listOf(c), visits.history.around())
    }

    @Test
    fun aStepThatIsNotShownInTimeMovesNothing() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(b, visits.step(forward = false, being = ::always))
        // Nothing shows for a while: the history is as it was, the way forward included.
        visits.giveUp()
        assertEquals(c, visits.history.current)
        assertEquals(listOf(b, a) to none, visits.history.around())
        assertFalse(visits.waiting)
        // Given up again: nothing changes.
        visits.giveUp()
        assertEquals(listOf(b, a) to none, visits.history.around())
    }

    @Test
    fun aLateReplyLandsTheStepGivenUp() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(b, visits.step(forward = false, being = ::always))
        visits.shown(null)
        visits.giveUp()
        // The remote answers late: the step lands where it was going, and C is still ahead.
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to listOf(c), visits.history.around())
    }

    @Test
    fun aStepGivenUpStillLandsAfterAnotherPlaceShowedOnTheWay() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(b, visits.step(forward = false, being = ::always))
        visits.giveUp()
        // The destination remote shows a tab of its own first, and the place asked for comes late: a slow link,
        // not a refusal. Nothing is a visit yet, and the way forward is as it was.
        visits.shown(Place(r2, "session:2", "window:own"))
        assertEquals(c, visits.history.current)
        assertEquals(listOf(b, a) to none, visits.history.around())
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to listOf(c), visits.history.around())
    }

    @Test
    fun aPlaceTheServerShowsThatIsAnEntryIsWhereTheListIsAndTheNextStepStarts() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        // The server shows B meanwhile, an entry: the list is there, by no visit of the person's.
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to listOf(c), visits.history.around())
        assertFalse(visits.waiting)
        // Previous place from B is A, asked for and landed as any step.
        assertEquals(a, visits.step(forward = false, being = ::always))
        assertEquals(b, visits.history.current)
        visits.shown(a)
        assertEquals(a, visits.history.current)
        assertEquals(none to listOf(b, c), visits.history.around())
    }

    @Test
    fun aStepWhileOneIsOnItsWayIsRefused() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(b, visits.step(forward = false, being = ::always))
        // Previous place and Next place at once: the second waits for the first to land.
        assertNull(visits.step(forward = true, being = ::always))
        assertFalse(visits.canStep(forward = false, being = ::always))
        assertFalse(visits.canStep(forward = true, being = ::always))
        visits.shown(b)
        assertTrue(visits.canStep(forward = true, being = ::always))
        assertEquals(c, visits.step(forward = true, being = ::always))
        visits.shown(c)
        assertEquals(listOf(b, a) to none, visits.history.around())
    }

    @Test
    fun aNavigationDuringAStepReplacesItAndLosesNoEntry() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(b, visits.step(forward = false, being = ::always))
        // On the way the person picks D: the step to B is over, B showing is no visit, and D is one.
        visits.wentTo(d)
        visits.shown(null)
        visits.shown(b)
        assertEquals(c, visits.history.current)
        visits.shown(d)
        assertEquals(d, visits.history.current)
        assertEquals(listOf(c, b, a) to none, visits.history.around())
    }

    @Test
    fun noStepIsOfferedWhileANavigationIsOnItsWay() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertTrue(visits.canStep(forward = false, being = ::always))
        visits.wentTo(c)
        assertFalse(visits.canStep(forward = false, being = ::always))
        visits.giveUp()
        assertTrue(visits.canStep(forward = false, being = ::always))
    }

    @Test
    fun goingToARemoteIsAVisitForWhicheverPlaceItShows() {
        val visits = PlaceVisits()
        visits.shown(a)
        // Its row in the sidebar, while it is down: nothing shows, and the intent is given up.
        visits.wentToRemote(r2)
        assertTrue(visits.waiting)
        visits.shown(null)
        visits.giveUp()
        // It comes back with a place: that is the visit.
        val first = Place(r2, "session:9", "window:z")
        visits.shown(first)
        assertEquals(first, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun aNavigationGivenUpStillLandsAfterAnotherPlaceShowedOnTheWay() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.giveUp()
        // Another place shows on the way, and the place asked for comes late: it is the visit.
        visits.shown(Place(r2, "session:2", "window:own"))
        assertEquals(a, visits.history.current)
        assertFalse(visits.waiting)
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun anIntentNamesItsPlaceAsItsOpDoes() {
        // A tab with its session named, and without: the shown one's.
        assertTrue(lands("selectWindow", "session:1", "window:a", a))
        assertTrue(lands("selectWindow", null, "window:a", a, UiState(status = "connected", session = "session:1")))
        // A session, by whichever tab it shows.
        assertTrue(lands("selectSession", "session:3", null, Place(r1, "session:3", "window:any")))
        // Another op shows no other place, and a tab without a session to show it in is none.
        assertFalse(lands("focus", null, "block:x", a))
        assertFalse(lands("close", null, "block:x", a))
        assertFalse(lands("resumeSession", "session:1", null, a))
        assertFalse(lands("selectWindow", null, "window:a", a))
    }

    @Test
    fun aNewTabIsTheOneItsAnswerNamedNotOneMadeMeanwhile() {
        val visits = PlaceVisits()
        visits.shown(a)
        // New Tab, and a tab another client makes at once: that one shows first, and is no visit.
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        assertTrue(visits.waiting)
        val mine = Place(r1, "session:1", "window:mine")
        visits.shown(Place(r1, "session:1", "window:theirs"))
        assertEquals(a, visits.history.current)
        // The answer names this phone's tab: that is the visit when it shows.
        visits.created(1, r1, "session:1", "window:mine")
        assertTrue(visits.waiting)
        assertEquals(a, visits.history.current)
        visits.shown(mine)
        assertEquals(mine, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
        assertFalse(visits.waiting)
    }

    @Test
    fun aNewSessionIsTheOneItsAnswerNamed() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.navigated(r1, listed, "newSession", null, null, tag = 1)
        // Another client's session shows first: no visit.
        visits.shown(Place(r1, "session:theirs"))
        assertEquals(a, visits.history.current)
        assertTrue(visits.waiting)
        visits.created(1, r1, "session:mine", null)
        // By whichever tab it shows.
        val mine = Place(r1, "session:mine", "window:first")
        visits.shown(mine)
        assertEquals(mine, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun aTabShownBeforeItsAnswerCameIsTheVisitOnceTheAnswerNamesIt() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        // The server's event comes before its answer: the tab shows while the intent has no id yet.
        val mine = Place(r1, "session:1", "window:mine")
        visits.shown(mine)
        assertEquals(a, visits.history.current)
        assertTrue(visits.waiting)
        visits.created(1, r1, "session:1", "window:mine")
        assertEquals(mine, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
        assertFalse(visits.waiting)
    }

    @Test
    fun aTabMadeWhileAnotherNavigationIsOnItsWayIsNoVisit() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        // On the way the person picks another tab: what New Tab made shows first, and is no visit.
        visits.navigated(r1, listed, "selectWindow", "session:1", "window:c")
        visits.created(1, r1, "session:1", "window:mine")
        visits.shown(Place(r1, "session:1", "window:mine"))
        assertEquals(a, visits.history.current)
        visits.shown(c)
        assertEquals(c, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun twoTabsMadeAtOnceAreBothVisits() {
        val visits = PlaceVisits()
        visits.shown(a)
        // New Tab twice, quickly: two presses, two answers.
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 2)
        val first = Place(r1, "session:1", "window:first")
        val second = Place(r1, "session:1", "window:second")
        visits.created(1, r1, "session:1", "window:first")
        visits.created(2, r1, "session:1", "window:second")
        // The first shows: a visit. The second goes on waiting, and holds nothing back.
        visits.shown(first)
        assertEquals(first, visits.history.current)
        assertFalse(visits.waiting)
        assertTrue(visits.owed)
        visits.shown(second)
        assertEquals(second, visits.history.current)
        assertEquals(listOf(first, a) to none, visits.history.around())
        assertFalse(visits.owed)
    }

    @Test
    fun aTabMadeForAPressGivenUpIsAVisitHoldingNothingBack() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        visits.shown(a)
        // New Tab on the other remote, slow: given up, and kept, for its answer may still come.
        visits.navigated(r2, listed, "newWindow", "session:2", null, tag = 5)
        visits.giveUp()
        visits.forget()
        assertTrue(visits.owed)
        visits.created(5, r2, "session:2", "window:mine")
        // Nothing holds steps back, and the tab is a visit when it shows.
        assertFalse(visits.waiting)
        assertTrue(visits.owed)
        assertTrue(visits.canStep(forward = true, being = ::always))
        val mine = Place(r2, "session:2", "window:mine")
        visits.shown(mine)
        assertEquals(mine, visits.history.current)
        // A visit after going back: the way forward is dropped.
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun anAnswerThatIsNoPressOfThePersonsIsNoVisit() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.created(99, r1, "session:1", "window:made")
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        visits.shown(Place(r1, "session:1", "window:made"))
        assertEquals(a, visits.history.current)
        assertEquals(none to none, visits.history.around())
    }

    @Test
    fun aNewTabWithNoSessionToMakeItInWaitsForNothing() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        // Nothing is selected and no session is named: the core makes no tab, and no intent holds steps back.
        visits.navigated(r1, UiState(status = "connected"), "newWindow", null, null, tag = 1)
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        assertTrue(visits.canStep(forward = false, being = ::always))
    }

    @Test
    fun aRemoteWentToThatShowsNothingIsKeptOnlyForAWhile() {
        val visits = PlaceVisits()
        visits.shown(a)
        // The second remote's row, while it is down: given up, then forgotten. No request answers such an intent.
        visits.wentToRemote(r2)
        visits.giveUp()
        assertTrue(visits.owed)
        assertFalse(visits.waiting)
        visits.forget()
        assertFalse(visits.owed)
        // It shows a place now: one that merely appears.
        visits.shown(b)
        assertEquals(a, visits.history.current)
        assertEquals(none to none, visits.history.around())
        // Forgotten with nothing kept: nothing changes.
        visits.forget()
        assertEquals(a, visits.history.current)
    }

    @Test
    fun whatTheHistoryItselfSendsIsNoNavigationOfThePersons() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.own {
            visits.wentToRemote(r2)
            visits.navigated(r1, listed, "selectWindow", "session:1", "window:c")
            visits.navigated(r2, listed, "newSession", null, null, tag = 1)
        }
        assertFalse(visits.waiting)
        assertEquals(a, visits.history.current)
    }

    @Test
    fun eachIntentIsToldApartByItsCount() {
        val told = mutableListOf<Int>()
        lateinit var visits: PlaceVisits
        visits = PlaceVisits(onChange = { told += visits.waitId })
        visits.shown(a)
        visits.wentTo(b)
        visits.wentTo(c)
        // The start, then two intents: the second replaces the first.
        assertEquals(listOf(0, 1, 2), told)
        visits.shown(null)
        assertEquals(listOf(0, 1, 2), told)
        visits.shown(c)
        assertEquals(listOf(0, 1, 2, 2), told)
    }

    @Test
    fun selectingThePlaceShownAgainCancelsTheStepOnItsWayAndItsLateArrivalMovesNothing() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        // The person picks B, shown still: the step is over.
        visits.wentTo(b)
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        // A shows late, the echo of the request that was cancelled: no move. Then B again.
        visits.shown(a)
        assertEquals(b, visits.history.current)
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun selectingTheShownPlaceAgainCancelsAVisitOnItsWayAndItsLateArrivalMovesNothing() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        // The person picks A, then B again, shown still.
        visits.wentTo(a)
        visits.wentTo(b)
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        // A shows late: the echo of the first pick. No move, and no second entry.
        visits.shown(a)
        assertEquals(b, visits.history.current)
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun aTabAnotherClientSelectsThatWasVisitedMovesTheListThereAndWritesNothing() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        // Another client selects A, then B: the list follows the screen among its entries; nothing is written or dropped.
        visits.shown(a)
        assertEquals(a, visits.history.current)
        assertEquals(none to listOf(b, c), visits.history.around())
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to listOf(c), visits.history.around())
        // A visit from there is added at the end: nothing ahead of C is lost, since the person went back by no step.
        visits.wentTo(d)
        visits.shown(d)
        assertEquals(d, visits.history.current)
        assertEquals(listOf(c, b, a) to none, visits.history.around())
        // After a step back of their own, a visit drops the way forward.
        assertEquals(c, visits.step(forward = false, being = ::always))
        visits.shown(c)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(listOf(c, b, a) to none, visits.history.around())
    }

    @Test
    fun theAnswerToANewTabThePersonWentAwayFromIsNoVisit() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        // On the way the person picks another tab.
        visits.navigated(r1, listed, "selectWindow", "session:1", "window:c")
        visits.shown(c)
        assertEquals(c, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
        // The answer comes: what it made is no visit when it shows.
        visits.created(1, r1, "session:1", "window:made")
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        visits.shown(Place(r1, "session:1", "window:made"))
        assertEquals(c, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun aLateAnswerBelongsToThePressThatAskedAndToNoLaterOne() {
        val visits = PlaceVisits()
        visits.shown(a)
        // New Tab, then another tab: the first press is over.
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        visits.navigated(r1, listed, "selectWindow", "session:1", "window:c")
        visits.shown(c)
        // New Tab again: a press of its own.
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 2)
        assertTrue(visits.waiting)
        // The first press's answer comes now: it is not the second press's, and names nothing.
        visits.created(1, r1, "session:1", "window:first")
        assertTrue(visits.waiting)
        assertEquals(c, visits.history.current)
        visits.shown(Place(r1, "session:1", "window:first"))
        assertEquals(c, visits.history.current)
        // The second press's answer names its tab: that is the visit.
        visits.created(2, r1, "session:1", "window:second")
        visits.shown(Place(r1, "session:1", "window:second"))
        assertEquals(Place(r1, "session:1", "window:second"), visits.history.current)
        assertEquals(listOf(c, a) to none, visits.history.around())
    }

    @Test
    fun aCancelledStepsLateArrivalAfterALoadingStateIsStillItsEcho() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        // The person taps B, shown still, again.
        visits.wentTo(b)
        // The remote reads its view again, so nothing is drawn for a moment; then the tab asked for first shows late.
        visits.shown(null)
        visits.shown(a)
        assertEquals(b, visits.history.current)
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
    }

    @Test
    fun theEchoOfACancelledRequestIsExpectedForAWhileOnly() {
        var clock = 0L
        val visits = PlaceVisits(now = { clock })
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        // The person taps B, shown still, again.
        visits.wentTo(b)
        clock = PlaceEchoMillis / 2
        // The first request takes effect late: an echo, which moves nothing.
        visits.shown(a)
        assertEquals(b, visits.history.current)
        assertEquals(listOf(a) to none, visits.history.around())
        // Another one cancelled, whose echo never comes. Once the while is over, a place that shows is anyone's.
        // The person's own request takes effect first.
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        visits.wentTo(b)
        clock += 2 * PlaceEchoMillis
        // Another client of the same user selects the first tab: the list follows the screen.
        visits.shown(a)
        assertEquals(a, visits.history.current)
        assertEquals(none to listOf(b), visits.history.around())
    }

    @Test
    fun aStepGivenUpIsKeptUntilItsPlaceShowsHoweverLate() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        visits.wentTo(c)
        visits.shown(c)
        assertEquals(b, visits.step(forward = false, being = ::always))
        visits.giveUp()
        visits.forget()
        // A step asked the remote for its place: it is kept until that shows, for it lands on nothing dropped.
        assertTrue(visits.owed)
        // Its place shows however late, and the person opens another tab from there: the way forward is dropped, as
        // after going back.
        visits.shown(b)
        assertEquals(b, visits.history.current)
        assertFalse(visits.owed)
        visits.wentTo(d)
        visits.shown(d)
        assertEquals(listOf(b, a) to none, visits.history.around())
        assertEquals(b, visits.step(forward = false, being = ::always))
    }

    @Test
    fun theScreenMayStillMoveWhileARequestOfThePersonsIsOut() {
        var clock = 0L
        val visits = PlaceVisits(now = { clock })
        visits.shown(a)
        assertFalse(visits.inFlight)
        // The tab shown, picked again: over at once, but its request is out, and may show its place once more.
        visits.wentTo(a)
        assertFalse(visits.waiting)
        assertTrue(visits.inFlight)
        clock += PlaceEchoMillis + 1
        assertFalse(visits.inFlight)
        // A tab picked, on its way.
        visits.wentTo(b)
        assertFalse(visits.inFlight)
        // Not shown in time, and given up: its place may still show.
        visits.giveUp()
        assertTrue(visits.inFlight)
        visits.shown(b)
        assertFalse(visits.inFlight)
        // A request cancelled before its place showed: its echo may still show, for the while only.
        assertEquals(a, visits.step(forward = false, being = ::always))
        assertFalse(visits.inFlight)
        visits.wentTo(b)
        assertTrue(visits.inFlight)
        clock += PlaceEchoMillis + 1
        assertFalse(visits.inFlight)
    }

    @Test
    fun aTabAnsweredBeforeAnotherNewTabPressIsAVisitWhenItShows() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 1)
        visits.created(1, r1, "session:1", "window:x")
        // New Tab again, before the first tab shows.
        visits.navigated(r1, listed, "newWindow", "session:1", null, tag = 2)
        val x = Place(r1, "session:1", "window:x")
        val y = Place(r1, "session:1", "window:y")
        visits.shown(x)
        assertEquals(x, visits.history.current)
        visits.created(2, r1, "session:1", "window:y")
        visits.shown(y)
        assertEquals(y, visits.history.current)
        assertEquals(listOf(x, a) to none, visits.history.around())
    }

    @Test
    fun aStepAgainToACancelledRequestsPlaceLandsWhenThatPlaceShows() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        // The person taps B, shown still, again: the step is over, and A is its echo for a while.
        visits.wentTo(b)
        // Within that while, Previous place again: A is asked for once more.
        assertEquals(a, visits.step(forward = false, being = ::always))
        assertTrue(visits.waiting)
        // The remote shows A: the step lands, as any step does.
        visits.shown(a)
        assertEquals(a, visits.history.current)
        assertFalse(visits.waiting)
        assertFalse(visits.owed)
        assertEquals(none to listOf(b), visits.history.around())
    }

    @Test
    fun aTabPickedAgainThatACancelledRequestAskedForIsAVisitWhenItShows() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        visits.wentTo(b)
        // Within the while, the person picks A in the sidebar.
        visits.wentTo(a)
        assertTrue(visits.waiting)
        visits.shown(a)
        assertEquals(a, visits.history.current)
        assertEquals(listOf(b, a) to none, visits.history.around())
    }

    @Test
    fun aTabOfASessionACancelledRequestAskedForIsAVisitWhenItShows() {
        val visits = PlaceVisits()
        val session = Place(r1, "session:9")
        val tab = Place(r1, "session:9", "window:t")
        visits.shown(session)
        visits.wentTo(a)
        visits.shown(a)
        // Previous place names the session itself; the person taps A, shown still, again.
        assertEquals(session, visits.step(forward = false, being = ::always))
        visits.wentTo(a)
        // Within the while, the person picks a tab of that session: shown, it is the visit, not the session's echo.
        visits.wentTo(tab)
        visits.shown(tab)
        assertEquals(tab, visits.history.current)
        assertEquals(listOf(a, session) to none, visits.history.around())
    }

    @Test
    fun theEchoExpectedForAPlaceIsSpentByTheNavigationThatLandsThere() {
        val visits = PlaceVisits()
        visits.shown(a)
        visits.wentTo(b)
        visits.shown(b)
        assertEquals(a, visits.step(forward = false, being = ::always))
        // Another tab is picked before the step lands: the step is over, and A is its echo for a while.
        visits.wentTo(c)
        visits.shown(c)
        // Within that while, the person picks A: a visit when it shows.
        visits.wentTo(a)
        visits.shown(a)
        assertEquals(a, visits.history.current)
        // Another client shows B, then A again, still within the while: each is where the screen is.
        visits.shown(b)
        assertEquals(b, visits.history.current)
        visits.shown(a)
        assertEquals(a, visits.history.current)
    }
}
