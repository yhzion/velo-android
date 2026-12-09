package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The hand-over of the Arrows key's hold to the bar on its surface (#792): the workspace provides
 * [LocalJoystickTiming] in its own composition, and a composition local does not cross into the
 * hosted one, so [KeyBarSurfaceHost] takes the timing as a parameter and [hostedCompositionLocals]
 * provides it to the hosted composition, as it does the density (#809) and the macros. Without the
 * entry the hosted bar's Arrows key reads no timing and holds the key at the phone's own long-press
 * timeout and the standard 60 ms, whatever the settings of Settings › Keyboard › Joystick say.
 *
 * Why the hand-over and not a hosted bar: a JVM test cannot host a surface — the hosted composition
 * lives in a SurfaceControlViewHost, whose hosted view #809's tests replace with a stand-in
 * ([KeyBarSurfaceView.hostedViewForTest]) — so this test reads, inside a real composition, what
 * [hostedCompositionLocals] would give the hosted bar under [LocalJoystickTiming]: the timing a
 * caller hands [KeyBarSurfaceHost] lands on its [KeyBarSurfaceState] (`state.timing = timing`), and
 * a caller that hands none — the default, the Keyboard settings' preview — provides none, and its
 * bar holds the key as the phone's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarSurfaceTimingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** What a hosted composition built from [state] would read as the Arrows key's hold. */
    private fun hostedTiming(state: KeyBarSurfaceState): JoystickTiming? {
        var read: JoystickTiming? = null
        compose.setContent {
            CompositionLocalProvider(*hostedCompositionLocals(state)) {
                read = LocalJoystickTiming.current
            }
        }
        compose.waitForIdle()
        return read
    }

    @Test fun theTimingTheHostIsGivenIsWhatTheHostedCompositionReadsUnderLocalJoystickTiming() {
        // The settings' own delay and intervals reach the bar on the surface as they reach the
        // in-window bar through the workspace's provider (#792).
        val chosen = JoystickTiming(delayMillis = 250, verticalMillis = 120, horizontalMillis = 200)
        assertEquals(chosen, hostedTiming(KeyBarSurfaceState().also { it.timing = chosen }))
    }

    @Test fun aCallerThatHandsNoTimingProvidesNoneSoTheKeyHoldsThePhonesOwn() {
        // The host's timing parameter defaults to null and the state's field starts null: a caller
        // with no settings behind it — the Keyboard settings' preview — hosts a bar whose Arrows key
        // falls back to the phone's own long-press timeout and the standard 60 ms, as an in-window
        // bar of the same caller does.
        assertNull(hostedTiming(KeyBarSurfaceState()))
    }
}
