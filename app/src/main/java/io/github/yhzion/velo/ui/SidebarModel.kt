package io.github.yhzion.velo.ui

import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.nerdFontIconRuns
import io.github.yhzion.velo.ui.theme.withoutNerdFontIcons

/**
 * What the sidebar lists under a remote, as pure functions of the core's state: one group per
 * session, one row per tab, what is asked before something is closed, and what a rename starts with. No
 * Android and no Compose, so the JVM tests run it directly.
 */

/** How a tab's row offers to close it. */
enum class CloseControl { X, Swipe }

/**
 * One tab of a session. [name] is the manual label, else the name someone gave the lead pane
 * (the tab's name follows its lead pane's, #665), else that pane's display title, without Nerd Font icons;
 * [title] is the same with them, for the places that draw a title with them (#670). [folder]
 * is that pane's directory and [program] what it runs ("" when that is not known). [panes]
 * counts the panes the tab draws; [minimized] says it has more that are not drawn and still
 * run, how many is not known. [ownLabel] is the label the user gave ("" for the server's automatic
 * one). [shown] marks the one tab the panes show: of the active remote, its selected session.
 * [others] names the programs of the other panes it draws, as [icon] names the lead pane's, in the
 * tab's layout order (null for one not known). A tab of a session other than the selected one has
 * them from the core, which asks those panes only what they run (#226).
 */
data class TabRow(
    val session: String,
    val tab: String,
    val name: String,
    val folder: String,
    val icon: String?,
    val program: String,
    val panes: Int,
    val minimized: Boolean,
    val activity: String,
    val ownLabel: String,
    val shown: Boolean,
    val since: Long? = null,
    val indicator: TabIndicator? = null,
    val block: String? = null,
    val terminalBlocks: List<String> = emptyList(),
    val kind: String? = null,
    val others: List<String?> = emptyList(),
    /** How far its program says it is, 0 to 100; null when it did not say (#250). */
    val progress: Int? = null,
    /** A pane-only row must not inherit a reminder on the enclosing tab. */
    val pane: Boolean = false,
    /** [name] with its Nerd Font icons, which only a title's text draws ([rememberTitleText]) (#670). */
    val title: String = name,
    /**
     * The report of another of the tab's panes, when that pane's is the worst of its panes', minimized panes included
     * (#790); null when the lead pane's own is. The tab's tile shows it then, through [tileReport]: its mark, its time and
     * its progress, unless a report of a pane that waits, failed or finished and is not yet seen takes the tile
     * ([ActivityReadState.activity]). [activity], [since], [kind] and [progress] stay the lead pane's own report, which
     * is what the read mark reads: a report not yet seen is the lead pane's or one pane's record, never another pane's state.
     */
    val worst: TileReport? = null,
    /** The server's resume candidate, on pane rows only (#800). */
    val resume: String = "",
    val resumeEligible: Boolean = false,
    /** Display only. Neither the name nor the reply target is inferred from this ID. */
    val glyph: String? = null,
    val programs: PanePrograms = PanePrograms(),
    /** Every pane it draws, or the pane of a pane-only row, is a shell at its own prompt ([BlockInfo.atPrompt], #1333). */
    val atPrompt: Boolean = false,
) {
    /** The shown tab's row carries an X; any other row shows Rename and Close after a left swipe ([TabSwipeRules]). */
    val closeControl: CloseControl get() = if (shown) CloseControl.X else CloseControl.Swipe
}

/**
 * What a pane's program reported, as a tab's tile shows it (#790): which pane ([block]), its state ([activity]: working,
 * blocked, error or done), when its report arrived ([since]), what it waits for ([kind]), how far it is ([progress]) and the
 * mark the tile draws for it ([mark]), each as [TabRow] carries the lead pane's.
 */
data class TileReport(
    val block: String?, val activity: String, val since: Long?, val kind: String?, val progress: Int?, val mark: TabIndicator?,
)

/** The report the tile of the tab [this] is the row of shows: [TabRow.worst], else the lead pane's own. */
internal val TabRow.tileReport: TileReport get() = worst ?: TileReport(block, activity, since, kind, progress, indicator)

/**
 * One session of a remote: its header and the rows under it. [tabs] counts every tab of the
 * session, whatever [rows] shows (none while [collapsed], fewer while a filter is on); null
 * while its tabs are not known, 0 for a session that really has none.
 */
data class SessionGroup(val id: String, val label: String, val collapsed: Boolean, val tabs: Int?, val rows: List<TabRow>)

/**
 * Labels the server makes from an ID are not names: "Window 89abcdef" for a tab, "Block 89abcdef" for a block it
 * has no label for (#198).
 */
private val AutoTabLabel = Regex("^(Window|Block) [0-9a-f]{8}$")

/** The label a user gave a tab or a block; "" for none or the server's automatic one. */
fun ownTabLabel(label: String): String = if (AutoTabLabel.matches(label)) "" else label

/**
 * The agents the app knows by their program's names: how a tab's title, its report and its notifications are read.
 * [label] is what the app calls each one. Agents and reply permissions are independent of the display catalog.
 */
enum class TabAgent(val label: String) {
    Claude("Claude Code"), Codex("Codex"), Omp("omp"), Pi("pi"), Gemini("Gemini"), Antigravity("Antigravity"), OpenCode("OpenCode"),
    Copilot("GitHub Copilot"), Cursor("Cursor"), Kiro("Kiro"), Amp("Amp"), Kimi("Kimi");

    /** The agent's name in the core's reply rule (`PaneReply.plan`); one it does not read for others. */
    val wire: String get() = name.lowercase()

    fun matchesProgramName(title: String): Boolean = title.equals(label, ignoreCase = true) || from(title) == this

    companion object {
        fun from(hint: String?): TabAgent? = when (hint?.trim()?.lowercase()?.removeSuffix(".exe")) {
            "claude", "claude-code" -> Claude
            "codex", "codex-cli", "openai-codex" -> Codex
            "omp", "oh-my-pi" -> Omp
            "pi", "pi-coding-agent" -> Pi
            "gemini", "gemini-cli" -> Gemini
            "agy", "antigravity" -> Antigravity
            "copilot", "github-copilot" -> Copilot
            "cursor", "cursor-agent" -> Cursor
            "kiro", "kiro-cli", "kiro-cli-chat" -> Kiro
            "amp" -> Amp
            "kimi", "kimi-cli" -> Kimi
            "opencode" -> OpenCode
            else -> null
        }
    }
}

enum class TabIndicator(val description: String) {
    Working("Working"), CodexActive("Codex is active"), Waiting("Waiting for input"),
    Permission("Waiting for approval"), Question("Waiting for an answer"), Auth("Waiting for sign-in"),
    Done("Completed"), Error("Error"), Idle("Idle"), Offline("Disconnected"), Unread("Unread");

    val animates: Boolean get() = this == Working || this == CodexActive
    /** A report that waits for the user's answer. */
    val waits: Boolean get() = this == Waiting || this == Permission || this == Question || this == Auth
}

internal fun TabRow.indicatorWhile(connected: Boolean): TabIndicator? = indicator.indicatorWhile(connected)

/** The mark as its row draws it while the remote is [connected] or not: Disconnected in the place of any mark while it is down. */
internal fun TabIndicator?.indicatorWhile(connected: Boolean): TabIndicator? =
    if (connected || this == null) this else TabIndicator.Offline

