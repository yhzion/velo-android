package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamDemandTest {
    private val sent = ArrayList<String>()
    private val demand = StreamDemand { sent += it }
    private val q1 = SessionBlock("session:s2", "block:q1")
    private val q2 = SessionBlock("session:s2", "block:q2")
    private val r1 = SessionBlock("session:s3", "block:r1")

    private fun json(vararg blocks: SessionBlock) =
        blocks.joinToString(",", """{"blocks":[""", "]}") { """{"session":"${it.session}","block":"${it.block}"}""" }

    @Test fun theCoreHearsTheUnionOfEveryOwner() {
        val row = Any()
        val wheel = Any()
        demand.want(row, setOf(q1, q2))
        demand.want(wheel, setOf(q2, r1))
        assertEquals(listOf(json(q1, q2), json(q1, q2, r1)), sent)
        assertEquals(setOf(q1, q2, r1), demand.sent)
    }

    @Test fun aSetReadsTheSameWhateverOrderItsOwnersAreHeldIn() {
        // Many owners, held by identity: the order they are walked in differs from run to run.
        val owners = List(64) { Any() }
        val blocks = listOf(r1, q2, q1)
        for ((i, owner) in owners.withIndex()) demand.want(owner, setOf(blocks[i % 3], blocks[(i + 1) % 3]))
        assertEquals(json(q1, q2, r1), sent.last())
        assertEquals(json(q1, q2, r1), demandJson(linkedSetOf(r1, q2, q1)))
    }

    @Test fun anOwnersNewSetReplacesItsOldOne() {
        val row = Any()
        demand.want(row, setOf(q1, q2))
        demand.want(row, setOf(r1))
        assertEquals(json(r1), sent.last())
        assertEquals(2, sent.size)
    }

    @Test fun aBlockStaysWhileAnotherOwnerWantsIt() {
        val row = Any()
        val wheel = Any()
        demand.want(row, setOf(q1))
        demand.want(wheel, setOf(q1))
        demand.drop(row)
        // The union did not change: the core is told nothing.
        assertEquals(listOf(json(q1)), sent)
        demand.drop(wheel)
        assertEquals(listOf(json(q1), json()), sent)
    }

    @Test fun droppingAnOwnerThatWantedNothingSaysNothing() {
        demand.drop(Any())
        demand.want(Any(), emptySet())
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun anEmptySetDropsTheOwner() {
        val row = Any()
        demand.want(row, setOf(q1))
        demand.want(row, emptySet())
        assertEquals(listOf(json(q1), json()), sent)
    }

    @Test fun ownersAreToldApartByIdentity() {
        // Two cards that are equal as values are still two owners.
        data class Card(val tab: String)
        val first = Card("window:q1")
        val second = Card("window:q1")
        demand.want(first, setOf(q1))
        demand.want(second, setOf(q2))
        assertEquals(setOf(q1, q2), demand.sent)
        demand.drop(first)
        assertEquals(setOf(q2), demand.sent)
    }

    @Test fun aReconnectHearsTheLastUnionAgain() {
        demand.resend()
        assertEquals(emptyList<String>(), sent)
        val row = Any()
        demand.want(row, setOf(q1, r1))
        demand.resend()
        assertEquals(listOf(json(q1, r1), json(q1, r1)), sent)
        demand.drop(row)
        demand.resend()
        assertEquals(listOf(json(q1, r1), json(q1, r1), json()), sent)
    }
}
