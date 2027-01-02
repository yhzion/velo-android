package io.github.yhzion.velo

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a forward the person chose to restore is made again, how often, and when it is given up (#1421). */
class ForwardRestorerTest {
    private val web = SavedForward("localhost", 5173, 5173)
    private val running = ForwardInfo("block:1", "localhost", 5173, 5173)
    private var saved = listOf(web)
    private var time = 0L
    private val asked = mutableListOf<Pair<SavedForward, (ForwardAnswer) -> Unit>>()
    private val canceled = mutableListOf<SavedForward>()
    private val closed = mutableListOf<String>()
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val restorer = ForwardRestorer(
        saved = { saved }, make = { forward, done -> asked += forward to done }, cancel = { canceled += it }, close = { closed += it },
        later = { ms, work -> due += ms to work }, now = { time }, changed = {},
    )

    private val taken = ForwardAnswer(code = "port_taken", message = "This port of the phone is already in use.")
    private fun made(block: String) = ForwardAnswer(status = "ok", port = 5173, block = block)
    private fun answer(answer: ForwardAnswer) = asked.last().second(answer)
    private fun runDue() = due.removeAt(0).second()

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
        assertEquals("only the one chosen is", saved, asked.map { it.first })
    }

    @Test fun anOpenConnectionMakesItOnceAndAgainOnTheNextConnection() {
        restorer.update(true, emptyList())
        restorer.update(true, emptyList())
        assertEquals("one is on its way", listOf(web), asked.map { it.first })
        answer(made("block:1"))
        // A state from before it was made can still arrive after the answer.
        restorer.update(true, emptyList())
        assertEquals("it is made, and not yet listed", 1, asked.size)
        restorer.update(true, listOf(running))
        assertEquals(1, asked.size)
        restorer.update(false, emptyList())
        restorer.update(true, emptyList())
        assertEquals(2, asked.size)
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
                answer(made("block:${n + 1}"))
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

    /** Its programs know the phone's port: the same target on another one is not it (#1421). */
    @Test fun aForwardOnAnotherPortOfThePhoneIsNotTheOneKept() {
        restorer.update(true, listOf(running.copy(localPort = 41000)))
        assertEquals(listOf(web), asked.map { it.first })
        val inTheWay = ForwardAnswer(code = "other_port", message = "Velo forwards it to another port of this phone now. Stop that one first.")
        answer(inTheWay)
        restorer.update(true, listOf(running.copy(localPort = 41000)))
        assertEquals(inTheWay, restorer.failure(web))
    }

    @Test fun oneGivenUpWhileItIsMadeIsTakenBackAndNotTriedAgain() {
        restorer.update(true, emptyList())
        saved = emptyList()
        restorer.forget(web)
        assertEquals("the core hears it at once", listOf(web), canceled)
        // Its answer was already on the way.
        answer(made("block:late"))
        assertEquals(listOf("block:late"), closed)
        restorer.update(true, emptyList())
        assertEquals(1, asked.size)
    }

    @Test fun oneOnItsWayIsTakenBackWhenItsConnectionEnds() {
        restorer.update(true, emptyList())
        restorer.update(false, emptyList())
        assertEquals(listOf(web), canceled)
        restorer.update(true, emptyList())
        answer(taken)
        restorer.update(false, emptyList())
        assertEquals("one that only waits for its next try is not on its way", listOf(web), canceled)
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
        val late = asked.single().second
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
        answer(made("block:2"))
        assertEquals("made, and not yet listed", 1, restorer.making(emptyList()))
        restorer.update(true, listOf(running.copy(block = "block:2")))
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
