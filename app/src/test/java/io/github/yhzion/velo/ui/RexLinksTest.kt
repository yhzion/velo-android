package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HomeShortcuts
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The `rex://` links Velo opens itself (#860): what each form of them is, where a settings link opens Settings, what
 * a tap on each form does in the terminal, what an intent with one brings, and that the manifest lets a browser send
 * one. Where a tab's link then opens is [RexLinkGateTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexLinksTest {
    private val window = "window:01234567-89ab-cdef-0123-456789abcde1"
    private val pairing = "rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF"
    /** What the core takes for a pairing link, scanned or not (`net/QrCode.zig`), and what it does not. */
    private val pairingSpellings = listOf(pairing, "rex://pair", "rex://pair?a=x&n=studio&t=y", "REX://PAIR?a=x&n=studio&t=y", "rex://Pair/?t=y",
        "rex://pair/x?t=y", "rex://pair#t=y", "rex://user@pair?t=y", "rex://pair:443/?t=y", "  REX://PAIR?a=x&n=studio&t=y\r\n")
    private val unknownLinks = listOf("rex://pairing?t=y", "rex://x/pair?t=y", "rex:pair?t=y", "rex://unknown/path", "rex://tab", "rex://session/bad")
    private val sessionId = "session:01234567-89ab-cdef-0123-456789abcde2"
    private val instanceId = "01234567-89ab-cdef-0123-456789abcde3"
    // Sanitized fixtures for the URLComponents builder in Rex for Mac 2420 (path + query items).
    private val sessionUrl get() = "rex://session/$sessionId?instance_id=$instanceId"
    private val tabUrl get() = "$sessionUrl&window_id=$window"

    private fun settings(vararg path: String) = RexLink.Settings(path.toList())

    private fun intent(action: String?, data: String?) = Intent(action).also { i -> data?.let { i.data = Uri.parse(it) } }

    /** Follow the URL through the intent and the path kept until Settings opens. */
    private fun openSettings(path: String): SettingsRoute {
        val link = RexLinks.target(intent(Intent.ACTION_VIEW, "rex://settings/$path")) as RexLink.Settings
        return settingsStart(link.asText(), null, 1)
    }

    @Test fun aTabLinkNamesItsWindow() {
        assertEquals(RexLink.Tab(window), rexLink("rex://tab/$window"))
        // The id without its kind, and a scheme and a host in capitals: the same tab.
        assertEquals(RexLink.Tab(window.removePrefix("window:")), rexLink("rex://tab/${window.removePrefix("window:")}"))
        assertEquals(RexLink.Tab("window:1"), rexLink("REX://TAB/window:1"))
    }

    @Test fun shareLinksOpenFromAnIntentOrTerminalAndCopyWithRexSelectors() {
        assertEquals(RexLink.Session(sessionId, instanceId), RexLinks.target(intent(Intent.ACTION_VIEW, sessionUrl)))
        assertEquals(RexTap.Rex(RexLink.Session(sessionId, instanceId, window)), linkTap(TerminalLink("url", tabUrl)))
        assertEquals(sessionUrl, copyableRexSessionLink(sessionId, instanceId))
        assertEquals(tabUrl, copyableRexSessionLink(sessionId, instanceId, window))
        assertEquals(RexLink.Session(sessionId, window = window), rexLink("rex://session/${sessionId.removePrefix("session:")}?window_id=${window.replace(":", "%3A")}"))
    }

    @Test fun aShareLinkWithConflictingOrUnsupportedTargetsDoesNotNavigate() {
        for (bad in listOf("$tabUrl&window_id=$window", "$sessionUrl&instance_id=bad", "$tabUrl#other", "$tabUrl&block_id=$window",
            "rex://session/$sessionId/extra", "rex://session/$sessionId?window_id=bad", "rex://user@session/$sessionId", "rex://session/")) {
            assertNull(bad, rexLink(bad))
        }
        assertNull(copyableRexSessionLink(sessionId, instanceId, "not-a-tab"))
        assertNull(copyableRexSessionLink(sessionId, "malformed"))
        assertNull(copyableRexSessionLink(sessionId, null))
        assertEquals("rex://session/$sessionId", copyableRexSessionLink(sessionId, ""))
    }

    @Test fun aSettingsLinkKeepsItsPath() {
        assertEquals(settings("terminal", "cursor"), rexLink("rex://settings/terminal/cursor"))
        assertEquals(settings("terminal"), rexLink("rex://settings/terminal"))
        assertEquals(settings(), rexLink("rex://settings"))
        assertEquals(settings("terminal"), rexLink("rex://settings/terminal/"))
    }

    @Test fun aPairingLinkAndAPathOfAnotherShapeAreNoLinkVeloOpens() {
        assertNull(rexLink(pairing))
        assertNull(rexLink("rex://unknown/path"))
        // A tab's link names one window: no more, and none less.
        assertNull(rexLink("rex://tab"))
        assertNull(rexLink("rex://tab/"))
        assertNull(rexLink("rex://tab/window:1/other"))
        // A query or a fragment makes a link of another shape.
        assertNull(rexLink("rex://tab/window:1?x=1"))
        assertNull(rexLink("rex://settings/terminal#cursor"))
        // Another scheme, no authority, and a host that is not one of the two.
        assertNull(rexLink("https://tab/window:1"))
        assertNull(rexLink("rex:tab/window:1"))
        assertNull(rexLink("rex://"))
        assertNull(rexLink("rex://user@tab/window:1"))
        assertNull(rexLink("rex://tab:80/window:1"))
    }

    @Test fun aSettingsLinkOpensThePageVeloHasForItsArea() {
        assertEquals(SettingsRoute(SettingsCategory.Terminal), rexSettingsRoute(settings("terminal")))
        assertEquals(SettingsRoute(SettingsCategory.Workspace), rexSettingsRoute(settings("Interface")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard), rexSettingsRoute(settings("keyboard")))
        assertEquals(SettingsRoute(SettingsCategory.Notifications), rexSettingsRoute(settings("notifications")))
        assertEquals(SettingsRoute(SettingsCategory.Remotes), rexSettingsRoute(settings("remote-hosts")))
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device), rexSettingsRoute(settings("tailscale")))
    }

    @Test fun colorSchemeOpensAnInterfaceRowWithoutAddingAnAppearancePage() {
        val row = SettingsRoute(SettingsCategory.Workspace, setting = "appearance-color-scheme")
        assertEquals(row, openSettings("interface/appearance/color-scheme"))
        assertEquals(row, openSettings("interface/color-scheme"))
        assertEquals(row.copy(setting = null), openSettings("interface/appearance"))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font), openSettings("terminal/typography/color-scheme"))
    }

    @Test fun existingSettingsUrlsReachTheSameControlsWhenCategoriesChange() {
        val font = SettingsRoute(SettingsLevel.Font.category, SettingsLevel.Font)
        assertEquals(font, openSettings("terminal/typography"))
        // A row from a different editor must not displace the font picker or leave a pending row on it.
        assertEquals(font, openSettings("terminal/typography/cursor-style"))
        assertEquals(SettingsRoute(SettingsLevel.Cursor.category, SettingsLevel.Cursor, setting = "appearance-cursor-thickness"),
            openSettings("terminal/cursor/thickness"))
        assertEquals(settingRoute("workspace-last-tab"), openSettings("interface/closing-last-tab"))

        // The old area link opens the page itself, with both rail controls and Undo Close on it.
        val workspace = openSettings("workspace")
        for (tag in listOf("workspace-rail-position", "workspace-rail-switch-action", "workspace-undo-close")) {
            assertEquals(tag, settingRoute(tag).copy(setting = null), workspace)
        }
    }

    @Test fun aSettingsLinkOpensAtThePageVeloHasForTheLinksPage() {
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font), rexSettingsRoute(settings("terminal", "terminal-font")))
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey), rexSettingsRoute(settings("remote-hosts", "ssh-key")))
        assertEquals(SettingsRoute(SettingsCategory.About, SettingsLevel.Updates), rexSettingsRoute(settings("general", "app-version", "software-update")))
        assertEquals(SettingsRoute(SettingsCategory.About, SettingsLevel.Updates), rexSettingsRoute(settings("software-update")))
        // Old links still reach the containing page after the editor retires.
        assertEquals(SettingsRoute(SettingsCategory.Workspace), rexSettingsRoute(settings("interface", "highlight-color")))
        assertEquals(SettingsRoute(SettingsCategory.Workspace), rexSettingsRoute(settings("highlight-color")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar), rexSettingsRoute(settings("keyboard", "key-bar")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.Macros), rexSettingsRoute(settings("keyboard", "macros")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), rexSettingsRoute(settings("keyboard", "key-feel")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.TapGestures), rexSettingsRoute(settings("keyboard", "tap-gestures")))
        assertEquals(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes), rexSettingsRoute(settings("notifications", "alerts")))
    }

    @Test fun aSettingsLinkOpensAtTheSettingVeloHasUnderTheSameName() {
        // The link of Rex's changelog: the Cursor page of its Terminal area, which is Velo's Cursor page at Cursor style.
        val cursor = SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Cursor, setting = "appearance-cursor-style")
        assertEquals(cursor, rexSettingsRoute(settings("terminal", "cursor")))
        assertEquals(cursor, rexSettingsRoute(settings("cursor")))
        assertEquals(cursor.copy(setting = "appearance-cursor-smooth"), rexSettingsRoute(settings("cursor", "smooth-movement")))
        assertEquals(cursor, rexSettingsRoute(settings("cursor", "key-bar", "key-bar-layout")))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font), rexSettingsRoute(settings("typography", "cursor", "thickness")))
        assertEquals(cursor, rexSettingsRoute(settings("terminal", "cursor", "cursor-style")))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Cursor, setting = "appearance-force-cursor-style"), rexSettingsRoute(settings("terminal", "force-style")))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, setting = "appearance-font-size"), rexSettingsRoute(settings("terminal", "font-size")))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, setting = "appearance-line-height"), rexSettingsRoute(settings("terminal", "line-height")))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, setting = "appearance-text-contrast"), rexSettingsRoute(settings("terminal", "improve-text-contrast")))
        assertEquals(SettingsRoute(SettingsCategory.Terminal, setting = "appearance-bold-bright"), rexSettingsRoute(settings("terminal", "bold-text-uses-bright-colors")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, setting = "keyboard-keep-open"), rexSettingsRoute(settings("keyboard", "keep-keyboard-open")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, setting = "keyboard-button-only"), rexSettingsRoute(settings("keyboard", "open-keyboard-manually")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = "keyboard-layout"), rexSettingsRoute(settings("keyboard", "key-bar-layout")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel, setting = "keyboard-haptics"), rexSettingsRoute(settings("keyboard", "haptic-feedback")))
    }

    @Test fun aSettingsLinkThatNamesAPageAndOneOfItsSettingsOpensAtThatSettingsRow() {
        // The page wins, and a setting of that page named after it keeps its row: Key feel's Haptic feedback, the
        // key bar's Layout.
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel, setting = "keyboard-haptics"),
            rexSettingsRoute(settings("keyboard", "key-feel", "haptic-feedback")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = "keyboard-layout"),
            rexSettingsRoute(settings("keyboard", "key-bar", "key-bar-layout")))
        // A setting of another page after it is not the page's: the page, from its top.
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), rexSettingsRoute(settings("keyboard", "key-feel", "key-bar-layout")))
    }

    @Test fun aSettingsLinkToWhatVeloHasNotOpensSettingsAtItsStart() {
        assertEquals(SettingsRoute(), rexSettingsRoute(settings()))
        assertEquals(SettingsRoute(), openSettings("themes/dark-mode"))
        assertEquals(SettingsRoute(), openSettings("developer/experimental-features"))
        // An area Velo has, at a setting it has not: the area's page, from its top.
        assertEquals(SettingsRoute(SettingsCategory.Terminal), rexSettingsRoute(settings("terminal", "selection")))
    }

    @Test fun aTapOnATabLinkOrASettingsLinkIsTakenByVelo() {
        assertEquals(RexTap.Rex(RexLink.Tab(window)), linkTap(TerminalLink("url", "rex://tab/$window")))
        assertEquals(RexTap.Rex(settings("terminal", "cursor")), linkTap(TerminalLink("url", "rex://settings/terminal/cursor")))
    }

    @Test fun aPairingLinkIsKnownInEverySpellingTheScannerTakes() {
        for (spelling in pairingSpellings) {
            assertEquals(spelling, RexTap.Refused(PairingLinkRefused), linkTap(TerminalLink("url", spelling)))
            // Set by a program under other text, which shows none of it: no question, whose words would show the token.
            assertEquals(spelling, LinkTap.Hidden(RexTap.Refused(PairingLinkRefused)), linkTap(TerminalLink("url", spelling, set = true, shown = false)))
            assertTrue(spelling, RexLinks.bringsPairing(intent(Intent.ACTION_VIEW, spelling)))
        }
        for (unknown in unknownLinks) {
            assertEquals(unknown, RexTap.Refused(REX_LINK_REFUSED), linkTap(TerminalLink("url", unknown)))
            assertFalse(unknown, RexLinks.bringsPairing(intent(Intent.ACTION_VIEW, unknown)))
        }
        // Another link with a blank before it stays what it was: a scheme no app knows, asked about.
        assertEquals(LinkTap.Ask(" rex://unknown/path", " rex"), linkTap(TerminalLink("url", " rex://unknown/path")))
    }

    @Test fun aPairingLinkIsRefusedInTheScannersWordsAndThenWithWhatToDoInstead() {
        assertEquals(
            "Velo cannot pair with this code yet. Use the address code from `rex server tailscale pair`. " +
                "Run it on the computer, then add a remote in Velo: scan the code or type the address.",
            PairingLinkRefused,
        )
        assertTrue(PairingLinkRefused.startsWith(QrRefusal.Pairing.sentence))
    }

    @Test fun aHiddenRexLinkOpensWhatTheShownOneDoes() {
        assertEquals(
            LinkTap.Hidden(RexTap.Rex(RexLink.Tab(window))),
            linkTap(TerminalLink("url", "rex://tab/$window", set = true, shown = false)),
        )
    }

    @Test fun anIntentWithARexLinkBringsItAsABrowserSendsIt() {
        assertEquals(RexLink.Tab(window), RexLinks.target(intent(Intent.ACTION_VIEW, "rex://tab/$window").addCategory(Intent.CATEGORY_BROWSABLE)))
        assertEquals(settings("terminal", "cursor"), RexLinks.target(intent(Intent.ACTION_VIEW, "rex://settings/terminal/cursor")))
    }

    @Test fun anIntentWithAPairingLinkBringsNothingToOpen() {
        assertNull(RexLinks.target(intent(Intent.ACTION_VIEW, pairing)))
        // Nor does a link Velo opens under another action, or an intent with no data.
        assertNull(RexLinks.target(intent(HomeShortcuts.OPEN, "rex://tab/$window")))
        assertNull(RexLinks.target(intent(Intent.ACTION_VIEW, null)))
        assertNull(RexLinks.target(null))
    }

    @Test fun onlyAnIntentThatOpensAPairingLinkBringsOne() {
        assertTrue(RexLinks.bringsPairing(intent(Intent.ACTION_VIEW, pairing).addCategory(Intent.CATEGORY_BROWSABLE)))
        assertFalse(RexLinks.bringsPairing(intent(HomeShortcuts.OPEN, pairing)))
        assertFalse(RexLinks.bringsPairing(intent(Intent.ACTION_VIEW, null)))
        assertFalse(RexLinks.bringsPairing(null))
    }

    @Test fun theManifestLetsABrowserSendRexLinks() {
        val pm = ApplicationProvider.getApplicationContext<Application>().packageManager
        fun reachesVelo(data: String) = pm.queryIntentActivities(
            intent(Intent.ACTION_VIEW, data).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY,
        ).any { it.activityInfo.name == "io.github.yhzion.velo.MainActivity" }
        assertTrue(reachesVelo("rex://tab/$window"))
        assertTrue(reachesVelo(tabUrl))
        assertTrue(reachesVelo("rex://settings/terminal/cursor"))
    }
}
