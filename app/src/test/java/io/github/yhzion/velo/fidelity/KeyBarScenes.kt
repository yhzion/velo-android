package io.github.yhzion.velo.fidelity

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import io.github.yhzion.velo.ui.KeyBarBoard
import io.github.yhzion.velo.ui.KeyBarBoardKeys
import androidx.compose.runtime.CompositionLocalProvider
import io.github.yhzion.velo.ui.KeyGrid
import io.github.yhzion.velo.ui.LocalKeyLayoutRules
import io.github.yhzion.velo.ui.UneditedKeyLayoutRules

// The key bar boards of the key bar canvas (#378: WsBarKeyBar, WsClosedKeyBar, WsOpenKeyBar, their Land boards and
// WsBarKeyBarScroll), drawn on the canvas's own workspace frame ([KeyBarBoard], which a debug build also shows on a
// device). On an upright board where the one row does not fit, the bar shows the boards' two-row grid with its empty
// cell (#380); the core's answer which layout shows is the stand-in's ([UneditedKeyLayoutRules]).

/** The key bar boards' screens, for [FidelityScenes]. */
val KeyBarScenes: Map<String, @Composable () -> Unit> = linkedMapOf(
    // The folded Fold8 upright has Control armed (WsClosedKeyBar).
    "workspace-key-bar" to {
        CompositionLocalProvider(LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
            KeyBarBoard(KeyBarBoardKeys, if (LocalConfiguration.current.let { it.screenWidthDp == 475 && it.screenHeightDp > 475 }) setOf("Ctrl") else emptySet(),
                grid = BoardGrid)
        }
    },
    "workspace-key-bar-scroll" to {
        CompositionLocalProvider(LocalKeyLayoutRules provides UneditedKeyLayoutRules()) { KeyBarBoard(KeyBarBoardKeys, emptySet(), grid = ScrollGrid) }
    },
)

/** The boards' two-row grid ([io.github.yhzion.velo.ui.KeyBarBoardGrid]): Up over Down, the sixth cell of row 1 empty. */
private val BoardGrid = KeyGrid(6, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))

/** The grid of the board that scrolls: fifteen keys in eight columns, more than the bar holds, the last cell of row 1 empty. */
private val ScrollGrid = KeyGrid(8, listOf("Esc", "Ctrl", "Alt", "Home", "PgUp", "Backspace", "Up", null,
    "/", "Tab", "Shift", "End", "PgDn", "Left", "Down", "Right"))
