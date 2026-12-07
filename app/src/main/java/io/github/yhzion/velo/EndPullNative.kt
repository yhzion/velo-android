package io.github.yhzion.velo

/**
 * JNI bridge to the rule of a pull past an end (`native/src/rex/EndPull.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #524). Pure decisions with no state: the caller keeps the rule's state and passes it back.
 * The rail's window wheel and the overview's row both let a finger pull past a first and a last place and feel the end
 * once per pull, again only once the pull has come back; what coming back means is each one's ([wheel], [row]).
 */
object EndPullNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * One step of the wheel's pull past an end: the finger is [over] windows past the end it pulled (signed toward
     * that end, 0 between the ends), and the end is felt once it is [threshold] windows past, again once the finger
     * has come back within [rearm] of the end, even a little past it. [felt]: whether the end was felt for this pull
     * already. The wheel keeps no pull of its own, so the answer's [EndPullAnswer.pulled] is 0.
     */
    @JvmStatic external fun wheel(felt: Boolean, over: Float, threshold: Float, rearm: Float): Long

    /**
     * One step of the row's pull past an end: the row is [over] px past the end it pulled (signed toward that end,
     * 0 inside) and has come [back] px inside it again (0 while it stands past). The end is felt once it is
     * [threshold] px past, again once the row has come back inside as far as it had pulled. The caller keeps the
     * rule's state and passes it back: [pulled], how far the row has pulled past the end and not come back from, and
     * [felt], whether the end was felt for it.
     */
    @JvmStatic external fun row(pulled: Float, felt: Boolean, over: Float, back: Float, threshold: Float): Long
}

/** What one step of the end-pull rule decided ([EndPullNative.wheel], [EndPullNative.row]). */
data class EndPullAnswer(
    /** How far the pull now stands past the end it pulled, as the rule keeps it (the wheel keeps none: 0). */
    val pulled: Float,
    /** The end is felt for the pull now: it is not felt again before the pull has come back. */
    val felt: Boolean,
    /** The end is felt by this step: the haptic. */
    val feltNow: Boolean,
) {
    companion object {
        /** The answer [packed] as the rule packs it: the pull's over-past as a float's bits, felt for the pull in bit 32, felt by this step in bit 33. */
        fun unpack(packed: Long) = EndPullAnswer(
            Float.fromBits(packed.toInt()),
            packed and (1L shl 32) != 0L,
            packed and (2L shl 32) != 0L,
        )
    }
}
