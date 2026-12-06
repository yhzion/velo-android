package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import org.robolectric.Shadows.shadowOf

/**
 * What the phone keeps of each remote's Rex server and of the latest Stable (#620): the last version each server
 * said, kept for when it is not connected and dropped with the remote, and the Stable read from Rex's release list
 * no more often than Velo's own update check, and only while that check is on. The rule that compares them is the
 * core's (`ServerVersion.zig`, tested by `zig build test`); here a fake answers with the marks it is given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RexServersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("rex_servers_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    /** The core's rule as a table: what it would say of each version, Stable read from any text in [lists]. */
    private class FakeRules(
        val lists: Map<String, StableRex> = mapOf(LIST to StableRex("1.0.1", "fd6318a")),
        val marks: Map<String, ServerMark> = mapOf("1.0.0" to ServerMark.Older, "1.0.1" to ServerMark.Current),
    ) : ServerVersionRules {
        val asked = mutableListOf<Pair<String, StableRex>>()
        override fun stable(listText: String) = lists[listText]
        override fun mark(serverVersion: String, serverCommit: String, stable: StableRex): ServerMark {
            asked += serverVersion to stable
            return marks[serverVersion] ?: ServerMark.Unknown
        }
    }

    private fun connected(version: String?, commit: String? = "a5d5ccb", api: Long? = 31, platform: String? = "linux_amd64") =
        UiState(status = "connected", serverVersion = version, serverCommit = commit, serverApiRevision = api, serverPlatform = platform)

    @Test fun aServersVersionIsKeptForTheRemoteWithWhenItWasSeen() {
        val servers = RexServers(prefs, FakeRules())
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        val kept = RexServers(prefs, FakeRules()).kept("remote-a")
        assertEquals(ServerSeen("1.0.0", "a5d5ccb", 31L, "linux_amd64", 1_000L), kept)
        assertNull(servers.kept("remote-b"))
    }

    @Test fun aStateWithoutAVersionKeepsWhatWasSeen() {
        val servers = RexServers(prefs, FakeRules())
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        servers.seen("remote-a", connected(null), at = 2_000L)
        assertEquals(ServerSeen("1.0.0", "a5d5ccb", 31L, "linux_amd64", 1_000L), servers.kept("remote-a"))
    }

    @Test fun lastSeenIsWhenTheConnectionEndedNotWhenItBegan() {
        val servers = RexServers(prefs, FakeRules())
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        // Connected for days: the server was seen until the link went down.
        servers.seen("remote-a", UiState(status = "reconnecting"), at = 3 * DAY)
        assertEquals(3 * DAY, servers.kept("remote-a")?.seenAt)
        assertEquals(3 * DAY, RexServers(prefs, FakeRules()).kept("remote-a")?.seenAt)
        // Down again, without having come back: still when it was last up.
        servers.seen("remote-a", UiState(status = "disconnected"), at = 4 * DAY)
        assertEquals(3 * DAY, servers.kept("remote-a")?.seenAt)
        // A remote this run never saw up is not stamped by its state.
        val later = RexServers(prefs, FakeRules())
        later.seen("remote-a", UiState(status = "reconnecting"), at = 5 * DAY)
        assertEquals(3 * DAY, later.kept("remote-a")?.seenAt)
    }

    @Test fun whileConnectedTheTimeIsKeptAtMostOnceAMinute() {
        // Velo can be stopped while connected: what is kept is then no older than a minute before.
        val servers = RexServers(prefs, FakeRules())
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L + 59_000L)
        assertEquals(1_000L, RexServers(prefs, FakeRules()).kept("remote-a")?.seenAt)
        // Only the phone's copy moves: the screens, which show a connected server as it is now, are not told again.
        var told = 0
        val watching = Snapshot.registerGlobalWriteObserver { told++ }
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L + 60_000L)
        watching.dispose()
        assertEquals(0, told)
        assertEquals(61_000L, RexServers(prefs, FakeRules()).kept("remote-a")?.seenAt)
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L + 119_000L)
        assertEquals(61_000L, RexServers(prefs, FakeRules()).kept("remote-a")?.seenAt)
        servers.seen("remote-a", UiState(status = "reconnecting"), at = 200_000L)
        assertEquals(200_000L, servers.kept("remote-a")?.seenAt)
    }

    @Test fun aReadThatFailedWaitsItsRetryWhenVeloIsLeftAndOpenedAgain() {
        // Leaving Velo ends its controller, and opening it makes another: the wait after a failed read is the phone's.
        var now = 1_000_000L
        var reads = 0
        val first = RexStableCheck(RexServers(prefs, FakeRules()), automatic = { true }, clock = { now }, read = { reads++; throw IOException("offline") })
        first.runNow()
        assertEquals(1, reads)
        now += 60_000L
        val again = RexStableCheck(RexServers(prefs, FakeRules()), automatic = { true }, clock = { now }, read = { reads++; LIST })
        again.runNow()
        assertEquals(1, reads)
        now += retryInterval
        again.runNow()
        assertEquals(2, reads)
    }

    @Test fun aListReadWhileVeloIsLeftAndOpenedAgainReachesTheNewScreens() {
        // The read outlives the controller that started it: what it keeps is what the next one shows.
        var next: RexServers? = null
        val check = RexStableCheck(RexServers(prefs, FakeRules()), automatic = { true }, clock = { 1_000_000L }, read = {
            next = RexServers(prefs, FakeRules())
            LIST
        })
        check.runNow()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(StableRex("1.0.1", "fd6318a"), next!!.stable)
        next!!.close()
    }

    @Test fun removingARemoteForgetsItsServer() {
        val servers = RexServers(prefs, FakeRules())
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        servers.seen("remote-b", connected("1.0.1"), at = 1_000L)
        servers.forget("remote-a")
        assertNull(servers.kept("remote-a"))
        assertNull(RexServers(prefs, FakeRules()).kept("remote-a"))
        assertEquals("1.0.1", RexServers(prefs, FakeRules()).kept("remote-b")?.version)
    }

    @Test fun aConnectedServerIsShownAsItIsNowAndAnAwayOneAsLastSeen() {
        val servers = RexServers(prefs, FakeRules())
        servers.keepList(LIST, at = 5L)
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        val now = servers.server("remote-a", connected("1.0.0"))!!
        assertTrue(now.live)
        assertEquals(ServerMark.Older, now.mark)
        assertEquals("1.0.1", now.stable?.version)
        val away = servers.server("remote-a", UiState(status = "reconnecting"))!!
        assertFalse(away.live)
        assertEquals(1_000L, away.seen.seenAt)
        assertEquals(ServerMark.Older, away.mark)
        assertNull(servers.server("remote-b", null))
    }

    @Test fun aConnectedServerThatHasNotSaidItsVersionShowsNothing() {
        // Just connected again, before `server.version` answers, or a server that never does: it is not away.
        val servers = RexServers(prefs, FakeRules())
        servers.keepList(LIST, at = 5L)
        servers.seen("remote-a", connected("1.0.0"), at = 1_000L)
        assertNull(servers.server("remote-a", connected(null)))
        assertFalse(servers.server("remote-a", UiState(status = "reconnecting"))!!.live)
    }

    @Test fun withoutAStableNothingIsMarkedAndTheRuleIsNotAsked() {
        val rules = FakeRules()
        val servers = RexServers(prefs, rules)
        val shown = servers.server("remote-a", connected("1.0.0"))!!
        assertEquals(ServerMark.Unknown, shown.mark)
        assertNull(shown.stable)
        assertTrue(rules.asked.isEmpty())
    }

    @Test fun aListThatCannotBeReadKeepsTheStableReadBefore() {
        val servers = RexServers(prefs, FakeRules())
        assertTrue(servers.keepList(LIST, at = 5L))
        assertFalse(servers.keepList("<!doctype html>", at = 6L))
        val again = RexServers(prefs, FakeRules())
        assertEquals(StableRex("1.0.1", "fd6318a"), again.stable)
    }

    @Test fun theListIsReadWhenVeloComesForwardAsOftenAsItsOwnUpdateCheckAndNotWhileThatIsOff() {
        var automatic = true
        var now = 1_000_000L
        var reads = 0
        var answer: () -> String = { LIST }
        val servers = RexServers(prefs, FakeRules())
        val check = RexStableCheck(servers, automatic = { automatic }, clock = { now }, read = { reads++; answer() })
        check.runNow()
        assertEquals(1, reads)
        assertEquals("1.0.1", servers.stable?.version)
        // Not again until the update check's interval has passed.
        now += 60_000L
        check.runNow()
        assertEquals(1, reads)
        now += updatesInterval
        automatic = false
        check.runNow()
        assertEquals("off: the list is not read", 1, reads)
        automatic = true
        check.runNow()
        assertEquals(2, reads)
        // A read that fails waits the update check's retry, and keeps what was read.
        now += updatesInterval
        answer = { throw IOException("offline") }
        check.runNow()
        assertEquals(3, reads)
        assertEquals("1.0.1", servers.stable?.version)
        now += 60_000L
        check.runNow()
        assertEquals(3, reads)
        now += retryInterval
        answer = { LIST }
        check.runNow()
        assertEquals(4, reads)
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
        const val LIST = """{"product":"rex","channel":"stable","version":"1.0.1","commit":"fd6318a"}"""
        val updatesInterval = io.github.yhzion.velo.updates.FOREGROUND_CHECK_INTERVAL
        val retryInterval = io.github.yhzion.velo.updates.FOREGROUND_RETRY_INTERVAL
    }
}
