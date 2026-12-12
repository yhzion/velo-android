package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A settings page opened at one of its settings ([SettingsRoute.setting], as a `rex://settings/…` link asks, #860) on
 * the folded screen, where the page scrolls: the page comes up with that row in view. A page opened at its top comes
 * up there, and the row is below what the screen shows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class SettingsShownSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Appearance, opened at the row [setting] names, or at its top when null. */
    private fun show(setting: String?) {
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context) }
            val layer = OverlayLayer()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides host.keyLayoutRules,
                    LocalReorderRules provides FakeReorderRules(),
                ) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Appearance, setting = setting))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun aPageOpenedAtASettingComesUpWithItsRowInView() {
        show(setting = "appearance-cursor-style")
        compose.onNodeWithTag("appearance-cursor-style-row", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPageOpenedAtTheCursorsThicknessComesUpWithItsRowInView() {
        show(setting = "appearance-cursor-thickness")
        compose.onNodeWithTag("appearance-cursor-thickness-row", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPageOpenedAtItsTopComesUpThere() {
        show(setting = null)
        compose.onNodeWithTag("appearance-size-row", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("appearance-cursor-style-row", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w393dp-h852dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun everyFindShowsItsSettingOnTheCover() = followFinds()

    @Test @Config(qualifiers = "w900dp-h760dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun everyFindShowsItsSettingBesideTheSearch() = followFinds()

    @Test @Config(qualifiers = "w393dp-h852dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun delayedSecurityRowsDoNotDisplaceAutomationOnTheCover() = delayedSecurity()

    @Test @Config(qualifiers = "w900dp-h760dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun delayedSecurityRowsDoNotDisplaceAutomationInTheSheet() = delayedSecurity()

    private fun delayedSecurity() {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        lateinit var session: SettingsSession
        lateinit var host: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            host = remember { FakeSettingsHost(context).apply { saved = listOf(lab) } }
            session = rememberSettingsSession()
            VeloTheme(UiSize.Medium) {
                OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                    SettingsPanel(host, onClose = {}, session = session)
                }
            }
        }
        compose.waitForIdle()
        val read = host.readSsh
        for (tag in listOf("remote-details-tab-starts", "remote-details-open-links")) {
            for (failed in listOf(false, true)) {
                val started = CountDownLatch(1)
                val release = CountDownLatch(1)
                compose.runOnIdle {
                    host.readSsh = { url ->
                        started.countDown()
                        assertTrue(release.await(10, TimeUnit.SECONDS))
                        if (failed) error("unavailable") else read(url)
                    }
                    session.go(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id, setting = tag))
                }
                try {
                    compose.waitForIdle()
                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    compose.mainClock.advanceTimeBy(4_000)
                    compose.onNodeWithTag("remote-details-automation-group", true).assertExists()
                    assertEquals("consumed before the SSH read", tag, session.shown.tag)
                } finally {
                    release.countDown()
                }
                val loaded = hasText(if (failed) SSH_DETAILS_UNREAD else "Host key")
                compose.waitUntil(5_000) { compose.onAllNodes(loaded, true).fetchSemanticsNodes().isNotEmpty() }
                compose.mainClock.advanceTimeBy(4_000)
                compose.waitForIdle()
                assertNull(session.shown.tag)
                assertVisible(tag)
                compose.runOnIdle { session.toCategories() }
                compose.waitForIdle()
            }
        }
    }

    // SettingsSearchReachTest checks the catalog against an independent route list. Here pick the actual result
    // button, then require both a visible destination (without scrolling it ourselves) and a consumed request.
    private fun followFinds() {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        // General automation must work without SSH. SSH-only results must skip this first saved remote.
        val web = Remote("web", "Web", "https://web.example")
        lateinit var session: SettingsSession
        lateinit var host: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            host = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(web, lab)
                    settings.saveRailPosition(RailPosition.Dynamic)
                    settings.savePaneHighlight(PaneHighlight(null, 0x7FA6F5))
                    settings.saveKeyBarGrid("Esc;Tab")
                    settings.saveTapGestures(true)
                    settings.saveActivitySounds(true)
                    settings.saveStayConnected(true)
                    settings.saveTailnet(true)
                    settings.tailnetControl.select("https://hs.example")
                    settings.tailnetControl.signedIn()
                    tailnetState = TailnetState.Running("phone", listOf("100.101.12.7"))
                }
            }
            session = rememberSettingsSession()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides host.keyLayoutRules,
                ) {
                    OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                        SettingsPanel(host, onClose = {}, session = session)
                    }
                }
            }
        }
        compose.waitForIdle()
        fun pick(words: String, expected: SettingsRoute, hint: Boolean = false) {
            compose.runOnIdle {
                session.toCategories()
                session.query = words
            }
            val hits = searchSettings(words, host.settings, host.saved, host.tailnetState)
            val hit = hits.first { it.route.remoteId == expected.remoteId }
            assertEquals(words, expected, hit.route)
            assertEquals(words, hint, hit.hint != null)
            compose.onNodeWithTag("settings-search-hit-${hit.key}").performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(words, expected.category, session.category)
            assertEquals(words, expected.level, session.level)
            assertEquals(words, expected.remoteId, session.remoteId)
            val title = expected.remoteId?.let { id -> host.saved.single { it.id == id }.label }
                ?: expected.level?.title ?: expected.category!!.title
            compose.onNodeWithTag("settings-page-title", true).assertTextEquals(title)
            val tag = expected.setting
            if (tag == null) {
                assertNull(words, session.top)
                compose.onNodeWithTag("settings-page-title", true).assertIsDisplayed()
            } else {
                assertEquals(words, tag, session.shown.tag)
                compose.mainClock.advanceTimeBy(3_500)
                compose.waitForIdle()
                assertNull("$words did not mark $tag", session.shown.tag)
                val visible = if (tag != CONTROL_SERVER) tag else when (controlServerRow(host.settings, host.tailnetState)) {
                    ControlServerRow.Field -> tag
                    ControlServerRow.Advanced -> "tailscale-advanced"
                    ControlServerRow.LogOut -> "tailscale-log-out"
                    ControlServerRow.Node -> "tailscale-node"
                }
                assertVisible(visible)
            }
        }
        for (entry in SettingsCatalog) {
            val id = when (entry.perRemote) {
                PerRemote.Any -> web.id
                PerRemote.Ssh -> lab.id
                null -> null
            }
            pick(entry.title, SettingsRoute(entry.category, entry.level, remoteId = id, setting = entry.tag))
            if (entry.perRemote == PerRemote.Any) {
                pick(entry.title, SettingsRoute(entry.category, entry.level, remoteId = lab.id, setting = entry.tag))
            }
        }
        pick(lab.label, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id))
        pick(web.url, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = web.id))
        pick("Every remote disconnects", settingRoute("tailscale-log-out"))
        compose.runOnIdle {
            host.saved = emptyList()
            host.tailnetState = TailnetState.Off
            with(host.settings) {
                saveRailPosition(RailPosition.Right)
                savePaneHighlight(PaneHighlight(HighlightPreset.Accent, null))
                saveKeyBarGrid(null)
                saveTapGestures(false)
                saveActivitySounds(false)
                saveStayConnected(false)
                saveTailnet(false)
                with(tailnetControl) { signedOut(login, origin); select("") }
            }
        }
        for (entry in SettingsCatalog) {
            val prerequisite = entry.needs(host.settings, host.tailnetState)
            if (entry.perRemote != null) pick(entry.title, settingRoute("remotes-add-remote-row"), hint = true)
            else if (prerequisite != null) pick(entry.title, prerequisite.route, hint = true)
        }
        compose.runOnIdle { host.tailnetState = TailnetState.Running("phone", listOf("100.101.12.7")) }
        pick("Control server", settingRoute(CONTROL_SERVER), hint = true)
        compose.runOnIdle { host.settings.tailnetControl.signedIn() }
        pick("Control server", settingRoute(CONTROL_SERVER), hint = true)
    }

    private fun assertVisible(tag: String) {
        val target = when (tag) {
            "remote-details-host-key" -> hasText("Host key") and hasAnyAncestor(hasTestTag("remote-details-security-group"))
            "remote-details-tab-starts" -> hasText(TAB_STARTS_TITLE) and hasAnyAncestor(hasTestTag("remote-details-automation-group"))
            "appearance-highlight-picker" -> hasTestTag("highlight-sv")
            "font-slot" -> hasTestTag("font-slot-menu")
            "keyboard-feel" -> hasTestTag("keyboard-feel-list")
            "ssh-import-key", "ssh-replace-key", "tailscale-log-out", SplitAgainRow -> hasTestTag("$tag-button")
            "appearance-highlight-custom", "about-copy-version", "about-copy-debug", "font-import-button" -> hasTestTag(tag)
            else -> when {
                tag.endsWith("-row") -> hasTestTag(tag)
                tag.startsWith("alert-") && !tag.endsWith("-notification") && !tag.endsWith("-sound") -> hasTestTag("$tag-title")
                else -> hasTestTag("$tag-row")
            }
        }
        compose.onNode(target, useUnmergedTree = true).assertIsDisplayed()
    }
}
