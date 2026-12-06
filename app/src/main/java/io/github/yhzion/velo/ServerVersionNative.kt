package io.github.yhzion.velo

/**
 * The core's rules for a remote's Rex server against the latest Stable (`native/src/rex/ServerVersion.zig`, #620).
 * The app reaches them through [NativeServerVersionRules]; a JVM test, which cannot load the core, uses a fake.
 */
object ServerVersionNative {
    init {
        System.loadLibrary("velocore")
    }

    /** The latest Stable in Rex's release list [listText], as `{"version","commit"}`; null for text that is not that list. */
    @JvmStatic external fun stable(listText: String): String?
    /** 0 unknown, 1 current, 2 older: the server's version and commit against Stable's ("" for what is not known). */
    @JvmStatic external fun verdict(serverVersion: String, serverCommit: String, stableVersion: String, stableCommit: String): Int
}
