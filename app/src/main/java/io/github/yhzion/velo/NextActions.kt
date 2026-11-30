package io.github.yhzion.velo

import android.content.SharedPreferences
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.TabAgent
import io.github.yhzion.velo.ui.keyboardPaneBlocks
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class ActionRecord(val id: String, val state: String, val kind: String?, val updatedAt: String,
                                val agent: String, val owner: Long, val message: String)

@Serializable
internal data class ActionScreen(val epoch: Long, val revision: Long, val record: ActionRecord, val tail: String) {
    fun guard() = buildJsonObject {
        put("epoch", epoch)
        put("revision", revision)
        put("owner", record.owner)
        put("agent", record.agent)
        put("state", record.state)
    }
}

internal fun actionAddress(state: UiState): PaneAddress? {
    if (state.status != "connected") return null
    val session = state.session ?: return null
    val tab = state.windows.firstOrNull { it.id == state.window } ?: return null
    val panes = keyboardPaneBlocks(tab)
    val block = state.focused ?: panes.singleOrNull() ?: return null
    if (block !in panes || block !in state.blocks) return null
    return PaneAddress(session, tab.id, block)
}

internal enum class AgentCommand(val title: String, val input: String) {
    Explain("Explain the failure", "Explain the test failure."),
    Fix("Suggest a fix", "Suggest a fix for the failing tests."),
    Rerun("Rerun failed tests", "Rerun the failed tests."),
    Review("Review the fix", "Review the changes that fixed the tests."),
}

internal enum class WorkStage(val prior: List<AgentCommand>) {
    Failed(listOf(AgentCommand.Explain, AgentCommand.Fix, AgentCommand.Rerun)),
    Fixed(listOf(AgentCommand.Rerun, AgentCommand.Review, AgentCommand.Explain)),
}

/** Dedicated private preferences contain a fixed vocabulary only, even when terminal output holds secrets. */
internal class ActionRanks(private val prefs: SharedPreferences) {
    private fun key(agent: TabAgent, stage: WorkStage, cmd: AgentCommand) = "${agent.name}.${stage.name}.${cmd.name}"
    private fun count(agent: TabAgent, stage: WorkStage, cmd: AgentCommand) =
        try { prefs.getInt(key(agent, stage, cmd), 0).coerceIn(0, 16) } catch (_: ClassCastException) { 0 }

    fun rank(agent: TabAgent, stage: WorkStage): List<AgentCommand> {
        val prior = stage.prior
        return prior.sortedByDescending { cmd ->
            val broader = WorkStage.entries.sumOf { count(agent, it, cmd) }.coerceAtMost(4)
            (prior.size - prior.indexOf(cmd)) * 4 + count(agent, stage, cmd) * 5 + broader
        }
    }

    fun learn(agent: TabAgent, stage: WorkStage, cmd: AgentCommand) {
        if (cmd !in stage.prior) return
        val decay = stage.prior.sumOf { count(agent, stage, it) } >= 16
        val edit = prefs.edit()
        for (choice in stage.prior) {
            val n = count(agent, stage, choice)
            edit.putInt(key(agent, stage, choice), (if (decay) n / 2 else n) + (if (choice == cmd) 1 else 0))
        }
        edit.apply()
    }

    private fun slashKey(agent: TabAgent, command: SlashCommand) = "${agent.name}.Slash.${command.name}"
    fun slashRank(agent: TabAgent, options: List<ActionOption>) = options.sortedByDescending {
        prefs.getInt(slashKey(agent, requireNotNull(it.slash)), 0)
    }.take(3)
    fun learnSlash(agent: TabAgent, command: SlashCommand) {
        val edit = prefs.edit()
        val counts = SlashCommand.entries.associateWith { prefs.getInt(slashKey(agent, it), 0).coerceIn(0, 16) }
        val decay = counts.values.sum() >= 16
        for ((cmd, count) in counts) if (count > 0 || cmd == command)
            edit.putInt(slashKey(agent, cmd), (if (decay) count / 2 else count) + (if (cmd == command) 1 else 0))
        edit.apply()
    }

    fun reset() = prefs.edit().clear().apply()
}

internal data class ActionOption(val title: String, val detail: String, val input: String, val command: AgentCommand? = null, val slash: SlashCommand? = null)
internal class ActionPreview(val remote: String, val address: PaneAddress, val screen: ActionScreen, val options: List<ActionOption>,
                             val stage: WorkStage?, val agent: TabAgent) {
    // The PTY reports the question, but cannot consume its identity with the keystrokes.
    val answerInTerminal get() = screen.record.state == "blocked"
}

/** State belongs to one foreground consumer. Preview identity is the confirmation token.
 * Call cancel on dismissal, loss of input focus or an obscuring overlay. Only confirm writes.
 * Production callbacks run on main. A server byte acknowledgment is the only learning event. */
internal class NextActions(private val ranks: ActionRanks, private val durable: ((() -> Unit) -> Unit) = { it() }) {
    private var active: ActionPreview? = null
    private var generation = 0L
    private var learningGeneration = 0L
    private data class Answered(val id: String, val at: String, val owner: Long)
    private fun stamp(record: ActionRecord) = Answered(record.id, record.updatedAt, record.owner)
    private val answered = mutableMapOf<Pair<String, PaneAddress>, Answered>()
    private var handledSlash: Pair<Pair<String, PaneAddress>, Pair<Long, Long>>? = null
    private var inFlight = false

