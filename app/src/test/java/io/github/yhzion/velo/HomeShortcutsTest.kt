package io.github.yhzion.velo

import android.app.Application
import android.content.Intent
import android.net.Uri
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The app's side of a home-screen shortcut (#545): the intent it takes, the input it gives the core's rule, the words
 * of the notice and the labels of the shortcut. The rule itself is the core's (`native/src/rex/Shortcut.zig`,
 * `zig build test`); a JVM test cannot load it, so a fake stands in where one is needed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeShortcutsTest {
    private val remote = Remote("remote:r1", "Studio", "https://rex.example.ts.net")
    private val state = UiState(
        status = "connected",
        sessions = listOf(
            SessionInfo("session:a", "Work", tabs = listOf(TabInfo("window:a1", label = "build", active = true), TabInfo("window:a2", label = "logs"))),
            SessionInfo("session:b", "", tabs = null),
        ),
        session = "session:a", window = "window:a1",
    )

    /** Takes the addresses the core makes, and nothing else, as the core's `parse` does. */
    private object FakeRules : ShortcutRules {
        override fun address(target: ShortcutTarget) = "velo-shortcut://open/${target.remote}/${target.session}" + (target.tab?.let { "/$it" } ?: "")
        override fun parse(address: String): ShortcutTarget? {
            val parts = address.removePrefix("velo-shortcut://open/").takeIf { it != address }?.split('/') ?: return null
            return when (parts.size) {
                2 -> ShortcutTarget(parts[0], parts[1])
                3 -> ShortcutTarget(parts[0], parts[1], parts[2])
                else -> null
            }
        }
        override fun open(input: ShortcutInput) = null
        override val lateMs = 20_000L
    }

    @Test fun aShortcutsIntentIsReadOnlyWithItsActionAndAnAddress() {
        val address = FakeRules.address(ShortcutTarget("remote:r1", "session:a", "window:a1"))
        fun intent(action: String?, data: String?) = Intent(action).also { i -> data?.let { i.data = Uri.parse(it) } }
        assertEquals(address, HomeShortcuts.address(intent(HomeShortcuts.OPEN, address), FakeRules))
        // Another action, no data, or data the rule does not take: not a shortcut.
        assertNull(HomeShortcuts.address(intent(Intent.ACTION_VIEW, address), FakeRules))
        assertNull(HomeShortcuts.address(intent(HomeShortcuts.OPEN, null), FakeRules))
        assertNull(HomeShortcuts.address(intent(HomeShortcuts.OPEN, "https://rex.example.ts.net"), FakeRules))
        assertNull(HomeShortcuts.address(null, FakeRules))
    }

    @Test fun theRulesInputHoldsIdsAndTheRemotesStateInTheShapeTheCoreReads() {
        val input = shortcutInput(ShortcutTarget("remote:r1", "session:a", "window:a2"), listOf(remote, Remote("remote:r2", "", "x")),
            state, connected = true, failed = false, late = true)
        val json = Json.parseToJsonElement(Json.encodeToString(ShortcutInput.serializer(), input)).jsonObject
        // Every field of `Shortcut.Input`, and no server address anywhere.
        assertEquals(setOf("target", "saved", "connected", "failed", "late", "sessions", "session", "tab"), json.keys)
        assertEquals(listOf("remote:r1", "remote:r2"), json.getValue("saved").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("window:a2", json.getValue("target").jsonObject.getValue("tab").jsonPrimitive.content)
        val sessions = json.getValue("sessions").jsonArray.map { it.jsonObject }
        assertEquals(listOf("window:a1", "window:a2"), sessions[0].getValue("tabs").jsonArray.map { it.jsonPrimitive.content })
        // Tabs not known yet cross as null, which the rule waits on, not as none.
        assertEquals(JsonNull, sessions[1].getValue("tabs"))
        assertEquals("session:a", json.getValue("session").jsonPrimitive.content)
        assertEquals("window:a1", json.getValue("tab").jsonPrimitive.content)
        assertFalse(json.toString().contains("https://"))

        // A remote with no state yet: no sessions, nothing shown, and a session target's tab as null.
        val bare = Json.parseToJsonElement(Json.encodeToString(ShortcutInput.serializer(),
            shortcutInput(ShortcutTarget("remote:r1", "session:a"), listOf(remote), null, connected = false, failed = true, late = false))).jsonObject
        assertEquals(0, bare.getValue("sessions").jsonArray.size)
        assertEquals(JsonNull, bare.getValue("session"))
        // Its target's tab is left out, which `Shortcut.Target` reads as null.
        assertTrue(bare.getValue("target").jsonObject["tab"].let { it == null || it == JsonNull })
    }

    @Test fun eachStepIsTheCoresStepOfTheSameName() {
        val zig = source("../native/src/rex/Shortcut.zig", "native/src/rex/Shortcut.zig")
        val body = Regex("""pub const Step = enum \{(.*?)\n\};""", RegexOption.DOT_MATCHES_ALL).find(zig)!!.groupValues[1]
        val names = Regex("""^\s{4}(\w+),""", RegexOption.MULTILINE).findAll(body).map { it.groupValues[1] }.toList()
        assertEquals(names, ShortcutStep.entries.map { it.wire })
    }

    @Test fun onlyTheStepsThatWaitForTheRemoteGoOnByThemselves() {
        assertEquals(setOf(ShortcutStep.Wait, ShortcutStep.SelectSession, ShortcutStep.SelectTab), ShortcutStep.entries.filter { it.opening }.toSet())
    }

    @Test fun theNoticeNamesTheTargetAsTheSidebarDoes() {
        val tab = ShortcutTarget("remote:r1", "session:a", "window:a2")
        fun text(step: ShortcutStep, target: ShortcutTarget? = tab, choices: List<ShortcutChoice> = emptyList(), s: UiState? = state) =
            shortcutNoticeText(target, ShortcutOpening(step, choices), remote, s)
        assertEquals("Opening logs…", text(ShortcutStep.SelectTab))
        assertEquals("Opening Work…", text(ShortcutStep.SelectSession, ShortcutTarget("remote:r1", "session:a")))
        // Before the remote's state names them, the remote is what opens.
        assertEquals("Opening Studio…", text(ShortcutStep.Wait, s = null))
        assertEquals("Studio is not reachable.", text(ShortcutStep.Offline, s = null))
        assertEquals("logs did not open.", text(ShortcutStep.Stalled))
        assertEquals("This shortcut's remote is no longer on this phone.", shortcutNoticeText(tab, ShortcutOpening(ShortcutStep.RemoteGone), null, null))
        assertEquals("This shortcut's session is closed.", text(ShortcutStep.SessionGone, ShortcutTarget("remote:r1", "session:gone")))
        assertEquals("This shortcut's session is closed. Choose another session on Studio.",
            text(ShortcutStep.SessionGone, ShortcutTarget("remote:r1", "session:gone"), listOf(ShortcutChoice("session:a"))))
        assertEquals("This shortcut's tab is closed. Choose another tab of Work.",
            text(ShortcutStep.TabGone, ShortcutTarget("remote:r1", "session:a", "window:gone"), listOf(ShortcutChoice("session:a", "window:a1"))))
    }

    @Test fun aChoiceIsCalledByItsTabsOrItsSessionsName() {
        assertEquals("build", shortcutChoiceLabel(ShortcutChoice("session:a", "window:a1"), state))
        assertEquals("Work", shortcutChoiceLabel(ShortcutChoice("session:a"), state))
        // A session with no label, and ids the state does not hold.
        assertEquals("Session", shortcutChoiceLabel(ShortcutChoice("session:b"), state))
        assertEquals("Tab", shortcutChoiceLabel(ShortcutChoice("session:a", "window:zz"), state))
        assertEquals("Tab", shortcutChoiceLabel(ShortcutChoice("session:a", "window:a1"), null))
    }

    @Test fun aShortcutIsLabelledWithItsUnitAndWhereItIs() {
        assertEquals(ShortcutLabels("build", "Studio · Work · build"), shortcutLabels("Studio", "Work", "build"))
        assertEquals(ShortcutLabels("Work", "Studio · Work"), shortcutLabels("Studio", "Work"))
        assertEquals(ShortcutLabels("Tab", "Studio · Work"), shortcutLabels("Studio", "Work", " "))
    }

    private fun source(vararg paths: String) = paths.map(::File).first { it.isFile }.readText()
}
