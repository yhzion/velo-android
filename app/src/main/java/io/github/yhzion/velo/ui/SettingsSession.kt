package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.retain.RetainedEffect
import io.github.yhzion.velo.ui.theme.ShownSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

/**
 * A kind of state a settings page keeps in the [SettingsSession] rather than in its own composition ([SettingsSession.slot]):
 * a controller whose work outlives the page, as a download does when the page is left. A page names its slot with a
 * value of its own ([name] says whose it is), so pages in different files never share one by accident. A [retained] one
 * is there in an activity made again too, as for a new system font size (#1367): what it keeps holds nothing of the activity.
 */
internal class SettingsSlot<T : Any>(val name: String, val retained: Boolean = false)

/**
 * Where the open settings are and what they hold while they are open (#918): the category, the page under it, the
 * license or saved remote that page shows, the search's words, and the setting the page opens at. The settings keep
 * one session above both of their layouts, so folding or unfolding the screen moves the open page and loses none of
 * it; the place and the search are also kept when Android makes the activity again ([rememberSettingsSession]).
 */
@Stable
internal class SettingsSession(start: SettingsRoute, generation: Int) {
    var category by mutableStateOf<SettingsCategory?>(null)
        private set
    var level by mutableStateOf<SettingsLevel?>(null)
        private set
    /** The open license page: a component's id, or a Go module's inside the Go modules page. */
    var license by mutableStateOf<String?>(null)
        private set
    /** The saved remote [SettingsLevel.RemoteDetails] shows, by its id. */
    var remoteId by mutableStateOf<String?>(null)
        private set
    /** The search's words, at the top of the categories. */
    var query by mutableStateOf("")
    /**
     * The setting the page opens at, until its row has shown it ([Modifier.shownSetting]). Each jump arms a new one, so
     * the same setting asked for twice is shown twice, the second time even while the first is still being shown;
     * moving by hand arms none.
     */
    var shown by mutableStateOf(ShownSetting(null))
        private set

    /**
     * A jump's ask that the page it opened show its top: a search result or a link that names a page and no setting on
     * it. The page that scrolls takes it ([PageTopEffect]); Back, folding and moving by hand keep where a page was.
     */
    var top by mutableStateOf<Any?>(null)
        private set

    /**
     * Terminal palette holds colors that were changed and not saved (#1313). The page keeps them while another page is
     * open, so this is the session's: closing the settings would drop them ([requestClose]).
     */
    var unsavedColors = false
    /** The question whether to drop them is open. */
    var askingToDiscard by mutableStateOf(false)

    /** Closes the settings with [close], or asks first where that would drop colors not saved. */
    fun requestClose(close: () -> Unit) {
        if (unsavedColors) askingToDiscard = true else close()
    }

    /** The generation of the route the session last went to ([SettingsPanel]'s `startGeneration`). */
    var generation = generation
        internal set

    /**
     * The scope of the open settings: work started in it lasts while they are open, whatever page is shown, and stops
     * when they close.
     */
    lateinit var scope: CoroutineScope
        internal set

    private val slots = HashMap<SettingsSlot<*>, Any>()
    /** What an activity made again has too: [rememberSettingsSession] hands it on. */
    internal var retained = RetainedSettings()

    init { place(start) }

    /** What the page keeps under [key]: made by [create] the first time it is asked for, then the same until the settings close. */
    fun <T : Any> slot(key: SettingsSlot<T>, create: () -> T): T {
        @Suppress("UNCHECKED_CAST")
        return (if (key.retained) retained.slots else slots).getOrPut(key, create) as T
    }

    /**
     * Goes to [route], as a link or a search result asks: its page, and the setting it names ([resolved]), or the top of
     * the page when it names none. Each call is a new ask, so the same setting asked for again is shown again.
     */
    fun go(route: SettingsRoute) {
        val to = place(route)
        if (to.setting == null) top = Any()
    }

    /** The page took the ask to show its top ([top]). */
    fun tookTop(ask: Any) {
        if (top === ask) top = null
    }

    private fun place(route: SettingsRoute): SettingsRoute {
        val to = route.resolved()
        category = to.category
        level = to.level
        license = to.license
        remoteId = to.remoteId
        top = null
        shown = ShownSetting(to.setting)
        return to
    }

    /** Opens [category] at its top. */
    fun select(category: SettingsCategory) = place(category, null)

    /** Opens the page [level], under its own category. */
    fun openLevel(level: SettingsLevel) = place(level.category, level)

    /** Opens the license page of [id]. */
    fun openLicense(id: String) {
        place(SettingsCategory.About, SettingsLevel.License)
        license = id
    }

