package io.github.yhzion.velo.core

import androidx.compose.runtime.mutableStateMapOf

/**
 * The shown panes that are scrolled back into their history, of every connection, as the cores tell it
 * ([CoreListener.onPaneScrolled]). Snapshot state, so it may be told on any thread. A pane goes from here when it is at
 * its newest output again and when its surface goes, so nothing of a closed connection stays.
 */
internal object PaneScrolls {
    private val back = mutableStateMapOf<Pair<CoreListener, String>, Unit>()

    fun told(of: CoreListener, block: String, isBack: Boolean) {
        if (isBack) back[of to block] = Unit else back.remove(of to block)
    }

    fun isBack(of: CoreListener, block: String): Boolean = (of to block) in back
}
