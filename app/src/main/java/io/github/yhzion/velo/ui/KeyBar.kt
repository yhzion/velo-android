package io.github.yhzion.velo.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.ui.theme.KeyCap
import io.github.yhzion.velo.ui.theme.KeyCapColors
import io.github.yhzion.velo.ui.theme.KeyStrip
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.ShownTap
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.keyLegendPadding
import io.github.yhzion.velo.ui.theme.veloSizes
import kotlin.math.roundToInt

internal val FUNCTION_KEY_CODES = (KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12).associateBy { code ->
    "F${code - KeyEvent.KEYCODE_F1 + 1}"
}

internal val KEY_CODES = mapOf(
    "Esc" to KeyEvent.KEYCODE_ESCAPE, "Tab" to KeyEvent.KEYCODE_TAB, "BackTab" to KeyEvent.KEYCODE_TAB, "Enter" to KeyEvent.KEYCODE_ENTER,
    "Left" to KeyEvent.KEYCODE_DPAD_LEFT, "Right" to KeyEvent.KEYCODE_DPAD_RIGHT,
    "Up" to KeyEvent.KEYCODE_DPAD_UP, "Down" to KeyEvent.KEYCODE_DPAD_DOWN,
    "Home" to KeyEvent.KEYCODE_MOVE_HOME, "End" to KeyEvent.KEYCODE_MOVE_END,
    "PgUp" to KeyEvent.KEYCODE_PAGE_UP, "PgDn" to KeyEvent.KEYCODE_PAGE_DOWN,
    "Space" to KeyEvent.KEYCODE_SPACE, "Backspace" to KeyEvent.KEYCODE_DEL, "Delete" to KeyEvent.KEYCODE_FORWARD_DEL,
) + FUNCTION_KEY_CODES

/**
 * The character a bar key in [KEY_CODES] types, sent with its keycode: a space for Space (#213), as
 * a hardware keyboard sends it, and 0 for a key that types none. The core drops a key's text below
 * 0x20, so Space sent without it would type nothing unless Ctrl or Alt were armed.
 */
internal fun barKeyChar(code: Int): Int = if (code == KeyEvent.KEYCODE_SPACE) ' '.code else 0

/** The meta state a key of [KEY_CODES] is sent with, before an armed modifier adds its own: Shift+Tab is Tab with Shift (#219). */
internal fun keyMeta(key: String): Int = when (key) {
    "BackTab" -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    else -> 0
}

/** The key that pastes the clipboard into the pane, as the pane menu's Paste does (#219): it sends no key of its own. */
internal const val PasteKey = "Paste"

/** The key bar's modifiers: a tap arms one for the next key, a double tap locks it for every key (#654), another tap takes it back. */
val StickyKeys = setOf("Ctrl", "Alt", "Shift")

/**
 * The text a key shows, in capitals for a named key and three letters for Ctrl, so that every word on a cap fits the
 * narrowest one at one size (Legends board); a screen reader says [spokenKeyName] instead.
 */
internal fun keyName(key: String): String = when {
    key == "Ctrl" -> "CTL"
    key in KEY_CODES || key in StickyKeys -> key.uppercase()
    else -> key
}

/**
 * What a screen reader says for [key], the one name the key bar and the Keyboard settings use,
 * as the boards name them: a short label or a symbol in full words, a key named in a word as it is.
 */
fun spokenKeyName(key: String): String = when (key) {
    "Ctrl" -> "Control"
    "Esc" -> "Escape"
    "BackTab" -> "Shift Tab"
    "PgUp" -> "Page Up"
    "PgDn" -> "Page Down"
    "-" -> "Minus"
    "|" -> "Pipe"
    "/" -> "Slash"
    "~" -> "Tilde"
    "$" -> "Dollar sign"
    "&" -> "Ampersand"
    ">" -> "Greater than"
    in FUNCTION_KEY_CODES -> "F ${key.drop(1)}"
    else -> key
}

/** The meta state the next key is sent with while [armed] waits. */
fun stickyMeta(armed: Set<String>): Int =
    (if ("Ctrl" in armed) KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else 0) or
        (if ("Alt" in armed) KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON else 0) or
        (if ("Shift" in armed) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)

/**
 * The one key for the four arrows (#669): held like a joystick, it sends the arrow the finger slides toward and repeats it as
 * a held arrow key does, and a flick sends one. It sends no key of its own. The rule is the core's ([ArrowStickRules]).
 */
internal const val ArrowsKey = "Arrows"

/** The arrows the Arrows key sends, in the order a screen reader offers them: each at its code - 1 in `ArrowStick.Arrow`. */
internal val ArrowKeys = listOf("Up", "Down", "Left", "Right")

private fun arrowOf(bits: Long): String? = ArrowKeys.getOrNull((bits and 7L).toInt() - 1)

/**
 * The Arrows key as the core keeps it (#669, `native/src/input/ArrowStick.zig`), and what its last event makes the bar do.
 * [code] is the core's value as it crosses JNI (`ArrowStick.pack`): the bar passes it back with the next event, and reads
 * from it only what to do now.
 */
