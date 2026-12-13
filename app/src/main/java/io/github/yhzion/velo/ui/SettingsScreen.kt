package io.github.yhzion.velo.ui

import io.github.yhzion.velo.ui.theme.lineBoxOrTaller
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.theme.LocalOverlayLayer
import io.github.yhzion.velo.ui.theme.LocalOverlayCount
import io.github.yhzion.velo.ui.theme.OverlayCount
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import io.github.yhzion.velo.ui.theme.hairline
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.yhzion.velo.R
import io.github.yhzion.velo.AddedRemoteOffer
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.TailnetLockedOutSummary
import io.github.yhzion.velo.findLicense
import io.github.yhzion.velo.licenseParent
import io.github.yhzion.velo.ui.theme.CloseButton
import io.github.yhzion.velo.ui.theme.GlassIconButton
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.SettingsPanelSurface
import io.github.yhzion.velo.ui.theme.VeloSwitch
import io.github.yhzion.velo.ui.theme.VeloTheme
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.LicenseComponent
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.CategoryIcon
import io.github.yhzion.velo.ui.theme.CategoryTints
import io.github.yhzion.velo.ui.theme.MinKey
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.ShownSetting
import io.github.yhzion.velo.ui.theme.rounded

// Settings is a modal over the originating screen (OverlayHost). On a phone and the folded
// screen it fills the window: the categories first, each opening a page with Back in its header.
// On the unfolded screen it is a sheet: the categories beside the open page, a page under a
// category with a back row above its title (the redesign's settings boards).

/**
 * This Device's own screen: the Tailscale node's controls. The sidebar's This Device row opens
 * it; the settings sheet shows the same controls inside itself.
 */
@Composable
fun TailscaleScreen(app: AppController, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    TailscaleScreen(remember(app) { AppSettingsHost(app, context) }, onBack)
}

@Composable
internal fun TailscaleScreen(host: SettingsHost, onBack: () -> Unit) {
    val sizes = VeloTheme.sizes
    // Clear of the soft keyboard and the system bars: the node name and Log out stay reachable.
    Column(Modifier.fillMaxSize().background(VeloTheme.surface.surface).windowInsetsPadding(WindowInsets.screenSafeDrawing)
        .verticalScroll(rememberScrollState()).padding(sizes.rowPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack)
            Text("Tailscale", Modifier.padding(start = sizes.rowGap).semantics { heading() }, style = VeloTheme.type.screenTitle)
        }
        DeviceSettings(host)
    }
}


/** The settings categories: the line icon on the tile of its tint, and what the category holds (canvas SetNav block). */
internal enum class SettingsCategory(val title: String, val id: String, @DrawableRes val icon: Int, val summary: String) {
    Appearance("Appearance", "appearance", R.drawable.ic_category_appearance, "Size, highlight color, font, cursor"),
    Workspace("Workspace", "workspace", R.drawable.ic_category_workspace, "Overview, rail, closing tabs, screen on"),
    Keyboard("Keyboard", "keyboard", R.drawable.ic_category_keyboard, "Key bar, macros, key feel, tap gestures"),
    Notifications("Notifications", "notifications", R.drawable.ic_category_notifications, "Alerts, sounds, background"),
    Remotes("Remotes", "remotes", R.drawable.ic_category_remotes, "Tailscale, SSH key, saved remotes, remote control"),
    // About's line is the installed version and the release found ([aboutSummary]).
    About("About", "about", R.drawable.ic_category_about, ""),
    ;

    val tint: Color get() = when (this) {
        Appearance -> CategoryTints.appearance
        Workspace -> CategoryTints.workspace
        Keyboard -> CategoryTints.keyboard
        Notifications -> CategoryTints.notifications
        Remotes -> CategoryTints.remotes
        About -> CategoryTints.about
    }
}

/**
 * The pages under a category, by their title and the [category] they are under. A saved remote's details are titled
 * by the remote ([remoteName]).
 */
