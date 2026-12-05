package io.github.yhzion.velo

import android.app.Application
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.SshRulesStandIn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Kotlin side of the SSH question poll rules (#580): [questionPollMs], [firstDialWaits], [dialsWhenSshReady] and
 * [reconnectingSince] write what they are given as it crosses JNI, and read the answer back. The rules themselves are
 * the core's (`native/src/rex/SshQuestionPoll.zig`, tested by `zig build test`); here [ShadowVeloCore] stands in and
 * keeps what it was given. [SshQuestionPollSignatureTest] holds the two sides' values together.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SshQuestionPollWrapperTest {
    /** Answers each rule with what it is told to, and keeps each call as it crossed. */
    private class Recording(
        private val poll: Long = 0L,
        private val waits: Boolean = false,
        private val dials: Boolean = false,
        private val since: Long = -1L,
    ) : SshRulesStandIn {
        val calls = mutableListOf<String>()
        override fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long {
            calls += "poll ${remotes.toList()} ${reconnectingSince.toList()} $asking $now"
            return poll
        }
        override fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean {
            calls += "waits $sshLogin $nodeStarting $sshReady"
            return waits
        }
        override fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean {
            calls += "dials $sshLogin $nodeStarting"
            return dials
        }
        override fun reconnectingSince(previous: Long, status: Int, now: Long): Long {
            calls += "since $previous $status $now"
            return since
        }
    }

    private fun recording(rules: Recording) = rules.also { ShadowVeloCore.sshRules = it }

    @After fun putBack() {
        ShadowVeloCore.sshRules = SshRulesStandIn.None
    }

    @Test fun eachRemoteCrossesAsItsBitsAndTheTimeItEnteredReconnecting() {
        val rules = recording(Recording(poll = 300))
        val remotes = listOf(
            SshDialState("ssh://alice@studio.example:2222", "connecting", null),
            SshDialState("https://workstation.example.net", "connected", null),
            SshDialState("ssh://bob@box.example", "error", "declined", waiting = true),
            SshDialState("ssh://carol@box.example", "reconnecting", "ssh_not_ready", reconnectingSince = 1_000L),
            SshDialState("  SSH://dave@box.example", "idle", "key_refused"),
        )
        assertEquals(300L, questionPollMs(remotes, asking = true, now = 2_000L))
        // Status code in the low three bits (other 0, idle 1, connecting 2, connected 3, reconnecting 4), then ssh 8,
        // stopped until Reconnect 16 (declined and key_refused are; ssh_not_ready is retried) and waiting 32.
        assertEquals(listOf("poll [10, 3, 56, 12, 25] [-1, -1, -1, 1000, -1] true 2000"), rules.calls)
    }

    @Test fun noReadComesBackAsNull() {
        val rules = recording(Recording(poll = 0))
        assertNull(questionPollMs(emptyList(), asking = false, now = 7L))
        assertEquals(listOf("poll [] [] false 7"), rules.calls)
        recording(Recording(poll = 5_000))
        assertEquals(5_000L, questionPollMs(emptyList(), asking = false, now = 7L))
    }

    @Test fun aFirstDialAsksWhetherItsAddressIsAnSshLogin() {
        val rules = recording(Recording(waits = true, dials = true))
        assertTrue(firstDialWaits("ssh://alice@studio.example:2222", nodeStarting = false, sshReady = true))
        assertTrue(firstDialWaits("https://workstation.example.net", nodeStarting = true, sshReady = false))
        assertTrue(dialsWhenSshReady("ssh://alice@studio.example:2222", nodeStarting = true))
        assertTrue(dialsWhenSshReady("/run/rex.sock", nodeStarting = false))
        assertEquals(
            listOf("waits true false true", "waits false true false", "dials true true", "dials false false"),
            rules.calls,
        )
        recording(Recording(waits = false, dials = false))
        assertFalse(firstDialWaits("ssh://alice@studio.example:2222", nodeStarting = false, sshReady = false))
        assertFalse(dialsWhenSshReady("ssh://alice@studio.example:2222", nodeStarting = false))
    }

    @Test fun aReconnectingTimeCrossesAsBelowZeroForNone() {
        val rules = recording(Recording(since = 5L))
        assertEquals(5L, reconnectingSince(null, "reconnecting", now = 5L))
        assertEquals(5L, reconnectingSince(5L, "connected", now = 9_000L))
        recording(Recording(since = -1L)).let { none ->
            assertNull(reconnectingSince(5L, "error", now = 9_000L))
            assertEquals(listOf("since 5 0 9000"), none.calls)
        }
        assertEquals(listOf("since -1 4 5", "since 5 3 9000"), rules.calls)
    }
}
