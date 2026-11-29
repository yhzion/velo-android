package io.github.yhzion.velo

/**
 * JNI bridge to the sidebar's remote row rules of the core (`native/src/sidebar/RemoteTap.zig`, through
 * libvelocore.so, `native/src/jni.zig`). Pure decisions with no state: the app keeps the fold state and the
 * filter's text. A tap crosses as its code (none 0, collapse 1, select 2); a negative count is read as 0.
 * Use it through [io.github.yhzion.velo.ui.RemoteTapRules] ([io.github.yhzion.velo.ui.NativeRemoteTapRules]).
 */
object SidebarNative {
    init {
        System.loadLibrary("velocore")
    }

    /**
     * What a tap on a remote's row does: [connected] its connection is up, [listed] the sessions it lists when
     * unfolded (with the filter's text), [needsAnswer] its SSH login waits for an answer, [removed] the removed
     * active remote.
     */
    @JvmStatic external fun remoteTap(connected: Boolean, listed: Int, needsAnswer: Boolean, removed: Boolean): Int
}
