package io.github.yhzion.velo

import androidx.compose.runtime.mutableStateMapOf
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.ui.ForwardAnswer

/**
 * Makes the forwards the person chose to restore ([saved]) again on one connection (#1421): once the remote is connected,
 * and when the tunnel block of one is gone. One that could not be made is tried again after each of [RETRY_MS], and then
 * not before the next connection or [retry]. Main thread only.
 *
 * [make] asks the core for one and answers later. [close] ends the forward of a tunnel block. [later] runs its work after
 * that many milliseconds, and [now] is a clock in milliseconds.
 */
internal class ForwardRestorer(
    private val saved: () -> List<SavedForward>,
    private val make: (SavedForward, (ForwardAnswer) -> Unit) -> Unit,
    private val close: (String) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
) {
    private class Attempts {
        var made = 0
        /** An answer or the next try is on its way. */
        var waiting = false
        /** When the forward was first seen running since it was last made. */
        var runningSince: Long? = null
    }

    private val attempts = HashMap<SavedForward, Attempts>()
    private val failures = mutableStateMapOf<SavedForward, ForwardAnswer>()
    private var open = false
    private var forwards = emptyList<ForwardInfo>()

    /** Why [forward] could not be made; null when it runs, or was not tried on this connection. */
    fun failure(forward: SavedForward): ForwardAnswer? = failures[forward]

    /** The connection can make forwards now ([open]) and has [forwards]. A connection that opens starts every count again. */
    fun update(open: Boolean, forwards: List<ForwardInfo>) {
        if (open != this.open) {
            attempts.clear()
            failures.clear()
        }
        this.open = open
        this.forwards = forwards
        if (open) saved().forEach(::check)
    }

    /** Try [forward] again now, with every try it had before forgotten. */
    fun retry(forward: SavedForward) {
        forget(forward)
        if (open && forward in saved()) check(forward)
    }

    /** [forward] is no more to be restored, or starts anew: what is known of its tries goes. */
    fun forget(forward: SavedForward) {
        attempts.keys.removeAll(forward::sameTarget)
        failures.keys.removeAll(forward::sameTarget)
    }

    private fun check(forward: SavedForward) {
        val tries = attempts.getOrPut(forward) { Attempts() }
        if (forwards.any { forward.isOf(it) && !it.gone }) {
            if (tries.runningSince == null) tries.runningSince = now()
            failures.remove(forward)
            return
        }
        if (tries.waiting) return
        // A forward that ran for a while and ended is a new loss. One that ends as soon as it is made uses up its tries.
        tries.runningSince?.let { since -> if (now() - since >= STEADY_MS) tries.made = 0 }
        tries.runningSince = null
        if (tries.made > RETRY_MS.size) return
        tries.made++
        tries.waiting = true
        make(forward) { answer -> answered(forward, tries, answer) }
    }

    private fun answered(forward: SavedForward, tries: Attempts, answer: ForwardAnswer) {
        // The person gave it up while it was being made: it must not stay open.
        if (forward !in saved()) {
            answer.block?.let(close)
            return
        }
        // Another connection, or a retry, has tries of its own.
        if (attempts[forward] !== tries) return
        tries.waiting = false
        if (answer.status == "ok") return
        failures[forward] = answer
        val wait = RETRY_MS.getOrNull(tries.made - 1) ?: return
        tries.waiting = true
        later(wait) {
            if (attempts[forward] === tries) {
                tries.waiting = false
                if (forward in saved()) check(forward)
            }
        }
    }

    internal companion object {
        val RETRY_MS = listOf(2_000L, 10_000L, 30_000L)
        const val STEADY_MS = 60_000L
    }
}
