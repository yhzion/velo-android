package io.github.yhzion.velo.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * How an ssh login is reached besides by its own address (#886): what the Advanced rows keep, and the rules a jump host and a
 * proxy follow to be kept. Pure Kotlin, no Android, so the JVM tests run it directly. Nothing here dials: the app gives a
 * login's jump hosts and proxy to the SSH pool before a connection uses it (#887, #888).
 */

/** How a proxy takes the connection to an ssh login (#886): through a SOCKS5 proxy, or through an HTTP one. */
@Serializable
enum class ProxyScheme(val label: String) {
    @SerialName("socks5") Socks5("SOCKS5"),
    @SerialName("http") Http("HTTP"),
}

/**
 * The proxy an ssh login is reached through (#886): its [scheme], the [host] and [port] it listens on, and the [username] it asks
 * for ("" for none), the host and the username as they were typed, trimmed; an IPv6 [host] without the brackets an address writes
 * around it. It has no password: the one typed is never kept ([SshRouteDraft]), so no saved form has a field for it.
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
    // Not the address's sentence, which quotes a login the person did not type: the hop is typed as `user@host`, as the field shows.
    LocatorProblem.NoUser -> "Enter the jump host as user@host."
    LocatorProblem.Malformed -> "Check the format of the jump host: user@host, or user@host:2222 with its port."
    else -> locatorSentence(check)
}

/** The login [target] as [checkJump] names a hop, in its canonical form; null before there is a login being edited. */
private fun ownLogin(target: String?): String? = target?.let(::usableUrl)

/** What says that the hop [said] is the login's own address. */
private fun ownAddress(said: String) = "$said is this remote's own address, so it cannot be its own jump host."

/**
 * Why the sound hop [raw] cannot be added beside [jumps] to the login [target] (null: none, as before an address is taken): it names
 * a hop that is already there, however that is spelled, or the login itself. Null when it can be added. The hop is called by its
 * login in the sentence.
 */
fun hopTaken(raw: String, jumps: List<String>, target: String?): String? {
    val login = checkJump(raw).url ?: return null
    val said = login.substringAfter("://")
    return when {
        login == ownLogin(target) -> ownAddress(said)
        jumps.any { checkJump(it).url == login } -> "$said is already a jump host."
        else -> null
    }
}

/**
 * The sentence that says the hop [jump], added already, is the login [target]'s own address, so it cannot stay: as when the dialog's
 * address is changed to a hop's after the hop was added. Null when the hop can stay, and before there is a login being edited. The
 * hop is called by its login in the sentence.
 */
fun ownHopSentence(jump: String, target: String?): String? {
    val login = checkJump(jump).url ?: return null
    return if (login == ownLogin(target)) ownAddress(login.substringAfter("://")) else null
}

/** Why a hop of the [jumps] added already cannot stay for the login [target] ([ownHopSentence]). Null when each can stay. */
fun ownHopProblem(jumps: List<String>, target: String?): String? = jumps.firstNotNullOfOrNull { ownHopSentence(it, target) }

internal const val PROXY_HOST_ERROR = "Check the proxy host: a name or an IP address, such as proxy.example or 2001:db8::1."
internal const val PROXY_HOST_MISSING = "Enter the proxy's host."
internal const val PROXY_PORT_ERROR = "Check the proxy's port: a number from 1 to 65535."
internal const val PROXY_PORT_MISSING = "Enter the proxy's port."
internal const val PROXY_USERNAME_ERROR = "Check the proxy's username: use only letters, digits, ., _ and -, and don't start it with -."

/**
 * The proxy host [raw] keeps, as typed: an IPv6 address without the brackets an address writes around it. The host is a field of
 * its own here, with the port in the next one, so the brackets are the address's syntax, not the host's.
 */
internal fun proxyHostText(raw: String): String = raw.trim().removeSurrounding("[", "]")

/**
 * What is wrong with the [host] given to a proxy, by the rules [checkLocator] applies to a login's host: the parser reads it in the
 * login `ssh://user@HOST:22`, which stands in for the login the proxy leads to. So a host that starts with `-`, one with a password
 * or a path in it, and anything but a name or an IP address are refused, as they are for an address. An IPv6 address, which has two
 * colons or more, is put back in brackets for the parser. A host with one colon is an address with its port, which is no host: the
 * port has its own field, and the parser refuses it. A blank host is refused too: a proxy needs one. Null when the host is sound.
 */
internal fun proxyHostProblem(host: String): String? {
    val text = proxyHostText(host)
    val said = if (text.count { it == ':' } >= 2) "[$text]" else text
    return if (checkLocator("ssh://user@$said:22").problem == null) null else PROXY_HOST_ERROR
}

/**
 * What is wrong with the [port] given to a proxy, by the rule [checkLocator] applies to a login's port (the parser reads it in
 * `ssh://user@host:PORT`): a number from 1 to 65535. A blank port is refused too: a proxy needs one, where a jump host without a port
 * means 22. Null when the port is sound.
 */
internal fun proxyPortProblem(port: String): String? =
    if (checkLocator("ssh://user@host:${port.trim()}").problem == null) null else PROXY_PORT_ERROR

/**
 * What is wrong with the [username] given to a proxy, by the rules [checkLocator] applies to a login's user (the parser reads
 * `ssh://USERNAME@host`, the same stand-in): letters, digits, `.`, `_` and `-`, not starting with `-`, and no password in it. A
 * blank username is none: the proxy asks for no name. Null when the username is sound.
 */
internal fun proxyUsernameProblem(username: String): String? =
    if (username.isBlank() || checkLocator("ssh://${username.trim()}@host").problem == null) null else PROXY_USERNAME_ERROR

/**
 * What the Advanced rows show while a field of a draft is refused ([SshRouteDraft.problem]): the sentence of each field at fault,
 * null for each that is sound, and for a proxy's blank host and port while nothing of the proxy is typed yet.
 */
data class SshRouteProblem(
    val jump: String? = null,
    val host: String? = null,
    val port: String? = null,
    val username: String? = null,
) {
    val any: Boolean get() = jump != null || host != null || port != null || username != null
}

/**
 * Why a field of this draft is refused, or null when each is sound ([target] is the login being edited; see [hopTaken]). The hop
 * being typed is judged here only: it is not part of what is saved until it is added ([withTypedHopAdded]). A hop added that is the
 * login itself is not a field's fault: [ownHopSentence] says it on the hop's row. The proxy, once one is chosen, has a sound host,
 * port and username ([proxyHostProblem], [proxyPortProblem], [proxyUsernameProblem]); its host and port say nothing while both are
 * blank, as a blank address says nothing, and the one left blank says so once the other has something. Each field is judged alone,
 * so each shows what is wrong with it.
 */
fun SshRouteDraft.problem(target: String? = null): SshRouteProblem? {
    val hop = typed.trim()
    val chosen = scheme != null
    val hostTyped = host.isNotBlank()
    val portTyped = port.isNotBlank()
    val problem = SshRouteProblem(
        jump = if (hop.isEmpty()) null else jumpSentence(checkJump(hop)) ?: hopTaken(hop, jumps, target),
        host = when {
            !chosen -> null
            hostTyped -> proxyHostProblem(host)
            portTyped -> PROXY_HOST_MISSING
            else -> null
        },
        port = when {
            !chosen -> null
            portTyped -> proxyPortProblem(port)
            hostTyped -> PROXY_PORT_MISSING
            else -> null
        },
        username = if (chosen) proxyUsernameProblem(username) else null,
    )
    return problem.takeIf { it.any }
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
 * Whether the rows can be confirmed as they stand ([target] as in [problem]): no field is refused, no hop added is the login itself
 * ([ownHopProblem]), and what they would keep, the hop being typed added, can be saved ([route]). False too while the proxy chosen
 * has no host or port yet, which its blank fields do not say.
 */
fun SshRouteDraft.readyToConfirm(target: String? = null): Boolean =
    problem(target) == null && ownHopProblem(jumps, target) == null && withTypedHopAdded().route() != null

/**
 * The saved form of this draft, or null while a field of it cannot be kept: an added jump host that is no login, or the proxy, once
 * one is chosen, without a sound host and port or with a username that is no login's. The hop being typed is not part of it: it is
 * added first. The proxy is saved without its password, which no saved form keeps: the pool asks for it when needed (#888).
 */
fun SshRouteDraft.route(): SshRoute? {
    if (jumps.any { checkJump(it).problem != null }) return null
    if (scheme != null && (proxyHostProblem(host) != null || proxyPortProblem(port) != null || proxyUsernameProblem(username) != null)) return null
    return SshRoute(jumps, scheme?.let { SshProxy(it, proxyHostText(host), port.trim().toInt(), username.trim()) })
}

/** The saved remote a jump host names: one kept as a saved remote's `ssh://` locator ([SshRoute]). Null for a hop that was typed. */
internal fun jumpRemote(jump: String, saved: List<Remote>): Remote? = jump.takeIf(::isSshLocator)?.let { remoteWithUrl(saved, it) }

/**
 * The saved ssh remotes the Advanced rows offer as a jump host for the login [target]: those no hop of [jumps] names, however the
 * hop is spelled, and not the remote of that login itself.
 */
internal fun jumpPicks(saved: List<Remote>, jumps: List<String>, target: String): List<Remote> {
    val own = usableUrl(target)
    return saved.filter { remote ->
        isSshLocator(remote.url) && remote.url != own && jumps.none { hop -> checkJump(hop).url == remote.url }
    }
}