@JvmInline
value class ArrowStep(val code: Long) {
    /** The arrow to send now, if any. */
    val send: String? get() = arrowOf(code shr 8)

    /**
     * Whether [send] is sent as a tap of its key sends it, as the finger lifts (a flick, or a turn the hold had not sent
     * yet), rather than a hold's.
     */
    val flick: Boolean get() = (code shr 11) and 1L == 1L

    /** The arrow whose run of sends ends now: the finger left it, lifted or was taken away. */
    val stop: String? get() = arrowOf(code shr 12)

    /** When to ask the core again if nothing else comes first (uptime ms): the hold's next send; null for no time. */
    val wakeMillis: Long? get() = if ((code shr 15) and 1L == 1L) code shr 16 else null

    companion object {
        /** No finger on the key. */
        val Idle = ArrowStep(0L)
    }
}

/** What the bar tells the core of the Arrows key, at the codes of `ArrowStick.Event`. */
enum class ArrowStickEvent(val code: Int) {
    /** A finger landed on the key. */
    Down(0),
    /** The finger moved. */
    Move(1),
    /** The finger left the screen. */
    Up(2),
    /** The touch was taken away. */
    Cancel(3),
    /** The time the last step named came ([ArrowStep.wakeMillis]), and nothing else did. */
    Due(4),
}

/**
 * The rule of the Arrows key (#669). The app's is the core's ([NativeArrowStickRules]); a JVM test, which cannot load the
 * core, provides its own through [LocalArrowStickRules].
 */
interface ArrowStickRules {
    /**
     * The Arrows key after [event] at [nowMillis] (uptime ms), [state] the step before it: the finger [dx], [dy] px from
     * where it landed, a dead zone of [slop] px around that point, and the hold's [timing] (the settings' Joystick part,
     * #792, or [JoystickTiming.Default]): its delay from the finger's leaving the dead zone to the first send, then its
     * interval for the arrow held.
     */
    fun step(state: ArrowStep, event: ArrowStickEvent, dx: Float, dy: Float, slop: Float, nowMillis: Long, timing: JoystickTiming): ArrowStep
}

/** The core's rule of the Arrows key ([VeloCore.arrowStick]). */
object NativeArrowStickRules : ArrowStickRules {
    override fun step(state: ArrowStep, event: ArrowStickEvent, dx: Float, dy: Float, slop: Float, nowMillis: Long, timing: JoystickTiming) =
        ArrowStep(VeloCore.arrowStick(state.code, event.code, dx, dy, slop, nowMillis,
            delayMillis = timing.delayMillis, verticalMillis = timing.verticalMillis, horizontalMillis = timing.horizontalMillis))
}

val LocalArrowStickRules = staticCompositionLocalOf<ArrowStickRules> { NativeArrowStickRules }

/** Each modifier's code, as the core's `ModifierLock.Key` numbers it. */
private val ModifierCodes = mapOf("Ctrl" to 0, "Alt" to 1, "Shift" to 2)

/**
 * Whether a key's lift is drawn on a surface of its own with its first frame on time (#809, `KeyOnset.onSurface`):
 * every key of a bar on its surface. It was every key but its sticky modifiers: a modifier's lift frame carried the
 * latch's recomposition — the bar's keys and the shadow's nodes re-measured — and missed its deadline for about a
 * third of the taps on the Velvet, so its measured 51 ms stood (#419). #837 made that frame as light as another
 * key's — the latch is read where the cap composes and draws, and the window's own readers follow a frame behind —
 * and on the same hours' interleaved runs a modifier's lift is late no more than the others', so it takes the
 * press's 33 ms too. The rule stays per key so that a measured exception can be named again; the in-window bar
 * keeps its measured late frame for every key.
 */
internal fun surfaceLiftOnTime(key: String, barSurface: Boolean): Boolean = barSurface

/** The latch of a cap no tap arms: one instance, so that a cap whose armed answer never changes is skipped as before (#837). */
private val NeverLatched: () -> Boolean = { false }

/** What a screen reader hears of a locked modifier, in place of the "Selected" of an armed one (#654). */
internal const val LockedKeyState = "Locked"

/**
 * The key bar's modifiers as the core keeps them (#654, `native/src/input/ModifierLock.zig`): whether each of Ctrl, Alt
 * and Shift is armed for the next key or locked for every key, and the last tap, which a second one soon after makes a
 * double tap. [code] is the core's value as it crosses JNI (`ModifierLock.pack`): the bar passes it back with each
 * change, and reads only each modifier's hold from it, two bits from bit 2 × its code (idle 0, armed 1, locked 2).
 */
@JvmInline
value class ModifierState(val code: Long) {
    private fun hold(key: String): Long = ModifierCodes[key]?.let { (code shr (2 * it)) and 3L } ?: 0L

    /** The modifiers the next key is sent with, armed or locked: each is drawn down, in the latched blue. */
    val latched: Set<String> get() = StickyKeys.filterTo(LinkedHashSet()) { hold(it) == 1L || hold(it) == 2L }

    /** The modifiers that stay for every key until a tap lets them go. */
    val locked: Set<String> get() = StickyKeys.filterTo(LinkedHashSet()) { hold(it) == 2L }

    /** Whether [key] is latched now, armed or locked. */
    fun holds(key: String): Boolean = hold(key) != 0L

    companion object {
        /** Nothing armed or locked, and no tap to make a double tap of. */
        val None = ModifierState(0L)
    }
}

/**
 * The rules of the key bar's modifiers (#654). The app's are the core's ([NativeModifierLockRules]); a JVM test, which
 * cannot load the core, provides its own through [LocalModifierLockRules].
 */
