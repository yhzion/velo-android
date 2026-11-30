package io.github.yhzion.velo

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.yhzion.velo.ui.TabAgent
import io.github.yhzion.velo.core.isSshLocator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.Executors

/** One workspace entry for the dial. All public calls and callbacks run on the main thread. */
internal sealed interface PaneMenu {
    val address: PaneAddress
    val options: List<ActionOption>
    class Terminal(val preview: ActionPreview) : PaneMenu {
        override val address = preview.address
        override val options get() = preview.options
    }
    sealed class Provider(override val address: PaneAddress, val connection: HostConnection, val stamp: String, val token: String) : PaneMenu
    class History(address: PaneAddress, conn: HostConnection, stamp: String, token: String, val history: ShellHistoryActions,
                  override val options: List<ActionOption>, val hasMore: Boolean) : Provider(address, conn, stamp, token)
    class Permission(address: PaneAddress, conn: HostConnection, stamp: String, token: String, val form: AgentForm,
                     val channel: AgentQuestionChannel, override val options: List<ActionOption>) : Provider(address, conn, stamp, token)
}

internal enum class DialAvailability { Empty, Actions, Choices }

internal fun PaneMenu?.availability(): DialAvailability = when {
    this == null || options.isEmpty() -> DialAvailability.Empty
    this is PaneMenu.Permission || this is PaneMenu.Terminal && preview.answerInTerminal -> DialAvailability.Choices
    else -> DialAvailability.Actions
}

private fun HostConnection.request(pane: PaneAddress, op: String, vararg args: String): String? {
    val frame = listOf(op, pane.session, pane.window, pane.block) + args
    if (frame.any { field -> field.any { it == '\n' || it == '\r' || it == '\t' || it == '\u0000' } }) return null
    return SshNative.nextAction(url, pane.block, frame.joinToString("\t"))?.removeSuffix("\n")
}

private fun result(reply: String?) = when (reply) {
    "SENT" -> PaneWriteResult.Sent
    "CHANGED" -> PaneWriteResult.Changed
    else -> PaneWriteResult.Unconfirmed
}

/** Every page and commit is checked by the foreground line editor, against its original epoch.
 * Event numbers are used only with the exact line that the user saw. */
private class SshHistory(private val conn: HostConnection, private val pane: PaneAddress, private val token: String,
                         stamp: String) : ShellHistoryPort {
    private val prompt = ShellPrompt(pane, stamp.substringBefore('/').toLong(), stamp.substringAfter('/').toLong(), true)
    private val events = mutableMapOf<String, String>()
    override fun current() = prompt
    override fun read(prompt: ShellPrompt, before: Long?, limit: Int): ShellHistoryPage? {
        if (prompt != this.prompt || limit != ShellHistoryActions.PAGE) return null
        val reply = conn.request(pane, "PAGE", token, (before ?: 0).toString()) ?: return null
        val rows = reply.lines()
        val cursor = rows.first().takeIf { it.startsWith("P\t") }?.substring(2)?.toLongOrNull() ?: return null
        if (cursor < 0 || rows.size > limit + 1) return null
        val labels = rows.drop(1).map { row ->
            val id = row.substringBefore('\t')
            if ('\t' !in row || id.toLongOrNull()?.let { it > 0 } != true) return null
            val command = row.substringAfter('\t')
            events.putIfAbsent(command, id)
            command
        }
        return ShellHistoryPage(labels, cursor.takeIf { it > 0 })
    }
    override fun submitIfCurrent(expected: ShellPrompt, singleLineWithEnter: String): PaneWriteResult {
        if (expected != prompt || !singleLineWithEnter.endsWith('\r')) return PaneWriteResult.Changed
        val command = singleLineWithEnter.dropLast(1)
        val id = events[command] ?: return PaneWriteResult.Changed
        return result(conn.request(pane, "SHELL", token, id, command))
    }
}

