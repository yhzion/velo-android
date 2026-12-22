package io.github.yhzion.velo

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.github.yhzion.velo.ui.TabAgent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What the core said of a `paneWrite` (`Core.PaneWriteResult`). */
internal enum class PaneWriteResult(val wire: String) {
    /** The server wrote all of it. */
    Sent("sent"),
    /** The prompt was answered or changed, or another program is in front in the pane (#32): nothing was written. */
    Changed("changed"),
    /** Nothing was written: not connected, no such pane, or the check failed. */
    NotSent("not_sent"),
    /** The write went out and was not confirmed: part of it or all of it may be there. */
    Unconfirmed("unconfirmed");

    companion object {
        fun fromWire(result: String): PaneWriteResult = when (result) {
            Sent.wire -> Sent
            Changed.wire -> Changed
            NotSent.wire -> NotSent
            else -> Unconfirmed // Includes "unconfirmed" and any unknown result: do not retry.
        }
    }
}

/** The agents whose prompts were measured (research: watch-reply-research.md, section 2). */
enum class ReplyAgent(val wire: String) { Claude("claude"), Codex("codex") }

/**
 * How a pane's prompt can be answered from its notification. Only prompts whose keys were
 * measured get one: a Claude Code question whose choices its message lists, and a Claude Code
 * or Codex permission request. omp's menu takes no number keys and its message lists no
 * choices, so the place of its free answer is not known; Codex questions were not measured.
 */
sealed interface ReplyPlan {
    /** Claude Code's question menu: [choices], then "Type something" at choices + 1. */
    data class Question(val choices: List<String>) : ReplyPlan
    data class Permission(val agent: ReplyAgent) : ReplyPlan
}

enum class ReplyAction(val wire: String, val intentAction: String) {
    Answer("answer", "io.github.yhzion.velo.PANE_ANSWER"),
    Approve("approve", "io.github.yhzion.velo.PANE_APPROVE"),
    Deny("deny", "io.github.yhzion.velo.PANE_DENY");

    companion object {
        fun of(action: String?) = entries.firstOrNull { it.intentAction == action }
    }
}

/**
 * A notification button: [choices] for the reply field of [ReplyAction.Answer]. [choice] is a
 * button that answers with that one choice, without a reply field: a watch's, which shows no
 * [choices] of a reply field (measured on Galaxy Watch, 2026-11-21).
 */
data class ReplyButton(
    val action: ReplyAction,
    val label: String,
    val authenticationRequired: Boolean,
    val choices: List<String>? = null,
    val choice: String? = null,
)

/**
 * The choices of a Claude Code question from its message, `answer: <question> (A · B · C)`.
 * Null without that form, for a message Claude shortened (`…`), or for fewer than two or more
 * than eight choices: then the number of its "Type something" entry is not known for sure.
 */
internal fun claudeChoices(message: String?): List<String>? {
    val text = message?.trim() ?: return null
    if (!text.startsWith("answer: ") || '…' in text || !text.endsWith(")")) return null
    var depth = 0
    var open = -1
    for (i in text.length - 1 downTo 0) {
        when (text[i]) {
            ')' -> depth++
            '(' -> if (--depth == 0) { open = i; break }
        }
    }
    if (open <= "answer: ".length || text[open - 1] != ' ') return null
    val choices = text.substring(open + 1, text.length - 1).split(" · ").map { it.trim() }
    if (choices.size !in 2..8 || choices.any { it.isEmpty() }) return null
    return choices
}

/**
 * A pane notification's reply rules (`native/src/rex/PaneReply.zig`). The app uses [NativeReplyRules]; a JVM test,
 * which cannot load the core, a fake.
 */