interface ModifierLockRules {
    /**
     * [state] after a tap on [key], its finger down at [downMillis] and up at [upMillis] (uptime ms): a tap on a locked
     * modifier lets it go, a second tap on one that comes down within [doubleTapMillis] of the first's leaving locks it,
     * and any other arms it or lets it go.
     */
    fun tap(state: ModifierState, key: String, downMillis: Long, upMillis: Long, doubleTapMillis: Long): ModifierState

    /** [state] after a key used the modifiers: the armed ones let go, the locked ones stay. */
    fun used(state: ModifierState): ModifierState

    /** A key with its own modifiers was sent. Keep the holds, but end the double tap. */
    fun intervened(state: ModifierState): ModifierState

    /** [state] with only the modifiers of [keys] kept, armed or locked: a layout that no longer shows one lets it go (#380). */
    fun only(state: ModifierState, keys: Set<String>): ModifierState
}

/** The core's modifier rules ([VeloCore.modifierTap], [VeloCore.modifierUsed], [VeloCore.modifierOnly]). */
object NativeModifierLockRules : ModifierLockRules {
    override fun tap(state: ModifierState, key: String, downMillis: Long, upMillis: Long, doubleTapMillis: Long) =
        ModifierState(VeloCore.modifierTap(state.code, ModifierCodes[key] ?: -1, downMillis, upMillis, doubleTapMillis))

    override fun used(state: ModifierState) = ModifierState(VeloCore.modifierUsed(state.code))

    override fun intervened(state: ModifierState) = ModifierState(VeloCore.modifierIntervened(state.code))

    override fun only(state: ModifierState, keys: Set<String>) =
        ModifierState(VeloCore.modifierOnly(state.code, keys.fold(0) { bits, key -> ModifierCodes[key]?.let { bits or (1 shl it) } ?: bits }))
}

val LocalModifierLockRules = staticCompositionLocalOf<ModifierLockRules> { NativeModifierLockRules }

/**
 * The modifiers of one key bar (#654): the core's answers ([rules]) kept as the state the bar is drawn from. A tap is
 * timed on [now] (uptime ms) as its finger lands on the key and as it leaves, and the tap the bar sends right after is
 * judged at those times: the finger's leaving is heard as what the tap then does ([touched]). A click with no finger (a
 * screen reader's, a keyboard's) is timed as it comes. [doubleTapMillis] is Android's double-tap timeout.
 */
internal class BarModifiers(private val rules: ModifierLockRules, private val now: () -> Long, private val doubleTapMillis: Long) {
    /** The core's value, which the next change starts from. */
    var state by mutableStateOf(ModifierState.None)

    /** When a finger landed on each modifier it holds or has just left. */
    private val pressed = HashMap<String, Long>()

    /** When the finger left each modifier that the bar taps next. */
    private val lifted = HashMap<String, Long>()

    /** The modifiers the next key is sent with: armed or locked. */
    val latched: Set<String> get() = state.latched

    /** The modifiers that stay until they are tapped. */
    val locked: Set<String> get() = state.locked

    /**
     * Whether [key] is latched now (armed or locked), read when it runs (#837): the read the surface bar's caps take
     * where they compose and draw, so a tap on a modifier recomposes that cap alone and the bar, its keys' measure and
     * the shadow's layout do not move with it. [latchedOf] is the one instance of it — handing the same object across
     * the surface bar's bridge at every write recomposes nothing.
     */
    fun latchedNow(key: String): Boolean = state.holds(key)

    /** The one instance of [latchedNow], for the surface bar's caps to read ([KeyBarSurfaceState.latched]). */
    val latchedOf: (String) -> Boolean = { key -> latchedNow(key) }

    /**
     * What [touch] on [key] is told as latched ([KeyStrokes.touch]): as a finger lands, whether the key is latched now;
     * as it leaves a modifier, whether the tap that follows lets it go, so that a tap that locks a modifier is heard and
     * felt as its latch, and one that unlocks it as its release. A key that is no modifier is never latched.
     */
    fun touched(key: String, touch: KeyTouch): Boolean {
        if (key !in StickyKeys) return false
        lifted -= key
        when (touch) {
            KeyTouch.Down -> pressed[key] = now()
            KeyTouch.Cancel -> pressed -= key
            KeyTouch.Up -> {
                val up = now().also { lifted[key] = it }
                return key !in rules.tap(state, key, pressed[key] ?: up, up, doubleTapMillis).latched
            }
        }
        return key in latched
    }

    /**
     * The modifiers after a tap on [key], at the times its finger landed and left; a tap no finger left (a click) lands
     * and leaves now. The caller keeps them ([state]).
     */
    fun tapped(key: String): ModifierState {
        val down = pressed.remove(key)
        val up = lifted.remove(key) ?: return now().let { rules.tap(state, key, it, it, doubleTapMillis) }
        return rules.tap(state, key, down ?: up, up, doubleTapMillis)
    }

    /** Apply the tap to both the bar and the live editor; send any earlier composition before arming. */
    fun applyTap(tap: ModifierState, input: TerminalInputView) {
        val meta = stickyMeta(tap.latched)
        if (takesComposedKey(meta) && !takesComposedKey(input.stickyMeta)) input.finishBarComposition()
        state = tap
        input.stickyMeta = meta
    }

    /** A key used the modifiers: the armed ones let go, the locked ones stay. */
    fun used() {
        state = rules.used(state)
    }

    /** Only the modifiers of [keys] are kept. */
    fun only(keys: Set<String>) {
        state = rules.only(state, keys)
    }
}