    fun cancel() { generation++; active = null }

    fun resetLearning() { learningGeneration++; ranks.reset(); cancel() }

    fun open(remote: String, address: PaneAddress, read: ((ActionScreen?) -> Unit) -> Unit, done: (ActionPreview?) -> Unit) {
        cancel()
        val request = generation
        if (inFlight) return done(null)
        read { screen ->
            if (request == generation) {
                active = screen?.let { preview(remote, address, it) }
                done(active)
            }
        }
    }

    fun preview(remote: String, address: PaneAddress, screen: ActionScreen): ActionPreview? {
        val record = screen.record
        val agent = TabAgent.from(record.agent) ?: return null
        if (screen.epoch <= 0 || screen.revision <= 0 || record.owner <= 0 || record.updatedAt.isBlank()) return null
        val strategy = AgentChoices.strategies[agent] ?: return null
        val slash = SlashActions.options(agent, screen)
        if (slash.isNotEmpty() && handledSlash == ((remote to address) to (screen.epoch to screen.revision))) return null
        if (slash.isNotEmpty()) return ActionPreview(remote, address, screen, ranks.slashRank(agent, slash), null, agent)
        if (answered[remote to address] == stamp(record)) return null
        if (record.state == "blocked") {
            val choices = strategy.terminal(screen) ?: return null
            return ActionPreview(remote, address, screen, choices, null, agent)
        }
        val stage = strategy.stage(screen) ?: return null
        val options = ranks.rank(agent, stage).map { ActionOption(it.title, it.input, it.input + "\r", it) }
        return ActionPreview(remote, address, screen, options, stage, agent)
    }

    fun confirm(preview: ActionPreview, index: Int, current: PaneAddress?,
                write: (ActionOption, (PaneWriteResult) -> Unit) -> Unit, done: (PaneWriteResult) -> Unit) {
        if (active !== preview) return done(PaneWriteResult.Changed)
        cancel()
        val option = preview.options.getOrNull(index)
        if (inFlight || current != preview.address || option == null) return done(PaneWriteResult.Changed)
        if (preview.answerInTerminal) return done(PaneWriteResult.NotSent)
        val learning = learningGeneration
        if (option.slash != null) handledSlash = (preview.remote to current) to (preview.screen.epoch to preview.screen.revision)
        else answered[preview.remote to current] = stamp(preview.screen.record)
        inFlight = true
        var completed = false
        write(option) { result ->
            if (!completed) {
                completed = true
                if (result == PaneWriteResult.NotSent || result == PaneWriteResult.Changed) {
                    if (option.slash != null) handledSlash = null else answered.remove(preview.remote to current)
                }
                if (result == PaneWriteResult.Sent && learning == learningGeneration && option.slash != null && !option.slash.argument) {
                    ranks.learnSlash(preview.agent, option.slash)
                    durable { inFlight = false; done(result) }
                } else if (result == PaneWriteResult.Sent && learning == learningGeneration && option.command != null && preview.stage != null) {
                    ranks.learn(preview.agent, preview.stage, option.command)
                    durable { inFlight = false; done(result) }
                } else {
                    inFlight = false
                    done(result)
                }
            }
        }
    }
}

/** Opens/commits against the connection the workspace actually owns at the time of the call.
 * A different remote can use exactly the same session, window and block names. */
internal class WorkspaceActions(prefs: SharedPreferences, private val connection: () -> HostConnection?) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val disk = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "velo-action-prefs").apply { isDaemon = true } }
    private val actions = NextActions(ActionRanks(prefs)) { committed ->
        // An empty commit waits for earlier asynchronous preference writes. Deliver the
        // confirmed action after that barrier, including when the app exits immediately.
        disk.execute { prefs.edit().commit(); main.post(committed) }
    }
    private var owner: HostConnection? = null

    private fun read(conn: HostConnection, pane: PaneAddress, done: (ActionScreen?) -> Unit) {
        conn.paneScreen(pane.session, pane.block, nextAction = true) { raw ->
            done(if (connection() === conn && actionAddress(conn.state) == pane && raw != null)
                runCatching { Json.decodeFromString<ActionScreen>(raw) }.getOrNull() else null)
        }
    }

    /** A passive read shares candidate rules but never takes an active confirmation handle. */
    fun available(conn: HostConnection, pane: PaneAddress, done: (ActionPreview?) -> Unit) {
        read(conn, pane) { screen -> done(screen?.let { actions.preview(conn.url, pane, it) }) }
    }

    fun open(done: (ActionPreview?) -> Unit) {
        val conn = connection()
        if (owner !== conn) cancel()
        owner = conn
        val address = conn?.let { actionAddress(it.state) }
        if (conn == null || address == null) { cancel(); return done(null) }
        actions.open(conn.url, address, { accept -> read(conn, address, accept) }, done)
    }

    fun confirm(preview: ActionPreview, index: Int, done: (PaneWriteResult) -> Unit) {
        val conn = connection()
        val address = if (conn != null && conn === owner) actionAddress(conn.state) else null
        actions.confirm(preview, index, address, { option, ack ->
            val record = preview.screen.record
            requireNotNull(conn).paneWrite(preview.address.session, preview.address.block, option.input, record.id,
                record.kind, record.updatedAt, guard = preview.screen.guard()) { result, _ -> ack(result) }
        }, done)
    }

    fun cancel() { actions.cancel(); owner = null }
    fun resetLearning() = actions.resetLearning()
}