    /** Opens the details of the saved remote [id]. */
    fun openRemote(id: String) {
        place(SettingsCategory.Remotes, SettingsLevel.RemoteDetails)
        remoteId = id
    }

    /** Keeps [category] open: the unfolded layout showed it, and the folded one goes on showing it. */
    internal fun keep(category: SettingsCategory) {
        if (this.category == null) this.category = category
    }

    /** Back from a page to the top of its category. */
    internal fun toCategory() = place(category, null)

    /** Back from the folded screen's category to the categories. */
    internal fun toCategories() = place(null, null)

    /** Back from a license page to the page that listed it: [parent], or every license. */
    internal fun upFromLicense(parent: String?) {
        if (parent != null) license = parent else place(SettingsCategory.About, SettingsLevel.Licenses)
    }

    private fun place(category: SettingsCategory?, level: SettingsLevel?) {
        this.category = category
        this.level = level
        license = null
        remoteId = null
        top = null
        if (shown.tag != null) shown = ShownSetting(null)
    }

    companion object {
        val Saver = listSaver<SettingsSession, Any?>(
            save = { session ->
                val saved = listOf(
                    session.category?.name, session.level?.name, session.license, session.remoteId, session.query, session.generation,
                )
                // The highlight can outlast the jump. Restore only a scroll still owed to the page.
                val pending = session.shown.pendingTag
                if (session.unsavedColors) saved + pending + true else if (pending != null) saved + pending else saved
            },
            restore = { saved ->
                // These are the original enum names, independent of the labels in the sidebar.
                // A surviving level knows its current parent, even if the saved category is gone.
                val category = when (val name = saved.getOrNull(0)) {
                    "Appearance" -> SettingsCategory.Workspace
                    else -> SettingsCategory.entries.find { it.name == name }
                }
                val level = SettingsLevel.entries.find { it.name == saved.getOrNull(1) }
                val license = (saved.getOrNull(2) as? String)?.takeIf { level == SettingsLevel.License && it.isNotBlank() }
                val remote = (saved.getOrNull(3) as? String)?.takeIf { level == SettingsLevel.RemoteDetails && it.isNotBlank() }
                val page = when (level) {
                    SettingsLevel.License -> if (license != null) level else SettingsLevel.Licenses
                    SettingsLevel.RemoteDetails -> level.takeIf { remote != null }
                    else -> level
                }
                val parent = level?.category ?: category
                // A pending tag may mark a row only on the page we actually restored. Never
                // infer another page or a missing remote from an old or mismatched tag.
                val pending = (saved.getOrNull(6) as? String)?.let(::settingTag)?.takeIf { tag ->
                    isSettingOnPage(tag, parent, page)
                }
                val route = SettingsRoute(parent, page, license, setting = pending, remoteId = remote)
                SettingsSession(route, saved.getOrNull(5) as? Int ?: 0).apply {
                    query = saved.getOrNull(4) as? String ?: ""
                    unsavedColors = saved.getOrNull(7) == true
                }
            },
        )
    }
}

/**
 * What the open settings hand on to an activity made again: the [slots] that are [SettingsSlot.retained], and the [scope]
 * of the work on them, which goes on meanwhile and stops when the settings close (#1373).
 */
internal class RetainedSettings {
    val slots = HashMap<SettingsSlot<*>, Any>()
    val scope: CoroutineScope = MainScope()
}

/** The session of the settings opened at [start] ([SettingsSession]), kept while they are open and across the activity. */
@Composable
internal fun rememberSettingsSession(start: SettingsRoute = SettingsRoute(), generation: Int = 0): SettingsSession {
    val session = rememberSaveable(saver = SettingsSession.Saver) { SettingsSession(start, generation) }
    val scope = rememberCoroutineScope()
    session.scope = scope
    val retained = retain { RetainedSettings() }
    RetainedEffect(retained) { onRetire { retained.scope.cancel() } }
    session.retained = retained
    return session
}

/** The open settings' session, for a page that keeps state in it or moves to another page; null outside the settings. */
internal val LocalSettingsSession = staticCompositionLocalOf<SettingsSession?> { null }

/**
 * Shows the page from its top when a jump asks it to ([SettingsSession.top]): [toTop] scrolls the page this is called
 * on. Every page that scrolls itself calls it; [ScrollPage] does for the others.
 */
@Composable
internal fun PageTopEffect(toTop: suspend () -> Unit) {
    val session = LocalSettingsSession.current ?: return
    val ask = session.top ?: return
    LaunchedEffect(ask) {
        toTop()
        session.tookTop(ask)
    }
}