/** Categories in the settings picker. The first three also defined the order of the original fixed-order bar. */
enum class KeyGroup(val caption: String) {
    Modifiers("Modifiers"), Editing("Editing"), Navigation("Navigation"), Function("Function keys")
}

private val NAVIGATION_KEYS = setOf("Left", "Down", "Up", "Right", ArrowsKey, "Home", "End", "PgUp", "PgDn")

/** Only movement by one step and deletion repeat; a held Enter never submits twice, nor a held Paste pastes twice. */
internal val REPEAT_KEYS = setOf("Backspace", "Delete", "Left", "Down", "Up", "Right")

fun keyGroup(key: String): KeyGroup = if (key in FUNCTION_KEY_CODES) KeyGroup.Function else legacyKeyGroup(key)

private fun legacyKeyGroup(key: String): KeyGroup = when (key) {
    in StickyKeys -> KeyGroup.Modifiers
    in NAVIGATION_KEYS -> KeyGroup.Navigation
    else -> KeyGroup.Editing
}

/**
 * The saved one row as the settings read it from the phone. Older releases always drew modifiers, editing keys and
 * navigation keys in that order, and one saved then (not [ordered]) is read so. Every edit of the row is the core's
 * ([KeyLayoutRules]).
 */
internal fun readKeyOrder(saved: String, ordered: Boolean): List<String> {
    val keys = saved.split(',').filter { it.isNotBlank() }.distinct()
    return if (ordered) keys else keys.sortedBy { legacyKeyGroup(it).ordinal }
}

/**
 * How the key bar lays out its caps ([keyCaps]): [widths] for the caps of one row, in [rows] rows of
 * [columns], [gap] between two of them; a bar that [scrolls] is wider than its room and moves sideways.
 */
internal data class KeyCaps(val widths: List<Int>, val gap: Int, val rows: Int = 1, val scrolls: Boolean = false) {
    /** The cells in a row: every key of the one row, or the two-row grid's columns. */
    val columns: Int get() = widths.size
}

/**
 * The caps of a bar with [available] room inside its padding (#218): [columns] cells in each of [rows]
 * rows (one row: one cell for each key), every cap the same width, [gap] between two of them. A cap
 * needs the widest legend with its room in [need], and at least [floor]. When the columns leave a cap
 * that much, they share the room, a pixel the share cannot split going to the first ones; when they
 * do not, every cap takes that least width and the bar scrolls, all its rows as one block (#380).
 * Whether an upright bar takes the two-row grid is the core's rule ([KeyLayoutRules.usesGrid]), from
 * whether the one row fits here ([keyBarOneRowFits]).
 */
internal fun keyCaps(need: List<Int>, floor: Int, gap: Int, available: Int, columns: Int = need.size, rows: Int = 1): KeyCaps {
    if (columns <= 0) return KeyCaps(emptyList(), gap, rows)
    val least = maxOf(floor, need.maxOrNull() ?: floor)
    if (least * columns + gap * (columns - 1) > available) return KeyCaps(List(columns) { least }, gap, rows, scrolls = true)
    val room = available - gap * (columns - 1)
    return KeyCaps(List(columns) { room / columns + if (it < room % columns) 1 else 0 }, gap, rows)
}

/**
 * The group of [key], which picks its cap's colours (#381): the key layout rules' answer ([KeyLayoutRules.group], the
 * core's in the app), asked once for a key.
 */
@Composable
fun rememberKeyCapGroup(key: String): KeyCapGroup {
    val rules = LocalKeyLayoutRules.current
    return remember(rules, key) { rules.group(key) }
}

/**
 * The key bar's measures in whole pixels (#380), the same for the workspace's bar and for a screen that judges it from
 * outside (the Keyboard settings, #382): [gap] between two caps and around them, two halves of whole pixels, and the
 * least cap [floor] (`sizes.key`).
 */
internal data class KeyBarMetrics(val gap: Int, val floor: Int)

/** [KeyBarMetrics] at [uiSize] on a screen of [density] px per dp. */
internal fun keyBarMetrics(uiSize: UiSize, density: Float): KeyBarMetrics {
    val sizes = veloSizes(uiSize)
    fun px(dp: Dp) = (dp.value * density).roundToInt()
    return KeyBarMetrics(gap = px(sizes.keyGap / 2) * 2, floor = px(sizes.key))
}

/**
 * The workspace key bar's width in dp (#380, #382): the pane column it spans, on a window [windowWidthDp] wide inside its
 * safe-drawing insets at [uiSize]. The column is what the outer margins ([outerXDp] on each side), the rail and the
 * [gapDp] beside it leave, less an open sidebar beside the panes ([sidebarBesideDp], 0 for none or one over them) and
 * the gap beside it. [workspaceMargins] gives the gap and the margins. Take the window's width from its pixels (px ÷
 * density), not `Configuration.screenWidthDp`, which is cut to a whole dp; the workspace rounds the rail and the gap to
 * whole pixels, so near the edge of fitting the answer can still be a pixel or two off.
 */
internal fun workspaceKeyBarWidth(windowWidthDp: Float, uiSize: UiSize, outerXDp: Float, gapDp: Float, sidebarBesideDp: Float = 0f): Float =
    windowWidthDp - 2 * outerXDp - veloSizes(uiSize).rail.value - gapDp - if (sidebarBesideDp > 0f) sidebarBesideDp + gapDp else 0f

