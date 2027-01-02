package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalForwardsTest {
    @Test
    fun aLoopbackLinkNamesTheRemotesHostAndPort() {
        val vite = loopbackLink("http://localhost:5173/")!!
        assertEquals("localhost", vite.remoteHost)
        assertEquals(5173, vite.port)
        val python = loopbackLink("http://127.0.0.1:8000/a/b?x=1#top")!!
        assertEquals("127.0.0.1", python.remoteHost)
        assertEquals(8000, python.port)
        assertEquals("::1", loopbackLink("http://[::1]:3000/")!!.remoteHost)
        assertEquals("0.0.0.0", loopbackLink("http://0.0.0.0:8080")!!.remoteHost)
        assertEquals("app.localhost", loopbackLink("http://app.localhost:3000/")!!.remoteHost)
    }

    @Test
    fun aLinkWithoutAPortUsesItsSchemesPort() {
        assertEquals(80, loopbackLink("http://localhost/")!!.port)
        assertEquals(443, loopbackLink("https://localhost/app")!!.port)
    }

    @Test
    fun thePhoneOpensTheLinkAtTheForwardsPortWithTheSamePathQueryAndFragment() {
        assertEquals("http://localhost:5173/", loopbackLink("http://localhost:5173/")!!.onPhone(5173))
        assertEquals("http://localhost:41000/", loopbackLink("http://localhost:5173/")!!.onPhone(41000))
        assertEquals("http://127.0.0.1:8000/a/b?x=1#top", loopbackLink("http://127.0.0.1:8000/a/b?x=1#top")!!.onPhone(8000))
        assertEquals("https://localhost:8443", loopbackLink("https://localhost:8443")!!.onPhone(8443))
        assertEquals("http://app.localhost:3000/", loopbackLink("http://app.localhost:3000/")!!.onPhone(3000))
    }

    @Test
    fun thePhoneListensOn127001Only() {
        // The phone's loopback listener: an IPv6 or any-address link is opened as localhost.
        assertEquals("http://localhost:3000/", loopbackLink("http://[::1]:3000/")!!.onPhone(3000))
        assertEquals("http://localhost:8080", loopbackLink("http://0.0.0.0:8080")!!.onPhone(8080))
        assertEquals("http://127.0.0.1:9000/", loopbackLink("http://127.0.0.2:9000/")!!.onPhone(9000))
    }

    @Test
    fun aLinkToAnotherHostOrSchemeOrABadPortIsNoLoopbackLink() {
        assertNull(loopbackLink("http://example.com:80/"))
        assertNull(loopbackLink("ftp://localhost:21/"))
        assertNull(loopbackLink("http://localhost:0/"))
        assertNull(loopbackLink("http://localhost:99999/"))
        assertNull(loopbackLink("not a url"))
    }

    @Test
    fun aForwardThatCannotBeMadeSaysWhy() {
        val link = loopbackLink("http://localhost:5173/")!!
        assertEquals("This remote's Rex server is too old to forward ports.",
            forwardFailure(ForwardAnswer.parse("""{"status":"error","code":"too_old","message":"This remote's Rex server is too old to forward ports."}"""), link))
        assertEquals("The remote is not connected.", forwardFailure(ForwardAnswer.parse("""{"status":"error","code":"NotConnected"}"""), link))
        assertEquals("Velo could not forward localhost:5173 (Timeout).", forwardFailure(ForwardAnswer.parse("""{"status":"error","code":"Timeout"}"""), link))
        assertEquals("Velo could not forward localhost:5173 (unreadable).", forwardFailure(ForwardAnswer.parse(null), link))
        // A pane of another machine (#1330): the core's own words name no address of it.
        assertEquals("The pane runs on another machine, and Rex could not forward a port from it.", forwardFailure(ForwardAnswer.parse(
            """{"status":"error","code":"OtherHost","message":"The pane runs on another machine, and Rex could not forward a port from it."}"""), link))
        assertNull(forwardFailure(ForwardAnswer.parse("""{"status":"ok","port":5173}"""), link))
        assertEquals(5173, ForwardAnswer.parse("""{"status":"ok","port":5173}""").port)
    }

    /** A forward that relays nothing any more never reads as open, restored or not (#1421). */
    @Test
    fun aForwardThatNoLongerWorksSaysSoWhetherItIsRestoredOrNot() {
        val gone = ForwardInfo("block:f", "localhost", 5173, 41000, gone = true, server = "host-a")
        val said = "Stopped working at 127.0.0.1:41000: the remote closed it. Forward the port again to use it."
        val given = ForwardAnswer(code = "gone", message = "The remote closes it each time.")
        val plain = forwardRows(listOf(gone), "host-a", { emptyList() }) { given }.single()
        assertEquals(said, plain.detail)
        assertFalse(plain.restores)
        assertFalse("there is nothing to try for a forward nobody restores", plain.retry)
        val saved = listOf(SavedForward("localhost", 5173, 41000))
        val kept = forwardRows(listOf(gone), "host-a", { saved }) { given }.single()
        assertEquals(said, kept.detail)
        assertTrue(kept.restores && kept.retry)
        // One being made again, or on no connection, has nothing a tap could try.
        assertFalse(forwardRows(listOf(gone), "host-a", { saved }) { null }.single().retry)
    }

    /** Two forwards a list would name alike are told apart by the phone's port, open or not (#1421). */
    @Test
    fun aKeptForwardHasARowAndANameOfItsOwnBesideOthersOfTheSameAddress() {
        val open = ForwardInfo("block:f", "localhost", 5173, 41000, server = "host-a")
        fun rows(vararg saved: SavedForward) = forwardRows(listOf(open), "host-a", { saved.toList() }) { null }
        // One of another machine is another forward.
        val both = rows(SavedForward("localhost", 5173, 5173, rexHost = "host:b"))
        assertEquals(listOf("localhost:5173", "localhost:5173 on another machine"), both.map { it.label })
        assertEquals(listOf(false, true), both.map { it.restores })
        // So is the same one on another port of the phone: the programs that know that port do not reach this one.
        val moved = rows(SavedForward("localhost", 5173, 5173))
        assertEquals(listOf("localhost:5173 (phone port 41000)", "localhost:5173 (phone port 5173)"), moved.map { it.label })
        assertEquals(listOf(false, true), moved.map { it.restores })
        // Two other machines, neither open.
        val two = forwardRows(emptyList(), "host-a", { listOf(SavedForward("localhost", 3000, 41000, "host:b"), SavedForward("localhost", 3000, 41001, "host:c")) }) { null }
        assertEquals(listOf("localhost:3000 on another machine (phone port 41000)", "localhost:3000 on another machine (phone port 41001)"), two.map { it.label })
        // Of two other machines on one port of the phone, one has it and the other waits for it.
        val other = ForwardInfo("block:g", "localhost", 3000, 3000, rexHost = "host:c", server = "host-a")
        val contested = forwardRows(listOf(other), "host-a", { listOf(SavedForward("localhost", 3000, 3000, "host:b")) }) { null }
        assertEquals(listOf("localhost:3000 on another machine", "localhost:3000 on another machine (not open)"), contested.map { it.label })
    }

    /** A server that does not say what it is can keep none, so its rows offer nothing to keep, also once the address reaches one that does (#1421). */
    @Test
    fun aForwardOfAnUnknownServerOffersNoRestore() {
        val saved = listOf(SavedForward("localhost", 5173, 5173))
        for (server in listOf(null, "host-a")) {
            val row = forwardRows(listOf(ForwardInfo("block:f", "localhost", 5173, 5173)), server, { saved }) { null }.first()
            assertNull(row.saved)
            assertFalse(row.restores)
        }
    }

    /** A forward still open is kept or given up for the server it is of, whatever its remote's address reaches now (#1421). */
    @Test
    fun anOpenForwardIsAMatterOfItsOwnServer() {
        val open = ForwardInfo("block:f", "localhost", 5173, 5173, server = "host-a")
        val saved = SavedForward("localhost", 5173, 5173)
        val rows = forwardRows(listOf(open), "host-b", { if (it == "host-b") listOf(saved) else emptyList() }) { null }
        assertEquals(listOf("host-a" to false, "host-b" to true), rows.map { it.server to it.restores })
        assertEquals(listOf(open, null), rows.map { it.running })
        // No remote reaches its server any more: nothing can be kept for that one.
        val left = forwardRows(listOf(open), "host-b", { if (it == "host-b") listOf(saved) else null }) { null }
        assertEquals(listOf(null, saved), left.map { it.saved })
    }

    @Test
    fun aForwardIsListedByTheRemotesAddressAndThePhonesPort() {
        assertEquals("localhost:5173", ForwardInfo("block:f", "localhost", 5173, 5173, 0).label)
        assertEquals("[::1]:3000", ForwardInfo("block:f", "::1", 3000, 3000, 0).label)
        assertEquals("On this phone at 127.0.0.1:41000", forwardDetail(ForwardInfo("block:f", "localhost", 5173, 41000, 0)))
        assertEquals("On this phone at 127.0.0.1:5173 · 1 connection", forwardDetail(ForwardInfo("block:f", "localhost", 5173, 5173, 1)))
        assertEquals("On this phone at 127.0.0.1:5173 · 3 connections", forwardDetail(ForwardInfo("block:f", "localhost", 5173, 5173, 3)))
    }

    @Test
    fun aForwardOfTheSameAddressIsTheLinksForward() {
        val forwards = listOf(ForwardInfo("block:f", "localhost", 5173, 41000, 0), ForwardInfo("block:g", "::1", 3000, 3000, 0))
        assertTrue(hasForward(forwards, loopbackLink("http://localhost:5173/a")!!))
        assertTrue(hasForward(forwards, loopbackLink("http://[::1]:3000/")!!))
        // Another port, and another name for the loopback: the core makes a forward of its own for each.
        assertFalse(hasForward(forwards, loopbackLink("http://localhost:5174/")!!))
        assertFalse(hasForward(forwards, loopbackLink("http://127.0.0.1:5173/")!!))
        assertFalse(hasForward(emptyList(), loopbackLink("http://localhost:5173/")!!))
    }

    @Test
    fun onePortOfTwoMachinesHasTwoNamesAndNoneShowsTheServersRecordOfAMachine() {
        val here = ForwardInfo("block:f", "localhost", 3000, 3000)
        val there = ForwardInfo("block:g", "localhost", 3000, 41000, rexHost = "host:0199abcd")
        val further = ForwardInfo("block:h", "localhost", 3000, 41001, rexHost = "host:6f1c1d4e")
        fun names(vararg forwards: ForwardInfo) = forwards.map { forwardLabel(it, forwards.toList()) }
        assertEquals(listOf("localhost:3000", "localhost:3000 on another machine"), names(here, there))
        // Two other machines would read the same, so the phone's port tells them apart.
        assertEquals(listOf("localhost:3000", "localhost:3000 on another machine (phone port 41000)", "localhost:3000 on another machine (phone port 41001)"),
            names(here, there, further))
        // A forward of the server's own machine reads as it did, also beside a sign-in's of the same port.
        assertEquals(listOf("localhost:3000", "localhost:3000"), names(here, ForwardInfo("block:s", "localhost", 3000, 3000, callbackHost = "::1")))
        assertEquals("[::1]:3000 on another machine", ForwardInfo("block:g", "::1", 3000, 41000, rexHost = "host:0199abcd").label)
    }

    @Test
    fun aForwardOfTheSameAddressOnAnotherMachineIsNotTheLinks() {
        val link = loopbackLink("http://localhost:5173/")!!
        val here = ForwardInfo("block:f", "localhost", 5173, 41000, 0)
        val there = ForwardInfo("block:g", "localhost", 5173, 41001, 0, rexHost = "host:1")
        assertTrue(hasForward(listOf(here, there), link))
        assertTrue(hasForward(listOf(here, there), link, rexHost = "host:1"))
        assertFalse(hasForward(listOf(there), link))
        assertFalse(hasForward(listOf(here), link, rexHost = "host:1"))
        assertFalse(hasForward(listOf(there), link, rexHost = "host:2"))
        // A sign-in's forward is none a tap uses, on that machine as on the server's own.
        assertFalse(hasForward(listOf(there.copy(callbackHost = "127.0.0.1")), link, rexHost = "host:1"))
        // Without a forward of its own machine the tap asks, and says whose port it opens.
        var opened = 0
        val question = forwardTap(link, hidden = false, forwards = listOf(here), remote = "workstation", rexHost = "host:1") { opened++ }!!
        assertEquals(
            "http://localhost:5173/\n\nA program in the terminal printed this link. To open it, Velo forwards port 5173 of another machine of workstation to this phone. " +
                "While the forward is open, apps on this phone can reach that port of that machine. It ends when you stop it in Settings › Remote Hosts, or when Velo ends.",
            question.text,
        )
        assertEquals(0, opened)
        // A link the terminal did not show gets that question too, not the one for a forward that is open.
        assertEquals("Forward port 5173?", forwardTap(link, hidden = true, forwards = listOf(here), remote = "workstation", rexHost = "host:1") { opened++ }!!.title)
        assertEquals("Open http link?", forwardTap(link, hidden = true, forwards = listOf(there), remote = "workstation", rexHost = "host:1") { opened++ }!!.title)
        assertEquals(0, opened)
        assertNull(forwardTap(link, hidden = false, forwards = listOf(there), remote = "workstation", rexHost = "host:1") { opened++ })
        assertEquals(1, opened)
        // Who asked for the link stays the remote's name.
        assertTrue(forwardTap(link, hidden = false, forwards = emptyList(), remote = "workstation", asked = true, rexHost = "host:1") {}!!.text
            .contains("Rex on workstation asked Velo to open this link. To open it, Velo forwards port 5173 of another machine of workstation to this phone."))
    }

    @Test
    fun theForwardQuestionNamesTheRemoteAndThePortAndShowsTheLink() {
        val link = loopbackLink("http://localhost:5173/app?x=1")!!
        assertEquals("http://localhost:5173/app?x=1", link.url)
        assertEquals("Forward port 5173?", forwardQuestionTitle(link))
        assertEquals(
            "http://localhost:5173/app?x=1\n\nA program in the terminal printed this link. To open it, Velo forwards port 5173 of workstation to this phone. " +
                "While the forward is open, apps on this phone can reach that port of workstation. It ends when you stop it in Settings › Remote Hosts, or when Velo ends.",
            forwardQuestionText(link, "workstation"),
        )
        val long = loopbackLink("http://localhost:5173/" + "a".repeat(500))!!
        assertEquals(long.url.take(LINK_QUESTION_CHARS) + "…", forwardQuestionText(long, "workstation").substringBefore("\n"))
    }

    @Test
    fun aTapOnALoopbackLinkAsksBeforeItMakesANewForward() {
        val link = loopbackLink("http://localhost:5173/")!!
        var forwarded = 0
        val question = forwardTap(link, hidden = false, forwards = emptyList(), remote = "workstation") { forwarded++ }!!
        assertEquals("Forward port 5173?", question.title)
        assertEquals(forwardQuestionText(link, "workstation"), question.text)
        assertEquals("Forward", question.confirm)
        // Declined, the question goes and nothing was forwarded.
        assertEquals(0, forwarded)
        question.open()
        assertEquals(1, forwarded)
    }

    @Test
    fun theQuestionOfALinkARexUserAskedForSaysSoAndHearsItDeclined() {
        val link = loopbackLink("http://localhost:5173/")!!
        var forwarded = 0
        var declined = 0
        val question = forwardTap(link, hidden = false, forwards = emptyList(), remote = "workstation", asked = true, declined = { declined++ }) { forwarded++ }!!
        assertEquals("Forward port 5173?", question.title)
        assertEquals(
            "http://localhost:5173/\n\nRex on workstation asked Velo to open this link. To open it, Velo forwards port 5173 of workstation to this phone. " +
                "While the forward is open, apps on this phone can reach that port of workstation. It ends when you stop it in Settings › Remote Hosts, or when Velo ends.",
            question.text,
        )
        question.dismissed()
        assertEquals(1, declined)
        assertEquals(0, forwarded)
        // A tap's question hears nothing when it is dismissed.
        forwardTap(link, hidden = false, forwards = emptyList(), remote = "workstation") { forwarded++ }!!.dismissed()
        assertEquals(1, declined)
    }

    @Test
    fun aTapOnALinkWhoseForwardExistsOpensItWithoutAQuestion() {
        val link = loopbackLink("http://localhost:5173/")!!
        var opened = 0
        assertNull(forwardTap(link, hidden = false, forwards = listOf(ForwardInfo("block:f", "localhost", 5173, 5173, 0)), remote = "workstation") { opened++ })
        assertEquals(1, opened)
    }

    @Test
    fun aHiddenLoopbackLinkGetsOneQuestionThatShowsItsTarget() {
        val link = loopbackLink("http://localhost:5173/admin")!!
        var opened = 0
        // No forward yet: the forward question shows the link.
        val forward = forwardTap(link, hidden = true, forwards = emptyList(), remote = "workstation") { opened++ }!!
        assertEquals("Forward port 5173?", forward.title)
        assertTrue(forward.text.startsWith("http://localhost:5173/admin\n"))
        // Its forward exists: the question of a hidden web link.
        val shown = forwardTap(link, hidden = true, forwards = listOf(ForwardInfo("block:f", "localhost", 5173, 5173, 0)), remote = "workstation") { opened++ }!!
        assertEquals("Open http link?", shown.title)
        assertEquals(hiddenLinkText(LinkTap.Open("http://localhost:5173/admin")), shown.text)
        assertEquals("Open", shown.confirm)
        assertEquals(0, opened)
        shown.open()
        assertEquals(1, opened)
    }

    @Test
    fun aPortAListensOnGoesThroughTheForwardQuestionAsATappedLinkDoes() {
        val link = portLink(8765)
        // The link a tap on `localhost:8765` would make, opened at the root of the port on the phone's forward.
        assertEquals("http://localhost:8765", link.url)
        assertEquals("localhost", link.remoteHost)
        assertEquals("http://localhost:41000", link.onPhone(41000))
        var forwarded = 0
        val question = forwardTap(link, hidden = false, forwards = emptyList(), remote = "workstation", source = ForwardPortSource.Listener) { forwarded++ }!!
        assertEquals("Forward port 8765?", question.title)
        assertEquals(
            "http://localhost:8765\n\nA program in this pane listens on this port. To open it, Velo forwards port 8765 of workstation to this phone. " +
                "While the forward is open, apps on this phone can reach that port of workstation. It ends when you stop it in Settings › Remote Hosts, or when Velo ends.",
            question.text,
        )
        assertEquals("Forward", question.confirm)
        assertEquals(0, forwarded)
        question.open()
        assertEquals(1, forwarded)
    }

    @Test
    fun forwardPortNeedsAServerOfTheRevisionThatHasTunnels() {
        assertTrue(UiState(status = "connected", controlApiRevision = 14).canForwardPorts())
        assertTrue(UiState(status = "connected", controlApiRevision = 22).canForwardPorts())
        // A server before revision 14 has no tunnel blocks, and a remote that is not connected names no revision.
        assertFalse(UiState(status = "connected", controlApiRevision = 13).canForwardPorts())
        assertFalse(UiState(status = "connected").canForwardPorts())
    }
}
