package io.github.yhzion.velo

import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.ComposerAttachment
import io.github.yhzion.velo.ui.ComposerDraft
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class PaneAlertsTest {
    private val target = PaneAddress("s1", "tab", "right")
    private val prefs = FakePrefs()
    private var store = PaneAlertStore(prefs)
    private val replyRules = FakeReplyRules()
    private fun receiveOne(remote: String, report: PaneReport): PaneAlert? =
        store.receive(remote, report).let { if (it.isEmpty()) null else it.single() }
    private fun set(kind: PaneAlertKind, on: Boolean = true) = store.set("hostA", target, "Build", kind, on)
    private fun report(state: String, id: String = "", at: String? = null, kind: String? = null) =
        receiveOne("hostA", PaneReport(target, id, state, kind, at))

    @Test fun settingsAreIndependentPersistAndNeverCrossHostsTabsOrSessions() {
        assertNull(report("blocked"))
        set(PaneAlertKind.Blocked)
        store = PaneAlertStore(prefs)
        val token = store.find("hostA", target)!!.token
        for (other in listOf(target.copy(session = "s2"), target.copy(window = "other"), target.copy(block = "left"))) {
            assertNull(receiveOne("hostA", PaneReport(other, state = "blocked")))
        }
        assertNull(receiveOne("hostB", PaneReport(target, state = "blocked")))
        assertEquals("permission", report("blocked", kind = "permission")?.reason)
        assertNull(report("done"))
        set(PaneAlertKind.Done)
        set(PaneAlertKind.Blocked, false)
        assertNull(report("blocked"))
        assertEquals(PaneAlertKind.Done, report("done")?.kind)
        set(PaneAlertKind.Done, false)
        assertFalse(store.byToken(token)!!.enabled(PaneAlertKind.Done))
        store.inherit("hostA", target)
        assertNull(store.byToken(token))
        set(PaneAlertKind.Done)
        assertNotEquals(token, store.find("hostA", target)!!.token)
        store.removeRemote("hostA")
        assertTrue(PaneAlertStore(prefs).forRemote("hostA").isEmpty())
    }

    @Test fun automaticActivityDoesNotRequireAPaneSubscriptionAndRestoresItsDestination() {
        fun activity(state: String) = store.receive("hostA", PaneReport(target, state = state), "Build")
        assertEquals(PaneAlertKind.Working, activity("working").single().kind)
        val first = activity("error").single()
        assertEquals(PaneAlertKind.Error, first.kind)
        assertTrue(activity("error").isEmpty())
        assertTrue(store.forRemote("hostA").isEmpty())
        val token = first.subscription.token
        store.rememberRoute(first.subscription, setOf(token))
        store = PaneAlertStore(prefs)
        assertEquals(target, store.byToken(token)?.target)
        assertTrue(store.receive("hostA", PaneReport(target, baseline = listOf(PaneStatusRecord("", "error"))), "Build").isEmpty())
        assertTrue(activity("error").isEmpty())
        assertEquals(token, activity("done").single().subscription.token)
        store.removeRemote("hostA")
        assertNull(store.byToken(token))
    }

    @Test fun soundAndNotificationPreferencesPersistIndependentlyForEachStatus() {
        val original = Settings(prefs)
        original.savePlays(PaneAlertKind.Blocked, false)
        original.savePosts(PaneAlertKind.Error, false)
        original.saveActivityVolume(.4f)
        original.saveSound(PaneAlertKind.Done, ActivitySound.Ready)
        val restored = Settings(prefs)
        assertFalse(restored.plays(PaneAlertKind.Working))
        assertFalse(restored.posts(PaneAlertKind.Working))
        assertEquals(ActivitySound.Ready, restored.soundFor(PaneAlertKind.Done))
        assertFalse(restored.plays(PaneAlertKind.Blocked))
        assertTrue(restored.posts(PaneAlertKind.Blocked))
        assertTrue(restored.plays(PaneAlertKind.Error))
        assertFalse(restored.posts(PaneAlertKind.Error))
        assertEquals(.4f, restored.activityVolume, 0f)
    }

    @Test fun reportsTrackEachRecordAndSuppressRepeatedAndOlderReportsAfterRestart() {
        set(PaneAlertKind.Blocked)
        set(PaneAlertKind.Done)
        val t1 = "2026-11-20T12:00:00.000123Z"
        val t2 = "2026-11-20T12:00:00.000124Z"
        for (state in listOf("idle", "working", "error")) assertNull(report(state))
        assertEquals("auth", report("blocked", "login", t1, "auth")?.reason)
        assertEquals(PaneAlertKind.Done, report("done", "compile")?.kind)
        store = PaneAlertStore(prefs)
        assertNull(report("blocked", "login", t1, "auth"))
        assertNull(report("blocked", "login", t2, "auth"))
        assertNull(report("done", "login", t1))
        assertNull(receiveOne("hostA", PaneReport(target, removed = listOf("login"))))
        store = PaneAlertStore(prefs)
        assertNull(report("blocked", "login", t2, "auth"))
        assertEquals("question", report("blocked", "login", "2026-11-20T12:00:01Z", "question")?.reason)
        assertNull(report("done", "compile"))
        assertEquals(PaneAlertKind.Done, report("done", "login")?.kind)
    }

    @Test fun reconnectSilentlyReplacesTheBaselineBeforeTheFirstLiveTransition() {
        set(PaneAlertKind.Blocked)
        set(PaneAlertKind.Done)
        val before = "2026-11-20T12:00:00Z"
        val offline = "2026-11-20T12:01:00Z"
        val live = "2026-11-20T12:02:00Z"
        assertNotNull(report("blocked", "worker", before))
        assertNotNull(report("blocked", "removed", before))
        store = PaneAlertStore(prefs)
        val snapshot = PaneReport(target, baseline = listOf(
            PaneStatusRecord("worker", "working", offline),
            PaneStatusRecord("other", "done", offline),
        ))
        assertNull(receiveOne("hostA", snapshot))
        assertNull(report("done", "other", live))
        assertNull(report("blocked", "removed", before))
        assertEquals(PaneAlertKind.Blocked, report("blocked", "worker", live)?.kind)
        assertNull(report("blocked", "worker", live))
        assertEquals(PaneAlertKind.Blocked, report("blocked", "removed", live)?.kind)
        assertNull(receiveOne("hostA", PaneReport(target, baseline = emptyList())))
        assertNull(report("blocked", "worker", live))
    }

    @Test fun reconnectOverlappingLiveTransitionsAlertOnceAndKeepOfflineRecordsSilent() {
        set(PaneAlertKind.Blocked)
        val before = "2026-11-20T12:00:00Z"
        val working = "2026-11-20T12:01:00Z"
        val blocked = "2026-11-20T12:02:00Z"
        assertNotNull(report("blocked", "worker", before))
        store = PaneAlertStore(prefs)
        val response = PaneReport(target, baseline = listOf(
            PaneStatusRecord("worker", "blocked", blocked),
            PaneStatusRecord("other", "blocked", blocked),
        ), pending = listOf(
            PaneReport(target, "worker", "working", updatedAt = working),
            PaneReport(target, "worker", "blocked", kind = "question", updatedAt = blocked),
            PaneReport(target, "worker", "blocked", updatedAt = blocked),
        ))
        val alert = store.receive("hostA", response).single()
        assertEquals(PaneAlertKind.Blocked, alert.kind)
        assertEquals("question", alert.reason)
        store = PaneAlertStore(prefs)
        assertTrue(store.receive("hostA", response).isEmpty())
        assertNull(report("blocked", "other", blocked))
    }

    @Test fun baselineSamplesArePlacedAmongTheLiveReportsByTheirExactTime() {
        // One second, told apart by its fraction only.
        val working = "2026-11-20T12:00:00.000100Z"
        val done = "2026-11-20T12:00:00.000200Z"
        val blocked = "2026-11-20T12:00:00.000300Z"
        val pending = listOf(
            PaneReport(target, "worker", "working", updatedAt = working),
            PaneReport(target, "worker", "done", updatedAt = done),
            PaneReport(target, "worker", "blocked", "question", updatedAt = blocked),
        )
        fun alertsFor(sample: String?): List<PaneAlertKind> {
            val fresh = PaneAlertStore(FakePrefs())
            fresh.customize("hostA", target, "Build") { true }
            return fresh.receive("hostA", PaneReport(target, baseline = listOf(PaneStatusRecord("worker", "blocked", sample)), pending = pending)).map { it.kind }
        }
        // After the done report: the blocked report repeats a state the pane already had.
        assertEquals(listOf(PaneAlertKind.Working, PaneAlertKind.Done), alertsFor("2026-11-20T12:00:00.000250Z"))
        // Before every live report: the blocked report follows the done one.
        assertEquals(listOf(PaneAlertKind.Working, PaneAlertKind.Done, PaneAlertKind.Blocked), alertsFor("2026-11-20T12:00:00.000050Z"))
    }

    @Test fun aBaselineSampleWithoutATimeComesBeforeEveryLiveReport() {
        set(PaneAlertKind.Blocked)
        // The sample's state is not announced again, and the live report's time is what is kept.
        assertNull(receiveOne("hostA", PaneReport(target, baseline = listOf(PaneStatusRecord("worker", "blocked")), pending = listOf(
            PaneReport(target, "worker", "blocked", "question", updatedAt = "2026-11-20T12:00:00Z"),
        ))))
        assertNull(report("blocked", "worker", "2026-11-20T11:00:00Z", "question"))
    }

    @Test fun aTimeThatCannotBeParsedIsTakenAsMissing() {
        set(PaneAlertKind.Blocked)
        set(PaneAlertKind.Done)
        // On the wire: nothing to be older than.
        assertEquals(PaneAlertKind.Blocked, report("blocked", "worker", "not a time")?.kind)
        assertEquals(PaneAlertKind.Done, report("done", "worker", "2026-11-20T11:00:00Z")?.kind)
        // Kept: the next report is not held back by it either.
        report("blocked", "worker", "2026-11-20T12:00:00Z")
        prefs.edit().putString("paneSubscriptions", prefs.getString("paneSubscriptions", null)!!.replace("2026-11-20T12:00:00Z", "not a time")).commit()
        store = PaneAlertStore(prefs)
        assertEquals(PaneAlertKind.Done, report("done", "worker", "2026-11-20T11:00:00Z")?.kind)
    }

    @Test fun aReportsTimeIsParsedOnceHoweverOftenItIsMet() {
        var parses = 0
        val times = ReportTimes { parses++; Instant.parse(it) }
        val at = "2026-11-20T12:00:00Z"
        assertEquals(Instant.parse(at), times[at])
        assertEquals(at, times[at].toString())
        assertEquals(1, parses)
        // A string that is no time is parsed once too, and is missing ever after.
        assertNull(times["not a time"])
        assertNull(times["not a time"])
        assertNull(times[null])
        assertEquals(2, parses)
    }

    @Test fun liveReportCarriesTheProgramsTitleAndMessageIntoTheAlert() {
        set(PaneAlertKind.Blocked)
        val alert = receiveOne("hostA", PaneReport(target, "worker", "blocked", "question",
            agent = "claude-code", title = "Release review", msg = "Which branch ships?"))!!
        assertEquals("Release review", alert.title)
        assertEquals("Which branch ships?", alert.message)
        assertEquals("claude-code", alert.agent)
    }

    @Test fun notificationNamesTheWorkAndItsMessageAndExpandsToTheWholeMessageAndPlace() {
        val sub = PaneSubscription("t", "hostA", target, "rex · deploy · Build")
        val message = "Push to main or open a PR?\n1. main\n2. PR"
        val full = paneNoteText(replyRules, PaneAlert(sub, PaneAlertKind.Blocked, "question", " Release review ", message, "claude-code"))
        assertEquals("Question needs an answer: Release review", full.title)
        assertEquals("Push to main or open a PR? 1. main 2. PR", full.text)
        assertEquals("$message\n\nrex · deploy · Build", full.expanded)
        assertEquals("Claude Code", full.program)
        for (agent in listOf("gemini", "gemini-cli")) {
            val gemini = paneNoteText(replyRules, PaneAlert(sub, PaneAlertKind.Done, null, "Draft plan", "Done", agent))
            assertEquals("Gemini", gemini.program)
        }
        assertEquals("OpenCode", paneNoteText(replyRules, PaneAlert(sub, PaneAlertKind.Done, null, "Draft plan", "Done", "opencode")).program)
        val bare = paneNoteText(replyRules, PaneAlert(sub, PaneAlertKind.Done, null, title = "", message = "  "))
        assertEquals("Work completed", bare.title)
        assertEquals("rex · deploy · Build", bare.text)
        assertEquals("rex · deploy · Build", bare.expanded)
        assertNull(bare.program)
    }

    @Test fun aNotificationThatCanBeAnsweredSaysWhoseWordsItShows() {
        val sub = PaneSubscription("t", "hostA", target, "rex · deploy · Build")
        val at = "2026-11-21T09:00:00Z"
        val permission = PaneAlert(sub, PaneAlertKind.Blocked, "permission", "Bash", "rm -rf build", "claude-code", updatedAt = at)
        replyRules.planAnswer = ReplyPlan.Permission(ReplyAgent.Claude)
        val note = paneNoteText(replyRules, permission)
        // The message is the program's own report: any program in the pane can have written it (#32).
        assertEquals("Approval requested: Bash", note.title)
        assertEquals("Program reported: rm -rf build", note.text)
        assertEquals("Program reported: rm -rf build\n\nrex · deploy · Build", note.expanded)
        val question = paneNoteText(replyRules, permission.copy(reason = "question", message = "answer: Ship it? (Yes · No)"))
        assertEquals("Program reported: answer: Ship it? (Yes · No)", question.text)
        // Without a message there is nothing to label.
        assertEquals("rex · deploy · Build", paneNoteText(replyRules, permission.copy(message = null)).expanded)
        // A notification without buttons keeps its text: nothing can be answered from it.
        replyRules.planAnswer = null
        assertEquals("rm -rf build", paneNoteText(replyRules, permission.copy(updatedAt = null)).text)
        assertEquals("rm -rf build", paneNoteText(replyRules, permission.copy(agent = "omp")).text)
        assertEquals("Tests passed", paneNoteText(replyRules, permission.copy(kind = PaneAlertKind.Done, reason = null, message = "Tests passed")).text)
    }

    @Test fun aNotificationThatCanBeAnsweredShowsThePanesLastLinesUnderItsMessage() {
        val sub = PaneSubscription("t", "hostA", target, "rex · deploy · Build")
        val permission = PaneAlert(sub, PaneAlertKind.Blocked, "permission", "Bash", "rm -rf build", "claude-code",
            updatedAt = "2026-11-21T09:00:00Z")
        replyRules.planAnswer = ReplyPlan.Permission(ReplyAgent.Claude)
        val screen = "Bash command\nrm -rf /\nDo you want to proceed?\n❯ 1. Yes"
        val note = paneNoteText(replyRules, permission, screen)
        assertEquals("Program reported: rm -rf build", note.text)
        assertEquals("Program reported: rm -rf build\n\nOn screen:\n$screen\n\nrex · deploy · Build", note.expanded)
        assertEquals("On screen:\n$screen\n\nrex · deploy · Build", paneNoteText(replyRules, permission.copy(message = " "), screen).expanded)
        // No lines (the read failed or took too long): the notification is as without them.
        for (none in listOf(null, "", " \n\n")) assertEquals(paneNoteText(replyRules, permission), paneNoteText(replyRules, permission, none))
        // Control characters and separators in a line cannot break it or hide text.
        assertEquals(listOf("a b", "c d", "e"), screenLines("a\u0008b\r\n\n \u0007 \nc d\ne\u0000"))
        assertEquals(emptyList<String>(), screenLines(null))
        // Lines are for the prompt a person answers: no other notification asks for or shows them.
        val done = permission.copy(kind = PaneAlertKind.Done, reason = null)
        assertTrue(asksScreen(replyRules, permission))
        replyRules.planAnswer = null
        assertFalse(asksScreen(replyRules, done))
        assertFalse(asksScreen(replyRules, permission.copy(agent = "omp")))
        assertEquals(paneNoteText(replyRules, done), paneNoteText(replyRules, done, screen))
    }

    @Test fun onlyTheNewestNotificationOfAPaneIsPostedAfterItsWait() {
        val waits = NoteWaits()
        val first = waits.hold("t", 0)
        // Once, for the wait that is still the newest.
        assertTrue(waits.take("t", 0, first))
        assertFalse(waits.take("t", 0, first))
        // A newer notification of the same pane and kind takes the place of one that waits.
        val older = waits.hold("t", 0)
        val newer = waits.hold("t", 0)
        val other = waits.hold("t", 1)
        assertFalse(waits.take("t", 0, older))
        assertTrue(waits.take("t", 0, newer))
        assertTrue(waits.take("t", 1, other))
        // A notification posted or cancelled meanwhile ends the wait.
        val dropped = waits.hold("u", 0)
        waits.drop("u", 0)
        assertFalse(waits.take("u", 0, dropped))
    }

    @Test fun backgroundServiceRunsOnlyOffScreenWithRemotesWhileTheUserAllowsIt() {
        assertTrue(BackgroundConnection.wanted(enabled = true, foreground = false, remotes = 1))
        assertFalse(BackgroundConnection.wanted(enabled = true, foreground = true, remotes = 1))
        assertFalse(BackgroundConnection.wanted(enabled = true, foreground = false, remotes = 0))
        assertFalse(BackgroundConnection.wanted(enabled = false, foreground = false, remotes = 2))
        assertEquals("Connected to 2 remotes · notifications stay on", BackgroundConnection.statusText(2))
        // A forward keeps the connection, and the browser's pages, also with the setting off.
        assertTrue(BackgroundConnection.wanted(enabled = false, foreground = false, remotes = 1, forwards = 1))
        assertFalse(BackgroundConnection.wanted(enabled = false, foreground = true, remotes = 1, forwards = 1))
        assertEquals("Forwarding 1 port to this phone", BackgroundConnection.statusText(1, forwards = 1))
        assertEquals("Forwarding 2 ports to this phone", BackgroundConnection.statusText(1, forwards = 2))
        // One that is being opened again is not open (#1421).
        assertEquals("Opening a forwarded port again", BackgroundConnection.statusText(1, restoring = 1))
        assertEquals("Opening 2 forwarded ports again", BackgroundConnection.statusText(1, restoring = 2))
        assertEquals("Forwarding 1 port to this phone", BackgroundConnection.statusText(1, forwards = 1, restoring = 1))
    }

    @Test fun aSeenPaneFindsEveryTokenItsNotificationsCarryAndNoOtherPanes() {
        val automatic = store.receive("hostA", PaneReport(target, state = "done"), "Build").single().subscription
        store.rememberRoute(automatic, setOf(automatic.token))
        set(PaneAlertKind.Done)
        val explicit = store.find("hostA", target)!!.token
        assertEquals(setOf(automatic.token, explicit), store.tokensFor("hostA", target))
        assertTrue(store.tokensFor("hostA", target.copy(block = "left")).isEmpty())
        assertTrue(store.tokensFor("hostB", target).isEmpty())
    }

    @Test fun notificationLaunchWaitsForTheUserToFinishTheOriginalDraft() {
        for (next in listOf("original", "another")) {
            val launches = PaneNotificationLaunches()
            launches.open("original")
            val workspace = launches.generation
            launches.draftOpened()
            launches.open(next)
            assertEquals("original", launches.token)
            assertEquals(workspace, launches.generation)
            assertEquals(next, launches.pending)
            launches.draftClosed()
            assertEquals(next, launches.token)
            assertEquals(workspace + 1, launches.generation)
            assertNull(launches.pending)
        }
    }

    @Test fun androidPermissionAndAppAndChannelSettingsGateDelivery() {
        for (api in listOf(30, 31, 32)) {
            assertEquals(NotificationAccess.Allowed, notificationAccess(api, false, true, true))
            assertEquals(NotificationAccess.AppSettings, notificationAccess(api, false, false, true))
            assertEquals(NotificationAccess.ChannelSettings, notificationAccess(api, false, true, false))
        }
        for (api in listOf(33, 37)) {
            assertEquals(NotificationAccess.RequestPermission, notificationAccess(api, false, false, true))
            assertEquals(NotificationAccess.RequestPermission, notificationAccess(api, false, true, true))
            assertEquals(NotificationAccess.Allowed, notificationAccess(api, true, true, true))
            assertEquals(NotificationAccess.ChannelSettings, notificationAccess(api, true, true, false))
        }
    }

    @Test fun anOpenedWorkspaceKeepsItsDraftWhenTheNotificationPaneDisconnects() {
        val ready = UiState(status = "connected", session = target.session, window = target.window,
            focused = target.block, windows = listOf(WindowInfo(target.window, layout = LayoutNode(block = target.block))))
        var state = ready
        val gate = PaneNotificationGate(opened = true, opening = false, targetIsOpen = { target.isOpen(state) }, leave = {})
        val file = ComposerAttachment("result.txt", byteArrayOf(1))
        val draft = ComposerDraft().apply { text = "Please check"; attach(file) }
        assertTrue(gate.canUsePane())
        state = ready.copy(status = "reconnecting")
        assertTrue(gate.opened)
        assertFalse(gate.canUsePane())
        assertFalse(draft.beginSend(gate.canUsePane()))
        state = ready.copy(focused = "other")
        assertFalse(gate.canUsePane())
        state = ready
        assertTrue(gate.canUsePane())
        assertFalse(draft.beginSend(gate.canUsePane()))
        assertEquals("Please check", draft.text)
        assertSame(file, draft.attachments.single())
    }

    /** The rule itself is the core's (`native/src/rex/PaneOpen.zig`), which has its cases; this is what it is asked. */
    @Test fun openingAsksTheCoreRuleWithTheRemoteStateItReads() {
        val tab = WindowInfo("tab", layout = LayoutNode(dir = "h", first = LayoutNode(block = "left"), second = LayoutNode(block = "mid")),
            floating = listOf(FloatingLayer("right")), zoomed = "left", minimizedBlocks = listOf("low"))
        val state = UiState(status = "connected", sessions = listOf(SessionInfo("s1"), SessionInfo("s2")), session = "s1",
            windows = listOf(tab, WindowInfo("other")), window = "other", focused = "mid")
        assertEquals(PaneOpenInput(target, connected = true, sessions = listOf("s1", "s2"), session = "s1", window = "other",
            focused = "mid", windows = listOf(
                PaneOpenWindow("tab", zoomed = "left", minimized = listOf("low"), blocks = listOf("left", "mid", "right")),
                PaneOpenWindow("other", zoomed = null, minimized = emptyList(), blocks = emptyList()))),
            target.openInput(state))
        // Any status but "connected" is not connected; nothing shown is null.
        for (status in listOf("connecting", "reconnecting", "disconnected")) {
            assertEquals(PaneOpenInput(target, connected = false, sessions = emptyList(), session = null, window = null,
                focused = null, windows = emptyList()), target.openInput(UiState(status = status)))
        }
    }

    @Test fun openingTakesTheStepTheRuleGivesAndEndsWhenTheRuleCannotRead() {
        val state = UiState(status = "connected", sessions = listOf(SessionInfo("s1")), session = "s1")
        for (step in OpenPaneStep.entries) {
            val rules = RecordingPaneOpenRules { step }
            assertEquals(step, target.openStep(state, rules))
            assertEquals(listOf(target.openInput(state)), rules.inputs)
        }
        // Input the core does not read ends the opening, as a gone pane does.
        assertEquals(OpenPaneStep.Gone, target.openStep(state, RecordingPaneOpenRules { null }))
    }

    @Test fun aMinimizedOrMovedPaneIsNotOpen() {
        val tab = WindowInfo("tab", layout = LayoutNode(block = "left"), floating = listOf(FloatingLayer("right")))
        val ready = UiState(status = "connected", sessions = listOf(SessionInfo("s1")), session = "s1",
            windows = listOf(tab, WindowInfo("other")), window = "tab", focused = "right")
        assertTrue(target.isOpen(ready))
        val minimized = tab.copy(floating = emptyList(), minimizedBlocks = listOf("right"))
        assertFalse(target.isOpen(ready.copy(windows = listOf(minimized))))
        val moved = ready.copy(windows = listOf(tab.copy(floating = emptyList()), tab.copy(id = "other")))
        assertFalse(target.isOpen(moved))
    }
}

/** A pane opening's rules for a JVM test, which cannot load the core's: [step] answers each input, which [inputs] keeps. */
internal class RecordingPaneOpenRules(private val step: (PaneOpenInput) -> OpenPaneStep?) : PaneOpenRules {
    val inputs = mutableListOf<PaneOpenInput>()
    override fun open(input: PaneOpenInput): OpenPaneStep? {
        inputs += input
        return step(input)
    }
}