/**
 * Whether the keys of the one row fit in one row on a bar [barWidth] px wide (#380): every cap at least
 * [KeyBarMetrics.floor] and as wide as the widest legend with its room. [need] is each key's legend with that room, in
 * px: the max intrinsic width of its `KeyLegend`, padded by [keyLegendPadding] on each side, at the cap's height (a cap
 * never gives the room back). An upright window whose one row does not fit takes the two-row grid
 * ([KeyLayoutRules.usesGrid]); the workspace's bar judges by this.
 */
internal fun keyBarOneRowFits(need: List<Int>, barWidth: Int, metrics: KeyBarMetrics): Boolean =
    !keyCaps(need, metrics.floor, metrics.gap, barWidth - 2 * metrics.gap).scrolls

/** The test tag of [key]'s cap, as the KeyBar board names it: `key-slash`, `key-ctrl`, `key-left`; another bar's caps take its [prefix]. */
internal fun keyTestTag(key: String, prefix: String = "key"): String = "$prefix-" + when (key) {
    "/" -> "slash"
    else -> key.lowercase()
}

/**
 * The keys in the saved order, as Velo keycaps (Caps board, #381) on a touch bar (#142, #218): caps of one width
 * across the bar, `sizes.keyGap` between them and around them ([keyCaps]). The strip rounds as the
 * pane card above it does ([radius]); the caps keep their own corners. A cap is as wide as the widest legend
 * with its room ([keyLegendPadding]), so a word set larger by Android's font scale widens every cap.
 * Each key takes the taps up to halfway to the next, and the first and the last of a row up to the
 * strip's ends. When the one row would leave the caps narrower than `sizes.key` on an [upright] window,
 * a bar given a [grid] shows that two-row grid instead (#380, [KeyLayoutRules.usesGrid]): its columns of
 * one width, an empty cell taking its room with nothing drawn, no tap and no screen reader focus. Each
 * time it shows the grid it tells [onTwoRows] its width in dp, and whenever the keys it shows change, [onShown] gets
 * them (an armed modifier the new layout lacks then lets go, #380). A bar too narrow for its layout scrolls
 * sideways, two rows as one block, the edge with more keys beyond it fading out. A sticky key in
 * [armed] stays down, in the latched blue, until the next key uses it; one also in [locked] stays so until
 * it is tapped again, and a screen reader hears it as [LockedKeyState] (#654). While the bar is not [enabled]
 * (the panes' input is paused: [paneInputPaused]) every key is drawn faded, whole, and takes no tap.
 * [onKey] sends a key, with whether a hold repeated it; [onTouch] tells what a finger does on a key as it
 * happens ([KeyTouch]): down, up before the key is sent, or a touch that ended as a scroll and sends nothing.
 * Each time the bar places its keys it tells [places] where they stand across it ([KeyPlaces]). The Arrows key
 * ([ArrowsKey], #669) sends no key of its own: it sends the arrows, as [arrowStick] tells them, and a slide on it
 * never scrolls the bar.
 *
 * A bar that is not the workspace's (the Keyboard settings' Try it bar, #402) names its parts with its own [tag]
 * (`<tag>-bar`, `<tag>-esc`), says each key as [spoken] gives it, and shows on a key of [taps] the tap given for it
 * ([ShownTap]): the key held with no finger on it.
 *
 * [latched] hands the latch to the caps to read where each composes and draws, instead of this bar reading the armed
 * set here: the surface bar's caller gives its per-key read (one instance, so handing it across the bridge recomposes
 * nothing), and a tap on a modifier then recomposes that cap alone — never the bar, its keys' measure or the shadow's
 * layout, whose re-run was what made a modifier's lift frame miss its deadline for about a third of the taps on the
 * Velvet (#837). With [latched] here, [armed] is read by no cap and the caller passes an empty set; without it, the
 * in-window bar reads the set as it always did, through a state it keeps fresh.
 */
