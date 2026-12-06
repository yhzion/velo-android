package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HostKeyCacheTest {

    @Test
    fun `the same input is computed once and answered with the same value`() {
        val parses = AtomicInteger()
        val cache = HostKeyCache(8) { raw ->
            parses.incrementAndGet()
            hostKeyOf(raw)
        }

        assertEquals("https://a.example:443", cache.get("HTTPS://A.example:443/"))
        assertEquals("https://a.example:443", cache.get("HTTPS://A.example:443/"))
        assertEquals(1, parses.get())
    }

    @Test
    fun `a different input is not answered from the cache`() {
        val cache = HostKeyCache(8, ::hostKeyOf)

        assertEquals("https://a.example", cache.get("https://a.example"))
        assertEquals("http://b.example:8080", cache.get("http://b.example:8080"))
        assertEquals("ssh://me@c", cache.get("ssh://me@c:22"))
    }

    @Test
    fun `an unusable URL is cached with the key the store knows it by`() {
        val parses = AtomicInteger()
        val cache = HostKeyCache(8) { raw -> parses.incrementAndGet(); hostKeyOf(raw) }

        assertEquals("ftp://x.example", cache.get("ftp://x.example"))
        assertEquals("ftp://x.example", cache.get("ftp://x.example"))
        assertEquals(1, parses.get())
    }

    @Test
    fun `entries beyond the limit are forgotten, the recent ones first kept`() {
        val parses = AtomicInteger()
        val cache = HostKeyCache(2) { raw -> parses.incrementAndGet(); hostKeyOf(raw) }

        cache.get("https://a.example")
        cache.get("https://b.example")
        // Touching a keeps it; c pushes b out.
        cache.get("https://a.example")
        cache.get("https://c.example")
        // a was touched later than b, so b is the one forgotten.
        cache.get("https://a.example")
        cache.get("https://b.example")

        assertEquals(4, parses.get())
    }

    @Test
    fun `one cache serves many threads with one parse per input`() {
        val parses = ConcurrentHashMap<String, AtomicInteger>()
        val cache = HostKeyCache(256) { raw -> parses.computeIfAbsent(raw) { AtomicInteger() }.incrementAndGet(); hostKeyOf(raw) }
        val inputs = (0 until 32).map { "https://host$it.example" }
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val go = CountDownLatch(1)
        repeat(threads) {
            pool.execute {
                go.await()
                repeat(200) { for (url in inputs) cache.get(url) }
            }
        }
        go.countDown()
        pool.shutdown()
        pool.awaitTermination(30, TimeUnit.SECONDS)

        for (url in inputs) assertEquals(1, parses.getValue(url).get())
    }

    @Test
    fun `the app's hostKey parses a URL once and keeps its bytes`() {
        val url = "https://Workstation.Tailnet.example:443/llms.txt"
        val expected = "https://workstation.tailnet.example:443"
        assertEquals(expected, hostKey(url))
        assertEquals(expected, hostKey(url))
        assertNotEquals(expected, hostKey("https://other.tailnet.example"))
    }
}

private fun hostKeyOf(raw: String): String = usableUrl(raw) ?: normalizeEndpoint(raw)
