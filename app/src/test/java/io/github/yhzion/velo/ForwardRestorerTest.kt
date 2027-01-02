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
    private val closed = mutableListOf<String>()
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val restorer = ForwardRestorer({ saved }, { forward, done -> asked += forward to done }, { closed += it }, { ms, work -> due += ms to work }, { time })

    private val taken = ForwardAnswer(code = "port_taken", message = "Another app uses this port of the phone.")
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
        saved = emptyList()
        restorer.update(true, listOf(running))
        restorer.update(true, listOf(running.copy(gone = true)))
        restorer.update(true, emptyList())
        assertEquals(0, asked.size)
    }

    @Test fun anOpenConnectionMakesItOnceAndAgainOnTheNextConnection() {
        restorer.update(true, emptyList())
        restorer.update(true, emptyList())
        assertEquals("one is on its way", listOf(web), asked.map { it.first })
        answer(made("block:1"))
        restorer.update(true, listOf(running))
        assertEquals(1, asked.size)
        restorer.update(false, emptyList())
        restorer.update(true, emptyList())
        assertEquals(2, asked.size)
    }

    @Test fun oneThatCannotBeMadeIsTriedAFewTimesAndThenOnlyByThePersonOrTheNextConnection() {
        restorer.update(true, emptyList())
        for (wait in ForwardRestorer.RETRY_MS) {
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
        assertEquals(ForwardRestorer.RETRY_MS.size + 1, asked.size)
        assertEquals(0, due.size)
        assertEquals(taken, restorer.failure(web))

        restorer.retry(web)
        assertEquals(ForwardRestorer.RETRY_MS.size + 2, asked.size)
        answer(made("block:1"))
        restorer.update(true, listOf(running))
        assertNull(restorer.failure(web))
    }

    @Test fun aLostTunnelIsMadeAgainButNotForeverWhenItIsLostAtOnceEachTime() {
        restorer.update(true, listOf(running))
        time += ForwardRestorer.STEADY_MS
        repeat(20) {
            restorer.update(true, listOf(running.copy(gone = true)))
            if (asked.size > it) answer(made("block:n"))
            restorer.update(true, listOf(running))
        }
        assertEquals(ForwardRestorer.RETRY_MS.size + 1, asked.size)
        // After it ran for a while, a loss is a new one.
        time += ForwardRestorer.STEADY_MS
        restorer.update(true, listOf(running.copy(gone = true)))
        assertEquals(ForwardRestorer.RETRY_MS.size + 2, asked.size)
    }

    @Test fun oneGivenUpWhileItIsMadeIsClosedAndNotTriedAgain() {
        restorer.update(true, emptyList())
        saved = emptyList()
        restorer.forget(web)
        answer(made("block:late"))
        assertEquals(listOf("block:late"), closed)
        restorer.update(true, emptyList())
        assertEquals(1, asked.size)
    }

    @Test fun oneGivenUpWhileItWaitsForItsNextTryIsNotTried() {
        restorer.update(true, emptyList())
        answer(taken)
        saved = emptyList()
        // The running one a person stops can have another port of the phone than the one kept.
        restorer.forget(web.copy(localPort = 41000))
        runDue()
        assertEquals(1, asked.size)
        assertNull(restorer.failure(web))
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
}
