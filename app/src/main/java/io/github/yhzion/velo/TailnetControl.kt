package io.github.yhzion.velo

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

internal const val ControlUrlError = "Enter an HTTPS server address without a path, login details, query or fragment. HTTP is only for loopback."

/** Main thread. Controllers come and go, but the node (and a pending native logout) lives in the process. */
internal class TailnetControlSettings(val prefs: SharedPreferences) {
    var origin by mutableStateOf(prefs.getString("tailnetControlUrl", "").orEmpty())
        private set

    private fun readLock(): Boolean {
        if (prefs.contains("tailnetControlLocked")) return prefs.getBoolean("tailnetControlLocked", false)
        // Migrate before NeedsLogin can clear the legacy dial hint.
        val inherited = prefs.getBoolean("tailnetRan", false)
        prefs.edit().putBoolean("tailnetControlLocked", inherited).apply()
        return inherited
    }

    // Identity is process-local: no in-flight logout survives a process restart.
    var login by mutableStateOf(if (readLock()) Any() else null)
        private set

    fun select(url: String) {
        check(login == null)
        origin = url
        prefs.edit().putString("tailnetControlUrl", url).apply()
    }

    fun signedIn() {
        if (login != null) return
        login = Any()
        prefs.edit().putBoolean("tailnetControlLocked", true).apply()
    }

    fun signedOut(expectedLogin: Any?, expectedOrigin: String) {
        if (expectedLogin == null || login !== expectedLogin || origin != expectedOrigin) return
        login = null
        prefs.edit().putBoolean("tailnetControlLocked", false).apply()
    }

    /**
     * The MagicDNS suffix the node last reported for its tailnet ("" when it named none), kept while the
     * node is off: a name under it still reads as one the tailnet reaches (#794).
     */
    var magicDnsSuffix by mutableStateOf(prefs.getString("tailnetMagicDnsSuffix", "").orEmpty())
        private set

    /** Whether this phone has been on a tailnet at all, which stays true after the node stops or logs out (#794). */
    var joined by mutableStateOf(prefs.getBoolean("tailnetJoined", login != null))
        private set

    init {
        // A login kept from before this fact was written gives the default alone, which would not outlive the
        // login: written here, the fact stays through a logout and a new process (#794).
        if (!prefs.contains("tailnetJoined") && login != null) prefs.edit().putBoolean("tailnetJoined", true).apply()
    }

    /**
     * A status read of the node named the tailnet ending in [suffix] ("" when it named none) and says whether
     * the node runs. The suffix is kept from then on, and so is the fact that this phone has been on a tailnet:
     * a 100.64.0.0/10 address is the tailnet's only on a phone that has had one (#794).
     */
    fun sawTailnet(suffix: String, running: Boolean) {
        if (suffix.isNotEmpty() && suffix != magicDnsSuffix) {
            magicDnsSuffix = suffix
            prefs.edit().putString("tailnetMagicDnsSuffix", suffix).apply()
        }
        if (!joined && (suffix.isNotEmpty() || running)) {
            joined = true
            prefs.edit().putBoolean("tailnetJoined", true).apply()
        }
    }
}

private fun webUri(text: String): URI? {
    val uri = try { URI(text).parseServerAuthority() } catch (_: URISyntaxException) { return null }
    val host = uri.host ?: return null
    if (uri.rawUserInfo != null || '%' in uri.rawAuthority || uri.rawAuthority.endsWith(':') ||
        (uri.port != -1 && uri.port !in 1..65535)) return null
    return when (uri.scheme?.lowercase()) {
        "https" -> uri
        "http" -> uri.takeIf { host.equals("localhost", true) || host == "127.0.0.1" || host == "[::1]" }
        else -> null
    }
}

private fun URI.origin(): String {
    val protocol = scheme.lowercase()
    val portSuffix = if (port == -1 || port == (if (protocol == "https") 443 else 80)) "" else ":$port"
    return "$protocol://${host.lowercase()}$portSuffix"
}

/** Empty selects tsnet's default. Null is invalid, never a fallback to another server. */
internal fun controlOrigin(input: String): String? {
    val text = input.trim()
    if (text.isEmpty()) return ""
    val uri = webUri(text) ?: return null
    if (uri.rawPath.isNotEmpty() && uri.rawPath != "/" || uri.rawQuery != null || uri.rawFragment != null) return null
    return uri.origin()
}

internal fun controlHost(url: String): String? = if (url.isEmpty()) null else webUri(url)?.host

/** Only the node's AuthURL is opened, unchanged. Never transfer its registration token to another origin. */
internal fun trustedLoginPage(page: String, controlUrl: String): Boolean {
    val uri = webUri(page) ?: return false
    if (controlUrl.isNotEmpty()) return uri.origin() == controlUrl
    // The bundled control client accepts Tailscale's HTTPS login pages on its own domains.
    val host = uri.host.lowercase()
    return uri.scheme.equals("https", true) && (uri.port == -1 || uri.port == 443) &&
        (host == "tailscale.com" || host.endsWith(".tailscale.com"))
}

/** On the serial node worker, after stop. tsnet's persisted keys must never follow ControlURL to a
 * different server. An unmarked, pre-upgrade directory belongs to Tailscale. Replace the marker
 * last, so an interrupted switch is safe to retry even if the preference is already on disk. */
internal fun prepareTailnetDir(dir: File, origin: String) {
    val marker = File(dir, "control-origin")
    if ((if (marker.exists()) marker.readText() else "") == origin) return
    if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create node directory")
    val files = dir.listFiles() ?: throw IOException("Cannot read node directory")
    for (file in files) if (file != marker && !file.deleteRecursively()) throw IOException("Cannot clear previous node state")
    val tmp = File(dir, "control-origin.tmp")
    tmp.writeText(origin)
    if (!tmp.renameTo(marker)) throw IOException("Cannot save node origin")
}
