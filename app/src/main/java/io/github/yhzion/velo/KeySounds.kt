package io.github.yhzion.velo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * A key sound a press or a lift asks for (#385): its [code] is the voice's in `Voice` of
 * `native/src/audio/KeySynth.zig`. The two repeat ticks are not here: [KeySounds.repeatTick] plays them.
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
    Release(8),
}

/**
 * The core's side of the key sounds: the rule for when they may be heard and the stream that plays them. The app's
 * is [NativeKeySoundCore]; a JVM test, which cannot load the core, passes its own.
 */
interface KeySoundCore {
    /** Whether a key sound may be heard: the app in front, the setting on, [ringerMode] (`AudioManager`'s) normal. */
    fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int): Boolean
    /** Asks for the output stream; it never waits. */
    fun open()
    /** Asks for no output stream; it never waits. */
    fun close()
    /** Plays [voice] for a key at [barPosition] across the bar (0 its left edge, 1 its right). */
    fun play(voice: KeyVoice, barPosition: Float)
    /** Plays the tick of a key repeat [elapsedMillis] after the hold's first repeat; [second] for every other tick. */
    fun repeatTick(elapsedMillis: Float, second: Boolean, barPosition: Float)
}

/** The core's key sounds ([KeySoundNative]). */
object NativeKeySoundCore : KeySoundCore {
    override fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int) = KeySoundNative.audible(foreground, enabled, ringerMode)
    override fun open() = KeySoundNative.open()
    override fun close() = KeySoundNative.close()
    override fun play(voice: KeyVoice, barPosition: Float) {
        KeySoundNative.play(voice.code, barPosition)
    }
    override fun repeatTick(elapsedMillis: Float, second: Boolean, barPosition: Float) {
        KeySoundNative.repeatTick(elapsedMillis, second, barPosition)
    }
}

/**
 * The gate of the key sounds (#385): it keeps the core's output stream open exactly while a key sound may be heard,
 * and lets a press through to the core only then. The core decides when that is ([KeySoundCore.audible]): the app in
 * front, the Key sounds setting on, the phone's ringer normal. This class only brings it the three facts: [foreground]
 * from the activities, [enabled] asked anew each time, and the ringer mode, read as the app comes to the front and
 * heard of while it stays there (`RINGER_MODE_CHANGED`). Until the mode is read nothing sounds, so a silent phone
 * stays silent.
 *
 * Main thread only. [systemCalls] runs the calls to system_server (the receiver's registration, the first read of the
 * ringer mode) off the main thread, in order ([SystemCalls]).
 */
class KeySounds(
    context: Context,
    private val core: KeySoundCore,
    /** Whether the Key sounds setting is on, asked at each press and each change; [settingChanged] says it changed. */
    private val enabled: () -> Boolean,
    private val systemCalls: (() -> Unit) -> Unit = SystemCalls::submit,
) {
    // The application's: a registration that ends after an activity has gone is no leak of it.
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private var foreground = false
    private var ringerMode = KeySoundNative.RINGER_UNKNOWN
    /** Whether the core was last asked for the stream. */
    private var open = false
    /** Counts the stretches in front: a ringer mode read for an earlier one is dropped. */
    private var stretch = 0
    /** The stretch in which a change of the ringer mode was last heard; 0 for none. */
    private var heardIn = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (!foreground) return
            heardIn = stretch
            ringer(intent.getIntExtra(AudioManager.EXTRA_RINGER_MODE, KeySoundNative.RINGER_UNKNOWN))
        }
    }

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
        }
        sync()
    }

    /** The Key sounds setting changed: the stream opens or closes to match. */
    fun settingChanged() {
        sync()
    }

    /** Plays [voice] for a key at [barPosition] across the bar (0 its left edge, 1 its right), if it may be heard. */
    fun play(voice: KeyVoice, barPosition: Float) {
        if (sync()) core.play(voice, barPosition)
    }

    /** Plays the tick of a key repeat [elapsedMillis] after the hold's first repeat, if it may be heard. */
    fun repeatTick(elapsedMillis: Float, second: Boolean, barPosition: Float) {
        if (sync()) core.repeatTick(elapsedMillis, second, barPosition)
    }

    /** The owner is going: the stream is closed and the ringer no longer watched. */
    fun release() = foreground(false)

    private fun ringer(mode: Int) {
        ringerMode = mode
        sync()
    }

    /** Asks the core whether a key sound may be heard now, and opens or closes its stream to match. */
    private fun sync(): Boolean {
        val want = core.audible(foreground, enabled(), ringerMode)
        if (want != open) {
            open = want
            if (want) core.open() else core.close()
        }
        return want
    }
}
