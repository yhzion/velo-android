package io.github.yhzion.velo

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a forward the person chose to restore is made again, how often, and when it is given up (#1421). */
class ForwardRestorerTest {
    private class Ask(val ticket: Long, val forward: SavedForward, val done: (ForwardAnswer) -> Unit)

    private val web = SavedForward("localhost", 5173, 5173)
    private val running = ForwardInfo("block:1", "localhost", 5173, 5173)
    private var saved = listOf(web)
    private var time = 0L
    private val asked = mutableListOf<Ask>()
    private val canceled = mutableListOf<Long>()
    private val closed = mutableListOf<String>()
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val restorer = ForwardRestorer(
        saved = { saved }, make = { ticket, forward, done -> asked += Ask(ticket, forward, done) }, cancel = { canceled += it }, close = { closed += it },
        later = { ms, work -> due += ms to work }, now = { time }, changed = {},
    )

    private val taken = ForwardAnswer(code = "port_taken", message = "This port of the phone is already in use.")
    private fun made(block: String) = ForwardAnswer(status = "ok", port = 5173, block = block)
    private fun answer(answer: ForwardAnswer) = asked.last().done(answer)
    private fun runDue() = due.removeAt(0).second()

    /** The core lists a forward it made before it answers. */
    private fun makeIt(block: String) {
        restorer.update(true, listOf(running.copy(block = block)))
        answer(made(block))
    }

    @Test fun nothingIsMadeBeforeTheConnectionIsOpenOrForAForwardThatRuns() {
        restorer.update(false, emptyList())
        assertEquals(0, asked.size)
        restorer.update(true, listOf(running))
        assertEquals(0, asked.size)
    }

    @Test fun aForwardNobodyChoseIsNeverMade() {
        saved = listOf(web.copy(port = 3000, localPort = 3000))
        restorer.update(true, listOf(running))
        restorer.update(true, listOf(running.copy(gone = true)))
        restorer.update(true, emptyList())
        assertEquals("only the one chosen is", saved, asked.map { it.forward })
    }

    @Test fun anOpenConnectionMakesItOnceAndAgainOnTheNextConnection() {
        restorer.update(true, emptyList())
        restorer.update(true, emptyList())
        assertEquals("one is on its way", listOf(web), asked.map { it.forward })
        makeIt("block:1")
        restorer.update(true, listOf(running))
        assertEquals(1, asked.size)
        restorer.update(false, emptyList())
        restorer.update(true, emptyList())
        assertEquals("each try has a ticket of its own", listOf(1L, 2L), asked.map { it.ticket })
    }

    @Test fun oneThatCannotBeMadeIsTriedFourTimesAndThenOnlyByThePersonOrTheNextConnection() {
        fun exhaust() {
            val before = asked.size
            for (wait in listOf(2_000L, 10_000L, 30_000L)) {
                answer(taken)
                assertEquals(taken, restorer.failure(web))
                val tries = asked.size
                restorer.update(true, emptyList())
                assertEquals("not before its time", tries, asked.size)
                assertEquals(wait, due.single().first)
                runDue()
                assertEquals(tries + 1, asked.size)
            }
            answer(taken)
            restorer.update(true, emptyList())
            assertEquals("four in all", before + 3, asked.size)
            assertEquals(0, due.size)
            assertEquals(taken, restorer.failure(web))
        }
        restorer.update(true, emptyList())
        exhaust()
        restorer.retry(web)
        assertNull(restorer.failure(web))
        exhaust()
        restorer.update(false, emptyList())
        assertNull("nothing was tried on no connection", restorer.failure(web))
        restorer.update(true, emptyList())
        exhaust()
        // One that runs after all, whoever made it, failed no more.
        restorer.update(true, listOf(running))
        assertNull(restorer.failure(web))
    }

    @Test fun aLostTunnelIsMadeAgainButNotForeverWhenItIsLostAtOnceEachTime() {
        restorer.update(true, listOf(running))
        time += 60_000L
        for (n in 1..20) {
            restorer.update(true, listOf(running.copy(block = "block:$n", gone = true)))
            if (asked.size == n) {
                assertNull(restorer.failure(web))
                makeIt("block:${n + 1}")
            }
        }
        assertEquals(4, asked.size)
        assertEquals("gone", restorer.failure(web)?.code)
        // One that ran for less than a minute is the same loss. One that ran longer is a new one.
        restorer.update(true, listOf(running))
        time += 59_999L
        restorer.update(true, listOf(running.copy(gone = true)))
        assertEquals(4, asked.size)
        restorer.update(true, listOf(running))
        time += 60_000L
        restorer.update(true, listOf(running.copy(gone = true)))
        assertEquals(5, asked.size)
    }

    /** One that is made and that no state lists offers another try instead of a wait without an end. */
    @Test fun oneThatIsMadeAndNeverListedIsNotMadeForever() {
        restorer.update(true, emptyList())
        repeat(10) { n -> asked.getOrNull(n)?.done(made("block:$n")) }
        assertEquals(4, asked.size)
        assertEquals("gone", restorer.failure(web)?.code)
        assertEquals(0, restorer.making(emptyList()))
    }

    /** Its programs know the phone's port: the same target on another one is not it (#1421). */
    @Test fun aForwardOnAnotherPortOfThePhoneIsNotTheOneKept() {
        restorer.update(true, listOf(running.copy(localPort = 41000)))
        assertEquals(listOf(web), asked.map { it.forward })
        val inTheWay = ForwardAnswer(code = "other_port", message = "Velo forwards it to another port of this phone now. Stop that one first.")
        answer(inTheWay)
        restorer.update(true, listOf(running.copy(localPort = 41000)))
        assertEquals(inTheWay, restorer.failure(web))
    }

    @Test fun oneGivenUpWhileItIsMadeIsTakenBackAndNotTriedAgain() {
        restorer.update(true, emptyList())
        saved = emptyList()
        restorer.forget(web)
        assertEquals("the core hears it at once", listOf(1L), canceled)
        // Its answer was already on the way.
        answer(made("block:late"))
        assertEquals(listOf("block:late"), closed)
        restorer.update(true, emptyList())
        assertEquals(1, asked.size)
    }

    /** Turned off and on again at once: the port is wanted, so the one that was made meanwhile stays. */
    @Test fun theLateAnswerOfOneChosenAnewClosesNothing() {
        restorer.update(true, emptyList())
        restorer.forget(web)
        restorer.update(true, emptyList())
        assertEquals(listOf(1L, 2L), asked.map { it.ticket })
        asked.first().done(made("block:late"))
        assertEquals(emptyList<String>(), closed)
    }

    /** Another forward is chosen for the phone's port: the try of the one that had it ends. */
    @Test fun oneReplacedByAnotherOnItsPortIsTakenBack() {
        restorer.update(true, emptyList())
        val other = SavedForward("localhost", 3000, 5173, rexHost = "host:b")
        saved = listOf(other)
        restorer.forget(other)
        assertEquals(listOf(1L), canceled)
        restorer.update(true, emptyList())
        assertEquals(listOf(web, other), asked.map { it.forward })
    }

    @Test fun oneOnItsWayIsTakenBackWhenItsConnectionEnds() {
        restorer.update(true, emptyList())
        restorer.update(false, emptyList())
        assertEquals(listOf(1L), canceled)
        restorer.update(true, emptyList())
        answer(taken)
        restorer.update(false, emptyList())
        assertEquals("one that only waits for its next try is not on its way", listOf(1L), canceled)
    }

    @Test fun oneGivenUpWhileItWaitsForItsNextTryIsNotTried() {
        restorer.update(true, emptyList())
        answer(taken)
        saved = emptyList()
        restorer.forget(web)
        runDue()
        assertEquals(1, asked.size)
        assertNull(restorer.failure(web))
    }

    @Test fun aTryThatWasDueBeforeThePersonTriedAgainMakesNoSecondOne() {
        restorer.update(true, emptyList())
        answer(taken)
        restorer.retry(web)
        assertEquals(2, asked.size)
        runDue()
        assertEquals(2, asked.size)
        // Nor does one due while the forward ran meanwhile and is being made anew.
        answer(taken)
        restorer.update(true, listOf(running))
        restorer.update(true, listOf(running.copy(gone = true)))
        assertEquals(3, asked.size)
        runDue()
        assertEquals(3, asked.size)
    }

    @Test fun anAnswerOfTheLastConnectionSaysNothingOfThisOne() {
        restorer.update(true, emptyList())
        val late = asked.single().done
        restorer.update(false, emptyList())
        restorer.update(true, emptyList())
        late(ForwardAnswer(code = "NotConnected"))
        assertNull(restorer.failure(web))
        assertEquals(0, due.size)
        assertEquals(2, asked.size)
    }

    /** The app is needed for one being made as for an open one, until it is given up (#1421). */
    @Test fun oneIsOnItsWayUntilItIsListedOrGivenUp() {
        val gone = listOf(running.copy(gone = true))
        restorer.update(true, gone)
        assertEquals("the lost one still counts itself", 0, restorer.making(gone))
        assertEquals(1, restorer.making(emptyList()))
        makeIt("block:2")
        assertEquals(0, restorer.making(listOf(running.copy(block = "block:2"))))

        restorer.update(true, emptyList())
        repeat(2) {
            answer(taken)
            assertEquals("its next try is due", 1, restorer.making(emptyList()))
            runDue()
        }
        answer(taken)
        assertEquals("no try is left", 0, restorer.making(emptyList()))
    }
}
