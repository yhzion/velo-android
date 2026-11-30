package io.github.yhzion.velo

/**
 * The core's side of the key sounds for a JVM test, which cannot load the core. It keeps what it was asked and told,
 * in order. Its [audible] answers as the core's rule does (`native/src/audio/KeyGate.zig`, whose own tests hold it):
 * in front, enabled, and the ringer normal. A test that needs another answer sets [answer].
 */
class FakeKeySoundCore : KeySoundCore {
    /** One [audible] question: the three facts it was asked with. */
    data class Asked(val foreground: Boolean, val enabled: Boolean, val ringerMode: Int)

    /** What [audible] answers. */
    var answer: (Asked) -> Boolean = { it.foreground && it.enabled && it.ringerMode == RINGER_MODE_NORMAL }
    val asked = mutableListOf<Asked>()
    /** "open" and "close", in the order they were asked for. */
    val streamAsks = mutableListOf<String>()
    val played = mutableListOf<Pair<KeyVoice, Float>>()
    val ticks = mutableListOf<Triple<Float, Boolean, Float>>()

    /** Whether the stream is asked for now: the last of [open] and [close]. */
    val open get() = streamAsks.lastOrNull() == "open"

    override fun audible(foreground: Boolean, enabled: Boolean, ringerMode: Int): Boolean {
        val q = Asked(foreground, enabled, ringerMode)
        asked += q
        return answer(q)
    }

    override fun open() {
        streamAsks += "open"
    }

    override fun close() {
        streamAsks += "close"
    }

    override fun play(voice: KeyVoice, barPosition: Float) {
        played += voice to barPosition
    }

    override fun repeatTick(elapsedMillis: Float, second: Boolean, barPosition: Float) {
        ticks += Triple(elapsedMillis, second, barPosition)
    }

    private companion object {
        /** `AudioManager.RINGER_MODE_NORMAL`. */
        const val RINGER_MODE_NORMAL = 2
    }
}
