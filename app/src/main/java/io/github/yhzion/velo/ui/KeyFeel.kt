package io.github.yhzion.velo.ui

import android.content.ContentResolver
import android.content.Context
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
import io.github.yhzion.velo.ui.theme.LocalHapticsOn
import io.github.yhzion.velo.ui.theme.feel
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// A key is felt twice, like a real key: as the finger lands and as it lifts (#384, boards Haptics and Unity). Which
// feel each moment ([KeyStroke], KeyStrokes.kt) gets in each key feel preset (#401) is the core's table
// (native/src/input/KeyFeel.zig); this file plays what it is told.

/**
 * A key feel preset (#401): what a key sounds and feels like. [setting] is the stored `keySound` value and the core's
 * `Preset` name, [code] its code.
 */
enum class KeyFeelPreset(val code: Int, val setting: String) {
    /** Pebbles in hand. */
    Hand(0, "hand"),
    /** Pebbles by water. */
    Water(1, "water"),
    /** Pebbles on felt. */
    Felt(2, "felt"),
    /** Red switches. */
    Red(3, "red"),
    /** Blue switches. */
    Blue(4, "blue"),
    /** Capacitive domes. */
    Domes(5, "domes");

    companion object {
        /** The preset of a setting nobody changed: the core's `Preset.default`. */
        val Default = Hand

        /** The preset stored as [value] (`keySound`); [Default] for nothing stored or a value not known. */
        fun ofSetting(value: String?): KeyFeelPreset = entries.firstOrNull { it.setting == value } ?: Default
    }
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
    Lift(9, "lift"),
    /** A press's second step (Blue switches' landing, Capacitive domes' tail), by key group as [Press] is. */
    Follow(10, "follow"),
    FollowEscape(11, "follow_escape"),
    FollowNavigation(12, "follow_navigation"),
    FollowModifier(13, "follow_modifier");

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

    /** Where its length sits in [HapticOutput.lengths]: the core's `Primitive.lengthShift`. */
    val lengthShift: Int get() = when (this) {
        Click -> 0
        Thud -> 8
        Tick -> 16
        LowTick -> 24
    }

    companion object {
        /** How long the primitive of [code] lasts in [lengths], in ms; 0 for one not known or not said. */
        fun lengthIn(code: Int, lengths: Int): Int = entries.firstOrNull { it.code == code }?.let { (lengths ushr it.lengthShift) and 0xFF } ?: 0

        /** [millis] of each primitive ([HapticPrimitive] to ms), packed a byte each as the core reads them; 0 for none. */
        fun lengths(millis: Map<HapticPrimitive, Int>): Int =
            millis.entries.fold(0) { bits, (p, ms) -> bits or (ms.coerceIn(0, 255) shl p.lengthShift) }
    }
}

