package io.github.yhzion.velo.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * How an ssh login is reached besides by its own address (#886): what the Advanced rows keep, and the rules a jump host and a
 * proxy follow to be kept. Pure Kotlin, no Android, so the JVM tests run it directly. Nothing dials through a route yet: #887
 * dials the jump hosts and #888 the proxy.
 */

/** How a proxy takes the connection to an ssh login (#886): through a SOCKS5 proxy, or through an HTTP one. */
@Serializable
enum class ProxyScheme(val label: String) {
    @SerialName("socks5") Socks5("SOCKS5"),
    @SerialName("http") Http("HTTP"),
}

/**
 * The proxy an ssh login is reached through (#886): its [scheme], the [host] and [port] it listens on, and the [username] it asks
 * for ("" for none), the host and the username as they were typed. It has no password: the one typed is never kept
 * ([SshRouteDraft]), so no saved form has a field for it.
 */
@Serializable
data class SshProxy(val scheme: ProxyScheme, val host: String, val port: Int, val username: String = "")

/**
 * How an ssh login is reached besides by its own address (#886): the jump hosts it is reached through, [jumps], in the order they
 * are tried, and the [proxy]. A jump host is a saved remote's `ssh://` locator, spelled as that remote's URL, or a `user@host[:port]`
 * that was typed (an `ssh://` typed before it is left out: it is the same login); its port is 22 unless it names one. The first form
 * is the one a row can tell was picked from the saved remotes, so a row that finds no saved remote for it any more says so.
 */
@Serializable
data class SshRoute(val jumps: List<String> = emptyList(), val proxy: SshProxy? = null) {
    /** No jump host and no proxy: the login is reached by its own address, as one with no record is. */
    fun isEmpty(): Boolean = jumps.isEmpty() && proxy == null
}

/**
 * What the Advanced rows hold for an ssh login while they are edited (#886): the jump hosts added so far, in their order; the one
 * being typed ([typed]), which is not one of them until it is added ([withTypedHopAdded]); and the proxy, its [scheme] null for none
 * and its [port] as typed. It lives in memory only: [password] is the proxy's, which goes when the draft is saved ([route]) and must
 * never reach a saved state or the preferences.
 */
data class SshRouteDraft(
    val jumps: List<String> = emptyList(),
    val typed: String = "",
    val scheme: ProxyScheme? = null,
    val host: String = "",
    val port: String = "",
    val username: String = "",
    val password: String = "",
) {
    // It may hold the proxy's password: never in a log or a test's message.
    override fun toString() =
        "SshRouteDraft(jumps=$jumps, typed=$typed, scheme=$scheme, host=$host, port=$port, username=$username)"
}

/** The draft that edits [route]: what it keeps fills the rows, and nothing is typed. */
fun SshRoute.draft(): SshRouteDraft =
    SshRouteDraft(jumps, "", proxy?.scheme, proxy?.host.orEmpty(), proxy?.port?.toString().orEmpty(), proxy?.username.orEmpty())

/** The hop [raw] keeps, as typed: an `ssh://` typed before it is left out, since it is the same login. */
internal fun jumpText(raw: String): String {
    val hop = raw.trim()
    return if (isSshLocator(hop)) hop.substringAfter("://") else hop
}

/**
 * What [checkLocator] makes of a jump host [raw]: the parser reads the locator `ssh://` and the hop, so a hop follows a login's
 * rules for a user, a host and a port. No password in the address ([LocatorProblem.Password]); no user or host that starts with
 * `-`, which would read as an ssh option, and a user of letters, digits, `.`, `_` and `-` ([LocatorProblem.Malformed]); a name or an
 * IP address; and a port from 1 to 65535. A hop without a user is [LocatorProblem.NoUser], as a login without one is, and an
 * empty hop is an empty locator ([LocatorProblem.Empty]).
 */
fun checkJump(raw: String): LocatorCheck {
    val hop = jumpText(raw)
    return if (hop.isEmpty()) checkLocator(hop) else checkLocator("ssh://$hop")
}

/** The message for a refused jump host: [locatorSentence]'s reasons, in the jump host's words. Null for a usable hop or an empty one. */
fun jumpSentence(check: LocatorCheck): String? = when (check.problem) {
    null, LocatorProblem.Empty -> null
    LocatorProblem.Whitespace -> "A jump host has no spaces in it."
    LocatorProblem.Password -> "Remove the password from the jump host."
    LocatorProblem.NoHost -> "Enter the hostname or IP address of the jump host."
    LocatorProblem.Malformed -> "Check the format of the jump host: user@host, or user@host:2222 with its port."
    else -> locatorSentence(check)
}

internal const val PROXY_ADDRESS_ERROR = "Check the proxy's host and port: a name or IP address, and a port from 1 to 65535."
internal const val PROXY_USERNAME_ERROR = "Check the proxy's username: use only letters, digits, ., _ and -, and don't start it with -."

/**
 * What is wrong with the [host] and the [port] given to a proxy, by the rules [checkLocator] applies to a login's host and port: the
 * parser reads the two in the login `ssh://user@HOST:PORT`, which stands in for the login the proxy leads to. So a host that starts
 * with `-`, one with a password or a path in it, and a port outside 1 to 65535 are refused, as they are for an address. A blank host
 * or port is refused too: a proxy needs both, where a jump host without a port means 22. Null when the two are sound.
 */
internal fun proxyAddressProblem(host: String, port: String): String? =
    if (checkLocator("ssh://user@${host.trim()}:${port.trim()}").problem == null) null else PROXY_ADDRESS_ERROR

/**
 * What is wrong with the [username] given to a proxy, by the rules [checkLocator] applies to a login's user (the parser reads
 * `ssh://USERNAME@host`, the same stand-in): letters, digits, `.`, `_` and `-`, not starting with `-`, and no password in it. A
 * blank username is none: the proxy asks for no name. Null when the username is sound.
 */
internal fun proxyUsernameProblem(username: String): String? =
    if (username.isBlank() || checkLocator("ssh://${username.trim()}@host").problem == null) null else PROXY_USERNAME_ERROR

/** What the Advanced rows show while a draft cannot be saved: the sentence of each field at fault, null for each that is sound. */
data class SshRouteProblem(val jump: String? = null, val proxy: String? = null, val username: String? = null)

/**
 * Why a field of this draft is refused, or null when each is sound: the hop being typed is no login ([checkJump]); the proxy, once
 * one is chosen, has no sound host and port ([proxyAddressProblem]), or its username is no login's ([proxyUsernameProblem]). Each
 * field is judged alone, so each shows what is wrong with it. The hop being typed is judged here only: it is not part of what is
 * saved until it is added ([withTypedHopAdded]).
 */
fun SshRouteDraft.problem(): SshRouteProblem? {
    val hop = typed.trim()
    val problem = SshRouteProblem(
        jump = if (hop.isEmpty()) null else jumpSentence(checkJump(hop)),
        proxy = if (scheme != null) proxyAddressProblem(host, port) else null,
        username = if (scheme != null) proxyUsernameProblem(username) else null,
    )
    return problem.takeIf { it.jump != null || it.proxy != null || it.username != null }
}

/**
 * This draft with the hop being typed as the last of its jump hosts, as it was typed ([jumpText]), and nothing typed: what Add
 * does. With nothing typed it is the same draft.
 */
fun SshRouteDraft.withTypedHopAdded(): SshRouteDraft {
    val hop = typed.trim()
    return if (hop.isEmpty()) this else copy(jumps = jumps + jumpText(hop), typed = "")
}

/**
 * The saved form of this draft, or null while a field of it cannot be kept: an added jump host that is no login, or the proxy,
 * once one is chosen, without a sound host and port or with a username that is no login's. The hop being typed is not part of it:
 * it is added first. The proxy is saved without its password, which no saved form keeps.
 * TODO(#888): ask for the proxy's password when a connection through the proxy needs one.
 */
fun SshRouteDraft.route(): SshRoute? {
    if (jumps.any { checkJump(it).problem != null }) return null
    problem()?.let { if (it.proxy != null || it.username != null) return null }
    return SshRoute(jumps, scheme?.let { SshProxy(it, host.trim(), port.trim().toInt(), username.trim()) })
}

/** The saved remote a jump host names: one kept as a saved remote's `ssh://` locator ([SshRoute]). Null for a hop that was typed. */
internal fun jumpRemote(jump: String, saved: List<Remote>): Remote? = jump.takeIf(::isSshLocator)?.let { remoteWithUrl(saved, it) }

/** The saved ssh remotes the Advanced rows offer as a jump host: those no hop of [jumps] names, however the hop is spelled. */
internal fun jumpPicks(saved: List<Remote>, jumps: List<String>): List<Remote> =
    saved.filter { remote -> isSshLocator(remote.url) && jumps.none { hop -> checkJump(hop).url == remote.url } }
