package io.github.yhzion.velo

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.IdentityHashMap

/** A terminal block and the session it is of, as [BlockStreams.wantStreams] names it. */
data class SessionBlock(val session: String, val block: String)

/**
 * Streams for blocks of sessions a remote does not show: what draws a tab of another session (a
 * card of the overview or of the window wheel, #504) asks for the tab's terminal blocks while it
 * is on screen. A [HostConnection] in the app, a fake in the JVM tests.
 */
interface BlockStreams {
    /**
     * [owner] wants [blocks] streamed from now on, in place of what it wanted before; an empty
     * set is [dropStreams]. The remote streams what any owner wants. Blocks of the session it
     * shows stream anyway and may be named or left out.
     */
    fun wantStreams(owner: Any, blocks: Set<SessionBlock>)

    /** [owner] wants nothing any more. */
    fun dropStreams(owner: Any)
}

/**
 * What every owner wants of one remote, and the core's copy of it: [send] gets the whole set as
 * `VeloCore.demandBlocks` takes it, each time the union changes. Owners are told apart by
 * identity. Main thread only.
 */
internal class StreamDemand(private val send: (String) -> Unit) {
    private val wants = IdentityHashMap<Any, Set<SessionBlock>>()

    /** The union the core heard last. */
    var sent: Set<SessionBlock> = emptySet()
        private set

    fun want(owner: Any, blocks: Set<SessionBlock>) {
        if (blocks.isEmpty()) wants.remove(owner) else wants[owner] = blocks.toSet()
        push()
    }

    fun drop(owner: Any) {
        if (wants.remove(owner) != null) push()
    }

    /** The remote is connected again: it hears the set once more. Nothing is said of an empty one. */
    fun resend() {
        if (sent.isNotEmpty()) send(demandJson(sent))
    }

    private fun push() {
        val union = wants.values.flatMapTo(LinkedHashSet()) { it }
        if (union == sent) return
        sent = union
        send(demandJson(union))
    }
}

/**
 * `{"blocks":[{"session":…,"block":…}]}`, the text `VeloCore.demandBlocks` takes. The blocks are
 * in the order of their session, then their id: the owners are held by identity, in no order
 * that one run shares with the next, and one set reads the same each time it is sent.
 */
internal fun demandJson(blocks: Set<SessionBlock>): String = buildJsonObject {
    putJsonArray("blocks") {
        for (b in blocks.sortedWith(compareBy({ it.session }, { it.block }))) addJsonObject {
            put("session", b.session)
            put("block", b.block)
        }
    }
}.toString()
