package io.github.yhzion.velo.ui

import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.Remote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the settings' search finds and where each find goes (#918). */
class SettingsSearchTest {
    private val settings = Settings(FakePrefs())
    private val ssh = Remote("r1", "Lab", "ssh://me@lab.example")
    private val ssh2 = Remote("r2", "", "ssh://me@build.example")
    private val web = Remote("r3", "Home", "https://home.example")

    private fun first(query: String, saved: List<Remote> = emptyList(), tailnet: TailnetState = TailnetState.Off) =
        searchSettings(query, settings, saved, tailnet).first()
    private fun find(query: String, saved: List<Remote>) = searchSettings(query, settings, saved, TailnetState.Off)

    @Test fun eachOfTheWordsPeopleLookForFindsItsSettingFirstAndItsPage() {
        assertEquals(SettingsRoute(SettingsCategory.Workspace, setting = "workspace-undo-close"), first("undo").route)
        assertEquals("Undo Close lasts", first("undo").title)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = "keyboard-joystick-delay"), first("joystick").route)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, setting = "remotes-program-copy"), first("clipboard").route)
        assertEquals("Cursor", first("cursor").title)
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Cursor, setting = "appearance-cursor-style"), first("cursor").route)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, setting = "remote-details-advanced", remoteId = "r1"),
            first("proxy", listOf(ssh)).route)
        assertEquals("Line height", first("line height").title)
        assertEquals(BOLD_BRIGHT, first("bold").title)
    }

    @Test fun theKoreanWordsFindTheSameSettings() {
        assertEquals("workspace-undo-close", first("되돌리기").route.setting)
        assertEquals("keyboard-joystick-delay", first("조이스틱").route.setting)
        assertEquals("remotes-program-copy", first("클립보드").route.setting)
        assertEquals(SettingsLevel.Cursor, first("커서").route.level)
        assertEquals(SettingsLevel.Font, first("글꼴").route.level)
        assertEquals(SettingsLevel.KeyFeel, first("키 감").route.level)
        assertEquals("remote-details-advanced", first("프록시", listOf(ssh)).route.setting)
    }

    @Test fun aHiddenRowIsFoundWithWhatItWaitsForAndGoesThere() {
        settings.saveRailPosition(RailPosition.Right)
        val hidden = first("switch action")
        assertEquals("Shown when Rail position is Dynamic", hidden.hint)
        assertEquals(SettingsRoute(SettingsCategory.Workspace, setting = "workspace-rail-position"), hidden.route)

        settings.saveRailPosition(RailPosition.Dynamic)
        val shown = first("switch action")
        assertNull(shown.hint)
        assertEquals("workspace-rail-switch-action", shown.route.setting)
    }

    @Test fun aRemotesOwnSettingIsListedForEachRemoteThatHasItAndForNoneWithoutOne() {
        val proxies = find("proxy", listOf(ssh, web, ssh2)).filter { it.title == "Proxy" }
        assertEquals(listOf("r1", "r2"), proxies.map { it.route.remoteId })
        assertEquals(listOf("Remotes › Lab", "Remotes › ssh://me@build.example"), proxies.map { it.place })

        val none = find("proxy", listOf(web)).single { it.title == "Proxy" }
        assertEquals("In an SSH remote's details", none.hint)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, setting = "remotes-add-remote-row"), none.route)

        val links = find("open links", listOf(web)).single()
        assertEquals("r3", links.route.remoteId)
    }

    @Test fun aSavedRemoteIsFoundByItsNameAndAddressAndOpensItsDetails() {
        val hit = find("lab", listOf(ssh, web)).single { it.key.startsWith("remote@") }
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = "r1"), hit.route)
        assertEquals("Home", find("home.example", listOf(ssh, web)).single().title)
    }

    @Test fun wordsThatNameNothingFindNothingAndEveryWordMustBeFound() {
        assertTrue(find("zebra", emptyList()).isEmpty())
        assertTrue(find("cursor zebra", emptyList()).isEmpty())
        assertTrue(find("   ", emptyList()).isEmpty())
    }

    @Test fun everySettingIsUnderItsPagesCategoryAndHasAKoreanName() {
        for (entry in SettingsCatalog) {
            entry.level?.let { assertEquals(entry.title, it.category, entry.category) }
            assertTrue(entry.title, entry.ko.any { it in '\uAC00'..'\uD7A3' })
        }
    }

    @Test fun theControlServerGoesToTheRowThatStandsForItInTheNodesState() {
        val there = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device, setting = CONTROL_SERVER)
        fun hint(state: TailnetState) = first("headscale", tailnet = state).also {
            assertEquals("Control server", it.title)
            assertEquals(there, it.route)
        }.hint
        assertEquals("Under Advanced, before you log in", hint(TailnetState.Off))
        assertEquals("Under Advanced, before you log in", hint(TailnetState.NeedsLogin("https://login.example")))
        // Logging in for the first time: the card offers no Advanced until the node asks or is turned off.
        assertEquals("Under Advanced, while the node is off or asks you to log in", hint(TailnetState.Starting))
        assertEquals("Under Advanced, while the node is off or asks you to log in", hint(TailnetState.NeedsLogs))

        settings.tailnetControl.signedIn()
        assertEquals("Tailscale's own server: log out to change it", hint(TailnetState.Running("phone", emptyList())))
        assertEquals("Tailscale's own server: log out to change it", hint(TailnetState.Starting))
    }

    @Test fun aControlServerOfYourOwnIsItsRow() {
        settings.tailnetControl.select("https://hs.example")
        settings.tailnetControl.signedIn()
        val hit = first("headscale")
        assertNull(hit.hint)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device, setting = "tailscale-control-server"), hit.route)
    }

    @Test fun aSettingIsFoundByTheLinesItsPageWritesAboutIt() {
        assertEquals("tailscale-send-logs", first("send logs").route.setting)
        assertEquals("tailscale-send-logs", first("network flow logs").route.setting)
        assertEquals("updates-auto-check", first("12 hours").route.setting)
        assertEquals("remotes-program-copy", first("tmux").route.setting)
        assertEquals("tailscale-node", first("phone's network").route.setting)
        assertEquals("keyboard-joystick-delay", first("first arrow").route.setting)
        assertEquals("remote-details-open-links", first("mute its tabs", listOf(ssh)).route.setting)
        assertEquals("tailscale-name", first("node name").route.setting)
        assertEquals("tailscale-icon", first("sidebar icon").route.setting)
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font, setting = "font-import-button"), first("Import font…").route)
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font, setting = "font-slot"), first("text style").route)
        assertEquals(SettingsLevel.SshKey, first("authorized_keys").route.level)
    }

    @Test fun aSettingsExactEnglishOrKoreanNameFindsItFirst() {
        // A kind's three rows share their words (활동 소리): the exact name of one of them names that row.
        assertEquals("alert-work-completed-sound", first("작업 완료 활동 소리").route.setting)
        assertEquals("alert-work-completed-notification", first("작업 완료 백그라운드 알림").route.setting)
        assertEquals("alert-work-completed", first("작업 완료").route.setting)
        assertEquals("alert-work-completed-sound", first("Activity sound, Work completed").route.setting)
        val saved = listOf(ssh)
        for (entry in SettingsCatalog) {
            assertEquals(entry.title, entry.title, first(entry.title, saved).title)
            assertEquals(entry.ko, entry.title, first(entry.ko, saved).title)
        }
    }

    @Test fun aKeyFeelIsFoundByItsNameAndLineAndGoesToTheFeelsNotToHaptics() {
        val feels = SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel, setting = "keyboard-feel")
        assertEquals(feels, first("key feel").route)
        assertEquals(feels, first("Pebbles in hand").route)
        assertEquals(feels, first("smooth stones meeting").route)
        assertEquals("keyboard-key-sounds", first("on vibrate").route.setting)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), first("key feel & sounds").route)
    }

    @Test fun theCustomHighlightPickerWaitsForCustomAndIsFoundByItsParts() {
        val hidden = first("hue")
        assertEquals("Custom color", hidden.title)
        assertEquals("Shown when Custom is chosen", hidden.hint)
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Highlight, setting = "appearance-highlight-custom"), hidden.route)
        settings.savePaneHighlight(PaneHighlight(null, 0x7FA6F5))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Highlight, setting = "appearance-highlight-picker"), first("hard to see").route)
        assertEquals("remote-details-advanced", first("proxy username", listOf(ssh)).route.setting)
        assertEquals(CONTROL_SERVER, first("sign out before").route.setting)
        assertEquals("tailscale-node", first("paused while velo").route.setting)
    }

    @Test fun aButtonThatChangesASettingAndTheLinesUnderItAreFoundAndGoToItsRow() {
        val sshKey = { tag: String -> SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey, setting = tag) }
        assertEquals(sshKey("ssh-replace-key"), first("replace key").route)
        assertEquals(sshKey("ssh-replace-key"), first("hosts that know only").route)
        assertEquals(sshKey("ssh-import-key"), first("import a key").route)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.Macros, setting = "keyboard-create-macro-row"),
            first("save up to 32 macros").route)
        // Split one row again forgets two rows the person arranged: before there are any, its find names the Layout row.
        val before = first("split one row again")
        assertEquals("Shown after you move a key in Two rows", before.hint)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = "keyboard-layout"), before.route)
        settings.saveKeyBarGrid("A,B;C,")
        val after = first("split one row again")
        assertNull(after.hint)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = SplitAgainRow), after.route)
    }

    @Test fun eachCopyCommandGoesToItsOwnRow() {
        assertEquals("about-copy-version", first("copy version").route.setting)
        assertEquals("about-copy-debug", first("copy debug").route.setting)
        // Nothing the search finds names no row while its page has rows to name: only pages open at their top.
        for (entry in SettingsCatalog) if (entry.tag == null) assertTrue(entry.title, entry.level != null)
    }

    @Test fun aRowNamedByTheTagItHadBeforeItMovedGoesToWorkspace() {
        assertEquals(SettingsRoute(SettingsCategory.Workspace, setting = "workspace-minimized"),
            SettingsRoute(SettingsCategory.Appearance, setting = "appearance-capsule-corner").resolved())
        assertEquals(SettingsRoute(SettingsCategory.Workspace, setting = "workspace-keep-screen-on"),
            SettingsRoute(SettingsCategory.Appearance, setting = "appearance-keep-screen-on").resolved())
        assertEquals("workspace-minimized", SettingsSession(SettingsRoute(setting = "appearance-minimized"), 0).shown.tag)
        // A page's own category wins over the one the route names.
        assertEquals(SettingsCategory.Keyboard, SettingsRoute(SettingsCategory.Appearance, SettingsLevel.KeyBar).resolved().category)
    }
}
