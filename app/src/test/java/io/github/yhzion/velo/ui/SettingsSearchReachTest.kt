package io.github.yhzion.velo.ui

import android.os.PowerManager
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.SettingsCategory.About
import io.github.yhzion.velo.ui.SettingsCategory.Keyboard
import io.github.yhzion.velo.ui.SettingsCategory.Notifications
import io.github.yhzion.velo.ui.SettingsCategory.Remotes
import io.github.yhzion.velo.ui.SettingsCategory.Terminal
import io.github.yhzion.velo.ui.SettingsCategory.Workspace
import io.github.yhzion.velo.ui.SettingsLevel.AlertTypes
import io.github.yhzion.velo.ui.SettingsLevel.Cursor
import io.github.yhzion.velo.ui.SettingsLevel.Device
import io.github.yhzion.velo.ui.SettingsLevel.Font
import io.github.yhzion.velo.ui.SettingsLevel.KeyBar
import io.github.yhzion.velo.ui.SettingsLevel.KeyFeel
import io.github.yhzion.velo.ui.SettingsLevel.Licenses
import io.github.yhzion.velo.ui.SettingsLevel.Macros
import io.github.yhzion.velo.ui.SettingsLevel.RemoteDetails
import io.github.yhzion.velo.ui.SettingsLevel.SshKey
import io.github.yhzion.velo.ui.SettingsLevel.TapGestures
import io.github.yhzion.velo.ui.SettingsLevel.Updates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every setting the search finds reaches its row (#918). Three checks:
 * - Each catalog entry's find goes to the page and row this test names for it ([expected]), and that row is drawn
 *   there and takes the ask (it is brought into view and marked); a page found at its top is asked for its top.
 * - An entry held back by another setting goes to that setting's row instead.
 * - The walk reads the pages, not the catalog: every category top, every page under one and a saved remote's
 *   details, as drawn with the default settings. Every switch must be found first by what it says or writes and go to
 *   its own row, whether or not the catalog has that row. Every Text tagged `-label`, `-caption`, `-line`, `-hint`,
 *   `-note` or `-name` (a row's title, the line under it, a fixed hint, an action row's words) must be found first and
 *   go to the row it belongs to ([ownedBy], else its own tag), or, for a row that opens a page and a page's own line,
 *   to that page ([goesToPage]). A tagged text in none of these fails until a leaf places it, or lists it in
 *   [notSettings] with why it is no setting's words.
 * The walk does not read lines drawn only in another state (Split one row again, the full macro list's limit, a key
 * list that could not be read), a field's name or help (said by its description, tagged `-help`), dialogs or the
 * choices of a menu; the search's own tests name the ones that are settings' words.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w900dp-h894dp-420dpi")
class SettingsSearchReachTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val lab = Remote("r1", "Lab", "ssh://me@lab.example")
    private lateinit var session: SettingsSession
    private lateinit var fake: FakeSettingsHost
    private var node by mutableStateOf<TailnetState>(TailnetState.Off)

    /**
     * The fake's settings, with the node's state a test sets, and a saved remote's details drawn by the rows the app
     * draws there that need no connection: its links switch, New Tab with and the jump hosts and proxy.
     */
    private fun withDetails(fake: FakeSettingsHost) = object : SettingsHost by fake {
        override val tailnetState get() = node
        @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) {
            val context = LocalContext.current
            val store = remember { HostStore(context.getSharedPreferences("reach-details", 0)) }
            Column {
                OpenLinksSwitch(false) {}
                TabStartsEditor(store, remote)
                SshRouteRows(true, {}, SshRouteDraft(), {}, fake.saved, remote.url, "remote-details")
                // What the phone keeps for the login, as SshDetails draws it: the host key's row takes the ask.
                val hostKey = sshDetailRows("lab.example:22", "ssh-ed25519 SHA256:abc", null, false, 0L, { "" }).first()
                DetailRow(hostKey, remember { FocusRequester() }, takesFocus = false, onFocus = {}, forgetEnabled = true) {}
            }
        }
    }

    private fun show(prepare: FakeSettingsHost.() -> Unit = {}) {
        compose.setContent {
            val context = LocalContext.current
            fake = remember { FakeSettingsHost(context).apply { saved = listOf(lab) }.apply(prepare) }
            val host = remember { withDetails(fake) }
            session = rememberSettingsSession()
            SettingsShellFrame(host, fake, UnfoldedWidth, session)
        }
        compose.waitForIdle()
    }

    private fun find(words: String) = searchSettings(words, fake.settings, fake.saved, node)

    private fun route(category: SettingsCategory, level: SettingsLevel? = null, setting: String? = null) =
        SettingsRoute(category, level, setting = setting, remoteId = if (level == RemoteDetails) lab.id else null)

    private fun alertRoutes(kind: PaneAlertKind): List<Pair<String, SettingsRoute>> {
        val id = alertTagId(kind)
        val sound = "Activity sound, ${kind.label}" to route(Notifications, AlertTypes, "alert-$id-sound")
        return if (kind == PaneAlertKind.Terminal) listOf(kind.label to route(Notifications, AlertTypes, "alert-$id-notification"), sound)
        else listOf(
            kind.label to route(Notifications, AlertTypes, "alert-$id"),
            "Background notification, ${kind.label}" to route(Notifications, AlertTypes, "alert-$id-notification"),
            sound,
        )
    }

    /** Where each setting's find goes, by its name, while nothing it waits for holds it back. */
    private fun expected(): List<Pair<String, SettingsRoute>> = listOf(
        "Size" to route(Workspace, setting = "appearance-size"),
        "Color scheme" to route(Workspace, setting = "appearance-color-scheme"),
        "Tint with theme" to route(Workspace, setting = "appearance-tint-with-theme"),
        "Pane style" to route(Workspace, setting = "appearance-pane-style"),
        "Show colored icons" to route(Workspace, SettingsLevel.CustomizeTabs, setting = "appearance-icon-color"),
        "Shell icon color" to route(Workspace, SettingsLevel.CustomizeTabs, setting = "appearance-shell-theme"),
        FourFingerSetting to route(Workspace, SettingsLevel.CustomizeTabs, setting = FourFingerTag),
        "Font" to route(Terminal, Font),
        "Import font…" to route(Terminal, Font, "font-import-button"),
        "Text style" to route(Terminal, Font, "font-slot"),
        "Font size" to route(Terminal, setting = "appearance-font-size"),
        "Line height" to route(Terminal, setting = "appearance-line-height"),
        "Terminal palette" to route(Terminal, SettingsLevel.TerminalPalette),
        TEXT_CONTRAST to route(Terminal, setting = "appearance-text-contrast"),
        BOLD_BRIGHT to route(Terminal, setting = "appearance-bold-bright"),
        "Cursor" to route(Terminal, Cursor, "appearance-cursor-style"),
        "Cursor style" to route(Terminal, Cursor, "appearance-cursor-style"),
        "Force style" to route(Terminal, Cursor, "appearance-force-cursor-style"),
        "Thickness" to route(Terminal, Cursor, "appearance-cursor-thickness"),
        "Rounded corners" to route(Terminal, Cursor, "appearance-cursor-rounded"),
        "Smooth movement" to route(Terminal, Cursor, "appearance-cursor-smooth"),
        DEFAULT_FOLDER to route(Terminal, setting = "terminal-default-folder"),
        "Layout" to route(Workspace, setting = "workspace-overview"),
        "Show New Tab card" to route(Workspace, setting = "workspace-overview-new-tab-card"),
        "Show New Session chip" to route(Workspace, setting = "workspace-overview-new-session-chip"),
        "Rail position" to route(Workspace, setting = "workspace-rail-position"),
        "Switch action" to route(Workspace, setting = "workspace-rail-switch-action"),
        "Minimized windows" to route(Workspace, SettingsLevel.CustomizePanes, setting = "workspace-minimized"),
        "Session on last tab closed" to route(Workspace, SettingsLevel.CustomizeTabs, setting = "workspace-last-tab"),
        CONFIRM_CLOSE to route(Workspace, setting = "workspace-confirm-close"),
        "Undo Close lasts" to route(Workspace, setting = "workspace-undo-close"),
        "Balance splits after opening or closing" to route(Workspace, SettingsLevel.CustomizePanes, setting = "workspace-auto-balance"),
        "Keep screen on while using Velo" to route(About, setting = "workspace-keep-screen-on"),
        "Key bar" to route(Keyboard, KeyBar, "keyboard-layout"),
        "Layout" to route(Keyboard, KeyBar, "keyboard-layout"),
        "Joystick" to route(Keyboard, KeyBar, "keyboard-joystick-delay"),
        "Repeat delay" to route(Keyboard, KeyBar, "keyboard-joystick-delay"),
        "Up and Down" to route(Keyboard, KeyBar, "keyboard-joystick-vertical"),
        "Left and Right" to route(Keyboard, KeyBar, "keyboard-joystick-horizontal"),
        "Draw keys on their own surface" to route(Keyboard, KeyBar, "keyboard-bar-surface"),
        SplitAgainLabel to route(Keyboard, KeyBar, SplitAgainRow),
        "Macros" to route(Keyboard, Macros),
        "Create macro…" to route(Keyboard, Macros, "keyboard-create-macro-row"),
        "Open keyboard when a session connects" to route(Keyboard, setting = "keyboard-keep-open"),
        "Open keyboard from its button only" to route(Keyboard, setting = "keyboard-button-only"),
        FullScreenKeyboardSetting to route(Keyboard, setting = FullScreenKeyboardTag),
        "Key feel & sounds" to route(Keyboard, KeyFeel),
        "Key feel" to route(Keyboard, KeyFeel, "keyboard-feel"),
        "Haptic feedback" to route(Keyboard, KeyFeel, "keyboard-haptics"),
        "Key sounds" to route(Keyboard, KeyFeel, "keyboard-key-sounds"),
        "Volume" to route(Keyboard, KeyFeel, "keyboard-volume"),
        "Tap gestures" to route(Keyboard, TapGestures, "keyboard-tap-gestures"),
        "Double tap" to route(Keyboard, TapGestures, "keyboard-double-tap"),
        "Triple tap" to route(Keyboard, TapGestures, "keyboard-triple-tap"),
        "Show background notifications" to route(Notifications, setting = "notifications-background"),
        "Play activity sounds" to route(Notifications, setting = "notifications-sounds"),
        "Activity sound volume" to route(Notifications, setting = "notifications-volume"),
        "Alert types" to route(Notifications, AlertTypes),
        *PaneAlertKind.entries.flatMap(::alertRoutes).toTypedArray(),
        "Stay connected in the background" to route(Notifications, setting = "notifications-stay-connected"),
        "Battery" to route(Notifications, setting = "notifications-battery-row"),
        "Tailscale" to route(Remotes, Device),
        "Connect through Velo's own Tailscale node" to route(Remotes, Device, "tailscale-node"),
        "Control server" to route(Remotes, Device, CONTROL_SERVER),
        "Send logs to Tailscale" to route(Remotes, Device, "tailscale-send-logs"),
        "Log out" to route(Remotes, Device, "tailscale-log-out"),
        "Node name" to route(Remotes, Device, "tailscale-name"),
        "Sidebar icon" to route(Remotes, Device, "tailscale-icon"),
        SSH_KEY_ROW to route(Remotes, SshKey),
        KeyPageAction.Import.label to route(Remotes, SshKey, "ssh-import-key"),
        KeyPageAction.Replace.label to route(Remotes, SshKey, "ssh-replace-key"),
        AddRemoteCommand to route(Remotes, setting = "remotes-add-remote-row"),
        RESTORE_FORWARD to route(Remotes, setting = REMOTES_SAVED),
        REMOTE_PROGRAM_COPY to route(Remotes, setting = "remotes-program-copy"),
        REMOTE_PROGRAM_SOUND to route(Remotes, setting = "remotes-program-sound"),
        REMOTE_PROGRAM_MICROPHONE to route(Remotes, setting = "remotes-program-microphone"),
        REMOTE_OPEN_LINKS to route(Remotes, RemoteDetails, "remote-details-open-links"),
        TAB_STARTS_TITLE to route(Remotes, RemoteDetails, "remote-details-tab-starts"),
        "Proxy" to route(Remotes, RemoteDetails, "remote-details-advanced"),
        "Jump hosts" to route(Remotes, RemoteDetails, "remote-details-advanced"),
        "Add jump host" to route(Remotes, RemoteDetails, "remote-details-advanced"),
        "Host key" to route(Remotes, RemoteDetails, "remote-details-host-key"),
        "Updates" to route(About, Updates),
        "Check for updates automatically" to route(About, Updates, "updates-auto-check"),
        "Notify me about updates" to route(About, Updates, "updates-notify"),
        "Channel" to route(About, Updates, "updates-channel"),
        "Open source licenses" to route(About, Licenses),
        "Source code on GitHub" to route(About, setting = "about-source"),
        "Copy version info" to route(About, setting = "about-copy-version"),
        "Copy debug info" to route(About, setting = "about-copy-debug"),
    )

    /**
     * Goes where [hit] goes and returns what is wrong: the row it names never took the ask, or the page was not asked
     * for its top, or kept the ask.
     */
    private fun reach(hit: SettingsHit): String? {
        var topAsked: Any? = null
        compose.runOnIdle {
            session.go(hit.route)
            topAsked = session.top
        }
        compose.waitForIdle()
        val asked = session.shown.tag
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return when {
            hit.route.setting != null && asked != hit.route.setting -> "${hit.title}: asked for $asked"
            session.shown.tag != null -> "${hit.title}: no row ${session.shown.tag} on ${hit.route}"
            hit.route.setting == null && topAsked == null -> "${hit.title}: the page was not asked for its top"
            hit.route.setting == null && session.top != null -> "${hit.title}: the page kept its ask for its top"
            else -> null
        }
    }

    /** Every setting is named here, and its find goes to the page and row named for it, which takes the ask. */
    @Test fun everyFindGoesToThePageAndRowNamedForItAndThatRowIsThere() {
        show {
            settings.saveRailPosition(RailPosition.Dynamic)
            settings.saveTapGestures(true)
            settings.saveActivitySounds(true)
            settings.saveStayConnected(true)
            // Two rows of the person's own: the two rows' editor has Split one row again.
            settings.saveKeyBarGrid("A,B;C,")
            // A control server of the person's own: the Control server row is on the page.
            settings.tailnetControl.select("https://hs.example")
            // Logged in to it: Log out is on the page.
            settings.tailnetControl.signedIn()
            // Background running already allowed: the battery row says so rather than asking (BackgroundSettings).
            shadowOf(context.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(context.packageName, true)
        }
        val expected = expected()
        assertEquals(103, expected.size)
        assertEquals(listOf("Customize tabs", "Customize panes"), SettingsNavigationEntries.map { it.title })
        assertEquals(listOf(17, 15, 21, 20, 21, 9), SettingsCategory.entries.map { category ->
            SettingsCatalog.count { it.category == category }
        })
        assertEquals(SettingsCatalog.map { it.title }.sorted(), expected.map { it.first }.sorted())
        val wrong = mutableListOf<String>()
        for ((title, there) in expected) {
            val hit = find(title).firstOrNull { it.title == title && it.route == there }
            if (hit == null) { wrong += "$title: no find to $there"; continue }
            if (hit.hint != null || hit.route != there) wrong += "$title: ${hit.route} (${hit.hint}), not $there"
            else reach(hit)?.let(wrong::add)
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** Each forwarded port has its restore switch under its remote (#1421): the find goes to the group they are in, by what the switch is for too. */
    @Test fun theRestoreSwitchIsFoundByWhatItIsFor() {
        show()
        for (words in listOf("restore automatically", "port forward", "포트 포워딩"))
            assertEquals(words, route(Remotes, setting = REMOTES_SAVED), find(words).first().route)
    }

    /** A row that waits for another setting: its find names that setting, goes to its row, and that row takes the ask. */
    @Test fun aFindThatWaitsForAnotherSettingGoesToThatSettingsRow() {
        show {
            settings.saveRailPosition(RailPosition.Right)
            settings.saveTapGestures(false)
            settings.saveActivitySounds(false)
            settings.saveStayConnected(false)
        }
        val waiting = mapOf(
            "Switch action" to route(Workspace, setting = "workspace-rail-position"),
            SplitAgainLabel to route(Keyboard, KeyBar, "keyboard-layout"),
            "Double tap" to route(Keyboard, TapGestures, "keyboard-tap-gestures"),
            "Triple tap" to route(Keyboard, TapGestures, "keyboard-tap-gestures"),
            "Activity sound volume" to route(Notifications, setting = "notifications-sounds"),
            "Battery" to route(Notifications, setting = "notifications-stay-connected"),
            "Control server" to route(Remotes, Device, CONTROL_SERVER),
            "Log out" to route(Remotes, Device, "tailscale-node"),
        )
        assertEquals(waiting.keys, SettingsCatalog.filter { it.needs(fake.settings, node) != null }.map { it.title }.toSet())
        val wrong = mutableListOf<String>()
        for ((title, there) in waiting) {
            val hit = find(title).first { it.title == title }
            if (hit.hint == null || hit.route != there) wrong += "$title: ${hit.route} (${hit.hint}), not $there"
            else reach(hit)?.let(wrong::add)
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** The pages there are: each category's top, each page under one, and a saved remote's details. */
    private val pages = SettingsCategory.entries.map { SettingsRoute(it) } +
        SettingsLevel.entries.filter { it != SettingsLevel.License && it != RemoteDetails }.map { SettingsRoute(it.category, it) } +
        route(Remotes, RemoteDetails)

    private fun SemanticsNode.tag() = config.getOrNull(SemanticsProperties.TestTag)
    private fun SemanticsNode.texts() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    /** The parts of a row the walk reads, by the end of their test tag: a label, the line under it, a line, hint or note, a name. */
    private val rowText = Regex("-(label|caption|line|hint|note|name)$")

    /** Tagged texts on the pages that are no setting's words, and why: the walk skips these by tag and nothing else. */
    private val notSettings = mapOf(
        "font-sample-caption" to "the chosen font and its size",
        "updates-installed-label" to "the installed version",
        "keyboard-try-hint" to "what the Try your key feel bar says as keys are pressed",
        "remotes-saved-note" to "how the saved remotes' Latest Stable is read",
        "about-app-name" to "the app's name over its version",
        "tailscale-advanced-label" to "a row that shows the control server's field, found as Control server",
        "remote-details-advanced-label" to "a row that shows the jump hosts and proxy, found as those",
        "notifications-permission-note" to "a status: what Android holds back from Velo's alerts (#921)",
        "alert-types-notices-note" to "a status: why the alert kinds' notifications cannot be changed, found by the switch it names (#921)",
        "alert-types-sounds-note" to "a status: why the alert kinds' sounds cannot be changed, found by the switch it names (#921)",
        "palette-current-name" to "the look shown in the sample, which changes as looks are tried on",
        "palette-hint" to "how to use the sample, which changes with the look tried on",
        "palette-server-note" to "what Server colors is, which may not match the appearance shown (#1116)",
        "palette-program-note" to "that programs with a background of their own keep their colors, which names btop (#1158)",
    )

    /**
     * Rows whose words name a page rather than one of its rows, by their tag, and that page: a row that opens a page
     * under its category (it is drawn on the category, its words go to the page it opens), and a page's own line. The
     * page's find may still name a row of that page (Cursor's opens at Cursor style).
     */
    private val goesToPage = mapOf(
        "workspace-customize-tabs" to route(Workspace, SettingsLevel.CustomizeTabs),
        "workspace-customize-panes" to route(Workspace, SettingsLevel.CustomizePanes),
        "appearance-font" to route(Terminal, Font),
        "appearance-terminal-palette" to route(Terminal, SettingsLevel.TerminalPalette),
        "appearance-cursor" to route(Terminal, Cursor),
        "keyboard-key-bar-nav" to route(Keyboard, KeyBar),
        "keyboard-macros-nav" to route(Keyboard, Macros),
        "keyboard-key-feel-nav" to route(Keyboard, KeyFeel),
        "keyboard-tap-gestures-nav" to route(Keyboard, TapGestures),
        "notifications-alert-types-nav" to route(Notifications, AlertTypes),
        "remotes-tailscale" to route(Remotes, Device),
        "remotes-ssh-key" to route(Remotes, SshKey),
        "ssh-install" to route(Remotes, SshKey),
        "about-updates" to route(About, Updates),
        "about-licenses" to route(About, Licenses),
    )

    /**
     * Lines that belong to a setting whose row has another tag, by their tag, and that setting's row: each feel's name
     * and line are the feel list's (Key feel), the one row's editor hint is the key bar's (its Layout row), and the
     * route's note is the jump hosts' and proxy's row.
     */
    private val ownedBy = KeyFeelPreset.entries.associate { "keyboard-feel-${it.setting}" to "keyboard-feel" } + mapOf(
        "keyboard-key-bar" to "keyboard-layout",
        "remote-details" to "remote-details-advanced",
        "remote-details-proxy-signin" to "remote-details-advanced",
    )

    /** A row that a setting the catalog has goes to, by its tag today. */
    private fun isSettingRow(row: String) = SettingsCatalog.any { it.tag == row }

    /**
     * What the pages draw is read from the pages, not from the catalog: every switch, which must have a tag, and every
     * tagged label, line, hint, note or name of a row (outside the shell's own `settings-*`), but the few [notSettings].
     * A switch's first find goes to its own row, whatever the catalog holds. Another text's first find goes to the row
     * it belongs to ([ownedBy], else a catalog row of its own tag), or to the page [goesToPage] names for it; a text in
     * none of these is wrong until the test places it.
     */
    @Test fun everySwitchAndEveryRowTextOnEveryPageIsFoundFirstAndGoesToItsRowOrPage() {
        show()
        val drawnOn = linkedMapOf<Pair<String, String>, MutableSet<SettingsRoute>>()
        val switches = mutableSetOf<Pair<String, String>>()
        val untagged = mutableListOf<String>()
        for (page in pages) {
            compose.runOnIdle { session.go(page) }
            compose.waitForIdle()
            for (node in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).fetchSemanticsNodes()) {
                val texts = node.texts()
                val said = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                val row = node.tag()?.removeSuffix("-row")
                if (row == null) { untagged += "$page: ${said ?: texts.firstOrNull()}"; continue }
                // A row a screen reader says otherwise than it writes (an alert kind's "Activity sound, Work completed")
                // is found by what it says: the words alone name no one switch.
                for (line in listOfNotNull(said).ifEmpty { texts }) {
                    drawnOn.getOrPut(row to line) { mutableSetOf() } += page
                    switches += row to line
                }
            }
            val parts = SemanticsMatcher("a row's text") { node ->
                node.tag()?.let { it.contains(rowText) && !it.startsWith("settings-") && it !in notSettings } == true
            }
            for (node in compose.onAllNodes(parts, useUnmergedTree = true).fetchSemanticsNodes()) {
                val row = node.tag()!!.replace(rowText, "")
                for (line in node.texts()) drawnOn.getOrPut(row to line) { mutableSetOf() } += page
            }
        }
        val wrong = drawnOn.mapNotNull { (key, on) ->
            val (row, line) = key
            val hit = find(line).let { hits ->
                hits.firstOrNull { it.route.setting == (ownedBy[row] ?: row) } ?: hits.firstOrNull()
            } ?: return@mapNotNull "$row: \"$line\" finds nothing"
            val page = hit.route.copy(setting = null)
            val reached = hit.route.setting
            val owner = ownedBy[row] ?: row
            val right = when {
                key in switches || row in ownedBy || isSettingRow(row) -> reached == owner && on == setOf(page)
                row in goesToPage -> {
                    val destination = goesToPage.getValue(row)
                    val parent = SettingsRoute(destination.category)
                    val expectedPages = when (row) {
                        "ssh-install" -> setOf(destination)
                        else -> setOf(parent)
                    }
                    page == destination && on == expectedPages
                }
                else -> return@mapNotNull "$row: \"$line\" is placed nowhere (first find: ${hit.route})"
            }
            if (right) null else "$row: \"$line\" on $on goes to ${hit.route} (${hit.title})"
        }
        assertEquals("untagged switches", emptyList<String>(), untagged)
        // The walk read rows of each kind: a switch, a feel's line, an editor hint, a page's hint, a label, an action row.
        val rows = drawnOn.keys.map { it.first }.toSet()
        assertTrue(rows.toString(), rows.containsAll(listOf("tailscale-send-logs", "keyboard-feel-hand", "keyboard-key-bar", "ssh-install",
            "tailscale-name", "remotes-add-remote-row")))
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** The colour at the top of the node [tag], three quarters across: its backdrop, which a row's mark fills. */
    private fun backdrop(tag: String): Color {
        val image = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        return image[image.width * 3 / 4, 2]
    }

    /**
     * Opens the control server's find with the node in [state] and returns the backdrop of each row in [rows] while the
     * row standing for it is marked, then after the mark faded; the find's ask is taken.
     */
    private fun marks(state: TailnetState, rows: List<String>, then: TailnetState? = null): List<Pair<Color, Color>> {
        compose.runOnIdle {
            session.go(SettingsRoute(Remotes))
            node = state
        }
        compose.waitForIdle()
        val hit = find("headscale").first { it.title == "Control server" }
        assertEquals(SettingsRoute(Remotes, Device, setting = CONTROL_SERVER), hit.route)
        compose.runOnIdle { session.go(hit.route) }
        compose.waitForIdle()
        then?.let {
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(300)
            compose.runOnIdle { node = it }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
        }
        // While the mark is full: a capture runs frames, not the mark's wait.
        val marked = rows.map(::backdrop)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        compose.mainClock.autoAdvance = true
        rows.forEach { compose.onNodeWithTag(it, useUnmergedTree = true).assertIsDisplayed() }
        val faded = rows.map(::backdrop)
        assertNull(session.shown.tag)
        return marked.zip(faded)
    }

    @Test fun theControlServerMarksTheRowThatStandsForItAsTheNodesStateIs() {
        show()
        // Before any login: the Advanced row, not the node's switch.
        val (advancedOff, nodeOff) = marks(TailnetState.Off, listOf("tailscale-advanced-row", "tailscale-node-row"))
        assertNotEquals(advancedOff.second, advancedOff.first)
        assertEquals(nodeOff.second, nodeOff.first)
        // Logging in for the first time, with no Advanced on the card: the node's switch.
        val (nodeStarting) = marks(TailnetState.Starting, listOf("tailscale-node-row"))
        assertNotEquals(nodeStarting.second, nodeStarting.first)
        // The node stops while the switch is still being shown: the Advanced row it brings takes the ask over.
        val (advancedAfter, nodeAfter) = marks(TailnetState.Starting, listOf("tailscale-advanced-row", "tailscale-node-row"), then = TailnetState.Off)
        assertNotEquals(advancedAfter.second, advancedAfter.first)
        assertEquals(nodeAfter.second, nodeAfter.first)
        // Logged in to Tailscale's own server: Log out.
        compose.runOnIdle { fake.settings.tailnetControl.signedIn() }
        val (logOut) = marks(TailnetState.Running("phone", emptyList()), listOf("tailscale-log-out-button"))
        assertNotEquals(logOut.second, logOut.first)
    }
}
