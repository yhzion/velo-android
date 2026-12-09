package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The links Rex users ask the phone to open (`client.url.open`, #546), once the core's rules let a request through
 * (`rex/UrlOpen.zig`, tested with `zig build test`): a web link opens at once, a link to the remote's loopback
 * goes through the forward question a tap on one gets, and a file of the remote or a mail link asks first (#791),
 * the file through the same download as a tap. These check what the workspace does with the person's answer
 * and what it tells the core: allow, decline, the remote going away, and the workspace leaving the screen.
 */
class UrlOpensTest {
    /** A remote that records what [UrlOpens] asks of it; [answer] is what its forward gives. */
    private class Link(override var forwards: List<ForwardInfo> = emptyList(), var answer: ForwardAnswer? = ForwardAnswer("ok", 5173)) : UrlOpenLink {
        val forwarded = mutableListOf<Pair<String, LoopbackLink>>()
        val answers = mutableListOf<Triple<String, UrlOpenOutcome, String>>()
        val notices = mutableListOf<String>()
        /** The forward that waits for its answer, when [answer] is null. */
        var pending: ((ForwardAnswer) -> Unit)? = null

        override fun openForward(block: String, link: LoopbackLink, done: (ForwardAnswer) -> Unit) {
            forwarded += block to link
            answer?.let(done) ?: run { pending = done }
        }
        override fun urlOpened(call: String, outcome: UrlOpenOutcome, detail: String) { answers += Triple(call, outcome, detail) }
        override fun notice(text: String) { notices += text }
    }

    /** The workspace's opener of files: what it was asked to download, and the way to say how that ended. */
    private class Opener : RexFileOpener {
        val opened = mutableListOf<Triple<String, String, String>>()
        var done: ((FileOpen) -> Unit)? = null

        override fun open(block: String, path: String, why: String, done: (FileOpen) -> Unit) {
            opened += Triple(block, path, why)
            this.done = done
        }
    }

    private var question: LinkQuestion? = null
    private var fileDialog = false
    private val opener = Opener()
    private val opens = UrlOpens(question = { question }, ask = { question = it }, files = opener, fileDialog = { fileDialog })
    private val launched = mutableListOf<String>()
    private var launch = LinkLaunch.Opened
    private val browser: (String) -> LinkLaunch = { uri -> launched += uri; launch }

    private val local = UrlOpenRequest(
        "7", "http://localhost:5173/cb?code=1", UrlOpenRequest.Loopback("http", "localhost", 5173, "/cb?code=1"), block = "block:t",
    )

    /** A file of the remote, as the core hands it on: the path decoded, and the pane the download goes through. */
    private val notes = UrlOpenRequest("7", "file:///home/u/my%20notes.pdf", block = "block:t", file = UrlOpenRequest.RemoteFile("/home/u/my notes.pdf"))

    private val mail = UrlOpenRequest("8", "mailto:a@b.c?subject=hi", mail = true)

    @Test
    fun readsWhatTheCoreHandsOn() {
        assertEquals(UrlOpenRequest("1", "https://example.com/a"), UrlOpenRequest.parse("""{"call":"1","url":"https://example.com/a"}"""))
        assertNull(UrlOpenRequest.parse("""{"call":"1","url":"https://example.com/a"}""")!!.link)
        val request = UrlOpenRequest.parse(
            """{"call":"8","url":"HTTP://LocalHost:5173/x?y#z","loopback":{"scheme":"http","host":"localhost","port":5173,"rest":"/x?y#z"},"block":"block:a"}""",
        )!!
        assertEquals(LoopbackLink("http", "localhost", 5173, "/x?y#z"), request.link)
        assertEquals("block:a", request.block)
        // The parts are the core's: the link is not read again here.
        assertEquals(loopbackLink("http://localhost:5173/x?y#z"), request.link)
        // A file of the remote (#791): its path as the core decoded it, with the pane of its download.
        assertEquals(notes, UrlOpenRequest.parse("""{"call":"7","url":"file:///home/u/my%20notes.pdf","file":{"path":"/home/u/my notes.pdf"},"block":"block:t"}"""))
        assertNull(notes.link)
        assertEquals(mail, UrlOpenRequest.parse("""{"call":"8","url":"mailto:a@b.c?subject=hi","mail":true}"""))
        assertNull(UrlOpenRequest.parse(null))
        assertNull(UrlOpenRequest.parse("{"))
        assertNull(UrlOpenRequest.parse("""{"url":"https://example.com/"}"""))
    }

    @Test
    fun theOutcomesAreTheNamesTheCoresRulesKnow() {
        assertEquals(
            listOf("opened", "declined", "away", "busy", "off", "no_app", "blocked", "forward_failed", "download_failed", "no_file"),
            UrlOpenOutcome.entries.map { it.wire },
        )
        assertEquals(UrlOpenOutcome.Opened, LinkLaunch.Opened.outcome())
        assertEquals(UrlOpenOutcome.NoApp, LinkLaunch.NoApp.outcome())
        assertEquals(UrlOpenOutcome.Blocked, LinkLaunch.Refused.outcome())
    }

    @Test
    fun theAppLooksAtTheSwitchOnceMoreBeforeAnyScreenTakesARequest() {
        // The core lets nothing through with the switch off; a request that came all the same opens nothing.
        assertEquals(UrlOpenOutcome.Off, urlOpenStop(enabled = false, onScreen = true))
        assertEquals(UrlOpenOutcome.Off, urlOpenStop(enabled = false, onScreen = false))
        assertEquals(UrlOpenOutcome.Away, urlOpenStop(enabled = true, onScreen = false))
        assertNull(urlOpenStop(enabled = true, onScreen = true))
    }

    @Test
    fun aHandoffThatCannotBeReadIsNotARequest() {
        // The listener tells the core so (`CoreListener.onUrlOpen` returns false), and the core answers the caller.
        assertNull(UrlOpenRequest.parse(""))
        assertNull(UrlOpenRequest.parse("""{"call":7,"url":["https://example.com/"]}"""))
        assertNull(UrlOpenRequest.parse("""{"call":"1","url":"http://localhost:1/","loopback":{"scheme":"http"}}"""))
        // A file whose path the handoff does not give is no request either.
        assertNull(UrlOpenRequest.parse("""{"call":"11","url":"file:///x","file":"/x"}"""))
        assertNull(UrlOpenRequest.parse("""{"call":"12","url":"file:///x","file":{"paths":"/x"}}"""))
    }

    @Test
    fun aWebLinkOpensAtOnceAndAnswers() {
        val conn = Link()
        opens.take(conn, UrlOpenRequest("1", "https://example.com/a?b=1"), shown = true, remote = "workstation", browser)
        assertEquals(listOf("https://example.com/a?b=1"), launched)
        assertEquals(listOf(Triple("1", UrlOpenOutcome.Opened, "")), conn.answers)
        assertNull(question)
        assertTrue(conn.forwarded.isEmpty())
    }

    @Test
    fun aWebLinkOpensForARemoteThatIsNotOnScreenToo() {
        val conn = Link()
        opens.take(conn, UrlOpenRequest("1", "https://example.com/"), shown = false, remote = "workstation", browser)
        assertEquals(listOf("https://example.com/"), launched)
        assertEquals(UrlOpenOutcome.Opened, conn.answers.single().second)
    }

    @Test
    fun aWebLinkThePhoneDoesNotOpenAnswersWhy() {
        val conn = Link()
        launch = LinkLaunch.NoApp
        opens.take(conn, UrlOpenRequest("1", "https://example.com/"), shown = true, remote = "workstation", browser)
        launch = LinkLaunch.Refused
        opens.take(conn, UrlOpenRequest("2", "https://example.com/"), shown = true, remote = "workstation", browser)
        assertEquals(listOf(Triple("1", UrlOpenOutcome.NoApp, ""), Triple("2", UrlOpenOutcome.Blocked, "")), conn.answers)
    }

    @Test
    fun aLocalhostLinkAsksBeforeItForwardsAndAllowedItOpensOnThePhone() {
        val conn = Link(answer = ForwardAnswer("ok", 41000))
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        val asked = question!!
        assertEquals("Forward port 5173?", asked.title)
        assertEquals("Forward", asked.confirm)
        assertEquals(forwardQuestionText(local.link!!, "workstation", asked = true), asked.text)
        assertTrue(asked.text.contains("Rex on workstation asked Velo to open this link."))
        // Nothing is forwarded, opened or answered until the person answers.
        assertTrue(conn.forwarded.isEmpty())
        assertTrue(launched.isEmpty())
        assertTrue(conn.answers.isEmpty())

        // Forward: through the pane the core named, then the phone's end of the forward opens.
        question = null
        asked.open()
        assertEquals(listOf("block:t" to local.link!!), conn.forwarded)
        assertEquals(listOf("http://localhost:41000/cb?code=1"), launched)
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Opened, "")), conn.answers)
        assertTrue(conn.notices.isEmpty())
    }

    @Test
    fun declinedNothingIsForwardedAndTheRequestHearsIt() {
        val conn = Link()
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        val asked = question!!
        question = null
        asked.dismissed()
        assertTrue(conn.forwarded.isEmpty())
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Declined, "")), conn.answers)
        // The request is over: the remote going away later takes no question off the screen.
        val other = LinkQuestion("Open ssh link?", "ssh://me@host") {}
        question = other
        opens.linkLost(conn)
        assertSame(other, question)
    }

    @Test
    fun theRemoteGoingAwayTakesTheQuestionAndNothingIsForwardedOrAnswered() {
        val conn = Link()
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        assertNotNull(question)
        opens.linkLost(conn)
        assertNull(question)
        assertTrue(conn.forwarded.isEmpty())
        assertTrue(launched.isEmpty())
        // The server answered the asking client itself when the link dropped.
        assertTrue(conn.answers.isEmpty())
    }

    @Test
    fun theWorkspaceLeavingTheScreenTakesTheQuestionAndAnswersTheRequest() {
        val conn = Link()
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        assertNotNull(question)
        // The phone turned to another remote: nobody can answer the question now, and the remote is still there.
        opens.left()
        assertNull(question)
        assertTrue(conn.forwarded.isEmpty())
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Away, "")), conn.answers)
        // One answer for the request.
        opens.left()
        opens.linkLost(conn)
        assertEquals(1, conn.answers.size)
    }

    @Test
    fun leavingTheScreenAnswersOnlyARequestThatStillWaits() {
        val conn = Link(answer = null)
        // No request at all, and a question the person raised with a tap.
        opens.left()
        val tapped = LinkQuestion("Open ssh link?", "ssh://me@host") {}
        question = tapped
        opens.left()
        assertSame(tapped, question)
        // A request the person declined.
        question = null
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        question!!.also { question = null }.dismissed()
        opens.left()
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Declined, "")), conn.answers)
        // A request whose Forward the person took: the forward's own answer says how it ended.
        opens.take(conn, local.copy(call = "8"), shown = true, remote = "workstation", browser)
        question!!.also { question = null }.open()
        opens.left()
        assertEquals(1, conn.answers.size)
        conn.pending!!(ForwardAnswer("ok", 41000))
        assertEquals(Triple("8", UrlOpenOutcome.Opened, ""), conn.answers.last())
    }

    @Test
    fun aRequestWhoseRemoteLostItsLinkIsNotAnsweredWhenTheWorkspaceLeaves() {
        val conn = Link()
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        // The server answered for the remote already.
        opens.linkLost(conn)
        opens.left()
        assertTrue(conn.answers.isEmpty())
    }

    @Test
    fun anotherRemoteGoingAwayLeavesTheQuestion() {
        val conn = Link()
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        val asked = question
        opens.linkLost(Link())
        assertSame(asked, question)
    }

    @Test
    fun theRemoteGoingAwayAfterForwardWasTakenAnswersWhyNothingOpened() {
        // The person took Forward as the link dropped: the core makes no forward.
        val conn = Link(answer = ForwardAnswer(code = "NotConnected"))
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        val asked = question!!
        question = null
        asked.open()
        assertTrue(launched.isEmpty())
        assertEquals(listOf("The remote is not connected."), conn.notices)
        assertEquals(listOf(Triple("7", UrlOpenOutcome.ForwardFailed, "The remote is not connected.")), conn.answers)
    }

    @Test
    fun aForwardThatFailsAnswersWithTheCoresWords() {
        val conn = Link(answer = ForwardAnswer("error", code = "listen_failed", message = "Velo could not listen on a port of this phone."))
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        question!!.open()
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.ForwardFailed, "Velo could not listen on a port of this phone.")), conn.answers)
        assertEquals(listOf("Velo could not listen on a port of this phone."), conn.notices)
    }

    @Test
    fun aForwardThatExistsOpensWithoutAQuestion() {
        val conn = Link(forwards = listOf(ForwardInfo("block:f", "localhost", 5173, 5173, 0)), answer = ForwardAnswer("ok", 5173))
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        assertNull(question)
        assertEquals(listOf("block:t" to local.link!!), conn.forwarded)
        assertEquals(listOf("http://localhost:5173/cb?code=1"), launched)
        assertEquals(UrlOpenOutcome.Opened, conn.answers.single().second)
    }

    @Test
    fun aLocalhostLinkOfARemoteThatIsNotOnScreenIsNotForwarded() {
        val conn = Link()
        opens.take(conn, local, shown = false, remote = "workstation", browser)
        assertNull(question)
        assertTrue(conn.forwarded.isEmpty())
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Away, "")), conn.answers)
    }

    @Test
    fun aQuestionOnScreenIsNotReplaced() {
        // The person tapped a link in the terminal, and its question waits.
        val tapped = LinkQuestion("Open ssh link?", "ssh://me@host") {}
        question = tapped
        val conn = Link()
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        assertSame(tapped, question)
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Busy, "")), conn.answers)

        // Nor is the question of an earlier request, whose caller gave up waiting.
        question = null
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        val first = question
        opens.take(conn, local.copy(call = "8", url = "http://localhost:22/", loopback = UrlOpenRequest.Loopback("http", "localhost", 22)), shown = true, remote = "workstation", browser)
        assertSame(first, question)
        assertEquals(Triple("8", UrlOpenOutcome.Busy, ""), conn.answers.last())
        // A web link still opens: it takes no question.
        opens.take(conn, UrlOpenRequest("9", "https://example.com/"), shown = true, remote = "workstation", browser)
        assertEquals(listOf("https://example.com/"), launched)
        assertSame(first, question)
    }

    @Test
    fun theForwardsAnswerMayComeAfterTheQuestionIsGone() {
        val conn = Link(answer = null)
        opens.take(conn, local, shown = true, remote = "workstation", browser)
        val asked = question!!
        question = null
        asked.open()
        assertTrue(conn.answers.isEmpty())
        // The remote going away now takes nothing: the forward's own answer says what happened.
        opens.linkLost(conn)
        conn.pending!!(ForwardAnswer(code = "NotConnected"))
        assertEquals(listOf(Triple("7", UrlOpenOutcome.ForwardFailed, "The remote is not connected.")), conn.answers)
    }

    @Test
    fun aFileLinkAsksFirstAndOpenRunsTheDownloadATapRunsThenItsAnswerAnswersTheRequest() {
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        val asked = question!!
        assertEquals("Open file?", asked.title)
        assertEquals("Open", asked.confirm)
        assertEquals(
            "/home/u/my notes.pdf\n\nRex on workstation asked Velo to open this file. Velo downloads it from workstation and opens it on this phone.",
            asked.text,
        )
        // Nothing is downloaded, launched or answered until the person answers.
        assertTrue(opener.opened.isEmpty())
        assertTrue(launched.isEmpty())
        assertTrue(conn.answers.isEmpty())

        // Open: the same download as a tap on the link runs, through the pane the core named, with the decoded path.
        question = null
        asked.open()
        assertEquals(listOf(Triple("block:t", "/home/u/my notes.pdf", "Rex on workstation asked Velo to open this file.")), opener.opened)
        // The file is no link the phone opens itself.
        assertTrue(launched.isEmpty())
        // The server waits until the copy opened in its app.
        assertTrue(conn.answers.isEmpty())
        opener.done!!(FileOpen.Launched(LinkLaunch.Opened))
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Opened, "")), conn.answers)
    }

    @Test
    fun aFileLinkDeclinedDownloadsNothingAndTheRequestHearsRefused() {
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        val asked = question!!
        question = null
        asked.dismissed()
        assertTrue(opener.opened.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Declined, "")), conn.answers)
        // The request is over: the remote going away later takes no question off the screen.
        val other = LinkQuestion("Open ssh link?", "ssh://me@host") {}
        question = other
        opens.linkLost(conn)
        assertSame(other, question)
    }

    @Test
    fun aFileThatDidNotOpenAnswersTheServerWithWhy() {
        // Each way the download can end, once the person took Open.
        val ends = listOf(
            FileOpen.Launched(LinkLaunch.NoApp) to UrlOpenOutcome.NoApp,
            FileOpen.Launched(LinkLaunch.Refused) to UrlOpenOutcome.Blocked,
            FileOpen.NoFile to UrlOpenOutcome.NoFile,
            FileOpen.Declined to UrlOpenOutcome.Declined,
            FileOpen.Replaced to UrlOpenOutcome.Busy,
        )
        for ((ended, outcome) in ends) {
            val conn = Link()
            opens.take(conn, notes, shown = true, remote = "workstation", browser)
            question!!.also { question = null }.open()
            opener.done!!(ended)
            assertEquals(listOf(Triple("7", outcome, "")), conn.answers)
        }
        // A download that failed: the notice's words go to the asking client, as a forward failure's do.
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        question!!.also { question = null }.open()
        opener.done!!(FileOpen.Failed("Could not open the file: the remote did not answer."))
        assertEquals(listOf(Triple("7", UrlOpenOutcome.DownloadFailed, "Could not open the file: the remote did not answer.")), conn.answers)
    }

    @Test
    fun aMailLinkAsksFirstAndOpenOpensItAsATapDoes() {
        val conn = Link()
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        val asked = question!!
        assertEquals("Open mail link?", asked.title)
        assertEquals("Open", asked.confirm)
        assertEquals("mailto:a@b.c?subject=hi\n\nRex on workstation asked Velo to open this link. It opens another app on this phone.", asked.text)
        // Nothing is opened or answered until the person answers.
        assertTrue(launched.isEmpty())
        assertTrue(conn.answers.isEmpty())
        assertTrue(opener.opened.isEmpty())

        // Open: the link as written goes to the phone's mail app.
        question = null
        asked.open()
        assertEquals(listOf("mailto:a@b.c?subject=hi"), launched)
        assertEquals(listOf(Triple("8", UrlOpenOutcome.Opened, "")), conn.answers)

        // A phone with no mail app, and one that refuses.
        launch = LinkLaunch.NoApp
        opens.take(conn, mail.copy(call = "9", url = "mailto:c@d.e"), shown = true, remote = "workstation", browser)
        question!!.also { question = null }.open()
        launch = LinkLaunch.Refused
        opens.take(conn, mail.copy(call = "10", url = "MAILTO:c@d.e"), shown = true, remote = "workstation", browser)
        question!!.also { question = null }.open()
        assertEquals(listOf("mailto:a@b.c?subject=hi", "mailto:c@d.e", "MAILTO:c@d.e"), launched)
        assertEquals(
            listOf(Triple("9", UrlOpenOutcome.NoApp, ""), Triple("10", UrlOpenOutcome.Blocked, "")),
            conn.answers.drop(1),
        )
    }

    @Test
    fun aMailLinkDeclinedOpensNothingAndTheRequestHearsRefused() {
        val conn = Link()
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        val asked = question!!
        question = null
        asked.dismissed()
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("8", UrlOpenOutcome.Declined, "")), conn.answers)
    }

    @Test
    fun aFileLinkOrAMailLinkOfARemoteThatIsNotOnScreenIsAskedNowhere() {
        val conn = Link()
        opens.take(conn, notes, shown = false, remote = "workstation", browser)
        opens.take(conn, mail, shown = false, remote = "workstation", browser)
        assertNull(question)
        assertTrue(opener.opened.isEmpty())
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Away, ""), Triple("8", UrlOpenOutcome.Away, "")), conn.answers)
    }

    @Test
    fun aFileLinkOrAMailLinkIsNotAskedOverAnotherQuestion() {
        // The person tapped a link in the terminal, and its question waits.
        val tapped = LinkQuestion("Open ssh link?", "ssh://me@host") {}
        question = tapped
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        assertSame(tapped, question)
        assertTrue(opener.opened.isEmpty())
        assertTrue(launched.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Busy, ""), Triple("8", UrlOpenOutcome.Busy, "")), conn.answers)

        // Nor over the question of an earlier request, whichever kind it is.
        question = null
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        val first = question
        opens.take(conn, notes.copy(call = "9"), shown = true, remote = "workstation", browser)
        assertSame(first, question)
        assertEquals(Triple("9", UrlOpenOutcome.Busy, ""), conn.answers.last())
        // A web link still opens: it takes no question.
        opens.take(conn, UrlOpenRequest("10", "https://example.com/"), shown = true, remote = "workstation", browser)
        assertEquals(listOf("https://example.com/"), launched)
        assertSame(first, question)
    }

    @Test
    fun aRequestIsNotAskedOverAFileDialogEither() {
        // The question before an app package (#791) waits, as does a download's dialog: each is a question the
        // person may be about to answer, and a link's is never put over it (the review of round 1 of #811).
        val conn = Link()
        fileDialog = true
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        opens.take(conn, local.copy(call = "9"), shown = true, remote = "workstation", browser)
        assertNull(question)
        assertTrue(opener.opened.isEmpty())
        assertTrue(launched.isEmpty())
        assertTrue(conn.forwarded.isEmpty())
        assertEquals(
            listOf(Triple("8", UrlOpenOutcome.Busy, ""), Triple("7", UrlOpenOutcome.Busy, ""), Triple("9", UrlOpenOutcome.Busy, "")),
            conn.answers,
        )
        // A web link takes no question, so it still opens.
        opens.take(conn, UrlOpenRequest("10", "https://example.com/"), shown = true, remote = "workstation", browser)
        assertEquals(listOf("https://example.com/"), launched)
        // With the dialog gone the request asks, as before.
        fileDialog = false
        opens.take(conn, mail.copy(call = "11"), shown = true, remote = "workstation", browser)
        assertEquals("Open mail link?", question?.title)
    }

    @Test
    fun theWorkspaceLeavingTakesTheQuestionOfAFileOrAMailLinkAndAnswersAway() {
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        assertNotNull(question)
        // The phone turned to another remote: nobody can answer the question now, and the remote is still there.
        opens.left()
        assertNull(question)
        assertTrue(opener.opened.isEmpty())
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Away, "")), conn.answers)
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        opens.left()
        assertNull(question)
        assertTrue(launched.isEmpty())
        assertEquals(Triple("8", UrlOpenOutcome.Away, ""), conn.answers.last())
    }

    @Test
    fun theRemoteGoingAwayTakesTheQuestionOfAFileOrAMailLinkAndNothingIsAnswered() {
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        assertNotNull(question)
        opens.linkLost(conn)
        assertNull(question)
        assertTrue(opener.opened.isEmpty())
        opens.take(conn, mail, shown = true, remote = "workstation", browser)
        opens.linkLost(conn)
        assertNull(question)
        assertTrue(launched.isEmpty())
        // The server answered the asking client itself when the link dropped.
        assertTrue(conn.answers.isEmpty())
    }

    @Test
    fun afterOpenWasTakenTheDownloadsOwnAnswerEndsAFileRequestHoweverTheScreenGoes() {
        val conn = Link()
        opens.take(conn, notes, shown = true, remote = "workstation", browser)
        question!!.open()
        // The workspace left, and the remote went away: the request is no longer waiting for a question.
        opens.left()
        opens.linkLost(conn)
        assertTrue(conn.answers.isEmpty())
        opener.done!!(FileOpen.Launched(LinkLaunch.Opened))
        assertEquals(listOf(Triple("7", UrlOpenOutcome.Opened, "")), conn.answers)
        // One answer for the request.
        opens.left()
        assertEquals(1, conn.answers.size)
    }
}