// Codex separates its spinner item from either neighbor with a space.
private val CodexSpinner = Regex("""(?<!\S)[⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏](?:\s+|$)""")
private val CodexActionPrefix = Regex("""^(● )?\[ [.!] ] Action Required(?=\s|$)""")
// omp's title starts with its π, its state (a braille spinner frame, ⁝ or >) and a Nerd Font
// icon of the task, as in "π ⠼ <icon> ISSUE: ...". The sidebar draws omp's mark and the activity
// in their own places; the icon stays in the row's title, drawn in the terminal's Nerd Font, and leaves its name (#670).
private val OmpTitlePrefix = Regex("""^π\s+(?:[\u2800-\u28ff⁝⋮:>]\s+)?""")
// OpenCode titles a session "OC | <session title>" and a plugin's screen "OC | <id>"; its home
// screen is "OpenCode", which the program-name check already skips.
private val OpenCodeTitlePrefix = Regex("""^OC \| """)
private val VersionName = Regex("""v?\d+(?:\.\d+)+(?:[-+][\w.-]+)?""")
private val TitleBreak = Regex("""[\p{Cc}\p{Zl}\p{Zp}]+""")
private val BidiControl = Regex("""[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]""")

/** [this] on one line: line breaks and controls as spaces, without the controls that turn text around. */
internal fun String.singleLine() = replace(TitleBreak, " ").replace(BidiControl, "").trim()

internal fun blockedIndicator(kind: String?) = when (kind) {
    "permission" -> TabIndicator.Permission
    "question" -> TabIndicator.Question
    "auth" -> TabIndicator.Auth
    else -> TabIndicator.Waiting
}

/** The mark of a reported [activity]; idle has none of its own ([TabRow.indicator] may still say Idle or Codex is active). */
internal fun reportMark(activity: String, kind: String?): TabIndicator? = when (activity) {
    "working" -> TabIndicator.Working
    "blocked" -> blockedIndicator(kind)
    "done" -> TabIndicator.Done
    "error" -> TabIndicator.Error
    else -> null
}

/**
 * How urgent a reported state is, as the core ranks the records of one terminal (`worstActivity` in
 * native/src/rex/Core.zig, in the order of `Activity` there): waiting for the user, then failed, working and finished.
 * Idle is 0, and so is a state the core does not know.
 */
internal fun activityRank(activity: String): Int = when (activity) {
    "blocked" -> 4
    "error" -> 3
    "working" -> 2
    "done" -> 1
    else -> 0
}

/**
 * The worst of a tab's panes' reports, [lead] (the lead pane's own) first and then [panes] in the tab's layout order, taken
 * as the core takes the worst record of one terminal (`worstActivity`): the most urgent state, and of two panes in the same
 * state the one that reported it first, a report without a time giving way to one with a time. That pane's report is the
 * tab's, its time, what it waits for and its progress with it (#790). A pane that is idle never replaces another.
 */
internal fun worstReport(lead: TileReport, panes: List<TileReport>): TileReport {
    var worst = lead
    for (pane in panes) {
        val rank = activityRank(pane.activity)
        if (rank == 0 || rank < activityRank(worst.activity)) continue
        val before = worst.since
        val reportedFirst = pane.since?.let { at -> before == null || at < before } == true
        if (pane.activity != worst.activity || reportedFirst) worst = pane
    }
    return worst
}

/** What a tab's row is derived by ([row]): the tab's values and the arguments the row takes. */
private data class RowKey(val tab: TabInfo, val session: String, val shown: Boolean, val pane: Boolean, val others: PanePrograms)

/**
 * [this] tab as the sidebar's row of [session], derived once per state ([UiState.memo], #358): every consumer of
 * the state gets the same row. A row that is one [pane] of a tab ([paneRow]) is a terminal before the server reports
 * its program: only a tab is named "Tab" then (#181). A tab's tile shows the worst of its panes' reports
 * ([worstPaneReport], #790), which a pane of its own has no other pane to compare with.
 */
private fun TabInfo.row(state: UiState, session: String, shown: Boolean, pane: Boolean = false, others: PanePrograms = PanePrograms()): TabRow =
    state.memo.getOrPut(RowKey(this, session, shown, pane, others)) {
        derivedRow(session, shown, pane, others.visible.map { it.hint }, if (pane) null else state.worstPaneReport(session, this), others)
    }

/** The row of [this] tab of [session], as the sidebar lists it, for a caller that keeps no state to memo it in: a Rex
 *  action's mark reads it (#804), and marks it as the tab menu's Mark as Unread and Mark as Read do. */
internal fun TabInfo.actionRow(session: String): TabRow = derivedRow(session, shown = false, pane = false, others = emptyList())

/**
 * The row Activity's bookkeeping reads (#961): a tab's report as [ActivityReadState.activity] and [activityPriority]
 * take it, with the mark [activityMark] gives it and the worst of its panes' reports ([worstPaneReport], #790). It
 * deliberately skips what [derivedRow] does for the sidebar — the name's fallback chains, the Nerd Font and regex
 * scans, [otherPanePrograms] — because [observeActivity] builds it for every tab on every state and every report of a
 * connected remote. It carries each field those two read and is not for drawing: its name, folder, title and shown
 * are empty or false.
 */
internal fun TabInfo.activityRow(state: UiState, session: String): TabRow {
    val hint = programHint(icon, program)
    return TabRow(
        session = session, tab = id, name = "", folder = "", icon = hint, program = program, panes = panes,
        minimized = minimized, activity = activity, ownLabel = "", shown = false, since = since,
        indicator = activityMark(hint), block = block, terminalBlocks = terminalBlocks, kind = kind,
        others = emptyList(), progress = progress, pane = false, title = "",
        worst = state.worstPaneReport(session, this), resume = resume, resumeEligible = resumeEligible, glyph = glyph,
    )
}

/** [row] without the memo: for a caller that has no state to keep it in ([paneName], [displayName]). */
private fun TabInfo.derivedRow(session: String, shown: Boolean, pane: Boolean, others: List<String?>,
    worst: TileReport? = null, programs: PanePrograms = PanePrograms()): TabRow {
    // A blank program says no more than none does (a capsule named a pane so before #208).
    val executable = program.substringAfterLast('/').trim()
    val hint = programHint(icon, program)
    val agent = TabAgent.from(hint)
    val osc = if (titleIsLabel) "" else title.singleLine()
    val spinner = codexSpinner(hint, title, titleIsLabel)
    val subject = when (agent) {
        TabAgent.Codex -> {
            val stable = if (spinner == null) osc else osc.removeRange(spinner.range).trimEnd()
            stable.replaceFirst(CodexActionPrefix, "$1[ ! ] Action Required")
        }
        TabAgent.Omp -> osc.replaceFirst(OmpTitlePrefix, "")
        TabAgent.OpenCode -> osc.replaceFirst(OpenCodeTitlePrefix, "")
        else -> osc
    }
    val own = ownTabLabel(label)
    // A pane's given name ([TabInfo.givenName]) names the pane before its program does, as a tab's label names the tab
    // (#236), and keeps doing so while the program titles the terminal (#665); a tab with no label of its own takes
    // its lead pane's. The title stays the terminal's, so its signs (a Codex spinner) still show.
    val paneLabel = givenName.singleLine()
    // Codex's OSC title includes the thread and any action-required prefix. The
    // structured title can instead name a task, even when that thread is available.
    val reported = statusTitle.singleLine()
    // The name with its Nerd Font icons is the row's title (#670). The name leaves them out, for the places that
    // cannot draw them, and a text that is only icons gives way to the next, as an empty one does.
    fun named(clean: (String) -> String): String {
        val titles = (if (agent == TabAgent.Codex) listOf(subject, reported) else listOf(reported, subject)).map(clean)
        val topic = titles.firstOrNull {
            it.isNotEmpty() && agent?.matchesProgramName(it) != true &&
                (agent != TabAgent.Codex || !CodexActionPrefix.matches(it))
        }
        return clean(own).ifEmpty { clean(paneLabel) }.ifEmpty { topic.orEmpty() }.ifEmpty { clean(statusSummary.singleLine()) }
            .ifEmpty { titles.firstOrNull { it.isNotEmpty() }.orEmpty() }
            .ifEmpty { agent?.label.orEmpty() }.ifEmpty { executable.takeUnless(VersionName::matches).orEmpty() }
            // Only Rex's "shell" gets this far as a label: a given one named the row first ([paneLabel]).
            .ifEmpty { title.takeIf { titleIsLabel }?.singleLine()?.let(::ownTabLabel)?.let(clean).orEmpty() }.ifEmpty { if (program.isEmpty() && !pane) "Tab" else "Terminal" }
    }
    val display = named { it }
    val name = if (nerdFontIconRuns(display).isEmpty()) display else named(::withoutNerdFontIcons)
    val mark = activityMark(hint)
    return TabRow(session, id, name, cwd, hint, program, panes, minimized, activity, own, shown,
        since, mark, block, terminalBlocks, kind, others, progress, pane, display, worst, resume = resume, resumeEligible = resumeEligible, glyph = glyph, programs = programs, atPrompt = atPrompt)
}

