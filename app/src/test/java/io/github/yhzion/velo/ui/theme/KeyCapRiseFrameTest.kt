package io.github.yhzion.velo.ui.theme

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A released key's face is drawn in the frame its depth is worked out for (#413). On a phone a coroutine resumed from a
 * frame callback runs after that frame's draw (`AndroidUiDispatcher`), so the depth must be written inside the
 * callback. The Compose test rule's clock resumes the coroutine at once and cannot tell; here the frames come from a
 * [BroadcastFrameClock], which runs each frame's callback as the frame is sent, and the resumed coroutine waits in a
 * dispatcher that runs only when told, as a phone's waits for the frame to end. What the frame draws is the depth right
 * after the frame is sent, before the dispatcher runs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyCapRiseFrameTest {
    private val dispatcher = StandardTestDispatcher()
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(dispatcher + frames)

    @After
    fun tearDown() = scope.cancel()

    /** A face down, released by a finger that left at [leftMillis]: the way up has begun and waits for its first frame. */
    private fun released(leftMillis: Long?): KeyCapPress = KeyCapPress(scope).apply {
        down()
        held = false
        rise(leftMillis)
        dispatcher.scheduler.runCurrent()
    }

    /** The frame at [millis]: its callbacks run, and the coroutines they resume do not, as on a phone mid-frame. */
    private fun frame(millis: Long) = frames.sendFrame(millis * 1_000_000L)

    private fun depthAt(sinceLeftMillis: Float) = 1f - KeyReleaseEasing.transform((sinceLeftMillis / KeyReleaseMillis).coerceAtMost(1f))

    @Test
    fun eachFrameDrawsTheDepthWorkedOutForIt() {
        val press = released(leftMillis = 1_000)
        frame(1_016)
        assertEquals("the first frame after the finger left", depthAt(16f), press.depth, 1e-6f)
        dispatcher.scheduler.runCurrent()
        frame(1_032)
        assertEquals("the second", depthAt(32f), press.depth, 1e-6f)
        dispatcher.scheduler.runCurrent()
        frame(1_048)
        assertEquals("the third", depthAt(48f), press.depth, 1e-6f)
    }

    @Test
    fun theLastFrameOfTheWayUpDrawsTheFaceAtRest() {
        val press = released(leftMillis = 1_000)
        for (t in 1_016L..1_080L step 16) {
            frame(t)
            dispatcher.scheduler.runCurrent()
        }
        frame(1_096)
        assertEquals("past the way up's length, in the frame that gets there", 0f, press.depth, 0f)
        dispatcher.scheduler.runCurrent()
        // Done: no frame moves it again.
        frame(1_112)
        assertEquals(0f, press.depth, 0f)
        assertEquals("nothing waits for a frame any more", false, frames.hasAwaiters)
    }

    @Test
    fun withNoTimeOfLeavingTheWayUpStartsInItsFirstFrame() {
        val press = released(leftMillis = null)
        frame(2_000)
        assertEquals("the first frame is the way up's start: the face is still down", 1f, press.depth, 1e-6f)
        dispatcher.scheduler.runCurrent()
        frame(2_016)
        assertEquals(depthAt(16f), press.depth, 1e-6f)
    }

    @Test
    fun aFingerBackOnTheKeyMidWayKeepsTheFaceDownThroughTheNextFrame() {
        val press = released(leftMillis = 1_000)
        frame(1_016)
        dispatcher.scheduler.runCurrent()
        press.down()
        frame(1_032)
        assertEquals("the way up was given up as the finger came back", 1f, press.depth, 0f)
        dispatcher.scheduler.runCurrent()
        frame(1_048)
        assertEquals(1f, press.depth, 0f)
    }
}
