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
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.FakeRailTapJudges.Told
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
 * The double tap on the rail's free strip (#300), on the strip alone: while it is given, every pointer's change is told
 * to the judge as the system reports it, and its answer calls it; the strip's scroll and its wheel run as they do
 * without it. The judging is the core's (`DoubleTap.zig`), also which finger is followed, which is another finger joined
 * and which lift is a cancel; here a [FakeRailTapJudges] answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowEndPullNative::class], qualifiers = "w393dp-h894dp-420dpi")
class RailDoubleTapTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val windows = listOf(WheelWindow("a", "one", null), WheelWindow("b", "two", null), WheelWindow("c", "three", null))
    private val judges = FakeRailTapJudges(FakeRailTapJudges.onTheSecondLift)
    private var doubleTaps = 0
    private var watching by mutableStateOf(true)
    private var shown by mutableStateOf(true)
    private var opened = 0
    private val picked = mutableListOf<String>()

    private fun strip() {
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                if (shown) RailScrubber(windows, shown = 0, turns = true, haptics = false,
                    onOpen = { opened++; windows }, onTurn = { _, _ -> }, onPick = { picked += it.id; false }, onSelect = {},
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
        // Each click holds a still move, told as it comes: the core judges it as part of the tap.
        assertEquals(listOf(RailTouch.Down, RailTouch.Move, RailTouch.Up, RailTouch.Down, RailTouch.Move, RailTouch.Up), judge.touches)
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

    @Test fun eachFingersChangeIsToldWithItsPointerAndHowManyAreDown() {
        judges.answer = { false }
        strip()
        compose.onNodeWithTag("strip").performTouchInput {
            down(0, center); advanceEventTime(20); down(1, center + Offset(0f, 40f)); advanceEventTime(20); up(1)
            advanceEventTime(20); up(0)
        }
        compose.waitForIdle()
        val told = judges.made.single().told
        val first = told.first().pointer
        val second = told.first { it.pointer != first }.pointer
        // The finger that stays down is told in each event too, as a move: which one the taps are is the core's to say.
        assertEquals(listOf(
            Told(RailTouch.Down, first, 1, false),
            Told(RailTouch.Move, first, 2, false), Told(RailTouch.Down, second, 2, false),
            Told(RailTouch.Move, first, 1, false), Told(RailTouch.Up, second, 1, false),
            Told(RailTouch.Up, first, 0, false),
        ), told)
        assertEquals(0, doubleTaps)
    }

    @Test fun aCancelledTouchIsToldAsALiftTakenBeforeTheStrip() {
        strip()
        compose.onNodeWithTag("strip").performTouchInput { down(center); advanceEventTime(30); cancel() }
        compose.waitForIdle()
        val told = judges.made.single().told
        val pointer = told.first().pointer
        assertEquals(listOf(Told(RailTouch.Down, pointer, 1, false), Told(RailTouch.Up, pointer, 0, true)), told)
        assertEquals(0, doubleTaps)
    }

    @Test fun aFingerLeftDownIsCountedWhenTheNextFingerLands() {
        judges.answer = { false }
        strip()
        // Finger 0 goes down, finger 1 joins, 0 lifts; with 1 still down, finger 2 taps.
        compose.onNodeWithTag("strip").performTouchInput {
            down(0, center); advanceEventTime(10); down(1, center + Offset(0f, 120f)); advanceEventTime(10); up(0)
            advanceEventTime(50); down(2, center); advanceEventTime(40); up(2)
            advanceEventTime(30); up(1)
        }
        compose.waitForIdle()
        val downs = judges.made.single().told.filter { it.touch == RailTouch.Down }
        assertEquals("each finger's press, told with how many are down", listOf(1, 2, 2), downs.map { it.pressed })
        assertEquals(3, downs.map { it.pointer }.toSet().size)
        // Once every finger is up, a finger lands alone again.
        judges.made.single().told.clear()
        compose.onNodeWithTag("strip").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals(listOf(1), judges.made.single().told.filter { it.touch == RailTouch.Down }.map { it.pressed })
    }

    @Test fun withoutItNoJudgeIsMadeAndTapsDoNothing() {
        watching = false
        strip()
        compose.onNodeWithTag("strip").performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        assertTrue(judges.made.isEmpty())
        assertEquals(0, doubleTaps)
    }

    @Test fun aPressHeldStillDoesNothing() {
        strip()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("strip").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, opened)
        compose.onNodeWithTag("strip").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(emptyList<String>(), picked)
        assertEquals(0, doubleTaps)
    }

    @Test fun aDragOpensTheWheelAndLiftPicks() {
        strip()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("strip").performTouchInput { down(center); moveBy(Offset(0f, -100f)) }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, opened)
        compose.onNodeWithTag("strip").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf("a"), picked)
        assertEquals(0, doubleTaps)
    }

    @Test fun aDragTurnsTheWheelTheSameWithAndWithoutTheJudge() {
        watching = false
        strip()
        drag()
        assertEquals(1, opened)
        assertEquals(listOf("a"), picked)
        opened = 0
        picked.clear()
        watching = true
        compose.waitForIdle()
        drag()
        assertEquals(1, opened)
        assertEquals(listOf("a"), picked)
        // The judge saw the drag, and took none of it.
        val touches = judges.made.single().touches
        assertEquals(RailTouch.Down, touches.first())
        assertTrue(RailTouch.Move in touches)
        assertEquals(RailTouch.Up, touches.last())
        assertEquals(0, doubleTaps)
    }

    @Test fun aStripOfOneWindowOpensTheWheelOnADrag() {
        val lone = listOf(WheelWindow("only", "one", null))
        opened = 0
        picked.clear()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                RailScrubber(lone, shown = 0, turns = true, haptics = false,
                    onOpen = { opened++; lone }, onTurn = { _, _ -> }, onPick = { picked += it.id; false }, onSelect = {},
                    modifier = Modifier.size(60.dp, 600.dp).testTag("strip"))
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("strip").performTouchInput { down(center); moveBy(Offset(0f, -100f)) }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, opened)
        compose.onNodeWithTag("strip").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf("only"), picked)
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
