package io.github.yhzion.velo.ui

import android.content.Intent
import android.net.Uri
import io.github.yhzion.velo.core.VeloCore
import java.net.URI

/**
 * A `rex://` link Velo opens itself (#860, #1055). It names a session, tab or Settings page, not a remote
 * address or credential. Velo finds it among its existing connections. From a link Velo connects to no host,
 * pairs with nothing, types nothing and runs nothing.
 */
internal sealed interface RexLink {
    /**
     * `rex://tab/<window id>`: the tab [window] names, by its id as the link spells it. A tab is a window of Rex's
     * server, which has the one id the server gave it (`window:…`), as the sidebar lists it; the link may spell the
     * id without `window:`.
     */
    data class Tab(val window: String) : RexLink

    /** Copy Session Link and Copy Tab Link in Rex for Mac build 2420. */
    data class Session(val session: String, val instance: String? = null, val window: String? = null) : RexLink {
        fun url(): String = buildString {
            append("rex://session/").append(session)
            instance?.let { append("?instance_id=").append(it) }
            window?.let { append(if (instance == null) '?' else '&').append("window_id=").append(it) }
        }
    }

    /**
     * `rex://settings[/<area>[/<setting>…]]`: Settings, from where [path] says. The path holds what follows
     * `settings`, a segment at a time and in the link's order (`terminal`, `cursor` for `rex://settings/terminal/cursor`),
     * and is empty for Settings itself.
     */
    data class Settings(val path: List<String>) : RexLink
}

/** Only known navigation links. Session links carry selectors; the legacy tab and Settings links do not. */
internal fun rexLink(uri: String): RexLink? {
    val colon = uri.indexOf(':')
    if (colon <= 0 || !uri.substring(0, colon).equals("rex", ignoreCase = true)) return null
    val after = uri.substring(colon + 1)
    if (!after.startsWith("//")) return null
    val rest = after.substring(2)
    if (rest.substringBefore('/').substringBefore('?').equals("session", ignoreCase = true)) return sessionLink(uri)
    if (rest.indexOfFirst { it == '?' || it == '#' } >= 0) return null
    val slash = rest.indexOf('/')
    val host = if (slash < 0) rest else rest.substring(0, slash)
    val path = if (slash < 0) emptyList() else rest.substring(slash + 1).split('/').filter { it.isNotEmpty() }
    return when {
        host.equals("tab", ignoreCase = true) -> path.singleOrNull()?.let(RexLink::Tab)
        host.equals("settings", ignoreCase = true) -> RexLink.Settings(path)
        else -> null
    }
}

private val rexUuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

private fun typedLinkId(kind: String, value: String): String? = value.removePrefix("$kind:")
    .takeIf(rexUuid::matches)?.let { "$kind:${it.lowercase()}" }

private fun sessionLink(uri: String): RexLink.Session? {
    if (uri.length > 512) return null
    val parsed = try { URI(uri) } catch (_: java.net.URISyntaxException) { return null }
    if (!parsed.rawAuthority.equals("session", ignoreCase = true) || parsed.rawFragment != null) return null
    val session = typedLinkId("session", parsed.path.orEmpty().removePrefix("/")) ?: return null
    var instance: String? = null
    var window: String? = null
    for (item in parsed.rawQuery?.split('&').orEmpty()) {
        val equals = item.indexOf('=')
        if (equals < 0) return null
        val value = Uri.decode(item.substring(equals + 1))
        when (item.substring(0, equals)) {
            "instance_id" -> {
                if (instance != null || !rexUuid.matches(value)) return null
                instance = value.lowercase()
            }
            "window_id" -> {
                if (window != null) return null
                window = typedLinkId("window", value) ?: return null
            }
            // In particular, don't mistake a pane link for its parent tab.
            else -> return null
        }
    }
    return RexLink.Session(session, instance, window)
}

/**
 * Whether [uri] is a pairing link, the one behind the code of Rex for Mac's "Pair from Another Device": the core tells
 * one as it does a scanned code ([VeloCore.qrCodes], #659). Velo cannot pair with it yet, and says so
 * ([PairingLinkRefused], #1329). It holds a one-time token: nothing logs, keeps or shows the link.
 */
internal fun isPairingLink(uri: String): Boolean = VeloCore.qrCodes(arrayOf(uri)) == QrRefusal.Pairing.wire

/** What Velo says of a pairing link, wherever it came from: the scanner's words for its code, and what to do instead. */
internal val PairingLinkRefused = QrRefusal.Pairing.sentence +
    " Run it on the computer, then add a remote in Velo: scan the code or type the address."

/** A server still identifying itself cannot share; an older server can explicitly have no instance ID. */
internal fun copyableRexSessionLink(session: String, instance: String?, window: String? = null): String? {
    val s = typedLinkId("session", session) ?: return null
    val w = if (window == null) null else typedLinkId("window", window) ?: return null
    val id = instance ?: return null
    if (id.isNotEmpty() && !rexUuid.matches(id)) return null
    return RexLink.Session(s, id.takeIf { it.isNotEmpty() }?.lowercase(), w).url()
}

/** The `rex://` links another app opens Velo with, and what Velo does with them. */
internal object RexLinks {
    /**
     * The link [intent] brings: one that opens a link as a browser does (`ACTION_VIEW`, the link its data), when Velo
     * opens that link. Null for any other intent, and for a link Velo does not open: such an intent changes nothing.
     */
    fun target(intent: Intent?): RexLink? = link(intent)?.let(::rexLink)

    /** Whether [intent] brings a pairing link ([isPairingLink]), which opens nothing. */
    fun bringsPairing(intent: Intent?): Boolean = link(intent)?.let(::isPairingLink) == true

    private fun link(intent: Intent?): String? = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
}

