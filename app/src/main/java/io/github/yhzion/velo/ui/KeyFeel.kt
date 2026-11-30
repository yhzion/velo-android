package io.github.yhzion.velo.ui

import android.content.ContentResolver
import android.database.ContentObserver
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings as SystemSettings
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import io.github.yhzion.velo.KeyFeelNative
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.LocalHapticsOn
import io.github.yhzion.velo.ui.theme.feel
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

// A key is felt twice, like a real key: as the finger lands and as it lifts (#384, boards Haptics and Unity). Which
// feel each moment gets is the core's table (native/src/input/KeyFeel.zig); this file plays what it is told.

/** What happened to a key, or in the key bar's editor: the core's `Moment` (`KeyFeel.zig`), whose names and codes these are. */
enum class KeyMoment(val code: Int, internal val zigName: String) {
    /** A finger came down on the key. */
    Down(0, "down"),
    /** The finger left the screen on the key. */
    Up(1, "up"),
    /** The touch became a scroll or was taken away: nothing is felt. */
    Cancel(2, "cancel"),
    /** A held key sent itself: at the long-press timeout, then at each repeat. */
    Repeat(3, "repeat"),
    /** A screen reader or a keyboard clicked the key: no finger came down or left. */
    Click(4, "click"),
    /** Keyboard settings: a long press lifted a key. */
    Lift(5, "lift"),
    /** Keyboard settings: the lifted key crossed into another cell. */
    Cross(6, "cross"),
    /** Keyboard settings: the key was dropped in place. */
    Drop(7, "drop"),
    /** Keyboard settings: the key was dropped off the bar. */
    Remove(8, "remove"),
}

/** The named strengths of the core's table (`Strength`), so that a debug build can try others ([FeelStep.strength]). */
enum class FeelStrength(val code: Int, internal val zigName: String) {
    Press(0, "press"),
    PressEscape(1, "press_escape"),
    PressNavigation(2, "press_navigation"),
    PressModifier(3, "press_modifier"),
    Release(4, "release"),
    CatchClick(5, "catch_click"),
    CatchTick(6, "catch_tick"),
    Unlatch(7, "unlatch"),
    Repeat(8, "repeat"),
    Lift(9, "lift");

    companion object {
        fun ofCode(code: Int): FeelStrength? = entries.firstOrNull { it.code == code }
        fun ofName(name: String): FeelStrength? = entries.firstOrNull { it.zigName == name }
    }
}

/** The composition primitives the table uses (`VibrationEffect.Composition.PRIMITIVE_*`): the core's `Primitive`. */
enum class HapticPrimitive(val code: Int, internal val zigName: String) {
    Click(1, "click"),
    Thud(2, "thud"),
    Tick(7, "tick"),
    LowTick(8, "low_tick");

    /** Its bit in what a device plays ([HapticOutput.supported]). */
    val bit: Int get() = 1 shl code
}

/** One primitive of a composed feel: [primitive]'s code at [scale] (0 to 1), [delayMillis] after the one before, as [strength]. */
data class FeelStep(val primitive: Int, val scale: Float, val delayMillis: Int, val strength: FeelStrength?)

/** What the table says to play. */
sealed interface Haptic {
    /** Nothing. */
    data object None : Haptic
    /** A `HapticFeedbackConstants` constant, through the view: Android's touch-vibration setting gates it there. */
    data class Constant(val constant: Int) : Haptic
    /** A composition of primitives, through the vibrator. */
    data class Compose(val steps: List<FeelStep>) : Haptic

    companion object {
        /** An answer packed as the core packs it (`KeyFeel.zig` `pack`); anything else is nothing. */
        fun unpack(ints: IntArray?): Haptic = when {
            ints == null || ints.isEmpty() -> None
            ints[0] == 1 && ints.size == 2 -> Constant(ints[1])
            ints[0] == 2 && ints.size > 1 && (ints.size - 1) % 4 == 0 -> Compose((1 until ints.size step 4).map { i ->
                FeelStep(ints[i], ints[i + 1] / 1000f, ints[i + 2], FeelStrength.ofCode(ints[i + 3]))
            })
            else -> None
        }
    }
}

/**
 * Which feel each key touch and each moment of the key bar's editor gets (#384). The app's are the core's
 * ([NativeKeyFeelRules], `native/src/input/KeyFeel.zig`); a JVM test, which cannot load the core, provides its own
 * through [LocalKeyFeelRules].
 */
interface KeyFeelRules {
    /**
     * What a device on API [sdk] that plays the primitives [supported] ([HapticPrimitive.bit]s) plays for [moment] on a
     * key of [group]; [latched] is whether the key, a modifier, was latched before this moment.
     */
    fun feel(group: KeyCapGroup, moment: KeyMoment, latched: Boolean, sdk: Int, supported: Int): Haptic
}

/** The core's key feel rules ([KeyFeelNative]). Each answer is asked once: the table does not change. */
object NativeKeyFeelRules : KeyFeelRules {
    private val answers = ConcurrentHashMap<Long, Haptic>()

