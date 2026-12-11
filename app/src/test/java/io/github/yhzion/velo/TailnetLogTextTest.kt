package io.github.yhzion.velo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TailnetLogTextTest {
    private val url = "https://login.example/abc123"

    @Test fun logsNeverIncludeTheLoginPage() {
        val text = tailnetLogText(TailnetState.NeedsLogin(url))
        assertFalse(text, text.contains(url))
        assertFalse(text, text.contains("login.example"))
        assertTrue(text, text.contains("NeedsLogin"))
    }

    @Test fun nativeErrorTextDoesNotRevealLoginTokensEither() {
        assertFalse(tailnetLogText(TailnetState.Error("GET $url failed")).contains("abc123"))
    }

    @Test fun otherStatesAreNamed() {
        val others = mapOf(
            TailnetState.Off to "Off",
            TailnetState.Starting to "Starting",
            TailnetState.LoggedOut to "LoggedOut",
            TailnetState.LockedOut("nodekey:abc") to "LockedOut",
            TailnetState.Running("velo", listOf("192.0.2.9")) to "Running",
            TailnetState.Error("the node is stopped") to "Error",
        )
        for ((state, kind) in others) assertTrue(tailnetLogText(state).contains(kind))
    }
}
