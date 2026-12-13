package io.github.yhzion.velo.ui

import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.ui.theme.Status
import org.junit.Assert.assertEquals
import org.junit.Test

class TailnetChipTest {
    @Test fun loggingRefusalIsNotAGenericError() {
        assertEquals(TailnetChip("Needs logs", Status.Danger), tailnetChip(TailnetState.NeedsLogs, paused = false))
        assertEquals(StartStep.NeedsLogs, startStep(TailnetState.NeedsLogs))
        assertEquals(TailnetLoginStep.Drop, tailnetLoginStep(true, TailnetState.NeedsLogs))
        assertEquals("This tailnet needs Tailscale's logs, and Velo does not send them.", io.github.yhzion.velo.NeedsLogsReason)
    }

    @Test fun tailnetLockLockoutHasItsOwnChipStepAndStatusLine() {
        val key = "nodekey:0123456789abcdef"
        val rotation = "tlpub:fedcba9876543210"
        val locked = TailnetState.LockedOut(key, rotation)
        assertEquals(TailnetChip("Locked out", Status.Danger), tailnetChip(locked, paused = false))
        assertEquals(TailnetChip("Paused", Status.Warning), tailnetChip(locked, paused = true))
        assertEquals(StartStep.LockedOut(key, rotation), startStep(locked))
        assertEquals(TailnetLoginStep.Drop, tailnetLoginStep(true, locked))
        assertEquals(io.github.yhzion.velo.TailnetLockedOutSummary, tailnetStatusLine(locked, paused = false))
        assertEquals(NodeOffExplanation, nodeCaption(locked, paused = false))
    }

    @Test fun theChipSaysTheNodesStateInAWordOrTwo() {
        assertEquals(TailnetChip("Connected", Status.Ok), tailnetChip(TailnetState.Running("velo-phone", emptyList()), paused = false))
        assertEquals(TailnetChip("Off", Status.Off), tailnetChip(TailnetState.Off, paused = false))
        assertEquals(TailnetChip("Starting", Status.Active), tailnetChip(TailnetState.Starting, paused = false))
        assertEquals(TailnetChip("Needs login", Status.Warning), tailnetChip(TailnetState.NeedsLogin("https://login"), paused = false))
        assertEquals(TailnetChip("Logged out", Status.Off), tailnetChip(TailnetState.LoggedOut, paused = false))
        assertEquals(TailnetChip("Error", Status.Danger), tailnetChip(TailnetState.Error("no network"), paused = false))
    }

    @Test fun aNodeHeldBackInTheBackgroundIsPausedWhateverItsState() {
        assertEquals(TailnetChip("Paused", Status.Warning), tailnetChip(TailnetState.Running("velo-phone", emptyList()), paused = true))
    }

    @Test fun theSwitchSaysWhatOffDoesUnlessThereIsSomethingToExplain() {
        assertEquals(NodeOffExplanation, nodeCaption(TailnetState.Running("velo-phone", emptyList()), paused = false))
        assertEquals(NodeOffExplanation, nodeCaption(TailnetState.Off, paused = false))
        assertEquals("Error: No network.", nodeCaption(TailnetState.Error("no network"), paused = false))
        assertEquals("Error: The node is stopped.", nodeCaption(TailnetState.Error("the node is stopped"), paused = false))
        // A message that is a sentence already stays one, and an error the Connection part says is not said twice.
        assertEquals("Error: Logout failed. Velo couldn't access the saved sign-in.", nodeCaption(TailnetState.Error("Logout failed. Velo couldn't access the saved sign-in."), paused = false))
        assertEquals(NodeOffExplanation, nodeCaption(TailnetState.Error("no network"), paused = false, saidBelow = "No network."))
        assertEquals("Paused while Velo is in the background.", nodeCaption(TailnetState.Running("velo-phone", emptyList()), paused = true))
    }
}
