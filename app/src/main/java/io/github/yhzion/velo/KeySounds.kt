package io.github.yhzion.velo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import io.github.yhzion.velo.ui.KeyMoment
import io.github.yhzion.velo.ui.KeyStroke
import java.util.Collections
import java.util.IdentityHashMap

/** The sound a new installation plays: the stored name of the key feel preset (`Family.default` in `KeySynth.zig`). */
const val DefaultKeySound = "hand"
/** The volume a new installation plays key sounds at: its stored name (`Volume.default` in `KeyMixer.zig`). */
const val DefaultKeySoundVolume = "medium"

/**
 * A key sound a press or a lift asks for (#385): its [code] is the voice's in `Voice` of
 * `native/src/audio/KeySynth.zig`. The two repeat ticks are not here: the core picks between them ([KeySoundCore.repeatTick]).
 */
enum class KeyVoice(val code: Int) {
    Base(0),
    Navigation(1),
    Escape(2),
    ModifierDown(3),
    /** The catch as a modifier latches, on the finger's lift. */
    ModifierLatch(4),
    /** A latched modifier let go, on the finger's lift. */
    ModifierUnlatch(5),
    Space(6),
    Enter(7),
    /** A key's lift. */
    Release(8);

    companion object {
        fun ofCode(code: Int): KeyVoice? = entries.firstOrNull { it.code == code }
    }
}

/** What a moment of a key's stroke sounds like: the core's `Sound` (`native/src/input/KeySound.zig`). */
sealed interface KeySoundAnswer {
    /** Nothing is heard. */
    data object None : KeySoundAnswer
    /** One voice. */
    data class Play(val voice: KeyVoice) : KeySoundAnswer
    /** A repeat tick: which of the two, and how loud, follows from how long the key has been held. */
    data object Tick : KeySoundAnswer

    companion object {
        /** An answer as the core packs it (`KeySound.zig` `pack`); a code that is none of them is nothing. */
        fun unpack(code: Int): KeySoundAnswer = when (code) {
            KeySoundNative.VOICE_TICK -> Tick
            else -> KeyVoice.ofCode(code)?.let(::Play) ?: None
        }
    }
}

/**
 * The core's side of the key sounds: the rule for when they may be heard and the stream that plays them. The app's
 * is [NativeKeySoundCore]; a JVM test, which cannot load the core, passes its own.
 */
interface KeySoundCore {
    /**
     * Whether a key sound may be heard, and so whether the stream is open: the app in front, the setting on,
     * [ringerMode] (`AudioManager`'s) normal, and a key bar on screen ([barShown]) or a sound being tried ([previewing]).
     */
    fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int, barShown: Boolean, previewing: Boolean): Boolean
    /** What [moment] on the key named [key] sounds like; [latched]: whether the key, a modifier, was latched before it. */
    fun sound(key: String, moment: KeyMoment, latched: Boolean): KeySoundAnswer
    /** Plays the sound the setting [name] picks from now on (a name it does not know is the default's). */
    fun setSound(name: String)
    /** Plays at the volume the setting [name] picks from the next press on. */
    fun setVolume(name: String)
    /** Plays the sound that is set once, as a quick tap of a key: its press and its lift. */
    fun preview()
    /** How long after a [preview] the stream stays open with no key bar on screen, in ms. */
    val previewLingerMillis: Long
    /** Asks for the output stream; it never waits. */
    fun open()
    /** Asks for no output stream; it never waits. */
    fun close()
    /** Plays [voice] for a key at [barPosition] across the bar (0 its left edge, 1 its right). */
    fun play(voice: KeyVoice, barPosition: Float)
    /**
     * Plays the repeat tick a held key makes at [nowMillis], for a key at [barPosition]. [hold] is the key's run of
     * ticks so far: what the last tick of this key gave, or [KeySoundNative.NO_HOLD] for a key that starts one. It
     * gives the run to pass with the key's next tick; which tick plays and how quiet is the core's, from the run.
     */
    fun repeatTick(hold: Long, nowMillis: Long, barPosition: Float): Long
    /**
     * [play], its first frame heard at [atNanos] on `System.nanoTime`'s clock: the moment the key's face is seen and its
     * vibration felt too (#386). The core places it there in the stream, or plays it at once when that is past.
     */
    fun playAt(voice: KeyVoice, barPosition: Float, atNanos: Long) = play(voice, barPosition)
    /** [repeatTick], heard at [atNanos]: on the hold's beat (#386). */
    fun repeatTickAt(hold: Long, nowMillis: Long, barPosition: Float, atNanos: Long): Long = repeatTick(hold, nowMillis, barPosition)
    /** Whether the stream that is open plays on an output too slow for key sounds: they pause on it. */
    val outputSlow: Boolean
    /**
     * In how many ms to read [outputSlow] again: just after the stream's next judgement is due while one is pending (a
     * stream is judged soon after it opens, and anew whenever the core opens another because the output changed), and
     * at a slower pace once it is judged. The rule is the core's (`readAfterMs` in `native/src/audio/KeyGate.zig`).
     */
    val readAfterMillis: Long
}

