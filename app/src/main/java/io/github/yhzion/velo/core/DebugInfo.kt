package io.github.yhzion.velo.core

/** Clipboard inputs deliberately have no remote label, locator, login, error text or fix command. */
internal data class ReportRemote(val serverVersion: String?, val negotiatedRevision: Long?, val lastError: FailureReason?)

internal data class ReportDevice(val model: String, val androidRelease: String, val sdk: Int)

// Rex's Stable, preview and snapshot version formats. Never copy arbitrary build metadata from a server.
private val versionFormat = Regex("""v?[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}(?:-(?:(?:preview|snapshot|edge)\.)?[0-9]{1,9})?""")
private val modelFormat = Regex("""[A-Za-z0-9][A-Za-z0-9 _-]{0,63}""")
private val androidFormat = Regex("""[0-9]{1,2}(?:\.[0-9]{1,2}){0,2}""")

internal fun versionInfo(version: String?, build: Long, remotes: List<ReportRemote>): String =
    report(version, build, remotes, null)

internal fun debugInfo(version: String?, build: Long, remotes: List<ReportRemote>, device: ReportDevice): String =
    report(version, build, remotes, device)

private fun report(version: String?, build: Long, remotes: List<ReportRemote>, device: ReportDevice?) = buildString {
    append("Velo ").append(version?.takeIf(versionFormat::matches) ?: "unknown").append(" ($build)")
    append("\nRemotes are numbered in sidebar order. Names and addresses are omitted.")
    if (device != null) {
        append("\nDevice: ").append(device.model.takeIf(modelFormat::matches) ?: "unknown")
        append("\nAndroid: ").append(device.androidRelease.takeIf(androidFormat::matches) ?: "unknown").append(" (API ").append(device.sdk).append(')')
    }
    for ((index, remote) in remotes.withIndex()) {
        append("\nRemote ").append(index + 1).append(" · Rex Server: ").append(remote.serverVersion?.takeIf(versionFormat::matches) ?: "unknown")
        if (device != null) {
            append("\n  Negotiated control API revision: ").append(remote.negotiatedRevision ?: "unknown")
            append("\n  Last error: ").append(remote.lastError?.words ?: "none recorded")
        }
    }
}
