package io.github.yhzion.velo

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.LinkTap
import io.github.yhzion.velo.ui.PairingLinkRefused
import io.github.yhzion.velo.ui.RexLink
import io.github.yhzion.velo.ui.RexTap
import io.github.yhzion.velo.ui.TerminalLink
import io.github.yhzion.velo.ui.linkTap
import io.github.yhzion.velo.ui.openRexTap
import io.github.yhzion.velo.ui.rexTap
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The tab a `rex://tab/<window id>` link names (#860), over a real [AppController] and connection: it is found on the
 * remote Velo is connected to that lists it and opens as a home-screen shortcut's tab does, and a tab no connected
 * remote lists opens nothing. What a tap on a `rex://` link sends where is here too. The shortcut's rule itself is the
 * core's (`Shortcut.zig`); where one is needed, a stand-in takes the addresses the core makes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class RexLinkGateTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val a1 = "window:00000000-0000-7000-8000-0000000000a1"
    private val a2 = "window:00000000-0000-7000-8000-0000000000a2"
    private lateinit var app: AppController
    private lateinit var remote: Remote
    private lateinit var conn: HostConnection
    private var left = 0

    @Before fun start() {
        val (a, r) = appWithOneRemote(ApplicationProvider.getApplicationContext<Application>())
        app = a
        remote = r
        conn = checkNotNull(app.connectionOf(r))
        awaitFirstDial(conn)
    }

    @After fun stop() = app.destroy()

    /** The remote up, showing session `a` (`Work`) with two tabs, the first of them. */
    private fun listTheTabs() = UiState(
        status = "connected",
        sessions = listOf(SessionInfo("session:a", "Work", tabs = listOf(TabInfo(a1, label = "build", active = true), TabInfo(a2, label = "logs")))),
        session = "session:a", window = a1,
    )

    private fun show(window: String, rules: ShortcutRules) = compose.setContent {
        VeloTheme(size = UiSize.Medium) { rexTabGate(app, window, rules, leave = { left++ }).notice?.invoke() }
    }

    /**
     * Lets the opening end in [leave], as a shortcut's does once its target shows: the test's clock goes on by a
     * second and compose runs to idle. No wall-clock time is waited on, so a slow host spends the same frames (#860).
     */
    private fun awaitLeft() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals("the opening did not end in leave", 1, left)
    }

    @Test fun aTabAConnectedRemoteListsOpensAsAShortcutsTabDoes() {
        compose.runOnIdle { conn.publish(listTheTabs()) }
        val rules = AddressRules(20_000L) { ShortcutOpening(ShortcutStep.Ready) }
        show(a2, rules)
        awaitLeft()
        // The link became the shortcut to that remote's session's tab, and the opening ended as that one does.
        assertEquals(listOf("velo-shortcut://open/${remote.id}/session:a/$a2"), rules.parsed)
        val asked = rules.inputs.last()
        assertEquals(ShortcutTarget(remote.id, "session:a", a2), asked.target)
        assertTrue(asked.connected)
    }

    @Test fun aTabLinkSpellsWithoutTheKindsPrefixToo() {
        compose.runOnIdle { conn.publish(listTheTabs()) }
        val rules = AddressRules(20_000L) { ShortcutOpening(ShortcutStep.Ready) }
        show(a2.removePrefix("window:"), rules)
        awaitLeft()
        assertEquals(listOf("velo-shortcut://open/${remote.id}/session:a/$a2"), rules.parsed)
    }

    @Test fun aTabARemoteListsAfterTheLinkCameOpensThen() {
        // Velo starts from a link: the remote is up and lists no tab yet, then its session's tabs come.
        compose.runOnIdle { conn.publish(UiState(status = "connected")) }
        val rules = AddressRules(20_000L) { ShortcutOpening(ShortcutStep.Ready) }
        show(a2, rules)
        compose.waitForIdle()
        compose.onNodeWithText("Opening the tab…").assertIsDisplayed()
        assertEquals(emptyList<ShortcutInput>(), rules.inputs)
        // As a shortcut's opening takes a state that comes mid-way (HomeShortcutGateTest): compose's own sync brings it.
        compose.runOnIdle { conn.publish(listTheTabs()) }
        compose.waitForIdle()
        awaitLeft()
        assertEquals(listOf("velo-shortcut://open/${remote.id}/session:a/$a2"), rules.parsed)
    }

    @Test fun aTabNoConnectedRemoteListsOpensNothing() {
        compose.runOnIdle { conn.publish(listTheTabs()) }
        val rules = AddressRules(1_000L) { ShortcutOpening(ShortcutStep.Ready) }
        show("window:00000000-0000-7000-8000-0000000000ff", rules)
        // The test's clock goes past the opening's deadline.
        compose.mainClock.advanceTimeBy(rules.lateMs + 1_000)
        compose.waitForIdle()
        compose.onNodeWithText(REX_TAB_NOT_FOUND).assertIsDisplayed()
        // No shortcut was made of it, so the shortcut's rule was never asked.
        assertEquals(emptyList<String>(), rules.parsed)
        assertEquals(emptyList<ShortcutInput>(), rules.inputs)
        assertEquals(0, left)
        compose.onNodeWithTag("rex-tab-leave").performClick()
        compose.waitForIdle()
        assertEquals(1, left)
    }

    @Test fun aTabOfARemoteThatIsDownIsNotFound() {
        // The remote lists the tab, but Velo is not connected to it.
        compose.runOnIdle { conn.publish(listTheTabs().copy(status = "offline")) }
        val rules = AddressRules(1_000L) { ShortcutOpening(ShortcutStep.Ready) }
        show(a2, rules)
        compose.mainClock.advanceTimeBy(rules.lateMs + 1_000)
        compose.waitForIdle()
        compose.onNodeWithText(REX_TAB_NOT_FOUND).assertIsDisplayed()
        assertEquals(emptyList<String>(), rules.parsed)
        assertEquals(0, left)
    }

    @Test fun aTabThatClosedBeforeTheLinkOpenedIsCalledTheLinks() {
        compose.runOnIdle { conn.publish(listTheTabs()) }
        val rules = AddressRules(20_000L) { ShortcutOpening(ShortcutStep.TabGone, listOf(ShortcutChoice("session:a", a1))) }
        show(a2, rules)
        compose.waitForIdle()
        compose.onNodeWithText("This link's tab is closed. Choose another tab of Work.").assertIsDisplayed()
        assertEquals(0, left)
    }

    @Test fun aTabIsFoundOnTheFirstConnectedRemoteThatListsIt() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val studio = Remote("remote:studio", "Studio", "https://studio.example.com")
        val gone = Remote("remote:gone", "Gone", "https://gone.example.com", disconnected = true)
        val up = fakeConnection(context, UiState(status = "connected", sessions = listOf(
            SessionInfo("session:a", tabs = listOf(TabInfo(a1))), SessionInfo("session:b", tabs = null))))
        val down = fakeConnection(context, UiState(status = "offline", sessions = listOf(SessionInfo("session:c", tabs = listOf(TabInfo(a2))))))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ShortcutTarget("remote:studio", "session:a", a1), rexTabPlace(a1, listOf(studio, gone)) { if (it === studio) up else down })
        // A tab of a remote that is down is not found, though the remote lists it.
        assertNull(rexTabPlace(a2, listOf(Remote("remote:off", "Off", "https://off.example.com"))) { down })
        // A session whose tabs Velo has not listed, and a tab on no remote: not found.
        assertNull(rexTabPlace(a2, listOf(studio)) { up })
        assertNull(rexTabPlace("window:none", listOf(studio)) { up })
        // A remote the user disconnected is not opened for a link, though the connection behind it is up and lists the tab.
        assertNull(rexTabPlace(a1, listOf(gone)) { up })
    }

    @Test fun aShareLinkRequiresTheExactSessionTabAndInstanceWithoutChoosingAnAmbiguousRemote() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val a = Remote("remote:a", "A", "https://a.example")
        val b = Remote("remote:b", "B", "https://b.example")
        val same = listTheTabs().copy(serverInstanceId = "live")
        val onA = fakeConnection(context, same)
        val onB = fakeConnection(context, same.copy(serverInstanceId = "other"))
        shadowOf(Looper.getMainLooper()).idle()
        fun locate(link: RexLink.Session, remotes: List<Remote> = listOf(a, b)) =
            rexSessionPlace(link, remotes) { if (it.id == a.id) onA else onB }
        assertEquals(RexSessionPlace.Found(a, onA), locate(RexLink.Session("session:a", "live", a2)))
        assertEquals(RexSessionPlace.Ambiguous, locate(RexLink.Session("session:a", window = a2)))
        assertNull(locate(RexLink.Session("session:gone", "live", a2)))
        assertNull(locate(RexLink.Session("session:a", "old", a2)))
        assertNull(locate(RexLink.Session("session:a", "live", "window:gone")))
        assertNull(locate(RexLink.Session("session:a", "live", a2), listOf(a.copy(disconnected = true), b)))
    }

    @Test fun aShareLinkWaitsForTheListedTabThenNavigatesOnlyToIt() {
        val before = listTheTabs().copy(serverInstanceId = "live")
        val link = RexLink.Session("session:a", "live", a2)
        fun selections() = ShadowVeloCore.commands.filter { "\"op\":\"selectWindow\"" in it }
        compose.runOnIdle {
            ShadowVeloCore.commands.clear()
            conn.publish(before.copy(sessions = emptyList()))
        }
        compose.setContent {
            VeloTheme(size = UiSize.Medium) { rexSessionGate(app, link, 20_000L, leave = { left++ }).notice?.invoke() }
        }
        compose.onNodeWithText("Opening the tab…").assertIsDisplayed()
        assertTrue(selections().isEmpty())
        compose.runOnIdle { conn.publish(before) }
        compose.waitForIdle()
        assertEquals(listOf("{\"op\":\"selectWindow\",\"session\":\"session:a\",\"window\":\"$a2\"}"), selections())
        assertEquals(0, left)
        compose.runOnIdle { conn.publish(before.copy(window = a2)) }
        awaitLeft()
    }

    @Test fun aVanishedTabDoesNotLeaveThePreviousRemote() {
        lateinit var other: HostConnection
        val target = listTheTabs().copy(serverInstanceId = "other")
        compose.runOnIdle {
            conn.publish(listTheTabs().copy(serverInstanceId = "live"))
            app.addRemote("Other", "https://other.example.com")
            other = checkNotNull(app.connectionOf(app.saved.last()))
            other.publish(target)
        }
        compose.setContent {
            VeloTheme(size = UiSize.Medium) {
                rexSessionGate(app, RexLink.Session("session:a", "other", a2), 20_000L, leave = { left++ }).notice?.invoke()
            }
        }
        compose.waitForIdle()
        assertTrue(app.active === other)
        compose.runOnIdle { other.publish(target.copy(sessions = emptyList())) }
        compose.onNodeWithText("Velo couldn't open this tab.").assertIsDisplayed()
        assertTrue(app.active === conn)
        assertEquals(0, left)
    }

    @Test fun aTapOnASettingsLinkOpensSettingsAndATabLinkOpensItsTab() {
        val settings = mutableListOf<RexLink.Settings>()
        val tabs = mutableListOf<String>()
        val c = fakeConnection(ApplicationProvider.getApplicationContext<Application>(), UiState(status = "connected"))
        openRexTap(c, rexTap("rex://settings/terminal/cursor"), { settings += it }, { error("not a session link") }, { tabs += it })
        assertEquals(listOf(RexLink.Settings(listOf("terminal", "cursor"))), settings)
        assertEquals(emptyList<String>(), tabs)
        openRexTap(c, rexTap("rex://tab/$a2"), { settings += it }, { error("not a session link") }, { tabs += it })
        assertEquals(listOf(a2), tabs)
        assertEquals(1, settings.size)
        assertNull(c.error)
    }

    @Test fun aTapOnAPairingLinkSaysSoOnTheNoticeAndOpensNothing() {
        val settings = mutableListOf<RexLink.Settings>()
        val tabs = mutableListOf<String>()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val other = fakeConnection(app, UiState(status = "connected"))
        val target = "rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF"
        // The link as text, and under other words, where a program set it: the workspace takes what [LinkTap.Hidden] hides.
        val shown = linkTap(TerminalLink("url", target))
        val hidden = (linkTap(TerminalLink("url", target, set = true, shown = false)) as LinkTap.Hidden).then
        for (tap in listOf(shown, hidden)) {
            val c = fakeConnection(app, UiState(status = "connected"))
            openRexTap(c, tap as RexTap, { settings += it }, { error("pairing is not navigation") }, { tabs += it })
            assertEquals(PairingLinkRefused, c.error)
        }
        assertNull("another remote's notice", other.error)
        assertTrue(settings.isEmpty())
        assertTrue(tabs.isEmpty())
    }
}

/** A shortcut's rules that make and take the addresses the core makes, and keep what the opening asked. */
private class AddressRules(override val lateMs: Long, private val step: (ShortcutInput) -> ShortcutOpening) : ShortcutRules {
    /** The addresses the gates were opened with. */
    val parsed = mutableListOf<String>()
    val inputs = mutableListOf<ShortcutInput>()

    override fun address(target: ShortcutTarget) =
        "velo-shortcut://open/${target.remote}/${target.session}" + (target.tab?.let { "/$it" } ?: "")

    override fun parse(address: String): ShortcutTarget {
        parsed += address
        val parts = address.removePrefix("velo-shortcut://open/").split('/')
        return if (parts.size == 2) ShortcutTarget(parts[0], parts[1]) else ShortcutTarget(parts[0], parts[1], parts[2])
    }

    override fun open(input: ShortcutInput): ShortcutOpening {
        inputs += input
        return step(input)
    }
}