@Composable
internal fun KeyBar(
    keys: List<String>, armed: Set<String>, modifier: Modifier, enabled: Boolean = true, locked: Set<String> = emptySet(),
    radius: Dp = VeloTheme.radii.pane, upright: Boolean = LocalConfiguration.current.let { it.screenHeightDp > it.screenWidthDp },
    grid: KeyGrid? = null, onTwoRows: (Float) -> Unit = {}, onShown: (List<String>) -> Unit = {},
    onTouch: (String, KeyTouch) -> Unit = { _, _ -> },
    places: KeyPlaces? = null,
    tag: String = "key", spoken: (String) -> String = ::spokenKeyName, taps: Map<String, ShownTap> = emptyMap(),
    cellRects: KeyBarCells? = null,
    latched: ((String) -> Boolean)? = null,
    onKey: (String, Boolean) -> Unit,
) {
    val sizes = VeloTheme.sizes
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val rules = LocalKeyLayoutRules.current
    // The gap is two halves of whole pixels, so that it is the same between every two caps, and the strip's padding is one gap.
    val metrics = keyBarMetrics(VeloTheme.uiSize, density.density)
    val gap = metrics.gap
    val floor = metrics.floor
    val capHeight = with(density) { sizes.keyCap.roundToPx() }
    // The room on each side of a legend, which a cap keeps: the face's inset and the clear room inside the face.
    val legendPadding = keyLegendPadding()
    // Every key a layout can draw, so that either one's caps fit their labels: the grid keeps its own keys (#379).
    val legends = remember(keys, grid) { (keys + grid?.cells.orEmpty().filterNotNull()).distinct() }
    // Whether the last layout showed the grid and the keys it showed, set while it is measured; read once the strip is
    // placed, for [onTwoRows] and [onShown].
    val showsGrid = remember { booleanArrayOf(false) }
    val measuredKeys = remember { arrayOf(keys) }
    var twoRowWidth by remember { mutableStateOf<Float?>(null) }
    var shownKeys by remember { mutableStateOf<List<String>?>(null) }
    val onTwoRowsNow by rememberUpdatedState(onTwoRows)
    val onShownNow by rememberUpdatedState(onShown)
    val armedNow = rememberUpdatedState(armed)
    // The latch each cap reads, where the cap composes and draws (#837): a sticky cap takes the per-key read —
    // [latched] on the surface bar, or the set through [armedNow] in the window — and another cap is never latched.
    // The lambdas are made once here and read the latch's state when they run, so a tap on a modifier recomposes
    // that cap alone and nothing re-measures the bar for it.
    val capArmed = remember(latched, armedNow) {
        if (latched != null) {
            { k: String -> if (k in StickyKeys) ({ latched(k) }) else NeverLatched }
        } else {
            { k: String -> if (k in StickyKeys) ({ k in armedNow.value }) else NeverLatched }
        }
    }
    LaunchedEffect(twoRowWidth) { twoRowWidth?.let { onTwoRowsNow(it) } }
    LaunchedEffect(shownKeys) { shownKeys?.let { onShownNow(it) } }
    KeyStrip(modifier.testTag("$tag-bar").onPlaced {
        twoRowWidth = if (showsGrid[0]) it.size.width / density.density else null
        shownKeys = measuredKeys[0]
    }, radius) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val viewport = constraints.maxWidth
            SubcomposeLayout(Modifier.fillMaxWidth().horizontalScroll(scroll)) { _ ->
                // The labels alone first: how wide they are decides whether the one row fits, and so which layout the bar takes.
                val labels = subcompose(KeyBarSlot.Labels) {
                    for (key in legends) KeyLegend(key, Color.Unspecified, Modifier.padding(horizontal = legendPadding))
                }
                val needOf = legends.zip(labels) { key, label -> key to label.maxIntrinsicWidth(capHeight) }.toMap()
                val room = viewport - 2 * gap
                val rowNeed = keys.map(needOf::getValue)
                // A grid with no key left in it would leave the bar empty: the one row then stays.
                val twoRows = grid != null && grid.columns > 0 && rules.usesGrid(upright, oneRowFits = keyBarOneRowFits(rowNeed, viewport, metrics))
                showsGrid[0] = twoRows
                // The cells row 1 first, null for an empty one: the one row's keys, or the grid's two rows.
                val cells: List<String?> = if (twoRows) grid!!.cells else keys
                measuredKeys[0] = if (twoRows) cells.filterNotNull() else keys
                val caps = if (twoRows) keyCaps(cells.filterNotNull().map(needOf::getValue), floor, gap, room, columns = grid!!.columns, rows = 2)
                    else keyCaps(rowNeed, floor, gap, room)
                val columns = caps.columns
                // Between two cells, the first takes half the gap and the second the rest; at the strip's edge, a cell takes the
                // padding. Each cell keeps its own: a key does not grow over an empty cell beside it.
                fun start(i: Int) = if (i % columns == 0) gap else gap - gap / 2
                fun end(i: Int) = if (i % columns == columns - 1) gap else gap / 2
                fun top(i: Int) = if (i < columns) gap else gap - gap / 2
                fun bottom(i: Int) = if (i / columns == caps.rows - 1) gap else gap / 2
                val buttons = subcompose(KeyBarSlot.Keys) {
                    for ((i, key) in cells.withIndex()) {
                        if (key == null) {
                            // An empty cell: its room and nothing else, no node a finger or a screen reader can find.
                            key(i) { Box(Modifier) }
                            continue
                        }
                        key(key) {
                            // The cap stands inside the part of the bar it takes the taps in, half a gap from the next.
                            val insets = with(density) {
                                PaddingValues(start = start(i).toDp(), end = end(i).toDp(), top = top(i).toDp(), bottom = bottom(i).toDp())
                            }
                            // The Arrows key takes its finger itself, drawn held while it is on it, and sends the arrows (#669).
                            val stick = if (key == ArrowsKey) remember { ShownTap() } else null
                            KeyCap(key, { if (stick == null) onKey(key, false) }, armed = capArmed(key),
                                // The Arrows key takes its own pointer input (#669); a locked modifier tells a screen reader its state (#654).
                                // A key is one or the other: Arrows is no modifier, and a modifier is never Arrows.
                                modifier = (if (stick != null && enabled) arrowStick(stick, spoken, onTouch, onKey) else Modifier)
                                    .then(if (key in locked) Modifier.semantics { stateDescription = LockedKeyState } else Modifier),
                                contentDescription = LocalMacroKeys.current.macroLabel(key) ?: spoken(key), enabled = enabled,
                                holdRepeat = key in REPEAT_KEYS, onRepeat = { onKey(key, true) },
                                capInsets = insets, capModifier = Modifier.testTag(keyTestTag(key, tag)),
                                onTouch = { onTouch(key, it) }, shown = taps[key] ?: stick)
                        }
                    }
                }
                val children = buttons.mapIndexed { i, button ->
                    val width = caps.widths[i % columns] + start(i) + end(i)
                    val height = capHeight + top(i) + bottom(i)
                    button.measure(Constraints.fixed(width, height))
                }
                val rowHeight = { row: Int -> capHeight + top(row * columns) + bottom(row * columns) }
                val height = if (children.isEmpty()) capHeight + 2 * gap else (0 until caps.rows).sumOf(rowHeight)
                val layoutWidth = maxOf(viewport, children.take(columns).sumOf { it.width })
                layout(layoutWidth, height) {
                    var x = 0
                    var y = 0
                    val centres = if (places != null) HashMap<String, Float>() else null
                    // The rects in the bar's own order: the shadow draws its nodes in the map's order, and the
                    // screen reader's child order and the hardware keyboard's Tab order follow the drawing (#809).
                    val rects = if (cellRects != null) LinkedHashMap<String, IntRect>() else null
                    for ((i, child) in children.withIndex()) {
                        if (i > 0 && i % columns == 0) { x = 0; y += rowHeight(i / columns - 1) }
                        child.placeRelative(x, y)
                        cells[i]?.let { key -> centres?.put(key, x + child.width / 2f) }
                        cells[i]?.let { key -> rects?.put(key, IntRect(x, y, x + child.width, y + child.height)) }
                        x += child.width
                    }
                    // The arrows the Arrows key sends are heard from it, unless the bar has their own keys too (#669).
                    centres?.get(ArrowsKey)?.let { stick -> for (arrow in ArrowKeys) if (arrow !in centres) centres[arrow] = stick }
                    if (centres != null) places?.laid(centres, viewport, layoutDirection == LayoutDirection.Rtl) { scroll.value }
                    if (rects != null) cellRects?.placed(rects, layoutWidth, height, layoutDirection == LayoutDirection.Rtl) { scroll.value }
                }
            }
            if (scroll.canScrollBackward || scroll.canScrollForward) {
                val surface = KeyCapColors.strip
                val clear = surface.copy(alpha = 0f)
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                val left = remember(surface) { Brush.horizontalGradient(listOf(surface, clear)) }
                val right = remember(surface) { Brush.horizontalGradient(listOf(clear, surface)) }
                Box(Modifier.matchParentSize()) {
                    if (scroll.canScrollBackward) Box(Modifier.align(Alignment.CenterStart).width(sizes.icon).fillMaxHeight().background(if (rtl) right else left))
                    if (scroll.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(sizes.icon).fillMaxHeight().background(if (rtl) left else right))
                }
            }
        }
    }
}

