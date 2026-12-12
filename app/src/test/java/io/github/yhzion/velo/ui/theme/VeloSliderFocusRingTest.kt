package io.github.yhzion.velo.ui.theme

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * The keyboard's focus ring on a slider (#917): a line of the accent standing off the knob, on the surface between
 * them. It comes with a focus that is asked for and with the Tab key, goes when the focus moves on
 * to another control, and stands round the knob wherever the knob is, at every size.
 */
@RunWith(RobolectricTestRunner::class)
// Native graphics: the ring is drawn as on a phone, and its pixels are read.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class VeloSliderFocusRingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val sheet = VeloPalettes.dark.sheet
    private data class Shown(val value: Float, val size: UiSize)
    private var shown by mutableStateOf(Shown(0.5f, UiSize.Medium))
    private var composed = false

    /** A slider [value] of the way along its range on the sheet's fill at [size], between two plain nodes: one the Tab key brings the focus from, one it goes on to. Draws anew: a test sets its content once, so each call changes what the one content shows. */
    private fun show(value: Float, size: UiSize = UiSize.Medium) {
        shown = Shown(value, size)
        if (!composed) compose.setContent {
            val now = shown
            VeloTheme(now.size) {
                VeloSurface(VeloTheme.colors.sheet) {
                    Column(Modifier.fillMaxSize().background(sheet.surface).padding(24.dp)) {
                        Box(Modifier.size(48.dp).focusable().testTag("above"))
                        VeloSlider(now.value, {}, Modifier.fillMaxWidth().testTag("slider"))
                        Box(Modifier.size(48.dp).focusable().testTag("below"))
                    }
                }
            }
        }
        composed = true
        compose.waitForIdle()
    }

    private val slider: SemanticsNodeInteraction get() = compose.onNodeWithTag("slider")

    /**
     * The colour drawn straight above or under the knob, [off] dp out from its rim (in, for a negative [off]): the
     * knob's centre is where the slider puts it for the value, in the middle of its height.
     */
    private fun besideKnob(off: Float, under: Boolean = false): Color {
        val image = slider.captureToImage()
        val (value, size) = shown
        val knob = with(compose.density) { veloSizes(size).sliderKnob.toPx() }
        val reach = knob / 2 + with(compose.density) { off.dp.toPx() }
        val x = (knob / 2 + (image.width - knob) * value).roundToInt()
        val y = (image.height / 2f + if (under) reach else -reach).roundToInt()
        return image.toPixelMap()[x, y]
    }

    @Test fun theRingComesWithARequestedFocusAndGoesWhenTheFocusMovesOn() {
        show(value = 0.5f)
        assertEquals("no focus: the surface above the knob", sheet.surface, besideKnob(3f))
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        slider.assertIsFocused()
        assertEquals("focused: the ring above the knob", sheet.accent, besideKnob(3f))
        compose.onNodeWithTag("below").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        slider.assertIsNotFocused()
        compose.onNodeWithTag("below").assertIsFocused()
        assertEquals("the focus moved on: the surface above the knob", sheet.surface, besideKnob(3f))
    }

    @Test fun theRingStandsTwoOffTheKnobOnTheSurfaceBetweenThem() {
        show(value = 0.5f)
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        // From the knob out: its white, 2 of the surface, the ring's 2, the surface again.
        assertEquals(Color.White, besideKnob(-4f))
        assertEquals(sheet.surface, besideKnob(1f))
        assertEquals(sheet.accent, besideKnob(2.5f))
        assertEquals(sheet.accent, besideKnob(3.5f))
        assertEquals(sheet.surface, besideKnob(5f))
    }

    @Test fun theRingStandsRoundTheKnobWhereverItIsAtEverySize() {
        show(value = 0f)
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        for (size in UiSize.entries) for (value in listOf(0f, 0.25f, 0.5f, 0.9f, 1f)) {
            show(value, size)
            slider.assertIsFocused()
            assertEquals("$size at $value: above the knob", sheet.accent, besideKnob(3f))
            assertEquals("$size at $value: under the knob", sheet.accent, besideKnob(3f, under = true))
        }
    }

    /** The keyboard's own way in: Tab, sent to the control that has the focus, moves the focus to the slider, and the ring follows it. */
    @Test fun theRingComesWhenTabMovesTheFocusOnFromTheControlBeforeIt() {
        show(value = 0.5f)
        val before = compose.onNodeWithTag("above")
        before.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        before.assertIsFocused()
        assertEquals("the focus is on the control before the slider: no ring", sheet.surface, besideKnob(3f))
        before.performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        slider.assertIsFocused()
        assertEquals("focused by Tab: the ring above the knob", sheet.accent, besideKnob(3f))
    }
}
