package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HomeShortcuts
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], application = Application::class)
class RexLinksTest {
    private val window = "window:01234567-89ab-cdef-0123-456789abcde1"
    private val pairing = "rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF"

    private fun settings(vararg path: String) = RexLink.Settings(path.toList())

    private fun intent(action: String?, data: String?) = Intent(action).also { i -> data?.let { i.data = Uri.parse(it) } }

    @Test fun aTabLinkNamesItsWindow() {
        assertEquals(RexLink.Tab(window), rexLink("rex://tab/$window"))
        // The id without its kind, and a scheme and a host in capitals: the same tab.
        assertEquals(RexLink.Tab(window.removePrefix("window:")), rexLink("rex://tab/${window.removePrefix("window:")}"))
        assertEquals(RexLink.Tab("window:1"), rexLink("REX://TAB/window:1"))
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
        assertEquals(SettingsRoute(SettingsCategory.Appearance), rexSettingsRoute(settings("terminal")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance), rexSettingsRoute(settings("Interface")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard), rexSettingsRoute(settings("keyboard")))
        assertEquals(SettingsRoute(SettingsCategory.Notifications), rexSettingsRoute(settings("notifications")))
        assertEquals(SettingsRoute(SettingsCategory.Remotes), rexSettingsRoute(settings("remote-hosts")))
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device), rexSettingsRoute(settings("tailscale")))
        assertEquals(SettingsRoute(SettingsCategory.Workspace), rexSettingsRoute(settings("workspace")))
    }

    @Test fun aSettingsLinkOpensAtThePageVeloHasForTheLinksPage() {
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font), rexSettingsRoute(settings("terminal", "typography")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font), rexSettingsRoute(settings("terminal", "terminal-font")))
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey), rexSettingsRoute(settings("remote-hosts", "ssh-key")))
        assertEquals(SettingsRoute(SettingsCategory.About, SettingsLevel.Updates), rexSettingsRoute(settings("general", "app-version", "software-update")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Highlight), rexSettingsRoute(settings("interface", "highlight-color")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar), rexSettingsRoute(settings("keyboard", "key-bar")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.Macros), rexSettingsRoute(settings("keyboard", "macros")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), rexSettingsRoute(settings("keyboard", "key-feel")))
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.TapGestures), rexSettingsRoute(settings("keyboard", "tap-gestures")))
        assertEquals(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes), rexSettingsRoute(settings("notifications", "alerts")))
    }

    @Test fun aSettingsLinkOpensAtTheSettingVeloHasUnderTheSameName() {
        // The link of Rex's changelog: the Cursor page of its Terminal area, which is Velo's Cursor page at Cursor style.
        val cursor = SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Cursor, setting = "appearance-cursor-style")
        assertEquals(cursor, rexSettingsRoute(settings("terminal", "cursor")))
        assertEquals(cursor, rexSettingsRoute(settings("cursor")))
        assertEquals(cursor.copy(setting = "appearance-cursor-thickness"), rexSettingsRoute(settings("terminal", "cursor", "thickness")))
        assertEquals(cursor.copy(setting = "appearance-cursor-smooth"), rexSettingsRoute(settings("cursor", "smooth-movement")))
        assertEquals(cursor, rexSettingsRoute(settings("cursor", "key-bar", "key-bar-layout")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font), rexSettingsRoute(settings("typography", "cursor", "thickness")))
        assertEquals(cursor, rexSettingsRoute(settings("terminal", "cursor", "cursor-style")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Cursor, setting = "appearance-force-cursor-style"), rexSettingsRoute(settings("terminal", "force-style")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, setting = "appearance-font-size"), rexSettingsRoute(settings("terminal", "font-size")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, setting = "appearance-line-height"), rexSettingsRoute(settings("terminal", "line-height")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, setting = "appearance-text-contrast"), rexSettingsRoute(settings("terminal", "improve-text-contrast")))
        assertEquals(SettingsRoute(SettingsCategory.Appearance, setting = "appearance-bold-bright"), rexSettingsRoute(settings("terminal", "bold-text-uses-bright-colors")))
        // Closing last tab moved to Workspace with the rest of the window's behaviour (#918).
        assertEquals(SettingsRoute(SettingsCategory.Workspace, setting = "workspace-last-tab"), rexSettingsRoute(settings("interface", "closing-last-tab")))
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
        assertEquals(SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font), rexSettingsRoute(settings("terminal", "typography", "cursor-style")))
    }

    @Test fun aSettingsLinkToWhatVeloHasNotOpensSettingsAtItsStart() {
        assertEquals(SettingsRoute(), rexSettingsRoute(settings()))
        assertEquals(SettingsRoute(), rexSettingsRoute(settings("themes", "dark-mode")))
        assertEquals(SettingsRoute(), rexSettingsRoute(settings("developer", "experimental-features")))
        // An area Velo has, at a setting it has not: the area's page, from its top.
        assertEquals(SettingsRoute(SettingsCategory.Appearance), rexSettingsRoute(settings("terminal", "selection")))
    }

    @Test fun aTapOnATabLinkOrASettingsLinkIsTakenByVelo() {
        assertEquals(RexTap.Rex(RexLink.Tab(window)), linkTap(TerminalLink("url", "rex://tab/$window")))
        assertEquals(RexTap.Rex(settings("terminal", "cursor")), linkTap(TerminalLink("url", "rex://settings/terminal/cursor")))
    }

    @Test fun aTapOnAPairingLinkOrAnUnknownPathIsRefused() {
        assertEquals(RexTap.Refused(REX_LINK_REFUSED), linkTap(TerminalLink("url", pairing)))
        assertEquals(RexTap.Refused(REX_LINK_REFUSED), linkTap(TerminalLink("url", "rex://unknown/path")))
        // A link a program set under other text, which shows none of its target: no question, the same refusal.
        assertEquals(LinkTap.Hidden(RexTap.Refused(REX_LINK_REFUSED)), linkTap(TerminalLink("url", pairing, set = true, shown = false)))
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

    @Test fun theManifestLetsABrowserSendRexLinks() {
        val pm = ApplicationProvider.getApplicationContext<Application>().packageManager
        fun reachesVelo(data: String) = pm.queryIntentActivities(
            intent(Intent.ACTION_VIEW, data).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY,
        ).any { it.activityInfo.name == "io.github.yhzion.velo.MainActivity" }
        assertTrue(reachesVelo("rex://tab/$window"))
        assertTrue(reachesVelo("rex://settings/terminal/cursor"))
    }
}
