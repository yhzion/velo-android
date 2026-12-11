package io.github.yhzion.velo

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.sshHostPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What an SSH login needs from the phone's stores or the user (rexssh.Question in
 * `native/tailscale/rexssh/questions.go`, the pool's JSON field for field):
 * - `hostkey`: [text] is the `host:port` the key is remembered under; [keyType] and
 *   [fingerprint] (`SHA256:…`) describe the key. Answered "trust" or "changed".
 * - `password`: [text] identifies the SSH username and host; answered with the password.
 * - `proxy_password`: [text] identifies the proxy username and host:port; answered with the
 *   proxy password, asked once per login and never stored (#888).
 * - `prompt`: a keyboard-interactive question; [echo] says whether the answer may be shown.
 * - `notice`: passive host text; neither answering nor declining applies.
 *
 * [target] is the login, `ssh://user@host[:port]`: a saved ssh remote's URL, or that of a jump host the remote is
 * reached through (#887). [retry] marks a
 * password or prompt asked again because the host refused the earlier answer in this login. A
 * password question carries it too when a login before ended with the refusal of a password that
 * no question told of (#292): the host hung up with its refusal (sshd's MaxAuthTries), closed
 * right after it, or refused the last try. The pool withdraws a retry question whose connection
 * ended. [afterStall] (`after_stall`, left out when false) marks every password and prompt of a
 * login that follows one whose answer the host left unanswered (a slow PAM, #284), or two that
 * the host closed after the password without a reply (#292): the saved password may be what it
 * never answered, so the user answers this login. With both marks the answer kept for the last
 * login goes and the saved password stays.
 */
@Serializable
data class SshQuestion(
    val id: Long,
    val kind: String,
    val target: String,
    val text: String,
    val keyType: String = "",
    val fingerprint: String = "",
    val echo: Boolean = false,
    val retry: Boolean = false,
    @SerialName("after_stall") val afterStall: Boolean = false,
    val loginId: Long = 0, // native handshake that asked; zero cannot authorize an install
)

/** How a question is answered without the user: [Answer] it, [Decline] it, or [AskUser]. */
sealed interface AutoAnswer {
    data class Answer(val text: String) : AutoAnswer {
        // It may be a password: never in a log.
        override fun toString() = "Answer(…)"
    }
    data object Decline : AutoAnswer
    data object AskUser : AutoAnswer
}

/** A host key answer: accept the key and remember it. */
const val SSH_TRUST = "trust"
/** A host key answer: the phone knows another key for this host:port, so the login fails as host_key_changed and asks nothing else. */
const val SSH_CHANGED = "changed"
/**
 * The answer of the user's Cancel, declining any question: the login fails as declined with a
 * sentence that says the user canceled it (`answerCancel` in `native/tailscale/rexssh`). Velo's
 * own declines send no answer and keep the sentence that no answer came.
 */
const val SSH_CANCEL = "cancel"

/**
 * A password kept for a login, with the key (`TYPE SHA256:…`) of the host that accepted it
 * (#29). [hostKey] is null for one saved by a version before #29, which kept no key.
 */
data class SavedPassword(val text: String, val hostKey: String?) {
    // Never in a log.
    override fun toString() = "SavedPassword(…, $hostKey)"
}

/** What a saved password may do for a password question ([passwordUse]). */
enum class PasswordUse {
    /** It answers: the host trusted now is the one that accepted it. */
    Answer,
    /** It answers, and is bound to the key trusted now: an older version saved it without one. */
    Bind,
    /** The user answers, and it stays: the phone cannot tell now which host this is. */
    Ask,
    /** The user answers, and it goes: another host accepted it. */
    Stale,
}

/**
 * What the password saved with the host key [bound] may do while [trusted] is what the phone
 * trusts for the login's `host:port` ([SshSecrets.hostKey]). #29: a password answers only the
 * host that accepted it, as OpenSSH asks again once a host's key is another one; the login alone
 * does not say which host it reaches. With no key trusted, or two that differ
 * ([SshSecrets.HOST_KEYS_DIFFER]), no host is known and the user is asked. A password without a
 * key ([bound] null, saved before #29) takes the one key trusted: under the older version the
 * host that accepted it was the trusted one. A password bound to another key is stale.
 */
fun passwordUse(bound: String?, trusted: String?): PasswordUse = when {
    trusted == null || trusted == SshSecrets.HOST_KEYS_DIFFER -> PasswordUse.Ask
    bound == null -> PasswordUse.Bind
    bound == trusted -> PasswordUse.Answer
    else -> PasswordUse.Stale
}

/**
 * The answer the phone's stores give [q]: [hostKeys] by `host:port` (`TYPE SHA256:…`) and
 * [passwords] by login. A known host key that is the same is trusted, another one is "changed"
 * (no question to the user), and so is any key while the phone keeps two different ones for the
 * host ([SshSecrets.HOST_KEYS_DIFFER]); an unknown one is the user's. A saved password answers
 * only while the key trusted for its login's `host:port` ([sshHostPort], in [hostKeys]) is the
 * one it was saved with ([passwordUse], #29), and not once
 * the host refused it ([SshQuestion.retry]: in this login, or at the end of the one before): then
 * it is the user's again, and the caller forgets it. In a login after a stalled answer ([SshQuestion.afterStall]) it never
 * answers: the user does, and a refusal there refused the user's answer, so the caller keeps the
 * saved one (ruling R4). Prompts and proxy passwords are always the user's; a kind this app does not know is declined.
 */
fun autoAnswer(q: SshQuestion, hostKeys: Map<String, String>, passwords: Map<String, SavedPassword>): AutoAnswer = when (q.kind) {
    "hostkey" -> when (hostKeys[q.text]) {
        null -> AutoAnswer.AskUser
        "${q.keyType} ${q.fingerprint}" -> AutoAnswer.Answer(SSH_TRUST)
        else -> AutoAnswer.Answer(SSH_CHANGED)
    }
    "password" -> passwords[q.target]?.takeIf { !q.retry && !q.afterStall }
        ?.takeIf { passwordUse(it.hostKey, sshHostPort(q.target)?.let(hostKeys::get)).let { use -> use == PasswordUse.Answer || use == PasswordUse.Bind } }
        ?.let { AutoAnswer.Answer(it.text) } ?: AutoAnswer.AskUser
    "prompt", "proxy_password" -> AutoAnswer.AskUser
    // A kind this app does not know is declined.
    else -> AutoAnswer.Decline
}

private val questionJson = Json { ignoreUnknownKeys = true }

/** The pool's questions from its JSON; null when there is none to read (no pool yet) or it cannot be read. */
internal fun parseQuestions(json: String?): List<SshQuestion>? {
    if (json == null) return null
    return try {
        questionJson.decodeFromString<List<SshQuestion>>(json)
    } catch (_: IllegalArgumentException) { // SerializationException is one
        null
    }
}

/** The pool's side of the questions: [NativeSshPool] in the app, a fake in the JVM tests. */
interface SshPool {
    fun questions(): String?
    fun answer(id: Long, answer: String, ok: Boolean): Boolean
    fun installKeyForLogin(target: String, loginId: Long, publicLine: String, timeoutMs: Int): Int
}

/**
 * A saved remote as the question poll sees it: its [url], its core's [status], the failure it
 * stopped on ([HostConnection.stoppedOn]), whether its first dial still [waiting] (for the
 * node or the SSH pool to start), and when it entered `reconnecting` ([reconnectingSince], on
 * the clock `questionPollMs` gets; null when it is not reconnecting).
 */
data class SshDialState(val url: String, val status: String, val stoppedOn: String?, val waiting: Boolean = false, val reconnectingSince: Long? = null)

/**
 * How a remote crosses to the core's question poll rules (`SshQuestionPoll.wire` in
 * `native/src/rex/SshQuestionPoll.zig`, #580): one Int of bits, its status's code ([status]) in
 * the low three and a flag each for an ssh login ([SSH]), a stop until Reconnect ([STOPPED],
 * [mayReconnectAutomatically] false) and a first dial that waits ([WAITING]). A time crosses as a
 * Long, [NO_TIME] for none; the poll comes back as a Long, [NO_POLL] for no read.
 */
internal object SshPollWire {
    const val SSH = 1 shl 3
    const val STOPPED = 1 shl 4
    const val WAITING = 1 shl 5
    const val NO_TIME = -1L
    const val NO_POLL = 0L

    /** The code of the core's status [status] (`SshQuestionPoll.Status`); `other` (0) for `error` and any it does not name. */
    fun status(status: String): Int = when (status) {
        "idle" -> 1
        "connecting" -> 2
        "connected" -> 3
        "reconnecting" -> 4
        else -> 0
    }

    /** The bits of [remote]. */
    fun bits(remote: SshDialState): Int = status(remote.status) or
        (if (isSshLocator(remote.url)) SSH else 0) or
        (if (!mayReconnectAutomatically(remote.stoppedOn)) STOPPED else 0) or
        (if (remote.waiting) WAITING else 0)
}

/**
 * When a remote now in [status] entered `reconnecting`: [previous] while it stays there, [now]
 * when it just went there, null once it left (the core's rule, `SshQuestionPoll.reconnectingSince`).
 */
internal fun reconnectingSince(previous: Long?, status: String, now: Long): Long? =
    VeloCore.reconnectingSince(previous ?: SshPollWire.NO_TIME, SshPollWire.status(status), now).takeIf { it >= 0 }

/**
 * How often the pool's questions are read, in ms; null: not at all. The core's rule
 * (`SshQuestionPoll.pollMs`): often (300 ms) while the user is [asking] or a saved ssh remote
 * dials for the first time, and for 30 s after one lost its link ([SshDialState.reconnectingSince],
 * on the clock [now]); seldom (5 s) while ssh remotes only fail and retry; not at all when every
 * ssh remote is connected, stopped until Reconnect, or waiting to start (#569: the wait's end is
 * heard, [HostConnection.dial]). The app asks on each status change and at each read.
 */
internal fun questionPollMs(remotes: List<SshDialState>, asking: Boolean, now: Long): Long? {
    val bits = IntArray(remotes.size) { SshPollWire.bits(remotes[it]) }
    val since = LongArray(remotes.size) { remotes[it].reconnectingSince ?: SshPollWire.NO_TIME }
    return VeloCore.questionPollMs(bits, since, asking, now).takeIf { it != SshPollWire.NO_POLL }
}

/**
 * Whether the first dial of the remote [url] waits: for the app's node, which is starting
 * ([nodeStarting]), or, for an ssh login, for the SSH pool to start ([sshReady]). The core's rule
 * (`SshQuestionPoll.firstDialWaits`).
 */
internal fun firstDialWaits(url: String, nodeStarting: Boolean, sshReady: Boolean): Boolean =
    VeloCore.firstDialWaits(isSshLocator(url), nodeStarting, sshReady)

/**
 * Whether the SSH pool, now running, lets the waiting remote [url] dial: an ssh login, unless the
 * node it also waits for is starting (its start dials it). The core's rule (`SshQuestionPoll.dialsWhenSshReady`).
 */
internal fun dialsWhenSshReady(url: String, nodeStarting: Boolean): Boolean = VeloCore.dialsWhenSshReady(isSshLocator(url), nodeStarting)

/**
 * The saved remote a login's question is for ([SshQuestions.pending] holds it): the one whose address is the [target], or,
 * for a jump host (#887), a saved remote whose kept route reaches it through the target ([hopsOf] names a remote's
 * jump hosts as the pool names a login). Of either kind, one with a connection open comes first ([open]): the remote
 * that raised the question is under way, and a notice naming one that is not would offer to connect that one instead.
 * Null for a login of no saved remote.
 */
internal fun remoteOfLogin(target: String, saved: List<Remote>, hopsOf: (url: String) -> List<String>, open: (remote: Remote) -> Boolean = { true }): Remote? {
    val candidates = saved.filter { hostKey(it.url) == hostKey(target) } + saved.filter { hopsOf(it.url).any { h -> hostKey(h) == hostKey(target) } }
    return candidates.firstOrNull(open) ?: candidates.firstOrNull()
}

/** Guards what [SshQuestions] keeps of the logins the app closed, which its nested [SshQuestions.Logins] reads too. */
private val LoginLock = Any()

/**
 * Reads the SSH pool's questions off the main thread and gives the main thread each list that
 * differs from the last one it gave (#364): the read (JNI, into Go) and the decoding of its JSON
 * were the main thread's at every poll, where only the answers need it ([SshQuestions.handle]).
 * An unchanged list would change nothing there, so it is not posted. The pool is read once per
 * [poll], one read at a time: one asked for while another runs follows it. [close] stops it for
 * good: a read asked for before is not made, and a list posted before is not given. [poll] and
 * [close] on the main thread; [handle] where [post] runs it.
 */
internal class SshQuestionReader(
    private val pool: SshPool,
    private val background: (Runnable) -> Unit,
    private val post: (Runnable) -> Unit,
    private val handle: (List<SshQuestion>) -> Unit,
    /**
     * Read on the reader's thread before each read of the pool, and given back with the list to [handleOf]: a login the
     * app closes while the pool is read (#630) is not the list's, so the list is handled by what held when it was read.
     * Null: [handle] alone.
     */
    private val loginsNow: (() -> SshQuestions.Logins)? = null,
    private val handleOf: ((live: List<SshQuestion>, logins: SshQuestions.Logins) -> Unit)? = null,
) {
    private val lock = Any()
    /** [close] was called: nothing of this reader runs any more. */
    @Volatile private var closed = false
    /** A read runs on [background] or waits there. Under [lock]. */
    private var reading = false
    /** [poll] came while [reading]: one more read follows the one under way. Under [lock]. */
    private var again = false
    /** The last list the main thread was given, and the logins it was read under; null until one was. Under [lock]. */
    private var given: List<SshQuestion>? = null
    private var givenLogins: SshQuestions.Logins? = null
    private val read = Runnable { readNow() }

    /** Read the pool now, or right after the read under way. */
    fun poll() {
        synchronized(lock) {
            if (closed) return
            if (reading) {
                again = true
                return
            }
            reading = true
            background(read)
        }
    }

    private fun readNow() {
        if (closed) return
        // Not under [lock]: the main thread's [poll] does not wait for the pool.
        // Taken before the read: a login the app closes while the pool is read is not one the list was read for.
        val logins = loginsNow?.invoke()
        val live = parseQuestions(pool.questions())
        synchronized(lock) {
            // Nothing to read (no pool yet, JSON this app cannot read) is no news: the queue is not "empty".
            // The same list is news again when the logins it was read under changed: one read before a login was
            // opened again holds the new login's first question, which that read is refused for.
            if (!closed && live != null && (live != given || logins != givenLogins)) {
                given = live
                givenLogins = logins
                post { if (!closed) if (logins != null && handleOf != null) handleOf(live, logins) else handle(live) }
            }
            if (again) {
                again = false
                background(read)
            } else reading = false
        }
    }

    /** The controller was destroyed: nothing of this reader runs later, and no list it read is given. */
    fun close() {
        synchronized(lock) { closed = true }
    }
}

/**
 * The SSH pool's questions, answered from [secrets] or by the user. [poll] reads the pool's
 * queue; the app reads it off the main thread ([SshQuestionReader], as [questionPollMs] says)
 * and gives what it read to [handle]. A question the stores answer
 * never reaches the user. One the user must answer is [pending] (the oldest), and its login is
 * in [needsAnswer] until the user answers it or reconnects, or the remote connects or goes:
 * a question has no time of its own (#786), so one the pool withdrew unanswered (a Retry whose
 * connection ended) leaves the remote waiting for the user, and
 * the core asks nothing more until Reconnect. [notices] tell the app when a login starts and
 * stops waiting for the user (the off-screen notification). Main thread only.
 *
 * [reconnect] connects a login again: the user answered after the pool stopped waiting.
 * [background] runs the key install of "Use this phone's key from now on" off the main thread,
 * the reading of the phone key it installs too.
 * [through] names the saved remotes whose connection is open and whose login needs a given login's (#887): the remote
 * at that address, and those reached through it as a jump host. A jump host's login is theirs, as a remote's is its own,
 * to open, ask for and notice, and to keep while one of them is under way.
 */
class SshQuestions(
    private val pool: SshPool,
    private val secrets: SshSecrets,
    private val notices: Notices = Notices.None,
    private val reconnect: (target: String) -> Unit = {},
    private val background: (Runnable) -> Unit = { Thread(it, "ssh-install-key").start() },
    private val log: (String) -> Unit = {},
    /** The saved remotes, by URL, with a connection open, whose login needs the login given (#887): the remote at that address, and those reached through it as a jump host. */
    private val through: (hop: String) -> List<String> = { emptyList() },
    /** The saved remote a login's question is for ([remoteOfLogin]), by URL; null for a login of no saved remote (#887). */
    private val remoteOf: (target: String) -> String? = { null },
) {
    /** What the app does when a login starts ([ask]) and stops ([clear]) waiting for the user. */
    interface Notices {
        fun ask(question: SshQuestion)
        fun clear(target: String)

        object None : Notices {
            override fun ask(question: SshQuestion) {}
            override fun clear(target: String) {}
        }
    }

    private val pendingFlow = MutableStateFlow<SshQuestion?>(null)
    /** The oldest unanswered question, or else a notice from a still-waiting host. */
    val pending: StateFlow<SshQuestion?> = pendingFlow.asStateFlow()

    private val needsAnswerFlow = MutableStateFlow(emptySet<String>())
    /** The logins (saved ssh remotes' URLs) that wait for the user's answer, or for Reconnect after none came. */
    val needsAnswer: StateFlow<Set<String>> = needsAnswerFlow.asStateFlow()

    /** The questions that wait for the user, by id, oldest first. */
    private val asked = LinkedHashMap<Long, SshQuestion>()
    // Passive notices share the native snapshot, never the answer/notification path.
    private val hostNotices = LinkedHashMap<Long, SshQuestion>()
    /** The ids already answered or asked; the pool's ids only grow, so one is never seen twice. */
    private val handled = HashSet<Long>()
    /**
     * Jump hosts whose own remote was closed while other open remotes still rode through them and a question for the
     * hop was in [asked]: we kept the question and deferred [settle], so if the pool withdraws it (it was the closed
     * remote's own login's), the next poll settles [needsAnswer] and clears its notification (#887 review 3, P3).
     */
    private val deferredSettle = HashSet<String>()
    /**
     * Passwords the user gave, saved once their login connects ("a password that logged in"),
     * each with the host key trusted when it was given: the host it went to (#29).
     */
    private val candidates = HashMap<String, SavedPassword>()
    /**
     * Proxy passwords the user gave, in memory only (never persisted to [secrets]): keyed by the
     * proxy prompt text so retries of an unfinished login and a second chain sharing the proxy
     * answer without asking again, with the same lifetime as [candidates] (#888).
     */
    private val proxyCandidates = HashMap<String, String>()
    /** Targets holding an in-memory entry in [proxyCandidates], so connect/disconnect/retry clears it when unused. */
    private val proxyCandidateKeys = HashMap<String, String>()
    /** Target to the specific native handshake whose password answer authorized a key install. */
    private val installs = HashMap<String, Long>()
    /**
     * The logins under way, by login: whether the login asked for a password or a prompt's
     * answer. Every new SSH connection asks about the host key first (the pool asks even for a
     * key the phone knows), so that question starts the record; a connection that reused one
     * already logged in has none.
     */
    private val logins = HashMap<String, Boolean>()

    /** Keep polling while either kind of dialog could be withdrawn by the host. */
    val asking: Boolean get() = asked.isNotEmpty() || hostNotices.isNotEmpty()

    /** The questions that wait for the user, oldest first. */
    fun waiting(): List<SshQuestion> = asked.values.toList()

    /** Read the pool's queue: answer what the stores can, ask the user the rest, drop what left. */
    fun poll() {
        val atRead = loginsNow()
        handle(parseQuestions(pool.questions()) ?: return, atRead)
    }

    fun handle(live: List<SshQuestion>) = handle(live, loginsNow())

    /**
     * What [poll] does with the pool's questions [live], which the app reads and decodes off the
     * main thread ([SshQuestionReader]): answer what the stores can, ask the user the rest, drop
     * what left. The same list again changes nothing. [atRead] is what [loginsNow] gave before the
     * pool was read: a question of a login the app closed since, or of a remote removed or
     * disconnected and not opened again, is dropped (#630): nothing is answered, asked or noticed
     * for it. Main thread only.
     */
    fun handle(live: List<SshQuestion>, atRead: Logins) {
        val ids = live.mapTo(HashSet()) { it.id }
        val dropped = asked.values.filter { it.id !in ids }.mapTo(HashSet()) { it.target }
        // Withdrawn by the pool (a Retry whose connection ended): no dialog can answer it any more. Its login stays
        // in needsAnswer, unless it was a closed jump host whose settle was deferred for riding remotes (#887).
        asked.keys.retainAll(ids)
        hostNotices.keys.retainAll(ids)
        handled.retainAll(ids)
        for (q in live) {
            if (!atRead.isCurrent(q.target)) continue
            if (!handled.add(q.id)) continue
            when (q.kind) {
                "notice" -> {
                    hostNotices[q.id] = q
                    continue
                }
                "hostkey" -> logins[q.target] = false
                "password", "prompt" -> logins[q.target] = true
            }
            when (val decision = decide(q)) {
                is AutoAnswer.Answer -> pool.answer(q.id, decision.text, true)
                AutoAnswer.Decline -> pool.answer(q.id, "", false)
                AutoAnswer.AskUser -> {
                    deferredSettle -= q.target
                    asked[q.id] = q
                    needsAnswerFlow.value += q.target
                    notices.ask(q)
                }
            }
        }
        for (target in dropped) if (deferredSettle.remove(target) && asked.values.none { it.target == target }) settle(target)
        publish()
    }

    private fun decide(q: SshQuestion): AutoAnswer {
        // The host refused the last answer: an answer the user gave is not saved. Review Focus 4
        // (#245): the saved password, which answered, goes and the user is asked, once. After a
        // stall (ruling R4, #284) the saved password never answered: the user's was refused, and
        // the saved one stays.
        if (q.kind == "password" && q.retry) {
            candidates.remove(q.target)
            if (!q.afterStall) secrets.forgetPassword(q.target)
        }
        if (q.kind == "proxy_password" && q.retry) {
            proxyCandidates.remove(q.text)
            proxyCandidateKeys.entries.removeAll { it.value == q.text }
        }
        return when (q.kind) {
            "hostkey" -> autoAnswer(q, secrets.hostKey(q.text)?.let { mapOf(q.text to it) }.orEmpty(), emptyMap())
            "password" -> {
                val hostPort = sshHostPort(q.target)
                val trusted = hostPort?.let(secrets::hostKey)
                val hostKeys = if (hostPort != null && trusted != null) mapOf(hostPort to trusted) else emptyMap()
                val password = if (q.retry || q.afterStall) null else passwordFor(q.target, trusted)
                autoAnswer(q, hostKeys, password?.let { mapOf(q.target to it) }.orEmpty())
            }
            "proxy_password" -> proxyCandidates[q.text]?.takeIf { !q.retry }?.let { cached ->
                proxyCandidateKeys[q.target] = q.text
                AutoAnswer.Answer(cached)
            } ?: AutoAnswer.AskUser
            else -> autoAnswer(q, emptyMap(), emptyMap())
        }
    }

    /**
     * The password that may answer [target]'s question while [trusted] is the key the phone
     * trusts for its host ([passwordUse], #29): the one the user gave in a login that has not
     * connected yet, else the saved one. One bound to another key is stale and goes; one an older
     * version saved without a key is bound to [trusted]; one that cannot answer now (no key is
     * trusted, or two differ) stays, and is not opened.
     */
    private fun passwordFor(target: String, trusted: String?): SavedPassword? {
        candidates[target]?.let { given ->
            when (passwordUse(given.hostKey, trusted)) {
                PasswordUse.Answer -> return given
                PasswordUse.Stale -> candidates.remove(target)
                PasswordUse.Bind, PasswordUse.Ask -> {}
            }
        }
        if (!secrets.hasPassword(target)) return null
        when (passwordUse(secrets.passwordHostKey(target), trusted)) {
            PasswordUse.Answer -> {}
            PasswordUse.Bind -> if (trusted == null || !secrets.bindPassword(target, trusted)) return null
            PasswordUse.Ask -> return null
            PasswordUse.Stale -> {
                secrets.forgetPassword(target)
                log("password for $target: saved for another host key, forgotten")
                return null
            }
        }
        return secrets.savedPassword(target)
    }

    /**
     * The user's answer to question [id]; [ok] false is the user's Cancel ([SSH_CANCEL]: the login
     * stops as declined, and the pool says that the user canceled it).
     * A host key is trusted whatever [text] says, and the trusted key then answers the other
     * logins that wait on the same `host:port` ("trust" or "changed"), so a second Trust cannot
     * replace it. A password is saved ([savePassword]) once its login connects, with the host key
     * trusted when it was given (#29), and then the
     * host gets the phone key ([installKey], "Use this phone's key from now on"). An answer that
     * comes after the pool stopped waiting connects the login again. A second answer to the same
     * question sends nothing.
     */
    fun answer(id: Long, text: String, ok: Boolean, savePassword: Boolean, installKey: Boolean) {
        val q = asked.remove(id) ?: return
        val accepted = if (!ok) pool.answer(id, SSH_CANCEL, false) else when (q.kind) {
            "hostkey" -> {
                secrets.trustHostKey(q.text, "${q.keyType} ${q.fingerprint}")
                pool.answer(id, SSH_TRUST, true).also { answerHostKeys(q.text) }
            }
            "password" -> {
                if (savePassword) {
                    // The key trusted now is the key of the host this answer goes to (#29); with
                    // none, or two that differ, there is no host to save it for.
                    val hostKey = sshHostPort(q.target)?.let(secrets::hostKey)?.takeIf { it != SshSecrets.HOST_KEYS_DIFFER }
                    if (hostKey != null) candidates[q.target] = SavedPassword(text, hostKey) else candidates.remove(q.target)
                }
                pool.answer(id, text, true).also { accepted ->
                    if (accepted && installKey && q.loginId > 0) installs[q.target] = q.loginId else installs.remove(q.target)
                }
            }
            "proxy_password" -> {
                proxyCandidates[q.text] = text
                proxyCandidateKeys[q.target] = q.text
                pool.answer(id, text, true).also { answerProxyPasswords(q.text, text) }
            }
            else -> pool.answer(id, text, true)
        }
        settleIfDone(q.target)
        publish()
        // The pool stopped waiting for it: the remote whose login asked is connected again, which for a jump host is the
        // remote reached through it that raised the question, not the hop's own remote (#887).
        if (ok && !accepted) reconnect(remoteOf(q.target) ?: q.target)
    }

    /** The host key questions about [hostPort] that wait for the user, answered from the key now kept. */
    private fun answerHostKeys(hostPort: String) {
        for (other in asked.values.filter { it.kind == "hostkey" && it.text == hostPort }) {
            val decision = decide(other) as? AutoAnswer.Answer ?: continue
            asked.remove(other.id)
            pool.answer(other.id, decision.text, true)
            settleIfDone(other.target)
        }
    }

    /** Other proxy_password questions waiting for the same proxy, answered from the password just entered (#888). */
    private fun answerProxyPasswords(promptText: String, password: String) {
        for (other in asked.values.filter { it.kind == "proxy_password" && it.text == promptText }) {
            asked.remove(other.id)
            proxyCandidateKeys[other.target] = promptText
            pool.answer(other.id, password, true)
            settleIfDone(other.target)
        }
    }

    /** Drops [target]'s hold on its in-memory proxy password and removes it when no other login holds it (#888). */
    private fun clearProxyCandidate(target: String) {
        val key = proxyCandidateKeys.remove(target) ?: return
        if (key !in proxyCandidateKeys.values) proxyCandidates.remove(key)
    }

    /**
     * The remote [target] connected: its login worked, so a password given for it is saved and
     * the phone key installed. A Keystore that fails here costs only that: the password is not
     * saved, the key not installed, and the connection carries on.
     *
     * A login that asked for no password and no prompt's answer was opened by the phone's key
     * (convenience A's last step): the password saved for it is forgotten, and one given in an
     * earlier try is not saved. A connection over an SSH connection already logged in tells
     * nothing ([logins] has no record of it) and changes nothing. The phone key is read and
     * installed on [background], never here.
 * A remote reached through jump hosts ([hops], #887) logged in to each on the way, so each is told the same: a
 * password given for one is saved, and the phone key installed on it.
     */
    fun connected(target: String, hops: List<String> = emptyList()) {
        loginConnected(target)
        hops.forEach { loginConnected(it) }
    }

    private fun loginConnected(target: String) {
        clearHostNotices(target)
        clearProxyCandidate(target)
        if (logins.remove(target) == false) {
            candidates.remove(target)
            installs.remove(target)
            if (secrets.hasPassword(target)) {
                secrets.forgetPassword(target)
                log("key login to $target: saved password forgotten")
            }
        }
        candidates.remove(target)?.let { given ->
            // #29: saved for the key it was given under, and only while the phone still trusts
            // that key (a Forget of the host key meanwhile forgets it too).
            if (given.hostKey == null || sshHostPort(target)?.let(secrets::hostKey) != given.hostKey) {
                log("save password for $target: host key forgotten meanwhile")
            } else try {
                if (!secrets.savePassword(target, given.text, given.hostKey)) log("save password for $target: forgotten meanwhile")
            } catch (e: Exception) {
                log("save password for $target: ${e.javaClass.simpleName}")
            }
        }
        val loginId = installs.remove(target)
        val atConnect = loginsNow()
        if (loginId != null) background(Runnable {
            // Here, not on the main thread: the public line takes the secrets' lock, which an
            // import holds for seconds, and may open the key in the Keystore.
            val line = try {
                secrets.publicLine()
            } catch (e: Exception) {
                log("phone key for $target: ${e.javaClass.simpleName}")
                return@Runnable
            }
            // The key may have taken a while to read, and the login that asked for the install was closed meanwhile
            // (#630): it installs nothing, which would be a new connection to a remote the user disconnected.
            if (!atConnect.isCurrent(target)) return@Runnable log("phone key for $target: not installed, its login was closed")
            val rc = pool.installKeyForLogin(target, loginId, line, INSTALL_TIMEOUT_MS)
            log("install key on $target: $rc")
        })
        if (target in needsAnswerFlow.value) settle(target)
    }

    /** The user reconnects [target]: it no longer waits for an answer; the next login asks again if it must. */
    fun retry(target: String) {
        clearHostNotices(target)
        clearProxyCandidate(target)
        if (target in needsAnswerFlow.value) settle(target)
    }

    /** The user forgot the password of [target]: the saved one, and one given that waits for its login to connect. */
    fun forgetPassword(target: String) {
        candidates.remove(target)
        secrets.forgetPassword(target)
    }

    /**
     * The remote [target] was removed: its questions are declined and, unless [forgetPassword] is false, its saved
     * password goes with it. It stays while another saved remote's route still reaches the login as a jump host (#887):
     * the chains through it go on using it. [hops] are the jump hosts of its route (#887) as they were kept: read them
     * before the record goes with the remote.
     */
    fun removed(target: String, hops: List<String> = emptyList(), forgetPassword: Boolean = true) = loginClosed(target, forgetPassword, hops)

    /**
     * The remote [target] was disconnected on purpose (#630): as [removed], but what the phone remembers for its
     * login stays, the trusted host key and a saved password, for the login that connects it again. [hops] as in [removed].
     */
    fun disconnected(target: String, hops: List<String> = emptyList()) = loginClosed(target, forgetPassword = false, hops)

    /**
     * A new login of [target] may start, the remote being connected or saved again: its questions are that login's.
     * Until then nothing of the target is answered, asked or noticed, whichever list of the pool a read brings. The
     * logins to the jump hosts of its route ([hops], #887) may start again too: the chain of the remote's next dial goes
     * by the route as it was then, and a hop of it that was closed since asks its questions again (#887's review).
     */
    fun opened(target: String, hops: List<String> = emptyList()) = synchronized(LoginLock) {
        closedTargets -= target
        closedTargets -= hops.toSet()
    }

    /**
     * The logins under way as a read of the pool began: for each target how many of its logins the app closed by
     * then, and the targets left with none. [isCurrent] says of a question read with it whether it is of the login
     * under way now. ([SshQuestionReader.loginsNow].)
     */
    data class Logins internal constructor(internal val closedCount: Map<String, Long>, internal val none: Set<String>)

    /**
     * Whether a question of [target] read with [this] is of the login under way now: of [target]'s own remote, or of a
     * saved remote that needs [target]'s login as a jump host (#887): the pool logs in to a jump host for those, and
     * that login is under way while one of them is, whatever became of the jump host's own remote. A jump host is
     * closed as a remote is when no remote under way needs it any more ([loginClosed]), so a question of it read before
     * that is not asked after (#630), typed or saved.
     */
    private fun Logins.isCurrent(target: String): Boolean = synchronized(LoginLock) { isOpen(target) || through(target).any { isOpen(it) } }

    /** Whether the login [target] is under way now: not closed on purpose, and not closed since this was read. */
    private fun Logins.isOpen(target: String): Boolean = target !in none && closedLogins[target] == closedCount[target]

    /** By target, how many of its logins the app closed on purpose; and the targets closed and not opened again. Under [LoginLock]. */
    private val closedLogins = HashMap<String, Long>()
    private val closedTargets = HashSet<String>()

    /** What a read of the pool's questions is handled by: the logins under way now. Any thread. */
    fun loginsNow(): Logins = synchronized(LoginLock) { Logins(closedLogins.toMap(), closedTargets.toSet()) }

    private fun loginClosed(target: String, forgetPassword: Boolean, hops: List<String>) {
        // The remote is a jump host that other remotes with an open connection are still reached through (#887): a
        // question asked under its name may be one of their chains', which cannot be told from its own login's. Those are
        // left for them; with none, what is asked under its name is declined.
        val before = loginsNow()
        val theirs = through(target).filter { hostKey(it) != hostKey(target) && before.isOpen(it) }
        if (theirs.isEmpty()) {
            clearHostNotices(target)
            for (q in asked.values.filter { it.target == target }) {
                asked.remove(q.id)
                pool.answer(q.id, "", false)
            }
            candidates.remove(target)
            installs.remove(target)
            logins.remove(target)
        }
        clearProxyCandidate(target)
        if (forgetPassword) secrets.forgetPassword(target)
        // The target has no login under way from now on: a list of the pool read before this is not its login's, and
        // nothing is answered, asked or noticed for it until a new login opens it.
        synchronized(LoginLock) {
            closedLogins[target] = (closedLogins[target] ?: 0L) + 1
            closedTargets += target
        }
        if (theirs.isEmpty() || asked.values.none { it.target == target }) settle(target) else deferredSettle += target
        // A jump host of target's route that no remote under way needs the login of any more is closed with it (#887):
        // it waits for no answer, the pool drops the login that target's chain made to it and takes its question back,
        // and a question of it read before this is not of a login under way now, as a remote's is not (#630). A typed
        // hop has no remote of its own whose closing would say so.
        val now = loginsNow()
        for (hop in hops) if (through(hop).none { now.isOpen(it) }) {
            synchronized(LoginLock) {
                closedLogins[hop] = (closedLogins[hop] ?: 0L) + 1
                closedTargets += hop
            }
            hopUnreached(hop)
        }
        publish()
    }

    /** The jump host [hop] is reached through by no login under way: a question of it that waits is declined, and it waits for no answer. */
    private fun hopUnreached(hop: String) {
        clearHostNotices(hop)
        for (q in asked.values.filter { it.target == hop }) {
            asked.remove(q.id)
            pool.answer(q.id, "", false)
        }
        candidates.remove(hop)
        installs.remove(hop)
        logins.remove(hop)
        settle(hop)
    }

    private fun settleIfDone(target: String) {
        if (asked.values.none { it.target == target }) settle(target)
    }

    private fun settle(target: String) {
        deferredSettle -= target
        needsAnswerFlow.value -= target
        notices.clear(target)
    }

    /** Hide the message on this phone only; approval and the login stay with the host. */
    fun hideNotice(id: Long) {
        if (hostNotices.remove(id) != null) publish()
    }

    private fun clearHostNotices(target: String) {
        if (hostNotices.values.removeAll { it.target == target }) publish()
    }

    private fun publish() {
        pendingFlow.value = asked.values.firstOrNull() ?: hostNotices.values.firstOrNull()
    }

    companion object {
        /** The longest a key install may take over a logged-in connection. */
        const val INSTALL_TIMEOUT_MS = 30_000
    }
}

/**
 * The notification "REMOTE needs your answer to connect", posted while the app is off screen and
 * a login waits for the user. It goes on a channel of its own, "SSH questions", of default
 * importance: the login cannot go on without the user (#786: for as long as its question waits),
 * so it sounds as the user's settings say, and the user may let it pop up. It opens the app on
 * the remote, whose question the app then shows.
 * Main thread only.
 */
internal class SshQuestionNotices(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))

    fun post(target: String, remote: String) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = "When an SSH login waits for your answer, such as a password." })
        val open = PendingIntent.getActivity(context, target.hashCode(),
            Intent(context, MainActivity::class.java).setAction(ACTION).putExtra(EXTRA_TARGET, target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Another question of the same login replaces it without a second sound.
        val note = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_status_blocked)
            .setContentTitle("$remote needs your answer to connect").setContentIntent(open).setAutoCancel(true)
            .setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_STATUS).build()
        // Without the permission to post, Android drops it: the dialog still waits in the app.
        manager.notify(TAG + target, ID, note)
    }

    fun cancel(target: String) = manager.cancel(TAG + target, ID)

    companion object {
        /** The channel of these notifications, apart from the background service's quiet one. */
        const val CHANNEL = "ssh_questions"
        const val CHANNEL_NAME = "SSH questions"
        const val ACTION = "io.github.yhzion.velo.SSH_QUESTION"
        /** The login whose question the notification opens. */
        const val EXTRA_TARGET = "sshTarget"
        private const val TAG = "ssh:"
        private const val ID = 0x5353
    }
}