    override fun feel(group: KeyCapGroup, moment: KeyMoment, latched: Boolean, sdk: Int, supported: Int): Haptic {
        val key = (supported.toLong() shl 32) or ((sdk.toLong() and 0xFFFF) shl 16) or
            ((group.code.toLong() and 0xF) shl 8) or ((moment.code.toLong() and 0x7F) shl 1) or (if (latched) 1L else 0L)
        return answers.getOrPut(key) { Haptic.unpack(KeyFeelNative.feel(group.code, moment.code, latched, sdk, supported)) }
    }
}

/** The key feel rules the key bar and its editor ask: the core's, unless a JVM test provides its own. */
val LocalKeyFeelRules = staticCompositionLocalOf<KeyFeelRules> { NativeKeyFeelRules }

/** A device's haptics: what it plays, a constant through the view, a composition through the vibrator. */
interface HapticOutput {
    /** The composition primitives the device plays ([HapticPrimitive.bit]s); none while not yet known. */
    val supported: Int
    /** Plays the `HapticFeedbackConstants` [constant]. */
    fun constant(constant: Int)
    /** Plays [steps] as one composition. */
    fun compose(steps: List<FeelStep>)
}

/**
 * The haptics of the device [view] is on. Which primitives the vibrator plays is asked once, as it is made, through
 * [ask]: off the main thread unless a test asks at once. A press before the answer plays the constant that stands in.
 */
class DeviceHapticOutput(
    private val view: View,
    ask: (() -> Unit) -> Unit = { question -> thread(name = "velo-haptics", isDaemon = true) { question() } },
) : HapticOutput {
    private val vibrator: Vibrator? = vibratorOf(view).takeIf { it?.hasVibrator() == true }

    @Volatile override var supported: Int = 0
        private set

    init {
        vibrator?.let { v -> ask { supported = supportedBy(v) } }
    }

    override fun constant(constant: Int) {
        view.performHapticFeedback(constant)
    }

    override fun compose(steps: List<FeelStep>) {
        val v = vibrator ?: return
        if (steps.isEmpty()) return
        val composition = VibrationEffect.startComposition()
        for (s in steps) composition.addPrimitive(s.primitive, s.scale.coerceIn(0f, 1f), s.delayMillis.coerceAtLeast(0))
        val effect = composition.compose()
        // A touch's usage: the system's touch intensity scales it, and Off silences it.
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        else @Suppress("DEPRECATION") v.vibrate(effect, TouchAudio)
    }

    private companion object {
        val TouchAudio: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

        fun vibratorOf(view: View): Vibrator? = if (Build.VERSION.SDK_INT >= 31)
            view.context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else view.context.getSystemService(Vibrator::class.java)

        fun supportedBy(v: Vibrator): Int =
            HapticPrimitive.entries.filter { v.areAllPrimitivesSupported(it.code) }.fold(0) { bits, p -> bits or p.bit }
    }
}

/**
 * Plays the feel of each key moment (#384): what [rules] say for [output] on API [sdk], while the Haptic feedback
 * setting ([appOn]) is on. A constant goes through the view, which follows Android's touch-vibration setting itself;
 * a composition goes through the vibrator, so it follows that setting here ([systemOn]). [tune] changes a step: a
 * debug build tries other strengths with it.
 */
class KeyFeelPlayer(
    private val rules: KeyFeelRules,
    private val output: HapticOutput,
    private val appOn: () -> Boolean,
    private val systemOn: () -> Boolean,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val tune: (FeelStep) -> FeelStep = { it },
) : (KeyStroke) -> Unit {
    /** Plays [moment] on a key of [group], [latched] before it. */
    fun play(group: KeyCapGroup, moment: KeyMoment, latched: Boolean = false) {
        if (!appOn()) return
        when (val h = rules.feel(group, moment, latched, sdk, output.supported)) {
            Haptic.None -> {}
            is Haptic.Constant -> output.constant(h.constant)
            is Haptic.Compose -> if (systemOn()) output.compose(h.steps.map(tune))
        }
    }

    override fun invoke(stroke: KeyStroke) = play(stroke.group, stroke.moment, stroke.latched)
}

/**
 * One moment of a key's stroke on the key bar: what each sense takes from the same event. The feel plays it (#384);
 * a key's sound (#385) and the alignment of the three (#386) take it too.
 */
data class KeyStroke(val key: String, val group: KeyCapGroup, val moment: KeyMoment, val latched: Boolean)

/**
 * Turns what the key bar tells ([KeyTouch] as a finger lands and leaves, and each key it sends) into the moments of
 * each key's stroke, and tells them to every one of [outputs]. A finger's key is felt as it lands and as it leaves, and
 * not again as it is sent after that; a key a hold sends is a repeat; a key sent with no finger (a screen reader's or a
 * keyboard's click) is felt once, as a click. A touch that turns into a scroll tells nothing more.
 */