/** The core's key sounds ([KeySoundNative]). */
object NativeKeySoundCore : KeySoundCore {
    /** Each answer of the core's table, asked once: the table does not change. Main thread only, as [KeySounds] is. */
    private val answers = HashMap<Triple<String, KeyMoment, Boolean>, KeySoundAnswer>()

    override fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int, barShown: Boolean, previewing: Boolean) =
        KeySoundNative.audible(foreground, enabled, ringerMode, barShown, previewing)
    override fun sound(key: String, moment: KeyMoment, latched: Boolean): KeySoundAnswer =
        answers.getOrPut(Triple(key, moment, latched)) { KeySoundAnswer.unpack(KeySoundNative.voice(key, moment.code, latched)) }
    override fun setSound(name: String) {
        KeySoundNative.setFamily(KeySoundNative.family(name))
    }
    override fun setVolume(name: String) {
        KeySoundNative.setVolume(KeySoundNative.volume(name))
    }
    override fun preview() = KeySoundNative.preview()
    override val previewLingerMillis: Long get() = KeySoundNative.previewLingerMillis().toLong()
    override fun open() = KeySoundNative.open()
    override fun close() = KeySoundNative.close()
    override fun play(voice: KeyVoice, barPosition: Float) {
        KeySoundNative.play(voice.code, barPosition)
    }
    override fun repeatTick(hold: Long, nowMillis: Long, barPosition: Float): Long = KeySoundNative.tick(hold, nowMillis, barPosition)
    override fun playAt(voice: KeyVoice, barPosition: Float, atNanos: Long) {
        KeySoundNative.playAt(voice.code, barPosition, atNanos)
    }
    override fun repeatTickAt(hold: Long, nowMillis: Long, barPosition: Float, atNanos: Long): Long =
        KeySoundNative.tickAt(hold, nowMillis, barPosition, atNanos)
    override val outputSlow: Boolean get() = KeySoundNative.state() == KeySoundNative.STATE_SLOW
    override val readAfterMillis: Long get() = KeySoundNative.readAfterMillis().toLong()
}

/**
 * The gate of the key sounds (#385): it keeps the core's output stream open exactly while a key sound may be heard,
 * and lets a key's stroke through to the core only then. The core decides when that is ([KeySoundCore.audible]): the
 * app in front, the Key sounds setting on, the phone's ringer normal, and a key bar on screen or a sound being tried.
 * This class only brings it the facts: [foreground] from the activities, [enabled] asked anew each time, the ringer
 * mode, read as the app comes to the front and heard of while it stays there (`RINGER_MODE_CHANGED`), the bars that
 * say they are on screen ([barShown]) and the preview that lingers ([preview]). Until the mode is read nothing sounds,
 * so a silent phone stays silent.
 *
 * Which sound a stroke makes is the core's too ([KeySoundCore.sound]); [stroke] plays the answer where the key is.
 * A held key's run of repeat ticks is the core's as well: this class keeps, for each key, the value the core gave
 * with its last tick and hands it back with the next ([KeySoundCore.repeatTick]).
 *
 * Main thread only. [systemCalls] runs the calls to system_server (the receiver's registration, the first read of the
 * ringer mode) off the main thread, in order ([SystemCalls]).
 */
