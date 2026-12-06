package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Test

class ClientLabelTest {
    private val running = TailnetState.Running("reader.fixture.invalid", listOf("192.0.2.19"))
    private val model = "Fixture Model"

    @Test fun runningUsesOnlyTheConfiguredNameIncludingAfterRename() {
        assertEquals("reader", clientLabel(running, "reader", model))
        assertEquals("renamed-reader", clientLabel(running, "renamed-reader", model))
    }

    @Test fun startingOffAndLoginStatesUseModelEvenWithAConfiguredName() {
        val login = TailnetState.NeedsLogin("https://fixture.invalid/login")
        for (state in listOf(TailnetState.Starting, TailnetState.Off, login)) {
            assertEquals(model, clientLabel(state, "reader", model))
        }
        assertEquals(Redial.None, redialOn(running, login))
    }

    @Test fun missingNameFallsBackWithoutBorrowingTheDnsNameOrIp() {
        assertEquals(model, clientLabel(running, "", model))
        assertEquals(model, clientLabel(running, "   ", model))
        assertEquals("", clientLabel(running, "", ""))
    }
}