internal enum class SettingsLevel(val title: String, val category: SettingsCategory) {
    Highlight("Highlight color", SettingsCategory.Appearance), Font("Terminal font", SettingsCategory.Appearance),
    Cursor("Cursor", SettingsCategory.Appearance),
    KeyBar("Key bar", SettingsCategory.Keyboard), Macros("Macros", SettingsCategory.Keyboard),
    KeyFeel("Key feel & sounds", SettingsCategory.Keyboard), TapGestures("Tap gestures", SettingsCategory.Keyboard),
    AlertTypes("Alert types", SettingsCategory.Notifications),
    Device("Tailscale", SettingsCategory.Remotes), SshKey(SSH_KEY_ROW, SettingsCategory.Remotes),
    RemoteDetails("", SettingsCategory.Remotes),
    Updates("Updates", SettingsCategory.About), Licenses("Open source licenses", SettingsCategory.About),
    License("License", SettingsCategory.About),
}

/** About's line in the categories: the installed version, and the newer release found, if any. */
internal fun aboutSummary(version: String, available: String?): String =
    "Version $version" + (available?.let { " · $it available" } ?: "")

/**
 * Where the settings open: a [category], a [level] under it, the [license] a license page shows, the saved remote
 * ([remoteId]) its details show. Without a category, the folded screen shows the categories and the unfolded one
 * Appearance.
 */
internal data class SettingsRoute(
    val category: SettingsCategory? = null,
    val level: SettingsLevel? = null,
    val license: String? = null,
    /** What the page opens with besides its place. */
    val open: SettingsOpen = SettingsOpen(),
    /**
     * The setting the page opens at, by its row's tag: the page scrolls to the row and marks it
     * ([Modifier.shownSetting]), as a `rex://settings/…` link or a search result asks ([rexSettingsRoute]).
     */
    val setting: String? = null,
    val remoteId: String? = null,
)

/**
 * Where the settings open as the [opening]th: at the Remotes page while the details of the ssh remote just added are [offer]ed and
 * the remote was added in this opening, since the connection screen of that remote took the place of the settings and they are made
 * again where it was added; else at the page of the settings [link] ([rexSettingsRoute]), or at the categories. An offer of an
 * earlier opening is not this one's: a link that came after it, while the connection screen was up, is the newer request.
 */
internal fun settingsStart(link: String?, offer: AddedRemoteOffer?, opening: Int): SettingsRoute = when {
    offer != null && offer.opening == opening -> SettingsRoute(category = SettingsCategory.Remotes)
    link != null -> rexSettingsRoute(settingsLinkPath(link))
    else -> SettingsRoute()
}

/**
 * What a page opens with besides its place: the key bar's layout the Keyboard page edits (null: the one this window
 * uses), the Add Remote dialog, a saved remote's menu (its id), the Switch action menu. The app opens every page
 * closed; a test draws them open.
 */
internal data class SettingsOpen(
    val keyBarLayout: KeyBarLayout? = null, val addingRemote: RemoteDraft? = null, val remoteMenu: String? = null,
    val railSwitchActionMenu: Boolean = false,
)

/** What the Add Remote dialog opens with: a label and an address. */
internal data class RemoteDraft(val label: String = "", val address: String = "")

/** What the open page starts with ([SettingsOpen]). */
internal val LocalSettingsOpen = staticCompositionLocalOf { SettingsOpen() }

/**
 * The settings, as a modal over the screen ([SettingsPanel]), opened at [start]. Back goes up one level; the close
 * button, a tap beside the sheet on the unfolded screen and Back at the top close it ([onClose]). A new
 * [startGeneration] while they are open goes to [start] again, as a second link does.
 */
@Composable
internal fun SettingsSheet(app: AppController, onClose: () -> Unit, start: SettingsRoute = SettingsRoute(), startGeneration: Int = 0) {
    val context = LocalContext.current.applicationContext
    SettingsSheet(remember(app) { AppSettingsHost(app, context) }, onClose, start, startGeneration)
}

@Composable
internal fun SettingsSheet(host: SettingsHost, onClose: () -> Unit, start: SettingsRoute = SettingsRoute(), startGeneration: Int = 0) {
    OverlayHost(onDismissRequest = onClose) { SettingsPanel(host, onClose, start, startGeneration) }
}

/**
 * The settings themselves, opened at [start]. On the unfolded screen the categories are beside
 * the one that is open; on the folded screen and a phone the categories come first and a category
 * takes their place. The pages under a category ([SettingsLevel]) open under it.
 *
 * Where they are is the [session]'s (#918): one page is composed for both layouts and moved between them, so folding
 * or unfolding the screen keeps everything on it. A [startGeneration] other than the session's goes to [start]: a
 * `rex://settings/…` link that comes while the settings are open, the same link again too. While a dialog or a menu
 * is open over the settings the link waits for it to close: going at once would take away the page it was opened
 * from, and what was being written in it.
 *
 * Hardware Escape steps down one layer at a time (H9): a dialog over the settings closes itself first (in the app it
 * is a window of its own, which the key reaches first); then the search's words are cleared, a page goes back to its
 * category, the folded screen's category to the categories, and the settings close.
 */
