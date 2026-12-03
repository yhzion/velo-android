package io.github.yhzion.velo

import io.github.yhzion.velo.core.UiState

/**
 * The text scale of each pane (pinch, palette), 1 until it is changed, and the panes whose
 * scale a pinch is still changing. [send] hands a scale to the core: `live` while more steps
 * follow, so that the core keeps the glyphs it has and stretches them, and not live once the
 * scale has settled, when the core draws them again at that size, once (#334).
 */
class PaneScales(
    private val scales: MutableMap<String, Float>,
    private val send: (block: String, scale: Float, live: Boolean) -> Unit,
) {
    private val live = mutableSetOf<String>()
    private val alive = HashSet<String>()

    fun of(block: String): Float = scales[block] ?: 1f

    fun set(block: String, scale: Float, live: Boolean = false) {
        scales[block] = scale
        if (live) this.live += block else this.live -= block
        send(block, scale, live)
    }

    /** The scale of [block] stops changing: if a pinch was changing it, it is sent once more, settled. */
    fun settle(block: String) {
        if (live.remove(block)) send(block, of(block), false)
    }

    /** Every pinch is over: the gestures that made them were cut off and none ends by itself. */
    fun settleAll() {
        for (block in live.toList()) settle(block)
    }

    /**
     * Only blocks the server still lists are left: a pane that went takes its scale and its pinch
     * with it, while a pane of another tab or session keeps them for when it is shown again.
     * The state names every session's tabs and their terminal blocks, also for a session it does
     * not show ([state]'s blocks cover the blocks that are not terminal).
     */
    fun retain(state: UiState) {
        if (scales.isEmpty()) return
        // No view, or a list whose tabs are not read yet (a parked row, the state while a
        // session's view is on its way): empty is not the same as gone, so keep every scale
        // until it is known.
        if (state.session == null || state.sessions.isEmpty() || state.sessions.any { it.tabs == null }) return
        alive.clear()
        alive += state.blocks.keys
        for (session in state.sessions) for (tab in session.tabs.orEmpty()) {
            alive += tab.terminalBlocks
            tab.block?.let { alive += it }
        }
        scales.keys.retainAll(alive)
        live.retainAll(alive)
    }
}