/** [name] as Rex's settings spell a slug, whatever a link puts between its words: small letters, without dashes and underscores. */
private fun slug(name: String) = name.lowercase().replace("-", "").replace("_", "")

/** An area of Rex's Settings by its name in a link, and the page of Velo's Settings that holds the same things. */
private val areas: Map<String, SettingsRoute> = mapOf(
    "terminal" to SettingsRoute(SettingsCategory.Terminal),
    "interface" to SettingsRoute(SettingsCategory.Workspace),
    "workspace" to SettingsRoute(SettingsCategory.Workspace),
    "highlightcolor" to SettingsRoute(SettingsCategory.Workspace), // Retired editor, now its parent page.
    "keyboard" to SettingsRoute(SettingsCategory.Keyboard),
    "notifications" to SettingsRoute(SettingsCategory.Notifications),
    "remotehosts" to SettingsRoute(SettingsCategory.Remotes),
    // Rex for iOS's Tailscale is this phone's own node, which Velo keeps under Remote Hosts.
    "tailscale" to SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device),
)

/** A page under a category by the name a link gives it, where Velo has the page. */
private val pages: Map<String, SettingsRoute> = mapOf(
    "cursor" to settingRoute("appearance-cursor-style"),
    "terminalfont" to SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font),
    "typography" to SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font),
    "keybar" to SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar),
    "macros" to SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.Macros),
    "keyfeel" to SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel),
    "tapgestures" to SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.TapGestures),
    "alerts" to SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes),
    "sshkey" to SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey),
    "softwareupdate" to SettingsRoute(SettingsCategory.About, SettingsLevel.Updates),
)

/**
 * A setting by the name a link gives it, and the row of Velo's that is the same setting, by its tag: the catalog
 * ([settingRoute]) says which page holds the row, a page under a category when it has one (Cursor's rows, the key bar's).
 */
private val settings: Map<String, SettingsRoute> = mapOf(
    "colorscheme" to settingRoute("appearance-color-scheme"),
    "cursorstyle" to settingRoute("appearance-cursor-style"),
    "forcestyle" to settingRoute("appearance-force-cursor-style"),
    "thickness" to settingRoute("appearance-cursor-thickness"),
    "roundedcorners" to settingRoute("appearance-cursor-rounded"),
    "smoothmovement" to settingRoute("appearance-cursor-smooth"),
    "improvetextcontrast" to settingRoute("appearance-text-contrast"),
    "boldtextusesbrightcolors" to settingRoute("appearance-bold-bright"),
    "fontsize" to settingRoute("appearance-font-size"),
    "lineheight" to settingRoute("appearance-line-height"),
    "closinglasttab" to settingRoute("workspace-last-tab"),
    "keepkeyboardopen" to settingRoute("keyboard-keep-open"),
    "openkeyboardmanually" to settingRoute("keyboard-button-only"),
    "keybarlayout" to settingRoute("keyboard-layout"),
    "hapticfeedback" to settingRoute("keyboard-haptics"),
)

/**
 * The rows that moved from Appearance to Workspace (#918), by the tag they had and the one they have now: a route
 * that names a row by its old tag still finds it.
 */
private val movedTags: Map<String, String> = mapOf(
    "appearance-overview" to "workspace-overview",
    "appearance-rail-position" to "workspace-rail-position",
    "appearance-rail-switch-action" to "workspace-rail-switch-action",
    "appearance-capsule-corner" to "workspace-minimized",
    "appearance-minimized" to "workspace-minimized",
    "appearance-last-tab" to "workspace-last-tab",
    "appearance-undo-close" to "workspace-undo-close",
    "appearance-auto-balance" to "workspace-auto-balance",
    "appearance-keep-screen-on" to "workspace-keep-screen-on",
)

/** The tag the setting [tag] has now: a moved row's new one, else the same. */
internal fun settingTag(tag: String): String = movedTags[tag] ?: tag

/**
 * This route as the settings go to it: a row named by its old tag by its new one, a setting's own page and category
 * as the catalog places it when the route names no page, and a page's own category ([SettingsLevel.category]).
 */
internal fun SettingsRoute.resolved(): SettingsRoute {
    val tag = setting?.let(::settingTag)
    val entry = tag?.let(::catalogEntry)
    val level = level ?: entry?.level
    return copy(category = level?.category ?: entry?.category ?: category, level = level, setting = tag)
}

/**
 * Where Settings opens for [link]. Rex names an area of its Settings and then a setting of it. Velo has a page for
 * some areas ([areas]), a page under a category for some of their pages ([pages]) and a row for some settings of the
 * same name ([settings]): the first page the link names wins, at the row of a setting named after it that is on that
 * page (`keyboard/key-feel/haptic-feedback` is Key feel's Haptic feedback), else at its top; without a page, the first
 * setting, else its area's page. A link whose area Velo has no page for opens Settings at its start.
 */
internal fun rexSettingsRoute(link: RexLink.Settings): SettingsRoute {
    val names = link.path.map(::slug)
    val at = names.indexOfFirst { it in pages }
    if (at >= 0) {
        val page = pages.getValue(names[at])
        return names.drop(at + 1).firstNotNullOfOrNull { name -> settings[name]?.takeIf { it.level == page.level } } ?: page
    }
    return names.firstNotNullOfOrNull(settings::get)
        ?: names.firstOrNull()?.let(areas::get)
        ?: SettingsRoute()
}

/** A settings link's path in one word, for a state Android keeps ([settingsLinkPath] reads it back). */
internal fun RexLink.Settings.asText(): String = path.joinToString("/")

/** The settings link whose path [text] keeps ([RexLink.Settings.asText]). */
internal fun settingsLinkPath(text: String): RexLink.Settings = RexLink.Settings(if (text.isEmpty()) emptyList() else text.split('/'))