/**
 * The mark a tab's own report draws ([derivedRow]'s and [activityRow]'s): what its program reported, else that it
 * reported itself idle, else Codex at work while its spinner turns in the [title] it reports. [hint] names its
 * program, as its icon does ([programHint]).
 */
private fun TabInfo.activityMark(hint: String?): TabIndicator? =
    reportMark(activity, kind) ?: when {
        reportedIdle -> TabIndicator.Idle
        codexSpinner(hint, title, titleIsLabel) != null -> TabIndicator.CodexActive
        else -> null
    }

/**
 * A server can choose an untrusted record. Neither a candidate nor eligibility guarantees a restart.
 * All pane lists and their accessibility descriptions use the same wording (#800).
 */
internal fun TabRow.resumeLine(): String? = resumeLine(resume, resumeEligible)
internal fun BlockInfo?.resumeLine(): String? = this?.let { resumeLine(it.resume, it.resumeEligible) }

private fun resumeLine(program: String, eligible: Boolean): String? =
    program.singleLine().takeIf { it.isNotEmpty() }?.let {
        if (eligible) "$it is eligible for automatic resume" else "$it is a resume candidate"
    }

/**
 * The Codex spinner in the [title] a pane reports whose program [hint] names Codex, which says Codex is at work while it
 * reports nothing; null for any other program, and for a title that is a label.
 */
private fun codexSpinner(hint: String?, title: String, titleIsLabel: Boolean): MatchResult? =
    if (TabAgent.from(hint) == TabAgent.Codex) CodexSpinner.find(if (titleIsLabel) "" else title.singleLine()) else null

/** What names a pane's program: its [icon] hint, else its [program]'s file name; null when neither says. */
private fun programHint(icon: String?, program: String): String? =
    (icon ?: program.substringAfterLast('/')).takeUnless { it.isBlank() || VersionName.matches(it) }

/**
 * What runs in the pane [this] describes, as a close's question names it; null when it is not known. The icon names
 * what the pane last reported, and a report that is over outlives its program: Rex keeps it through every later command.
 * Then the program in front is the one, unless that is a version number, as macOS calls Claude Code's.
 */
private fun BlockInfo.running(): String? {
    val over = activity == "done" || activity == "error" || reportedIdle
    return if (over) programHint(null, program) ?: icon.takeIf { program.isNotBlank() } else programHint(icon, program)
}

/**
 * What the panes of [row] beside its lead one run: as [state] says of the shown session's ([running]), else as
 * [TabRow.others] names them, which the core asks only what they run (#226).
 */
private fun othersRunning(state: UiState, row: TabRow): List<String?> = row.others.mapIndexed { i, program ->
    val pane = row.programs.visible.getOrNull(i)?.block?.let(state.blocks::get)
    if (pane != null) pane.running() else program
}

/** A slot remains in the stack even when the pane or its program is not yet known. */
data class PaneProgram(val block: String?, val hint: String?, val glyph: String?)

/** Visible siblings in layout order, plus minimized programs that can report but never add a layer. */
data class PanePrograms(
    val visible: List<PaneProgram> = emptyList(),
    val leadIndex: Int = 0,
    val minimized: List<PaneProgram> = emptyList(),
)

private fun otherPanePrograms(state: UiState, w: WindowInfo, lead: String?): PanePrograms {
    fun program(id: String): PaneProgram {
        val info = state.blocks[id]
        return PaneProgram(id, info?.let { programHint(it.icon, it.program) }, info?.glyph)
    }
    val blocks = tabBlocks(w)
    val index = blocks.indexOf(lead).coerceAtLeast(0)
    return PanePrograms(blocks.filterIndexed { i, _ -> i != index }.map(::program), index, w.minimizedBlocks.map(::program))
}

private fun otherPanePrograms(state: UiState, session: String, tab: TabInfo): PanePrograms {
    if (session == state.session) {
        val window = state.windows.firstOrNull { it.id == tab.id } ?: return PanePrograms()
        return otherPanePrograms(state, window, tab.block)
    }
    // A followed tab carries its own layout. terminalBlocks also includes hidden panes and skips
    // non-terminals, so it cannot be zipped with these two arrays.
    val order = (tab.layout?.blocks().orEmpty() + tab.floating.map { it.block }).distinct()
    val index = order.indexOf(tab.block).coerceAtLeast(0)
    val blocks = order.filterIndexed { i, _ -> i != index }
    val count = minOf((tab.panes - 1).coerceAtLeast(0), maxOf(tab.others.size, tab.otherGlyphs.size, blocks.size))
    return PanePrograms(List(count) { i ->
        PaneProgram(blocks.getOrNull(i), programHint(tab.others.getOrNull(i), ""), tab.otherGlyphs.getOrNull(i))
    }, index)
}

/**
 * [TabRow.worst] of the tab [tab] of the shown [session] (#790): its panes' reports as the state lists them, the drawn
 * ones in layout order and the minimized ones after, folded over the lead pane's own by [worstReport]. Null when the
 * lead pane's own is the worst, and when the state does not describe the tab's panes: a tab of a session that is not
 * shown, whose other panes the core asks only what they run (#226), keeps its lead pane's report, and
 * [ActivityReadState]'s records of its panes' reports are all its tile has of them.
 */
private fun UiState.worstPaneReport(session: String, tab: TabInfo): TileReport? {
    if (session != this.session) return null
    val w = windows.firstOrNull { it.id == tab.id } ?: return null
    val lead = paneReport(tab.block, programHint(tab.icon, tab.program), tab.title, tab.titleIsLabel, tab.activity, tab.since, tab.kind, tab.progress)
    val panes = (tabBlocks(w) + w.minimizedBlocks).distinct().filter { it != tab.block }.mapNotNull { id ->
        blocks[id]?.let { paneReport(id, programHint(it.icon, it.program), it.title, it.titleIsLabel, it.activity, it.since, it.kind, it.progress) }
    }
    return worstReport(lead, panes).takeIf { it.block != tab.block }
}

/**
 * The report of the pane [block] for a tab's tile (#790): what its program reported, with the mark the tile draws for it,
 * or, while Codex's spinner turns in its [title] and it reports nothing, work without a time, marked as the lead pane's
 * mark reads it ([derivedRow]). [hint] names its program, as a tab's icon names its lead pane's.
 */
private fun paneReport(block: String?, hint: String?, title: String, titleIsLabel: Boolean, activity: String, since: Long?,
    kind: String?, progress: Int?): TileReport {
    val reported = reportMark(activity, kind)
    if (reported != null || codexSpinner(hint, title, titleIsLabel) == null) return TileReport(block, activity, since, kind, progress, reported)
    return TileReport(block, "working", null, kind, progress, TabIndicator.CodexActive)
}

