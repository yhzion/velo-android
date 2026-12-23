package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.paletteRowTag
import org.junit.After
import org.junit.Assert.assertEquals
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
 * From New Session to its row (#1332), through [Workspace], [HostConnection] and [ShadowVeloCore]. On a phone the
 * sidebar covers the panes and closes as the session is asked for: it opens on it afterwards. Beside the panes it shows
 * the row as the session comes, whichever control asked for it, and each of them sends the one request that the core
 * makes a session of. One that another device made moves nothing, and neither does a new tab.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class MadeSessionWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var app: AppController
    private lateinit var input: TerminalInputView
    /** The remotes velo and, under it, pi, each with the core it started. */
    private lateinit var velo: HostConnection
    private lateinit var pi: HostConnection
    private lateinit var cores: List<Long>

    @After fun destroy() {
        app.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.commandsByCore.clear()
    }

    /** A remote's sessions [ids], each with one tab, [shown] on screen. */
    private fun state(ids: List<String>, shown: String? = ids.firstOrNull()) = UiState(status = "connected", server = "velo",
        session = shown?.let { "session:$it" }, window = shown?.let { "$it-a" }, focused = shown?.let { "$it-p" },
        sessions = ids.map { SessionInfo("session:$it", it, listOf(TabInfo("$it-a", label = "$it-a", program = "zsh", block = "$it-p"))) },
        windows = listOfNotNull(shown?.let { WindowInfo("$it-a", label = "$it-a", layout = LayoutNode(block = "$it-p")) }),
        blocks = listOfNotNull(shown).associate { "$it-p" to BlockInfo(title = it, program = "zsh") })
    private val many = List(40) { "s$it" }
    private val reorder = KeepInViewRules()

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun HostConnection.shows(state: UiState) {
        publish(state)
        settle()
    }

    /** The workspace of velo with [onVelo], and of pi with [onPi]. */
    private fun workspace(onVelo: List<String> = many, onPi: List<String> = many.map { "p$it" }, active: String = "velo", hostId: String? = null) {
        val first = ShadowVeloCore.starts.size
        app = AppController(ApplicationProvider.getApplicationContext<Application>(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.addRemote("velo", "https://velo.example.ts.net")
        app.addRemote("pi", "https://pi.example.ts.net")
        val (a, b) = app.saved
        velo = checkNotNull(app.ownConnection(a))
        pi = checkNotNull(app.ownConnection(b))
        cores = ShadowVeloCore.starts.drop(first)
        velo.publish(state(onVelo).copy(serverHostId = hostId))
        pi.publish(state(onPi).copy(serverHostId = hostId))
        shadowOf(Looper.getMainLooper()).idle()
        app.activate(app.saved.first { it.label == active }.url)
        compose.setContent {
            val view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalRemoteTapRules provides FakeRemoteTapRules(empties = mapOf(EmptyRowFacts(true, false, 0, 0, false) to EmptyRow.NewSession)),
                LocalPaneMoveRules provides FakePaneMoveRules(), LocalReorderRules provides reorder,
                LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, checkNotNull(app.active), remember { TerminalInputView(view.context).also { input = it } }, FoldInfo(), null,
                        remember { PaneNotificationLaunches() }, settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
    }

    private fun sidebar() {
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
    }
    private fun listed(id: String) = compose.onAllNodes(hasTestTag("session-header-$id")).fetchSemanticsNodes().isNotEmpty()
    private fun scrollTo(key: String) {
        compose.onNode(hasScrollToKeyAction() and hasAnyAncestor(hasTestTag("sidebar"))).performScrollToKey(key)
        settle()
    }

    private fun assertInView(id: String) {
        val header = compose.onNodeWithTag("session-header-$id").getUnclippedBoundsInRoot()
        val filter = compose.onNodeWithTag("sidebar-filter").getUnclippedBoundsInRoot().top
        assertTrue("$id: $header above $filter", header.top.value >= 0f && header.bottom <= filter)
    }

    /** The one request for a session since the last time, that [conn]'s core got: its number, by which the core answers. */
    private fun asked(conn: HostConnection): Long {
        val sent = cores.map { core -> ShadowVeloCore.commandsByCore[core].orEmpty().filter { "newSession\"" in it } }
        val mine = sent[if (conn === velo) 0 else 1].single()
        assertEquals("the other remote's core hears nothing", 1, sent.sumOf { it.size })
        // The folder of Settings goes to the core once, not with each request (#1335).
        val tag = Regex("""\{"op":"newSession","tag":(\d+)}""").matchEntire(mine)?.groupValues?.get(1)
        ShadowVeloCore.commandsByCore.clear()
        return checkNotNull(tag) { mine }.toLong()
    }

    // The sidebar covers the panes.

    private fun newSessionOpensInView() {
        workspace()
        sidebar()
        ShadowVeloCore.commandsByCore.clear()
        remoteMenu("velo")
        val tag = asked(velo)
        assertEquals("the sidebar left the panes", false, listed("s0"))

        // The core tells what the server made, then the state that shows it.
        velo.onCreated("session:new", "", tag)
        velo.shows(state(many + "new", "new"))
        sidebar()
        assertInView("new")
        assertNull(app.madeSession.last)
        // The next time it opens at its top again.
        compose.onNodeWithTag("sidebar-toggle").performClick()
        settle()
        sidebar()
        assertEquals(false, listed("new"))
    }

    @Test fun aSessionMadeFromTheSidebarIsInViewWhenItOpensAgain() = newSessionOpensInView()

    /** Too short for the sidebar's head above the list: its rows lie in the list, which opens on the session all the same. */
    @Config(qualifiers = "w894dp-h393dp-420dpi")
    @Test fun soItIsInLandscape() = newSessionOpensInView()

    @Test fun aSessionOfAnotherDeviceLeavesTheSidebarOpeningAtItsTop() {
        workspace()
        velo.shows(state(many + "theirs", "theirs"))
        sidebar()
        assertEquals(true, listed("s0"))
        assertEquals(false, listed("theirs"))
    }

    // The sidebar stands beside the panes.

    private fun remoteMenu(remote: String) {
        compose.onNodeWithTag("remote-menu-$remote").performClick()
        settle()
        compose.onNodeWithText("New Session").performClick()
        settle()
    }

    private fun palette(command: String) {
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(command)
        settle()
        compose.onNodeWithTag(paletteRowTag(command)).performClick()
        settle()
    }

    /** [ask] has the session made on the remote [on], whose sessions were [before]: its row comes into view. */
    private fun shows(on: () -> HostConnection, before: List<String>, ask: () -> Unit) {
        ShadowVeloCore.commandsByCore.clear()
        ask()
        val conn = on()
        val tag = asked(conn)
        assertEquals("that remote is on screen", conn, app.active)
        conn.onCreated("session:new", "", tag)
        settle()
        assertEquals("the state lists it later", false, listed("new"))
        conn.shows(state(before + "new", "new"))
        assertInView("new")
    }

    @Config(qualifiers = Beside)
    @Test fun aRemotesMenu() {
        workspace()
        sidebar()
        shows({ velo }, many) { remoteMenu("velo") }
    }

    @Config(qualifiers = Beside)
    @Test fun aRemotesMenuAboveTheOtherRemotesRows() {
        workspace()
        sidebar()
        scrollTo("add")
        shows({ velo }, many) { palette("New Session") }
    }

    /** The list keeps pi's row at its top as velo's rows come above it. */
    @Config(qualifiers = Beside)
    @Test fun aRemotesMenuJustAboveTheRowAtTheListsTop() {
        workspace()
        sidebar()
        scrollTo("h:${app.saved.last().id}")
        shows({ velo }, many) { palette("New Session") }
        // The state is there a frame before the list is laid out with it, when pi's row still has the new one's place.
        assertEquals("the list looks once the row is above its top", Float.NEGATIVE_INFINITY, reorder.asked.first()[0])
    }

    @Config(qualifiers = Beside)
    @Test fun theButtonUnderARemoteWithoutSessions() {
        workspace(onPi = emptyList())
        sidebar()
        scrollTo("add")
        shows({ pi }, emptyList()) { compose.onNodeWithTag("remote-new-session-pi").performClick(); settle() }
    }

    @Config(qualifiers = Beside)
    @Test fun thePalette() {
        workspace()
        sidebar()
        shows({ velo }, many) { palette("New Session") }
    }

    @Config(qualifiers = Beside)
    @Test fun thePaletteOnAnotherRemote() {
        workspace()
        sidebar()
        shows({ pi }, many.map { "p$it" }) { palette("New Session on › pi") }
    }

    @Config(qualifiers = Beside)
    @Test fun theOverviewsChip() {
        workspace()
        compose.runOnIdle { app.settings.saveOverviewNewSessionChip(true) }
        sidebar()
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        shows({ velo }, many) {
            compose.onNodeWithContentDescription("New Session").performScrollTo().performClick()
            settle()
        }
    }

    @Config(qualifiers = Beside)
    @Test fun theButtonWhereThePanesOfARemoteWithoutSessionsWouldBe() {
        workspace(onPi = emptyList(), active = "pi")
        sidebar()
        shows({ pi }, emptyList()) {
            compose.onNode(hasText("New Session") and !hasAnyAncestor(hasTestTag("sidebar"))).performClick()
            settle()
        }
    }

    /** What a home screen shortcut sends, which `HomeShortcutNewTabTest` follows: no control of the workspace asks. */
    @Config(qualifiers = Beside)
    @Test fun aHomeScreenShortcut() {
        workspace(onPi = emptyList(), active = "pi")
        sidebar()
        shows({ pi }, emptyList()) { pi.op("newSession") }
    }

    @Config(qualifiers = Beside)
    @Test fun aSecondAddressOfTheServer() {
        workspace(hostId = "host-1")
        assertNull("pi is velo's server by another address", app.ownConnection(app.saved.last()))
        sidebar()
        scrollTo("add")
        ShadowVeloCore.commandsByCore.clear()
        remoteMenu("pi")
        val tag = asked(velo)
        velo.onCreated("session:new", "", tag)
        velo.shows(state(many + "new", "new").copy(serverHostId = "host-1"))
        assertInView("new")
    }

    @Config(qualifiers = Beside)
    @Test fun itComesIntoViewAlsoWhenThePersonHasGoneElsewhereMeanwhile() {
        workspace()
        sidebar()
        remoteMenu("velo")
        app.activate("https://pi.example.ts.net")
        settle()
        // And the core names no request, as it does for one sent without a number.
        velo.onCreated("session:new", "", -1)
        velo.shows(state(many + "new", "s3"))
        assertEquals(pi, app.active)
        assertInView("new")
    }

    @Config(qualifiers = Beside)
    @Test fun aNewTabScrollsNothing() {
        workspace()
        sidebar()
        scrollTo("s:${app.saved.first().id}session:s39")
        val session = state(many, "s0")
        velo.op("newWindow", "session" to "session:s0")
        velo.onCreated("session:s0", "w", 1)
        velo.shows(session.copy(sessions = session.sessions.map { s -> if (s.label == "s0") s.copy(tabs = s.tabs!! + TabInfo("w", label = "w", program = "zsh")) else s }))
        assertNull(app.madeSession.last)
        assertEquals("the list stays", false, listed("s0"))
    }

    @Config(qualifiers = Beside)
    @Test fun aRefusedRequestLeavesNothingThatWaits() {
        workspace()
        sidebar()
        remoteMenu("velo")
        velo.onError("conflict", "The server has as many sessions as it allows", "")
        settle()
        compose.mainClock.advanceTimeBy(5_000)
        velo.shows(state(many + "theirs"))
        assertNull(app.madeSession.last)
        assertEquals(true, listed("s0"))
        assertEquals(false, listed("theirs"))
    }

    private companion object {
        /** An unfolded Fold held sideways: the sidebar stands beside the panes, unasked. */
        const val Beside = "w1088dp-h821dp-420dpi"
    }
}
