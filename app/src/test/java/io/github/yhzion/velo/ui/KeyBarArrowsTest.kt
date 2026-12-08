package io.github.yhzion.velo.ui

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.KeyTouch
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The key bar's Arrows key (#669): one key for the four arrows, held like a joystick. A flick sends one arrow; a hold that
 * slides toward one sends it at the long-press timeout and repeats it each 60 ms, and stops when the finger comes back to
 * where it landed or lifts; a slide on the key never scrolls the bar; a screen reader gets the four arrows as actions; and
 * on the folded screen the bar that cannot fit the four arrow keys in one row fits with Arrows in their place. The rule is
 * the core's (`ArrowStick.zig`); [FakeArrowStickRules] answers as each test chooses, so these test the bar's wiring: what
 * it tells the rule, when its timer wakes it, and what it sends and tells as touched for the answers it gets.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class KeyBarArrowsTest {
    private val compose = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val stick = FakeArrowStickRules()
    private val layouts = FakeKeyLayoutRules(groups = BoardKeyGroups + (ArrowsKey to KeyCapGroup.Navigation))
    private val sent = mutableListOf<Pair<String, Boolean>>()
    private val touched = mutableListOf<Pair<String, KeyTouch>>()
    private var enabled by mutableStateOf(true)
    private var conn: HostConnection? = null
    private var app: AppController? = null

    /** The default bar with Arrows in place of the four arrow keys. */
    private val row = listOf("/", "Ctrl", "Esc", "Tab", ArrowsKey, "Backspace")

    @Before fun forget() {
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    /** The bar alone, [width] wide and lying down (one row), timed on the test's clock. */
    private fun show(width: Dp = 390.5.dp, keys: List<String> = row, hold: JoystickTiming? = timing,
                     phoneLongPressMillis: Long? = null) {
        compose.setContent {
            val baseConfig = LocalViewConfiguration.current
            val viewConfig = if (phoneLongPressMillis != null) FakeViewConfiguration(baseConfig, phoneLongPressMillis) else baseConfig
            CompositionLocalProvider(LocalKeyLayoutRules provides layouts, LocalArrowStickRules provides stick,
                LocalJoystickTiming provides hold, LocalViewConfiguration provides viewConfig,
                LocalUptimeMillis provides { compose.mainClock.currentTime }) {
                VeloTheme(UiSize.Medium) {
                    KeyBar(keys, emptySet(), Modifier.width(width), enabled = enabled, upright = false,
                        onTouch = { key, touch -> touched += key to touch }) { key, repeated -> sent += key to repeated }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun key(name: String) = compose.onNodeWithTag(keyTestTag(name), useUnmergedTree = true).onParent()
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun width(b: DpRect) = (b.right - b.left).value
    private fun height(b: DpRect) = (b.bottom - b.top).value

    /** Android's touch slop in px, the dead zone the bar gives the rule, and its long-press timeout. */
    private val slop get() = ViewConfiguration.get(ApplicationProvider.getApplicationContext()).scaledTouchSlop.toFloat()
    /** The timing the settings give until one is chosen: Android's long-press timeout, and the bar's 60 ms both ways (#792). */
    private val timing get() = JoystickTiming(ViewConfiguration.getLongPressTimeout().toLong(), 60, 60)

    @Test fun theSettingsFirstChoicesAreAndroidLongPressTimeoutAndTheBarsSixtyMillis() {
        assertEquals(ViewConfiguration.getLongPressTimeout().toLong(), timing.delayMillis)
        assertEquals(60L, timing.verticalMillis)
        assertEquals(60L, timing.horizontalMillis)
    }

    /** Well past the dead zone: three slops. */
    private val far get() = 3 * slop

    @Test fun aFlickUpSendsOneUpHeardAsATapOfUp() {
        stick.answer = FakeArrowStickRules.flick("Up")
        show()
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(0f, -far)); up() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(listOf("Up" to false), sent)
        // The press is the key's, as the finger landed; the lift is Up's, which then is sent: a tap of Up.
        assertEquals(listOf(ArrowsKey to KeyTouch.Down, ArrowsKey to KeyTouch.Cancel, "Up" to KeyTouch.Up), touched)
        // The bar told the rule the offset from where the finger landed, Android's touch slop and long-press timeout.
        assertEquals(listOf(ArrowStickEvent.Down, ArrowStickEvent.Move, ArrowStickEvent.Up), stick.asked.map { it.event })
        assertEquals(listOf(0f, 0f, 0f), stick.asked.map { it.dx })
        assertEquals(listOf(0f, -far, -far), stick.asked.map { it.dy })
        assertEquals(setOf(slop), stick.asked.map { it.slop }.toSet())
        assertEquals(setOf(timing), stick.asked.map { it.timing }.toSet())
    }

    @Test fun theJoystickSettingsAreTheTimingTheBarGivesTheRule() {
        // The settings' own delay and two intervals reach every event the bar tells the rule (#792).
        val chosen = JoystickTiming(delayMillis = 250, verticalMillis = 120, horizontalMillis = 30)
        stick.answer = FakeArrowStickRules.hold("Down")
        show(hold = chosen)
        compose.mainClock.autoAdvance = false
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(0f, far)) }
        compose.mainClock.advanceTimeBy(1_000)
        key(ArrowsKey).performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(setOf(ArrowStickEvent.Down, ArrowStickEvent.Move, ArrowStickEvent.Due, ArrowStickEvent.Up), stick.asked.map { it.event }.toSet())
        assertEquals(setOf(chosen), stick.asked.map { it.timing }.toSet())
        // Down's sends are the Up and Down interval apart, from the chosen delay: not the bar's 60 ms, not Left and Right's.
        val times = stick.sends.map { it.first }
        assertEquals(times.first(), stick.asked.last { it.event == ArrowStickEvent.Move }.nowMillis + 250)
        assertEquals(List(times.size - 1) { 120L }, times.zipWithNext { a, b -> b - a })
    }

    @Test fun withNoSettingsBehindItTheBarHoldsTheKeyAsThePhonesOwnLongPressTimeoutSays() {
        // A bar with no settings behind it (a preview's) holds the key as it always has: the phone's own long-press
        // timeout, which accessibility's Touch and hold delay can lengthen — 1500 ms here, not a fixed 400 (#792).
        stick.answer = FakeArrowStickRules.hold("Down")
        show(hold = null, phoneLongPressMillis = 1_500)
        compose.mainClock.autoAdvance = false
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(0f, far)) }
        compose.mainClock.advanceTimeBy(2_000)
        key(ArrowsKey).performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(setOf(JoystickTiming(1_500, 60, 60)), stick.asked.map { it.timing }.toSet())
        // The first send waits the phone's own timeout, from the finger's leaving the dead zone.
        val slid = checkNotNull(stick.asked.firstOrNull { it.event == ArrowStickEvent.Move }).nowMillis
        assertEquals(slid + 1_500, stick.sends.first().first)
    }

    @Test fun aTapOnTheKeySendsNothing() {
        show()
        key(ArrowsKey).performTouchInput { down(center); up() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(emptyList<Pair<String, Boolean>>(), sent)
        assertEquals(listOf(ArrowsKey to KeyTouch.Down, ArrowsKey to KeyTouch.Up), touched)
    }

    /** Holds the key with the finger slid right, past many repeats, and gives back the time it slid. */
    private fun holdRight(): Long {
        stick.answer = FakeArrowStickRules.hold("Right")
        show()
        compose.mainClock.autoAdvance = false
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(far, 0f)) }
        compose.mainClock.advanceTimeBy(1_000)
        return stick.asked.last { it.event == ArrowStickEvent.Move }.nowMillis
    }

    /** What the hold sent: Right at the long-press timeout after the finger slid, then one each 60 ms, each a repeat. */
    private fun assertTheHoldRepeatedRight(slid: Long) {
        // In the second held: the first send, and one each 60 ms after it.
        val places = (1_000 - timing.delayMillis) / timing.horizontalMillis
        assertTrue("$sent", sent.size >= places && sent.all { it == ("Right" to true) })
        val times = stick.sends.map { it.first }
        assertEquals(slid + timing.delayMillis, times.first())
        assertEquals(List(times.size - 1) { timing.horizontalMillis }, times.zipWithNext { a, b -> b - a })
    }

    @Test fun aHoldToTheRightRepeatsRightAndStopsWhenTheFingerComesBackToTheCentre() {
        val slid = holdRight()
        assertTheHoldRepeatedRight(slid)
        val held = sent.size
        // Back where it landed: Right's run ends, told cancelled (no sound), and nothing more is sent while it rests there.
        key(ArrowsKey).performTouchInput { moveTo(center) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(held, sent.size)
        assertEquals(listOf(ArrowsKey to KeyTouch.Down, "Right" to KeyTouch.Cancel), touched)
        key(ArrowsKey).performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(held, sent.size)
        assertEquals(listOf(ArrowsKey to KeyTouch.Down, "Right" to KeyTouch.Cancel, ArrowsKey to KeyTouch.Up), touched)
    }

    @Test fun aHoldToTheRightStopsWhenTheFingerLifts() {
        val slid = holdRight()
        assertTheHoldRepeatedRight(slid)
        val held = sent.size
        key(ArrowsKey).performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        // No flick after a hold, and no repeat after the lift.
        assertEquals(held, sent.size)
        assertEquals(listOf(ArrowsKey to KeyTouch.Down, "Right" to KeyTouch.Cancel, ArrowsKey to KeyTouch.Up), touched)
    }

    /** The cap's pixels as drawn now. */
    private fun face() = compose.onNodeWithTag(keyTestTag(ArrowsKey), useUnmergedTree = true).captureToImage().toPixelMap().let { map ->
        IntArray(map.width * map.height) { map[it % map.width, it / map.width].toArgb() }
    }

    @Test fun aHoldToTheRightStopsWhenTheTouchIsTakenAwayAndTheCapComesBackToRest() {
        stick.answer = FakeArrowStickRules.hold("Right")
        show()
        compose.mainClock.autoAdvance = false
        val rest = face()
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(far, 0f)) }
        compose.mainClock.advanceTimeBy(1_000)
        val slid = stick.asked.last { it.event == ArrowStickEvent.Move }.nowMillis
        assertTheHoldRepeatedRight(slid)
        assertTrue("the held face is drawn down", !face().contentEquals(rest))
        val held = sent.size
        key(ArrowsKey).performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(1_000)
        // The repeat stops: nothing more is sent, Right's run ends and the key's touch is cancelled, both silent.
        assertEquals(held, sent.size)
        assertEquals(ArrowStickEvent.Cancel, stick.asked.last().event)
        assertEquals(listOf(ArrowsKey to KeyTouch.Down, "Right" to KeyTouch.Cancel, ArrowsKey to KeyTouch.Cancel), touched)
        // The cap is back where it rests.
        assertTrue("the face is back at rest", face().contentEquals(rest))
        compose.mainClock.autoAdvance = true
    }

    @Test fun aSlideOnTheKeyDoesNotScrollTheBar() {
        stick.answer = FakeArrowStickRules.flick("Left")
        // Fourteen keys do not fit the folded screen's bar: it scrolls.
        show(keys = listOf("Esc", ArrowsKey, "Ctrl", "Alt", "Shift", "Tab", "Enter", "Home", "End", "PgUp", "PgDn", "Backspace", "Delete", "Paste"))
        // Where Esc stands on the row, scrolled out of sight or not.
        fun esc() = compose.onNodeWithTag(keyTestTag("Esc"), useUnmergedTree = true).getUnclippedBoundsInRoot().left.value
        val start = esc()
        fun slide(name: String) {
            key(name).performTouchInput { down(center); repeat(4) { moveBy(Offset(-far, 0f)) }; up() }
            compose.waitForIdle()
        }
        slide(ArrowsKey)
        assertEquals(start, esc(), 0.5f)
        // The slide was the key's: the rule was told it, all four steps to the left, and its flick was sent.
        assertEquals(-4 * far, stick.asked.last { it.event == ArrowStickEvent.Up }.dx, 0.5f)
        assertEquals(listOf("Left" to false), sent)
        // The same slide on another key scrolls the bar, and sends nothing.
        slide("Tab")
        assertTrue("${esc()} < $start - 50", esc() < start - 50f)
        assertEquals(listOf("Left" to false), sent)
    }

    @Test fun aScreenReaderGetsTheFourArrowsAsActionsAndNoClickOfTheKeyItself() {
        show()
        val node = key(ArrowsKey).fetchSemanticsNode()
        assertEquals(listOf("Arrows"), node.config[SemanticsProperties.ContentDescription])
        val actions = node.config[SemanticsActions.CustomActions]
        assertEquals(listOf("Up", "Down", "Left", "Right"), actions.map { it.label })
        // Not a button: no click to offer a double tap, which would send nothing.
        assertNull(node.config.getOrNull(SemanticsActions.OnClick))
        assertNull(node.config.getOrNull(SemanticsProperties.Role))
        compose.runOnIdle { for (action in actions) action.action() }
        // Each sent as a click, with no finger.
        assertEquals(listOf("Up" to false, "Down" to false, "Left" to false, "Right" to false), sent)
        assertEquals(emptyList<Pair<String, KeyTouch>>(), touched)
        // A paused bar offers none.
        enabled = false
        compose.waitForIdle()
        assertNull(key(ArrowsKey).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
    }

    @Test fun theEditorOffersArrowsInTheNavigationGroupAfterTheFourArrows() {
        assertEquals(KeyGroup.Navigation, keyGroup(ArrowsKey))
        val navigation = OfferedKeys.filter { keyGroup(it) == KeyGroup.Navigation }
        assertEquals(listOf("Left", "Down", "Up", "Right", ArrowsKey, "Home", "End", "PgUp", "PgDn"), navigation)
        // The presets and the default bar are as they were: a person who wants Arrows places it.
        assertTrue(Settings.DEFAULT_KEY_BAR.split(',').none { it == ArrowsKey })
    }

    // The workspace's bar: what Arrows sends goes the arrow keys' path, and is felt and heard as theirs (#384, #385).

    @Config(qualifiers = "w393dp-h894dp-420dpi")
    @Test fun onTheWorkspaceTheArrowsGoTheArrowKeysPathAndAreToldAsTheirStrokes() {
        val strokes = FakeKeyStrokeRules()
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveKeyBar(listOf("Esc", ArrowsKey, "Tab"))
        // The app's own active connection, over the shadow core: its focused pane takes the keys.
        app.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(app.active)
        c.publish(UiState(status = "connected", server = "velo", session = "s", focused = "a",
            windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))), window = "w1"))
        compose.setContent {
            val view: View = LocalView.current
            CompositionLocalProvider(LocalKeyLayoutRules provides layouts, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides strokes, LocalHapticOutput provides RecordingHapticOutput(),
                LocalArrowStickRules provides stick, LocalViewConfiguration provides FakeViewConfiguration(LocalViewConfiguration.current, longPressTimeoutMillis = 1_500),
                LocalUptimeMillis provides { compose.mainClock.currentTime }) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()

        // A flick up: one Up, sent as the Up key sends it, and told as a tap of Up: the press, the lift, the send untold.
        stick.answer = FakeArrowStickRules.flick("Up")
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(0f, -far)); up() }
        compose.waitForIdle()
        assertEquals(listOf(Triple("a", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN), Triple("a", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_UP)),
            ShadowVeloCore.keys.toList())
        assertEquals(listOf(StrokeEvent.Down, StrokeEvent.Cancel, StrokeEvent.Up, StrokeEvent.Sent), strokes.asked.map { it.second })
        ShadowVeloCore.keys.clear()
        strokes.asked.clear()

        stick.answer = FakeArrowStickRules.hold("Right")
        // A hold to the right: Right again and again, each told as a held arrow key's repeat; as the finger lifts, Right's
        // run ends untold and the key's own lift is told.
        compose.mainClock.autoAdvance = false
        key(ArrowsKey).performTouchInput { down(center); moveBy(Offset(far, 0f)) }
        compose.mainClock.advanceTimeBy(2_100)
        key(ArrowsKey).performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val keys = ShadowVeloCore.keys.toList()
        assertTrue("$keys", keys.size >= 2 * 5 && keys.all { it.first == "a" && it.second == KeyEvent.KEYCODE_DPAD_RIGHT })
        val events = strokes.asked.map { it.second }
        val repeats = events.drop(1).dropLast(2)
        assertEquals(listOf(StrokeEvent.Down), events.take(1))
        assertEquals(listOf(StrokeEvent.Cancel, StrokeEvent.Up), events.takeLast(2))
        assertTrue("$events", repeats.size == keys.size / 2 && repeats.all { it == StrokeEvent.SentRepeat })
        // Whether each key repeats: Arrows itself does not, Right does.
        assertEquals(listOf(false) + List(repeats.size + 1) { true } + false, strokes.asked.map { it.third })
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts.toList())
        // The workspace's bar hands the rule the settings' timing built from the phone's own long-press timeout (#792):
        // 1500 ms here, as accessibility's Touch and hold delay can make it, and not a fixed 400 ms.
        assertEquals(setOf(JoystickTiming(1_500, 60, 60)), stick.asked.map { it.timing }.toSet())
        val slid = stick.asked.last { it.event == ArrowStickEvent.Move }.nowMillis
        assertEquals(slid + 1_500, stick.sends.first { it.second == "Right" }.first)
    }

    // The folded screen upright (WsClosedKeyBar), its bar asked whether its one row fits.

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    /** The workspace at Medium with [keys] on its bar, and a two-row grid of them that the core would show if asked to. */
    private fun workspace(keys: List<String>) {
        layouts.shown = KeyGrid((keys.size + 1) / 2, keys + List(keys.size % 2) { null })
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveKeyBar(keys)
        compose.setContent {
            val view: View = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalKeyLayoutRules provides layouts,
                LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalKeyFeelRules provides FakeKeyFeelRules(),
                LocalArrowStickRules provides stick) {
                VeloTheme(UiSize.Medium) {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    @Config(qualifiers = "w475dp-h751dp-420dpi")
    @Test fun onTheFoldedScreenTheBoardsRowWithTheFourArrowsDoesNotFitOneRow() {
        workspace(listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "/", "Tab", "Enter", "Left", "Down", "Right"))
        assertEquals(listOf(true to false), layouts.usesGridAsked.distinct())
    }

    @Config(qualifiers = "w475dp-h751dp-420dpi")
    @Test fun onTheFoldedScreenTheBoardsRowWithArrowsInPlaceOfTheFourFitsOneRowWithoutScrolling() {
        val keys = listOf("Esc", "Ctrl", "Alt", "Backspace", ArrowsKey, "/", "Tab", "Enter")
        workspace(keys)
        // Upright, and the one row fits: the core keeps it (#380), as it does on any phone.
        assertEquals(listOf(true to true), layouts.usesGridAsked.distinct())
        val bar = bounds("key-bar")
        assertEquals("one row: 6 + 44 + 6", 56f, height(bar), 1f)
        val caps = keys.map { bounds(keyTestTag(it)) }
        for (cap in caps) {
            assertEquals(caps.first().top.value, cap.top.value, 0.5f)
            assertEquals(width(caps.first()), width(cap), 0.5f)
        }
        assertTrue("caps of ${width(caps.first())} are at least the key's 36", width(caps.first()) >= 36f - 0.5f)
        // Every cap stands on the bar as it shows, the last a gap from its end: there is nothing to scroll to.
        assertEquals(6f, caps.first().left.value - bar.left.value, 0.5f)
        assertEquals(6f, bar.right.value - caps.last().right.value, 0.5f)
    }
}
