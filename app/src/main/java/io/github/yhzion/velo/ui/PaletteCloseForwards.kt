package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote

/** One running forward the Close Port Forward commands act on: [forward] of [remote] (#909). */
data class PaletteForward(val remote: Remote, val forward: ForwardInfo)

/** The palette's command that closes every running forward the inventory held when the rows were built (#909). */
const val CloseAllForwardsCommand = "Close All Port Forwards"

/** `Close Port Forward: <target> · <remote>`: the target as the remote's forward list writes it, then the host (#909). */
internal fun closeForwardLabel(target: String, remoteLabel: String): String =
    "Close Port Forward: $target · $remoteLabel"

/**
 * Builds the palette's Close Port Forward rows for [query] from the [remotes] already in memory (#909).
 *
 * The rows list every running forward of every connected remote: one row per forward, named with
 * its target and host as `Close Port Forward: <target> · <remote>`, plus one `Close All Port
 * Forwards` row that closes the whole inventory. Unlike the across-remote session and tab rows,
 * they are listed with a blank query too: forwards are few, and this list is the only place a
 * forward of an unfocused remote can be closed from. Remotes are walked in sidebar order with the
 * active remote first, [query] filters each label with the palette's rule ([PaletteQuery]), and
 * the forward rows are capped at [limit], rows that hold the query as typed first, so one remote
 * cannot drown local commands; the Close All row still closes every forward the inventory held,
 * not only the rows the cap shows.
 */
fun closeForwardCommands(
    remotes: List<PaletteRemote>,
    query: String = "",
    limit: Int = ACROSS_REMOTE_PALETTE_LIMIT,
): List<MenuItem<PaletteAction>> {
    if (limit <= 0) return emptyList()
    val search = PaletteQuery(query)
    val rows = PaletteCappedMatches<MenuItem<PaletteAction>>(search, limit)
    val targets = ArrayList<PaletteForward>()
    for (entry in orderedConnectedRemotes(remotes)) {
        val remoteLabel = paletteRemoteLabel(entry.remote)
        for (forward in entry.state.forwards) {
            targets.add(PaletteForward(entry.remote, forward))
            val label = closeForwardLabel(forwardLabel(forward, entry.state.forwards), remoteLabel)
            rows.add(MenuItem(PaletteAction.CloseForward(entry.remote, forward), label), label)
        }
    }
    val listed = rows.toList()
    if (targets.isNotEmpty() && search.matches(CloseAllForwardsCommand)) {
        return listed + MenuItem(PaletteAction.CloseAllForwards(targets), CloseAllForwardsCommand)
    }
    return listed
}

/**
 * Carries out a Close Port Forward [action] (#909) through the caller's [stopForward]. A forward
 * that ended since the rows were built closes nothing, and one whose tunnel was made again since
 * (#1421) closes by the new one: the close is fire-and-forget and the core ends the block, so the
 * rows claim no result.
 */
internal fun runCloseForwardAction(action: PaletteAction, stopForward: (Remote, ForwardInfo) -> Unit) {
    when (action) {
        is PaletteAction.CloseForward -> stopForward(action.remote, action.forward)
        is PaletteAction.CloseAllForwards -> for (target in action.targets) stopForward(target.remote, target.forward)
        else -> {}
    }
}
