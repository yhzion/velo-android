package io.github.yhzion.velo.fidelity

/**
 * What a JVM test answers for the core's rule for a folder typed for new sessions (`fullPath` in
 * `native/src/rex/model.zig`, #1335), which it cannot load. [FullPathStandInTest] holds it to the rows the rule's own
 * test checks.
 */
internal fun fullPathStandIn(path: String): Boolean =
    path.none { it < ' ' || it == '\u007F' } && (path.startsWith("/") || Regex("""[A-Za-z]:[\\/].*""").matches(path))
