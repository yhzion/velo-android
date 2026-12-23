package io.github.yhzion.velo.ui

import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.SeenReport
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Confirm before closing (#1333): which close of a pane, a tab or a session is asked about. Never asks about none and
 * Always about every one. Automatic closes at once only what Undo Close can bring back and what is known to hold nothing
 * but shells at their prompts: it asks while a program runs, a script too, while the app shows a report that works,
 * waits, finished or failed, while something is marked unread or minimized, and whenever the state does not say.
 */
class ConfirmCloseTest {
    private companion object {
        /** The session the phone shows, and one it does not. */
        const val S = "session:s"
        const val T = "session:t"
        const val Finished = "2026-12-23T01:00:00Z"
        val Reported = listOf("working", "blocked", "done", "error")
    }

    private val read = ActivityReadState()
    /** A shell at its prompt, as the core says it, and a shell that runs a script (`bash deploy.sh`): the core says nothing. */
    private val shell = BlockInfo(program = "zsh", cwd = "~", atPrompt = true)
    private val script = BlockInfo(program = "bash", cwd = "~")
    private val vim = BlockInfo(program = "vim", cwd = "~")

    private fun beside(a: String, b: String) = LayoutNode(dir = "row", first = LayoutNode(block = a), second = LayoutNode(block = b))

    /** The session S as the state describes a shown one, in its own list and by its windows: the tabs [tabs], whose panes are [blocks]. */
    private fun shown(vararg tabs: Pair<String, LayoutNode>, blocks: Map<String, BlockInfo>, minimized: Map<String, List<String>> = emptyMap(),
        others: List<SessionInfo> = emptyList()): UiState {
        val windows = tabs.map { (id, layout) ->
            WindowInfo(id, id, layout = layout, minimized = id in minimized, minimizedBlocks = minimized[id].orEmpty())
        }
        val listed = windows.map { w ->
            val drawn = tabBlocks(w)
            val lead = blocks[drawn.first()]
            TabInfo(w.id, w.id, panes = drawn.size, terminalBlocks = drawn + w.minimizedBlocks, minimized = w.minimized, block = drawn.first(),
                program = lead?.program.orEmpty(), activity = lead?.activity ?: "idle", since = lead?.since, icon = lead?.icon,
                atPrompt = drawn.all { blocks[it]?.atPrompt == true })
        }
        return UiState(status = "connected", sessions = listOf(SessionInfo(S, "build", listed)) + others, session = S, windows = windows,
            window = windows.first().id, focused = tabBlocks(windows.first()).first(), blocks = blocks)
    }

    /** S holds work and logs, one pane each. */
    private fun twoTabs(work: BlockInfo = shell, logs: BlockInfo = shell) =
        shown("work" to LayoutNode(block = "b1"), "logs" to LayoutNode(block = "b2"), blocks = mapOf("b1" to work, "b2" to logs))

    /** S holds pair, two panes side by side. */
    private fun pair(left: BlockInfo = shell, right: BlockInfo = shell) =
        shown("pair" to beside("b1", "b2"), blocks = mapOf("b1" to left, "b2" to right))

    /** T, which the phone does not show, holds [tabs]; null when its tabs are not known. */
    private fun elsewhere(vararg tabs: TabInfo?) = twoTabs().let { it.copy(sessions = it.sessions + SessionInfo(T, "other", tabs.filterNotNull().takeIf { null !in tabs })) }

    private fun idle(id: String) = TabInfo(id, id, block = "$id-1", terminalBlocks = listOf("$id-1"), program = "zsh", atPrompt = true)
    private fun idlePair(id: String) = idle(id).copy(panes = 2, terminalBlocks = listOf("$id-1", "$id-2"), others = listOf("zsh"))
    /** The pane beside the lead one of [idlePair]'s tab t1: the core says what it runs, and only its records say what it reported. */
    private val besideInT = PaneAddress(T, "t1", "t1-2")

    private fun asks(state: UiState, target: CloseTarget, choice: ConfirmClose = ConfirmClose.Automatic, reports: ActivityReadState = read) =
        closeAsks(choice, state, target, reports)

    private fun report(state: String, at: String = Finished) = mapOf("turn" to SeenReport(state, at))

    /** What closes, in a state where it holds only shells at their prompts, and in one where [runs] is in front in one of its panes. */
    private class Case(val target: CloseTarget, val idle: UiState, val runs: (BlockInfo) -> UiState)

    /** Every kind of close that Undo Close can bring back. */
    private val closes = mapOf(
        "a pane" to Case(CloseTarget.Pane("b2"), pair()) { pair(right = it) },
        "a tab's only pane" to Case(CloseTarget.LastPane(S, "work", "b1"), twoTabs()) { twoTabs(work = it) },
        "a tab" to Case(CloseTarget.Tab(S, "work"), twoTabs()) { twoTabs(work = it) },
        "a tab of two panes" to Case(CloseTarget.Tab(S, "pair"), pair()) { pair(right = it) },
        "a session" to Case(CloseTarget.Session(S), twoTabs()) { twoTabs(logs = it) },
        "a session not shown" to Case(CloseTarget.Session(T), elsewhere(idle("t1"), idle("t2"))) {
            elsewhere(idle("t1"), idle("t2").copy(program = it.program, activity = it.activity, atPrompt = it.atPrompt))
        },
        "the one other tab" to Case(CloseTarget.OtherTabs(S, "work"), twoTabs()) { twoTabs(logs = it) },
        "the one other pane" to Case(CloseTarget.OtherPanes(S, "pair", "b1"), pair()) { pair(right = it) },
    )

    @Test fun neverAsksAboutNoneAlwaysAboutEveryOneAndAutomaticAboutTheOnesThatRunAProgram() {
        for ((what, case) in closes) {
            // Each target is there to close in every state: the choice alone decides.
            for (state in listOf(case.idle, case.runs(vim), case.runs(script))) {
                assertEquals("$what is there", true, closeQuestion(state, case.target) != null)
                assertEquals("Never, $what", false, asks(state, case.target, ConfirmClose.Never))
                assertEquals("Always, $what", true, asks(state, case.target, ConfirmClose.Always))
            }
            assertEquals("Automatic, $what of idle shells", false, asks(case.idle, case.target))
            assertEquals("Automatic, $what with vim", true, asks(case.runs(vim), case.target))
        }
    }

    @Test fun aScriptIsAProgramThatRunsWhateverItsShellIsCalled() {
        for ((what, case) in closes) for (name in listOf("bash", "sh", "zsh", "/bin/bash", "-zsh"))
            assertEquals("$name in $what", true, asks(case.runs(script.copy(program = name)), case.target))
        // The name is no reason either way: the core alone says that a shell is at its prompt.
        for (name in listOf("-zsh", "/bin/bash", "ZSH", "ash", "xonsh"))
            assertEquals(name, false, asks(pair(right = shell.copy(program = name)), CloseTarget.Pane("b2")))
    }

    @Test fun automaticAsksWhenItIsNotKnownWhatAPaneRuns() {
        for (unknown in listOf(BlockInfo(), BlockInfo(program = "zsh", terminalApi = false), BlockInfo(program = "zsh", unavailableReason = "It stopped.")))
            for ((what, case) in closes) assertEquals("$unknown in $what", true, asks(case.runs(unknown), case.target))
        // The state does not describe the pane at all, or the tab.
        assertEquals(true, asks(twoTabs(), CloseTarget.Tab(S, "gone")))
        assertEquals(true, asks(pair().let { it.copy(blocks = it.blocks - "b2") }, CloseTarget.OtherPanes(S, "pair", "b1")))
        // The shown session before its own list is here: its windows and blocks say it.
        fun early(state: UiState) = state.copy(sessions = listOf(SessionInfo(S, "build")))
        assertEquals(false, asks(early(pair()), CloseTarget.Tab(S, "pair")))
        assertEquals(true, asks(early(pair(right = script)), CloseTarget.Tab(S, "pair")))
        assertEquals(true, asks(early(pair().let { it.copy(blocks = it.blocks - "b2") }), CloseTarget.Tab(S, "pair")))
        // A tab that draws nothing: what it holds is not known.
        assertEquals(true, asks(elsewhere(idle("t1").copy(panes = 0, block = null, terminalBlocks = emptyList(), atPrompt = false)), CloseTarget.Session(T)))
        assertEquals(true, asks(early(shown("work" to LayoutNode(block = "b1"), blocks = mapOf("b1" to shell)).let { state ->
            state.copy(windows = state.windows.map { it.copy(layout = null) })
        }), CloseTarget.Tab(S, "work")))
    }

    @Test fun automaticAsksAboutASessionUnlessAllItsTabsAreKnownToBeIdle() {
        // Its list of tabs is not here yet.
        assertEquals(true, asks(elsewhere(null), CloseTarget.Session(T)))
        // One of three runs a program, whichever it is.
        for (busy in 0..2) {
            val tabs = Array<TabInfo?>(3) { idle("t$it").copy(program = if (it == busy) "htop" else "zsh", atPrompt = it != busy) }
            assertEquals("tab $busy", true, asks(elsewhere(*tabs), CloseTarget.Session(T)))
        }
        // The shown session before its own list is here: its windows say what it holds.
        val top = twoTabs().let { it.copy(sessions = listOf(SessionInfo(S, "build"))) }
        assertEquals(false, asks(top, CloseTarget.Session(S)))
        assertEquals(true, asks(top.copy(windows = emptyList(), window = null), CloseTarget.Session(S)))
    }

    @Test fun automaticAsksAboutWhatUndoCloseCannotBringBack() {
        // Two other tabs, or two other panes: an undo would bring back only the last of them, so none is offered.
        val three = shown("work" to LayoutNode(block = "b1"), "logs" to LayoutNode(block = "b2"), "notes" to LayoutNode(block = "b3"),
            blocks = mapOf("b1" to shell, "b2" to shell, "b3" to shell))
        assertEquals(true, asks(three, CloseTarget.OtherTabs(S, "work")))
        val panes = shown("work" to LayoutNode(dir = "row", first = LayoutNode(block = "b1"), second = beside("b2", "b3")),
            blocks = mapOf("b1" to shell, "b2" to shell, "b3" to shell))
        assertEquals(true, asks(panes, CloseTarget.OtherPanes(S, "work", "b1")))
        // The server holds no session without a tab.
        assertEquals(true, asks(elsewhere(), CloseTarget.Session(T)))
        // A session of three idle tabs comes back whole, and so does a tab of three panes.
        assertEquals(false, asks(three, CloseTarget.Session(S)))
        assertEquals(false, asks(panes, CloseTarget.Tab(S, "work")))
    }

    @Test fun whatStaysIsNotLookedAt() {
        val reports = ActivityReadState()
        reports.manual.mark(UnreadTarget(S, "work"))
        reports.manual.mark(UnreadTarget(S, "pair", "b1"))
        for (busy in listOf(vim, script, shell.copy(activity = "working"), shell.copy(activity = "done"))) {
            assertEquals(false, asks(twoTabs(work = busy), CloseTarget.Tab(S, "logs"), reports = reports))
            assertEquals(false, asks(twoTabs(work = busy), CloseTarget.OtherTabs(S, "work"), reports = reports))
            assertEquals(false, asks(pair(left = busy), CloseTarget.Pane("b2"), reports = reports))
            assertEquals(false, asks(pair(left = busy), CloseTarget.OtherPanes(S, "pair", "b1"), reports = reports))
        }
    }

    @Test fun automaticAsksForAsLongAsTheAppShowsAReportWhateverIsInFront() {
        // The server keeps a report that finished through the commands after it, and a job in the background works on
        // while its shell is at the prompt, as measured on 1.0.1 and 1.1.0-preview.3.
        for (state in Reported) for ((what, case) in closes) {
            val reported = case.runs(shell.copy(activity = state, since = 1_000L))
            val reports = ActivityReadState()
            assertEquals("$state in $what", true, asks(reported, case.target, reports = reports))
            // The person has looked at it: the tab still draws it.
            reports.show(1, mapOf(PaneAddress(S, "pair", "b2") to shell.copy(activity = state, since = 1_000L)))
            assertEquals("$state in $what, seen", true, asks(reported, case.target, reports = reports))
        }
        // A tab that lists no panes still has its lead one.
        val alone = idle("t1").copy(terminalBlocks = emptyList())
        assertEquals(false, asks(elsewhere(alone), CloseTarget.Tab(T, "t1")))
        assertEquals(true, asks(elsewhere(alone.copy(activity = "done")), CloseTarget.Tab(T, "t1")))
    }

    @Test fun theRecordsOfAPaneBesideTheLeadOneAreItsReports() {
        for (state in Reported) for (target in listOf(CloseTarget.Tab(T, "t1"), CloseTarget.Session(T))) {
            val reports = ActivityReadState()
            reports.update(besideInT, report(state))
            assertEquals(state, true, asks(elsewhere(idlePair("t1")), target, reports = reports))
            reports.show(1, mapOf(besideInT to null))
            assertEquals("$state, seen", true, asks(elsewhere(idlePair("t1")), target, reports = reports))
        }
        // Until they arrive one may work: the core asks such a pane only what it runs (#226).
        assertEquals(true, asks(elsewhere(idlePair("t1")), CloseTarget.Session(T)))
        assertEquals(true, asks(elsewhere(idlePair("t1")), CloseTarget.Tab(T, "t1")))
        read.update(besideInT, emptyMap())
        assertEquals(false, asks(elsewhere(idlePair("t1")), CloseTarget.Session(T)))
        assertEquals(false, asks(elsewhere(idlePair("t1")), CloseTarget.Tab(T, "t1")))
    }

    @Test fun aReportThatIsOverOrThatTheAppDoesNotShowIsNoReasonToAsk() {
        // Cleared (the app keeps the record so), idle, and a state it does not know.
        for (state in listOf("clear", "idle", "paused")) {
            val reports = ActivityReadState()
            reports.update(besideInT, report(state))
            reports.update(PaneAddress(S, "pair", "b2"), report(state))
            assertEquals(state, false, asks(elsewhere(idlePair("t1")), CloseTarget.Session(T), reports = reports))
            assertEquals(state, false, asks(pair(), CloseTarget.Pane("b2"), reports = reports))
        }
        assertEquals(false, asks(pair(right = shell.copy(reportedIdle = true)), CloseTarget.Tab(S, "pair")))
    }

    @Test fun automaticAsksAboutWhatIsMarkedUnread() {
        val reports = ActivityReadState()
        reports.manual.mark(UnreadTarget(S, "logs"))
        assertEquals(true, asks(twoTabs(), CloseTarget.Tab(S, "logs"), reports = reports))
        assertEquals(true, asks(twoTabs(), CloseTarget.LastPane(S, "logs", "b2"), reports = reports))
        assertEquals(true, asks(twoTabs(), CloseTarget.Session(S), reports = reports))
        assertEquals(true, asks(twoTabs(), CloseTarget.OtherTabs(S, "work"), reports = reports))
        assertEquals(false, asks(twoTabs(), CloseTarget.Tab(S, "work"), reports = reports))
        // A mark on one pane is that pane's.
        reports.manual.mark(UnreadTarget(S, "pair", "b2"))
        assertEquals(true, asks(pair(), CloseTarget.Pane("b2"), reports = reports))
        assertEquals(true, asks(pair(), CloseTarget.Tab(S, "pair"), reports = reports))
        assertEquals(false, asks(pair(), CloseTarget.Pane("b1"), reports = reports))
        // A mark on the tab is not one of its panes': the tab stays, marked.
        reports.manual.unmark(UnreadTarget(S, "pair"))
        reports.manual.mark(UnreadTarget(S, "pair"))
        assertEquals(false, asks(pair(), CloseTarget.Pane("b2"), reports = reports))
    }

    @Test fun automaticAsksAboutMinimizedPanesWhichRunUnseen() {
        val stashed = shown("work" to beside("b1", "b2"), "logs" to LayoutNode(block = "b4"),
            blocks = mapOf("b1" to shell, "b2" to shell, "b3" to shell, "b4" to shell), minimized = mapOf("work" to listOf("b3")))
        assertEquals(true, asks(stashed, CloseTarget.Tab(S, "work")))
        assertEquals(true, asks(stashed, CloseTarget.Session(S)))
        assertEquals(true, asks(stashed, CloseTarget.OtherTabs(S, "logs")))
        // The one other pane is the minimized one.
        val one = shown("work" to LayoutNode(block = "b1"), blocks = mapOf("b1" to shell, "b3" to shell), minimized = mapOf("work" to listOf("b3")))
        assertEquals(true, asks(one, CloseTarget.OtherPanes(S, "work", "b1")))
        // The minimized pane is the one kept, or stays in the tab.
        assertEquals(false, asks(one, CloseTarget.OtherPanes(S, "work", "b3")))
        assertEquals(false, asks(stashed, CloseTarget.Pane("b2")))
        assertEquals(false, asks(stashed, CloseTarget.Tab(S, "logs")))
    }

    @Test fun automaticAsksWhileTheRemoteIsNotConnected() {
        // What the state says is what was so before the connection went.
        for (status in listOf("reconnecting", "connecting", "error", "idle"))
            assertEquals(status, true, asks(twoTabs().copy(status = status), CloseTarget.Tab(S, "work")))
    }

    @Test fun theSessionsLastTabFollowsTheSettingLikeAnyOtherClose() {
        // Session on last tab closed at Close: the only tab stands for its session.
        fun one(work: BlockInfo) = shown("work" to LayoutNode(block = "b1"), blocks = mapOf("b1" to work))
        val target = tabCloseTarget(one(shell), S, "work", LastTabClose.CloseSession)
        assertEquals(CloseTarget.Session(S), target)
        assertEquals(false, asks(one(shell), target))
        assertEquals(true, asks(one(shell), target, ConfirmClose.Always))
        for (runs in listOf(vim, script)) {
            assertEquals(true, asks(one(runs), target))
            assertEquals(false, asks(one(runs), target, ConfirmClose.Never))
        }
    }

    // What the questions say.

    @Test fun eachQuestionSaysWhatEnds() {
        val session = twoTabs(logs = vim)
        assertEquals("Close logs? vim is still running.", closeQuestion(session, CloseTarget.Tab(S, "logs")))
        assertEquals("Close work?", closeQuestion(session, CloseTarget.Tab(S, "work")))
        assertEquals("Close this tab? Its pane and process will end.", closeQuestion(session, CloseTarget.LastPane(S, "work", "b1")))
        assertEquals("Close build? 2 tabs will end.", closeQuestion(session, CloseTarget.Session(S)))
        assertEquals("Close the other tab, “logs”? vim is still running.", closeQuestion(session, CloseTarget.OtherTabs(S, "work")))
        assertEquals("Close the other tab, “work”?", closeQuestion(session, CloseTarget.OtherTabs(S, "logs")))
        assertEquals("Close the other pane? vim is still running.", closeQuestion(pair(right = vim), CloseTarget.OtherPanes(S, "pair", "b1")))
        assertEquals("Close the other pane? Its process will end.", closeQuestion(pair(), CloseTarget.OtherPanes(S, "pair", "b1")))
        assertEquals("Close zsh? Its process will end.", closeQuestion(pair(), CloseTarget.Pane("b2")))
        assertEquals("Close other? Every tab in it will end.", closeQuestion(elsewhere(null), CloseTarget.Session(T)))
        assertEquals("Close other? It has no tabs.", closeQuestion(elsewhere(), CloseTarget.Session(T)))
    }

    @Test fun aLoneShellThatIsNotAtItsPromptMayBeRunningAProgram() {
        for (work in listOf(script, shell.copy(atPrompt = false), BlockInfo()))
            assertEquals("Close work? It may be running a program.", closeQuestion(twoTabs(work = work), CloseTarget.Tab(S, "work")))
        // Several panes are said by their number, with what is known to run in them.
        assertEquals("Close pair? Its 2 panes will end.", closeQuestion(pair(right = script), CloseTarget.Tab(S, "pair")))
        assertEquals("Close pair? vim is still running, and its 2 panes will end.", closeQuestion(pair(left = script, right = vim), CloseTarget.Tab(S, "pair")))
    }

    @Test fun aProgramThatEndedIsNotSaidToRun() {
        // claude reported that it finished, and was left: its report still names the pane, back at its shell or in vim.
        for (over in listOf(shell.copy(activity = "done"), shell.copy(activity = "error"), shell.copy(reportedIdle = true))) {
            val left = over.copy(icon = "claude", since = 1_000L)
            assertEquals("Close pair? Its 2 panes will end.", closeQuestion(pair(right = left), CloseTarget.Tab(S, "pair")))
            assertEquals("Close the other pane? Its process will end.", closeQuestion(pair(right = left), CloseTarget.OtherPanes(S, "pair", "b1")))
            val beside = shown("kept" to LayoutNode(block = "b0"), "pair" to beside("b1", "b2"), blocks = mapOf("b0" to shell, "b1" to shell, "b2" to left))
            assertEquals("Close the other tab, “pair”?", closeQuestion(beside, CloseTarget.OtherTabs(S, "kept")))
            assertEquals("Close pair? vim is still running, and its 2 panes will end.",
                closeQuestion(pair(right = left.copy(program = "vim", atPrompt = false)), CloseTarget.Tab(S, "pair")))
            // Nothing is known of what runs there now.
            assertEquals("Close pair? Its 2 panes will end.", closeQuestion(pair(right = left.copy(program = "", atPrompt = false)), CloseTarget.Tab(S, "pair")))
            // macOS calls it by its version: that is no name to say, and it is still claude.
            assertEquals("Close pair? claude is still running, and its 2 panes will end.",
                closeQuestion(pair(right = left.copy(program = "2.1.34", atPrompt = false)), CloseTarget.Tab(S, "pair")))
        }
        // While its report works or waits it runs, and before any report the core names it by its process.
        for (alive in listOf(vim.copy(activity = "working"), vim.copy(activity = "blocked"), vim))
            assertEquals("Close pair? claude is still running, and its 2 panes will end.",
                closeQuestion(pair(right = alive.copy(icon = "claude", program = "node")), CloseTarget.Tab(S, "pair")))
    }

    @Test fun aNameAHostWroteStaysOnItsLine() {
        val odd = vim.copy(icon = "evil\n\nClose it\u202e", program = "node")
        assertEquals("Close pair? evil Close it is still running, and its 2 panes will end.", closeQuestion(pair(right = odd), CloseTarget.Tab(S, "pair")))
        assertEquals("Close the other pane? evil Close it is still running.", closeQuestion(pair(right = odd), CloseTarget.OtherPanes(S, "pair", "b1")))
        assertEquals("Close work? evil Close it is still running.", closeTabQuestion("work", "evil\n\nClose it\u202e", panes = 1, minimized = false))
    }
}
