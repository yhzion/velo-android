package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.KeyCap
import io.github.yhzion.velo.ui.theme.KeyLiftBoost
import io.github.yhzion.velo.ui.theme.LocalKeyLiftBoost
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The key lift's boost wired (#419): a finger landing on a cap asks for the hint session as it lands, with the
 * display's frame period for its target, and the finger's leaving asks for the increase as the face starts to rise.
 * The one path from the cap's touch to the phone's boost: [KeyCapPress] is a private of the theme and its tests
 * ([KeyCapRiseFrameTest]) stand in for the frame arithmetic, so here the whole cap is pressed.
 */
@RunWith(RobolectricTestRunner::class)
// Native graphics: the cap is drawn and its legends measured as on a phone.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyCapLiftBoostTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** What the boost was asked, to hold against what a touch on a cap does. */
    private class RecordingBoost : KeyLiftBoost {
        val presses = mutableListOf<Long>()
        val lifts = mutableListOf<Long>()
        override fun pressed(framePeriodNanos: Long): Boolean { presses += framePeriodNanos; return true }
        override fun lifting(): Boolean { lifts += 1; return true }
    }

    @Test
    fun aFingerLandingOnAKeyAsksForTheSessionWithTheDisplayFrameAndItsLeavingAsksForTheIncrease() {
        val boost = RecordingBoost()
        compose.setContent {
            CompositionLocalProvider(LocalKeyLiftBoost provides boost) {
                WithBoardKeyRules {
                    VeloTheme(UiSize.Medium) {
                        KeyCap("Esc", onClick = {}, capModifier = Modifier.testTag(keyTestTag("Esc")), modifier = Modifier.width(120.dp))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals("a cap drawn held by nothing asks for no session", emptyList<Long>(), boost.presses)
        assertEquals("nothing rising asks for no increase", emptyList<Long>(), boost.lifts)
        compose.onNodeWithTag(keyTestTag("Esc"), useUnmergedTree = true).onParent().performTouchInput { down(center); up() }
        compose.waitForIdle()
        // Robolectric's display runs at 60: the period the session is made with.
        assertEquals("the press made the session with the frame period", listOf(16_666_666L), boost.presses)
        assertEquals("the lift asked for the increase once", 1, boost.lifts.size)
    }
}