class KeySounds(
    context: Context,
    private val core: KeySoundCore,
    /** Whether the Key sounds setting is on, asked at each stroke and each change; [settingChanged] says it changed. */
    private val enabled: () -> Boolean,
    /** The stored names of the sound picked and of its volume, asked as the stream opens and at each [settingChanged]. */
    private val sound: () -> String = { DefaultKeySound },
    private val volume: () -> String = { DefaultKeySoundVolume },
    /** The clock a held key's repeat ticks are told the time by, in ms: one that only goes forward. */
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis,
    /** The clock a sound's moment is told on, in ns: `System.nanoTime`'s, which the core's stream keeps too (#386). */
    private val nanoTime: () -> Long = System::nanoTime,
    private val systemCalls: (() -> Unit) -> Unit = SystemCalls::submit,
) {
    // The application's: a registration that ends after an activity has gone is no leak of it.
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private var foreground = false
    /**
     * The phone's ringer mode as the gate knows it (`AudioManager`'s, or [KeySoundNative.RINGER_UNKNOWN] while behind
     * and until it is read): a screen that says why no key sounds can be heard reads the gate's own fact.
     */
    var ringerMode by mutableIntStateOf(KeySoundNative.RINGER_UNKNOWN)
        private set
    /**
     * Whether key sounds pause because the output is too slow for them (Bluetooth, an output with no fast path): the
     * core judges each stream soon after it opens, and a stream it opens anew when the output changes. False with no
     * stream. Read while a stream is open at the times the core gives ([KeySoundCore.readAfterMillis]) and at each
     * stroke, so that a screen can say why nothing is heard, and no later than the core judged.
     */
    var outputSlow by mutableStateOf(false)
        private set
    /** Whether the core was last asked for the stream. */
    private var open = false
    /** Counts the stretches in front: a ringer mode read for an earlier one is dropped. */
    private var stretch = 0
    /** The stretch in which a change of the ringer mode was last heard; 0 for none. */
    private var heardIn = 0
    /** The key bars on screen, each by the owner that said so. */
    private val bars: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
    /** Whether a sound was tried a moment ago: the stream stays open for the next try. */
    private var previewing = false
    /** Each held key's run of repeat ticks, as the core gave it with the key's last tick. */
    private val holds = HashMap<String, Long>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (!foreground) return
            heardIn = stretch
            ringer(intent.getIntExtra(AudioManager.EXTRA_RINGER_MODE, KeySoundNative.RINGER_UNKNOWN))
        }
    }

    /** The preview no longer lingers: with no key bar on screen the stream closes; with one, the sound saved is back. */
    private val endPreview = Runnable {
        previewing = false
        if (sync()) applySetting()
    }

    /** A judgement of the stream is due, or it is time to look at a judged one again: [watchOutput]. */
    private val readSlow = Runnable { watchOutput() }

    /** The app came to the front ([shown]) or left it. The stream is closed while it is behind. */
    fun foreground(shown: Boolean) {
        if (shown == foreground) return
        foreground = shown
        val mine = ++stretch
        if (shown) {
            systemCalls {
                ContextCompat.registerReceiver(app, receiver, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
                val mode = audio?.ringerMode ?: KeySoundNative.RINGER_UNKNOWN
                // The receiver was registered before the read: a change heard since then is newer than this answer,
                // which must not put the older mode back (a phone just silenced would sound).
                main.post { if (mine == stretch && heardIn != mine) ringer(mode) }
            }
        } else {
            // The mode can change unseen while the app is behind: it is read again at the next return.
            ringerMode = KeySoundNative.RINGER_UNKNOWN
            systemCalls { app.unregisterReceiver(receiver) }
            // A sound tried a moment ago no longer keeps the stream: back in front within that moment, with no key
            // bar and nothing tried anew, no stream opens to write silence.
            main.removeCallbacks(endPreview)
            previewing = false
        }
        sync()
    }

    /**
     * A key bar came on screen ([shown]) or left it; [owner] is whoever shows it, so that two bars (the workspace's,
     * and one in the settings to try the keys on) each say so for themselves. The stream is open only while one is
     * there: with none it would write silence, and keep the audio hardware awake, for nothing.
     */
    fun barShown(owner: Any, shown: Boolean) {
        if (shown) bars += owner else bars -= owner
        sync()
    }

    /** A Key sounds setting changed (the switch, the sound, its volume): the stream opens or closes, and plays what is picked. */
    fun settingChanged() {
        val wasOpen = open
        // A stream that just opened took the settings as it did.
        if (sync() && wasOpen) applySetting()
    }

    /**
     * A moment of a key's stroke on a key bar, for a key at [barPosition] across the bar (0 its left edge, 1 its right):
     * it is heard, if it may be, as the core's table says ([KeySoundCore.sound]). A held key's repeat ticks alternate
     * and get quieter by how long ago its first one was. A stroke the key bar planned is heard from its moment
     * ([KeyStroke.onset], #386); any other as soon as it can be: asked for now, the core places it at the start of the
     * next stretch the stream writes, as it places a sound with no time. Either way the core keeps where it placed it,
     * for a debug build that measures (`KeySoundNative.onsets`).
     */
    fun stroke(stroke: KeyStroke, barPosition: Float) {
        if (!sync()) return
        val at = if (stroke.onset.atOnce) nanoTime() else stroke.onset.soundNanos
        // The core says which moments are ticks; whatever is not one ends the key's run of them.
        when (val answer = core.sound(stroke.key, stroke.moment, stroke.latched)) {
            KeySoundAnswer.Tick -> holds[stroke.key] = core.repeatTickAt(holds[stroke.key] ?: KeySoundNative.NO_HOLD, uptimeMillis(), barPosition, at)
            is KeySoundAnswer.Play -> {
                holds -= stroke.key
                core.playAt(answer.voice, barPosition, at)
            }
            KeySoundAnswer.None -> holds -= stroke.key
        }
        // An output that changed under the stream (Bluetooth came or went) is judged anew by the core.
        outputSlow = core.outputSlow
    }

    /** A dial boundary always uses the first quiet grain, independent of rotation speed.
     * The dial coalesces boundaries before this call. No repeat or delayed sound is scheduled. */
    fun dialTick(barPosition: Float) {
        if (!sync()) return
        core.repeatTick(KeySoundNative.NO_HOLD, uptimeMillis(), barPosition)
        outputSlow = core.outputSlow
    }

    /**
     * Plays the sound with the stored name [preset] once at the volume named [volume], as a quick tap of a key: for
     * the settings, as a sound or a volume is picked. No key bar need be on screen: the stream opens for it and stays
     * open a moment for the next try. Nothing sounds with the Key sounds setting off, a silent phone, or behind.
     */
    fun preview(preset: String, volume: String) {
        main.removeCallbacks(endPreview)
        previewing = true
        // A stream this opens starts with the sound tried, not with the one saved and then the one tried: the voices
        // are made once. A stream already open is told now.
        val wasOpen = open
        val tried = {
            core.setSound(preset)
            core.setVolume(volume)
        }
        if (!sync(tried)) {
            previewing = false
            return
        }
        if (wasOpen) tried()
        core.preview()
        main.postDelayed(endPreview, core.previewLingerMillis)
    }

    /** The owner is going: the stream is closed and the ringer no longer watched. */
    fun release() {
        main.removeCallbacks(endPreview)
        main.removeCallbacks(readSlow)
        previewing = false
        bars.clear()
        foreground(false)
        sync()
    }

    /**
     * Reads whether the output is too slow, and sets the next read at the time the core gives. While a stream is open
     * this goes on: a stream the core opens anew (the output changed) is judged anew, and nothing else says so.
     */
    private fun watchOutput() {
        if (!open) return
        outputSlow = core.outputSlow
        main.postDelayed(readSlow, core.readAfterMillis)
    }

    private fun ringer(mode: Int) {
        ringerMode = mode
        sync()
    }

    /** The core plays the sound and the volume the settings hold. */
    private fun applySetting() {
        core.setSound(sound())
        core.setVolume(volume())
    }

    /**
     * Asks the core whether a key sound may be heard now, and opens or closes its stream to match. A stream that opens
     * is first told which sound to play how loud ([setUp]: what the settings hold, unless a preview says otherwise).
     */
    private fun sync(setUp: () -> Unit = ::applySetting): Boolean {
        val want = core.audible(foreground, enabled(), ringerMode, bars.isNotEmpty(), previewing)
        if (want != open) {
            open = want
            main.removeCallbacks(readSlow)
            if (want) {
                setUp()
                core.open()
                main.postDelayed(readSlow, core.readAfterMillis)
            } else {
                core.close()
                holds.clear()
                outputSlow = false
            }
        }
        return want
    }
}