interface ReplyRules {
    /**
     * The plan for a notification of [kind] with the program's report [reason] (`kind` of its status), from [agent],
     * with the [choices] its message lists. Only a blocked status record with a report time gets one: without it the
     * answer could not be checked against the prompt that is up.
     */
    fun plan(kind: PaneAlertKind, reason: String?, agent: TabAgent?, choices: List<String>?, updatedAt: String?): ReplyPlan?
    /** The buttons of [plan]: approving runs a command, so it waits for the phone's unlock. */
    fun buttons(plan: ReplyPlan?): List<ReplyButton>
    /**
     * The buttons a watch shows for [plan], in place of [buttons]: a question's choices each as a button of its own,
     * then the reply field (voice or keyboard) for a free answer. A watch does not show a reply field's choices.
     */
    fun wear(plan: ReplyPlan?): List<ReplyButton>
    /** The keys that answer [plan] with [action] and, for [ReplyAction.Answer], the reply [text]; null when there is nothing to send. */
    fun keys(plan: ReplyPlan, action: ReplyAction, text: String?): ReplyKeys?
    /**
     * Compare the app's latest record of the pane ([seen], `PaneAlertStore.records`) with the notification's [reason]
     * and [updatedAt]. A known change stops the answer at once; the core then checks the server's status again before
     * it writes (`Core.paneWrite`).
     */
    fun check(seen: SeenReport?, reason: String?, updatedAt: String?): ReplyCheck
}

