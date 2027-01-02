package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteCloseForwardsTest {
    private val workstation = Remote("remote:ws", "workstation", "https://ws.tailnet.example")
    private val mac = Remote("remote:mac", "mac", "https://mac.tailnet.example")
    private val pi = Remote("remote:pi", "pi", "https://pi.tailnet.example")
    private val offline = Remote("remote:off", "offline-box", "https://off.tailnet.example")
    private val disconnected = Remote("remote:disc", "parked-box", "https://disc.tailnet.example", disconnected = true)

    private fun forward(block: String, host: String = "localhost", port: Int, localPort: Int) =
        ForwardInfo(block = block, host = host, port = port, localPort = localPort)

    private fun connectedState(vararg forwards: ForwardInfo) = UiState(status = "connected", forwards = forwards.toList())

    @Test
    fun theRowsListEveryForwardOfEveryConnectedRemoteWithItsTargetAndHost() {
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(forward("tunnel:w1", port = 5173, localPort = 41000)), active = true),
            PaletteRemote(mac, connectedState(forward("tunnel:m1", host = "127.0.0.1", port = 8000, localPort = 41001))),
        )

        val rows = closeForwardCommands(remotes)
        assertEquals(
            listOf(
                MenuItem(PaletteAction.CloseForward(workstation, forward("tunnel:w1", port = 5173, localPort = 41000)), "Close Port Forward: localhost:5173 · workstation"),
                MenuItem(PaletteAction.CloseForward(mac, forward("tunnel:m1", host = "127.0.0.1", port = 8000, localPort = 41001)), "Close Port Forward: 127.0.0.1:8000 · mac"),
                MenuItem(PaletteAction.CloseAllForwards(listOf(PaletteForward(workstation, forward("tunnel:w1", port = 5173, localPort = 41000)), PaletteForward(mac, forward("tunnel:m1", host = "127.0.0.1", port = 8000, localPort = 41001)))), "Close All Port Forwards"),
            ),
            rows,
        )
    }

    @Test
    fun forwardsOfRemotesThatAreNotConnectedAreNotListed() {
        val stateWithForward = connectedState(forward("tunnel:1", port = 5173, localPort = 41000))
        val remotes = listOf(
            PaletteRemote(offline, stateWithForward.copy(status = "offline")),
            PaletteRemote(offline.copy(id = "remote:idle"), stateWithForward.copy(status = "idle")),
            // Explicit connected = false overrides status, and a user-disconnected remote is excluded even if connected = true.
            PaletteRemote(offline.copy(id = "remote:flag"), stateWithForward, connected = false),
            PaletteRemote(disconnected, stateWithForward, connected = true),
            PaletteRemote(workstation, stateWithForward, active = true),
        )

        val rows = closeForwardCommands(remotes)
        assertEquals(
            listOf(
                "Close Port Forward: localhost:5173 · workstation",
                "Close All Port Forwards",
            ),
            rows.map { it.label },
        )
        assertEquals(
            listOf(PaletteForward(workstation, forward("tunnel:1", port = 5173, localPort = 41000))),
            (rows.last().action as PaletteAction.CloseAllForwards).targets,
        )
    }

    @Test
    fun aTypedQueryFiltersTheRowsByTargetHostAndTheAllCommand() {
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(forward("tunnel:w1", port = 5173, localPort = 41000)), active = true),
            PaletteRemote(mac, connectedState(forward("tunnel:m1", host = "127.0.0.1", port = 8000, localPort = 41001))),
        )

        // The target's port, the target's host and the remote's label each find their row.
        assertEquals(
            listOf("Close Port Forward: 127.0.0.1:8000 · mac"),
            closeForwardCommands(remotes, "8000").map { it.label },
        )
        assertEquals(
            listOf("Close Port Forward: 127.0.0.1:8000 · mac"),
            closeForwardCommands(remotes, "127.0.0.1").map { it.label },
        )
        assertEquals(
            listOf("Close Port Forward: localhost:5173 · workstation"),
            closeForwardCommands(remotes, "workstation").map { it.label },
        )
        // A query the all command's label matches keeps it, without the rows it does not name.
        assertEquals(
            listOf("Close All Port Forwards"),
            closeForwardCommands(remotes, "close all").map { it.label },
        )
        // The match is case-insensitive, as the palette's own filter is: "close" names every row.
        assertEquals(
            listOf(
                "Close Port Forward: localhost:5173 · workstation",
                "Close Port Forward: 127.0.0.1:8000 · mac",
                "Close All Port Forwards",
            ),
            closeForwardCommands(remotes, "CLOSE").map { it.label },
        )
    }

    @Test
    fun theCapLimitsTheForwardRowsButCloseAllStillClosesEverythingListed() {
        val many = (1..60).map { i -> forward("tunnel:$i", port = 5000 + i, localPort = 40000 + i) }
        val remotes = listOf(PaletteRemote(mac, connectedState(*many.toTypedArray())))

        val rows = closeForwardCommands(remotes)
        // 40 forward rows under the default cap, plus the all row behind them.
        assertEquals(ACROSS_REMOTE_PALETTE_LIMIT + 1, rows.size)
        assertEquals("Close Port Forward: localhost:5001 · mac", rows.first().label)
        assertEquals("Close Port Forward: localhost:${5000 + ACROSS_REMOTE_PALETTE_LIMIT} · mac", rows[rows.size - 2].label)
        assertEquals(
            (1..60).map { i -> "tunnel:$i" },
            (rows.last().action as PaletteAction.CloseAllForwards).targets.map { it.forward.block },
        )

        // A small cap holds too, and the all row still carries the whole inventory.
        val small = closeForwardCommands(remotes, "", limit = 2)
        assertEquals(3, small.size)
        assertEquals(listOf("tunnel:1", "tunnel:2"), small.take(2).map { (it.action as PaletteAction.CloseForward).forward.block })
        assertEquals(60, (small.last().action as PaletteAction.CloseAllForwards).targets.size)

        assertTrue(closeForwardCommands(remotes, "", limit = 0).isEmpty())
    }

    @Test
    fun noRunningForwardGivesNoRows() {
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(), active = true),
            PaletteRemote(mac, UiState(status = "connected")),
        )
        assertTrue(closeForwardCommands(remotes).isEmpty())
        assertTrue(closeForwardCommands(remotes, "close").isEmpty())
    }

    @Test
    fun choosingARowClosesThatForwardsBlockOnItsOwnRemote() {
        val w1 = forward("tunnel:w1", port = 5173, localPort = 41000)
        val m1 = forward("tunnel:m1", host = "127.0.0.1", port = 8000, localPort = 41001)
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(w1), active = true),
            PaletteRemote(mac, connectedState(m1)),
        )
        val closed = mutableListOf<Pair<String, String>>()
        val close: (Remote, ForwardInfo) -> Unit = { remote, forward -> closed.add(remote.id to forward.block) }

        val rows = closeForwardCommands(remotes, "8000")
        runCloseForwardAction(rows.single().action, close)
        assertEquals(listOf("remote:mac" to "tunnel:m1"), closed)

        runCloseForwardAction(PaletteAction.CloseForward(workstation, w1), close)
        assertEquals(listOf("remote:mac" to "tunnel:m1", "remote:ws" to "tunnel:w1"), closed)

        // Another palette action closes nothing here.
        runCloseForwardAction(PaletteAction.NewSessionOn(mac), close)
        assertEquals(listOf("remote:mac" to "tunnel:m1", "remote:ws" to "tunnel:w1"), closed)
    }

    @Test
    fun onePortOfThreeMachinesIsThreeRowsWithNamesOfTheirOwnAndEachClosesItsForward() {
        val here = forward("tunnel:a", port = 3000, localPort = 3000)
        val there = forward("tunnel:b", port = 3000, localPort = 41000).copy(rexHost = "host:0199abcd")
        val further = forward("tunnel:c", port = 3000, localPort = 41001).copy(rexHost = "host:6f1c1d4e")
        val rows = closeForwardCommands(listOf(PaletteRemote(workstation, connectedState(here, there, further), active = true)))
        assertEquals(
            listOf(
                "Close Port Forward: localhost:3000 · workstation",
                "Close Port Forward: localhost:3000 on another machine (phone port 41000) · workstation",
                "Close Port Forward: localhost:3000 on another machine (phone port 41001) · workstation",
                "Close All Port Forwards",
            ),
            rows.map { it.label },
        )
        val closed = mutableListOf<String>()
        rows.take(3).forEach { row -> runCloseForwardAction(row.action) { _, forward -> closed += forward.block } }
        assertEquals(listOf("tunnel:a", "tunnel:b", "tunnel:c"), closed)
    }

    @Test
    fun closeAllClosesEveryForwardItListedAcrossRemotesInOrder() {
        val w1 = forward("tunnel:w1", port = 5173, localPort = 41000)
        val m1 = forward("tunnel:m1", host = "127.0.0.1", port = 8000, localPort = 41001)
        val m2 = forward("tunnel:m2", port = 9000, localPort = 41002)
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(w1), active = true),
            PaletteRemote(mac, connectedState(m1, m2)),
        )
        val closed = mutableListOf<Pair<String, String>>()
        val close: (Remote, ForwardInfo) -> Unit = { remote, forward -> closed.add(remote.id to forward.block) }

        val rows = closeForwardCommands(remotes, "all")
        assertEquals(listOf("Close All Port Forwards"), rows.map { it.label })
        runCloseForwardAction(rows.single().action, close)
        assertEquals(
            listOf("remote:ws" to "tunnel:w1", "remote:mac" to "tunnel:m1", "remote:mac" to "tunnel:m2"),
            closed,
        )
    }

    @Test
    fun typedWordsFindAForwardInAnyOrder() {
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(forward("tunnel:w1", port = 5173, localPort = 41000)), active = true),
            PaletteRemote(mac, connectedState(forward("tunnel:m1", port = 8000, localPort = 41001))),
        )

        assertEquals(listOf("Close Port Forward: localhost:8000 · mac"), closeForwardCommands(remotes, "mac 8000").map { it.label })
        assertEquals(listOf("Close All Port Forwards"), closeForwardCommands(remotes, "all close").map { it.label })
    }

    @Test
    fun aForwardNamedAsTypedIsNotPushedOutOfTheCapByRowsThatHoldTheWordsInAnotherOrder() {
        val wordOnly = (1..3).map { i -> forward("tunnel:n$i", host = "node$i.localhost", port = 8000, localPort = 41000 + i) }
        val asTyped = forward("tunnel:l", port = 8000, localPort = 41010)
        val remotes = listOf(PaletteRemote(mac, connectedState(*(wordOnly + asTyped).toTypedArray()), active = true))

        val rows = closeForwardCommands(remotes, "Forward: localhost:8000", limit = 2)
        assertEquals(
            listOf(
                "Close Port Forward: localhost:8000 · mac",
                "Close Port Forward: node1.localhost:8000 · mac",
            ),
            rows.map { it.label },
        )
    }
}