internal fun WindowInfo.row(state: UiState, session: String, shown: Boolean): TabRow {
    val lead = leadBlock(state, this)
    val info = lead?.let(state.blocks::get)
    return TabInfo(id, label, icon, panes = tabBlocks(this).size, minimized = minimized, block = lead,
        terminalBlocks = (tabBlocks(this) + minimizedBlocks).distinct(),
        program = info?.program.orEmpty(), title = info?.title.orEmpty(), cwd = info?.cwd.orEmpty(),
        activity = info?.activity ?: "idle", since = info?.since, statusTitle = info?.statusTitle.orEmpty(),
        kind = info?.kind, reportedIdle = info?.reportedIdle == true, titleIsLabel = info?.titleIsLabel == true, givenName = info?.givenName.orEmpty(),
        statusSummary = info?.statusSummary.orEmpty(), progress = info?.progress, glyph = glyph,
        atPrompt = tabBlocks(this).let { drawn -> drawn.isNotEmpty() && drawn.all { state.blocks[it]?.atPrompt == true } })
        .row(state, session, shown, others = otherPanePrograms(state, this, lead))
}

/**
 * [block] of [this] tab as a row of its own, as if it were the tab's only pane: named, marked and read by its own
 * label (#236), program, title and report, with no label of the tab's. The caption's minimap names and marks a hidden pane so.
 */
internal fun WindowInfo.paneRow(state: UiState, session: String, block: String): TabRow =
    state.blocks[block].asPane(id, block).row(state, session, shown = false, pane = true)

/** [this] block as a tab [tab] of the one pane [block] ([paneRow]), with no label of the tab's. */
private fun BlockInfo?.asPane(tab: String, block: String?): TabInfo =
    TabInfo(tab, icon = this?.icon, block = block, terminalBlocks = listOfNotNull(block),
        program = this?.program.orEmpty(), title = this?.title.orEmpty(), cwd = this?.cwd.orEmpty(),
        activity = this?.activity ?: "idle", since = this?.since, statusTitle = this?.statusTitle.orEmpty(),
        kind = this?.kind, reportedIdle = this?.reportedIdle == true, titleIsLabel = this?.titleIsLabel == true, givenName = this?.givenName.orEmpty(),
        statusSummary = this?.statusSummary.orEmpty(), progress = this?.progress, resume = this?.resume.orEmpty(),
        resumeEligible = this?.resumeEligible == true, glyph = this?.glyph, atPrompt = this?.atPrompt == true)

/**
 * What a pane whose block is [info] is called on its own, by one rule wherever one pane is named (#208): its row's
 * name ([paneRow]), with no label of its tab's. That is the name someone gave it ([BlockInfo.givenName]), else what its
 * program reports (its title or its status), else the agent's or the program's name, else "Terminal" (#181, #198).
 * It needs the live block, with its title: not the steady state's. The minimap's picker, its covered panes' row, the
 * palette, the hardware keys' pane picker, the close question, a move's ghost and a minimized pane's capsule say it.
 */
internal fun paneName(info: BlockInfo?): String = info.asPane("", null).derivedRow("", shown = false, pane = true, others = emptyList()).name

/** The name the sidebar shows for [this] tab of [session]: never the server's ID-made label. */
internal fun TabInfo.displayName(session: String): String = derivedRow(session, shown = false, pane = false, others = emptyList()).name

/** Also used by the command palette, which lists every window in the selected session. */
fun tabTitle(state: UiState, w: WindowInfo): String = w.row(state, state.session.orEmpty(), w.id == state.window).name

/** The name [tab] of [session], any session of [state], has in its sidebar row (a home-screen shortcut's notice, #545). */
internal fun tabName(state: UiState, session: String, tab: TabInfo): String = tab.row(state, session, tab.active).name

/** The illuminated dot advances at a fixed interval while the mark is animated. */
internal const val DotIntervalMs = 220

/** Crossfade neighbouring dots, including the transition from the last dot to the first. */
internal fun workingDotAlpha(phase: Float, index: Int): Float {
    val distance = kotlin.math.abs(phase - index)
    val weight = (1f - minOf(distance, 3f - distance)).coerceIn(0f, 1f)
    val eased = weight * weight * (3f - 2f * weight)
    return .45f + .55f * eased
}

internal fun TabRow.reportAge(nowMs: Long): String? = since?.takeUnless { activity == "idle" }?.let { reportAge(it, nowMs) }

internal fun reportAge(reportMs: Long, nowMs: Long): String? {
    if (reportMs > nowMs) return null
    val elapsedMs = nowMs - reportMs
    if (elapsedMs < 0) return null
    val seconds = elapsedMs / 1_000
    val minutes = seconds / 60
    val hours = minutes / 60
    val duration = when {
        hours >= 24 -> "${hours / 24}d ${hours % 24}h"
        hours > 0 -> "${hours}h ${minutes % 60}m"
        minutes > 0 -> "${minutes}m ${seconds % 60}s"
        else -> "${seconds}s"
    }
    return "$duration since report"
}

/**
 * The second line of a tab's row: what its status [mark] says ([TabIndicator.description]), the
 * time since its report ([age], [TabRow.reportAge]) and its [folder], those of them that are
 * there, joined by " · ". Null when none is. The words are the mark's own, of the mark the row
 * draws ([TabRow.indicatorWhile]), so the line and the mark beside it cannot say two things: the
 * mark's shape and colour alone do not say which state it is.
 */
internal fun tabRowSubtitle(mark: TabIndicator?, age: String?, folder: String): String? =
    listOfNotNull(mark?.description, age, folder.ifEmpty { null }).joinToString(" · ").ifEmpty { null }

/**
 * The tab the panes show: the one the state's top level names, else (before it names one) the
 * tab its session marks active, else the first. Null while no session is shown.
 */
fun shownTabId(state: UiState): String? {
    val session = state.session ?: return null
    return state.window
        ?: state.sessions.firstOrNull { it.id == session }?.tabs?.firstOrNull { it.active }?.id
        ?: state.windows.firstOrNull()?.id
}

/**
 * The groups under a remote's row, in the server's order: every session with every one of its
 * tabs, a tab with several panes as one row. A session whose tabs are not known, or that has
 * none, is its header alone. A row is the shown one only on the [active] remote, in the session
 * and tab its panes show ([shownTabId]). A session in [collapsed] keeps its header and shows no
 * rows. While [activityOnly] or [query] is on, a row shows only when a pane of the tab works or waits, by the tab's
 * report ([TabRow.tileReport]) unless [activeReport] says otherwise, and when its name or folder holds the query, and
 * a session without such a row hides.
 */
fun sessionGroups(state: UiState, active: Boolean, collapsed: Set<String>, activityOnly: Boolean, query: String,
    activeReport: (TabRow) -> Boolean = { it.tileReport.activity != "idle" || it.tileReport.mark == TabIndicator.CodexActive },
): List<SessionGroup> {
    val text = query.trim()
    val filtering = activityOnly || text.isNotEmpty()
    val shownTab = if (active) shownTabId(state) else null
    return state.sessions.mapNotNull { s ->
        val rows = s.tabs.orEmpty()
            .map { it.row(state, s.id, shown = s.id == state.session && it.id == shownTab, others = otherPanePrograms(state, s.id, it)) }
            .filter { row ->
                (!activityOnly || activeReport(row)) &&
                    (text.isEmpty() || row.name.contains(text, true) || row.folder.contains(text, true) ||
                        row.program.contains(text, true) || TabAgent.from(row.icon)?.label?.contains(text, true) == true)
            }
        if (filtering && rows.isEmpty()) return@mapNotNull null
        val folded = s.id in collapsed
        SessionGroup(s.id, s.label.ifEmpty { "Session" }, folded, s.tabs?.size, if (folded) emptyList() else rows)
    }
}

