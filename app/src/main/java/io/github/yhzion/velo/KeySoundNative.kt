package io.github.yhzion.velo

/**
 * JNI bridge to the key sounds of the core (`native/src/audio/`, through libvelocore.so, `native/src/jni.zig`): the
 * sounds are synthesized, mixed and played there, on an AAudio stream the core opens and closes on a thread of its
 * own. Kotlin only says when ([open], [close]), what ([play], [tick], [preview]) and which sound how loud
 * ([setFamily], [setVolume]), and asks the core's rules: when a key sound may be heard at all ([audible]) and which one
 * a moment of a key's stroke makes ([voice]).
 * A voice crosses as its code in `Voice` of `native/src/audio/KeySynth.zig` ([KeyVoice.code]), a key's place as its
 * horizontal position across the key bar, 0 at the left edge and 1 at the right, a sound family and a volume as the
 * codes [family] and [volume] give for the names the settings store.
 * Use it through [KeySoundCore] ([NativeKeySoundCore]) and [KeySounds].
 */
object KeySoundNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * Whether a key sound may be heard, and so whether the stream is open: the app in front, the Key sounds setting on,
     * [ringerMode] (`AudioManager.getRingerMode()`, or [RINGER_UNKNOWN]) normal, and something to play it for: a key
     * bar on screen ([barShown]) or a sound being tried in the settings ([previewing]). Never in silent or vibrate mode.
     */
    @JvmStatic external fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int, barShown: Boolean, previewing: Boolean): Boolean
    /** How long after a sound was tried ([preview]) the stream stays open with no key bar on screen, in ms. */
    @JvmStatic external fun previewLingerMillis(): Int
    /** The code of the sound family the setting [name] picks (hand, water, felt, red, blue, domes): the default's for any other text. */
    @JvmStatic external fun family(name: String): Int
    /** The code of the volume the setting [name] picks (soft, medium, loud): the default's for any other text. */
    @JvmStatic external fun volume(name: String): Int
    /**
     * Plays the voices of the sound family with code [family] from now on: a stream that plays gets them without
     * stopping, on the core's thread, soon after. False for an unknown code.
     */
    @JvmStatic external fun setFamily(family: Int): Boolean
    /** Plays at the volume with code [volume] from the next press on. False for an unknown code. */
    @JvmStatic external fun setVolume(volume: Int): Boolean
    /**
     * Plays the family that is set once, as a quick tap of a key: its press and, a tap's time later, its lift. On the
     * core's thread, once the stream has that family's voices; nothing with no stream.
     */
    @JvmStatic external fun preview()
    /**
     * What the moment with code [moment] ([io.github.yhzion.velo.ui.KeyMoment.code]) on the key named [key] sounds like;
     * [latched]: whether the key, a modifier, was latched before it. A voice's code, [VOICE_NONE] or [VOICE_TICK].
     */
    @JvmStatic external fun voice(key: String, moment: Int, latched: Boolean): Int
    /** Asks for the output stream. It opens soon after, on the core's thread ([state] tells): any thread, never waits. */
    @JvmStatic external fun open()
    /** Asks for no output stream. It closes soon after, on the core's thread: any thread, never waits. */
    @JvmStatic external fun close()
    /**
     * Plays the voice with code [voice] ([KeyVoice.code]) for a key at [barPosition]. False when nothing will sound: no
     * stream, an output too slow ([STATE_SLOW]), an unknown voice, or too many presses waiting for the audio thread.
     */
    @JvmStatic external fun play(voice: Int, barPosition: Float): Boolean
    /**
     * Plays the repeat tick a held key makes at [nowMs] (a clock that only goes forward), for a key at [barPosition].
     * [hold] is the key's run of ticks so far: what the last [tick] of this key gave, or [NO_HOLD] for a key that
     * starts one. It gives the run to pass with the key's next tick. Which of the two ticks plays (they differ in
     * pitch) and how quiet it is (they get quieter as the hold goes on) follow from the run: the core's rule
     * (`tick` in `native/src/input/KeySound.zig`).
     */
    @JvmStatic external fun tick(hold: Long, nowMs: Long, barPosition: Float): Long
    /**
     * [play], its first frame heard at [atNanos] on `System.nanoTime`'s clock (#386): the core places it that many frames
     * into the stream, by the stream's own timestamps, or plays it at once when that is past.
     */
    @JvmStatic external fun playAt(voice: Int, barPosition: Float, atNanos: Long): Boolean
    /** [tick], heard at [atNanos]: on the hold's beat (#386). */
    @JvmStatic external fun tickAt(hold: Long, nowMs: Long, barPosition: Float, atNanos: Long): Long
    /**
     * Debug builds only, to measure a phone that must make no sound (#386): while [on], every frame the stream writes is
     * silence, whatever plays and however loud (the core forces it), and the stream may open past the Key sounds
     * setting and the ringer ([audible]). Sounds are still placed, and [onsets] tells where. Silence ends only with the
     * stream that wrote it: a stream open or asked for while measuring writes nothing else until the core shuts it.
     */
    @JvmStatic external fun measure(on: Boolean)
    /**
     * The last timestamped sounds ([playAt], [tickAt]) requested while [measure] was on, two numbers each: the requested
     * time and the time the stream placed the first frame (-1 without a stream timestamp), in ns on `System.nanoTime`'s
     * clock. Ending measurement leaves those entries available; ordinary playback adds none. Null without memory.
     */
    @JvmStatic external fun onsets(): LongArray?
    /**
     * By when a stream that was just opened has been judged fast enough to play on or too slow ([STATE_SLOW]), in ms
     * after it opened.
     */
    @JvmStatic external fun judgedWithinMillis(): Int
    /**
     * In how many ms to read [state] again to see how the open stream was judged: just after the next judgement is due
     * while one is pending, and at a slower pace once it is judged (a stream the core opens anew, because the output
     * changed, is judged anew). The rule is `readAfterMs` in `native/src/audio/KeyGate.zig`.
     */
    @JvmStatic external fun readAfterMillis(): Int
    /**
     * [STATE_CLOSED] no stream, [STATE_OPEN] the stream plays, [STATE_FAILED] a stream was wanted and would not open,
     * [STATE_SLOW] the stream is open and its output is too slow to play on.
     */
    @JvmStatic external fun state(): Int
    /** Frames the audio callback has written since the process began: it grows while a stream plays, silence included. */
    @JvmStatic external fun frames(): Long
    /**
     * Voices the audio callback has started since the process began: one for each press, lift and repeat tick that
     * reached it. For measuring on a device that a stroke gets as far as the callback.
     */
    @JvmStatic external fun voices(): Long
    /**
     * What the stream says of itself, for measuring delay (`Report` in `native/src/audio/KeyStream.zig`), at the
     * `REPORT_*` indexes; every number is 0 with no stream, and the delay [NO_LATENCY] until the stream has one to give.
     * Null without memory. A few reads of the stream's own counters: it waits for no open and no close.
     */
    @JvmStatic external fun report(): IntArray?

    /** The ringer mode the app passes before it has read it (`ringer_unknown` in KeyGate.zig): nothing sounds. */
    const val RINGER_UNKNOWN = -1
    const val STATE_CLOSED = 0
    const val STATE_OPEN = 1
    const val STATE_FAILED = 2
    /** The output's delay is over 50 ms (Bluetooth, an output with no fast path): the key sounds pause on it. */
    const val STATE_SLOW = 3
    /** [voice]: the moment makes no sound (`code_none` in `native/src/input/KeySound.zig`). */
    const val VOICE_NONE = -1
    /** [voice]: the moment is a repeat tick, which [tick] plays (`code_tick`). */
    const val VOICE_TICK = -2
    /** [tick]: a key with no run of repeat ticks yet (`no_hold` in `native/src/input/KeySound.zig`). */
    const val NO_HOLD = -1L
    const val REPORT_STATE = 0
    const val REPORT_SAMPLE_RATE = 1
    const val REPORT_CHANNELS = 2
    /** Frames the device takes at a time: the size of a callback's buffer. */
    const val REPORT_FRAMES_PER_BURST = 3
    /** Frames the stream's buffer holds before a write waits. */
    const val REPORT_BUFFER_FRAMES = 4
    const val REPORT_BUFFER_CAPACITY_FRAMES = 5
    /** The performance mode granted: 12 is low latency, 10 none. */
    const val REPORT_PERFORMANCE_MODE = 6
    const val REPORT_XRUNS = 7
    /** Estimated time from a frame being written to being heard, in µs, or [NO_LATENCY]. */
    const val REPORT_LATENCY_MICROS = 8
    const val NO_LATENCY = -1
}
