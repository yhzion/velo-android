package io.github.yhzion.velo.ui

import android.content.Intent

/**
 * A `rex://` link Velo opens itself (#860). Rex's clients open these links from the browser, from the terminal and
 * from Open URL; no other app on Android takes them, so Velo does. A link holds no server address and no secret: it
 * names a tab by its id, or a page of Settings by its area and setting, and Velo shows what it finds of that on this
 * phone. From a link Velo connects to no host, pairs with nothing, types nothing and runs nothing.
 */
internal sealed interface RexLink {
    /**
     * `rex://tab/<window id>`: the tab [window] names, by its id as the link spells it. A tab is a window of Rex's
     * server, which has the one id the server gave it (`window:…`), as the sidebar lists it; the link may spell the
     * id without `window:`.
     */
    data class Tab(val window: String) : RexLink

    /**
     * `rex://settings[/<area>[/<setting>…]]`: Settings, from where [path] says. The path holds what follows
     * `settings`, a segment at a time and in the link's order (`terminal`, `cursor` for `rex://settings/terminal/cursor`),
     * and is empty for Settings itself.
     */
    data class Settings(val path: List<String>) : RexLink
}

/**
 * The `rex://` link [uri] is. Null for another scheme, for a link with a query or a fragment (a pairing link,
 * `rex://pair?…`, is one), and for a path of another shape: no window id, or more than the one segment a tab's link has.
 */
internal fun rexLink(uri: String): RexLink? {
    val colon = uri.indexOf(':')
    if (colon <= 0 || !uri.substring(0, colon).equals("rex", ignoreCase = true)) return null
    val after = uri.substring(colon + 1)
    if (!after.startsWith("//")) return null
    val rest = after.substring(2)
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

/** The `rex://` links another app opens Velo with, and what Velo does with them. */
internal object RexLinks {
    /**
     * The link [intent] brings: one that opens a link as a browser does (`ACTION_VIEW`, the link its data), when Velo
     * opens that link. Null for any other intent, and for a link Velo does not open: such an intent changes nothing.
     */
    fun target(intent: Intent?): RexLink? =
        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.let(::rexLink)
}

/** [name] as Rex's settings spell a slug, whatever a link puts between its words: small letters, without dashes and underscores. */
private fun slug(name: String) = name.lowercase().replace("-", "").replace("_", "")

/** An area of Rex's Settings by its name in a link, and the page of Velo's Settings that holds the same things. */
private val areas: Map<String, SettingsRoute> = mapOf(
    "terminal" to SettingsRoute(SettingsCategory.Appearance),
    "interface" to SettingsRoute(SettingsCategory.Appearance),
    "workspace" to SettingsRoute(SettingsCategory.Workspace),
    "keyboard" to SettingsRoute(SettingsCategory.Keyboard),
    "notifications" to SettingsRoute(SettingsCategory.Notifications),
    "remotehosts" to SettingsRoute(SettingsCategory.Remotes),
    // Rex for iOS's Tailscale is this phone's own node, which Velo keeps under Remotes.
    "tailscale" to SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device),
)

/** A page under a category by the name a link gives it, where Velo has the page. */
private val pages: Map<String, SettingsRoute> = mapOf(
    "terminalfont" to SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font),
    "typography" to SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font),
    "highlightcolor" to SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Highlight),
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
    "cursor" to settingRoute("appearance-cursor-style"),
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
