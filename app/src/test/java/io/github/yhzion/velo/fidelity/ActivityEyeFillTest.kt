package io.github.yhzion.velo.fidelity

import android.app.Application
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.R
import io.github.yhzion.velo.ui.theme.CapsuleIcon
import io.github.yhzion.velo.ui.theme.GlassCapsule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.mediumAt
import io.github.yhzion.velo.ui.theme.veloSizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The sidebar's Activity eye fills its cell in the accent while Activity is on, its glyph in `onAccent`, as a switch
 * that is on (#660). Every other capsule icon keeps the grey `glassSelected` cell when selected.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ActivityEyeFillTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val sidebar = VeloTheme.colors.sidebar

    private fun near(a: Color, b: Color) =
        abs(a.red - b.red) < 3 / 255f && abs(a.green - b.green) < 3 / 255f && abs(a.blue - b.blue) < 3 / 255f

    /** The cell's colour left of the glyph: 15 % in from the control's left edge, at its middle. */
    private fun PixelMap.cell() = this[(width * 0.15f).toInt(), height / 2]

    /** How many pixels inside the cell, away from its rim, are [color]: the glyph's, the cell's fill being another. */
    private fun PixelMap.inside(color: Color): Int {
        val r = width * 0.4f
        var n = 0
        for (y in 0 until height) for (x in 0 until width) {
            if (hypot(x - width / 2f, y - height / 2f) < r && near(this[x, y], color)) n++
        }
        return n
    }

    private fun eye(scene: String): PixelMap {
        compose.setContent { FidelityScenes.getValue(scene)() }
        compose.waitForIdle()
        return compose.onNodeWithTag("activity-toggle", useUnmergedTree = true).captureToImage().toPixelMap()
    }

    @Test fun theEyeIsFilledInTheAccentWhileActivityIsOn() {
        val on = eye("sidebar-activity")
        assertTrue("cell ${on.cell()}", near(on.cell(), sidebar.accent))
        assertTrue("glyph in onAccent", on.inside(sidebar.onAccent) > 0)
        assertEquals("glyph in onGlass", 0, on.inside(sidebar.onGlass))
    }

    @Test fun theUnreadDotOnTheLitEyeIsTheGlyphsColourNotTheCells() {
        val on = eye("sidebar-activity")
        val sizes = veloSizes(UiSize.Medium)
        // The dot's centre: 9 in from the control's top right, half a dot further (CapsuleIcon), in pixels of the capture.
        val centre = (mediumAt(UiSize.Medium, 9.dp) + sizes.dot / 2).value * on.width / sizes.control.value
        val dot = on[(on.width - centre).toInt(), centre.toInt()]
        assertFalse("dot $dot is the cell's accent", near(dot, sidebar.accent))
        assertTrue("dot $dot in onAccent", near(dot, sidebar.onAccent))
    }

    @Test fun theEyeShowsItsGlassWhileActivityIsOff() {
        val off = eye("sidebar-fold")
        assertTrue("cell ${off.cell()}", near(off.cell(), sidebar.glass))
        assertTrue("glyph in onGlass", off.inside(sidebar.onGlass) > 0)
    }

    @Test fun anotherSelectedCapsuleIconKeepsItsGreyCell() {
        var selectedCell = Color.Unspecified
        var glyph = Color.Unspecified
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                selectedCell = VeloTheme.surface.glassSelected
                glyph = VeloTheme.surface.onGlass
                GlassCapsule {
                    CapsuleIcon(painterResource(R.drawable.ic_toolbar_command), "Tab 1", {}, Modifier.testTag("tab"), selected = true)
                }
            }
        }
        compose.waitForIdle()
        val tab = compose.onNodeWithTag("tab", useUnmergedTree = true).captureToImage().toPixelMap()
        assertTrue("cell ${tab.cell()}", near(tab.cell(), selectedCell))
        assertTrue("glyph in onGlass", tab.inside(glyph) > 0)
    }
}
