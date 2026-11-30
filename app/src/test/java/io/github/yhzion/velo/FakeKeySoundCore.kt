package io.github.yhzion.velo

import io.github.yhzion.velo.ui.KeyMoment

/**
 * The core's side of the key sounds for a JVM test, which cannot load the core. It keeps what it was asked and told,
 * in order. Its [audible] answers as the core's rule does (`native/src/audio/KeyGate.zig`, whose own tests hold it):
 * in front, enabled, the ringer normal, and a key bar on screen or a sound being tried. A test that needs another
 * answer sets [answer]. Which sound a moment makes is not worked out here: a test gives the answers it needs in
 * [sounds], and anything else is [KeySoundAnswer.None] (the core's table is tested in `native/src/input/KeySound.zig`).
 * Nor is a held key's run of ticks: each tick is given the next of [holdsToGive], a number that means nothing, and
 * the test checks that the gate hands it back with the key's next tick (the rule is tested in `KeySound.zig`).
 */
class FakeKeySoundCore : KeySoundCore {
    /** One [audible] question: the facts it was asked with. */
    data class Asked(val foreground: Boolean, val enabled: Boolean, val ringerMode: Int, val barShown: Boolean = true, val previewing: Boolean = false)

    /** One [sound] question. */
    data class Moment(val key: String, val moment: KeyMoment, val latched: Boolean = false)

    /** What [audible] answers. */
    var answer: (Asked) -> Boolean = { it.foreground && it.enabled && it.ringerMode == RINGER_MODE_NORMAL && (it.barShown || it.previewing) }
    val asked = mutableListOf<Asked>()
    /** "open" and "close", in the order they were asked for. */
    val streamAsks = mutableListOf<String>()
    /** What [sound] answers for each moment a test names. */
    val sounds = mutableMapOf<Moment, KeySoundAnswer>()
    val soundAsks = mutableListOf<Moment>()
    val played = mutableListOf<Pair<KeyVoice, Float>>()
    /** One [repeatTick]: the run the gate handed in, the time it said, and the key's place. */
    data class Tick(val hold: Long, val nowMillis: Long, val barPosition: Float)
    val ticks = mutableListOf<Tick>()
    /** The run each [repeatTick] gives back, in turn: 100, 101, 102 and so on unless a test says otherwise. */
    var holdsToGive: Iterator<Long> = generateSequence(100L) { it + 1 }.iterator()
    /** What [outputSlow] answers: whether the core has judged the stream too slow. */
    var slow = false
    /** How often [outputSlow] was asked. */
    var slowAsks = 0
    /**
     * What [readAfterMillis] answers: in how many ms the core says to read [outputSlow] again. A test moves it as the core's
     * judging does: 330 while a judgement is pending (the next try, 300 ms, and the slack), 500 once the stream is judged.
     */
    override var readAfterMillis: Long = 330
    /** Every call that reaches the stream, in order: "open", "close", "sound hand", "volume loud", "preview", "play", "tick". */
    val calls = mutableListOf<String>()
    override var previewLingerMillis: Long = 2_000

    /** Whether the stream is asked for now: the last of [open] and [close]. */
    val open get() = streamAsks.lastOrNull() == "open"
    /** The sound and the volume last set. */
    val soundSet get() = calls.lastOrNull { it.startsWith("sound ") }?.removePrefix("sound ")
    val volumeSet get() = calls.lastOrNull { it.startsWith("volume ") }?.removePrefix("volume ")
    val previews get() = calls.count { it == "preview" }

    override fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int, barShown: Boolean, previewing: Boolean): Boolean {
        val q = Asked(foreground, enabled, ringerMode, barShown, previewing)
        asked += q
        return answer(q)
    }

    override fun sound(key: String, moment: KeyMoment, latched: Boolean): KeySoundAnswer {
        val q = Moment(key, moment, latched)
        soundAsks += q
        return sounds[q] ?: KeySoundAnswer.None
    }

    override fun setSound(name: String) {
        calls += "sound $name"
    }

    override fun setVolume(name: String) {
        calls += "volume $name"
    }

    override fun preview() {
        calls += "preview"
    }

    override fun open() {
        streamAsks += "open"
        calls += "open"
    }

    override fun close() {
        streamAsks += "close"
        calls += "close"
    }

    /** Told at each [play], for a test that sets what the gate does in order beside something else. */
    var onPlay: () -> Unit = {}

    override fun play(voice: KeyVoice, barPosition: Float) {
        played += voice to barPosition
        calls += "play"
        onPlay()
    }

    override fun repeatTick(hold: Long, nowMillis: Long, barPosition: Float): Long {
        ticks += Tick(hold, nowMillis, barPosition)
        calls += "tick"
        return holdsToGive.next()
    }

    override val outputSlow: Boolean
        get() {
            slowAsks++
            return slow
        }

    /** One sound asked for by when it is heard (#386): its voice (null for a repeat tick), and that time. */
    data class Timed(val voice: KeyVoice?, val atNanos: Long)
    /** The sounds asked for by time, in order; each is in [played] or [ticks] too. */
    val timed = mutableListOf<Timed>()

    override fun playAt(voice: KeyVoice, barPosition: Float, atNanos: Long) {
        timed += Timed(voice, atNanos)
        play(voice, barPosition)
    }

    override fun repeatTickAt(hold: Long, nowMillis: Long, barPosition: Float, atNanos: Long): Long {
        timed += Timed(null, atNanos)
        return repeatTick(hold, nowMillis, barPosition)
    }

    private companion object {
        /** `AudioManager.RINGER_MODE_NORMAL`. */
        const val RINGER_MODE_NORMAL = 2
    }
}
