package io.github.yhzion.velo.ui

import android.app.Application
import android.os.PowerManager
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import io.github.yhzion.velo.ui.SettingsCategory.Appearance
import io.github.yhzion.velo.ui.SettingsCategory.Keyboard
import io.github.yhzion.velo.ui.SettingsCategory.Notifications
import io.github.yhzion.velo.ui.SettingsCategory.Remotes
import io.github.yhzion.velo.ui.SettingsCategory.Workspace
import io.github.yhzion.velo.ui.SettingsLevel.AlertTypes
import io.github.yhzion.velo.ui.SettingsLevel.Cursor
import io.github.yhzion.velo.ui.SettingsLevel.Device
import io.github.yhzion.velo.ui.SettingsLevel.Font
import io.github.yhzion.velo.ui.SettingsLevel.Highlight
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
 * Every setting the search finds reaches its row (#918): each find goes to the page and the row this test names for
 * it, and that row is drawn there and takes the ask (it is brought into view and marked). Every switch the pages draw,
 * and each line written under a setting's row, is found by its words and goes to that row on a page that draws it. The
 * pages are walked as the person sees them, including a saved remote's details, so a switch or a line added to a page
 * without its place in the search is caught here, whichever page a leaf later moves it to.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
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
    private fun expected(): Map<String, SettingsRoute> = linkedMapOf(
        "Size" to route(Appearance, setting = "appearance-size"),
        "Pane style" to route(Appearance, setting = "appearance-pane-style"),
        "Highlight color" to route(Appearance, Highlight),
        "Font" to route(Appearance, Font),
        "Text style" to route(Appearance, Font, "font-slot"),
        "Font size" to route(Appearance, setting = "appearance-font-size"),
        "Line height" to route(Appearance, setting = "appearance-line-height"),
        TEXT_CONTRAST to route(Appearance, setting = "appearance-text-contrast"),
        BOLD_BRIGHT to route(Appearance, setting = "appearance-bold-bright"),
        "Cursor" to route(Appearance, Cursor, "appearance-cursor-style"),
        "Cursor style" to route(Appearance, Cursor, "appearance-cursor-style"),
        "Force style" to route(Appearance, Cursor, "appearance-force-cursor-style"),
        "Thickness" to route(Appearance, Cursor, "appearance-cursor-thickness"),
        "Rounded corners" to route(Appearance, Cursor, "appearance-cursor-rounded"),
        "Smooth movement" to route(Appearance, Cursor, "appearance-cursor-smooth"),
        "Overview" to route(Workspace, setting = "workspace-overview"),
        "Rail position" to route(Workspace, setting = "workspace-rail-position"),
        "Switch action" to route(Workspace, setting = "workspace-rail-switch-action"),
        "Minimized windows" to route(Workspace, setting = "workspace-minimized"),
        "Closing last tab" to route(Workspace, setting = "workspace-last-tab"),
        "Undo Close lasts" to route(Workspace, setting = "workspace-undo-close"),
        "Balance splits after opening or closing" to route(Workspace, setting = "workspace-auto-balance"),
        "Keep screen on while using Velo" to route(Workspace, setting = "workspace-keep-screen-on"),
        "Key bar" to route(Keyboard, KeyBar, "keyboard-layout"),
        "Layout" to route(Keyboard, KeyBar, "keyboard-layout"),
        "Joystick" to route(Keyboard, KeyBar, "keyboard-joystick-delay"),
        "Repeat delay" to route(Keyboard, KeyBar, "keyboard-joystick-delay"),
        "Up and Down" to route(Keyboard, KeyBar, "keyboard-joystick-vertical"),
        "Left and Right" to route(Keyboard, KeyBar, "keyboard-joystick-horizontal"),
        "Draw keys on their own surface" to route(Keyboard, KeyBar, "keyboard-bar-surface"),
        "Macros" to route(Keyboard, Macros),
        "Create macro" to route(Keyboard, Macros, "keyboard-create-macro-row"),
        "Open keyboard when a session connects" to route(Keyboard, setting = "keyboard-keep-open"),
        "Open keyboard from its button only" to route(Keyboard, setting = "keyboard-button-only"),
        "Key feel & sounds" to route(Keyboard, KeyFeel, "keyboard-haptics"),
        "Haptic feedback" to route(Keyboard, KeyFeel, "keyboard-haptics"),
        "Key sounds" to route(Keyboard, KeyFeel, "keyboard-key-sounds"),
        "Volume" to route(Keyboard, KeyFeel, "keyboard-volume"),
        "Tap gestures" to route(Keyboard, TapGestures, "keyboard-tap-gestures"),
        "Double tap" to route(Keyboard, TapGestures, "keyboard-double-tap"),
        "Triple tap" to route(Keyboard, TapGestures, "keyboard-triple-tap"),
        "Show background notifications" to route(Notifications, setting = "notifications-background"),
        "Play activity sounds" to route(Notifications, setting = "notifications-sounds"),
        "Sound volume" to route(Notifications, setting = "notifications-volume"),
        "Alert types" to route(Notifications, AlertTypes),
        *PaneAlertKind.entries.flatMap(::alertRoutes).toTypedArray(),
        "Stay connected in the background" to route(Notifications, setting = "notifications-stay-connected"),
        "Battery" to route(Notifications, setting = "notifications-battery-row"),
        "Tailscale" to route(Remotes, Device),
        "Connect through Velo's own Tailscale node" to route(Remotes, Device, "tailscale-node"),
        "Control server" to route(Remotes, Device, CONTROL_SERVER),
        "Send logs to Tailscale" to route(Remotes, Device, "tailscale-send-logs"),
        "Node name" to route(Remotes, Device, "tailscale-name"),
        "Sidebar icon" to route(Remotes, Device, "tailscale-icon"),
        SSH_KEY_ROW to route(Remotes, SshKey),
        "Add Remote" to route(Remotes, setting = "remotes-add-remote-row"),
        REMOTE_PROGRAM_COPY to route(Remotes, setting = "remotes-program-copy"),
        REMOTE_OPEN_LINKS to route(Remotes, RemoteDetails, "remote-details-open-links"),
        TAB_STARTS_TITLE to route(Remotes, RemoteDetails),
        "Proxy" to route(Remotes, RemoteDetails, "remote-details-advanced"),
        "Jump hosts" to route(Remotes, RemoteDetails, "remote-details-advanced"),
        "Host key" to route(Remotes, RemoteDetails),
        "Updates" to route(About, Updates),
        "Check for updates automatically" to route(About, Updates, "updates-auto-check"),
        "Notify me about updates" to route(About, Updates, "updates-notify"),
        "Channel" to route(About, Updates, "updates-channel"),
        "Open source licenses" to route(About, Licenses),
        "Source code on GitHub" to route(About, setting = "about-source"),
        "Copy version info" to route(About, setting = "about-copy-version"),
        "Copy debug info" to route(About, setting = "about-copy-debug"),
    )

    /** Goes where [hit] goes and returns what is wrong: the row it names never took the ask, or the page kept its ask for its top. */
    private fun reach(hit: SettingsHit): String? {
        compose.runOnIdle { session.go(hit.route) }
        compose.waitForIdle()
        val asked = session.shown.tag
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return when {
            hit.route.setting != null && asked != hit.route.setting?.let(::rowTagToday) -> "${hit.title}: asked for $asked"
            session.shown.tag != null -> "${hit.title}: no row ${session.shown.tag} on ${hit.route}"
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
            // A control server of the person's own: the Control server row is on the page.
            settings.tailnetControl.select("https://hs.example")
            // Background running already allowed: the battery row says so rather than asking (BackgroundSettings).
            shadowOf(context.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(context.packageName, true)
        }
        val expected = expected()
        assertEquals(SettingsCatalog.map { it.title }.sorted(), expected.keys.sorted())
        val wrong = mutableListOf<String>()
        for ((title, there) in expected) {
            val hit = find(title).first { it.title == title }
            if (hit.hint != null || hit.route != there) wrong += "$title: ${hit.route} (${hit.hint}), not $there"
            else reach(hit)?.let(wrong::add)
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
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
            "Double tap" to route(Keyboard, TapGestures, "keyboard-tap-gestures"),
            "Triple tap" to route(Keyboard, TapGestures, "keyboard-tap-gestures"),
            "Sound volume" to route(Notifications, setting = "notifications-sounds"),
            "Battery" to route(Notifications, setting = "notifications-stay-connected"),
            "Control server" to route(Remotes, Device, CONTROL_SERVER),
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

    /** A setting the catalog has whose row is [row] today. */
    private fun isSettingRow(row: String) = SettingsCatalog.any { it.tag?.let(::rowTagToday) == row }

    @Test fun everySwitchAndEveryLineUnderASettingIsFoundAndGoesToItsRowOnAPageThatDrawsIt() {
        show()
        // What each page draws: a switch by what it says, and the lines written under setting rows.
        val drawnOn = mutableMapOf<String, MutableSet<SettingsRoute>>()
        val words = mutableListOf<Pair<String, String>>()
        val untagged = mutableListOf<String>()
        var switches = 0
        for (page in pages) {
            compose.runOnIdle { session.go(page) }
            compose.waitForIdle()
            for (node in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).fetchSemanticsNodes()) {
                val texts = node.texts()
                val said = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                val tag = node.tag()?.removeSuffix("-row")
                if (tag == null) { untagged += "$page: ${said ?: texts.firstOrNull()}"; continue }
                switches++
                drawnOn.getOrPut(tag) { mutableSetOf() } += page
                // A row a screen reader says otherwise than it writes (an alert kind's "Activity sound, Work completed")
                // is found by what it says: the words alone name no one switch.
                if (said != null) words += tag to said else texts.forEach { words += tag to it }
            }
            val captions = SemanticsMatcher("a setting row's line") { it.tag()?.endsWith("-caption") == true && isSettingRow(it.tag()!!.removeSuffix("-caption")) }
            for (node in compose.onAllNodes(captions, useUnmergedTree = true).fetchSemanticsNodes()) {
                val tag = node.tag()!!.removeSuffix("-caption")
                drawnOn.getOrPut(tag) { mutableSetOf() } += page
                node.texts().forEach { words += tag to it }
            }
        }
        val missing = words.distinct().filterNot { (tag, line) ->
            find(line).any { hit -> hit.route.setting?.let(::rowTagToday) == tag && hit.route.copy(setting = null) in drawnOn.getValue(tag) }
        }.map { (tag, line) -> "$tag: \"$line\"" }
        assertEquals("untagged switches", emptyList<String>(), untagged)
        // The switches of every page: the categories', Tailscale's, Updates', the alert kinds' and the remote's.
        assertTrue("walked $switches switches", switches >= 30)
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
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
