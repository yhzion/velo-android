package io.github.yhzion.velo.core

import androidx.compose.runtime.mutableStateMapOf
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.ui.ConnectionPhase
import io.github.yhzion.velo.ui.connectionPhase
import java.net.URI

internal sealed interface EndReason { val words: String }

internal enum class LocalEnd(override val words: String) : EndReason {
    Closed("Connection closed"), Redial("Velo started a new connection");
}

internal enum class FailureReason(override val words: String) : EndReason {
    Interrupted("Connection interrupted"), Closed("Connection closed"), Reset("Connection reset by peer"),
    TimedOut("Connection timed out"), Unreachable("Server unreachable"), Refused("Login refused"),
    KeyChanged("Host key changed"), KeyRefused("SSH key refused"), PasswordRefused("Password refused"),
    Declined("Login declined"), NotInstalled("Server not installed"), InvalidAddress("Invalid address"),
    SshUnavailable("SSH unavailable"), NoAlgorithm("No common SSH algorithm"), Failed("Connection failed");

    companion object {
        fun from(code: String, message: String): FailureReason = when (code) {
            "link_interrupted" -> when (message) {
                "", "Connection closed", "ConnectionClosed" -> Closed
                "ConnectionResetByPeer" -> Reset
                "ConnectionTimedOut", "Timeout", "TimedOut" -> TimedOut
                else -> Interrupted
            }
            "unreachable" -> Unreachable
            "connect_failed" -> Failed
            "login_refused" -> Refused
            "host_key_changed" -> KeyChanged
            "key_refused" -> KeyRefused
            "password_refused" -> PasswordRefused
            "declined" -> Declined
            "not_installed" -> NotInstalled
            "bad_url", "no_user", "malformed" -> InvalidAddress
            "ssh_unavailable", "ssh_not_ready", "not_ssh" -> SshUnavailable
            "no_common_algorithm" -> NoAlgorithm
            "closed_before_login" -> Closed
            else -> Failed
        }
    }
}

internal data class ConnectionEnd(val at: Long, val phase: ConnectionPhase, val reason: EndReason?,
    val node: String?, val negotiatedRevision: Long?)

/** A MagicDNS destination makes node state useful context, not proof of the route (Android may run another VPN).
 * Numeric addresses, even in shared address space, do not establish membership in any tailnet. */
internal fun nodeAtEnd(url: String, state: TailnetState, paused: Boolean): String? {
    if (state is TailnetState.Running && !paused) return null
    val host = try { URI(url).host } catch (_: java.net.URISyntaxException) { null }
    if (host?.trimEnd('.')?.endsWith(".ts.net", ignoreCase = true) != true) return null
    return when (state) {
        TailnetState.Off -> "Off"
        TailnetState.Starting -> "Starting"
        TailnetState.NeedsLogs -> "Needs logs"
        is TailnetState.LockedOut -> "Locked out"
        TailnetState.LoggedOut, is TailnetState.NeedsLogin -> "Needs login"
        is TailnetState.Running -> "Paused"
        is TailnetState.Error -> when (state.message) {
            "waiting for the tailnet admin to approve this device" -> "Needs machine approval"
            "the node is stopped" -> "Stopped"
            else -> "Error"
        }
    }
}

/** Main thread, process lifetime. A clean end never changes the last reported error. */
internal object ConnectionEnds {
    private val ends = mutableStateMapOf<String, ConnectionEnd>()
    private val errors = mutableMapOf<String, FailureReason>()
    fun lastError(url: String) = errors[url]
    fun recordError(url: String, reason: FailureReason) { errors[url] = reason }
    operator fun get(url: String) = ends[url]
    fun forget(url: String) { ends.remove(url); errors.remove(url) }
    fun record(url: String, status: String, reason: EndReason?, revision: Long?, node: String?) {
        ends[url] = ConnectionEnd(System.currentTimeMillis(), connectionPhase(status, removed = false), reason, node, revision)
    }
}
