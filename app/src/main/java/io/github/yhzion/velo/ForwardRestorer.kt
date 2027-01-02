package io.github.yhzion.velo

import androidx.compose.runtime.mutableStateMapOf
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer

/**
 * Makes the forwards the person chose to restore ([saved]) again on one connection (#1421): once it can make forwards, and
 * when the tunnel block of one is gone. One that could not be made is tried again after each of [RETRY_MS], and then not
 * before the next connection or [retry]. Main thread only.
 *
 * [make] asks the core for one under a ticket of its own and answers later: the state that lists a forward it made comes
 * before its answer. [cancel] takes back the ticket of one that was not answered. [close] ends the forward of a tunnel
 * block. [later] runs its work after that many milliseconds, and [now] is a clock in milliseconds. [changed] hears that
 * [making] may have.
 */
internal class ForwardRestorer(
    private val saved: () -> List<SavedForward>,
    private val make: (Long, SavedForward, (ForwardAnswer) -> Unit) -> Unit,
    private val cancel: (Long) -> Unit,
    private val close: (String) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
    private val changed: () -> Unit,
) {
    /** What a forward waits for: the core's answer to [ticket], or with none its next try. */
    private class Step(val ticket: Long?)

    private class Attempts {
        var made = 0
        var step: Step? = null
        /** When the forward was first seen running since it was last made. */
        var runningSince: Long? = null
    }

    private val attempts = HashMap<SavedForward, Attempts>()
    private val failures = mutableStateMapOf<SavedForward, ForwardAnswer>()
    private var tickets = 0L
    private var open = false
    private var forwards = emptyList<ForwardInfo>()

    /** How many forwards are on their way and not among the connection's [forwards]. */
    fun making(forwards: List<ForwardInfo>): Int = attempts.count { (forward, tries) -> tries.step != null && forwards.none(forward::isOf) }

    /** Why [forward] could not be made; null when it runs, or was not tried on this connection. */
    fun failure(forward: SavedForward): ForwardAnswer? = failures[forward]

    /** The connection can make forwards now ([open]) and has [forwards]. A connection that opens starts every count again. */
    fun update(open: Boolean, forwards: List<ForwardInfo>) {
        if (open != this.open) {
            attempts.values.forEach(::takeBack)
            attempts.clear()
            failures.clear()
        }
        this.open = open
        this.forwards = forwards
        if (open) saved().forEach(::check)
        changed()
    }

    /** Try [forward] again now, with every try it had before forgotten. */
    fun retry(forward: SavedForward) {
        forget(forward)
        if (open && forward in saved()) check(forward)
        changed()
    }

    /** [forward] is given up or kept anew: the tries of it and of those it replaces end, and one on its way is taken back. */
    fun forget(forward: SavedForward) {
        attempts.keys.filter(forward::excludes).forEach { attempts.remove(it)?.let(::takeBack) }
        failures.keys.removeAll(forward::excludes)
        changed()
    }

    private fun takeBack(tries: Attempts) {
        tries.step?.ticket?.let(cancel)
    }

    private fun check(forward: SavedForward) {
        val tries = attempts.getOrPut(forward) { Attempts() }
        if (forwards.any { forward.isOf(it) && !it.gone }) {
            tries.step = null
            if (tries.runningSince == null) tries.runningSince = now()
            failures.remove(forward)
            return
        }
        if (tries.step != null) return
        // A forward that ran for a while and ended is a new loss. One that ends as soon as it is made uses up its tries.
        tries.runningSince?.let { since -> if (now() - since >= STEADY_MS) tries.made = 0 }
        tries.runningSince = null
        if (tries.made > RETRY_MS.size) {
            // Lost as soon as it was made, each time: no answer says why.
            if (forward !in failures) failures[forward] = ForwardAnswer(code = "gone", message = "The remote closes it each time.")
            return
        }
        tries.made++
        val step = Step(++tickets)
        tries.step = step
        make(tickets, forward) { answer -> answered(forward, tries, step, answer) }
    }

    private fun answered(forward: SavedForward, tries: Attempts, step: Step, answer: ForwardAnswer) {
        if (attempts[forward] !== tries) {
            // Given up as its answer was on the way: it must not stay open unasked.
            if (forward !in saved()) answer.block?.let(close)
            return
        }
        // A state showed it running meanwhile.
        if (tries.step !== step) return
        tries.step = null
        if (answer.status == "ok") {
            // It ran and is lost again already.
            check(forward)
        } else {
            failures[forward] = answer
            RETRY_MS.getOrNull(tries.made - 1)?.let { wait -> tryLater(forward, tries, wait) }
        }
        changed()
    }

    private fun tryLater(forward: SavedForward, tries: Attempts, wait: Long) {
        val step = Step(ticket = null)
        tries.step = step
        later(wait) {
            if (attempts[forward] === tries && tries.step === step) {
                tries.step = null
                check(forward)
                changed()
            }
        }
    }

    internal companion object {
        val RETRY_MS = listOf(2_000L, 10_000L, 30_000L)
        const val STEADY_MS = 60_000L
    }
}
