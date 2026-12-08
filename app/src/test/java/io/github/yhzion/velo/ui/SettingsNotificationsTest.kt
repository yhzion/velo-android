package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.LiveSpeech
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A Tab move that has to scroll a control of Notifications settings in still says where focus went (#220): Compose UI
 * 1.13.0 sends no TYPE_VIEW_FOCUSED for a node wholly outside the page's view when it takes focus — its change-event
 * walk compares each node with the copy it kept at its last check, which runs at most every [ComposeCheckMs] ms, and
 * keeps no copy of a node that was off the screen then — so TalkBack would say nothing for that move. The page says
 * such a move itself, through a live region that appears; a move whose stop was in view one check ago is Compose's to
 * say, whatever the page's scroll has done since; and the spoken line is there only while it has words, so it is no
 * stop of its own between moves (#220 review). A scrolling move sends no TYPE_VIEW_FOCUSED: when a Compose update
 * starts sending it — the canary [io.github.yhzion.velo.OffscreenFocusEventTest] fails with it — Compose says these
 * moves itself, and the page's announcement is to be removed, this test's expectations with it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class],
    instrumentedPackages = [CorePackage])
class SettingsNotificationsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val live = LiveSpeech(compose)

    private lateinit var host: FakeSettingsHost
    private lateinit var focus: FocusManager
    private lateinit var inputMode: InputModeManager
    private lateinit var view: View
    private val scroll = ScrollState(0)
    private val page = PageScroll(scroll)

    companion object {
        /** One key move's step on the speech's clock: more than a check, so the last move's placements are one check back. */
        private const val StepMs = 150L
        /** A fast follow-up move's step: less than a check, so it lands inside Compose's un-checked window. */
        private const val FastMs = 40L
    }

    /** The speech's clock, held still and moved move by move, so "one check ago" is a known number of moves back (#220). */
    private var now = 10_000L

    /** A screen reader is on before anything is composed: Compose sends its events only then. */
    @Before fun screenReaderOn() = live.enableScreenReader()

    /** What a screen reader says for each stop the moves can reach: its row's name, as the page says it. */
    private fun names(): Map<String, String> {
        val names = mutableMapOf(
            "notifications-background-row" to "Show background notifications",
            "notifications-allow" to "Allow notifications",
            "notifications-android-settings" to "Open Android settings",
            "notifications-sounds-row" to "Play activity sounds",
            "notifications-volume-slider" to "Activity sound volume",
            "notifications-stay-connected-row" to "Stay connected in the background",
            "notifications-battery-row" to "Allow background running",
        )
        for (kind in PaneAlertKind.entries) {
            val id = alertTagId(kind)
            names["alert-$id-notification-row"] = if (kind == PaneAlertKind.Terminal) kind.label else "Background notification, ${kind.label}"
            names["alert-$id-sound-row"] = "Activity sound, ${kind.label}"
            if (host.settings.plays(kind)) names["alert-$id-sound-menu"] = "Sound: ${host.settings.soundFor(kind).name}"
        }
        return names
    }

    /** The page on a 320 dp-high scroll, keyboard-driven, with the speech's clock in the test's hands. */
    private fun show() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.setContent {
            host = remember { FakeSettingsHost(InstrumentationRegistry.getInstrumentation().targetContext) }
            focus = LocalFocusManager.current
            inputMode = LocalInputModeManager.current
            view = live.attach(LocalView.current)
            VeloTheme(UiSize.Medium) {
                Column(Modifier.fillMaxWidth().height(320.dp).pageScroll(page)) {
                    CompositionLocalProvider(LocalPageScroll provides page) { NotificationSettings(host, uptimeMillis = { now }) }
                }
            }
        }
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithTag("notifications-background-row").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals("the first row has the focus", "notifications-background-row", focusedTag())
        assertLineEmpty("before any move")
    }

    /** Where every stop of the page lies now, as its tag with its top and its height in the window. */
    private fun stops(): Map<String, Pair<Float, Int>> = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true)
        .fetchSemanticsNodes().associate { it.config.getOrNull(SemanticsProperties.TestTag)!! to (it.positionInRoot.y to it.size.height) }

    /** The test tag of the one input-focused stop. */
    private fun focusedTag(): String? = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
        .fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.TestTag)

    /** What a screen reader was read since [from], without the empty sayings a page's scroll can give. */
    private fun spoken(from: Int): List<List<String>> = live.readOut(from).filter { it.isNotEmpty() }

    /** How many focus events Compose sent since [from]. */
    private fun focusEvents(from: Int): Int {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        return shadowOf(manager).sentAccessibilityEvents.drop(from).count { it.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED }
    }

    /** Where a move landed, whether its stop was wholly off the page's view, what was said, and Compose's focus events. */
    private class Move(val tag: String, val wasOff: Boolean, val said: List<List<String>>, val focusEvents: Int)

    /**
     * One key [direction] move, [ms] after the last on the speech's clock: less than a check makes it a fast follow-up,
     * which lands inside Compose's un-checked window. The move's own window of sayings and events is the move's.
     */
    private fun move(direction: FocusDirection, ms: Long = StepMs): Move {
        val before = stops()
        now += ms
        val from = live.mark()
        assertTrue("the move moves", compose.runOnIdle { focus.moveFocus(direction) })
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val tag = checkNotNull(focusedTag()) { "the move left no stop focused" }
        val place = checkNotNull(before[tag]) { "the move focused an unknown stop $tag" }
        val viewRect = page.view
        val wasOff = viewRect != null && (place.first >= viewRect.boundsInRoot().bottom || place.first + place.second <= viewRect.boundsInRoot().top)
        return Move(tag, wasOff, spoken(from), focusEvents(from))
    }

    /** The spoken line's node as a service reads it, or null where the service is given none of it at all. */
    private fun speechLine(): AccessibilityNodeInfo? {
        val node = compose.onAllNodesWithTag("notifications-focus-speech", useUnmergedTree = true).fetchSemanticsNodes().single()
        return compose.runOnIdle {
            // A line with no words may be left out of the service's tree altogether, which is no stop either way.
            runCatching { Speech.node(view, node.id) }.getOrNull()
        }
    }

    /** The page keeps no speaking stop between announcements: the line carries no words a screen reader would stop on. */
    private fun assertLineEmpty(whenAt: String) {
        val node = compose.onAllNodesWithTag("notifications-focus-speech", useUnmergedTree = true).fetchSemanticsNodes().single()
        assertTrue("$whenAt: the spoken line's semantics keeps no words", node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("").isEmpty())
        val line = speechLine()
        assertTrue("$whenAt: the spoken line says nothing as a service reads it", line == null || Speech.words(line).isEmpty())
    }

    @Test fun `a move that has to scroll is said once by the page, and one that needs no scroll is left to compose`() {
        show()
        val expected = names()
        var scrolled = 0
        for (index in 1..12) {
            val step = move(FocusDirection.Next)
            val name = checkNotNull(expected[step.tag]) { "move $index focused an unknown stop ${step.tag}" }
            if (step.wasOff) {
                scrolled++
                assertEquals("move $index says the stop it scrolled in, once", listOf(listOf(name)), step.said)
                assertEquals("move $index sends no focus event of its own", 0, step.focusEvents)
            } else {
                assertEquals("move $index is left to Compose, which says it", emptyList<List<String>>(), step.said)
                assertEquals("move $index gets Compose's own focus event", 1, step.focusEvents)
            }
            // The line is of the least size, so it covers no row and takes no touch, announcing or not; a line the
            // service is given none of covers nothing at all.
            val line = speechLine()
            if (line != null) {
                val bounds = android.graphics.Rect()
                line.getBoundsInScreen(bounds)
                assertTrue("move $index's spoken line is a line's width, not a band over the page: $bounds",
                    bounds.width() <= 5 && bounds.height() <= 60)
            }
            // It empties after its while, before the next move, so no move starts with the last one's words still out.
            val after = live.mark()
            compose.mainClock.advanceTimeBy(MOVED_NOTE_MS)
            compose.waitForIdle()
            assertLineEmpty("after move $index's announcement has had its while")
            assertEquals("nothing is said by the line's emptying", emptyList<List<String>>(), spoken(after))
        }
        assertTrue("moves onto a stop off the page: $scrolled", scrolled >= 3)
    }

    @Test fun `a stop the last scroll revealed is the page's to say when the next move comes before a check`() {
        show()
        // Moves 1 to 8 walk onto the needs-response sound row; the last one scrolls it in and reveals the sound menu
        // inside it. The menu was off the page one check ago, and the move onto it comes 40 ms after the reveal, before
        // Compose's check, with the menu already fully in view — so no scroll places it and Compose sends it nothing.
        for (index in 1..8) move(FocusDirection.Next)
        val step = move(FocusDirection.Next, ms = FastMs)
        assertEquals("the fast move lands on the revealed stop", "alert-needs-response-sound-menu", step.tag)
        assertEquals("the page says the revealed stop, once, a check after its move", listOf(listOf("Sound: Attention")), step.said)
    }

    @Test fun `a stop pushed off and focused again within a check is left to compose`() {
        show()
        // Moves 1 to 14 walk onto the work-failed sound row; the last one scrolls it in and pushes the needs-response
        // sound menu, in view until then, fully off the page's top. The menu was in view one check ago, so Compose kept
        // its copy and speaks a move onto it itself: five Shift+Tabs land back on it 14 ms apart, inside a check.
        for (index in 1..13) move(FocusDirection.Next)
        val pushedOff = move(FocusDirection.Next)
        compose.mainClock.advanceTimeBy(MOVED_NOTE_MS)
        compose.waitForIdle()
        var back = move(FocusDirection.Previous, ms = FastMs)
        for (index in 1..4) back = move(FocusDirection.Previous, ms = 14L)
        assertEquals("the walk lands back on the pushed-off menu", "alert-needs-response-sound-menu", back.tag)
        assertTrue("the pushed-off menu is wholly off the page's view", back.wasOff)
        assertEquals("the page says nothing, so the move is not said twice", emptyList<List<String>>(), back.said)
        // The walk's steps let Compose's own checks run, so its copy of the menu is already gone here; on the phone a
        // move this quick keeps it and Compose speaks the move itself, as the canary pins for the scroll's own moves.
        assertEquals("no focus event of the page's making", 0, back.focusEvents)
    }
}
