package io.github.yhzion.velo

/**
 * JNI bridge to a pane notification's reply rules (`native/src/rex/PaneReply.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #303). Pure: nothing is kept between calls; the plan and the app's record cross as JSON (the
 * shapes are in PaneReply.zig). Use it through [ReplyRules] ([NativeReplyRules]).
 */
object PaneReplyNative {
    init {
        System.loadLibrary("velocore")
    }

    /** The plan for a notification (`PaneReply.plan`); null without one. */
    @JvmStatic external fun plan(input: String): String?
    /** The buttons a phone gets for a plan (`PaneReply.buttons`), as JSON. */
    @JvmStatic external fun buttons(input: String): String
    /** The buttons a watch gets for a plan (`PaneReply.wear`), as JSON. */
    @JvmStatic external fun wear(input: String): String
    /** The keys an answer writes (`PaneReply.keys`), as JSON; null when there is nothing to send. */
    @JvmStatic external fun keys(input: String): String?
    /** The app's record read against the notification (`PaneReply.check`), as `ReplyCheck`'s ordinal. */
    @JvmStatic external fun check(input: String): Int
    /** [text] as one line the terminal takes as typed (`PaneReply.clean`). */
    @JvmStatic external fun clean(text: String): String
}