internal class PaneActionMenus(private val terminal: WorkspaceActions, private val connection: () -> HostConnection?) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "velo-pane-action").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0L
    private var active: PaneMenu? = null
    private var sending = false

    fun cancel() { generation++; active = null; terminal.cancel() }

    fun resetLearning() { cancel(); terminal.resetLearning() }

    private fun stamp(conn: HostConnection, pane: PaneAddress, done: (String?) -> Unit) {
        if (connection() !== conn || actionAddress(conn.state) != pane) return done(null)
        conn.paneScreen(pane.session, pane.block, stampOnly = true) {
            done(it?.takeIf { connection() === conn && actionAddress(conn.state) == pane })
        }
    }

    /** Passive availability never replaces the menu currently being read by the user. */
    fun availability(pane: PaneAddress, done: (DialAvailability) -> Unit) {
        val conn = connection() ?: return done(DialAvailability.Empty)
        fun fromTerminal() = terminal.available(conn, pane) { preview ->
            done(when {
                preview == null -> DialAvailability.Empty
                preview.answerInTerminal -> DialAvailability.Choices
                else -> DialAvailability.Actions
            })
        }
        if (!isSshLocator(conn.url)) return fromTerminal()
        stamp(conn, pane) { at ->
            if (at == null) return@stamp done(DialAvailability.Empty)
            worker.execute {
                val provider = runCatching { readProvider(conn, pane, at) }.getOrNull()
                main.post {
                    if (provider == null) fromTerminal()
                    else stamp(conn, pane) { current ->
                        done(if (current == at) provider.availability() else DialAvailability.Empty)
                    }
                }
            }
        }
    }

    fun open(slashOnly: Boolean = false, resumeHistory: PaneMenu.History? = null, done: (PaneMenu?) -> Unit) {
        cancel()
        if (sending) return done(null)
        val gen = generation
        val conn = connection() ?: return done(null)
        val pane = actionAddress(conn.state) ?: return done(null)
        fun publish(menu: PaneMenu?) { if (gen == generation) { active = menu; done(menu) } }
        fun pty() {
            if (gen == generation) terminal.open { preview ->
                publish(preview?.takeIf { !slashOnly || it.options.firstOrNull()?.slash != null }?.let(PaneMenu::Terminal))
            }
        }
        if (slashOnly || !isSshLocator(conn.url)) return pty()
        stamp(conn, pane) { at ->
            if (gen != generation) return@stamp
            if (at == null) return@stamp publish(null)
            worker.execute {
                val menu = runCatching { readProvider(conn, pane, at, resumeHistory) }.getOrNull()
                main.post {
                    if (gen == generation) {
                        if (menu == null) pty()
                        else stamp(conn, pane) { current -> publish(menu.takeIf { at == current }) }
                    }
                }
            }
        }
    }

    private fun readProvider(conn: HostConnection, pane: PaneAddress, at: String, resume: PaneMenu.History? = null): PaneMenu.Provider? {
        val reply = conn.request(pane, "OPEN") ?: return null
        val head = reply.substringBefore('\n').split('\t')
        if (head.size != 2 || head[1].isBlank()) return null
        val token = head[1]
        return when (head[0]) {
            "S" -> {
                // Reuse already-read pages only after the foreground editor confirms the same prompt.
                val history = resume?.takeIf {
                    it.connection === conn && it.address == pane && it.stamp == at && it.token == token
                }?.history ?: ShellHistoryActions.open(SshHistory(conn, pane, token, at)) ?: return null
                historyMenu(conn, pane, at, token, history)
            }
            "A" -> {
                val frame = Json.parseToJsonElement(reply.substringAfter('\n')).jsonObject
                val session = frame["params"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.content ?: return null
                val channel = AgentQuestionChannel(TabAgent.Antigravity, pane, session, SystemClock::elapsedRealtime)
                val form = channel.received(frame) ?: return null
                val question = form.questions.single()
                val options = question.options.map { ActionOption(it.label, listOf(question.text, it.label, it.detail.replace('_', ' '), form.scope).joinToString("\n\n"), it.value) }
                PaneMenu.Permission(pane, conn, at, token, form, channel, options)
            }
            else -> null
        }
    }

    private fun historyMenu(conn: HostConnection, pane: PaneAddress, stamp: String, token: String, h: ShellHistoryActions): PaneMenu.History {
        val options = (0 until h.size).map { i -> h.option(i)!!.let { ActionOption(it, it, it + "\r") } }
        return PaneMenu.History(pane, conn, stamp, token, h, options, h.hasMore)
    }

    /** Ask only at the cached boundary. A returned page replaces the previous selection handle. */
    fun older(menu: PaneMenu.History, done: (PaneMenu.History?) -> Unit) {
        if (active !== menu || !menu.hasMore) return done(null)
        val gen = ++generation
        active = null
        stamp(menu.connection, menu.address) { now ->
            if (gen != generation) return@stamp
            if (now != menu.stamp) return@stamp done(null)
            worker.execute {
                menu.history.readOlder()
                val next = historyMenu(menu.connection, menu.address, now, menu.token, menu.history)
                main.post { if (gen == generation) { active = next; done(next) } }
            }
        }
    }

    fun stillCurrent(menu: PaneMenu, done: (Boolean) -> Unit) {
        if (menu !== active) return done(false)
        val conn = connection() ?: return done(false)
        val expected = when (menu) {
            is PaneMenu.Terminal -> menu.preview.screen.let { "${it.epoch}/${it.revision}" }
            is PaneMenu.Provider -> menu.stamp
        }
        stamp(conn, menu.address) { done(active === menu && expected == it) }
    }

    fun confirm(menu: PaneMenu, index: Int, done: (PaneWriteResult) -> Unit) {
        if (active !== menu || index !in menu.options.indices || sending) return done(PaneWriteResult.Changed)
        active = null
        val gen = ++generation
        sending = true
        fun complete(r: PaneWriteResult) { sending = false; done(r) }
        if (menu is PaneMenu.Terminal) return terminal.confirm(menu.preview, index, ::complete)
        menu as PaneMenu.Provider
        stamp(menu.connection, menu.address) { current ->
            if (gen != generation || current != menu.stamp) return@stamp complete(PaneWriteResult.Changed)
            val send = when (menu) {
                is PaneMenu.History -> ({ menu.history.confirm(index) })
                is PaneMenu.Permission -> {
                    var response: JsonObject? = null
                    if (!menu.channel.respond(menu.form, menu.address, listOf(setOf(index))) { response = it }) {
                        return@stamp complete(PaneWriteResult.Changed)
                    }
                    ({ result(menu.connection.request(menu.address, "ACP", menu.token, response.toString())) })
                }
            }
            worker.execute {
                val r = runCatching(send).getOrDefault(PaneWriteResult.Unconfirmed)
                main.post { complete(r) }
            }
        }
    }
}
