package io.github.yhzion.velo

import androidx.compose.runtime.mutableStateMapOf
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer

/**
 * Makes the forwards the person chose to restore on a server ([saved]) again on one connection to it (#1421): once it can
 * make forwards, and when the tunnel block of one is gone. One that could not be made is tried again after each of
 * [RETRY_MS], and then not before the next connection or [retry]. Main thread only.
 *
 * [make] asks the core for one on a server under a ticket of its own and answers later: the state that lists a forward it
 * made comes before its answer. [cancel] takes back a ticket. [close] ends the forward of an id. [refresh] asks for
 * the whole state again. [later] runs its work after that many milliseconds, and [now] is a clock in milliseconds.
 * [changed] hears that [making] may have.
 */
internal class ForwardRestorer(
    private val saved: (String) -> List<SavedForward>,
    private val make: (Long, String, SavedForward, (ForwardAnswer) -> Unit) -> Unit,
    private val cancel: (Long) -> Unit,
    private val close: (String) -> Unit,
    private val refresh: () -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
    private val changed: () -> Unit,
) {
    /** What a forward waits for. */
    private sealed interface Step

    /** The core's answer to [ticket]. [takenBack] once the forward was given up, or its connection ended, before it came. */
    private class Asked(val ticket: Long) : Step {
        var takenBack = false
    }

    /** The next try, which is due later. */
    private class Due : Step

    private class Attempts {
        var made = 0
        var step: Step? = null
        /** When the forward was first seen running since it was last made. */
        var runningSince: Long? = null
    }

    private val attempts = HashMap<SavedForward, Attempts>()
    private val failures = mutableStateMapOf<SavedForward, ForwardAnswer>()

    /** The ids of the forwards the core made for a server's and that no state listed yet: given up, they end as well. */
    private val unlisted = HashMap<Pair<String, SavedForward>, String>()
    private var tickets = 0L
    private var server: String? = null
    private var ready = false
    private var forwards = emptyList<ForwardInfo>()

    /** How many forwards are on their way and not among the connection's [forwards]. */
    fun making(forwards: List<ForwardInfo>): Int = attempts.count { (forward, tries) -> tries.step != null && forwards.none(forward::isOf) }

    /** Why [forward] could not be made; null when it runs, or was not tried on this connection. */
    fun failure(forward: SavedForward): ForwardAnswer? = failures[forward]

    /**
     * The connection reaches [server] now, or with null none, and has [forwards]. One that reaches it again, or reaches
     * another one, starts every count anew. While it is not [ready], which a server without a session is not, no try
     * starts, and the counts stay: a last session that closes takes the tunnels in it along, and is no new connection.
     */
    fun update(server: String?, ready: Boolean, forwards: List<ForwardInfo>) {
        if (server != this.server) {
            attempts.values.forEach(::takeBack)
            attempts.clear()
            failures.clear()
        }
        this.server = server
        this.ready = ready
        this.forwards = forwards
        unlisted.values.removeAll(::listed)
        if (server != null) saved(server).forEach { check(server, it) }
        changed()
    }

    /** Try [forward] of [server] again now, with every try it had before forgotten; nothing when it is not restored there any more. */
    fun retry(server: String, forward: SavedForward) {
        if (server != this.server || forward !in saved(server)) return
        attempts.remove(forward)?.let(::takeBack)
        failures.remove(forward)
        check(server, forward)
        changed()
    }

    /** [forward] of [server] is given up or kept anew: the tries of it and of those it replaces end, and one on its way is taken back. */
    fun forget(server: String, forward: SavedForward) {
        unlisted.keys.filter { (of, kept) -> of == server && forward.excludes(kept) }.forEach { unlisted.remove(it)?.let(close) }
        if (server != this.server) return
        attempts.keys.filter(forward::excludes).forEach { attempts.remove(it)?.let(::takeBack) }
        failures.keys.removeAll(forward::excludes)
        changed()
    }

    private fun listed(id: String) = forwards.any { it.id == id }

    private fun takeBack(tries: Attempts) {
        (tries.step as? Asked)?.let {
            it.takenBack = true
            cancel(it.ticket)
        }
    }

    private fun check(server: String, forward: SavedForward) {
        val tries = attempts.getOrPut(forward) { Attempts() }
        // One of a server that never said which it is can have the port as well: no try gets past it.
        if (forwards.any { !it.gone && forward.isOf(it) && (it.server == null || it.server == server) }) {
            // Whoever made it: a try that did not begin must not make it once this one is stopped.
            (tries.step as? Asked)?.let { cancel(it.ticket) }
            tries.step = null
            if (tries.runningSince == null) tries.runningSince = now()
            failures.remove(forward)
            return
        }
        if (tries.step != null || !ready) return
        // A forward that ran for a while and ended is a new loss. One that ends as soon as it is made uses up its tries.
        tries.runningSince?.let { since -> if (now() - since >= STEADY_MS) tries.made = 0 }
        tries.runningSince = null
        if (tries.made > RETRY_MS.size) {
            // Lost as soon as it was made, each time: no answer says why.
            if (forward !in failures) failures[forward] = LOST
            return
        }
        tries.made++
        val asked = Asked(++tickets)
        tries.step = asked
        make(asked.ticket, server, forward) { answer -> answered(server, forward, tries, asked, answer) }
    }

    private fun answered(server: String, forward: SavedForward, tries: Attempts, asked: Asked, answer: ForwardAnswer) {
        if (asked.takenBack) {
            // It was made just before the core heard: it must not stay open unasked.
            answer.id?.let { if (forward !in saved(server)) close(it) else if (!listed(it)) unlisted[server to forward] = it }
            return
        }
        // A state listed it meanwhile.
        if (tries.step !== asked) return
        tries.step = tryLater(forward, tries)
        if (answer.status == "ok") {
            // No state listed it: it is lost again already, or that state is, and the next one clears this up.
            answer.id?.let { unlisted[server to forward] = it }
            if (tries.step == null) failures[forward] = LOST else failures.remove(forward)
            refresh()
        } else {
            failures[forward] = answer
        }
        changed()
    }

    /** Checks [forward] again once the wait after this try is over; null when it was the last one. */
    private fun tryLater(forward: SavedForward, tries: Attempts): Step? {
        val wait = RETRY_MS.getOrNull(tries.made - 1) ?: return null
        val due = Due()
        later(wait) {
            if (attempts[forward] === tries && tries.step === due) {
                tries.step = null
                server?.let { check(it, forward) }
                changed()
            }
        }
        return due
    }

    internal companion object {
        val RETRY_MS = listOf(2_000L, 10_000L, 30_000L)
        const val STEADY_MS = 60_000L
        private val LOST = ForwardAnswer(code = "gone", message = "The remote closes it each time.")
    }
}
