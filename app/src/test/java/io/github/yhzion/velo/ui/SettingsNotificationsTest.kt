package io.github.yhzion.velo.ui

import android.Manifest
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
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
import io.github.yhzion.velo.fidelity.ScanWidth
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.LiveSpeech
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.LocalKeyLayoutRules
import io.github.yhzion.velo.ui.LocalRemoteIconRules
import io.github.yhzion.velo.ui.LocalReorderRules
import io.github.yhzion.velo.ui.LocalTypingFeelRules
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
 * keeps no copy of a node that was off the screen then — so TalkBack would say nothing for that move. The page watches
 * the events Compose really sends, through a delegate on the Compose view's parent, and says a move's stop once a
 * check and a frame have passed with no focus event from Compose: what Compose says itself is not said again, and a
 * move Compose stays silent on is said once, whatever pause came before it (#220 review). The saying is a live region
 * that is there only while it has words, beside the page's scroll and not inside it, so between announcements the
 * page adds no node of its own to a screen reader's traversal, and no scroll the page does not own says its old words
 * again (#220 review). A scrolling move sends no TYPE_VIEW_FOCUSED: when a Compose update starts sending it — the
 * canary [io.github.yhzion.velo.OffscreenFocusEventTest] fails with it — the watch sees it and the page goes quiet by
 * itself, so the page's saying is to be removed, this test's expectations with it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class],
    instrumentedPackages = [CorePackage])
class SettingsNotificationsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val live = LiveSpeech(compose)
    private val manager = ApplicationProvider.getApplicationContext<Application>()
        .getSystemService(AccessibilityManager::class.java)

    private lateinit var host: FakeSettingsHost
    /** The settings' session, as the product's gives the page its place: the Alert types page or the Notifications page. */
    private lateinit var session: SettingsSession
    private lateinit var focus: FocusManager
    private lateinit var inputMode: InputModeManager
    private lateinit var view: View
    private val scroll = ScrollState(0)
    private val page = PageScroll(scroll)

    companion object {
        /** One key move's step on the speech's clock: more than a check, so each move's window is its own. */
        private const val StepMs = 150L
        /** A fast follow-up move's step: less than a check, so it lands inside Compose's un-checked window. */
        private const val FastMs = 40L
    }

    /** The speech's clock, held still and moved move by move, so a move's window is a known span (#220). */
    private var now = 10_000L

    /** Which instance of the page is composed: bumped to replace the page the way another category does. */
    private var pageInstance by mutableStateOf(0)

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
            "notifications-alert-types-nav-row" to "Alert types",
            "notifications-stay-connected-row" to "Stay connected in the background",
            "notifications-battery-row" to "Allow background running",
            // Android holds the alerts back in that layout: the page's line and its Change link are stops too (#921).
            "alert-types-notices-change" to "Change Show background notifications",
        )
        for (kind in PaneAlertKind.entries) {
            val id = alertTagId(kind)
            names["alert-$id-notification-row"] = if (kind == PaneAlertKind.Terminal) kind.label else "Background notification, ${kind.label}"
            names["alert-$id-sound-row"] = "Activity sound, ${kind.label}"
            if (host.settings.plays(kind)) names["alert-$id-sound-menu"] = "Sound: ${host.settings.soundFor(kind).name}"
        }
        return names
    }

    /**
     * The page under a 320 dp-high scroll, the line beside the scroll as SettingsScreen hosts it, keyboard-driven:
     * Alert types, where the alert kinds' rows are since #921 gave them a page, or the Notifications page ([at] null).
     */
    private fun show(at: SettingsLevel? = SettingsLevel.AlertTypes) {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        // Android lets the notifications through, so every switch of a kind can be changed and takes the focus.
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        compose.setContent {
            host = remember { FakeSettingsHost(InstrumentationRegistry.getInstrumentation().targetContext) }
            session = remember { SettingsSession(SettingsRoute(SettingsCategory.Notifications, at), 0) }
            focus = LocalFocusManager.current
            inputMode = LocalInputModeManager.current
            view = live.attach(LocalView.current)
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalPageSaying provides remember { PageSaying() }, LocalSettingsSession provides session) {
                    Box(Modifier.fillMaxWidth().height(320.dp)) {
                        // The harness's stand-in for the product's header and category list: a stop outside the
                        // page's subtree that keeps the focus while the page is replaced, as the product's does.
                        Box(Modifier.fillMaxWidth().height(320.dp).testTag("harness-outside").focusable())
                        Column(Modifier.fillMaxWidth().height(320.dp).pageScroll(page)) {
                            key(pageInstance) {
                                CompositionLocalProvider(LocalPageScroll provides page) { NotificationSettings(host, uptimeMillis = { now }) }
                            }
                        }
                        PageSayingLine()
                    }
                }
            }
        }
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        // The setting focus (a RequestFocus action): whatever is heard for it is pinned, and its while is waited
        // out, so every move of a walk starts with no line out (#220 review).
        val first = if (at == SettingsLevel.AlertTypes) "alert-needs-response-notification-row" else "notifications-background-row"
        val settingFocus = live.mark()
        compose.onNodeWithTag(first).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals("the first row has the focus", first, focusedTag())
        // Measured: the row is in view with a copy from the composition's check, so a setting focus is Compose's
        // own event and the page says nothing for it (#220 review).
        assertEquals("a setting focus gets compose's own focus event", 1, focusEvents(settingFocus))
        assertEquals("nothing is said by the page for a setting focus", emptyList<List<String>>(), spoken(settingFocus))
        compose.mainClock.advanceTimeBy(MOVED_NOTE_MS)
        compose.waitForIdle()
        assertNoLine("after the setting focus's announcement has had its while")
    }

    /** Where every stop of the page lies now, as its tag with its top and its height in the window. */
    private fun stops(): Map<String, Pair<Float, Int>> = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true)
        .fetchSemanticsNodes().associate { it.config.getOrNull(SemanticsProperties.TestTag)!! to (it.positionInRoot.y to it.size.height) }

    /**
     * The test tag of the one input-focused stop: its own, or its nearest tagged parent's, as the settings' search
     * field names its text field (#918).
     */
    private fun focusedTag(): String? = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
        .fetchSemanticsNodes().singleOrNull()
        ?.let { node -> generateSequence(node) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TestTag) } }

    /** What a screen reader was read since [from], without the empty sayings a page's scroll can give. */
    private fun spoken(from: Int): List<List<String>> = live.readOut(from).filter { it.isNotEmpty() }

    /** How many focus events Compose sent since [from]. */
    private fun focusEvents(from: Int): Int {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        return shadowOf(manager).sentAccessibilityEvents.drop(from).count { it.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED }
    }

    /** Where a move landed, whether its stop was wholly off the page's view, whether it scrolled, what was said, and Compose's focus events. */
    private class Move(val tag: String, val wasOff: Boolean, val scrolled: Boolean, val said: List<List<String>>, val focusEvents: Int)

    /**
     * One key [direction] move, [ms] after the last on the speech's clock: less than a check makes it a fast follow-up,
     * which lands inside Compose's un-checked window. The move's own window of sayings and events is the move's. The
     * wait after the move runs the check Compose posted for the focus change — on a phone the main looper runs it at
     * its next pass, well inside the saying's window, and the pump is the test's way to let it run in order.
     */
    private fun move(direction: FocusDirection, ms: Long = StepMs, advanceMs: Long = 1_000L): Move {
        val before = stops()
        val scrollWas = scroll.value
        now += ms
        val from = live.mark()
        assertTrue("the move moves", compose.runOnIdle { focus.moveFocus(direction) })
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(advanceMs)
        compose.waitForIdle()
        val tag = checkNotNull(focusedTag()) { "the move left no stop focused" }
        val place = checkNotNull(before[tag]) { "the move focused an unknown stop $tag" }
        val viewRect = page.view
        val wasOff = viewRect != null && (place.first >= viewRect.boundsInRoot().bottom || place.first + place.second <= viewRect.boundsInRoot().top)
        return Move(tag, wasOff, scroll.value != scrollWas, spoken(from), focusEvents(from))
    }

    /** The spoken line's node as a service reads it, or null where the service is given none of it at all. */
    private fun speechLine(): AccessibilityNodeInfo? {
        val node = compose.onAllNodesWithTag("notifications-focus-speech", useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
            ?: return null
        return compose.runOnIdle {
            runCatching { Speech.node(view, node.id) }.getOrNull()
        }
    }

    /** Between announcements the page adds no stop of its own: there is no node with the line's tag at all (#220 review). */
    private fun assertNoLine(whenAt: String) {
        val nodes = compose.onAllNodesWithTag("notifications-focus-speech", useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("$whenAt: the page keeps no spoken-line node between announcements", nodes.isEmpty())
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
                // The event count is asserted first: when a Compose update starts sending the event, the failure is
                // compose's to name, not the page's saying (#220 review).
                assertEquals("compose sends move $index no focus event itself", 0, step.focusEvents)
                assertEquals("move $index says the stop it scrolled in, once", listOf(listOf(name)), step.said)
                // The line is of the least size, so it covers no row and takes no touch, while its words are out.
                val line = checkNotNull(speechLine()) { "move $index's saying has no line to carry it" }
                val bounds = android.graphics.Rect()
                line.getBoundsInScreen(bounds)
                assertTrue("move $index's spoken line is a line's width, not a band over the page: $bounds",
                    bounds.width() <= 5 && bounds.height() <= 60)
            } else {
                assertEquals("move $index is left to Compose, which says it", emptyList<List<String>>(), step.said)
                assertEquals("move $index gets Compose's own focus event", 1, step.focusEvents)
                assertNoLine("after move $index, which Compose said itself")
            }
            // It is gone after its while, before the next move, so no move starts with the last one's words still out.
            val after = live.mark()
            compose.mainClock.advanceTimeBy(MOVED_NOTE_MS)
            compose.waitForIdle()
            assertNoLine("after move $index's announcement has had its while")
            assertEquals("nothing is said by the line's leaving", emptyList<List<String>>(), spoken(after))
        }
        assertTrue("moves onto a stop off the page: $scrolled", scrolled >= 3)
    }

    /**
     * Moves on with [direction] until the stop [tag] has the focus, a step on the speech's clock apart, and returns the
     * move that landed on it; it fails where no move among twenty reached it.
     */
    private fun walkTo(tag: String, direction: FocusDirection = FocusDirection.Next): Move {
        var step = move(direction)
        var moves = 1
        while (step.tag != tag) {
            assertTrue("no move among $moves reached $tag; the last landed on ${step.tag}", moves < 20)
            step = move(direction)
            moves++
        }
        return step
    }

    @Test fun `the notifications page says a scrolled move once, and leaves the rest to compose`() {
        show(at = null)
        // The page keeps its two groups (#921), taller than the page's view: the walk onto the rows under Background
        // scrolls them in, and the page says those moves; the rows of Program activity, in view, are Compose's to say.
        val expected = names()
        var scrolled = 0
        for (index in 1..5) {
            val step = move(FocusDirection.Next)
            val name = checkNotNull(expected[step.tag]) { "move $index focused an unknown stop ${step.tag}" }
            if (step.wasOff) {
                scrolled++
                assertEquals("compose sends move $index no focus event itself", 0, step.focusEvents)
                assertEquals("move $index says the stop it scrolled in, once", listOf(listOf(name)), step.said)
                assertNotNull("move $index's saying has a line to carry it", speechLine())
            } else {
                assertEquals("move $index is left to Compose, which says it", emptyList<List<String>>(), step.said)
                assertEquals("move $index gets Compose's own focus event", 1, step.focusEvents)
                assertNoLine("after move $index, which Compose said itself")
            }
            compose.mainClock.advanceTimeBy(MOVED_NOTE_MS)
            compose.waitForIdle()
            assertNoLine("after move $index's announcement has had its while")
        }
        assertTrue("moves onto a stop off the page: $scrolled", scrolled >= 1)
    }

    @Test fun `a stop the last scroll revealed is compose's to say once its check has run`() {
        show()
        // The walk onto the work-failed sound row scrolls it in and reveals the sound menu inside it, wholly off the
        // page's view until then, and the page says that move itself. The saying's line lets Compose's check run, so
        // by the next move, however fast, Compose keeps a copy of the menu and speaks the move onto it itself: the
        // page says nothing, so the move is not said twice (#220 review).
        val onto = walkTo("alert-work-failed-sound-row")
        assertTrue("the walk onto the sound row scrolled it in", onto.scrolled)
        assertEquals("the page says that move itself", listOf(listOf("Activity sound, Work failed")), onto.said)
        val step = move(FocusDirection.Next, ms = FastMs)
        assertEquals("the fast move lands on the revealed stop", "alert-work-failed-sound-menu", step.tag)
        assertTrue("the revealed stop is already in view, so the move does not scroll", !step.scrolled)
        assertEquals("compose speaks the move itself, the menu's copy kept by the check", 1, step.focusEvents)
        assertEquals("the page says nothing, so the move is not said twice", emptyList<List<String>>(), step.said)
    }

    @Test fun `a stop whose copy a pause let compose keep is compose's to say`() {
        show()
        // The walk onto the work-failed sound row scrolls it in and reveals the sound menu inside it. The user then
        // pauses: Compose's checks run while the menu is in view and keep a copy of it, so the move onto it comes
        // with the copy there and Compose speaks it itself, whatever the pause before it was (#220 review).
        walkTo("alert-work-failed-sound-row")
        compose.mainClock.advanceTimeBy(1_100)
        compose.waitForIdle()
        val step = move(FocusDirection.Next, ms = FastMs)
        assertEquals("the fast move lands on the revealed stop", "alert-work-failed-sound-menu", step.tag)
        assertTrue("the revealed stop is already in view, so the move does not scroll", !step.scrolled)
        assertEquals("compose speaks the move itself, its copy kept through the pause", 1, step.focusEvents)
        assertEquals("the page says nothing, so the move is not said twice", emptyList<List<String>>(), step.said)
    }

    @Test fun `a stop pushed off and focused again within a check is said by the page when compose stays silent`() {
        show()
        // The walk onto the work-failed sound row scrolls it in and pushes the needs-response sound menu, in view
        // until then, fully off the page's top. The menu is focused again by five Shift+Tabs inside a check; Compose
        // has no copy of it by then (the walk's steps let its checks run), so it sends nothing, and the page says the
        // menu once, where round two's judgment said nothing at all (#220 review).
        val pushedOff = walkTo("alert-work-failed-sound-row")
        assertTrue("the push-off move scrolled the page", pushedOff.scrolled)
        compose.mainClock.advanceTimeBy(MOVED_NOTE_MS)
        compose.waitForIdle()
        assertNoLine("after the push-off move's announcement has had its while")
        var back = move(FocusDirection.Previous, ms = FastMs)
        for (index in 1..4) back = move(FocusDirection.Previous, ms = 14L)
        assertEquals("the walk lands back on the pushed-off menu", "alert-needs-response-sound-menu", back.tag)
        assertTrue("the pushed-off menu is wholly off the page's view", back.wasOff)
        assertEquals("compose sends the move no focus event itself", 0, back.focusEvents)
        assertEquals("the page says the menu, once, when compose stayed silent", listOf(listOf("Sound: Attention")), back.said)
    }

    @Test fun `a stop pushed off after a pause and focused again within a check is said once`() {
        show()
        // The review's scene B with the pause it describes: the menu is in view, the user waits, then Tab pushes it
        // fully off the page's top and Shift+Tabs come back inside a check. Whoever speaks, speaks once: the page
        // says the menu where Compose stayed silent, and the fast Shift+Tabs supersede the push-off move's own saying.
        walkTo("alert-work-failed-notification-row")
        compose.mainClock.advanceTimeBy(1_100)
        compose.waitForIdle()
        val pushedOff = move(FocusDirection.Next)
        assertEquals("the push-off move lands on the work-failed sound row", "alert-work-failed-sound-row", pushedOff.tag)
        assertTrue("the push-off move scrolled the page", pushedOff.scrolled)
        var back = move(FocusDirection.Previous, ms = FastMs)
        for (index in 1..4) back = move(FocusDirection.Previous, ms = 14L)
        assertEquals("the walk lands back on the pushed-off menu", "alert-needs-response-sound-menu", back.tag)
        assertTrue("the pushed-off menu is wholly off the page's view", back.wasOff)
        assertEquals("compose sends the move no focus event itself", 0, back.focusEvents)
        assertEquals("the page says the menu, once", listOf(listOf("Sound: Attention")), back.said)
    }

    @Test fun `a move compose speaks that scrolls says nothing while the line still has words`() {
        show()
        // Walk until the page has said a move's stop, so the line's words are out; the next Shift+Tab is to land on a
        // stop that straddles the view's top edge, whose copy Compose kept: Compose speaks that move itself and the
        // scroll it owns shows the rest of the stop. A scroll must never say the line's old words again while they
        // are still out (#220 review).
        var previousTag: String? = null
        var said = false
        for (index in 1..12) {
            val step = move(FocusDirection.Next)
            if (step.said.isNotEmpty()) {
                said = true
                break
            }
            previousTag = step.tag
        }
        assertTrue("the walk reached a move the page said", said)
        val target = checkNotNull(previousTag) { "the move the page said has a stop before it" }
        straddleTopEdge(target)
        assertNotNull("the line still has words at the moment of the move", speechLine())
        val step = move(FocusDirection.Previous)
        assertEquals("the move lands on the straddled stop", target, step.tag)
        assertTrue("the straddled stop is not wholly off the page's view", !step.wasOff)
        assertTrue("the move scrolls, and the scroll is Compose's own", step.scrolled)
        assertEquals("compose speaks the move itself", 1, step.focusEvents)
        assertEquals("nothing is said by the scroll while the line still has words", emptyList<List<String>>(), step.said)
    }

    /** Pushes [tag] half over the view's top edge, letting a check keep its copy while it is fully in view first. */
    private fun straddleTopEdge(tag: String) {
        val viewRect = checkNotNull(page.view) { "the page's view is placed" }
        val viewTop = viewRect.boundsInRoot().top
        val place = checkNotNull(stops()[tag]) { "the stop $tag is on the page" }
        val up = (viewTop - place.first).coerceAtLeast(0f)
        compose.runOnIdle { scroll.dispatchRawDelta(-up) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        val raised = checkNotNull(stops()[tag]) { "the stop $tag is on the page" }
        val push = raised.first - viewTop + raised.second * 0.35f
        compose.runOnIdle { scroll.dispatchRawDelta(push) }
        compose.waitForIdle()
        val straddled = checkNotNull(stops()[tag]) { "the stop $tag is on the page" }
        assertTrue("the stop straddles the view's top edge: ${straddled.first} to ${straddled.first + straddled.second}, top $viewTop",
            straddled.first < viewTop && straddled.first + straddled.second > viewTop)
    }

    @Test fun `the first tab into a page recomposed while scrolled is said by the page`() {
        show()
        // The product's page keeps its scroll across a recomposition (SaveableStateProvider), while the page's
        // speech is remembered anew; the product's first focus always comes from a key move, nothing requests it.
        // So a first tab on the recomposed page lands on the page's first stop, which the last check has no copy
        // of, and it is the page's to say, once (#220 review).
        for (index in 1..6) move(FocusDirection.Next)
        // The focus moves to the stop outside the page, as it sits on the category list in the product, and holds
        // there while the page is replaced.
        compose.onNodeWithTag("harness-outside").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.runOnIdle { pageInstance += 1 }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val step = move(FocusDirection.Next)
        assertEquals("the first tab lands on the page's first stop", "alert-needs-response-notification-row", step.tag)
        assertTrue("the stop was wholly off the page's view", step.wasOff)
        assertEquals("compose sends the move no focus event itself", 0, step.focusEvents)
        assertEquals("the page says the stop, once", listOf(listOf("Background notification, Needs your response")), step.said)
    }

    @Test fun `a second saying of the same words within the while is a new node and is heard`() {
        show()
        // Walk until the page has said a move's stop, whose words stay out; the stop before it, straddling the
        // view's top edge, is compose's to say, so the line keeps its words; and the tab back onto the said stop,
        // pushed wholly below the view by then, is the page's to say again, with the same words inside the while:
        // a new node, heard again, as the rail's second move within the window is (#220 review).
        var saidTag: String? = null
        var saidWords: String? = null
        var previousTag: String? = null
        for (index in 1..12) {
            val step = move(FocusDirection.Next)
            if (step.said.isNotEmpty()) {
                saidTag = step.tag
                saidWords = step.said.single().single()
                break
            }
            previousTag = step.tag
        }
        val said = checkNotNull(saidTag) { "the walk reached a move the page said" }
        val words = checkNotNull(saidWords) { "the saying's words" }
        val target = checkNotNull(previousTag) { "the move the page said has a stop before it" }
        straddleTopEdge(target)
        val back = move(FocusDirection.Previous, advanceMs = 300)
        assertEquals("the move lands on the straddled stop", target, back.tag)
        assertEquals("compose speaks the move itself, so the line's words stay out", 1, back.focusEvents)
        assertEquals("nothing is said by the move", emptyList<List<String>>(), back.said)
        assertNotNull("the line still has its words when the next move comes", speechLine())
        // Push the said stop wholly below the view, so its copy is gone and the tab back onto it is the page's.
        val place = checkNotNull(stops()[said]) { "the said stop $said is on the page" }
        val viewBottom = checkNotNull(page.view) { "the page's view is placed" }.boundsInRoot().bottom
        compose.runOnIdle { scroll.dispatchRawDelta(place.first - viewBottom - place.second * 0.5f) }
        compose.waitForIdle()
        val pushed = checkNotNull(stops()[said]) { "the said stop $said is on the page" }
        assertTrue("the said stop is wholly below the view's bottom: $pushed, bottom $viewBottom",
            pushed.first >= viewBottom)
        val again = move(FocusDirection.Next, advanceMs = 300)
        assertEquals("the move lands back on the said stop", said, again.tag)
        assertTrue("the said stop was wholly off the page's view", again.wasOff)
        assertEquals("compose sends the move no focus event itself", 0, again.focusEvents)
        assertEquals("the same words are said again, once, by a new node", listOf(listOf(words)), again.said)
    }

    /** Where a move in the product's own layout landed: whether it scrolled (a TYPE_VIEW_SCROLLED event), what was said, and Compose's focus events. */
    private class ProductMove(val tag: String, val scrolled: Boolean, val said: List<List<String>>, val focusEvents: Int)

    /** One Next move in the product's own layout; the product's own scroll tells the scroll from its event. */
    private fun productMove(): ProductMove {
        val from = live.mark()
        assertTrue("the move moves", compose.runOnIdle { focus.moveFocus(FocusDirection.Next) })
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val types = shadowOf(manager).sentAccessibilityEvents.drop(from).map { it.eventType }
        return ProductMove(
            checkNotNull(focusedTag()) { "the move left no stop focused" },
            AccessibilityEvent.TYPE_VIEW_SCROLLED in types,
            spoken(from),
            types.count { it == AccessibilityEvent.TYPE_VIEW_FOCUSED },
        )
    }

    /** The product's own settings screen at [width], nothing provided or composed by the harness (#220 review). */
    private fun productLayout(width: ScanWidth) {
        width.apply()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        // Android has not been allowed to show the notifications here: the Alert types page carries its line with the
        // Change link, and the kinds' sound rows with their menus.
        compose.setContent {
            host = remember { FakeSettingsHost(InstrumentationRegistry.getInstrumentation().targetContext) }
            focus = LocalFocusManager.current
            inputMode = LocalInputModeManager.current
            view = live.attach(LocalView.current)
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides host.keyLayoutRules,
                    LocalReorderRules provides FakeReorderRules(),
                ) {
                    SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes))
                }
            }
        }
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test fun `the product's own layout says a scrolled move once, at the phone width`() = productSaysOnce(ScanWidth.Phone)

    @Test fun `the product's own layout leaves every move of the page to compose at the unfolded width, where the page fits its view`() {
        productLayout(ScanWidth.Unfolded)
        // Unfolded, the page is no taller than its view (#921 gave the kinds a page of their own): no stop is off the
        // view, so Compose says each move onto one itself, and the page says nothing and keeps no line.
        val moves = mutableListOf<ProductMove>()
        while (moves.lastOrNull()?.tag != "alert-terminal-sound-row" && moves.size < 40) moves += productMove()
        val page = moves.filter { it.tag.startsWith("alert-") }
        assertEquals(
            listOf("alert-types-notices-change") + PaneAlertKind.entries.flatMap { kind ->
                listOfNotNull("alert-${alertTagId(kind)}-sound-row", "alert-${alertTagId(kind)}-sound-menu".takeIf { host.settings.plays(kind) })
            }, page.map { it.tag })
        for (move in page) {
            assertTrue("no move of ${move.tag} has to scroll", !move.scrolled)
            assertEquals("compose says the move onto ${move.tag} itself", 1, move.focusEvents)
            assertEquals("the page says nothing for ${move.tag}", emptyList<List<String>>(), move.said)
            assertNoLine("after the move onto ${move.tag}, which Compose said itself")
        }
    }

    private fun productSaysOnce(width: ScanWidth) {
        productLayout(width)
        // The walk goes from the header into the page, as the product's first focus does; the first move the page
        // says is the move under test: it scrolled the page, it is heard once, with the focused stop's own words,
        // and Compose sent no event for it (#220 review).
        var step: ProductMove? = null
        for (index in 1..24) {
            val move = productMove()
            if (move.said.isNotEmpty()) {
                step = move
                break
            }
        }
        val said = checkNotNull(step) { "no move in the walk was said by the page" }
        assertTrue("the said move scrolled the page", said.scrolled)
        assertEquals("the said move is said once", 1, said.said.size)
        assertEquals("compose sends the said move no focus event itself", 0, said.focusEvents)
        assertEquals("the saying carries the focused stop's own words",
            listOf(listOf(checkNotNull(names()[said.tag]) { "the said stop ${said.tag} is known" })), said.said)
    }
}
