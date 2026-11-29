package io.github.yhzion.velo.ui

import android.app.Application
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The double tap on the rail's free strip (#300), on the strip alone: while it is given, every touch is told to the
 * judge and its answer calls it; the strip's scroll and its wheel run as they do without it. The judging is the
 * core's (`DoubleTap.zig`); here a [FakeRailTapJudges] answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RailDoubleTapTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val windows = listOf(WheelWindow("a", "one", null), WheelWindow("b", "two", null), WheelWindow("c", "three", null))
    private val judges = FakeRailTapJudges(FakeRailTapJudges.onTheSecondLift)
    private var doubleTaps = 0
    private var watching by mutableStateOf(true)
    private var shown by mutableStateOf(true)
    private var scrolled = 0f
    private var opened = 0
    private val picked = mutableListOf<String>()

    private fun strip() {
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                if (shown) RailScrubber(windows, shown = "a", scrolls = true, turns = true, haptics = false,
                    pane = { "p" }, touchEpoch = { 0 }, pressed = { false },
                    onScroll = { _, dy -> scrolled += dy; true },
                    onOpen = { opened++; windows.map { it.id } }, onTurn = { _, _ -> }, onPick = { picked += it }, onSelect = {},
                    modifier = Modifier.size(60.dp, 600.dp).testTag("strip"),
                    onDoubleTap = if (watching) ({ doubleTaps++ }) else null, tapJudge = judges::make)
            }
        }
        compose.waitForIdle()
    }

    /** A plain drag down the strip, the same each time. */
    private fun drag() {
        compose.onNodeWithTag("strip").performTouchInput {
            down(center)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, 20f)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
    }

    @Test fun aDoubleTapTheJudgeAnswersCallsItOnce() {
        strip()
        compose.onNodeWithTag("strip").performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        assertEquals(1, doubleTaps)
        val judge = judges.made.single()
        assertEquals(listOf(RailTouch.Down, RailTouch.Up, RailTouch.Down, RailTouch.Up), judge.touches)
    }

    @Test fun theJudgeIsToldTheSystemsThresholds() {
        strip()
        compose.onNodeWithTag("strip").performTouchInput { click(center) }
        compose.waitForIdle()
        val system = ViewConfiguration.get(ApplicationProvider.getApplicationContext())
        val config = judges.made.single().configs.first()
        assertEquals(ViewConfiguration.getDoubleTapTimeout().toLong(), config.doubleTapTimeoutMs)
        assertEquals(system.scaledDoubleTapSlop.toFloat(), config.doubleTapSlopPx)
        assertEquals(system.scaledTouchSlop.toFloat(), config.touchSlopPx)
        assertEquals(ViewConfiguration.getLongPressTimeout().toLong(), config.longPressTimeoutMs)
        // DOUBLE_TAP_MIN_TIME is hidden in the platform; Compose's configuration gives the same 40 ms.
        assertEquals(40L, config.doubleTapMinTimeMs)
        assertEquals(0, doubleTaps)
    }

    @Test fun aSecondFingerIsToldAsAnotherFingerAndItsLiftIsNotTold() {
        strip()
        compose.onNodeWithTag("strip").performTouchInput {
            down(0, center); advanceEventTime(20); down(1, center + Offset(0f, 40f)); advanceEventTime(20); up(1)
            advanceEventTime(20); up(0)
        }
        compose.waitForIdle()
        assertEquals(listOf(RailTouch.Down, RailTouch.ExtraPointer, RailTouch.Up), judges.made.single().touches)
        assertEquals(0, doubleTaps)
    }

    @Test fun aCancelledTouchIsToldAsCancel() {
        strip()
        compose.onNodeWithTag("strip").performTouchInput { down(center); advanceEventTime(30); cancel() }
        compose.waitForIdle()
        assertEquals(listOf(RailTouch.Down, RailTouch.Cancel), judges.made.single().touches)
        assertEquals(0, doubleTaps)
    }

    @Test fun aFingerLeftDownMakesTheNextTapsOtherFingers() {
        strip()
        // Finger 0 goes down, finger 1 joins, 0 lifts; with 1 still down, finger 2 taps twice.
        compose.onNodeWithTag("strip").performTouchInput {
            down(0, center); advanceEventTime(10); down(1, center + Offset(0f, 120f)); advanceEventTime(10); up(0)
            advanceEventTime(50); down(2, center); advanceEventTime(40); up(2)
            advanceEventTime(100); down(2, center); advanceEventTime(40); up(2)
            advanceEventTime(30); up(1)
        }
        compose.waitForIdle()
        assertEquals(listOf(RailTouch.Down, RailTouch.ExtraPointer, RailTouch.Up, RailTouch.ExtraPointer, RailTouch.ExtraPointer),
            judges.made.single().touches)
        assertEquals(0, doubleTaps)
        // Once every finger is up, a finger down alone is followed again.
        judges.made.single().touches.clear()
        compose.onNodeWithTag("strip").performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        assertEquals(listOf(RailTouch.Down, RailTouch.Up, RailTouch.Down, RailTouch.Up), judges.made.single().touches)
        assertEquals(1, doubleTaps)
    }

    @Test fun withoutItNoJudgeIsMadeAndTapsDoNothing() {
        watching = false
        strip()
        compose.onNodeWithTag("strip").performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        assertTrue(judges.made.isEmpty())
        assertEquals(0, doubleTaps)
    }

    @Test fun aDragScrollsThePaneAsFarAsWithoutIt() {
        watching = false
        strip()
        drag()
        val without = scrolled
        assertTrue("the drag scrolled $without", without > 100f)
        scrolled = 0f
        watching = true
        compose.waitForIdle()
        drag()
        assertEquals(without, scrolled, 0.01f)
        // The judge saw the drag, and took none of it.
        val touches = judges.made.single().touches
        assertEquals(RailTouch.Down, touches.first())
        assertTrue(RailTouch.Move in touches)
        assertEquals(RailTouch.Up, touches.last())
        assertEquals(0, doubleTaps)
    }

    @Test fun aLongPressStillTurnsTheWheelAndPicks() {
        strip()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("strip").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, opened)
        compose.onNodeWithTag("strip").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf("a"), picked)
        assertEquals(0, doubleTaps)
    }

    @Test fun theJudgeIsLetGoWhenItIsTakenAwayOrTheStripGoes() {
        strip()
        val first = judges.made.single()
        watching = false
        compose.waitForIdle()
        assertTrue(first.closed)
        watching = true
        compose.waitForIdle()
        val second = judges.made.last()
        assertTrue(second !== first && !second.closed)
        shown = false
        compose.waitForIdle()
        assertTrue(second.closed)
    }
}
