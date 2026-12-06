package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Test

class ClientLabelTest {
    private val model = "Fixture Model"

    @Test fun runningUsesTheFirstLabelOfTheAssignedDnsName() {
        val running = TailnetState.Running("velo-1.tailnet.example.", emptyList())
        assertEquals("velo-1", clientLabel(running, "My phone", model))
    }

    @Test fun runningKeepsABareNodeName() {
        val running = TailnetState.Running("velo", emptyList())
        assertEquals("velo", clientLabel(running, "My phone", model))
    }

    @Test fun withoutARunningNodeTheDeviceNameIsSentAsIs() {
        val device = "  My phone  "
        for (state in listOf(TailnetState.Starting, TailnetState.Off, TailnetState.NeedsLogin("https://fixture.invalid/login"))) {
            assertEquals(device, clientLabel(state, device, model))
        }
    }

    @Test fun blankOrMissingDeviceNameFallsBackToTheModel() {
        for (device in listOf(null, "", "   ")) {
            assertEquals(model, clientLabel(TailnetState.Off, device, model))
        }
    }
}
