package io.github.yhzion.velo.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceControl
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.yhzion.velo.KeySoundCore
import io.github.yhzion.velo.KeySoundNative
import io.github.yhzion.velo.KeySounds
import io.github.yhzion.velo.KeyVoice
import io.github.yhzion.velo.NativeKeySoundCore
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.LocalKeyLiftBoost
import io.github.yhzion.velo.ui.theme.NativeKeyLiftBoost
import io.github.yhzion.velo.ui.theme.ShownTap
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
 * A tap arms or takes back a modifier and sends nothing. `-e surface true` draws the bar's caps on a
 * surface of their own ([KeySurfaceBar], #809, a Stage A prototype: no screen reader nodes, no insets
 * handling), with the measurement's present fence on that surface; the board's frame stays as it is.
 * Each key is felt as on the workspace (#384), and
 * `-e feel press=0.8,release=0.4,catch_tick=0.6,latch_delay=40` tries other strengths of the key feel table by name
 * ([parseFeelTuning]); `-e preset blue` feels as a key feel preset does (#401: hand, water, felt, red, blue, domes;
 * Pebbles in hand by default). Each moment and what it played is logged under the tag `VeloKeyFeel`.
 *
 * `-e measure on` measures when each press's face, vibration and sound start (#386, [KeyOnsetMeasure], docs/perf.md
 * "Key press feel"): the key sounds play through the core with every frame silence (`KeySoundNative.measure`), so the
 * stream opens on a silent phone and nothing is heard. `-e align off` tells each sense at once, as a phone the core
 * does not align does (edge.3), to measure against. `-e measure report` sums up what was measured so far, in logcat
 * under `VeloKeyOnset`; the rows are in `key-onsets.csv` in the app's external files.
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
    /** Each sense at once, as a phone the core does not align ([KeyStrokeRules.aligns]). */
    private var alignOff by mutableStateOf(false)
    /** The real bar on a surface of its own (`-e surface true`, #809 Stage B1). */
    private var surfaceBar by mutableStateOf(false)
    /** Stage A's prototype caps (`-e proto true`), kept for the z-order evidence experiments. */
    private var protoBar by mutableStateOf(false)
    /** The z-order evidence flags: the surface above the window's content (`-e ztop true`), and the window's own opaque block drawn over the bar's rect (`-e cover true`). */
    private var zTop by mutableStateOf(false)
    private var coverOver by mutableStateOf(false)
    private var barControl by mutableStateOf<SurfaceControl?>(null)
    /** While measuring: the probe, and the key sounds it hears through the silent core. */
    private var measure by mutableStateOf<KeyOnsetMeasure?>(null)
    private var sounds by mutableStateOf<KeySounds?>(null)
    private val bar = Any()

    override fun onCreate(savedInstanceState: Bundle?) {
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        read(intent)
        setContent {
            val rules = LocalKeyLayoutRules.current
            val shown = remember(rules, grid, keys) { rules.grid(grid, keys) }
            val strokeRules = LocalKeyStrokeRules.current
            val aligned = remember(strokeRules, alignOff) { if (alignOff) object : KeyStrokeRules by strokeRules { override fun aligns() = false } else strokeRules }
            CompositionLocalProvider(LocalFeelTuning provides tuning, LocalKeyStrokeRules provides aligned, LocalKeyOnsetProbe provides measure, LocalKeyLiftBoost provides NativeKeyLiftBoost) {
                val feel = rememberKeyFeel(preset = preset)
                val heard = sounds
                DisposableEffect(heard) {
                    heard?.barShown(bar, true)
                    onDispose { heard?.barShown(bar, false) }
                }
                // The feel first, then the sound, as on the workspace. The board's bar on its surface
                // plans a lift at the press's display time for every key but a sticky modifier, as the
                // workspace's does (#809).
                val strokes = rememberKeyStrokes(feel, { stroke -> heard?.stroke(stroke, 0.5f) }, { Log.d(FeelTag, "$it") },
                    barSurface = { key -> surfaceLiftOnTime(key, surfaceBar) })
                val barTouch: (String, KeyTouch) -> Unit = { key, touch -> strokes.touch(key, rules.group(key), touch, key in REPEAT_KEYS, key in armed) }
                val barKey: (String, Boolean) -> Unit = { key, repeated ->
                    strokes.sent(key, rules.group(key), repeated, key in REPEAT_KEYS, key in armed)
                    if (key in StickyKeys) armed = if (key in armed) armed - key else armed + key
                }
                // The hosted caps read the latch where they draw (#837): the one instance, as the workspace's
                // [BarModifiers.latchedOf] is, so handing it over the bridge recomposes nothing.
                val latchedOf = remember { { k: String -> k in armed } }
                // The window's own copy of the latch, one frame behind (#837): the board's slot and its shadow
                // read it, so a tap on a modifier recomposes the window in the frame after the lift's, while the
                // hosted caps draw from the state. The board's own bars draw from the state too (through the caps).
                val windowLatch = remember { WindowLatch({ armed }, { emptySet() }) }
                LaunchedEffect(windowLatch) { windowLatch.follow() }
                KeyBarBoard(keys, emptySet(), size, enabled = !paused, grid = shown, latched = latchedOf,
                    bar = if (surfaceBar) {
                        {
                            // The real bar on a surface of its own (#809, Stage B1): the same host the
                            // workspace's slot uses, with the board's own inputs. The measure's present
                            // fence rides the hosted bar's own surface.
                            var hostedBarSize by remember { mutableStateOf(IntSize.Zero) }
                            var hostingFailed by remember { mutableStateOf(false) }
                            val barTaps = remember(keys, shown) { (keys + shown.cells.filterNotNull()).distinct().associateWith { ShownTap() } }
                            // The board has nothing that covers the bar; before the report the in-window
                            // bar sets the slot's height and the host fills it, as in the workspace (#809).
                            Box {
                                if (!hostingFailed) KeyBarSurfaceHost(keys, windowLatch.armed,
                                    if (hostedBarSize.height <= 0) Modifier.matchParentSize() else Modifier,
                                    enabled = !paused, locked = windowLatch.locked,
                                    radius = VeloTheme.radii.pane, upright = with(LocalConfiguration.current) { screenHeightDp > screenWidthDp },
                                    grid = shown, uiSize = size, hapticsOn = true, taps = barTaps,
                                    onTouch = barTouch, onKey = barKey, places = null,
                                    barSize = hostedBarSize, onBarSize = { if (it != hostedBarSize) hostedBarSize = it },
                                    latched = latchedOf,
                                    onHostedView = { view -> measure?.presentHostView = view },
                                    onHostingFailed = { hostingFailed = true })
                                if (hostingFailed || hostedBarSize.height <= 0)
                                    KeyBar(keys, armed, Modifier, enabled = !paused,
                                        upright = with(LocalConfiguration.current) { screenHeightDp > screenWidthDp },
                                        grid = shown, onTouch = barTouch, onKey = barKey)
                            }
                        }
                    } else if (protoBar) {
                        {
                            // Stage A's prototype, kept for the z-order evidence experiments (`-e cover`, `-e ztop`).
                            Box {
                                KeySurfaceBar(grid = shown, armed = armed, size = size, enabled = !paused,
                                    zTop = zTop,
                                    onTouch = barTouch, onKey = barKey,
                                    onSurfaceControl = { control -> barControl = control },
                                    onCommitted = { frameTime, commit -> measure?.barFrameCommitted(frameTime, commit) })
                                // The z-order evidence: the window draws an opaque block over the bar's rect,
                                // after the surface view in the composition order.
                                if (coverOver) {
                                    Box(Modifier.fillMaxWidth().height(with(LocalDensity.current) { 220.dp })
                                        .background(Color(0xFFC03030)))
                                }
                            }
                        }
                    } else null,
                    onTouch = barTouch, onKey = barKey)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    override fun onResume() {
        super.onResume()
        sounds?.foreground(true)
    }

    override fun onPause() {
        sounds?.foreground(false)
        super.onPause()
    }

    override fun onDestroy() {
        stopMeasuring()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        measure?.touched(ev)
        return super.dispatchTouchEvent(ev)
    }

    /** Measures from now on, as [mode] ("on" aligned, "off" each sense at once): the core goes silent first. */
    private fun startMeasuring(mode: String) {
        stopMeasuring()
        KeySoundNative.measure(true)
        sounds = KeySounds(this, TimedKeySoundCore, enabled = { true }).also { if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) it.foreground(true) }
        measure = KeyOnsetMeasure(this, mode).also {
            // The Stage A prototype reports its own presents; the real bar on its surface uses the
            // exact fence on its hosted root ([KeyOnsetMeasure.presentSurface]).
            it.barSurfaceMode = protoBar
            it.start()
        }
        // A run of presses outlasts the screen's timeout: the screen stays on while measuring, and only then.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /**
     * The core, with every sound asked for by time: one with no plan (each sense at once, "off") is asked for now, so
     * that the core keeps where it placed it too (`KeySoundNative.onsets`). Placed that way it starts with the next
     * stretch the stream writes, as a sound with no time does, while the stream's timestamps are sound.
     */
    private object TimedKeySoundCore : KeySoundCore by NativeKeySoundCore {
        override fun play(voice: KeyVoice, barPosition: Float) = playAt(voice, barPosition, System.nanoTime())
        override fun repeatTick(hold: Long, nowMillis: Long, barPosition: Float): Long = repeatTickAt(hold, nowMillis, barPosition, System.nanoTime())
    }

    private fun stopMeasuring() {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        measure?.stop()
        measure = null
        sounds?.release()
        sounds = null
        KeySoundNative.measure(false)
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
        alignOff = intent.getStringExtra("align") == "off"
        // The board's bar on its surface when the extra says so, or as the phone itself decides
        // (#809: the debugging flag, else the phone's own default) when it does not. `-e surface
        // false` keeps the board's in-window bar whatever the phone decides.
        surfaceBar = when (intent.getStringExtra("surface")) {
            "true" -> true
            "false" -> false
            else -> surfaceKeyBarEnabled(applicationContext)
        }
        protoBar = intent.getStringExtra("proto") == "true"
        zTop = intent.getStringExtra("ztop") == "true"
        coverOver = intent.getStringExtra("cover") == "true"
        when (intent.getStringExtra("measure")) {
            "on" -> startMeasuring(if (alignOff) "off" else "on")
            "report" -> measure?.report()
            "off" -> stopMeasuring()
        }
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
    bar: (@Composable () -> Unit)? = null,
    onTouch: (String, KeyTouch) -> Unit = { _, _ -> }, onKey: (String, Boolean) -> Unit = { _, _ -> },
    latched: ((String) -> Boolean)? = null,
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
                    if (bar != null) bar() // The caller's bar in the same slot: the surface prototype's (#809).
                    // With [latched] here the caps read the latch where they draw (#837) and [armed] is read by no cap.
                    else KeyBar(keys, if (latched != null) emptySet() else armed, Modifier, enabled = enabled,
                        upright = h > w, grid = grid, onTouch = onTouch, onKey = onKey, latched = latched)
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
