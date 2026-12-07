package io.github.yhzion.velo

/**
 * JNI bridge to the boost a key's lift is drawn with (`native/src/sys/KeyBoost.zig`, through
 * libvelocore.so, `native/src/jni.zig`, #419): a performance-hint session over the UI thread and
 * the RenderThread, told as a finger lifts, so that the lift's first frame runs as a press's does.
 * The Velvet draws a lift's first frame on a little core with no boost, where it misses its
 * deadline, while a press's frame runs on a big core with the touch's boost (docs/perf.md, "Key
 * press feel"). Use it through [io.github.yhzion.velo.ui.LocalKeyLiftBoost].
 */
object KeyBoostNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * Makes the hint session over the UI thread [uiTid] (`Process.myTid()` on the main thread) and
     * the RenderThread(s), whose work is to fit [framePeriodNanos] (the display's frame period), the
     * first time it is asked. False on a phone without hint sessions, or under API 36, which refuses
     * it once and so costs nothing ever after.
     */
    @JvmStatic external fun session(uiTid: Int, framePeriodNanos: Long): Boolean

    /** The finger left: the lift's frames are to run as a press's. False with no session, or when the phone rate-limited the hint. */
    @JvmStatic external fun increase(): Boolean
}