/** Whether a tab's row draws the dot of news the user has not seen: what lights the dot on the eye. */
internal fun wantsAttention(activity: TabActivity): Boolean = activity.badge != null

/**
 * The words the waiting program of [row] reports with its state (OSC 7501 `msg`), for its title
 * place to run ([showsTicker]): from the pane the tile draws ([block], the `TabActivity.block` its
 * mark, badge and time came from), while that pane waits for the user. A pane other than the lead
 * is read from its block, which only the shown session's state carries (#790); else from the
 * tab's session's list, else, for the selected session, from its lead block. Null without words,
 * and when they are the name the row already shows.
 */
internal fun tabMessage(state: UiState, row: TabRow, block: String?): String? {
    if (block == null) return null
    val waiting = waitingWords(state, row, block) ?: return null
    return waiting.singleLine().takeIf { it.isNotEmpty() && it != row.name }
}

/**
 * The words the pane [block] of [row] reports while it waits for the user, from its block for a pane other than the
 * lead one, else from the tab's session's list, else from the state's own block; null when that pane is not waiting or
 * the state does not carry it.
 */
private fun waitingWords(state: UiState, row: TabRow, block: String): String? {
    if (block != row.block) return state.blocks[block]?.takeIf { it.activity == "blocked" }?.statusSummary
    // The lead pane's own report says whether it waits, as before; its words come from the tab's session's list, else
    // from the state's own block.
    if (row.activity != "blocked") return null
    val tab = state.sessions.firstOrNull { it.id == row.session }?.tabs?.firstOrNull { it.id == row.tab }
    if (tab != null) return tab.statusSummary
    return row.block?.takeIf { row.session == state.session }?.let { state.blocks[it] }?.statusSummary
}

/**
 * The tab [tab] of [session] as the state knows it now: from its session's list, else (while
 * that list is not known) from the state's top level, which describes the selected session and
 * arrives first. Null when the session or the tab is not there.
 */
fun tabOf(state: UiState, session: String, tab: String): TabRow? {
    val s = state.sessions.firstOrNull { it.id == session } ?: return null
    val shown = session == state.session && tab == shownTabId(state)
    s.tabs?.let { tabs -> return tabs.firstOrNull { it.id == tab }?.let { it.row(state, session, shown, others = otherPanePrograms(state, session, it)) } }
    if (session != state.session) return null
    return state.windows.firstOrNull { it.id == tab }?.row(state, session, shown)
}

/** The tab the panes show, as [tabOf] knows it: what the palette's tab commands act on. Null without one. */
fun shownTab(state: UiState): TabRow? {
    val session = state.session ?: return null
    val w = state.windows.firstOrNull { it.id == state.window } ?: state.windows.firstOrNull() ?: return null
    return w.row(state, session, shown = true)
}

/**
 * How many tabs [session] has: its own list when that is known, else, for the selected session,
 * the tabs of the state's top level. Null when neither says, or the session is not listed.
 */
fun sessionTabs(state: UiState, session: String): Int? = knownTabs(state, session)?.size

/** The ids of [session]'s tabs where [sessionTabs] says how many there are; null where it does not. */
private fun knownTabs(state: UiState, session: String): List<String>? {
    val s = state.sessions.firstOrNull { it.id == session } ?: return null
    return s.tabs?.map { it.id } ?: if (session == state.session) state.windows.map { it.id }.ifEmpty { null } else null
}

/** The ids of [session]'s tabs in the server's order, whatever a filter hides; empty when the session or its tabs are not known. */
fun sessionTabOrder(state: UiState, session: String): List<String> =
    state.sessions.firstOrNull { it.id == session }?.tabs?.map { it.id }.orEmpty()

/**
 * Whether the session [session] shown in [state] is one whose tabs are known and empty: it has no
 * tab, and its view is not still on its way. A session whose tabs are not known yet also shows
 * nothing, but its row may still come; one whose tabs are known and empty is shown as itself
 * ([shownPlace]), and the overview's row is its New Tab card there (#520, D5).
 */
fun sessionWithoutTabs(state: UiState, session: String?): Boolean =
    session != null && state.windows.isEmpty() && state.sessions.firstOrNull { it.id == session }?.tabs?.isEmpty() == true

/** Only this remote's scoped session list can supply either end of a transfer. */
internal fun canTransferTab(state: UiState, session: String, tab: String): Boolean =
    state.canTransferWindow && state.status == "connected" && state.sessions.size > 1 &&
        state.sessions.firstOrNull { it.id == session }?.tabs?.any { it.id == tab } == true

internal fun transferDestinations(state: UiState, session: String, tab: String): List<SessionInfo> =
    if (canTransferTab(state, session, tab)) state.sessions.filter { it.id != session } else emptyList()

/** What a tap on a session's header does. */
enum class HeaderTap { Collapse, Select }

/**
 * A header with tabs under it folds them away, and shows them again. One without (its tabs are
 * not known, or it has none) selects its session: no row of it is there to tap.
 */
fun headerTap(group: SessionGroup): HeaderTap = if ((group.tabs ?: 0) > 0) HeaderTap.Collapse else HeaderTap.Select

/** What a tap on a remote's row does ([RemoteTapRules.remoteTap]). [code] is what crosses JNI (`Tap` in `sidebar/RemoteTap.zig`). */
enum class RemoteTap(val code: Int) {
    /** Nothing: the removed active remote. */
    None(0),
    /** Fold or unfold what is listed under the row, as a session's header does. */
    Collapse(1),
    /** Select the remote: nothing is listed under it, and the workspace shows its connection or its question. */
    Select(2);

    companion object {
        /** The tap a code stands for; an unknown one is [None]. */
        fun ofCode(code: Int) = entries.firstOrNull { it.code == code } ?: None
    }
}

/**
 * What a remote's row stands for, as [RemoteTapRules.remoteTap] reads it: its connection is up ([connected]), the
 * sessions it lists when unfolded with the filter's text ([listed]), its SSH login waits for an answer
 * ([needsAnswer]), and it is the removed active remote ([removed]).
 */
data class RemoteRowFacts(val connected: Boolean, val listed: Int, val needsAnswer: Boolean, val removed: Boolean)

/** What the line under a remote's row shows when it lists no session ([RemoteTapRules.emptyRow]). [code] is what crosses JNI. */
enum class EmptyRow(val code: Int) {
    /** No line. */
    None(0),
    /** The New Session button ([newSessionDescription]). */
    NewSession(1),
    /** "No matching tab": the filter hides every session. */
    NoMatch(2);

    companion object {
        /** The line a code stands for; an unknown one is [None]. */
        fun ofCode(code: Int) = entries.firstOrNull { it.code == code } ?: None
    }
}

/**
 * What the line under a remote reads ([RemoteTapRules.emptyRow]): its connection is up ([connected]), its row is folded
 * ([folded]), the sessions the server lists ([sessions]), those the filter leaves ([listed]), and the filter has text
 * ([filtering]).
 */
data class EmptyRowFacts(val connected: Boolean, val folded: Boolean, val sessions: Int, val listed: Int, val filtering: Boolean)

/**
 * The sidebar's remote row rules. The app's are the core's ([NativeRemoteTapRules]); a JVM test, which cannot load the
 * core, gives one that answers as the test chose.
 */
interface RemoteTapRules {
    /** What a tap on the row of a remote with [facts] does. */
    fun remoteTap(facts: RemoteRowFacts): RemoteTap
    /** What the line under a remote with [facts] shows. */
    fun emptyRow(facts: EmptyRowFacts): EmptyRow
}

