package io.github.yhzion.velo

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Opt-in SSH smoke for a dedicated emulator and disposable agent fixtures only. */
class NextActionProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle) { super.onCreate(arguments); args = arguments; start() }
    private fun <T> main(f: () -> T): T {
        lateinit var result: ResultBox<T>
        runOnMainSync { result = ResultBox(runCatching(f)) }
        return result.value.getOrThrow()
    }
    private class ResultBox<T>(val value: Result<T>)
    private fun waitFor(label: String, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 40000
        while (SystemClock.elapsedRealtime() < end) { if (main(predicate)) return; SystemClock.sleep(150) }
        error("Timeout: $label")
    }
    override fun onStart() {
        val report = StringBuilder()
        val result = runCatching {
            check(android.os.Build.MODEL.contains("sdk", true))
            val ctx = targetContext
            val user = requireNotNull(args.getString("user")).also { require(it.matches(Regex("[a-zA-Z0-9_-]+"))) }
            val url = "ssh://$user@127.0.0.1:38437"
            val session = requireNotNull(args.getString("session"))
            val block = requireNotNull(args.getString("block"))
            val other = requireNotNull(args.getString("other"))
            ctx.getSharedPreferences("velo", Context.MODE_PRIVATE).edit().putString("debugFencePrefix", "Velo-377-Codex-check").commit()
            val app = main { (ctx.applicationContext as VeloApplication).controller.acquire(this) }
            val pem = File(ctx.filesDir, "probe-key").readText()
            app.sshSecrets.importKey(pem, null).getOrThrow()
            app.sshSecrets.trustHostKey("127.0.0.1:38437", requireNotNull(args.getString("hostkey")))
            main { if (app.saved.none { it.url == url }) app.addRemote("Velo 377 SSH fixture", url); app.activate(url) }
            waitFor("SSH connection") { app.active?.connected == true }
            val conn = main { app.active!! }
            waitFor("fenced session") { conn.state.sessions.any { it.id == session && it.label == "Velo-377-Codex-check" } }
            main { conn.selectSession(session) }
            waitFor("selected session") { conn.state.session == session && block in conn.state.blocks }
            if (args.getString("case") in setOf("dial-ui", "dial-reference")) {
                main {
                    // Dedicated emulator fixture. The app normally adds each role in Keyboard settings.
                    val reference = args.getString("case") == "dial-reference"
                    val keys = if (reference) listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "Dial.Next.1", "/", "Tab", "Enter", "Left", "Down", "Right")
                        else listOf("Dial.Next.1", "Esc", "Dial.Scroll.1", "Dial.Tabs.1", "Dial.Sessions.1", "Dial.Next.2")
                    app.settings.saveKeyBar(keys)
                    app.settings.saveKeyBarGrid(if (reference) keys.chunked(6).joinToString(";") { it.joinToString(",") } else null)
                    conn.op("focus", "block" to block)
                }
                startActivitySync(android.content.Intent(ctx, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                File(ctx.filesDir, "dial-ui-ready").writeText("ready")
                val until = SystemClock.elapsedRealtime() + 420000
                while (!File(ctx.filesDir, "dial-ui-done").exists() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(200)
                report.append("Rendered the workspace with the live SSH fixture.")
                return@runCatching
            }
            val texture = SurfaceTexture(false).apply { setDefaultBufferSize(1800, 1250) }
            val surface = Surface(texture)
            fun focus(id: String) {
                main { conn.op("focus", "block" to id) }
                waitFor("target focus") { conn.state.focused == id }
            }
            try {
                focus(block)
                main { conn.surface(block, surface, 1800, 1250) }
                val providerCase = args.getString("case", "codex")
                if (providerCase in setOf("shell", "acp", "acp-fixture", "profile-restart")) {
                    fun menu(): PaneMenu? {
                        val out = LinkedBlockingQueue<List<PaneMenu>>()
                        main { app.nextActions.open { out.offer(listOfNotNull(it)) } }
                        return out.poll(5, TimeUnit.SECONDS)?.singleOrNull()
                    }
                    fun choose(m: PaneMenu, index: Int): PaneWriteResult {
                        val out = LinkedBlockingQueue<PaneWriteResult>()
                        main { app.nextActions.confirm(m, index) { out.offer(it) } }
                        return requireNotNull(out.poll(10, TimeUnit.SECONDS))
                    }
                    if (providerCase == "profile-restart") {
                        val prefs = ctx.getSharedPreferences("next-actions", Context.MODE_PRIVATE)
                        check(prefs.getInt("Claude.Failed.Fix", 0) > 0)
                        check(ActionRanks(prefs).rank(io.github.yhzion.velo.ui.TabAgent.Claude, WorkStage.Failed).first() == AgentCommand.Fix)
                        report.append("After process restart the same device ranks Fix first.")
                        return@runCatching
                    }
                    fun available(): PaneMenu {
                        repeat(30) { menu()?.let { return it }; SystemClock.sleep(250) }
                        error("The fixture provided no active menu")
                    }
                    val initial = available()
                    if (providerCase == "shell") {
                        check(initial is PaneMenu.History)
                        val command = "printf '%s\\n' 'VeloHistory377' >> receipt.txt"
                        val labels = initial.options.map { it.title }
                        val variants = listOf("printf '%s' 'One'", "printf \"%s\" One", command)
                        check(labels.filter { it in variants } == variants)
                        check(labels.size == labels.distinct().size && command in labels)
                        main { app.nextActions.cancel() }
                        check(choose(initial, labels.indexOf(command)) == PaneWriteResult.Changed)
                        val old = available()
                        focus(other)
                        check(choose(old, old.options.indexOfFirst { it.title == command }) == PaneWriteResult.Changed)
                        focus(block)
                        val beforeDraft = available()
                        File(ctx.filesDir, "shell-ready-for-draft").writeText("ready")
                        waitFor("fixture draft") { "unfinished377" in conn.viewportText(block) }
                        check(choose(beforeDraft, beforeDraft.options.indexOfFirst { it.title == command }) == PaneWriteResult.Changed)
                        check(menu() == null)
                        File(ctx.filesDir, "shell-clear-draft").writeText("ready")
                        waitFor("draft cleared") { "unfinished377" !in conn.viewportText(block) }
                        val current = available()
                        val index = current.options.indexOfFirst { it.title == command }
                        check(choose(current, index) == PaneWriteResult.Sent)
                        check(choose(current, index) == PaneWriteResult.Changed)
                        report.append("SSH shell history: exact variants and order, cancellation, wrong pane, draft and duplicate checked; one accept-line.")
                    } else {
                        check(initial is PaneMenu.Permission)
                        val index = initial.options.indexOfFirst { it.input == "deny" && it.detail.contains("velo-acp-probe") }
                        check(index >= 0)
                        if (providerCase == "acp-fixture") {
                            File(ctx.filesDir, "acp-ready-for-replacement").writeText("ready")
                            waitFor("fixture changed question") { "replacement377" in conn.viewportText(block) }
                            check(choose(initial, index) == PaneWriteResult.Changed)
                        }
                        val m = available()
                        val reject = m.options.indexOfFirst { it.input == "deny" }
                        check(choose(m, reject) == PaneWriteResult.Sent)
                        check(choose(m, reject) == PaneWriteResult.Changed)
                        report.append("SSH ACP: permission scope preserved; one explicit deny.")
                    }
                    return@runCatching
                }
                var preview: ActionPreview? = null
                var openedMenu: PaneMenu.Terminal? = null
                fun open(): ActionPreview? {
                    val out = LinkedBlockingQueue<List<ActionPreview>>()
                    main { app.nextActions.open { out.offer(listOfNotNull((it as? PaneMenu.Terminal)?.also { m -> openedMenu = m }?.preview)) } }
                    return out.poll(4, TimeUnit.SECONDS)?.singleOrNull()
                }
                fun choose(p: ActionPreview, index: Int = 0): PaneWriteResult {
                    val out = LinkedBlockingQueue<PaneWriteResult>()
                    main { app.nextActions.confirm(openedMenu?.takeIf { it.preview === p } ?: PaneMenu.Terminal(p), index) { out.offer(it) } }
                    return requireNotNull(out.poll(14, TimeUnit.SECONDS))
                }
                fun current(): ActionPreview {
                    repeat(32) {
                        preview = open()
                        preview?.let { return it }
                        SystemClock.sleep(250)
                    }
                    val sample = LinkedBlockingQueue<String>()
                    main { conn.paneScreen(session, block, nextAction = true) { sample.offer(it ?: "") } }
                    val wire = sample.poll(3, TimeUnit.SECONDS).orEmpty()
                    val visible = main { conn.viewportText(block) }
                    report.append("snapshot=").append(wire.length).append(" view=").append(visible.length)
                        .append(" menu=").append("Yes, proceed (y)" in visible).append(" footer=").append("Press enter to confirm" in visible)
                        .append(" epoch=").append(main { conn.composerTarget(session, block) }).append('\n')
                    if (wire.isNotEmpty()) {
                        val decoded = kotlinx.serialization.json.Json.decodeFromString<ActionScreen>(wire)
                        if (providerCase == "train-fixture") {
                            report.append(" agent=").append(decoded.record.agent)
                                .append(" status-payload=").append(decoded.record.message.length)
                                .append(" eligible=").append(AgentChoices.strategies[io.github.yhzion.velo.ui.TabAgent.Claude]?.stage(decoded))
                                .append(" footer=").append(decoded.tail.lines().takeLast(5).map {
                                    when { it.trim().all { ch -> ch == '─' } -> "rule"
                                        it.trim() == "❯" -> "empty-editor"
                                        it.contains("? for shortcuts") -> "mode"
                                        it.contains("done") -> "completion"
                                        else -> "other-" + it.trim().length }
                                }).append('\n')
                        }
                        report.append("recognized footer=").append(decoded.tail.lines().lastOrNull()?.contains("esc to cancel")).append(" record=").append(decoded.record.state)
                    }
                    error("No candidate: " + main { conn.state.blocks[block]?.let { "${it.program}/${it.activity}/${it.kind}" } })
                }
                if (providerCase == "train-fixture") main { app.nextActions.resetLearning() }
                if (providerCase == "slash-claude" || providerCase == "slash-codex") {
                    val draft = providerCase == "slash-claude"
                    val prefix = if (draft) "/add-di" else "/sta"
                    val command = if (draft) SlashCommand.AddDir else SlashCommand.Status
                    main { conn.op("sendText", "block" to block, "text" to prefix) }
                    val live = current()
                    val index = live.options.indexOfFirst { it.slash == command }
                    check(index >= 0 && live.options[index].input == if (draft) "\t" else "\r")
                    check(choose(live, index) == PaneWriteResult.Sent)
                    check(choose(live, index) == PaneWriteResult.Changed)
                    waitFor("slash result") {
                        val output = conn.viewportText(block).orEmpty()
                        if (draft) output.contains("/add-dir  <path>") else output.contains("/status") && output.contains("Permissions:")
                    }
                    report.append(if (draft) "Claude completed one editable path draft with Tab." else "Codex opened session status with one Enter.")
                    return@runCatching
                }
                var first = current()
                val mode = args.getString("case", "codex")
                if (mode == "rank-fixture" || mode == "train-fixture") {
                    check(first.agent == io.github.yhzion.velo.ui.TabAgent.Claude && first.stage == WorkStage.Failed)
                    check(first.screen.tail.lines().any { it.trim().removeSuffix(".") == "● Tests: 2 failed" } && first.options.first().command == AgentCommand.Explain)
                    val prefs = ctx.getSharedPreferences("next-actions", Context.MODE_PRIVATE)
                    val command = if (mode == "rank-fixture") AgentCommand.Explain else AgentCommand.Fix
                    val index = first.options.indexOfFirst { it.command == command }
                    val key = "Claude.Failed." + command.name
                    val before = prefs.getInt(key, 0)
                    check(choose(first, index) == PaneWriteResult.Sent)
                    check(choose(first, index) == PaneWriteResult.Changed)
                    check(prefs.getInt(key, 0) == before + 1)
                    if (mode == "train-fixture") {
                        check(ActionRanks(prefs).rank(first.agent, WorkStage.Failed).first() == AgentCommand.Fix)
                    }
                    report.append("Live failure classified. ${command.name} sent once; one local observation.")
                } else if (mode == "pi" || mode == "omp") {
                    check(first.screen.record.agent == mode && first.screen.record.message == "Select a fixture")
                    check(first.options.map { it.title } == listOf("One", "Two"))
                    val index = 1
                    check(choose(first, index) == PaneWriteResult.NotSent)
                    check(choose(first, index) == PaneWriteResult.Changed)
                    report.append("$mode choice previewed; sending was refused.")
                } else if (mode == "claude") {
                    check(first.screen.record.kind == "question")
                    val index = first.options.indexOfFirst { it.title == "Green" && it.detail.startsWith("Color for fixture?") }
                    check(index >= 0 && choose(first, index) == PaneWriteResult.NotSent)
                    check(choose(first, index) == PaneWriteResult.Changed)
                    report.append("Claude choice previewed; sending was refused.")
                } else {
                    val replaced = mode == "replacement"
                    if (replaced) {
                        check(first.options.first().detail.contains("replacement-old.txt"))
                        File(ctx.filesDir, "waiting-for-replacement").writeText("ready")
                        val before = first.screen.record.updatedAt
                        waitFor("new blocked question") {
                            val info = conn.state.blocks[block]
                            info?.activity == "blocked" && info.since != java.time.Instant.parse(before).toEpochMilli()
                        }
                        check(choose(first) in setOf(PaneWriteResult.Changed, PaneWriteResult.NotSent))
                        report.append("Changed question rejected.\n")
                        first = current()
                    }
                    val word = if (replaced) "New377" else "Velo377"
                    val file = if (replaced) "replacement-new.txt" else "receipt.txt"
                    val allowed = setOf("$ printf '%s\\n' '$word' >> $file", "$ printf '$word\\n' >> $file")
                    check(first.options.first().input == "y" && first.options.first().detail.lines().any { it in allowed })
                    report.append("SSH read: ").append(first.options.map { it.input.replace("\u001b", "ESC") }).append('\n')
                    focus(other)
                    check(choose(first) == PaneWriteResult.Changed)
                    check(open() == null)
                    focus(block)
                    val approved = current()
                    check(approved.options.first().detail == first.options.first().detail)
                    check(choose(approved) == PaneWriteResult.NotSent)
                    check(choose(approved) == PaneWriteResult.Changed)
                    report.append("Other pane rejected; current choice stayed manual; duplicate rejected.")
                }
            } finally { main { conn.surface(block, null, 0, 0) }; surface.release(); texture.release() }
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", report.toString() + (result.exceptionOrNull()?.stackTraceToString() ?: ""))
        })
    }
}
