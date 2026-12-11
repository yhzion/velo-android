package io.github.yhzion.velo.core

import io.github.yhzion.velo.TailnetState
import org.junit.Assert.*
import org.junit.Test

class DebugInfoTest {
    private val device = ReportDevice("Example phone", "14", 34)

    @Test fun onlyTheDebugReportAddsTheDeviceRevisionAndLastError() {
        val remotes = listOf(ReportRemote("1.0.2-preview.1", 22, FailureReason.Reset), ReportRemote(null, null, null))
        val version = versionInfo("2.28.0-edge.1", 42, remotes)
        val debug = debugInfo("2.28.0-edge.1", 42, remotes, device)
        for (report in listOf(version, debug)) {
            assertEquals("Velo 2.28.0-edge.1 (42)", report.lineSequence().first())
            assertEquals(listOf("Remote 1 · Rex Server: 1.0.2-preview.1", "Remote 2 · Rex Server: unknown"),
                report.lines().filter { it.startsWith("Remote ") })
        }
        for (field in listOf("Device: Example phone", "Android: 14 (API 34)", "Negotiated control API revision: 22",
            "Last error: Connection reset by peer", "Last error: none recorded")) {
            assertFalse(version.contains(field))
            assertTrue(debug.contains(field))
        }
    }

    @Test fun arbitraryVersionsFailureCodesAndMessagesNeverBecomeReportText() {
        for (example in listOf("https://example.invalid", "192.0.2.42", "[2001:db8::42]", "test-account",
            "/example/home", "1.2.3+example-token", "1.2.3\nexample.invalid", "example.invalid")) {
            val remotes = listOf(ReportRemote(example, null, FailureReason.from(example, example)),
                ReportRemote(null, null, FailureReason.from("link_interrupted", example)))
            for (report in listOf(versionInfo("2.0.0", 2, remotes), debugInfo("2.0.0", 2, remotes, device))) {
                assertFalse(report.contains(example))
                assertTrue(report.contains("Remote 1 · Rex Server: unknown"))
            }
        }
    }

    @Test fun onlyMagicDnsDestinationsGetSeparateNonIdentifyingNodeContext() {
        val login = TailnetState.NeedsLogin("https://example.invalid/example-token")
        for (url in listOf("https://100.1.2.3", "https://100.64.1.2", "https://example.ts.net.invalid", "/example.ts.net/socket")) {
            assertNull(nodeAtEnd(url, login, false))
        }
        val url = "ssh://example-user@peer.example.ts.net.:22"
        assertEquals("Needs login", nodeAtEnd(url, login, false))
        val running = TailnetState.Running("example-name", listOf("192.0.2.1"))
        assertNull(nodeAtEnd(url, running, false))
        assertEquals("Paused", nodeAtEnd(url, running, true))
        assertEquals("Error", nodeAtEnd(url, TailnetState.Error("example error at /example/home"), false))
        assertEquals("Locked out", nodeAtEnd(url, TailnetState.LockedOut("nodekey:example-secret"), false))
    }
}
