package io.github.yhzion.velo

/**
 * JNI bridge to a home-screen shortcut's rules (`native/src/rex/Shortcut.zig`, through libvelocore.so,
 * `native/src/jni.zig`, #545). Pure: nothing is kept between calls. The address crosses as its text, the target it
 * names and the opening's input and answer as JSON (the shapes are in Shortcut.zig).
 * Use it through [ShortcutRules] ([NativeShortcutRules]).
 */
object ShortcutNative {
    init {
        System.loadLibrary("velocore")
    }

    /** The address of [session] of the saved [remote], or of its [tab]; null when an id is not one an address may carry. */
    @JvmStatic external fun address(remote: String, session: String, tab: String?): String?
    /**
     * The address of a shortcut that opens a new tab on the saved [remote] (#671), in its [session] (null: where New
     * Tab would); null when an id is not one an address may carry.
     */
    @JvmStatic external fun newTabAddress(remote: String, session: String?): String?
    /** The target [address] names, as `{"remote","session","tab","new_tab"}`; null for text that is not such an address. */
    @JvmStatic external fun parse(address: String): String?
    /** What opening a shortcut does next and what a gone target offers, for [input] ([ShortcutInput]); null for input not of its shape. */
    @JvmStatic external fun open(input: String): String?
    /** How long, in ms, an opening waits for its remote and its target before it offers to try again. */
    @JvmStatic external fun lateMs(): Int
}