class KeyStrokes(private val outputs: List<(KeyStroke) -> Unit>) {
    /** Keys a finger holds now. */
    private val held = mutableSetOf<String>()
    /** Keys a hold sent while the finger held them: no click follows their finger up. */
    private val heldSent = mutableSetOf<String>()
    /** Keys a finger just left, whose click is on its way and is not felt again. */
    private val released = mutableSetOf<String>()

    private fun tell(key: String, group: KeyCapGroup, moment: KeyMoment, latched: Boolean) {
        val stroke = KeyStroke(key, group, moment, latched)
        for (out in outputs) out(stroke)
    }

    /** A finger did [touch] on [key], of [group]; [latched]: whether the key, a modifier, is latched now. */
    fun touch(key: String, group: KeyCapGroup, touch: KeyTouch, latched: Boolean) {
        when (touch) {
            KeyTouch.Down -> {
                held += key
                heldSent -= key
                released -= key
                tell(key, group, KeyMoment.Down, latched)
            }
            KeyTouch.Up -> {
                held -= key
                if (!heldSent.remove(key)) released += key
                tell(key, group, KeyMoment.Up, latched)
            }
            KeyTouch.Cancel -> {
                held -= key
                heldSent -= key
                released -= key
                tell(key, group, KeyMoment.Cancel, latched)
            }
        }
    }

    /** The bar sent [key], of [group], [repeated] by a hold or not; [latched]: whether the key is latched before it toggles. */
    fun sent(key: String, group: KeyCapGroup, repeated: Boolean, latched: Boolean) {
        when {
            repeated -> tell(key, group, KeyMoment.Repeat, latched)
            key in held -> {
                heldSent += key
                tell(key, group, KeyMoment.Repeat, latched)
            }
            released.remove(key) -> {}
            else -> tell(key, group, KeyMoment.Click, latched)
        }
    }
}

/** The device's haptics, or a test's own. */
val LocalHapticOutput = staticCompositionLocalOf<HapticOutput?> { null }

/** Changes each step before it plays: a debug build tries other strengths with it ([KeyFeelPlayer]). */
val LocalFeelTuning = staticCompositionLocalOf<(FeelStep) -> FeelStep> { { it } }

private fun touchVibrationOn(resolver: ContentResolver): Boolean =
    SystemSettings.System.getInt(resolver, SystemSettings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

/** Android's touch-vibration setting, followed while it changes. */
@Composable
internal fun rememberTouchVibration(): () -> Boolean {
    val resolver = LocalView.current.context.contentResolver
    val on = remember(resolver) { java.util.concurrent.atomic.AtomicBoolean(touchVibrationOn(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { on.set(touchVibrationOn(resolver)) }
        }
        resolver.registerContentObserver(SystemSettings.System.getUriFor(SystemSettings.System.HAPTIC_FEEDBACK_ENABLED), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return remember(on) { { on.get() } }
}

/** The key feel player of the view this is drawn in, gated by the Haptic feedback setting ([on]) and Android's. */
@Composable
fun rememberKeyFeel(on: Boolean = LocalHapticsOn.current): KeyFeelPlayer {
    val view = LocalView.current
    val rules = LocalKeyFeelRules.current
    val given = LocalHapticOutput.current
    val tune = LocalFeelTuning.current
    val app by rememberUpdatedState(on)
    val system = rememberTouchVibration()
    val output = remember(view, given) { given ?: DeviceHapticOutput(view) }
    return remember(rules, output, tune, system) { KeyFeelPlayer(rules, output, { app }, system, tune = tune) }
}

/** The strokes of the key bar's keys, told to each of [outputs] ([KeyStrokes]). */
@Composable
fun rememberKeyStrokes(vararg outputs: (KeyStroke) -> Unit): KeyStrokes {
    val now by rememberUpdatedState(outputs.toList())
    return remember { KeyStrokes(listOf { stroke -> for (out in now) out(stroke) }) }
}

/**
 * The key bar editor's feel (#382, #384): a key lifted ([Feel.Lift]), crossing into another cell ([Feel.Step]),
 * dropped ([Feel.Confirm]) or dropped off the bar ([Feel.Remove]) plays the table's moment; any other [Feel] plays as
 * [io.github.yhzion.velo.ui.theme.rememberFeel] plays it.
 */
@Composable
fun rememberKeyEditorFeel(): (Feel) -> Unit {
    val player = rememberKeyFeel()
    val view = LocalView.current
    val on by rememberUpdatedState(LocalHapticsOn.current)
    return remember(player, view) {
        { f ->
            when (f) {
                Feel.Lift -> player.play(KeyCapGroup.Base, KeyMoment.Lift)
                Feel.Step -> player.play(KeyCapGroup.Base, KeyMoment.Cross)
                Feel.Confirm -> player.play(KeyCapGroup.Base, KeyMoment.Drop)
                Feel.Remove -> player.play(KeyCapGroup.Base, KeyMoment.Remove)
                else -> if (on) view.feel(f)
            }
        }
    }
}