@Composable
internal fun SettingsPanel(
    host: SettingsHost, onClose: () -> Unit, start: SettingsRoute = SettingsRoute(), startGeneration: Int = 0,
    session: SettingsSession = rememberSettingsSession(start, startGeneration),
) {
    // The dialogs and menus open over the settings, opened by their pages ([OverlayHost]).
    val overlays = remember { OverlayCount() }
    LaunchedEffect(session, startGeneration) {
        if (session.generation == startGeneration) return@LaunchedEffect
        snapshotFlow { overlays.open }.first { it == 0 }
        session.generation = startGeneration
        session.go(start)
    }
    // The licenses the list shows: a page, its parent and Back's label are found among them.
    val catalog = host.licenses
    val scrollStates = rememberSaveableStateHolder()

    val window = LocalConfiguration.current
    val expanded = !isCompact(window.screenWidthDp.toFloat(), window.screenHeightDp.toFloat())
    // Unfolded, a category is always shown; folding the screen goes on showing it rather than the categories.
    val category = session.category ?: SettingsCategory.Appearance.takeIf { expanded || session.wasExpanded }
    SideEffect {
        if (!expanded && category != null) session.keep(category)
        session.wasExpanded = expanded
    }
    val shown = category ?: SettingsCategory.Appearance
    val licensed = session.license?.takeIf { session.level == SettingsLevel.License }?.let { findLicense(it, catalog) }
    val remote = session.remoteId?.let { id -> host.saved.firstOrNull { it.id == id } }
    // A license that is no longer listed falls back to the list, and a saved remote that is gone to the remotes.
    val page = when (val level = session.level) {
        SettingsLevel.License -> if (licensed != null) level else SettingsLevel.Licenses
        SettingsLevel.RemoteDetails -> level.takeIf { remote != null }
        else -> level
    }
    val home = !expanded && category == null && page == null
    val back: (() -> Unit)? = when {
        // A license page goes back to the page that listed it: the Go modules, or all licenses.
        page == SettingsLevel.License -> ({ session.upFromLicense(licenseParent(licensed!!.id, catalog)?.id) })
        page != null -> session::toCategory
        !expanded && category != null -> session::toCategories
        else -> null
    }
    val title = when {
        licensed != null -> licensed.name
        page == SettingsLevel.RemoteDetails -> remoteName(remote!!)
        page != null -> page.title
        else -> shown.title
    }
    // On the unfolded screen a page under a category names the page Back returns to.
    val above = when {
        licensed != null -> licenseParent(licensed.id, catalog)?.name ?: SettingsLevel.Licenses.title
        page != null -> page.category.title
        else -> null
    }
    val context = LocalContext.current
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val status = rememberUpdateStatus()
    val installed = rememberInstalledCode()
    val nav = NavState(
        selected = shown.takeIf { expanded }, about = aboutSummary(version, status.available(installed)),
        dot = status.unseen(installed), onSelect = session::select,
    )
    val searching = expanded || home
    val hits = if (searching && session.query.isNotBlank()) searchSettings(session.query, host.settings, host.saved, host.tailnetState) else null
    val root = remember { RootFocus() }
    // A dialog the tests draw over the same window ([LocalOverlayLayer]) keeps Escape for itself, as its own window does.
    val layered = LocalOverlayLayer.current != null
    val escapes = escapeSteps(root, overlaid = { layered && overlays.open > 0 }) {
        if (searching && session.query.isNotEmpty()) session.query = "" else if (back != null) back() else onClose()
    }
    val open = OpenPage(
        title, above, back, shown, page, licensed, remote.takeIf { page == SettingsLevel.RemoteDetails },
        key = licensed?.let { "License:${it.id}" } ?: remote?.takeIf { page == SettingsLevel.RemoteDetails }?.let { "RemoteDetails:${it.id}" }
            ?: page?.name ?: shown.name,
    )
    // One page for both layouts, moved between them: everything it remembers stays as the screen folds (H1).
    val detail = remember(session, scrollStates) {
        movableContentOf { h: SettingsHost, wide: Boolean, at: OpenPage -> SettingsDetail(h, session, scrollStates, wide, at) }
    }
    BackHandler(enabled = back != null) { back?.invoke() }
    CompositionLocalProvider(
        LocalSettingsOpen provides start.open, LocalShownSetting provides session.shown, LocalSettingsSession provides session,
        LocalOverlayCount provides overlays,
    ) {
        SettingsLayout(
            onClose, nav, expanded, home, title, back, scrollStates, escapes,
            searchField = { SettingsSearchField(session, Modifier.fillMaxWidth()) },
            results = hits?.let { found -> { SettingsSearchResults(found, onPick = { session.go(it.route) }) } },
        ) { detail(host, expanded, open) }
    }
}