/**
 * One primitive of a composed feel: [primitive]'s code at [scale] (0 to 1), as [strength]; [delayMillis] is Android's
 * pause after the one before ends, which the core timed from the device's lengths so that a second step starts on the
 * sound's beat.
 */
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
        /** How many a step takes in a packed answer (`KeyFeel.zig` `packed_step`). */
        const val PackedStep = 4

        /** An answer packed as the core packs it (`KeyFeel.zig` `pack`); anything else is nothing. */
        fun unpack(ints: IntArray?): Haptic = when {
            ints == null || ints.isEmpty() -> None
            ints[0] == 1 && ints.size == 2 -> Constant(ints[1])
            ints[0] == 2 && ints.size > 1 && (ints.size - 1) % PackedStep == 0 -> Compose((1 until ints.size step PackedStep).map { i ->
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
     * What a device on API [sdk] that plays the primitives [supported] ([HapticPrimitive.bit]s), each for its
     * [lengths] ([HapticPrimitive.lengths]), plays for [moment] on a key of [group] in [preset]; [latched] is whether
     * the key, a modifier, was latched before this moment.
     */
    fun feel(preset: KeyFeelPreset, group: KeyCapGroup, moment: KeyMoment, latched: Boolean, sdk: Int, supported: Int, lengths: Int): Haptic
}

/** The core's key feel rules ([KeyFeelNative]). Each answer is asked once: the table does not change. */
object NativeKeyFeelRules : KeyFeelRules {
    private data class Question(
        val preset: KeyFeelPreset, val group: KeyCapGroup, val moment: KeyMoment, val latched: Boolean, val sdk: Int, val supported: Int, val lengths: Int,
    )

    private val answers = ConcurrentHashMap<Question, Haptic>()

    override fun feel(preset: KeyFeelPreset, group: KeyCapGroup, moment: KeyMoment, latched: Boolean, sdk: Int, supported: Int, lengths: Int): Haptic =
        answers.getOrPut(Question(preset, group, moment, latched, sdk, supported, lengths)) {
            Haptic.unpack(KeyFeelNative.feel(preset.code, group.code, moment.code, latched, sdk, supported, lengths))
        }
}

/** The key feel rules the key bar and its editor ask: the core's, unless a JVM test provides its own. */
val LocalKeyFeelRules = staticCompositionLocalOf<KeyFeelRules> { NativeKeyFeelRules }

/** A device's haptics: what it plays, a constant through the view, a composition through the vibrator. */
interface HapticOutput {
    /** The composition primitives the device plays ([HapticPrimitive.bit]s); none while not yet known. */
    val supported: Int
    /** How long the device plays each primitive ([HapticPrimitive.lengths]); 0 while not yet known. */
    val lengths: Int
    /** Plays the `HapticFeedbackConstants` [constant]. */
    fun constant(constant: Int)
    /** Plays [steps] as one composition. */
    fun compose(steps: List<FeelStep>)
}

/**
 * The haptics of the device [view] is on. Which primitives the vibrator plays, and for how long, is asked once for the
 * app, as the first one is made, through [ask]: off the main thread unless a test asks at once. A press before the
 * answer plays the constant that stands in.
 */
class DeviceHapticOutput(
    private val view: View,
    ask: (() -> Unit) -> Unit = { question -> thread(name = "velo-haptics", isDaemon = true) { question() } },
) : HapticOutput {
    private val vibrator: Vibrator? = vibratorOf(view).takeIf { it?.hasVibrator() == true }
    private val answer: Answer? = vibrator?.let { answerFor(view.context.applicationContext, it, ask) }

    override val supported: Int get() = answer?.supported?.get() ?: 0
    override val lengths: Int get() = answer?.lengths?.get() ?: 0

    override fun constant(constant: Int) {
        view.performHapticFeedback(constant)
    }

    override fun compose(steps: List<FeelStep>) {
        val v = vibrator ?: return
        if (steps.isEmpty()) return
        val composition = VibrationEffect.startComposition()
        // Each delay a pause after the step before: Android drops a step timed from the start of one still playing.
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

        /** How long [v] plays each primitive (API 31 and up), packed as the core reads it. */
        fun lengthsOf(v: Vibrator): Int {
            if (Build.VERSION.SDK_INT < 31) return 0
            val primitives = HapticPrimitive.entries
            val millis = v.getPrimitiveDurations(*primitives.map { it.code }.toIntArray())
            return HapticPrimitive.lengths(primitives.zip(millis.toList()).toMap())
        }

        /** What a vibrator plays ([supported]) and for how long ([lengths]); both 0 until asked. */
        class Answer {
            val supported = AtomicInteger(0)
            val lengths = AtomicInteger(0)
        }

        /** What the app's vibrator plays, asked the first time only: it does not change while the app runs. */
        private val answers = WeakHashMap<Context, Answer>()

        fun answerFor(app: Context, v: Vibrator, ask: (() -> Unit) -> Unit): Answer = synchronized(answers) {
            answers[app] ?: Answer().also { a ->
                answers[app] = a
                ask {
                    // The lengths first: a press that sees the primitives then finds them timed.
                    a.lengths.set(lengthsOf(v))
                    a.supported.set(supportedBy(v))
                }
            }
        }
    }
}

/**
 * Plays the feel of each key moment (#384, #401): what [rules] say for [output] on API [sdk] in the key feel preset
 * [preset] gives, while the Haptic feedback setting ([appOn]) is on. The one way a key is felt: the key bar, its editor
 * and the settings' Try your key feel bar all play through it. A constant goes through the view, which follows Android's
 * touch-vibration setting itself; a composition goes through the vibrator, so it follows that setting here
 * ([systemOn]). [tune] changes a step: a debug build tries other strengths with it.
 *
 * A stroke the key bar planned (#386, [KeyStroke.onset]) is felt from the moment it says: a composition is asked for at
 * once with that much more pause before its first step, which the vibrator keeps to the millisecond; a constant, which
 * has no pause of its own, is asked for then on [later]. [nanoTime] is [System.nanoTime] unless a test gives its own;
 * [probe] sees each vibration asked for.
 *
 * It plays before a key's sound does: give it to [rememberKeyStrokes] ahead of the sound, so the sound never starts
 * before the feel.
 */
class KeyFeelPlayer(
    private val rules: KeyFeelRules,
    private val output: HapticOutput,
    private val appOn: () -> Boolean,
    private val systemOn: () -> Boolean,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val tune: FeelTuning = FeelTuning.None,
    private val preset: () -> KeyFeelPreset = { KeyFeelPreset.Default },
    private val later: KeyTimer = MainKeyTimer,
    private val nanoTime: () -> Long = System::nanoTime,
    private val probe: () -> KeyOnsetProbe? = { null },
) : (KeyStroke) -> Unit {
    /** Plays [moment] on a key of [group], [latched] before it, as [preset] feels it (the player's own unless given). */
    fun play(group: KeyCapGroup, moment: KeyMoment, latched: Boolean = false, preset: KeyFeelPreset = this.preset()) =
        play(group, moment, latched, preset, null)

    private fun play(group: KeyCapGroup, moment: KeyMoment, latched: Boolean, preset: KeyFeelPreset, stroke: KeyStroke?) {
        if (!appOn()) return
        // How long until the vibration is to be asked for: none for a stroke with no time of its own, or one past due.
        val at = stroke?.onset?.takeUnless { it.atOnce }?.hapticNanos
        val now = nanoTime()
        val wait = if (at == null) 0L else (at - now).coerceAtLeast(0L)
        when (val h = rules.feel(preset, group, moment, latched, sdk, output.supported, output.lengths)) {
            Haptic.None -> {}
            is Haptic.Constant -> if (wait < HalfMillisNanos) {
                if (stroke != null) probe()?.vibrated(stroke, now)
                output.constant(h.constant)
            } else later.at(at!!) {
                if (stroke != null) probe()?.vibrated(stroke, nanoTime())
                output.constant(h.constant)
            }
            is Haptic.Compose -> if (systemOn()) {
                val lengths = output.lengths
                val waitMillis = ((wait + HalfMillisNanos) / 1_000_000L).toInt()
                val steps = h.steps.mapIndexed { i, s -> tune.tune(s, if (i == 0) 0 else HapticPrimitive.lengthIn(h.steps[i - 1].primitive, lengths)) }
                // The vibrator keeps the pause before the first step: the whole feel starts at the stroke's moment.
                val timed = if (waitMillis == 0) steps else listOf(steps[0].copy(delayMillis = steps[0].delayMillis + waitMillis)) + steps.drop(1)
                if (stroke != null) probe()?.vibrated(stroke, now + waitMillis * 1_000_000L)
                output.compose(timed)
            }
        }
    }

    override fun invoke(stroke: KeyStroke) = play(stroke.group, stroke.moment, stroke.latched, preset(), stroke)

    private companion object {
        const val HalfMillisNanos = 500_000L
    }
}

/** Runs a block on the main thread at a time on [System.nanoTime]'s clock (#386): a vibration asked for a moment ahead. */
fun interface KeyTimer {
    fun at(nanos: Long, block: () -> Unit)
}

/**
 * The main thread's timer, to the millisecond. Its messages are asynchronous: a frame waiting to be drawn holds back
 * the main thread's ordinary messages, and a vibration due before that frame must not wait for it.
 */
object MainKeyTimer : KeyTimer {
    private val handler by lazy { Handler.createAsync(Looper.getMainLooper()) }

    override fun at(nanos: Long, block: () -> Unit) {
        // SystemClock.uptimeMillis counts CLOCK_MONOTONIC in ms, the clock System.nanoTime counts in ns.
        handler.postAtTime(block, (nanos + 500_000L) / 1_000_000L)
    }
}

/** The timer a planned vibration waits on: the main thread's, unless a JVM test gives its own. */
val LocalKeyTimer = staticCompositionLocalOf<KeyTimer> { MainKeyTimer }

/** The device's haptics, or a test's own. */
val LocalHapticOutput = staticCompositionLocalOf<HapticOutput?> { null }

/** Changes each step before it plays: a debug build tries other strengths and beats with it ([KeyFeelPlayer]). */
fun interface FeelTuning {
    /** [step] as it should play; [before] is how long the step before it lasts, in ms (0 for the first, or not said). */
    fun tune(step: FeelStep, before: Int): FeelStep

    companion object {
        /** No change. */
        val None = FeelTuning { step, _ -> step }
    }
}

/** The tuning each step plays through ([FeelTuning]): none, unless a debug build gives one. */
val LocalFeelTuning = staticCompositionLocalOf { FeelTuning.None }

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

/**
 * The key feel player of the view this is drawn in, gated by the Haptic feedback setting ([on]) and Android's, feeling
 * as [preset] does (the key feel setting, #401) while it changes.
 */
@Composable
fun rememberKeyFeel(on: Boolean = LocalHapticsOn.current, preset: KeyFeelPreset = KeyFeelPreset.Default): KeyFeelPlayer {
    val app by rememberUpdatedState(on)
    val now by rememberUpdatedState(preset)
    return rememberKeyFeel({ app }, { now })
}

/**
 * [rememberKeyFeel] with the Haptic feedback setting ([on]) and the key feel ([preset]) asked at each moment. One that
 * reads the settings themselves hears a change before the next composition: the Keyboard settings answer a switch as
 * it is turned on, and a feel as it is picked, with that sense and that feel (#402).
 */
@Composable
fun rememberKeyFeel(on: () -> Boolean, preset: () -> KeyFeelPreset = { KeyFeelPreset.Default }): KeyFeelPlayer {
    val view = LocalView.current
    val rules = LocalKeyFeelRules.current
    val given = LocalHapticOutput.current
    val tune = LocalFeelTuning.current
    val app by rememberUpdatedState(on)
    val now by rememberUpdatedState(preset)
    val system = rememberTouchVibration()
    val output = remember(view, given) { given ?: DeviceHapticOutput(view) }
    val timer = LocalKeyTimer.current
    val probe by rememberUpdatedState(LocalKeyOnsetProbe.current)
    return remember(rules, output, tune, system, timer) {
        KeyFeelPlayer(rules, output, { app() }, system, tune = tune, preset = { now() }, later = timer, probe = { probe })
    }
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
