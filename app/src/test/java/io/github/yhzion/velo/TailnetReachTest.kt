package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a tailnet reaches, as the sign-in offer on a failed pairing reads it (#794). */
class TailnetReachTest {
    @Test fun theSuffixIsTheOneTheNodeReportedEvenFromASelfHostedControlServer() {
        assertEquals("tailnet.example", parseMagicDnsSuffix("""{"status":{"MagicDNSSuffix":"tailnet.example."}}"""))
        assertEquals("hs.example", parseMagicDnsSuffix("""{"status":{"CurrentTailnet":{"MagicDNSSuffix":"hs.example"}}}"""))
        assertEquals("hs.example", parseMagicDnsSuffix("""{"status":{"BackendState":"NeedsLogin","CurrentTailnet":{"MagicDNSSuffix":"hs.example"}}}"""))
        assertEquals("", parseMagicDnsSuffix("""{"status":{"BackendState":"Starting"}}"""))
        assertEquals("", parseMagicDnsSuffix("{}"))
        assertEquals("", parseMagicDnsSuffix("not json"))
    }

    @Test fun aNameUnderTheTailnetsSuffixIsReached() {
        assertTrue(tailnetReaches("rex.tailnet.example", "tailnet.example", false))
        assertTrue("a trailing dot and letters' case do not matter", tailnetReaches("REX.Tailnet.Example.", "tailnet.example", false))
        assertTrue("a .ts.net name needs no suffix from a status", tailnetReaches("host.tail1234.ts.net", "", false))
        assertFalse("the suffix alone is no host of the tailnet", tailnetReaches("tailnet.example", "tailnet.example", false))
        assertFalse(tailnetReaches("rex.notrex.example", "rex.example", false))
        assertFalse(tailnetReaches("", "", true))
        assertFalse(tailnetReaches(null, "tailnet.example", true))
    }

    @Test fun aSharedAddressIsTheTailnetsOnlyOnAPhoneThatHadOne() {
        assertTrue(tailnetReaches("100.64.0.1", "", true))
        assertTrue(tailnetReaches("100.127.255.255", "", true))
        assertFalse(tailnetReaches("100.63.255.255", "", true))
        assertFalse(tailnetReaches("100.128.0.0", "", true))
        assertFalse(tailnetReaches("100.101.12.7", "", false))
        assertFalse("a shared address is not a name under the suffix either", tailnetReaches("100.101.12.7", "tailnet.example", false))
        assertFalse(tailnetReaches("192.168.1.20", "", true))
        assertFalse(tailnetReaches("100.101.12", "", true))
        assertFalse(tailnetReaches("100.101.12.7.9", "", true))
    }
}