/**
 * The focus the settings hold so that hardware keys reach them when nothing inside has it, as when they open. A row
 * that has the focus and leaves with its page gives it back here. It is never a stop of its own: once something
 * inside has the focus, moving the focus passes it by.
 */
@Stable
private class RootFocus {
    val requester = FocusRequester()
    /** Whether something inside the settings has the focus, not the settings themselves. */
    var inside = false
}

/**
 * Hardware Escape over the settings ([step]): one step as the key comes up, none while it is held (Compose passes on
 * no release whose press it did not see). The settings hold the key's focus ([root]) when nothing in them has it, so
 * the key reaches them; Escape is theirs alone while nothing is [overlaid], and the window, which would close the
 * settings at once on a release whose press it saw, never sees the press.
 */
@Composable
private fun escapeSteps(root: RootFocus, overlaid: () -> Boolean, step: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(root) { if (!focused) root.requester.requestFocus() }
    return Modifier.onPreviewKeyEvent { event ->
        if (event.key != Key.Escape || overlaid()) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyUp) step()
        true
    }.onFocusChanged {
        focused = it.hasFocus
        root.inside = it.hasFocus && !it.isFocused
    }.focusProperties { canFocus = !root.inside }.focusRequester(root.requester).focusTarget()
}

/**
 * How a settings page that does not scroll itself is scrolled, for what lies on it and has to scroll it: a key of the
 * Keyboard page held near the top or the bottom of the page's [view] (#392). Its [state] is how far it is scrolled.
 */
@Stable
internal class PageScroll(val state: ScrollState) {
    /** The page's view, what it shows of what it scrolls, as it was last placed. */
    var view: LayoutCoordinates? = null
}

/** The scroll of the page this lies on; null where none is offered, and nothing scrolls it then. */
internal val LocalPageScroll = staticCompositionLocalOf<PageScroll?> { null }

/** A page's scroll, kept as [rememberScrollState] keeps it. */
@Composable
internal fun rememberPageScroll(): PageScroll {
    val state = rememberScrollState()
    return remember(state) { PageScroll(state) }
}

/** Scrolls what is inside as a settings page does, and keeps where the page's view is for [scroll]. */
internal fun Modifier.pageScroll(scroll: PageScroll): Modifier = onGloballyPositioned { scroll.view = it }.verticalScroll(scroll.state)

/**
 * The settings around the open page: on the unfolded screen the sheet with its header, the search and the categories,
 * and the page beside them; on a folded screen the search over the categories, or the page with its header. The
 * search's [results] take the categories' place while there are words to search for. [keys] is what the settings do
 * with hardware keys. [page] draws the open page, the same one in both layouts ([SettingsPanel]).
 */
