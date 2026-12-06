package io.github.yhzion.velo

import android.app.Application
import android.content.Intent
import android.net.Uri
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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
        val progress = ShortcutProgress(ShortcutTarget("remote:r1", "session:a", "window:a2"), attempt = 1, startedAt = 1_000, sinceDial = 4, process = "p")
        val input = shortcutInput(progress.target!!, listOf(remote, Remote("remote:r2", "", "x")),
            state, connected = true, failureDial = 3, progress = progress, waitedMs = 2_500)
        val json = Json.parseToJsonElement(Json.encodeToString(ShortcutInput.serializer(), input)).jsonObject
        // Every field of `Shortcut.Input`, by its name there, and no server address anywhere.
        assertEquals(setOf("target", "saved", "connected", "failure_dial", "since_dial", "waited_ms", "sessions", "session", "tab", "screen"), json.keys)
        assertEquals(3L, json.getValue("failure_dial").jsonPrimitive.long)
        assertEquals(4L, json.getValue("since_dial").jsonPrimitive.long)
        assertEquals(2_500L, json.getValue("waited_ms").jsonPrimitive.long)
        assertEquals(listOf("remote:r1", "remote:r2"), json.getValue("saved").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("window:a2", json.getValue("target").jsonObject.getValue("tab").jsonPrimitive.content)
        val sessions = json.getValue("sessions").jsonArray.map { it.jsonObject }
        assertEquals(listOf("window:a1", "window:a2"), sessions[0].getValue("tabs").jsonArray.map { it.jsonPrimitive.content })
        // Tabs not known yet cross as null, which the rule waits on, not as none.
        assertEquals(JsonNull, sessions[1].getValue("tabs"))
        assertEquals("session:a", json.getValue("session").jsonPrimitive.content)
        assertEquals("window:a1", json.getValue("tab").jsonPrimitive.content)
        assertFalse(json.toString().contains("https://"))
        // The shown session's own screen: the tabs the workspace draws. This state lists a1 and a2 from the session
        // list alone, as a follow's view does while the shown session's own is lost.
        assertFalse(json.getValue("screen").jsonPrimitive.boolean)
        val drawn = shortcutInput(progress.target!!, listOf(remote), state.copy(windows = listOf(WindowInfo("window:a1"))),
            connected = true, failureDial = null, progress = progress, waitedMs = 0)
        assertTrue(Json.parseToJsonElement(Json.encodeToString(ShortcutInput.serializer(), drawn)).jsonObject.getValue("screen").jsonPrimitive.boolean)

        // A remote with no state yet and no failure kept: no sessions, nothing shown, and a session target's tab as null.
        val bare = Json.parseToJsonElement(Json.encodeToString(ShortcutInput.serializer(),
            shortcutInput(ShortcutTarget("remote:r1", "session:a"), listOf(remote), null, connected = false, failureDial = null,
                progress = progress, waitedMs = -5))).jsonObject
        assertEquals(0, bare.getValue("sessions").jsonArray.size)
        assertFalse(bare.getValue("screen").jsonPrimitive.boolean)
        assertEquals(JsonNull, bare.getValue("session"))
        assertEquals(JsonNull, bare.getValue("failure_dial"))
        // A clock that went back is no time waited (`u64` in the core).
        assertEquals(0L, bare.getValue("waited_ms").jsonPrimitive.long)
        // Its target's tab is left out, which `Shortcut.Target` reads as null.
        assertTrue(bare.getValue("target").jsonObject["tab"].let { it == null || it == JsonNull })
    }

    @Test fun aTryAgainCountsTheFailuresOfItsOwnDialAndNotAnEarlierOnes() {
        // The connection has sent 3 dials; the user taps Try Again. The attempt is set before the dial is asked for.
        val first = ShortcutProgress.start(ShortcutTarget("remote:r1", "session:a"), now = 100, process = "p")
        assertEquals(0L, first.sinceDial)
        val retry = first.nextAttempt(now = 5_000, dials = 3)
        assertEquals(1, retry.attempt)
        assertEquals(5_000L, retry.startedAt)
        assertEquals(4L, retry.sinceDial)
        assertEquals(first.target, retry.target)
        // A refusal of dial 4 that main learns of before the next frame, and a failure of dial 3 that it learns of
        // only now, cross with their own dials: the core's rule takes the first and not the second (Shortcut.zig,
        // "only a failure of the attempt's own dial or a later one counts").
        fun failureDialOf(dial: Long) = shortcutInput(retry.target!!, listOf(remote), null, connected = false, failureDial = dial,
            progress = retry, waitedMs = 0).let { it.failureDial to it.sinceDial }
        assertEquals(4L to 4L, failureDialOf(4))
        assertEquals(3L to 4L, failureDialOf(3))
        // A choice is an attempt at its own target. It asks for no dial, so it counts on from the attempt before it.
        val chosen = retry.nextAttempt(now = 9_000, dials = null, next = ShortcutTarget("remote:r1", "session:b"))
        assertEquals(ShortcutTarget("remote:r1", "session:b"), chosen.target)
        assertEquals(2, chosen.attempt)
        assertEquals(9_000L, chosen.startedAt)
        assertEquals(4L, chosen.sinceDial)
    }

    @Test fun anAttemptThatAsksForNoDialStillTakesAFailureOfTheCoresOwnRedial() {
        // A Try Again while the remote is connected (#555 recheck): the app sent 3 dials and sends none now. The link
        // drops, and the core's own redial fails: its failure carries dial 3, the app's last.
        val first = ShortcutProgress.start(ShortcutTarget("remote:r1", "session:a"), now = 100, process = "p")
        val again = first.nextAttempt(now = 5_000, dials = null)
        assertEquals(1, again.attempt)
        assertEquals(0L, again.sinceDial)
        // After a Try Again that dialed (dial 4), the next one that does not keeps counting from dial 4.
        assertEquals(4L, first.nextAttempt(now = 5_000, dials = 3).nextAttempt(now = 9_000, dials = null).sinceDial)
    }

    @Test fun savedTextThatCannotBeReadRestoresTheOpeningsStart() {
        // Text an older build wrote, whose fields this one does not read (#555 recheck): not a null in the gate's state.
        val start = ShortcutProgress.start(ShortcutTarget("remote:r1", "session:a"), now = 100, process = ShortcutProcess.id)
        val saver = shortcutProgressSaver { start }
        assertEquals(start, saver.restore("{\"target\":7}"))
        assertEquals(start, saver.restore("not json"))
        // Text it can read goes on as it was, in this process.
        val chosen = start.nextAttempt(now = 2_000, dials = 3, next = ShortcutTarget("remote:r1", "session:b"))
        assertEquals(chosen, saver.restore(ShortcutProgress.encode(chosen)))
    }

    @Test fun aRecreatedActivityGoesOnWithTheChoiceAndTheTimeWaited() {
        val chosen = ShortcutProgress(ShortcutTarget("remote:r1", "session:b", "window:b1"), attempt = 2, startedAt = 1_000, sinceDial = 6, process = "p1")
        // The same process (a font size change): nothing changes, so a wait 19 s in has 1 s left.
        assertEquals(chosen, chosen.restoredIn("p1", now = 20_000))
        // A new process (the old one was killed): the choice and the attempt stay; its new connection starts the time
        // again, and every failure it reports is its own.
        val again = chosen.restoredIn("p2", now = 50)
        assertEquals(chosen.target, again.target)
        assertEquals(2, again.attempt)
        assertEquals(50L, again.startedAt)
        assertEquals(0L, again.sinceDial)
        assertEquals("p2", again.process)
        // It crosses the saved state as its JSON, and text that is not one restores nothing.
        assertEquals(chosen, ShortcutProgress.decode(ShortcutProgress.encode(chosen)))
        assertNull(ShortcutProgress.decode("not json"))
    }

    @Test fun eachStepIsTheCoresStepOfTheSameName() {
        val zig = source("../native/src/rex/Shortcut.zig", "native/src/rex/Shortcut.zig")
        val body = Regex("""pub const Step = enum \{(.*?)\n\};""", RegexOption.DOT_MATCHES_ALL).find(zig)!!.groupValues[1]
        val names = Regex("""^\s{4}(\w+),""", RegexOption.MULTILINE).findAll(body).map { it.groupValues[1] }.toList()
        assertEquals(names, ShortcutStep.entries.map { it.wire })
    }

    @Test fun onlyTheStepsThatWaitForTheRemoteGoOnByThemselves() {
        // A new tab's steps (#671) go on too: its tab comes by itself once asked for.
        assertEquals(setOf(ShortcutStep.Wait, ShortcutStep.SelectSession, ShortcutStep.SelectTab, ShortcutStep.NewTab, ShortcutStep.NewSession),
            ShortcutStep.entries.filter { it.opening }.toSet())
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
        // A session with no tab left offers itself: the words say so.
        assertEquals("This shortcut's tab is closed, and Work has no other tab. Open the session instead.",
            text(ShortcutStep.TabGone, ShortcutTarget("remote:r1", "session:a", "window:gone"), listOf(ShortcutChoice("session:a"))))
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
