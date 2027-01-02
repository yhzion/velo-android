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
 * [make] asks the core for one and answers later, and [cancel] takes back one that was asked for and not answered.
 * [close] ends the forward of a tunnel block. [later] runs its work after that many milliseconds, and [now] is a clock in
 * milliseconds. [changed] hears that [making] may have.
 */
internal class ForwardRestorer(
    private val saved: () -> List<SavedForward>,
    private val make: (SavedForward, (ForwardAnswer) -> Unit) -> Unit,
    private val cancel: (SavedForward) -> Unit,
    private val close: (String) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
    private val changed: () -> Unit,
) {
    /** What a forward waits for: the core's answer ([asked]), the state that shows the tunnel [block] it made, or its next try. */
    private class Step(val asked: Boolean = false, val block: String? = null)

    private class Attempts {
        var made = 0
        var step: Step? = null
        /** When the forward was first seen running since it was last made. */
        var runningSince: Long? = null
    }

    private val attempts = HashMap<SavedForward, Attempts>()
    private val failures = mutableStateMapOf<SavedForward, ForwardAnswer>()
    private var open = false
    private var forwards = emptyList<ForwardInfo>()

    /** How many forwards are on their way and not among the connection's [forwards]: the app is needed for them as for an open one. */
    fun making(forwards: List<ForwardInfo>): Int = attempts.count { (forward, tries) -> tries.step != null && forwards.none(forward::isOf) }

    /** Why [forward] could not be made; null when it runs, or was not tried on this connection. */
    fun failure(forward: SavedForward): ForwardAnswer? = failures[forward]

    /** The connection can make forwards now ([open]) and has [forwards]. A connection that opens starts every count again. */
    fun update(open: Boolean, forwards: List<ForwardInfo>) {
        if (open != this.open) {
            attempts.forEach { (forward, tries) -> takeBack(forward, tries) }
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

    /** [forward] is no more to be restored, or starts anew: what is known of its tries goes, and one on its way is taken back. */
    fun forget(forward: SavedForward) {
        attempts.keys.filter(forward::sameTarget).forEach { kept -> attempts.remove(kept)?.let { takeBack(kept, it) } }
        failures.keys.removeAll(forward::sameTarget)
        changed()
    }

    private fun takeBack(forward: SavedForward, tries: Attempts) {
        if (tries.step?.asked == true) cancel(forward)
    }

    private fun check(forward: SavedForward) {
        val tries = attempts.getOrPut(forward) { Attempts() }
        val listed = forwards.firstOrNull(forward::isOf)
        if (listed != null && !listed.gone) {
            tries.step = null
            if (tries.runningSince == null) tries.runningSince = now()
            failures.remove(forward)
            return
        }
        // The state that shows the forward just made can come after the answer; once it does, a gone one is lost again.
        tries.step?.let { step -> if (step.block == null || step.block != listed?.block) return }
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
        val step = Step(asked = true)
        tries.step = step
        make(forward) { answer -> answered(forward, tries, step, answer) }
    }

    private fun answered(forward: SavedForward, tries: Attempts, step: Step, answer: ForwardAnswer) {
        // The person gave it up, or the connection ended, as its answer was on the way: it must not stay open unasked.
        if (attempts[forward] !== tries) {
            if (forward !in saved()) answer.block?.let(close)
            return
        }
        // The state showed it running before the answer came.
        if (tries.step !== step) return
        if (answer.status == "ok") {
            tries.step = answer.block?.let { Step(block = it) }
        } else {
            failures[forward] = answer
            val wait = RETRY_MS.getOrNull(tries.made - 1)
            tries.step = wait?.let { Step() }?.also { next ->
                later(wait) {
                    if (attempts[forward] === tries && tries.step === next) {
                        tries.step = null
                        check(forward)
                        changed()
                    }
                }
            }
        }
        changed()
    }

    internal companion object {
        val RETRY_MS = listOf(2_000L, 10_000L, 30_000L)
        const val STEADY_MS = 60_000L
    }
}