@Composable
private fun SettingsLayout(
    onClose: () -> Unit, nav: NavState, expanded: Boolean, home: Boolean, title: String, back: (() -> Unit)?,
    scrollStates: SaveableStateHolder, keys: Modifier, searchField: @Composable () -> Unit, results: (@Composable () -> Unit)?,
    page: @Composable () -> Unit,
) {
    val sizes = VeloTheme.sizes
    val space = VeloTheme.space

    // The page's saying is provided here, so the page and the line beside its scroll read one holder, however the
    // page is composed (#220 review).
    CompositionLocalProvider(LocalPageSaying provides remember { PageSaying() }) {
    Box(keys.fillMaxSize().testTag("screen-settings")) {
        if (expanded) SettingsPanelSurface(
            Modifier.align(Alignment.Center).padding(space.s8).widthIn(max = sizes.sheetWidth).fillMaxSize().testTag("settings-sheet"),
        ) {
            Column(Modifier.fillMaxSize()) {
                SheetHeader(onClose)
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    scrollStates.SaveableStateProvider("categories") {
                        Box(
                            Modifier.testTag("settings-nav-column").width(sizes.sheetList + sizes.edge).fillMaxHeight()
                                .background(VeloTheme.colors.sidebar.surface).drawEndLine(VeloTheme.surface.divider),
                        ) {
                            Column(Modifier.width(sizes.sheetList).verticalScroll(rememberScrollState())) {
                                Box(Modifier.padding(start = space.s8, end = space.s8, top = space.s8)) { searchField() }
                                if (results != null) Box(Modifier.padding(space.s8)) { results() }
                                else CategoryList(nav, chevrons = false, Modifier.fillMaxWidth())
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) { page() }
                }
            }
        } else SettingsPanelSurface(Modifier.fillMaxSize(), fullScreen = true) {
            Column(Modifier.fillMaxSize()) {
                if (home) HomeHeader(onClose) else PageHeader(title, back ?: {}, onClose)
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (home) scrollStates.SaveableStateProvider("categories") {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Column(Modifier.testTag("settings-detail").padding(start = space.s16, end = space.s16, top = space.s8)) {
                                Box(Modifier.padding(bottom = space.s12)) { searchField() }
                                if (results != null) results() else CategoryList(nav, chevrons = true, Modifier.fillMaxWidth())
                            }
                        }
                    } else page()
                }
            }
        }
    }
    }
}

/** A line along the end of what this draws: the border between the categories and the page. */
private fun Modifier.drawEndLine(color: Color) = drawBehind {
    val x = if (layoutDirection == LayoutDirection.Ltr) size.width - density / 2 else density / 2
    drawLine(color, Offset(x, 0f), Offset(x, size.height), density)
}

/** A line along the bottom of what this draws: the border under a header. */
private fun Modifier.drawBottomLine(color: Color) = drawBehind {
    drawLine(color, Offset(0f, size.height - density / 2), Offset(size.width, size.height - density / 2), density)
}

/**
 * The open page as [SettingsPanel] found it: its header ([title], the page Back returns to ([above]) and Back), its
 * [category] and the [level] under it, the license or saved [remote] it shows, and the [key] its place is kept by.
 */
private class OpenPage(
    val title: String, val above: String?, val back: (() -> Unit)?, val category: SettingsCategory, val level: SettingsLevel?,
    val licensed: LicenseComponent?, val remote: Remote?, val key: String,
)

/**
 * The open [page], composed once for both layouts: [expanded] only changes its modifiers and whether its title is
 * drawn on it, never where its content is called, so nothing it remembers starts again as the screen folds. Each page
 * keeps its own place ([scrollStates]); each license page keeps its own place in its text.
 */
@Composable
private fun SettingsDetail(host: SettingsHost, session: SettingsSession, scrollStates: SaveableStateHolder, expanded: Boolean, page: OpenPage) {
    val space = VeloTheme.space
    val modifier = if (expanded) Modifier.fillMaxSize().padding(horizontal = space.s24)
    else Modifier.testTag("settings-detail").padding(start = space.s16, end = space.s16, top = space.s4)
    val top: @Composable () -> Unit = { if (expanded) PageTitle(page.title, page.above, page.back) }
    scrollStates.SaveableStateProvider(page.key) {
        // The pages that scroll themselves take the modifier untagged; the tag travels with it for both widths (#220).
        if (page.level == SettingsLevel.Font) TerminalFontSettings(host, modifier.testTag("settings-detail"), top)
        else if (page.licensed != null) LicenseDetail(page.licensed, open = session::openLicense, modifier = modifier.testTag("settings-detail"), host = host, top = top)
        else ScrollPage(expanded, modifier) {
            top()
            PageContent(host, session, page)
        }
    }
}

/**
 * A page that does not scroll itself, scrolled. Its spoken line is composed beside the scroll and not inside it:
 * Compose sends a node's coming through its parent, and a parent inside the scroll is no live region (#220).
 */
