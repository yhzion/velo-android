package io.github.yhzion.velo.ui

/**
 * The order of the saved remotes (#317). It is the phone's own: [io.github.yhzion.velo.HostStore] keeps it and no
 * server is told. A move names the remote and the row it goes before, as a session's move does ([SessionMove]); the
 * rules are the core's ([ReorderRules]), and these only put the ids to them.
 */

/** One remote to move: [remote] (its id) goes before the row [before], or to the end when [before] is null. */
data class RemoteMove(val remote: String, val before: String?)

/** The drag's group of the remote rows ([LiftTarget.group]): no remote's id, which starts `remote:`. */
const val REMOTES_GROUP = "remotes"

/** The move [place] makes of [remote] in [order]: the row it names by its index, or the end. */
fun remoteMove(order: List<String>, remote: String, place: RowPlace): RemoteMove =
    RemoteMove(remote, place.before?.let(order::getOrNull))

/** Move Up ([up]) or Move Down of [remote] in [order] by [rules]; null at the end it faces, or for a remote not in it. */
fun remoteStep(rules: ReorderRules, order: List<String>, remote: String, up: Boolean): RemoteMove? {
    val index = order.indexOf(remote)
    if (index < 0) return null
    return rules.step(order.size, index, up)?.let { remoteMove(order, remote, it) }
}

/** [order] after [move], by the rules' order of the indices; [order] as it is for a remote not in it. */
fun movedRemotes(rules: ReorderRules, order: List<String>, move: RemoteMove): List<String> {
    val index = order.indexOf(move.remote)
    if (index < 0) return order
    val place = RowPlace(move.before?.let(order::indexOf)?.takeIf { it >= 0 })
    return rules.moved(order.size, index, place).map(order::get)
}
