package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class StatePatchTest {
    @Test fun patchWithoutFullBaselineRequestsOnlyOneResync() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        assertNull(stream.accept(2, false, "{}"))
        assertNull(stream.accept(3, false, "{}"))
        assertEquals(1, requests)
    }

    private val scalars = """"status":"connected","server":"rex","account":"me","canTransferWindow":false,"canNewFloating":false,"canClearTerminal":false,"canResetTerminal":false,"undoCloseAvailable":false,"undoCloseId":0,"settledCloseId":0,"confirmedCloseId":0,"balanceNoticeId":0,"serverVersion":null,"controlApiRevision":null,"serverCommit":null,"serverApiRevision":null,"serverPlatform":null,"serverHostId":null,"session":"s","window":"w","focused":"b","forwards":[]"""
    private val collections = """"sessions":[{"id":"s","tabs":[{"id":"w"}]}],"windows":[{"id":"w"}],"blocks":{"b":{"title":"old"}}"""
    private val full = "{$scalars,$collections}"

    @Test fun consecutiveCallbacksUseNativeBaselineBeforeMainDrains() {
        val stream = StateAccumulator { error("unexpected resync") }
        val queued = ArrayList<StateDelivery>()
        fun receive(generation: Long, isFull: Boolean, text: String) {
            queued += checkNotNull(stream.accept(generation, isFull, text))
        }
        receive(8, true, full)
        receive(9, false, """{"blocks":{"b":{"title":"new"}}}""")
        receive(10, false, "{\"sessions\":[]}")
        val cleared = scalars.substringBefore("\"session\":") + """"session":null,"window":null,"focused":null,"forwards":[]"""
        receive(11, false, "{$cleared}")

        val (first, second, third, last) = queued
        assertEquals("old", first.state.blocks.getValue("b").title)
        assertEquals("new", second.state.blocks.getValue("b").title)
        assertSame(first.state.sessions, second.state.sessions)
        assertEquals("b", third.state.focused)
        assertEquals("w", third.state.window)
        assertEquals("s", third.state.session)
        assertSame(second.state.blocks, third.state.blocks)
        assertEquals(emptyList<SessionInfo>(), third.state.sessions)
        assertSame(third.state.sessions, last.state.sessions)
        assertSame(first.state.windows, last.state.windows)
        assertSame(third.state.blocks, last.state.blocks)
        assertNull(last.state.session)
        assertNull(last.state.window)
        assertNull(last.state.focused)
        // Full and patch: each delivery's copy is made from that delivery's state.
        for (delivery in queued) assertEquals(delivery.state.steady(), delivery.steady)
        assertEquals("", second.steady.blocks.getValue("b").title)
    }

    @Test fun windowDecodesMinimizedLayersGroupedByLayer() {
        val grouped = UiState.decode("""{"windows":[{"id":"w","minimizedBlocks":["b","c","d"],"minimizedLayers":[["b"],["c","d"]]}]}""")
        assertEquals(listOf(listOf("b"), listOf("c", "d")), grouped.windows.single().minimizedLayers)
        assertEquals(listOf("b", "c", "d"), grouped.windows.single().minimizedBlocks)
        val plain = UiState.decode("""{"windows":[{"id":"w"}]}""")
        assertEquals(emptyList<List<String>>(), plain.windows.single().minimizedLayers)
    }

    @Test fun gapDropsSubsequentPatchesUntilNewFull() {
        var requests = 0
        val stream = StateAccumulator { requests++ }
        checkNotNull(stream.accept(1, true, full))
        assertNull(stream.accept(3, false, """{"windows":[]}"""))
        assertNull(stream.accept(4, false, """{"sessions":[]}"""))
        assertEquals(1, requests)
        val recovered = checkNotNull(stream.accept(5, true, full)).state
        val updated = checkNotNull(stream.accept(6, false, """{"windows":[],"blocks":{}}""")).state
        assertSame(recovered.sessions, updated.sessions)
        assertEquals(emptyList<WindowInfo>(), updated.windows)
        assertEquals(emptyMap<String, BlockInfo>(), updated.blocks)
        assertNull(stream.accept(8, false, """{"blocks":{}}"""))
        assertEquals(2, requests)
    }

    @Test fun staleAndDuplicateFullOrPatchCannotReplaceBaseline() {
        for (isFull in listOf(true, false)) {
            for (generation in listOf(8L, 9L)) {
                var requests = 0
                val stream = StateAccumulator { requests++ }
                checkNotNull(stream.accept(9, true, full))
                assertNull(stream.accept(generation, isFull, if (isFull) full else """{"windows":[]}"""))
                assertEquals(1, requests)
                checkNotNull(stream.accept(10, true, full))
            }
        }
    }

    @Test fun invalidUpdatesNeverAdvanceAndMalformedFullDoesNotSelfRequestForever() {
        for (bad in listOf("{", "{}", "[]", """{"sessions":null}""", """{"windows":[{}]}""",
            """{"session":null}""", """{"blocks":{},"sessions":[false]}""")) {
            var requests = 0
            val stream = StateAccumulator { requests++ }
            checkNotNull(stream.accept(5, true, full))
            assertNull(stream.accept(6, false, bad))
            repeat(3) { assertNull(stream.accept(7, true, "{$scalars}")) }
            assertEquals(1, requests)
            // A good full at the rejected patch's generation proves neither failure committed.
            assertEquals("old", checkNotNull(stream.accept(6, true, full)).state.blocks.getValue("b").title)
        }
    }

    @Test fun forwardsTravelWithTheScalars() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals(emptyList<ForwardInfo>(), checkNotNull(stream.accept(1, true, full)).state.forwards)
        val forwarding = scalars.replace(""""forwards":[]""", """"forwards":[{"block":"block:f","host":"localhost","port":5173,"localPort":41000,"connections":2}]""")
        val next = checkNotNull(stream.accept(2, false, "{$forwarding}")).state
        assertEquals(listOf(ForwardInfo("block:f", "localhost", 5173, 41000, 2)), next.forwards)
        // A patch of another group keeps them.
        assertEquals(next.forwards, checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.forwards)
    }

    @Test fun serverDiagnosticsTravelWithTheScalarsAndCanClearIndependently() {
        val stream = StateAccumulator { error("unexpected resync") }
        checkNotNull(stream.accept(1, true, full))
        val withVersion = scalars.replace(""""serverVersion":null""", """"serverVersion":"1.0.1"""")
        val withBoth = withVersion.replace(""""controlApiRevision":null""", """"controlApiRevision":22""")
        val connected = checkNotNull(stream.accept(2, false, "{$withBoth}")).state
        assertEquals("1.0.1", connected.serverVersion)
        assertEquals(22L, connected.controlApiRevision)
        val unchanged = checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state
        assertEquals(connected.serverVersion, unchanged.serverVersion)
        assertEquals(connected.controlApiRevision, unchanged.controlApiRevision)
        val versionOnly = checkNotNull(stream.accept(4, false, "{$withVersion}")).state
        assertEquals("1.0.1", versionOnly.serverVersion)
        assertNull(versionOnly.controlApiRevision)
        val older = checkNotNull(stream.accept(5, false, "{$scalars}")).state
        assertNull(older.serverVersion)
        assertNull(older.controlApiRevision)
    }

    @Test fun theServersBuildTravelsWithTheScalars() {
        val stream = StateAccumulator { error("unexpected resync") }
        checkNotNull(stream.accept(1, true, full))
        val build = scalars.replace(""""serverCommit":null""", """"serverCommit":"fd6318a"""")
            .replace(""""serverApiRevision":null""", """"serverApiRevision":37""")
            .replace(""""serverPlatform":null""", """"serverPlatform":"darwin_arm64"""")
        val connected = checkNotNull(stream.accept(2, false, "{$build}")).state
        assertEquals("fd6318a", connected.serverCommit)
        assertEquals(37L, connected.serverApiRevision)
        assertEquals("darwin_arm64", connected.serverPlatform)
        val unchanged = checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state
        assertEquals("fd6318a", unchanged.serverCommit)
        assertEquals(37L, unchanged.serverApiRevision)
        assertEquals("darwin_arm64", unchanged.serverPlatform)
        val gone = checkNotNull(stream.accept(4, false, "{$scalars}")).state
        assertNull(gone.serverCommit)
        assertNull(gone.serverApiRevision)
        assertNull(gone.serverPlatform)
    }

    @Test fun theMachineTheServerRunsOnTravelsWithTheScalarsAndReplacesWhatWasKnown() {
        val stream = StateAccumulator { error("unexpected resync") }
        assertNull(checkNotNull(stream.accept(1, true, full)).state.serverHostId)
        val named = scalars.replace(""""serverHostId":null""", """"serverHostId":"host-1"""")
        assertEquals("host-1", checkNotNull(stream.accept(2, false, "{$named}")).state.serverHostId)
        // Another delivery that says nothing new of it changes nothing; the group with none says none.
        assertEquals("host-1", checkNotNull(stream.accept(3, false, """{"blocks":{}}""")).state.serverHostId)
        assertNull(checkNotNull(stream.accept(4, false, "{$scalars}")).state.serverHostId)
    }
}