@Composable
private fun ScrollPage(expanded: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val scroll = rememberPageScroll()
    PageTopEffect { scroll.state.scrollTo(0) }
    Box(if (expanded) modifier else Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().then(if (expanded) Modifier.testTag("settings-detail") else Modifier).pageScroll(scroll)) {
            Column(if (expanded) Modifier else modifier) { CompositionLocalProvider(LocalPageScroll provides scroll) { content() } }
        }
        PageSayingLine()
    }
}

/**
 * What the [page] shows. A page under a category that has no layout of its own yet shows the page that holds its
 * rows, which reads where it is from the [LocalSettingsSession]: Workspace and Appearance's Highlight color and Cursor
 * are Appearance's ([AppearanceSettings]), the key bar, macros, key feel and tap gestures the Keyboard page's, Alert
 * types the Notifications page's. A saved remote's details are the host's ([SettingsHost.RemoteDetails]).
 */
@Composable
private fun PageContent(host: SettingsHost, session: SettingsSession, page: OpenPage) {
    when (page.level) {
        SettingsLevel.Device -> DeviceSettings(host)
        SettingsLevel.Updates -> AppUpdateSettings(host)
        SettingsLevel.SshKey -> SshKeySettings(host.sshSecrets, host.io)
        SettingsLevel.Licenses, SettingsLevel.License -> OpenSourceLicenseList(host.licenses, open = session::openLicense)
        SettingsLevel.KeyBar, SettingsLevel.Macros, SettingsLevel.KeyFeel, SettingsLevel.TapGestures -> KeyboardSettings(host.settings, host.typingSounds)
        SettingsLevel.AlertTypes -> NotificationSettings(host)
        SettingsLevel.RemoteDetails -> host.RemoteDetails(page.remote!!, onDismiss = page.back!!)
        SettingsLevel.Highlight, SettingsLevel.Cursor, SettingsLevel.Font, null -> when (page.category) {
            SettingsCategory.Appearance, SettingsCategory.Workspace ->
                AppearanceSettings(host, openFont = { session.openLevel(SettingsLevel.Font) })
            SettingsCategory.Keyboard -> KeyboardSettings(host.settings, host.typingSounds)
            SettingsCategory.Notifications -> NotificationSettings(host)
            SettingsCategory.Remotes -> RemoteSettings(host, openDevice = { session.openLevel(SettingsLevel.Device) },
                openSshKey = { session.openLevel(SettingsLevel.SshKey) })
            SettingsCategory.About -> AboutSettings(host, openUpdates = { session.openLevel(SettingsLevel.Updates) },
                openLicenses = { session.openLevel(SettingsLevel.Licenses) })
        }
    }
}

