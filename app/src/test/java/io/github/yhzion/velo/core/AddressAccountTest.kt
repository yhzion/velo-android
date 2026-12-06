package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An account in an `https` or `http` address (#641), as `Endpoint.parse` in `native/src/net/Endpoint.zig` takes it. */
class AddressAccountTest {

    private val sentence = "Check the account in the server address: use only letters, digits, ., _ and -, and don't start it with -."

    @Test
    fun anAddressTakesTheAccountsTheCoreTakesAndKeepsTheirCase() {
        assertEquals("https://alice@host", usableUrl("https://alice@host"))
        assertEquals("https://Alice-2@host:8443", usableUrl("https://Alice-2@HOST:8443/"))
        assertEquals("http://x_y@10.0.0.2", usableUrl("http://x_y@10.0.0.2:80"))
        assertEquals("https://alice.smith@[2001:db8::1]", usableUrl("alice.smith@[2001:DB8::1]"))
        assertEquals("https://alice@studio.example", usableUrl("alice@studio.example"))
        val longest = "a".repeat(255)
        assertEquals("https://$longest@host", usableUrl("https://$longest@host"))
    }

    @Test
    fun anAccountThatIsNoPasswdStyleNameIsRefusedWithTheCoresSentence() {
        for (raw in listOf("https://-x@host", "https://@host", "http://@host", "https://a%2Bb@host", "https://a+b@host", "https://${"a".repeat(256)}@host")) {
            val check = checkLocator(raw)
            assertNull(raw, check.url)
            assertEquals(raw, LocatorProblem.BadAccount, check.problem)
            assertEquals(raw, sentence, locatorSentence(check))
        }
        // A password is named as before, and so is what is wrong after the account.
        assertEquals(LocatorProblem.Password, checkLocator("https://alice:secret@host").problem)
        assertEquals("Remove the password from the server address.", locatorSentence(checkLocator("https://alice:secret@host")))
        assertEquals(LocatorProblem.NoHost, checkLocator("https://alice@").problem)
        assertEquals(LocatorProblem.Malformed, checkLocator("https://alice@bob@host").problem)
    }

    @Test
    fun anSshLoginKeepsItsOwnRules() {
        assertEquals(LocatorProblem.NoUser, checkLocator("ssh://@host").problem)
        assertEquals(LocatorProblem.Malformed, checkLocator("ssh://-x@host").problem)
        assertEquals(LocatorProblem.Malformed, checkLocator("ssh://a%2Bb@host").problem)
    }

    @Test
    fun twoAccountsOfOneHostAreTwoRemotes() {
        val alice = Remote("remote:a", "alice@host", "https://alice@host")
        val bob = Remote("remote:b", "bob@host", "https://bob@host")
        assertNotEquals(hostKey(alice.url), hostKey(bob.url))
        assertEquals(listOf(alice, bob), remoteRows(listOf(alice), bob, setOf(alice.id)))
        assertNull(remoteWithUrl(listOf(alice), bob.url))
        assertNull(remoteWithUrl(listOf(alice), "https://host"))
        assertNull(remoteWithUrl(listOf(alice), "https://Alice@host"))
        assertEquals(alice, remoteWithUrl(listOf(alice, bob), " HTTPS://alice@HOST/ "))
        // The same machine: one peer of a tailnet sweep.
        assertEquals(remoteHost(alice.url), remoteHost(bob.url))
    }

    @Test
    fun aRemoteSavedWithoutALabelIsNamedAfterItsAccount() {
        assertEquals("alice@studio", remoteLabel("https://alice@studio.example"))
        assertEquals("bob@10.0.0.2", remoteLabel("http://bob@10.0.0.2:7890"))
        assertEquals("studio", remoteLabel("https://studio.example"))
    }
}
