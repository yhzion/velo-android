package io.github.yhzion.velo

/**
 * JNI bridge to the key sounds of the core (`native/src/audio/`, through libvelocore.so, `native/src/jni.zig`): the
 * sounds are synthesized, mixed and played there, on an AAudio stream the core opens and closes on a thread of its
 * own. Kotlin only says when ([open], [close]) and what ([play], [repeatTick]), and asks the core's rule for when a
 * key sound may be heard at all ([audible]).
 * A voice crosses as its code in `Voice` of `native/src/audio/KeySynth.zig` ([KeyVoice.code]), a key's place as its
 * horizontal position across the key bar, 0 at the left edge and 1 at the right.
 * Use it through [KeySoundCore] ([NativeKeySoundCore]) and [KeySounds].
 */
object KeySoundNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * Whether a key sound may be heard: the app in front, the Key sounds setting on, and [ringerMode]
     * (`AudioManager.getRingerMode()`, or [RINGER_UNKNOWN]) normal. Never in silent or vibrate mode.
     */
    @JvmStatic external fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int): Boolean
    /** Asks for the output stream. It opens soon after, on the core's thread ([state] tells): any thread, never waits. */
    @JvmStatic external fun open()
    /** Asks for no output stream. It closes soon after, on the core's thread: any thread, never waits. */
    @JvmStatic external fun close()
    /**
     * Plays the voice with code [voice] ([KeyVoice.code]) for a key at [barPosition]. False when nothing will sound: no
     * stream, an unknown voice, or too many presses waiting for the audio thread.
     */
    @JvmStatic external fun play(voice: Int, barPosition: Float): Boolean
    /**
     * Plays the tick of a key repeat [elapsedMs] after the hold's first repeat, for a key at [barPosition]; [second] is
     * true for every other tick (the two ticks differ in pitch). The ticks get quieter as the hold goes on.
     */
    @JvmStatic external fun repeatTick(elapsedMs: Float, second: Boolean, barPosition: Float): Boolean
    /** [STATE_CLOSED] no stream, [STATE_OPEN] the stream plays, [STATE_FAILED] a stream was wanted and would not open. */
    @JvmStatic external fun state(): Int
    /** Frames the audio callback has written since the process began: it grows while a stream plays, silence included. */
    @JvmStatic external fun frames(): Long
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
