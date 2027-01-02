package io.github.yhzion.velo

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a forward the person chose to restore is made again, how often, and when it is given up (#1421). */
class ForwardRestorerTest {
    private class Ask(val ticket: Long, val server: String, val forward: SavedForward, val done: (ForwardAnswer) -> Unit)

    private val web = SavedForward("localhost", 5173, 5173)
    private val running = ForwardInfo("forward:1", "localhost", 5173, 5173, server = "host-a")
    private var saved = listOf(web)
    private var time = 0L
    private val asked = mutableListOf<Ask>()
    private val canceled = mutableListOf<Long>()
    private val closed = mutableListOf<String>()
    private var refreshed = 0
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val restorer = ForwardRestorer(
        saved = { saved }, make = { ticket, server, forward, done -> asked += Ask(ticket, server, forward, done) },
        cancel = { canceled += it }, close = { closed += it }, refresh = { refreshed++ },
        later = { ms, work -> due += ms to work }, now = { time }, changed = {},
    )

    /** The connection reaches the server "host-a" and can make forwards on it, or with [open] false it cannot. */
    private fun update(open: Boolean, forwards: List<ForwardInfo>) = restorer.update(if (open) "host-a" else null, open, forwards)

    private val taken = ForwardAnswer(code = "port_taken", message = "This port of the phone is already in use.")
    private fun made(id: String) = ForwardAnswer(status = "ok", port = 5173, id = id)
    private fun answer(answer: ForwardAnswer) = asked.last().done(answer)
    private fun runDue() = due.removeAt(0).second()

    /** The core lists a forward it made before it answers. */
    private fun makeIt(id: String) {
        update(true, listOf(running.copy(id = id)))
        answer(made(id))
    }

    @Test fun nothingIsMadeBeforeTheConnectionIsOpenOrForAForwardThatRuns() {
        update(false, emptyList())
        assertEquals(0, asked.size)
        update(true, listOf(running))
        assertEquals(0, asked.size)
    }

    @Test fun aForwardNobodyChoseIsNeverMade() {
        saved = listOf(web.copy(port = 3000, localPort = 3000))
        update(true, listOf(running))
        update(true, listOf(running.copy(gone = true)))
        update(true, emptyList())
        assertEquals("only the one chosen is", saved, asked.map { it.forward })
    }

    @Test fun anOpenConnectionMakesItOnceAndAgainOnTheNextConnection() {
        update(true, emptyList())
        update(true, emptyList())
        assertEquals("one is on its way", listOf(web), asked.map { it.forward })
        makeIt("forward:1")
        update(true, listOf(running))
        assertEquals(1, asked.size)
        update(false, emptyList())
        update(true, emptyList())
        assertEquals("each try has a ticket of its own", listOf(1L, 2L), asked.map { it.ticket })
    }

    @Test fun oneThatCannotBeMadeIsTriedFourTimesAndThenOnlyByThePersonOrTheNextConnection() {
        fun exhaust() {
            val before = asked.size
            for (wait in listOf(2_000L, 10_000L, 30_000L)) {
                answer(taken)
                assertEquals(taken, restorer.failure(web))
                val tries = asked.size
                update(true, emptyList())
                assertEquals("not before its time", tries, asked.size)
                assertEquals(wait, due.single().first)
                runDue()
                assertEquals(tries + 1, asked.size)
            }
            answer(taken)
            update(true, emptyList())
            assertEquals("four in all", before + 3, asked.size)
            assertEquals(0, due.size)
            assertEquals(taken, restorer.failure(web))
        }
        update(true, emptyList())
        exhaust()
        restorer.retry("host-a", web)
        assertNull(restorer.failure(web))
        exhaust()
        update(false, emptyList())
        assertNull("nothing was tried on no connection", restorer.failure(web))
        update(true, emptyList())
        exhaust()
        // One that runs after all, whoever made it, failed no more.
        update(true, listOf(running))
        assertNull(restorer.failure(web))
    }

    @Test fun aLostTunnelIsMadeAgainButNotForeverWhenItIsLostAtOnceEachTime() {
        update(true, listOf(running))
        time += 60_000L
        for (n in 1..20) {
            update(true, listOf(running.copy(id = "forward:$n", gone = true)))
            if (asked.size == n) {
                assertNull(restorer.failure(web))
                makeIt("forward:${n + 1}")
            }
        }
        assertEquals(4, asked.size)
        assertEquals("gone", restorer.failure(web)?.code)
        // One that ran for less than a minute is the same loss. One that ran longer is a new one.
        update(true, listOf(running))
        time += 59_999L
        update(true, listOf(running.copy(gone = true)))
        assertEquals(4, asked.size)
        update(true, listOf(running))
        time += 60_000L
        update(true, listOf(running.copy(gone = true)))
        assertEquals(5, asked.size)
    }

    /** The state that lists one was lost: the whole state is asked for. One that it does not list either is lost itself, and not made forever. */
    @Test fun oneThatIsMadeAndNeverListedIsNotMadeForever() {
        update(true, emptyList())
        for (n in 1..4) {
            answer(made("forward:$n"))
            assertEquals(n, refreshed)
            update(true, emptyList())
            assertEquals("nothing but its time makes it again", n, asked.size)
            if (n == 4) break
            assertEquals(1, restorer.making(emptyList()))
            assertNull(restorer.failure(web))
            runDue()
        }
        assertEquals(4, asked.size)
        assertEquals("gone", restorer.failure(web)?.code)
        assertEquals(0, restorer.making(emptyList()))
        // The core can have it all the same, also with no connection: given up, it ends.
        update(false, emptyList())
        saved = emptyList()
        restorer.forget("host-a", web)
        assertEquals(listOf("forward:4"), closed)
    }

    /** The answer alone says what became of it (#1421): no other state has to come. */
    @Test fun aSuccessThatNoStateListsClearsAnOlderFailureAndTheLastOneSaysThatItIsLost() {
        update(true, emptyList())
        answer(taken)
        for (n in 2..4) {
            runDue()
            answer(made("forward:$n"))
            if (n < 4) assertNull(restorer.failure(web))
        }
        assertEquals("gone", restorer.failure(web)?.code)
        assertEquals(0, restorer.making(emptyList()))
    }

    /** The last session of a server closes and another opens, again and again (#1421): it is the same connection, with the same four tries. */
    @Test fun aServerWithoutASessionStartsNoTryAndKeepsTheCounts() {
        fun noSession() = restorer.update("host-a", false, emptyList())
        noSession()
        assertEquals(0, asked.size)
        update(true, emptyList())
        for (wait in listOf(2_000L, 10_000L, 30_000L)) {
            noSession()
            assertEquals("the core refuses it itself, or makes it", emptyList<Long>(), canceled)
            answer(taken)
            assertEquals(taken, restorer.failure(web))
            val tries = asked.size
            assertEquals(wait, due.single().first)
            // Ready before its time, it waits for that. Due while there is no session, it waits for one.
            update(true, emptyList())
            noSession()
            runDue()
            restorer.retry("host-a", web.copy(port = 3000))
            assertEquals(tries, asked.size)
            assertEquals(0, restorer.making(emptyList()))
            update(true, emptyList())
            assertEquals(tries + 1, asked.size)
        }
        answer(taken)
        noSession()
        update(true, emptyList())
        assertEquals(4, asked.size)
        assertEquals(taken, restorer.failure(web))
        // The person's own try waits for a session as well.
        noSession()
        restorer.retry("host-a", web)
        assertEquals(4, asked.size)
        assertNull(restorer.failure(web))
        update(true, emptyList())
        assertEquals(5, asked.size)
    }

    /** Made just before its connection ended, and still wanted (#1421): it stays, and ends once it is given up before a state lists it. */
    @Test fun oneMadeAsItsConnectionEndedStaysUntilItIsGivenUp() {
        for (listed in listOf(false, true)) {
            saved = listOf(web)
            closed.clear()
            update(true, emptyList())
            update(false, emptyList())
            answer(made("forward:late"))
            assertEquals(emptyList<String>(), closed)
            if (listed) update(true, listOf(running.copy(id = "forward:late")))
            saved = emptyList()
            restorer.forget("host-a", web)
            assertEquals("the switch alone closes no forward of the list", if (listed) emptyList() else listOf("forward:late"), closed)
            update(false, emptyList())
        }
    }

    /** A tap on a row that is out of date by then (#1421): it is for the forward it shows, and ends no other's try. */
    @Test fun aRetryIsForTheForwardOfItsRowWhileThatIsRestored() {
        update(true, emptyList())
        answer(taken)
        restorer.retry("host-b", web)
        restorer.retry("host-a", web.copy(port = 3000))
        assertEquals(1, asked.size)
        assertEquals(taken, restorer.failure(web))
        runDue()
        assertEquals("its own next try stays", 2, asked.size)
    }

    /** Another server answers at the address, where the person chose the same port (#1421): each has its own tries. */
    @Test fun theTriesAreForOneServer() {
        update(true, emptyList())
        restorer.update("host-b", true, emptyList())
        assertEquals(listOf(1L), canceled)
        assertEquals(listOf("host-a", "host-b"), asked.map { it.server })
        restorer.forget("host-a", web)
        assertEquals("what the last one's row gives up is not this one's", listOf(1L), canceled)
    }

    /** What runs for another server is not this one's. One of a server that never said which it is has the port: no try gets past it. */
    @Test fun aForwardOfAnotherServerIsNotTheOneKept() {
        update(true, listOf(running.copy(server = null)))
        assertEquals(0, asked.size)
        update(true, listOf(running.copy(server = "host-b")))
        assertEquals(1, asked.size)
    }

    /** The person opened it by hand as a try was on its way, or a state listed it before its answer (#1421). */
    @Test fun oneThatRunsBeforeItsAnswerLeavesNoTryBehindAndStaysOpen() {
        update(true, emptyList())
        update(true, listOf(running))
        assertEquals("a try that did not begin must not make it again once it is stopped", listOf(1L), canceled)
        // Only the switch goes off: an open one stays open, whatever its answer says so late.
        saved = emptyList()
        restorer.forget("host-a", web)
        answer(made("forward:1"))
        assertEquals(emptyList<String>(), closed)
        assertEquals("nor does it start anything", 0 to 0, refreshed to due.size)
    }

    /** Its programs know the phone's port: the same target on another one is not it (#1421). */
    @Test fun aForwardOnAnotherPortOfThePhoneIsNotTheOneKept() {
        update(true, listOf(running.copy(localPort = 41000)))
        assertEquals(listOf(web), asked.map { it.forward })
        val inTheWay = ForwardAnswer(code = "other_port", message = "Velo forwards it to another port of this phone now. Stop that one first.")
        answer(inTheWay)
        update(true, listOf(running.copy(localPort = 41000)))
        assertEquals(inTheWay, restorer.failure(web))
    }

    @Test fun oneGivenUpWhileItIsMadeIsTakenBackAndNotTriedAgain() {
        update(true, emptyList())
        saved = emptyList()
        restorer.forget("host-a", web)
        assertEquals("the core hears it at once", listOf(1L), canceled)
        // Its answer was already on the way.
        answer(made("forward:late"))
        assertEquals(listOf("forward:late"), closed)
        update(true, emptyList())
        assertEquals(1, asked.size)
    }

    /** Turned off and on again at once: the port is wanted, so the one that was made meanwhile stays. */
    @Test fun theLateAnswerOfOneChosenAnewClosesNothing() {
        update(true, emptyList())
        restorer.forget("host-a", web)
        update(true, emptyList())
        assertEquals(listOf(1L, 2L), asked.map { it.ticket })
        asked.first().done(made("forward:late"))
        assertEquals(emptyList<String>(), closed)
    }

    /** Another forward is chosen for the phone's port: the try of the one that had it ends. */
    @Test fun oneReplacedByAnotherOnItsPortIsTakenBack() {
        update(true, emptyList())
        val other = SavedForward("localhost", 3000, 5173, rexHost = "host:b")
        saved = listOf(other)
        restorer.forget("host-a", other)
        assertEquals(listOf(1L), canceled)
        update(true, emptyList())
        assertEquals(listOf(web, other), asked.map { it.forward })
    }

    @Test fun oneOnItsWayIsTakenBackWhenItsConnectionEnds() {
        update(true, emptyList())
        update(false, emptyList())
        assertEquals(listOf(1L), canceled)
        update(true, emptyList())
        answer(taken)
        update(false, emptyList())
        assertEquals("one that only waits for its next try is not on its way", listOf(1L), canceled)
    }

    @Test fun oneGivenUpWhileItWaitsForItsNextTryIsNotTried() {
        update(true, emptyList())
        answer(taken)
        saved = emptyList()
        restorer.forget("host-a", web)
        runDue()
        assertEquals(1, asked.size)
        assertNull(restorer.failure(web))
    }

    @Test fun aTryThatWasDueBeforeThePersonTriedAgainMakesNoSecondOne() {
        update(true, emptyList())
        answer(taken)
        restorer.retry("host-a", web)
        assertEquals(2, asked.size)
        runDue()
        assertEquals(2, asked.size)
        // Nor does one due while the forward ran meanwhile and is being made anew.
        answer(taken)
        update(true, listOf(running))
        update(true, listOf(running.copy(gone = true)))
        assertEquals(3, asked.size)
        runDue()
        assertEquals(3, asked.size)
    }

    @Test fun anAnswerOfTheLastConnectionSaysNothingOfThisOne() {
        update(true, emptyList())
        val late = asked.single().done
        update(false, emptyList())
        update(true, emptyList())
        late(ForwardAnswer(code = "NotConnected"))
        assertNull(restorer.failure(web))
        assertEquals(0, due.size)
        assertEquals(2, asked.size)
    }

    /** The app is needed for one being made as for an open one, until it is given up (#1421). */
    @Test fun oneIsOnItsWayUntilItIsListedOrGivenUp() {
        val gone = listOf(running.copy(gone = true))
        update(true, gone)
        assertEquals("the lost one still counts itself", 0, restorer.making(gone))
        assertEquals(1, restorer.making(emptyList()))
        makeIt("forward:2")
        assertEquals(0, restorer.making(listOf(running.copy(id = "forward:2"))))

        update(true, emptyList())
        repeat(2) {
            answer(taken)
            assertEquals("its next try is due", 1, restorer.making(emptyList()))
            runDue()
        }
        answer(taken)
        assertEquals("no try is left", 0, restorer.making(emptyList()))
    }
}