/** The core's sidebar rules ([io.github.yhzion.velo.SidebarNative]). */
object NativeRemoteTapRules : RemoteTapRules {
    override fun remoteTap(facts: RemoteRowFacts) = RemoteTap.ofCode(
        io.github.yhzion.velo.SidebarNative.remoteTap(facts.connected, facts.listed, facts.needsAnswer, facts.removed))
    override fun emptyRow(facts: EmptyRowFacts) = EmptyRow.ofCode(
        io.github.yhzion.velo.SidebarNative.emptyRow(facts.connected, facts.folded, facts.sessions, facts.listed, facts.filtering))
}

/** Shells: a tab that holds one of these and nothing else has only its history to lose. */
private val Shells = setOf("sh", "bash", "zsh", "fish", "dash", "ksh", "csh", "tcsh", "nu", "pwsh")

/** Whether [program] (a file name, a path or a login shell's `-zsh`) is a shell. "" is not: it means the program is not known. */
fun isShell(program: String): Boolean = program.substringAfterLast('/').removePrefix("-").lowercase() in Shells

/**
 * What a tab of one pane still holds besides its shell, as far as the app knows: the read state follows
 * program reports, not every byte. It was marked unread by hand ([marked]), or the app shows a report of it that
 * waits for an answer ([waiting]), works, as a job in the background does while its shell is at the prompt
 * ([working]), finished ([result]) or failed ([error]), whether that was seen or not.
 */
data class UnreadOutput(val marked: Boolean = false, val waiting: Boolean = false, val working: Boolean = false,
    val result: Boolean = false, val error: Boolean = false)

/** [UnreadOutput] of [row]'s lead pane as [readState] knows it. */
internal fun unreadOutput(row: TabRow, readState: ActivityReadState): UnreadOutput {
    val reports = row.block?.let { readState.reports(PaneAddress(row.session, row.tab, it), row.activity) }.orEmpty()
    return UnreadOutput(marked = readState.manual.includes(row), waiting = "blocked" in reports, working = "working" in reports,
        result = "done" in reports, error = "error" in reports)
}

/** [names] as a sentence's list: "vim", "vim and htop", "vim, python3 and htop". */
private fun spoken(names: List<String>): String =
    if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()

/**
 * What to ask before closing the tab [name], whose lead pane runs [program], which draws
 * [panes] panes and may have [minimized] ones besides; null when there is nothing to say of it. That is
 * only when it is known to hold nothing but a shell: one drawn pane, none minimized, a shell
 * [atPrompt], no mark and no report that the app shows ([unread]). Whether the close asks at all is
 * [closeAsks]'s to say. It says when the lead pane runs anything
 * else, when what it runs is not known ("": the core has not learned it, or could not; a shell not
 * at its prompt may run a script), when
 * there are more panes and when a pane is minimized (it runs unseen). The programs of the
 * lead pane and of the [others] it draws are named, but not a shell, and not one that is not
 * known (null). With a minimized pane no number of panes is named: how many are minimized is
 * not known. A tab that draws nothing and has nothing minimized is asked about too: what it
 * holds is not known.
 */
fun closeTabQuestion(name: String, program: String, panes: Int, minimized: Boolean,
    others: List<String?> = emptyList(), unread: UnreadOutput = UnreadOutput(), atPrompt: Boolean = true,
): String? {
    val programs = programNames(listOf(program) + others)
    val running = when {
        programs.isEmpty() -> null
        programs.size > 1 -> "${spoken(programs)} are still running"
        name == program && programs == listOf(program) -> "It is still running"
        else -> "${programs[0]} is still running"
    }
    val holds = listOfNotNull("working".takeIf { unread.working }, "marked unread".takeIf { unread.marked },
        "waiting for an answer".takeIf { unread.waiting }, "showing a result".takeIf { unread.result }, "showing an error".takeIf { unread.error })
    // What works or waits says by itself that a program runs.
    val unknown = (program.isEmpty() || !atPrompt) && !unread.working && !unread.waiting
    return when {
        minimized -> if (running != null) "Close $name? $running, and so are its minimized panes." else "Close $name? Its minimized panes are still running."
        panes <= 0 -> "Close $name? It may be running a program."
        running != null -> if (panes > 1) "Close $name? $running, and its $panes panes will end." else "Close $name? $running."
        panes > 1 -> "Close $name? Its $panes panes will end."
        holds.isEmpty() -> if (unknown) "Close $name? It may be running a program." else null
        else -> "Close $name? It is ${spoken(holds)}, and ${if (unknown) "it may be running a program" else "its shell will end"}."
    }
}

/** [programs] as a question names what still runs: not a shell, not one not known (null or ""), and each on one line, since a host writes it. */
private fun programNames(programs: List<String?>): List<String> =
    programs.mapNotNull { it?.singleLine() }.filter { it.isNotEmpty() && !isShell(it) }.distinct()

/** [names] as [spoken] says them, or its first three and how many more: "vim, htop, less and 2 more". */
private fun spokenShort(names: List<String>): String =
    if (names.size <= 3) spoken(names) else names.take(3).joinToString(", ") + " and ${names.size - 3} more"

/** What [programs] still run, as [closeTabQuestion] names them ([programNames]). */
private fun stillRunning(programs: List<String?>): String? {
    val named = programNames(programs)
    return when {
        named.isEmpty() -> null
        named.size == 1 -> "${named[0]} is still running"
        else -> "${spokenShort(named)} are still running"
    }
}

/**
 * What to ask before Close Other Tabs closes the tabs [others] (#663): them by name, each in “ ” (a name is free text
 * and may hold a comma or "and"), and the programs they still run and their minimized panes as [closeTabQuestion]
 * names them. Null when there is no other tab.
 */
fun closeOtherTabsQuestion(others: List<TabRow>): String? {
    if (others.isEmpty()) return null
    val names = spokenShort(others.map { "“${it.name}”" })
    val what = if (others.size == 1) "the other tab, $names" else "the ${others.size} other tabs, $names"
    val running = stillRunning(others.flatMap { listOf(it.program) + it.others })
    val minimized = if (others.size == 1) "its minimized panes" else "their minimized panes"
    return when {
        others.none { it.minimized } -> if (running != null) "Close $what? $running." else "Close $what?"
        running != null -> "Close $what? $running, and so are $minimized."
        else -> "Close $what? ${minimized.replaceFirstChar(Char::uppercase)} are still running."
    }
}

/**
 * What to ask before Close Other Panes closes the other panes of a tab (#663), given what each of them runs
 * ([programs], one per pane, null where it is not known): how many, and the programs still running, a shell not
 * among them. [minimized] of them sit in minimized layers and run unseen: how many is said, as [closeOtherTabsQuestion]
 * says a tab's minimized panes. Null when there is no other pane.
 */
fun closeOtherPanesQuestion(programs: List<String?>, minimized: Int = 0): String? {
    if (programs.isEmpty()) return null
    val one = programs.size == 1
    val what = if (one) "the other pane" else "the ${programs.size} other panes"
    val running = stillRunning(programs)
    val end = if (one) "its process will end" else "their processes will end"
    val unseen = when {
        minimized <= 0 -> null
        one -> "it is minimized"
        minimized == 1 -> "1 of them is minimized"
        else -> "$minimized of them are minimized"
    }
    return when {
        unseen == null -> "Close $what? ${running ?: end.replaceFirstChar(Char::uppercase)}."
        running != null -> "Close $what? $running, and $unseen."
        else -> "Close $what? ${unseen.replaceFirstChar(Char::uppercase)}, and $end."
    }
}

/** The tabs of [session] but [keep], in the session's order; null when [keep] is not one of them. */
internal fun otherTabs(state: UiState, session: String, keep: String): List<TabRow>? {
    val ids = sessionTabOrder(state, session).ifEmpty { if (session == state.session) state.windows.map { it.id } else emptyList() }
    return if (keep in ids) ids.filter { it != keep }.mapNotNull { tabOf(state, session, it) } else null
}

