package io.github.yhzion.velo.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.monoAt
import io.github.yhzion.velo.ui.theme.textAt

// The key bar on the workspace frame of the key bar canvas (#378, its Ws part): a pane card, a caption, the key bar
// and a plain rail over a grey block where the system keyboard is. Only the key bar is the app's; the frame around it
// is the board's, so that a capture and a board are compared key for key. The fidelity scenes draw it
// (KeyBarScenes.kt), and [KeyBarPreviewActivity] shows it on a device.

/** The boards' one-row order (WsOpenKeyBar). */
internal val KeyBarBoardKeys = listOf("/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Enter", "Shift", "Space", "Backspace")

/** The boards' two-row grid as saved (WsClosedKeyBar, #380): Up over Down, the sixth cell of row 1 empty. */
internal const val KeyBarBoardGrid = "Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right"

/**
 * Debug builds only. The key bar ([KeyBar]) on the key bar canvas's workspace frame, with no node and no connection,
 * filling the screen under hidden system bars so that the window is the board's: `-e keys Esc,Ctrl,Alt` (the one row),
 * `-e grid "Esc,Ctrl;Tab,"` (the two-row grid as saved: rows by `;`, cells by `,`, an empty cell empty; the boards' by
 * default), `-e armed Ctrl`, `-e size small|medium|large`, `-e paused true` for the bar while the panes' input is
 * paused. The core decides which layout shows, as on the workspace.
 * A tap arms or takes back a modifier and sends nothing. Each key is felt as on the workspace (#384), and
 * `-e feel press=0.8,release=0.4,catch_tick=0.6,latch_delay=40` tries other strengths of the key feel table by name
 * ([parseFeelTuning]); `-e preset blue` feels as a key feel preset does (#401: hand, water, felt, red, blue, domes;
 * Pebbles in hand by default). Each moment and what it played is logged under the tag `VeloKeyFeel`.
 *
 *     adb shell am start -n io.github.yhzion.velo/.ui.KeyBarPreviewActivity -e armed Ctrl
 */
class KeyBarPreviewActivity : ComponentActivity() {
    private var keys by mutableStateOf(KeyBarBoardKeys)
    private var grid by mutableStateOf(KeyBarBoardGrid)
    private var armed by mutableStateOf(emptySet<String>())
    private var size by mutableStateOf(UiSize.Medium)
    private var paused by mutableStateOf(false)
    private var tuning by mutableStateOf(FeelTuning.None)
    private var preset by mutableStateOf(KeyFeelPreset.Default)

    override fun onCreate(savedInstanceState: Bundle?) {
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        read(intent)
        setContent {
            val rules = LocalKeyLayoutRules.current
            val shown = remember(rules, grid, keys) { rules.grid(grid, keys) }
            CompositionLocalProvider(LocalFeelTuning provides tuning) {
                val feel = rememberKeyFeel(preset = preset)
                val strokes = rememberKeyStrokes(feel, { Log.d(FeelTag, "$it") })
                KeyBarBoard(keys, armed, size, enabled = !paused, grid = shown,
                    onTouch = { key, touch -> strokes.touch(key, rules.group(key), touch, key in REPEAT_KEYS, key in armed) }) { key, repeated ->
                    strokes.sent(key, rules.group(key), repeated, key in REPEAT_KEYS, key in armed)
                    if (key in StickyKeys) armed = toggleSticky(armed, key)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        keys = intent.getStringExtra("keys")?.split(',')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: KeyBarBoardKeys
        grid = intent.getStringExtra("grid") ?: KeyBarBoardGrid
        armed = intent.getStringExtra("armed")?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()
        size = UiSize.parse(intent.getStringExtra("size"))
        paused = intent.getStringExtra("paused").toBoolean()
        val named = intent.getStringExtra("preset")
        preset = KeyFeelPreset.ofSetting(named)
        if (named != null && named != preset.setting) Log.w(FeelTag, "preset: cannot read \"$named\", ${preset.setting} instead")
        Log.i(FeelTag, "preset: ${preset.setting}")
        val feel = intent.getStringExtra("feel")
        tuning = parseFeelTuning(feel) { Log.w(FeelTag, "feel: cannot read \"$it\"") }
        if (feel != null) Log.i(FeelTag, "feel: $feel")
    }
}

/** The log tag of the key feel's moments and tuning. */
private const val FeelTag = "VeloKeyFeel"

/** The height of the block that stands for the system keyboard on the board of a window [w] by [h]. */
private fun keyboardHeight(w: Int, h: Int) = when {
    w == 894 -> 170
    w == 751 -> 200
    w == 821 -> 330
    w == 1088 -> 300
    else -> 290
}

/**
 * The board's frame around the key bar of [keys], [armed] lit, at [size], paused unless [enabled]; [onKey] gets a tapped
 * key. On an upright window where the one row does not fit, the bar shows [grid] (#380).
 */
@Composable
internal fun KeyBarBoard(
    keys: List<String>, armed: Set<String>, size: UiSize = UiSize.Medium, enabled: Boolean = true, grid: KeyGrid? = null,
    onTouch: (String, KeyTouch) -> Unit = { _, _ -> }, onKey: (String, Boolean) -> Unit = { _, _ -> },
) {
    val window = LocalConfiguration.current
    val w = window.screenWidthDp
    val h = window.screenHeightDp
    VeloTheme(size) {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(Modifier.weight(1f).fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(
                        Modifier.weight(1f).fillMaxWidth().testTag("pane").clip(RoundedCornerShape(16.dp)).background(Color(0xFF0F1015))
                            .border(1.5.dp, Color(0xFF4C7FB8), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        for (line in listOf("~/velo-android main", "❯ git log --oneline -3", "ec84fbe chore(release): prepare 2.17.3",
                            "8104f8b refactor: remove dead code", "e1d9692 chore(release): prepare 2.17.2", "❯ vim app/src/main/KeyBar.kt", "❯"))
                            Text(line, Modifier.height(20.dp), style = monoAt(13f), color = Color(0xFFD9D9DE), maxLines = 1)
                    }
                    Row(Modifier.height(24.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFE07B53)))
                        Text("datamaker vm · work", style = textAt(13f), color = Color(0xFFB4B4BA), maxLines = 1)
                    }
                    KeyBar(keys, armed, Modifier, enabled = enabled, upright = h > w, grid = grid, onTouch = onTouch, onKey = onKey)
                }
                Column(
                    Modifier.width(56.dp).fillMaxHeight().clip(RoundedCornerShape(28.dp)).background(Color(0xFF0B0C0E)).padding(top = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("10:20", style = textAt(15f, FontWeight.Bold), color = Color(0xFFF5F8FE))
                    repeat(2) { Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(Color(0xFF26272B))) }
                }
            }
            // A window lower than its board keeps room for the pane and the bar.
            Box(Modifier.fillMaxWidth().height(keyboardHeight(w, h).coerceAtMost((h - 200).coerceAtLeast(0)).dp).background(Color(0xFF2B2B2E)), contentAlignment = Alignment.Center) {
                Text("System keyboard", style = textAt(14f), color = Color(0xFF9A9AA1))
            }
        }
    }
}
