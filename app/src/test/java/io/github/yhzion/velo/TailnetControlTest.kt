package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TailnetControlTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun acceptsOnlyWebOriginsAndKeepsNonDefaultPorts() {
        assertEquals("", controlOrigin("  "))
        assertEquals("https://hs.example", controlOrigin(" HTTPS://HS.example:443/ "))
        assertEquals("https://hs.example:9443", controlOrigin("https://hs.example:9443/"))
        for (host in listOf("localhost", "127.0.0.1", "[::1]"))
            assertEquals("http://$host:8080", controlOrigin("http://$host:8080"))
        for (value in listOf("hs.example", "//hs.example", "https://", "ftp://hs.example", "https://hs.example:0",
            "https://hs.example:65536", "https://hs.example:", "http://hs.example", "http://localhost.example", "http://10.0.2.2",
            "https://key@hs.example", "https://u:password@hs.example", "https://@hs.example", "https://hs.example/?authkey=key",
            "https://hs.example/#key", "https://hs.example/register/key", "https://hs.example/%2F", "https://hs.example\\@other.test"))
            assertNull(value, controlOrigin(value))
    }

    @Test fun loginUrlIsUnchangedAndNeverOpenedAtASiblingOrDifferentPort() {
        val origin = "https://hs.example:9443"
        fun status(page: String, control: String = origin) = parseTailnetStatus(
            """{"status":{"BackendState":"NeedsLogin","AuthURL":"$page"}}""", controlUrl = control)
        val page = "$origin/register/sample?next=%2F&proof=sample"
        assertEquals(TailnetState.NeedsLogin(page), status(page))
        for (bad in listOf("https://id.hs.example:9443/register/sample", "https://hs.example/register/sample",
            "http://hs.example:9443/register/sample", "https://key@hs.example:9443/register/sample", "intent://hs.example:9443/"))
            assertTrue(status(bad) is TailnetState.Error)
        assertTrue(status("https://login.tailscale.com/a/sample", "") is TailnetState.NeedsLogin)
        assertTrue(status("https://login.tailscale.com.example/a/sample", "") is TailnetState.Error)
    }

    @Test fun changingOriginDiscardsKeysButRestartingAtTheSameOriginKeepsThem() {
        val dir = tmp.newFolder("tailscale")
        val keys = dir.resolve("tailscaled.state")
        keys.writeText("original node") // Unmarked pre-upgrade login.
        prepareTailnetDir(dir, "")
        assertEquals("original node", keys.readText())
        prepareTailnetDir(dir, "https://hs.example")
        assertFalse(keys.exists())
        keys.writeText("new node")
        prepareTailnetDir(dir, "https://hs.example")
        assertEquals("new node", keys.readText())
        prepareTailnetDir(dir, "")
        assertFalse(keys.exists())
    }
}
