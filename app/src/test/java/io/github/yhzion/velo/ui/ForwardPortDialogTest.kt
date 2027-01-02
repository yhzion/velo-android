package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardPortDialogTest {
    /** What `Core.panePorts` answers for a pane with two python servers, one bound to a wildcard (as its core test holds). */
    private val listed =
        """{"status":"ok","total":2,"ports":[{"port":18765,"address":"127.0.0.1","target":"127.0.0.1","process":"python3"},""" +
            """{"port":18766,"address":"0.0.0.0","target":"127.0.0.1","process":"python3"}],"truncated":false}"""

    /** A session of two tabs' worth of nothing: one tab with two panes in a row and a floating one. */
    private val pane = "block:one"
    private val shown = UiState(
        status = "connected", session = "session:a",
        windows = listOf(WindowInfo("window:w", layout = LayoutNode(dir = "row", first = LayoutNode(block = pane), second = LayoutNode(block = "block:two")),
            floating = listOf(FloatingLayer("block:three")))),
    )

    @Test
    fun theRowsAreTheCoresListEachWithItsProgramUnderThePort() {
        val answer = PortsAnswer.parse(listed)
        assertEquals(listOf(18765, 18766), answer.ports.map { it.port })
        assertEquals(0, answer.more)
        // The address is said only where it is not the remote's own 127.0.0.1; a port with no program says its address alone, or nothing.
        assertEquals("python3", portNote(answer.ports[0]))
        assertEquals("python3 · 0.0.0.0", portNote(answer.ports[1]))
        assertEquals("::1", portNote(ListeningPort(9000, "::1", "::1", "")))
        assertNull(portNote(ListeningPort(8080, "127.0.0.1", "127.0.0.1", "")))
        // A list that holds every port is said of nothing else: the rows speak for it.
        assertNull(portsNote(answer))
    }

    @Test
    fun onePortNumberOfTwoProgramsIsTwoEndpointsEachForwardedToItsOwnBind() {
        val answer = PortsAnswer.parse(
            """{"status":"ok","total":3,"ports":[{"port":8080,"address":"127.0.0.1","target":"127.0.0.1","process":"node"},""" +
                """{"port":8080,"address":"::1","target":"::1","process":"redis-server"},{"port":8081,"address":"::","target":"::1","process":"postgres"}]}""",
        )
        assertEquals(listOf("http://127.0.0.1:8080", "http://[::1]:8080", "http://[::1]:8081"), answer.ports.map { it.link.url })
        // The second line tells the rows apart and names the bind as the server wrote it.
        assertEquals(listOf("node", "redis-server · ::1", "postgres · ::"), answer.ports.map { portNote(it) })
        // The question shows the endpoint it forwards, not `localhost` of that number, which may be the other program's.
        val question = forwardTap(answer.ports[1].link, hidden = false, forwards = emptyList(), remote = "workstation", source = ForwardPortSource.Listener) {}!!
        assertEquals("Forward port 8080?", question.title)
        assertTrue(question.text.startsWith("http://[::1]:8080\n\nA program in this pane listens on this port."))
        // The page opens on the phone's forward, which listens on IPv4.
        assertEquals("http://localhost:41000", answer.ports[1].link.onPhone(41000))
        assertEquals("http://127.0.0.1:41000", answer.ports[0].link.onPhone(41000))
    }

    @Test
    fun aCutListSaysSoAndCountsWhatItLeavesOut() {
        val cut = PortsAnswer.parse("""{"status":"ok","total":53,"ports":[{"port":3000,"address":"127.0.0.1","target":"127.0.0.1","process":"node"}]}""")
        assertEquals(52, cut.more)
        assertEquals("This pane's programs listen on 53 ports. Velo lists the first 1: to forward another, type it.", portsNote(cut))
        assertEquals(PortsPartialText, portsNote(cut.copy(status = "partial", total = 1)))
    }

    @Test
    fun aPaneWithNoListenerSaysSoAndARequestThatFailedSaysWhy() {
        // Nothing is said until the remote answered.
        assertNull(portsNote(null))
        assertEquals(NoListeningPortText, portsNote(PortsAnswer.parse("""{"status":"ok","total":0,"ports":[],"processes":[]}""")))
        assertEquals(PortsUnsupportedText, portsNote(PortsAnswer.parse("""{"status":"unsupported","total":0,"ports":[],"processes":[]}""")))
        // A list that may be missing a port is not called empty.
        assertEquals(PortsPartialText, portsNote(PortsAnswer.parse("""{"status":"partial","total":0,"ports":[]}""")))
        assertEquals("This pane is gone.", portsNote(PortsAnswer.parse("""{"status":"error","code":"not_found","message":"block not found: block:t"}""")))
        assertEquals("This pane is gone.", portsNote(PortsAnswer.parse("""{"status":"error","code":"UnknownBlock"}""")))
        assertEquals("The remote did not answer.", portsNote(PortsAnswer.parse("""{"status":"error","code":"Timeout"}""")))
        assertEquals("The remote is not connected.", portsNote(PortsAnswer.parse("""{"status":"error","code":"NotConnected"}""")))
        assertEquals("This remote's Rex server is too old to list ports.", portsNote(PortsAnswer.parse("""{"status":"error","code":"revision_too_low","message":"needs API revision 15"}""")))
        // An answer the app cannot read is no list either.
        assertEquals("The remote did not answer.", portsNote(PortsAnswer.parse("not json")))
        assertEquals("The remote did not answer.", portsNote(PortsAnswer.parse(null)))
    }

    @Test
    fun eachAnswerNamesItsReadAndAListTheCoreReadAgainIsReadForItsPaneAsTheAppsOwnAnswerIs() {
        // The read an answer is of (#799): none named is 0.
        assertEquals(7, PortsAnswer.parse("""{"status":"ok","total":0,"ports":[],"read":7}""").read)
        assertEquals(0, PortsAnswer.parse(listed).read)
        assertEquals(3, PortsAnswer.parse("""{"status":"error","code":"not_found","message":"gone","read":3}""").read)
        // A list the core read again for a followed pane: its pane, and the list as the app's own answer reads.
        val (block, answer) = portsChanged(
            """{"portsChanged":{"block":"block:t","answer":{"status":"ok","ports":[{"port":8765,"address":"127.0.0.1","target":"127.0.0.1","process":"python3"}],"total":1,"read":2}}}""",
        )!!
        assertEquals("block:t", block)
        assertEquals(2, answer.read)
        assertEquals(listOf(8765), answer.choices.map { it.port })
        assertEquals("python3", answer.choices[0].process)
        // Any other pane report is not one, nor one that names no answer.
        assertNull(portsChanged("""{"target":{"session":"session:a","window":"window:w","block":"block:t"}}"""))
        assertNull(portsChanged("""{"copy":"text"}"""))
        assertNull(portsChanged("""{"portsChanged":{"block":"block:t"}}"""))
    }

    @Test
    fun aTypedPortGoesToTheForwardQuestionOfATappedLink() {
        assertNull(typedPort(""))
        assertNull(typedPort("0"))
        assertNull(typedPort("65536"))
        assertNull(typedPort("abc"))
        assertEquals(8765, typedPort("8765"))
        assertEquals(8765, typedPort(" 8765 "))
        assertEquals(80, typedPort("080"))
        // The whole string, trimmed, has to be the port: nothing typed or pasted is cut to another one.
        assertNull(typedPort("655359"))
        assertNull(typedPort("8a76b5"))
        assertNull(typedPort("+80"))
        assertNull(typedPort("8 000"))
        assertNull(typedPort("99999999999999999999"))

        // A typed port asks the question of a tapped `localhost:8765` link, and says the port was typed.
        var opened = 0
        val question = forwardTap(portLink(typedPort("8765")!!), hidden = false, forwards = emptyList(), remote = "workstation", source = ForwardPortSource.Typed) { opened++ }!!
        assertEquals("Forward port 8765?", question.title)
        assertEquals(
            "http://localhost:8765\n\nYou typed this port. To open it, Velo forwards port 8765 of workstation to this phone. " +
                "While the forward is open, apps on this phone can reach that port of workstation. It stays open while Velo runs, until you stop it in Settings › Remote Hosts. There you can also have it restored automatically.",
            question.text,
        )
        assertEquals("Forward", question.confirm)
        assertEquals(0, opened)
        // The forward of that port exists already: no question, the page opens.
        assertNull(forwardTap(portLink(8765), hidden = false, forwards = listOf(ForwardInfo("block:f", "localhost", 8765, 41000, 0)), remote = "workstation", source = ForwardPortSource.Listener) { opened++ })
        assertEquals(1, opened)
    }

    @Test
    fun aTargetIsCurrentOnlyOnItsOwnLinkSessionAndPane() {
        val target = ForwardTarget(link = 3, session = "session:a", block = pane)
        assertTrue(target.isCurrent(3, shown))
        // A floating pane of the session is shown too.
        assertTrue(ForwardTarget(3, "session:a", "block:three").isCurrent(3, shown))
        // Focus that moved to another pane of the session retargets nothing: the picker keeps its pane.
        assertTrue(target.isCurrent(3, shown.copy(focused = "block:two")))
        // Another link of the remote, also one it came back on.
        assertFalse(target.isCurrent(4, shown))
        assertFalse(target.copy(link = 2).isCurrent(3, shown))
        // The remote is not connected.
        assertFalse(target.isCurrent(3, shown.copy(status = "reconnecting")))
        // The session was removed, or another one is shown.
        assertFalse(target.isCurrent(3, shown.copy(session = null)))
        assertFalse(target.isCurrent(3, shown.copy(session = "session:b")))
        // The pane was closed.
        assertFalse(target.isCurrent(3, shown.copy(windows = listOf(WindowInfo("window:w", layout = LayoutNode(block = "block:two"))))))
    }

    /** The remote as the flow uses it (`HostConnection.urlOpenLink` in the app); [answer] is what its forward gives. */
    private class Remote(override var forwards: List<ForwardInfo> = emptyList(), var answer: ForwardAnswer? = ForwardAnswer("ok", 41000)) : UrlOpenLink {
        val opened = mutableListOf<Pair<String, LoopbackLink>>()
        val answers = mutableListOf<Triple<String, UrlOpenOutcome, String>>()
        val notices = mutableListOf<String>()
        /** The forward that waits for its answer, when [answer] is null. */
        var pending: ((ForwardAnswer) -> Unit)? = null
        /** The panes that run on another host of the server, by the record the server gives of it. */
        val hosts = mutableMapOf<String, String>()

        override fun rexHost(block: String) = hosts[block]
        override fun openRequested(block: String, rexHost: String?, link: LoopbackLink, done: (ForwardAnswer) -> Unit) = openForward(block, link, done)
        override fun openForward(block: String, link: LoopbackLink, done: (ForwardAnswer) -> Unit) {
            opened += block to link
            answer?.let(done) ?: run { pending = done }
        }
        override fun urlOpened(call: String, outcome: UrlOpenOutcome, detail: String) { answers += Triple(call, outcome, detail) }
        override fun notice(text: String) { notices += text }
    }

    /** A flow over [remote], whose question and page go to [onScreen] and [launched]. */
    private class Harness(val remote: Remote = Remote()) {
        var onScreen: LinkQuestion? = null
        val launched = mutableListOf<String>()
        val flow = ForwardPortFlow(remote, { "workstation" }, { onScreen }, { onScreen = it }, { launched += it })
    }

    private val target = ForwardTarget(link = 0, session = "session:a", block = "block:one")

    @Test
    fun aTypedFallbackNeedsConfirmationEvenWhenItsLoopbackForwardAlreadyExists() {
        val h = Harness(Remote(forwards = listOf(ForwardInfo("block:f", "localhost", 8765, 41000, 0))))
        h.flow.choose(target, portLink(8765), typed = true) { true }
        assertEquals("Forward port 8765?", h.onScreen?.title)
        assertTrue(h.remote.opened.isEmpty())
        assertTrue(h.launched.isEmpty())
        h.onScreen!!.open()
        assertEquals(listOf("http://localhost:41000"), h.launched)
    }

    @Test
    fun aChosenPortAsksThenForwardsThroughItsPaneThenOpensThePage() {
        val h = Harness()
        val row = ListeningPort(8765, "127.0.0.2", "127.0.0.2", "python3")
        h.flow.choose(target, row.link, typed = false) { true }
        // The question of a tapped link is on screen, known as this pane's, and nothing is forwarded yet.
        assertEquals("Forward port 8765?", h.onScreen?.title)
        assertSame(h.onScreen, h.flow.asked?.question)
        assertEquals(target, h.flow.asked?.target)
        assertTrue(h.remote.opened.isEmpty())
        h.onScreen!!.open()
        assertEquals(listOf("block:one" to LoopbackLink("http", "127.0.0.2", 8765, "")), h.remote.opened)
        assertEquals(listOf("http://127.0.0.1:41000"), h.launched)
        assertNull(h.flow.asked)
    }

    @Test
    fun aForwardOfTheServersOwnPortDoesNotStandForOneOfThePanesHost() {
        val h = Harness(Remote(forwards = listOf(ForwardInfo("block:f", "127.0.0.1", 8765, 41000, 0))))
        val row = ListeningPort(8765, "127.0.0.1", "127.0.0.1", "python3")
        h.remote.hosts["block:one"] = "host:1"
        h.flow.choose(target, row.link, typed = false) { true }
        // Another machine's port (#1330): the person is asked, and hears whose it is.
        assertEquals("Forward port 8765?", h.onScreen?.title)
        assertTrue(h.onScreen!!.text.contains("Velo forwards port 8765 of another machine of workstation to this phone."))
        assertTrue(h.remote.opened.isEmpty())
        // Its own forward, once there is one, opens the page at once; on a third machine the question still comes.
        h.flow.abandon()
        h.remote.forwards += ForwardInfo("block:g", "127.0.0.1", 8765, 41001, 0, rexHost = "host:1")
        h.flow.choose(target, row.link, typed = false) { true }
        assertNull(h.onScreen)
        assertEquals(listOf("block:one" to row.link), h.remote.opened)
        h.remote.hosts["block:one"] = "host:2"
        h.flow.choose(target, row.link, typed = false) { true }
        assertEquals("Forward port 8765?", h.onScreen?.title)
        assertEquals(1, h.remote.opened.size)
    }

    @Test
    fun nothingIsDoneOnceThePaneItsSessionOrTheLinkWentBeforeTheWorkOnConfirmationAndBeforeThePage() {
        val h = Harness(Remote(answer = null))
        var current = false
        // Before the work: the question is not even asked.
        h.flow.choose(target, portLink(8765), typed = true) { current }
        assertNull(h.onScreen)
        assertTrue(h.remote.opened.isEmpty())
        // On confirmation: the session was removed while the question waited.
        current = true
        h.flow.choose(target, portLink(8765), typed = true) { current }
        val question = h.onScreen!!
        current = false
        question.open()
        assertTrue(h.remote.opened.isEmpty())
        assertNull(h.flow.asked)
        // Before the page: the link dropped after the forward was asked, and its answer comes late.
        current = true
        h.flow.choose(target, portLink(8765), typed = true) { current }
        h.onScreen!!.open()
        assertEquals(1, h.remote.opened.size)
        current = false
        h.remote.pending!!(ForwardAnswer("ok", 41000))
        assertTrue(h.launched.isEmpty())
        assertTrue(h.remote.notices.isEmpty())
    }

    @Test
    fun aForwardThatFailedIsToldAndOneThatExistsOpensThePageWithoutAQuestion() {
        val failed = Harness(Remote(answer = ForwardAnswer(code = "Timeout")))
        failed.flow.choose(target, portLink(8765), typed = false) { true }
        failed.onScreen!!.open()
        assertEquals(listOf("Velo could not forward localhost:8765 (Timeout)."), failed.remote.notices)
        assertTrue(failed.launched.isEmpty())

        val made = Harness(Remote(forwards = listOf(ForwardInfo("block:f", "localhost", 8765, 41000, 0))))
        made.flow.choose(target, portLink(8765), typed = false) { true }
        assertNull(made.onScreen)
        assertEquals(listOf("http://localhost:41000"), made.launched)
    }

    @Test
    fun aQuestionWhoseTargetWentIsTakenAwayAndAnotherQuestionIsLeft() {
        val h = Harness()
        h.flow.choose(target, portLink(8765), typed = true) { true }
        h.flow.abandon()
        assertNull(h.onScreen)
        assertNull(h.flow.asked)
        // A question another put on screen is not this flow's to take.
        h.flow.choose(target, portLink(8765), typed = true) { true }
        val other = LinkQuestion("Another question", "", open = {})
        h.onScreen = other
        h.flow.abandon()
        assertSame(other, h.onScreen)
    }

    @Test
    fun aRexLinkRequestUnderThePickerIsAnsweredBusyAndNoSecondDialogOpens() {
        var picker: ForwardTarget? = null
        val remote = Remote()
        var onScreen: LinkQuestion? = null
        // As the workspace wires it: a question on screen, or the picker that owns the interaction.
        val opens = UrlOpens(question = { linkQuestionOnScreen(onScreen, picker) }, ask = { onScreen = it }, files = RexFileOpener { _, _, _, _ -> })
        val request = UrlOpenRequest("7", "http://localhost:5173/", UrlOpenRequest.Loopback("http", "localhost", 5173), block = "block:one")
        picker = target
        opens.take(remote, request, shown = true, remote = "workstation") { LinkLaunch.Opened }
        // Answered, so its caller does not wait it out; shown nowhere; forwarded nothing.
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Busy, "")), remote.answers)
        assertNull(onScreen)
        assertTrue(remote.opened.isEmpty())
        // With the picker gone the request asks, as before.
        picker = null
        opens.take(remote, request.copy(call = "8"), shown = true, remote = "workstation") { LinkLaunch.Opened }
        assertEquals("Forward port 5173?", onScreen?.title)
        assertEquals(1, remote.answers.size)
    }
}
