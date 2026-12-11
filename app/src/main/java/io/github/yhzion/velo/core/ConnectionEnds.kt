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
    ProxyAuthRefused("Proxy authentication refused"), Declined("Login declined"), NotInstalled("Server not installed"),
    InvalidAddress("Invalid address"), SshUnavailable("SSH unavailable"), NoAlgorithm("No common SSH algorithm"), Failed("Connection failed");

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
            "password_refused" -> if (isProxyAuthMessage(message)) ProxyAuthRefused else PasswordRefused
            "declined" -> Declined
            "not_installed" -> NotInstalled
            "bad_url", "no_user", "malformed" -> InvalidAddress
            "ssh_unavailable", "ssh_not_ready", "not_ssh" -> SshUnavailable
            "no_common_algorithm" -> NoAlgorithm
            "closed_before_login" -> Closed
            else -> Failed
        }

        /** Distinguishes a proxy auth sentence (`Proxy <host:port> …`, #888) from an SSH password refusal. */
        private fun isProxyAuthMessage(message: String): Boolean =
            message.startsWith("Proxy ") && ':' in message.substringAfter("Proxy ").substringBefore(' ')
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
    /** By remote URL. Snapshot state: Details read it with the hop below, and draw again when either changes. */
    private val errors = mutableStateMapOf<String, FailureReason>()
    /** By remote URL, the login of the jump host its last reported SSH failure was at (#887); none for the remote's own. */
    private val hops = mutableStateMapOf<String, String>()
    fun lastError(url: String) = errors[url]
    /** [hop] is the login of the jump host the failure was at, "" for the remote's own (#887). */
    fun recordError(url: String, reason: FailureReason, hop: String = "") {
        errors[url] = reason
        if (hop.isEmpty()) hops -= url else hops[url] = hop
    }
    /** The remote [url] connected again: what stopped it before is not what its Details act on. */
    fun reached(url: String) { hops -= url }
    /**
     * The jump host whose changed key was the remote [url]'s last reported failure (#887), or null: then the remote's
     * own key is the one its Details show and forget.
     */
    fun changedKeyHost(url: String): String? = hops[url]?.takeIf { errors[url] == FailureReason.KeyChanged }
    operator fun get(url: String) = ends[url]
    fun forget(url: String) { ends.remove(url); errors.remove(url); hops.remove(url) }
    fun record(url: String, status: String, reason: EndReason?, revision: Long?, node: String?) {
        ends[url] = ConnectionEnd(System.currentTimeMillis(), connectionPhase(status, removed = false), reason, node, revision)
    }
}
