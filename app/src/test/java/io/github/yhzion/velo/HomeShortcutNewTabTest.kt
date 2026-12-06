package io.github.yhzion.velo

import android.app.Application
import android.content.pm.ShortcutManager
import androidx.compose.ui.test.junit4.createComposeRule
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
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * A shortcut that opens a new tab on a saved remote (#671), on the app's side: what pinning it puts in its intent, the
 * input the core's rule gets, the notice's words, and what the gate sends over a real [AppController] and connection.
 * The rule itself is the core's (`Shortcut.zig`, `zig build test`); a JVM test cannot load it, so a stand-in answers
 * here as the core does for each state ([newTabRules]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class HomeShortcutNewTabTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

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
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.selected.clear()
    }

    @After fun stop() = app.destroy()

    private fun state(session: String?, window: String?, sessions: List<SessionInfo> = twoSessions) =
        UiState(status = "connected", sessions = sessions, session = session, window = window)

    private val twoSessions = listOf(
        SessionInfo("session:a", "build", tabs = listOf(TabInfo("window:a1", label = "zsh"))),
        SessionInfo("session:b", "logs", tabs = listOf(TabInfo("window:b1", label = "tail"))),
    )

    /**
     * Answers as `Shortcut.open` does for a new tab: a `newWindow` in the shortcut's session, else in the one the remote
     * shows; a `newSession` only on a remote that lists none, and a wait on one that lists sessions but shows none (a
     * parked one). It asks once, then is ready when a tab that was not there shows; [late] answers an asked attempt as
     * late.
     */
    private fun newTabRules(target: ShortcutTarget, late: () -> Boolean = { false }) = RecordingShortcutRules({ target }) { input ->
        val asked = input.asked
        val session = target.session ?: input.session
        when {
            !input.connected -> ShortcutOpening(ShortcutStep.Wait)
            asked == null && session != null ->
                ShortcutOpening(ShortcutStep.NewTab, session = session, asked = ShortcutAsked(session, input.sessions.first { it.session == session }.tabs!!))
            asked == null && input.sessions.isEmpty() -> ShortcutOpening(ShortcutStep.NewSession, asked = ShortcutAsked(null, emptyList()))
            asked == null -> ShortcutOpening(ShortcutStep.Wait)
            asked.session != null && input.session == asked.session && input.tab != null && input.tab !in asked.before -> ShortcutOpening(ShortcutStep.Ready)
            asked.session == null && input.session != null && input.tab != null && input.session !in asked.before -> ShortcutOpening(ShortcutStep.Ready)
            late() -> ShortcutOpening(ShortcutStep.Stalled)
            else -> ShortcutOpening(ShortcutStep.Wait)
        }
    }

    private fun show(rules: ShortcutRules) = compose.setContent {
        VeloTheme(size = UiSize.Medium) {
            homeShortcutGate(app, "velo-shortcut://new/test", rules, leave = { left++ }, reconnect = {}).notice?.invoke()
        }
    }

    private fun sent(op: String) = ShadowVeloCore.commands.filter { it.contains("\"op\":\"$op\"") }

    @Test fun aNewTabInTheChosenSessionSendsOneNewWindowNamingItAndEndsWhenTheTabShows() {
        compose.runOnIdle { conn.publish(state("session:b", "window:b1")) }
        val rules = newTabRules(ShortcutTarget(remote.id, "session:a", newTab = true))
        show(rules)
        compose.waitForIdle()
        // The request plain New Tab sends, naming the chosen session (the core shows it first), and nothing else.
        assertEquals(listOf("""{"op":"newWindow","tag":1,"session":"session:a"}"""), sent("newWindow"))
        assertEquals(emptyList<String>(), ShadowVeloCore.selected)
        assertEquals(emptyList<String>(), sent("selectWindow"))
        // What it asked for goes back to the rule, which waits on it instead of asking again.
        assertEquals(ShortcutAsked("session:a", listOf("window:a1")), rules.inputs.last().asked)

        // The remote's state changes before the tab comes: no second tab.
        compose.runOnIdle { conn.publish(state("session:b", "window:b1", twoSessions + SessionInfo("session:c", "c", tabs = emptyList()))) }
        compose.waitForIdle()
        assertEquals(1, sent("newWindow").size)
        assertEquals(0, left)

        // The new tab shows in the chosen session: the opening is over, and the workspace takes it from there.
        compose.runOnIdle { conn.publish(state("session:a", "window:a2")) }
        compose.waitForIdle()
        assertEquals(1, left)
        assertEquals(1, sent("newWindow").size)
    }

    @Test fun aNewTabWithNoSessionOnARemoteThatListsNoneMakesOneSession() {
        compose.runOnIdle { conn.publish(state(null, null, sessions = emptyList())) }
        val rules = newTabRules(ShortcutTarget(remote.id, null, newTab = true))
        show(rules)
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newSession","tag":1}"""), sent("newSession"))
        assertEquals(emptyList<String>(), sent("newWindow"))
        compose.runOnIdle { conn.publish(state(null, null, sessions = emptyList()).copy(server = "again")) }
        compose.waitForIdle()
        assertEquals(1, sent("newSession").size)
    }

    @Test fun aNewTabWithNoSessionOnAParkedRemoteMakesNoSessionAndOpensInTheOneItThenShows() {
        // Connected and listing its sessions, but showing none, as a parked remote does.
        compose.runOnIdle { conn.publish(state(null, null)) }
        val rules = newTabRules(ShortcutTarget(remote.id, null, newTab = true))
        show(rules)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), sent("newSession"))
        assertEquals(emptyList<String>(), sent("newWindow"))

        // Activated, it shows a session: the new tab opens there, once.
        compose.runOnIdle { conn.publish(state("session:b", "window:b1")) }
        compose.waitForIdle()
        assertEquals(listOf("""{"op":"newWindow","tag":1,"session":"session:b"}"""), sent("newWindow"))
        assertEquals(ShortcutAsked("session:b", listOf("window:b1")), rules.inputs.last().asked)
        compose.runOnIdle { conn.publish(state("session:b", "window:b2")) }
        compose.waitForIdle()
        assertEquals(1, left)
        assertEquals(emptyList<String>(), sent("newSession"))
        assertEquals(1, sent("newWindow").size)
    }

    @Test fun tryAgainAsksForTheNewTabAgain() {
        compose.runOnIdle { conn.publish(state("session:b", "window:b1")) }
        val rules = newTabRules(ShortcutTarget(remote.id, "session:a", newTab = true), late = { true })
        show(rules)
        compose.waitForIdle()
        assertEquals(1, sent("newWindow").size)
        compose.onNodeWithTag("shortcut-retry").performClick()
        compose.waitForIdle()
        // A new attempt has asked for nothing yet, so it asks once more.
        assertEquals(2, sent("newWindow").size)
    }

    @Test fun eachMenusShortcutIsPinnedWithItsAddressAsItsIntentsData() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val manager = context.getSystemService(ShortcutManager::class.java)
        shadowOf(manager).setIsRequestPinShortcutSupported(true)
        val asked = mutableListOf<ShortcutTarget>()
        // The core makes the address; this stand-in only tells the targets apart.
        val rules = RecordingShortcutRules({ error("not read") }) { error("not opened") }.let { base ->
            object : ShortcutRules by base {
                override fun address(target: ShortcutTarget): String {
                    asked += target
                    return "velo-test://${target.remote}/${target.session}/${target.newTab}"
                }
            }
        }
        val studio = Remote("remote:r1", "Studio", "https://rex.example.ts.net")
        val shown = state("session:a", "window:a1")

        // The session's menu: a new tab in that session.
        val (inSession, sessionLabels) = newTabShortcut(studio, "session:a", shown)
        assertEquals(ShortcutTarget("remote:r1", "session:a", newTab = true), inSession)
        assertEquals(ShortcutLabels("New tab · build", "New tab · Studio · build"), sessionLabels)
        assertTrue(HomeShortcuts.pin(context, rules, inSession, sessionLabels))
        // The remote's menu: a new tab where New Tab would open it.
        val (onRemote, remoteLabels) = newTabShortcut(studio, null, shown)
        assertEquals(ShortcutTarget("remote:r1", null, newTab = true), onRemote)
        assertEquals(ShortcutLabels("New tab · Studio", "New tab · Studio"), remoteLabels)
        assertTrue(HomeShortcuts.pin(context, rules, onRemote, remoteLabels))

        assertEquals(listOf(inSession, onRemote), asked)
        val pinned = manager.pinnedShortcuts.associateBy { it.id }
        for ((address, label) in listOf("velo-test://remote:r1/session:a/true" to "New tab · build", "velo-test://remote:r1/null/true" to "New tab · Studio")) {
            val info = pinned.getValue(address)
            assertEquals(HomeShortcuts.OPEN, info.intent!!.action)
            assertEquals(address, info.intent!!.dataString)
            assertEquals(label, info.shortLabel.toString())
        }

        // Renamed, the remote and the session make the same target: a pinned shortcut still finds them.
        val renamed = shown.copy(sessions = twoSessions.map { if (it.id == "session:a") it.copy(label = "release") else it })
        assertEquals(inSession, newTabShortcut(studio.copy(label = "Studio 2"), "session:a", renamed).first)
        assertEquals(ShortcutLabels("New tab · release", "New tab · Studio 2 · release"), newTabShortcut(studio.copy(label = "Studio 2"), "session:a", renamed).second)

        // A home screen that pins nothing is asked nothing.
        shadowOf(manager).setIsRequestPinShortcutSupported(false)
        assertFalse(HomeShortcuts.supported(context))
        assertFalse(HomeShortcuts.pin(context, rules, inSession, sessionLabels))
        assertEquals(2, asked.size)
    }

    @Test fun theRulesInputCarriesTheNewTabsTargetAndWhatItAsked() {
        val target = ShortcutTarget("remote:r1", null, newTab = true)
        val asked = ShortcutAsked("session:a", listOf("window:a1"))
        val progress = ShortcutProgress.start(target, now = 0, process = "p").copy(asked = asked)
        val json = Json.parseToJsonElement(Json.encodeToString(ShortcutInput.serializer(),
            shortcutInput(target, listOf(Remote("remote:r1", "Studio", "x")), state("session:a", "window:a1"), connected = true,
                failureDial = null, progress = progress, waitedMs = 0))).jsonObject
        // In the shape `Shortcut.open` reads: `new_tab`, a null session, and `asked` with its session and tabs then.
        val t = json.getValue("target").jsonObject
        assertTrue(t.getValue("new_tab").jsonPrimitive.boolean)
        assertEquals(JsonNull, t.getValue("session"))
        val a = json.getValue("asked").jsonObject
        assertEquals("session:a", a.getValue("session").jsonPrimitive.content)
        assertEquals(listOf("window:a1"), a.getValue("before").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun whatAnAttemptAskedForOutlivesARecreatedActivityButNotTheAttempt() {
        val asked = ShortcutAsked(null, listOf("session:a"))
        val progress = ShortcutProgress.start(ShortcutTarget("remote:r1", null, newTab = true), now = 0, process = "p").copy(asked = asked)
        // Recreated, in this process or another, it does not ask again for a tab it may already have made.
        assertEquals(asked, ShortcutProgress.decode(ShortcutProgress.encode(progress))!!.asked)
        assertEquals(asked, progress.restoredIn("p2", now = 10).asked)
        // Try Again and a choice are new attempts, which ask again; a choice keeps the shortcut a new tab's.
        assertNull(progress.nextAttempt(now = 5, dials = 3).asked)
        assertNull(progress.nextAttempt(now = 5, dials = null, next = progress.target!!.copy(session = "session:b")).asked)
        // Saved state from before #671, with no `asked`, still reads.
        assertEquals(ShortcutTarget("remote:r1", "session:a"),
            ShortcutProgress.decode("""{"target":{"remote":"remote:r1","session":"session:a"},"attempt":0,"startedAt":0,"sinceDial":0,"process":"p"}""")!!.target)
    }

    @Test fun theNoticeSaysWhereTheNewTabOpens() {
        val studio = Remote("remote:r1", "Studio", "x")
        val shown = state("session:b", "window:b1")
        fun text(target: ShortcutTarget, step: ShortcutStep, session: String? = null, s: UiState? = shown) =
            shortcutNoticeText(target, ShortcutOpening(step, session = session), studio, s)
        val inA = ShortcutTarget("remote:r1", "session:a", newTab = true)
        assertEquals("Opening a new tab in build…", text(inA, ShortcutStep.NewTab, "session:a"))
        assertEquals("Opening a new tab in build…", text(inA, ShortcutStep.Wait))
        assertEquals("The new tab in build did not open.", text(inA, ShortcutStep.Stalled))
        // With no session it opens on the remote, and in the session the rule names once there is one.
        val bare = ShortcutTarget("remote:r1", null, newTab = true)
        assertEquals("Opening a new tab on Studio…", text(bare, ShortcutStep.Wait, s = null))
        assertEquals("Opening a new tab on Studio…", text(bare, ShortcutStep.NewSession))
        assertEquals("Opening a new tab in logs…", text(bare, ShortcutStep.NewTab, "session:b"))
        assertEquals("The new tab on Studio did not open.", text(bare, ShortcutStep.Stalled))
        assertEquals("Studio is not reachable.", text(bare, ShortcutStep.Offline, s = null))
    }
}
