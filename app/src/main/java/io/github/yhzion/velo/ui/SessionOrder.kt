package io.github.yhzion.velo.ui

import io.github.yhzion.velo.HostConnection

/**
 * The order of a remote's sessions (#316). It lives on the Rex server and every client lists it: a move names the
 * session and the session it goes before, as `session.move` does, and never an index. The rules are the core's
 * ([ReorderRules]); these only put the ids to them.
 */

/** One session to move: [session] goes before [before], or to the end when [before] is null. */
data class SessionMove(val session: String, val before: String?)

/** The move [place] makes of [session] in [order]: the session it names by its index, or the end. */
fun sessionMove(order: List<String>, session: String, place: RowPlace): SessionMove =
    SessionMove(session, place.before?.let(order::getOrNull))

/** Move Up ([up]) or Move Down of [session] in [order] by [rules]; null at the end it faces, or for a session not in it. */
fun sessionStep(rules: ReorderRules, order: List<String>, session: String, up: Boolean): SessionMove? {
    val index = order.indexOf(session)
    if (index < 0) return null
    return rules.step(order.size, index, up)?.let { sessionMove(order, session, it) }
}

/** [order] after [move], by the rules' order of the indices; [order] as it is for a session not in it. */
fun movedSessions(rules: ReorderRules, order: List<String>, move: SessionMove): List<String> {
    val index = order.indexOf(move.session)
    if (index < 0) return order
    val place = RowPlace(move.before?.let(order::indexOf)?.takeIf { it >= 0 })
    return rules.moved(order.size, index, place).map(order::get)
}

/** What a screen reader hears after a session moved: its [name], then its place: "review, 2 of 4". */
fun sessionMovedNote(name: String, place: Int, count: Int): String = "$name, $place of $count"

/**
 * The order the sidebar shows for a remote's sessions after a move it sent ([order]), until the server's list differs
 * from the one it had then ([base]): the next `session.list` after the move, or one after another change.
 */
data class HeldOrder(val base: List<String>, val order: List<String>)

/** How long a held order waits for the server's list at most: a move the server refused shows the old order again. */
const val SESSION_ORDER_HOLD_MS = 3_000L

/** Sends [move]; the server tells every client (`session_moved`) and the core lists the sessions again. */
internal fun HostConnection.moveSession(move: SessionMove) {
    op("moveSession", "session" to move.session, "before" to move.before)
}