private enum class KeyBarSlot { Labels, Keys }

/**
 * The Arrows key's touch (#669): the finger's way on the key, told to the core's rule ([ArrowStickRules]), which names the
 * arrows to send. It goes before the cap's own pointer input, in the first pass, and takes every change of the finger that
 * landed on the key: the cap sees no tap, and the bar no slide to scroll by. The finger's offset is counted from where it
 * landed, in px; the dead zone is the touch slop ([androidx.compose.ui.platform.ViewConfiguration]), and the hold's delay
 * and intervals are the settings' ([LocalJoystickTiming], #792), with the phone's long-press timeout where none are chosen. Each
 * event is timed as it comes on [LocalUptimeMillis], the clock the wait for the hold's next send is counted on while the
 * finger holds still. [shown] draws the cap held while the finger is on.
 *
 * The finger's landing and leaving are the Arrows key's own ([onTouch]). A hold's sends are told to [onKey] as repeats, its
 * first one too, so that each is heard and felt as a held arrow key's repeat; the arrow whose run of sends ends is told
 * cancelled ([KeyTouch.Cancel]), which ends its run and makes no sound. A flick, and a lift right after a turn to an arrow
 * the hold has not sent yet, are heard and felt as a tap of that arrow: the press as the finger landed on the key, and the
 * lift as the arrow's, which then is sent. A screen reader hears the key by its name ([spoken]) with the four arrows as its
 * actions, each sent as a click, and not as a button: the key has no click of its own to offer.
 */
