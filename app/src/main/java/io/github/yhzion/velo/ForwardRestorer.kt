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
 * made comes before its answer. [cancel] takes back a ticket. [close] ends the forward of a tunnel block. [refresh] asks for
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

    /** The next state: the core made the forward, and the state that lists it did not arrive. */
    private object Made : Step

    /** The next try, which is due later. */
    private class Due : Step

    private class Attempts {
        var made = 0
        var step: Step? = null
        /** The block the core made that no state listed yet. */
        var unlisted: String? = null
        /** When the forward was first seen running since it was last made. */
        var runningSince: Long? = null
    }

    private val attempts = HashMap<SavedForward, Attempts>()
    private val failures = mutableStateMapOf<SavedForward, ForwardAnswer>()
    private var tickets = 0L
    private var server: String? = null
    private var forwards = emptyList<ForwardInfo>()

    /** How many forwards are on their way and not among the connection's [forwards]. */
    fun making(forwards: List<ForwardInfo>): Int = attempts.count { (forward, tries) -> tries.step != null && forwards.none(forward::isOf) }

    /** Why [forward] could not be made; null when it runs, or was not tried on this connection. */
    fun failure(forward: SavedForward): ForwardAnswer? = failures[forward]

    /**
     * The connection can make forwards on [server] now, or with null on none, and has [forwards]. One that can again, or that
     * reaches another server, starts every count anew.
     */
    fun update(server: String?, forwards: List<ForwardInfo>) {
        if (server != this.server) {
            attempts.values.forEach(::takeBack)
            attempts.clear()
            failures.clear()
        }
        this.server = server
        this.forwards = forwards
        if (server != null) saved(server).forEach { check(server, it) }
        changed()
    }

    /** Try [forward] again now, with every try it had before forgotten. */
    fun retry(forward: SavedForward) {
        val server = server ?: return
        forget(server, forward)
        if (forward in saved(server)) check(server, forward)
        changed()
    }

    /** [forward] of [server] is given up or kept anew: the tries of it and of those it replaces end, and one on its way is taken back. */
    fun forget(server: String, forward: SavedForward) {
        if (server != this.server) return
        attempts.keys.filter(forward::excludes).forEach { ended ->
            attempts.remove(ended)?.let { tries ->
                takeBack(tries)
                tries.unlisted?.let(close)
            }
        }
        failures.keys.removeAll(forward::excludes)
        changed()
    }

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
            tries.unlisted = null
            if (tries.runningSince == null) tries.runningSince = now()
            failures.remove(forward)
            return
        }
        if (tries.step is Asked || tries.step is Due) return
        // A forward that ran for a while and ended is a new loss. One that ends as soon as it is made uses up its tries.
        tries.runningSince?.let { since -> if (now() - since >= STEADY_MS) tries.made = 0 }
        tries.runningSince = null
        tries.step = null
        if (tries.made > RETRY_MS.size) {
            // Lost as soon as it was made, each time: no answer says why.
            if (forward !in failures) failures[forward] = ForwardAnswer(code = "gone", message = "The remote closes it each time.")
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
            if (forward !in saved(server)) answer.block?.let(close)
            return
        }
        // A state listed it meanwhile.
        if (tries.step !== asked) return
        if (answer.status == "ok") {
            tries.step = Made
            answer.block?.let { tries.unlisted = it }
            refresh()
        } else {
            failures[forward] = answer
            tries.step = RETRY_MS.getOrNull(tries.made - 1)?.let { wait -> tryLater(forward, tries, wait) }
        }
        changed()
    }

    private fun tryLater(forward: SavedForward, tries: Attempts, wait: Long): Step {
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
    }
}
