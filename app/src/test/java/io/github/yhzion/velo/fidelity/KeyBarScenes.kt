package io.github.yhzion.velo.fidelity

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import io.github.yhzion.velo.ui.KeyBarBoard
import io.github.yhzion.velo.ui.KeyBarBoardKeys
import io.github.yhzion.velo.ui.WithBoardKeyRules

// The key bar boards of the key bar canvas (#378: WsBarKeyBar, WsClosedKeyBar, WsOpenKeyBar, their Land boards and
// WsBarKeyBarScroll), drawn on the canvas's own workspace frame ([KeyBarBoard], which a debug build also shows on a
// device). The boards' two rows are a grid with an empty place (#380); until the bar draws it, the keys are the
// one-row order that splits into the same rows.

/** The key bar boards' screens, for [FidelityScenes]. */
val KeyBarScenes: Map<String, @Composable () -> Unit> = linkedMapOf(
    // The folded Fold8 upright has Control armed (WsClosedKeyBar).
    "workspace-key-bar" to {
        WithBoardKeyRules { KeyBarBoard(KeyBarBoardKeys, if (LocalConfiguration.current.let { it.screenWidthDp == 475 && it.screenHeightDp > 475 }) setOf("Ctrl") else emptySet()) }
    },
    "workspace-key-bar-scroll" to { WithBoardKeyRules { KeyBarBoard(ScrollKeys, emptySet()) } },
)

/** Sixteen keys, as many as the board that scrolls. */
private val ScrollKeys = listOf("Esc", "Ctrl", "Alt", "Home", "PgUp", "Backspace", "Up", "Space", "/", "Tab", "Shift", "End", "PgDn", "Left", "Down", "Right")