private val replyJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class ReplyPlanIn(
    val kind: String, val reason: String? = null, val agent: String? = null, val choices: List<String>? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
private data class ReplyPlanWire(val kind: String, val choices: List<String>? = null, val agent: String? = null)

@Serializable
private data class ReplyKeysIn(val plan: ReplyPlanWire, val action: String, val text: String? = null)

@Serializable
private data class ReplyKeysWire(val writes: List<String>, val shown: String)

@Serializable
private data class ReplySeenWire(val state: String, val kind: String? = null, @SerialName("updated_at") val updatedAt: String? = null)

@Serializable
private data class ReplyCheckIn(val seen: ReplySeenWire? = null, val reason: String? = null, @SerialName("updated_at") val updatedAt: String? = null)

@Serializable
private data class ReplyButtonWire(
    val action: String, val label: String, val auth: Boolean = false, val choices: List<String>? = null, val choice: String? = null,
)

@Serializable
private data class ReplyButtonsWire(val buttons: List<ReplyButtonWire> = emptyList())

private fun planWire(plan: ReplyPlan): ReplyPlanWire = when (plan) {
    is ReplyPlan.Question -> ReplyPlanWire("question", plan.choices)
    is ReplyPlan.Permission -> ReplyPlanWire("permission", agent = plan.agent.wire)
}

private fun planRequest(kind: PaneAlertKind, reason: String?, agent: TabAgent?, choices: List<String>?, updatedAt: String?) =
    replyJson.encodeToString(ReplyPlanIn.serializer(), ReplyPlanIn(kind.wire, reason, agent?.wire, choices, updatedAt))

private fun planBody(plan: ReplyPlan) = replyJson.encodeToString(ReplyPlanWire.serializer(), planWire(plan))

private fun keysRequest(plan: ReplyPlan, action: ReplyAction, text: String?) =
    replyJson.encodeToString(ReplyKeysIn.serializer(), ReplyKeysIn(planWire(plan), action.wire, text))

private fun checkRequest(seen: SeenReport?, reason: String?, updatedAt: String?) =
    replyJson.encodeToString(ReplyCheckIn.serializer(), ReplyCheckIn(seen?.let { ReplySeenWire(it.state, it.kind, it.updatedAt) }, reason, updatedAt))

private fun replyPlanOf(text: String): ReplyPlan? {
    val out = runCatching { replyJson.decodeFromString(ReplyPlanWire.serializer(), text) }.getOrNull() ?: return null
    return when (out.kind) {
        "question" -> out.choices?.let { ReplyPlan.Question(it) }
        "permission" -> ReplyAgent.entries.firstOrNull { it.wire == out.agent }?.let { ReplyPlan.Permission(it) }
        else -> null
    }
}

private fun replyButtonsOf(text: String): List<ReplyButton> {
    val out = runCatching { replyJson.decodeFromString(ReplyButtonsWire.serializer(), text) }.getOrNull() ?: return emptyList()
    return out.buttons.mapNotNull { wire ->
        val action = ReplyAction.entries.firstOrNull { it.wire == wire.action } ?: return@mapNotNull null
        ReplyButton(action, wire.label, wire.auth, wire.choices, wire.choice)
    }
}

private fun replyKeysOf(text: String): ReplyKeys? {
    val out = runCatching { replyJson.decodeFromString(ReplyKeysWire.serializer(), text) }.getOrNull() ?: return null
    return ReplyKeys(out.writes, out.shown)
}

/** The core's rules (`native/src/rex/PaneReply.zig`) through [PaneReplyNative]. */
internal object NativeReplyRules : ReplyRules {
    override fun plan(kind: PaneAlertKind, reason: String?, agent: TabAgent?, choices: List<String>?, updatedAt: String?): ReplyPlan? =
        PaneReplyNative.plan(planRequest(kind, reason, agent, choices, updatedAt))?.let(::replyPlanOf)

    override fun buttons(plan: ReplyPlan?): List<ReplyButton> =
        plan?.let { replyButtonsOf(PaneReplyNative.buttons(planBody(it))) }.orEmpty()

    override fun wear(plan: ReplyPlan?): List<ReplyButton> =
        plan?.let { replyButtonsOf(PaneReplyNative.wear(planBody(it))) }.orEmpty()

    override fun keys(plan: ReplyPlan, action: ReplyAction, text: String?): ReplyKeys? =
        PaneReplyNative.keys(keysRequest(plan, action, text))?.let(::replyKeysOf)

    override fun check(seen: SeenReport?, reason: String?, updatedAt: String?): ReplyCheck =
        ReplyCheck.entries.getOrElse(PaneReplyNative.check(checkRequest(seen, reason, updatedAt))) { ReplyCheck.Unknown }

}

/** The plan ([ReplyRules.plan]). */
internal fun replyPlan(rules: ReplyRules, kind: PaneAlertKind, reason: String?, agent: TabAgent?, choices: List<String>?, updatedAt: String?): ReplyPlan? =
    rules.plan(kind, reason, agent, choices, updatedAt)

/** The phone's buttons of [plan] ([ReplyRules.buttons]). */
internal fun replyButtons(rules: ReplyRules, plan: ReplyPlan?): List<ReplyButton> = rules.buttons(plan)

/** The buttons a watch shows for [plan] ([ReplyRules.wear]). */
internal fun wearButtons(rules: ReplyRules, plan: ReplyPlan?): List<ReplyButton> = rules.wear(plan)

/** The terminal writes of an answer, in order, and the words the notification shows for it. */
data class ReplyKeys(val writes: List<String>, val shown: String)

/** What the app's own record of the pane says of an answer before it is sent ([replyCheck]). */
enum class ReplyCheck {
    /** The record is the one the notification was made for. */
    Same,
    /** The record is another report of the prompt, or of another kind. */
    Changed,
    /** The program is no longer blocked. */
    NotBlocked,
    /** The app has no record to compare: only the server's check decides. */
    Unknown,
}

/**
 * The keys that answer [plan] with [action] and, for [ReplyAction.Answer], the reply [text]
 * (measured: watch-reply-research.md, section 2). Null when there is nothing to send.
 * - Claude question: a choice is its number, no Enter. Other text is the number of "Type
 *   something", then the text and Enter, as two writes.
 * - Claude permission: Approve is 1 ("Yes"); Deny is Esc, since the place of "No" varies.
 * - Codex permission: Approve is y ("Yes, proceed"); Deny is Esc.
 */
internal fun replyKeys(rules: ReplyRules, plan: ReplyPlan, action: ReplyAction, text: String?): ReplyKeys? = rules.keys(plan, action, text)

/** The app's record read against the notification ([ReplyRules.check]). */
internal fun replyCheck(rules: ReplyRules, seen: SeenReport?, reason: String?, updatedAt: String?): ReplyCheck = rules.check(seen, reason, updatedAt)

/**
 * The prompt a notification answers, as its buttons carry it. [tag] and [id] are the
 * notification's; [record], [reason] and [updatedAt] the server's status record.
 */
internal data class ReplyTarget(
    val remote: String,
    val address: PaneAddress,
    val record: String,
    val reason: String?,
    val updatedAt: String?,
    val agent: String?,
    val choices: List<String>?,
    val tag: String,
    val id: Int,
    val title: String,
) {
    /** The plan for this prompt ([ReplyRules.plan]), from its report time and choices. */
    fun plan(rules: ReplyRules): ReplyPlan? = replyPlan(rules, PaneAlertKind.Blocked, reason, TabAgent.from(agent), choices, updatedAt)
    /** Names the prompt: its pane's record and report. A newer prompt has another. */
    val prompt: String get() = listOf(address.session, address.block, record, reason.orEmpty(), updatedAt.orEmpty()).joinToString("\u0000")

    fun into(intent: Intent): Intent = intent.putExtra(REMOTE, remote).putExtra(SESSION, address.session)
        .putExtra(WINDOW, address.window).putExtra(BLOCK, address.block).putExtra(RECORD, record)
        .putExtra(REASON, reason).putExtra(UPDATED_AT, updatedAt).putExtra(AGENT, agent)
        .putExtra(CHOICES, choices?.toTypedArray()).putExtra(TAG, tag).putExtra(ID, id).putExtra(TITLE, title)

    companion object {
        private const val REMOTE = "remote"
        private const val SESSION = "session"
        private const val WINDOW = "window"
        private const val BLOCK = "block"
        private const val RECORD = "record"
        private const val REASON = "reason"
        private const val UPDATED_AT = "updatedAt"
        private const val AGENT = "agent"
        private const val CHOICES = "choices"
        private const val TAG = "tag"
        private const val ID = "id"
        private const val TITLE = "title"

        fun of(alert: PaneAlert, title: String): ReplyTarget = ReplyTarget(
            alert.subscription.remote, alert.subscription.target, alert.record, alert.reason, alert.updatedAt,
            alert.agent, claudeChoices(alert.message), alert.subscription.token, alert.kind.ordinal, title,
        )

        fun from(intent: Intent): ReplyTarget? {
            fun text(name: String) = intent.getStringExtra(name)
            return ReplyTarget(
                remote = text(REMOTE) ?: return null,
                address = PaneAddress(text(SESSION) ?: return null, text(WINDOW) ?: return null, text(BLOCK) ?: return null),
                record = text(RECORD) ?: return null,
                reason = text(REASON),
                updatedAt = text(UPDATED_AT),
                agent = text(AGENT),
                choices = intent.getStringArrayExtra(CHOICES)?.toList(),
                tag = text(TAG) ?: return null,
                id = intent.getIntExtra(ID, PaneAlertKind.Blocked.ordinal),
                title = text(TITLE).orEmpty(),
            )
        }
    }
}

/**
 * Writes an answer given in a pane notification to the pane's terminal, then stops. A tap on
 * the notification starts it, so Android lets it start in the foreground from the background,
 * and no activity is opened (Android 12 forbids notification trampolines). It holds the
 * app's controller while it runs, which on a process the tap started connects to the remotes.
 */
class PaneReplyService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var controller: AppController? = null
    private var running = 0
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        enterForeground()
        val target = intent?.let(ReplyTarget::from)
        val action = ReplyAction.of(intent?.action)
        if (target == null || action == null) {
            finishIfIdle()
            return START_NOT_STICKY
        }
        // A choice button carries its choice; the reply field brings what was typed or spoken.
        val text = intent.getStringExtra(CHOICE_KEY)
            ?: RemoteInput.getResultsFromIntent(intent)?.getCharSequence(ANSWER_KEY)?.toString()
        running++
        answer(target, action, text) {
            running--
            finishIfIdle()
        }
        return START_NOT_STICKY
    }

    private fun enterForeground() {
        val note = progressNote()
        try {
            // Android 14 and later need the type; before it, a start without one is allowed.
            if (Build.VERSION.SDK_INT >= 34) startForeground(PROGRESS_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            else startForeground(PROGRESS_ID, note)
        } catch (e: RuntimeException) {
            // A tap on a notification is exempt from the background start limits; should Android
            // refuse all the same, the answer is still written while the process lives.
            Log.w("velo.reply", "foreground service refused", e)
        }
    }

    private fun progressNote(): Notification {
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(PROGRESS_CHANNEL, "Sending answers", NotificationManager.IMPORTANCE_MIN)
            .apply { setShowBadge(false) })
        return NotificationCompat.Builder(this, PROGRESS_CHANNEL).setSmallIcon(R.drawable.ic_status_blocked)
            .setContentTitle("Sending your answer").setSilent(true).setShowWhen(false).build()
    }

    private fun answer(target: ReplyTarget, action: ReplyAction, text: String?, done: () -> Unit) {
        val app = controller ?: (application as VeloApplication).controller.acquire(this).also { controller = it }
        val notes = app.notifications
        val plan = target.plan(app.replyRules)
        val keys = plan?.let { replyKeys(app.replyRules, it, action, text) }
        val history = if (action == ReplyAction.Answer) keys?.shown else null
        fun finish(body: String, retry: Boolean = false, dismiss: Boolean = false) {
            notes.replied(target, body, history, retry, dismiss)
            // Only a delivered answer is dismissed; any other end is rung for (#1301). The end of the last answer lets the
            // controller go, and its sounds with it, so that waits for the sound.
            if (!dismiss && notes.replyFailed(target, app.settings)) main.postDelayed(done, FAILURE_SOUND_MS) else done()
        }
        if (keys == null) return finish("Nothing to send.", retry = plan != null)
        // The phone asks to unlock before it sends an Approve, but a watch may not: a locked
        // phone never approves, whichever device the tap came from.
        if (action == ReplyAction.Approve && getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true)
            return finish("Not approved: unlock your phone to approve.", retry = true)
        // The reply field closes as soon as the notification is posted again.
        notes.replied(target, "Sending: ${keys.shown}", history, retry = false, dismiss = false)
        when (replyCheck(app.replyRules, app.paneAlerts.records(target.remote, target.address)[target.record], target.reason, target.updatedAt)) {
            ReplyCheck.Changed, ReplyCheck.NotBlocked -> return finish(CHANGED)
            ReplyCheck.Same, ReplyCheck.Unknown -> {}
        }
        val conn = app.savedConnection(target.remote) ?: return finish(replyWithoutConnection(app.saved, target.remote))
        val deadline = SystemClock.uptimeMillis() + CONNECT_WAIT_MS
        fun write(step: Int) {
            var settled = false
            lateinit var tag: String
            val timeout = Runnable {
                if (settled) return@Runnable
                settled = true
                conn.forgetPaneWrite(tag)
                finish("Sent, not confirmed: the remote did not answer. Check the pane.")
            }
            // The first write is checked against the record and its report time; a later one
            // against the record alone, since the first key may already have moved the prompt.
            tag = conn.paneWrite(target.address.session, target.address.block, keys.writes[step], target.record, target.reason,
                if (step == 0) target.updatedAt else null) { result, message ->
                if (settled) return@paneWrite
                settled = true
                main.removeCallbacks(timeout)
                val partial = step > 0
                when {
                    result == PaneWriteResult.Sent && step + 1 < keys.writes.size -> main.postDelayed({ write(step + 1) }, STEP_MS)
                    result == PaneWriteResult.Sent -> finish(if (action == ReplyAction.Answer) "Answered: ${keys.shown}" else keys.shown, dismiss = true)
                    partial -> finish("Only part was sent: ${reasonText(message)}. Check the pane.")
                    result == PaneWriteResult.Changed -> finish(CHANGED)
                    result == PaneWriteResult.NotSent -> finish("Not sent: ${reasonText(message)}.", retry = true)
                    else -> finish("Sent, not confirmed: ${reasonText(message)}. Check the pane.")
                }
            }
            main.postDelayed(timeout, WRITE_TIMEOUT_MS)
        }
        val waitForConnection = object : Runnable {
            override fun run() {
                when {
                    conn.connected -> write(0)
                    SystemClock.uptimeMillis() >= deadline -> finish("Not sent: the remote is not connected.", retry = true)
                    else -> main.postDelayed(this, 250)
                }
            }
        }
        waitForConnection.run()
    }

    private fun reasonText(message: String) = message.ifBlank { "no reason given" }

    private fun finishIfIdle() {
        if (running > 0) return
        controller?.let { (application as VeloApplication).controller.release(this, forGood = true) }
        controller = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStart)
    }

    /** A short service has about three minutes (Android 14); answers still waiting are let go. */
    override fun onTimeout(startId: Int) {
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        controller?.let { (application as VeloApplication).controller.release(this, forGood = true) }
        controller = null
        super.onDestroy()
    }

    companion object {
        /** The [RemoteInput] key of the reply field. */
        internal const val ANSWER_KEY = "answer"
        internal const val CHOICE_KEY = "choice"
        private const val PROGRESS_CHANNEL = "pane_reply"
        private const val PROGRESS_ID = 0x5246
        private const val CHANGED = "Already answered or changed. Nothing was sent."
        /** The longest an answer waits for its remote to connect (a process the tap started dials first). */
        private const val CONNECT_WAIT_MS = 8_000L
        /** The longest one write waits for the core's answer. */
        private const val WRITE_TIMEOUT_MS = 10_000L
        /** How long the service stays up for the sound of a failed answer; the longest of the app's own takes 400 ms. */
        private const val FAILURE_SOUND_MS = 3_000L
        /** Between "Type something" and its text: the field must be up before the text arrives. */
        private const val STEP_MS = 300L
    }
}