@Composable
private fun arrowStick(shown: ShownTap, spoken: (String) -> String, onTouch: (String, KeyTouch) -> Unit, onKey: (String, Boolean) -> Unit): Modifier {
    val rules = LocalArrowStickRules.current
    // A change of the settings mid-hold is the next hold's: the one on the key keeps the timing it began with. A bar with
    // no settings behind it (a preview) holds the key as it always has.
    val chosen = LocalJoystickTiming.current
    val longPressMillis = LocalViewConfiguration.current.longPressTimeoutMillis
    val timing = chosen ?: JoystickTiming(longPressMillis, JoystickInterval.Standard.millis, JoystickInterval.Standard.millis)
    val now by rememberUpdatedState(LocalUptimeMillis.current)
    val touch by rememberUpdatedState(onTouch)
    val send by rememberUpdatedState(onKey)
    val actions = remember(spoken) { ArrowKeys.map { arrow -> CustomAccessibilityAction(spoken(arrow)) { send(arrow, false); true } } }
    return Modifier.clearAndSetSemantics { contentDescription = spoken(ArrowsKey); customActions = actions }.pointerInput(rules, shown, timing) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            down.consume()
            val slop = viewConfiguration.touchSlop
            var step = ArrowStep.Idle
            var at = down.position
            fun ask(event: ArrowStickEvent, position: Offset = at): ArrowStep =
                rules.step(step, event, position.x - down.position.x, position.y - down.position.y, slop, now(), timing).also { step = it }
            fun tell(told: ArrowStep) {
                told.stop?.let { touch(it, KeyTouch.Cancel) }
                val arrow = told.send ?: return
                if (!told.flick) return send(arrow, true)
                touch(ArrowsKey, KeyTouch.Cancel)
                touch(arrow, KeyTouch.Up)
                send(arrow, false)
            }
            shown.down()
            touch(ArrowsKey, KeyTouch.Down)
            ask(ArrowStickEvent.Down)
            var lifted: PointerInputChange? = null
            try {
                while (true) {
                    val wake = step.wakeMillis
                    val event = if (wake == null) awaitPointerEvent(PointerEventPass.Initial) else {
                        val wait = wake - now()
                        if (wait <= 0L) null else withTimeoutOrNull(wait) { awaitPointerEvent(PointerEventPass.Initial) }
                    }
                    if (event == null) {
                        tell(ask(ArrowStickEvent.Due))
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                    if (!change.pressed) {
                        // A touch taken away comes as a lift that is consumed already.
                        if (!change.isConsumed) lifted = change.also { it.consume() }
                        break
                    }
                    if (change.positionChanged()) {
                        change.consume()
                        at = change.position
                        tell(ask(ArrowStickEvent.Move))
                    }
                }
            } finally {
                val up = lifted
                if (up != null) {
                    val told = ask(ArrowStickEvent.Up, up.position)
                    tell(told)
                    if (!told.flick) touch(ArrowsKey, KeyTouch.Up)
                } else {
                    tell(ask(ArrowStickEvent.Cancel))
                    touch(ArrowsKey, KeyTouch.Cancel)
                }
                shown.up(up?.uptimeMillis)
            }
        }
    }
}

/**
 * Where each key of a key bar stands across it, so that a key's sound comes from the key's side (#385). The bar
 * writes it each time it places its keys ([laid]); whoever plays a key's sound asks [of] as the key is touched.
 * Open so a test can count the placements by overriding [laid], which runs only in the bar's placement (#837).
 */
internal open class KeyPlaces {
    private var centres: Map<String, Float> = emptyMap()
    private var width = 0
    private var rtl = false
    private var scrolled: () -> Int = { 0 }

    /**
     * The bar placed its keys: each key's centre in px from the start of the row ([centres], before any scroll and
     * before a right-to-left layout mirrors it), the [width] of the bar that shows, and how far it is [scrolled] now.
     */
    open fun laid(centres: Map<String, Float>, width: Int, rtl: Boolean, scrolled: () -> Int) {
        this.centres = centres
        this.width = width
        this.rtl = rtl
        this.scrolled = scrolled
    }

    /** [key]'s centre across the bar as it shows now: 0 its left edge, 1 its right; the middle for a key not on it. */
    fun of(key: String): Float = keyPlace(centres[key], scrolled(), width, rtl)
}

/**
 * A key's place across the bar that shows, 0 at its left edge and 1 at its right: its [centre] in px from the start
 * of the row, less what the row is [scrolled] by, over the bar's [width]; mirrored where the row runs right to left.
 * A key scrolled out of sight is at the edge it left by; with nothing known, the middle.
 */
internal fun keyPlace(centre: Float?, scrolled: Int, width: Int, rtl: Boolean): Float {
    if (centre == null || width <= 0) return 0.5f
    val across = ((centre - scrolled) / width).coerceIn(0f, 1f)
    return if (rtl) 1f - across else across
}

/**
 * Where the bar's keys stand, for the surface bar's shadow layer (#809): the bar on a surface of
 * its own reports its keys' cells here each time it places them, and the shadow — the nodes the
 * screen reader and the hardware keyboard use, drawn in the window while the faces are drawn on
 * the surface — lays its nodes at the very rects, so that a node is exactly where its cap is.
 * Null on every bar that draws in its own window; nothing then reads it. Open so a test can count the placements
 * by overriding [placed], which runs only in the bar's placement (#837).
 */
internal open class KeyBarCells {
    /** Each shown key's cell, in px from the bar's top-start, before any scroll and before mirroring. Snapshot state: whoever reads it in a layout re-lays when the bar re-places its keys. */
    private var rects by mutableStateOf<Map<String, IntRect>>(emptyMap())
    private var size by mutableStateOf(IntSize(0, 0))
    private var rtl by mutableStateOf(false)
    private var scrolled: () -> Int = { 0 }

    /** The bar placed its keys ([rects] in its own coordinates, in the bar's own order), [width] by [height] px, mirrored in [rtl], [scrolled] now. */
    open fun placed(rects: Map<String, IntRect>, width: Int, height: Int, rtl: Boolean, scrolled: () -> Int) {
        this.rects = LinkedHashMap(rects)
        this.size = IntSize(width, height)
        this.rtl = rtl
        this.scrolled = scrolled
    }

    /** The bar's size as it last placed its keys, in px; 0 by 0 before the first placing. */
    val barSize: IntSize get() = size

    /** Each shown key's cell as it shows now, in px from the bar's top-left, with the scroll and mirroring taken. */
    fun cells(): Map<String, IntRect> {
        val by = scrolled()
        return if (!rtl && by == 0) rects else rects.mapValues { (_, r) ->
            val left = if (rtl) size.width - r.right - by else r.left - by
            IntRect(left, r.top, left + r.width, r.bottom)
        }
    }
}