/** The title of the open page beside the categories; a page under a category has a row back to [above] over it. */
@Composable
private fun PageTitle(title: String, above: String?, back: (() -> Unit)?) {
    val c = VeloTheme.surface
    if (above != null && back != null) {
        Row(
            Modifier.padding(top = VeloTheme.space.s8).offset(x = -VeloTheme.space.s10).testTag("settings-back")
                .heightIn(min = VeloTheme.sizes.controlHeight.coerceAtLeast(MinKey)).clip(Capsule)
                .clickable(role = Role.Button, onClickLabel = "Back", onClick = back)
                .padding(start = VeloTheme.space.s2, end = VeloTheme.space.s10),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s2),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, Modifier.size(VeloTheme.space.s20), tint = c.accent)
            Text(above, style = VeloTheme.type.value, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Text(
        title,
        Modifier.fillMaxWidth().testTag("settings-page-title")
            .padding(top = if (above != null) 0.dp else VeloTheme.space.s16, bottom = VeloTheme.medium(if (above != null) 6.dp else 2.dp))
            // A long name (a Go module's path) wraps and takes its lines' height.
            .lineBoxOrTaller(VeloTheme.type.pageTitle).semantics { heading() },
        style = VeloTheme.type.pageTitle, color = c.text,
    )
}

/** The top of the unfolded sheet: "Settings" and the close button. */
@Composable
private fun SheetHeader(onClose: () -> Unit) {
    val c = VeloTheme.surface
    Row(
        Modifier.testTag("settings-header").fillMaxWidth().height(VeloTheme.medium(64.dp) + VeloTheme.sizes.edge).drawBottomLine(c.divider)
            .padding(start = VeloTheme.space.s20, end = VeloTheme.space.s10, bottom = VeloTheme.sizes.edge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Settings", Modifier.weight(1f).testTag("settings-sheet-title").semantics { heading() },
            style = VeloTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CloseButton(onClose, Modifier.testTag("settings-close"), contentDescription = "Close Settings", small = true)
    }
}

/** The top of the categories on the folded screen: the screen's title and the close button. */
@Composable
private fun HomeHeader(onClose: () -> Unit) {
    Row(
        Modifier.testTag("settings-header").fillMaxWidth().height(VeloTheme.medium(72.dp))
            .padding(start = VeloTheme.space.s20, end = VeloTheme.space.s10, top = VeloTheme.space.s8, bottom = VeloTheme.space.s8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8),
    ) {
        Text("Settings", Modifier.weight(1f).testTag("settings-page-title").semantics { heading() },
            style = VeloTheme.type.screenTitle, color = VeloTheme.surface.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CloseButton(onClose, Modifier.testTag("settings-close"), contentDescription = "Close Settings")
    }
}

/** The top of a page on the folded screen: Back, the page's title and the close button. */
@Composable
private fun PageHeader(title: String, back: () -> Unit, onClose: () -> Unit) {
    val c = VeloTheme.surface
    Row(
        Modifier.testTag("settings-header").fillMaxWidth().height(VeloTheme.medium(64.dp)).drawBottomLine(c.divider)
            .padding(start = VeloTheme.space.s4, end = VeloTheme.space.s10, top = VeloTheme.space.s8, bottom = VeloTheme.space.s8 + VeloTheme.sizes.edge),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s4),
    ) {
        Box(
            Modifier.testTag("settings-back").size(VeloTheme.sizes.control).clip(Capsule).clickable(role = Role.Button, onClick = back),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Back", Modifier.size(VeloTheme.medium(22.dp)), tint = c.text) }
        Text(title, Modifier.weight(1f).testTag("settings-page-title").semantics { heading() },
            style = VeloTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CloseButton(onClose, Modifier.testTag("settings-close"), contentDescription = "Close Settings", small = true)
    }
}

/** What the categories show: the [selected] one (beside its page), About's line and its update [dot]. */
private class NavState(val selected: SettingsCategory?, val about: String, val dot: Boolean, val onSelect: (SettingsCategory) -> Unit)

/**
 * The categories. On the folded screen ([chevrons]) each is a bordered card with what it holds
 * under its name and a chevron; beside the page on the unfolded screen, a one-line row whose pill marks
 * the open one with the selected edge and a bar of the accent at its start: the pill's fill alone is 1.1 against the
 * sidebar, and the bar is 6.4 against the pill's fill, the sheet's selected `#1D1E23` (SC 1.4.11, G3). About has the
 * update dot while a release has not been seen (canvas SetNav block); the folded card's summary says the release, so
 * the dot speaks only beside the page, where no summary shows (#979).
 */
@Composable
private fun CategoryList(nav: NavState, chevrons: Boolean, modifier: Modifier) {
    val c = VeloTheme.surface
    val sizes = VeloTheme.sizes
    val type = VeloTheme.type
    // No description: the rows are the stops, and a container's own words had no place in a screen reader's order (#235).
    Column(
        modifier.testTag("settings-nav")
            .then(if (chevrons) Modifier else Modifier.padding(VeloTheme.space.s8)),
        verticalArrangement = Arrangement.spacedBy(if (chevrons) VeloTheme.space.s8 else VeloTheme.space.s4),
    ) {
        for (category in SettingsCategory.entries) {
            val id = category.id
            val selected = category == nav.selected
            val shape = rounded(if (chevrons) VeloTheme.radii.card else VeloTheme.radii.nav)
            Row(
                Modifier.testTag("settings-nav-$id").fillMaxWidth()
                    .heightIn(min = if (chevrons) sizes.row + sizes.edge * 2 else sizes.row)
                    .then(if (selected && !chevrons) Modifier.selectedBar(c.accent) else Modifier).clip(shape)
                    .then(if (chevrons) Modifier.border(sizes.edge, c.divider, shape) else Modifier.background(if (selected) c.selected else Color.Transparent))
                    .then(if (selected && !chevrons) Modifier.border(hairline(), c.selectedEdge, shape) else Modifier)
                    .selectable(selected, role = Role.Tab) { nav.onSelect(category) }
                    .padding(horizontal = VeloTheme.space.s12 + if (chevrons) sizes.edge else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s14),
            ) {
                CategoryIcon(painterResource(category.icon), category.tint, Modifier.testTag("settings-nav-$id-icon"))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.hairline)) {
                    Text(category.title, Modifier.fillMaxWidth().testTag("settings-nav-$id-label"), style = type.body,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (chevrons) Text(if (category == SettingsCategory.About) nav.about else category.summary,
                        Modifier.fillMaxWidth().testTag("settings-nav-$id-summary"), style = type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (category == SettingsCategory.About && nav.dot) Box(
                    Modifier.testTag("settings-nav-about-update-dot").size(sizes.dot).clip(Capsule).background(c.accent)
                        // The folded card's summary says the release (#167, #979); beside the page, where no summary
                        // shows, the dot says it.
                        .semantics { if (!chevrons) contentDescription = "Update available" },
                )
                if (chevrons) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(VeloTheme.space.s16), tint = c.secondary)
            }
        }
    }
}

/** The width of the bar that marks the open category beside its page, and how far it sits in from the pill's start. */
internal val SelectedBarWidth = 3.dp
internal val SelectedBarInset = 6.dp

/** The bar at the start of the open category's pill, half its height, over what the row draws and not clipped by the pill. */
private fun Modifier.selectedBar(color: Color) = drawWithContent {
    drawContent()
    val width = SelectedBarWidth.toPx()
    val inset = SelectedBarInset.toPx()
    val height = size.height / 2
    val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset - width
    drawRoundRect(color, Offset(x, (size.height - height) / 2), Size(width, height), CornerRadius(width / 2))
}


/** A switch with its label: the whole row takes the tap, so the switch is found by what it says. */
@Composable internal fun Toggle(t: String, v: Boolean, on: (Boolean) -> Unit) = Toggle(t, v, true, on)

@Composable internal fun Toggle(t: String, v: Boolean, enabled: Boolean, on: (Boolean) -> Unit) {
    val sizes = VeloTheme.sizes
    Row(
        Modifier.fillMaxWidth().heightIn(min = sizes.row)
            .toggleable(v, enabled = enabled, role = Role.Switch, onValueChange = on)
            .padding(vertical = sizes.cellInset),
        horizontalArrangement = Arrangement.spacedBy(sizes.rowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(t, modifier = Modifier.weight(1f), color = if (enabled) VeloTheme.surface.text else VeloTheme.surface.disabled)
        VeloSwitch(v, Modifier.alpha(if (enabled) 1f else .38f))
    }
}

/** What the line under the Tailscale switch says while Android holds the node back: the search finds the node by it too. */
internal const val TailnetPausedLine = "Paused while Velo is in the background."

/** The line under the Tailscale switch: what the node is doing, and why when it cannot. */
fun tailnetStatusLine(state: TailnetState, paused: Boolean): String = when {
    state == TailnetState.Off -> NodeOffExplanation
    paused -> TailnetPausedLine
    state == TailnetState.Starting -> "Starting…"
    state is TailnetState.NeedsLogin -> "Needs login"
    state == TailnetState.LoggedOut -> "Logged out of Tailscale"
    state is TailnetState.LockedOut -> TailnetLockedOutSummary
    state is TailnetState.Running -> "Connected as ${state.name}"
    state is TailnetState.Error -> "Error: ${state.message}"
    else -> ""
}

/** The two things on the Tailscale node that cut every remote's connection at once, so they ask first. */
enum class TailnetAction { LogOut, Rename }

/** What the dialog of a [TailnetAction] says: its title, the line that names the cost, and the confirming button. */
data class TailnetQuestion(val title: String, val text: String, val confirm: String, val destructive: Boolean)

/** The question asked before [action]; [name] is the new node name a rename asks about, and unused by a log out. */
fun tailnetQuestion(action: TailnetAction, name: String): TailnetQuestion = when (action) {
    TailnetAction.LogOut -> TailnetQuestion(
        "Log out of Tailscale?", "Every remote disconnects. Logging in again opens the browser.", "Log out", destructive = true)
    TailnetAction.Rename -> TailnetQuestion(
        "Rename this node to $name?", "The node restarts and every remote reconnects.", "Rename", destructive = false)
}

/** Whether renaming the node to [name] is worth a question: a blank name or the current one changes nothing. */
fun renameAsksFirst(name: String, current: String): Boolean = name.isNotBlank() && name != current