/** The panes of [w] but [keep], drawn or minimized; null when [keep] is not one of them. */
internal fun otherPanes(w: WindowInfo, keep: String): List<String>? {
    val blocks = (tabBlocks(w) + w.minimizedBlocks).distinct()
    return if (keep in blocks) blocks - keep else null
}

/**
 * What to ask before closing a session: how many tabs end with it. [tabs] null means
 * they are not known, so no number is claimed; 0 is a session that really has none.
 */
fun closeSessionQuestion(label: String, tabs: Int?): String = when (tabs) {
    null -> "Close $label? Every tab in it will end."
    0 -> "Close $label? It has no tabs."
    1 -> "Close $label? 1 tab will end."
    else -> "Close $label? $tabs tabs will end."
}

/** What closing a session's last tab does (Workspace › Tabs & splits › Session on last tab closed, #661); kept on this phone only. */
enum class LastTabClose(
    /** The value kept in the settings. */
    val saved: String,
    /** The label on the control. */
    val label: String,
) {
    KeepSession("keep", "Keep"), CloseSession("close", "Close");

    companion object {
        /** The choice a saved value stands for; a missing or unknown one is [KeepSession]. */
        fun parse(value: String?): LastTabClose = entries.firstOrNull { it.saved == value } ?: KeepSession
    }
}

/**
 * How long a close is held for Undo Close (Appearance › Interface › Undo Close lasts, #793); kept on this phone only
 * and sent to each core as `undoCloseSecs`. Rex's range, Off to 5 minutes, at the steps it offers; [Default] is a
 * minute, as every close asked before there was a setting.
 */
enum class UndoCloseLasts(
    /** The value kept in the settings. */
    val saved: String,
    /** The label on the control. */
    val label: String,
    /** The seconds the server is asked to hold a close for; 0 is Off. */
    val secs: Int,
) {
    Off("off", "Off", 0),
    Seconds30("30s", "30 seconds", 30),
    Minute("1m", "1 minute", 60),
    Minutes2("2m", "2 minutes", 120),
    Minutes5("5m", "5 minutes", 300);

    companion object {
        val Default = Minute

        /** The choice a saved value stands for; a missing or unknown one is [Default]. */
        fun parse(value: String?): UndoCloseLasts = entries.firstOrNull { it.saved == value } ?: Default
    }
}

/**
 * Whether a close asks first (Settings › Interface › Confirm before closing, #1333); kept on this phone only. Rex's
 * choices and its default. [closeAsks] says what each of them asks about.
 */
enum class ConfirmClose(
    /** The value kept in the settings. */
    val saved: String,
    /** The label on the control. */
    val label: String,
) {
    Never("never", "Never"), Automatic("automatic", "Automatic"), Always("always", "Always");

    companion object {
        val Default = Automatic

        /** The choice a saved value stands for; a missing or unknown one is [Default]. */
        fun parse(value: String?): ConfirmClose = entries.firstOrNull { it.saved == value } ?: Default
    }
}

/**
 * What a person's close of the tab [tab] of [session] acts on. With [lastTab] at [LastTabClose.CloseSession] the
 * session's only tab, as the state knows it now, stands for its session: where the close asks ([closeAsks]), it asks
 * the session's question ([closeSessionQuestion]). Otherwise, and when the session's tabs are not known, it is the tab.
 */
fun tabCloseTarget(state: UiState, session: String, tab: String, lastTab: LastTabClose): CloseTarget {
    if (lastTab == LastTabClose.CloseSession && knownTabs(state, session) == listOf(tab)) return CloseTarget.Session(session)
    return CloseTarget.Tab(session, tab)
}

/** What a close acts on, by its ids: a pane, a tab of a session, or a session. */
sealed interface CloseTarget {
    data class Pane(val block: String) : CloseTarget
    data class LastPane(val session: String, val tab: String, val block: String) : CloseTarget
    data class Tab(val session: String, val tab: String) : CloseTarget
    data class Session(val session: String) : CloseTarget
    /** Every tab of [session] but [tab] (#663). */
    data class OtherTabs(val session: String, val tab: String) : CloseTarget
    /** Every pane of the tab [tab] of [session] but [block] (#663). */
    data class OtherPanes(val session: String, val tab: String, val block: String) : CloseTarget
}

/**
 * What an open close dialog asks about [target], from the state as it is now: counts and
 * programs follow what other clients do while it is open. The dialog closes by itself when
 * the target is gone, becomes the last pane of its tab, or (a pane) its connection is lost:
 * nothing could be closed then. A close that would now go unasked ([closeAsks]) is
 * still asked about, since the dialog is open, with nothing claimed of a tab that holds only
 * an idle shell. [unread] says what may be unread in a tab's row ([unreadOutput]).
 */
fun closeQuestion(state: UiState, target: CloseTarget, unread: (TabRow) -> UnreadOutput = { UnreadOutput() }): String? = when (target) {
    is CloseTarget.Pane -> state.blocks[target.block]
        ?.takeIf {
            state.status == "connected" && state.windows.any { window ->
                val blocks = tabBlocks(window)
                target.block in blocks && blocks.size > 1
            }
        }
        ?.let { "Close ${paneName(it)}? Its process will end." }
    is CloseTarget.LastPane -> state.windows.firstOrNull { it.id == target.tab }
        ?.takeIf {
            state.status == "connected" && state.session == target.session &&
                !it.minimized && tabBlocks(it).singleOrNull() == target.block
        }
        ?.let { "Close this tab? Its pane and process will end." }
    is CloseTarget.Tab -> tabOf(state, target.session, target.tab)
        ?.let { closeTabQuestion(it.name, it.program, it.panes, it.minimized, othersRunning(state, it), unread(it), it.atPrompt) ?: "Close ${it.name}?" }
    is CloseTarget.Session -> state.sessions.firstOrNull { it.id == target.session }
        ?.let { closeSessionQuestion(it.label.ifEmpty { "Session" }, sessionTabs(state, it.id)) }
    is CloseTarget.OtherTabs -> state.takeIf { it.status == "connected" }
        ?.let { otherTabs(it, target.session, target.tab) }
        ?.let { others -> closeOtherTabsQuestion(others.map { it.copy(others = othersRunning(state, it)) }) }
    is CloseTarget.OtherPanes -> state.windows.firstOrNull { it.id == target.tab }
        ?.takeIf { state.status == "connected" && state.session == target.session }
        ?.let { w ->
            otherPanes(w, target.block)?.let { others ->
                val drawn = tabBlocks(w)
                closeOtherPanesQuestion(others.map { state.blocks[it]?.running() }, others.count { it !in drawn })
            }
        }
}

/**
 * Whether the close of [target] is asked about first, with Confirm before closing at [confirm] (#1333): Never asks about
 * none and Always about every one. Automatic closes at once only what Undo Close can bring back and what is known to
 * hold nothing but idle shells ([holdsIdleShells]). An undo brings back no more than one of several tabs or panes
 * ([closedNoticeText]), and the server holds no session without a tab. Whatever [state] does not say is asked about, and
 * so is everything while the remote is not connected: the state then says what was so.
 */
internal fun closeAsks(confirm: ConfirmClose, state: UiState, target: CloseTarget, readState: ActivityReadState): Boolean = when (confirm) {
    ConfirmClose.Never -> false
    ConfirmClose.Always -> true
    ConfirmClose.Automatic -> state.status != "connected" || closedNoticeText(state, target) == null ||
        endingRows(state, target).let { rows -> rows.isNullOrEmpty() || rows.any { it == null || !holdsIdleShells(state, it, readState) } }
}

/**
 * The rows of what the close of [target] ends: its tabs', or a pane's own ([paneRow]). Null, or a null row, where the
 * state does not say: a session whose tabs are not known, or a minimized pane, which runs unseen.
 */
private fun endingRows(state: UiState, target: CloseTarget): List<TabRow?>? = when (target) {
    is CloseTarget.Pane -> state.windows.firstOrNull { target.block in tabBlocks(it) }
        ?.let { listOf(it.paneRow(state, state.session.orEmpty(), target.block)) }
    is CloseTarget.LastPane -> listOf(tabOf(state, target.session, target.tab))
    is CloseTarget.Tab -> listOf(tabOf(state, target.session, target.tab))
    is CloseTarget.Session -> knownTabs(state, target.session)?.map { tabOf(state, target.session, it) }
    is CloseTarget.OtherTabs -> otherTabs(state, target.session, target.tab)
    is CloseTarget.OtherPanes -> state.windows.firstOrNull { it.id == target.tab }?.let { w ->
        otherPanes(w, target.block)?.takeIf { tabBlocks(w).containsAll(it) }?.map { w.paneRow(state, target.session, it) }
    }
}

/**
 * Whether every pane of [row] is known to hold an idle shell, so that its close loses only their history (#1333): each
 * is at its prompt, none is minimized, nothing is marked unread, and the app shows no report of any
 * ([ActivityReadState.reports]). The prompt does not say it alone: a job in the background works on behind it. The
 * program's name says nothing at all: a script is called as its shell is.
 */
private fun holdsIdleShells(state: UiState, row: TabRow, readState: ActivityReadState): Boolean =
    row.atPrompt && !row.minimized && !readState.manual.includes(row) &&
        row.terminalBlocks.ifEmpty { listOfNotNull(row.block) }.all { block ->
            val activity = if (block == row.block) row.activity else state.blocks[block]?.activity
            readState.reports(PaneAddress(row.session, row.tab, block), activity)?.isEmpty() == true
        }

/**
 * Whether closing [target] changes what the panes show, so that the folded sidebar closes to
 * show the result: the shown tab, the shown session, or a pane, on the remote the workspace
 * draws ([active]). Closing any other tab or session only edits the list, and the sidebar stays.
 */
fun closeChangesThePanes(state: UiState, active: Boolean, target: CloseTarget): Boolean = active && when (target) {
    is CloseTarget.Pane, is CloseTarget.OtherPanes -> true
    is CloseTarget.LastPane -> state.session == target.session && shownTabId(state) == target.tab
    is CloseTarget.Tab -> state.session == target.session && shownTabId(state) == target.tab
    is CloseTarget.Session -> state.session == target.session
    is CloseTarget.OtherTabs -> state.session == target.session && shownTabId(state) != target.tab
}

/** What a rename acts on, by its ids. */
sealed interface RenameTarget {
    data class OfRemote(val id: String) : RenameTarget
    data class OfSession(val session: String) : RenameTarget
    data class OfTab(val session: String, val tab: String) : RenameTarget
    /** The pane [block] of [session] (#665). */
    data class OfPane(val session: String, val block: String) : RenameTarget
}

/**
 * The text a rename dialog starts with, whichever control opened it: the name the unit really
 * has. That is the label [saved] holds for a remote, the server's label of a session, and the
 * label the user gave a tab ([ownTabLabel]) or a pane ([BlockInfo.givenName]); "" when it has none. Never a word the
 * screen only draws in a name's place ("Remote", "Session", the program a tab runs, a pane's title), which Rename
 * would save.
 */
fun renameText(target: RenameTarget, saved: List<Remote>, state: UiState): String = when (target) {
    is RenameTarget.OfRemote -> saved.firstOrNull { it.id == target.id }?.label
    is RenameTarget.OfSession -> state.sessions.firstOrNull { it.id == target.session }?.label
    is RenameTarget.OfTab -> tabOf(state, target.session, target.tab)?.ownLabel
    is RenameTarget.OfPane -> state.blocks[target.block]?.givenName
}.orEmpty()

/** Where a tab row's drag leaves it if it is let go now ([TabSwipeRules.step]). [code] is what crosses JNI (`Place` in `sidebar/TabSwipe.zig`). */
enum class TabSwipe(val code: Int) {
    /** No buttons. */
    Hidden(0),
    /** Rename and Close at the row's end. */
    Buttons(1),
    /** Letting go closes the tab. */
    Close(2);

    companion object {
        /** The place a code stands for; an unknown one is [Hidden]. */
        fun ofCode(code: Int) = entries.firstOrNull { it.code == code } ?: Hidden
    }
}

/** A tab row's drag moving on: where letting go would leave the row ([place]), and what the finger feels ([feel]; null for nothing). */
data class TabSwipeStep(val place: TabSwipe, val feel: Feel?)

/** The step in the core's code ([io.github.yhzion.velo.core.VeloCore.tabSwipe]): the place's code plus four times the feel's. */
fun tabSwipeStep(code: Int): TabSwipeStep = TabSwipeStep(TabSwipe.ofCode(code and 3), when (code shr 2) {
    1 -> Feel.ThresholdOn
    2 -> Feel.ThresholdOff
    else -> null
})

/**
 * The rule of a tab row's swipe (#309, #662; `native/src/sidebar/TabSwipe.zig`): a left swipe past the reveal point shows
 * Rename and Close, one that goes on past the full point closes the tab when it is let go there, a right swipe hides the
 * buttons. The app's is the core's ([NativeTabSwipeRules]); a JVM test, which cannot load the core, gives its own.
 */
interface TabSwipeRules {
    /**
     * The drag of a row that shows its buttons ([shown]) or not moves from [fromPx] to [toPx] (left negative), on a row
     * [widthPx] wide whose reveal point is [revealPx].
     */
    fun step(shown: Boolean, fromPx: Float, toPx: Float, revealPx: Float, widthPx: Float): TabSwipeStep
}

/** The core's swipe rule ([io.github.yhzion.velo.core.VeloCore.tabSwipe]). */
object NativeTabSwipeRules : TabSwipeRules {
    override fun step(shown: Boolean, fromPx: Float, toPx: Float, revealPx: Float, widthPx: Float) =
        tabSwipeStep(io.github.yhzion.velo.core.VeloCore.tabSwipe(shown, fromPx, toPx, revealPx, widthPx))
}

// The buttons of a row repeat on every row, so a screen reader needs the row's name in each of
// them. The visible texts and the click labels stay as they are.

/** What `+` of a session's header says: it makes a tab in that session. An empty label reads as the header does. */
fun newTabDescription(session: String): String = "New Tab in ${session.ifEmpty { "Session" }}"

/** What `…` of a session's header says. */
fun sessionMenuDescription(session: String): String = "Menu of session ${session.ifEmpty { "Session" }}"

/** What the X of a tab's row says; [tab] is the name its row shows ([tabName]). */
fun closeTabDescription(tab: String): String = "Close tab ${tab.ifEmpty { "Tab" }}"

/** What the New Session button under a remote with no session says ([EmptyRow.NewSession]). */
fun newSessionDescription(remote: String): String = "New Session on ${remote.ifEmpty { "Remote" }}"

/** What `…` of a remote's row says. */
fun remoteMenuDescription(remote: String): String = "Menu of remote ${remote.ifEmpty { "Remote" }}"

/** A tab's panes: the tiled ones in layout order, then the floating ones. */
internal fun tabBlocks(w: WindowInfo): List<String> = (w.layout?.blocks().orEmpty() + w.floating.map { it.block }).distinct()

/** The pane a tab of the selected session is named after: the focused one when the tab is shown, else its first. */
internal fun leadBlock(state: UiState, w: WindowInfo): String? =
    (if (w.id == state.window) state.focused else null)
        ?: state.sessions.firstOrNull { it.id == state.session }?.tabs?.firstOrNull { it.id == w.id }?.block
            ?.takeIf { it in tabBlocks(w) }
        ?: tabBlocks(w).firstOrNull()
