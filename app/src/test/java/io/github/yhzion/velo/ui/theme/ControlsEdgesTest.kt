package io.github.yhzion.velo.ui.theme

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * What the Settings restructure keeps of the Controls board's controls and what it adds to them (#917), as they are
 * drawn on the sheet at Medium: a group has no fill, the group radius and a border of the group's edge, with the
 * hairline between its rows as faint as before; a switch stays 51 by 31; the selected cell of a segmented control and
 * a selected list row keep their fill and are ringed with the selected edge.
 */
@RunWith(RobolectricTestRunner::class)
// Native graphics: the edges are drawn as on a phone, and their pixels are read.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ControlsEdgesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val sheet = VeloPalettes.dark.sheet

    /** [content] on the sheet's colours over [under]: what a control with no fill of its own lets show. */
    private fun show(under: Color = sheet.surface, content: @Composable () -> Unit) {
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                VeloSurface(VeloTheme.colors.sheet) {
                    Column(Modifier.fillMaxSize().background(under).padding(24.dp)) { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun pixels(tag: String) = node(tag).captureToImage().toPixelMap()

    /** How far apart two colours are: the largest difference of a channel. */
    private fun apart(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    @Test fun aGroupHasNoFillAndStandsOutByItsEdge() {
        // Red under the group: a fill of its own, the sheet's or the raised card's, would cover it.
        show(under = Color.Red) {
            GroupCard(Modifier.fillMaxWidth().testTag("group")) {
                SettingRow("Size", tag = "size") { Text("Medium") }
                GroupDivider(Modifier.testTag("divider"))
                SettingRow("Style", tag = "style") { Text("Comfortable") }
            }
        }
        val group = pixels("group")
        val w = group.width
        val h = group.height
        // The border is the group's edge, on all four sides.
        for ((x, y) in listOf(0 to h / 2, w - 1 to h / 2, w / 2 to 0, w / 2 to h - 1)) {
            assertEquals("the border at $x, $y", sheet.groupEdge, group[x, y])
        }
        // The corners are the group radius': what is under the group shows outside them.
        val radius = with(compose.density) { veloRadii(UiSize.Medium).group.roundToPx() }
        for ((x, y) in listOf(0 to 0, w - 1 to 0, 0 to h - 1, w - 1 to h - 1, 0 to radius / 2, radius / 2 to 0, w - 1 - radius / 2 to 0)) {
            assertEquals("outside the rounded corner at $x, $y", Color.Red, group[x, y])
        }
        // The corner is round with the group radius: along its diagonal the border crosses a little under a third of
        // the radius in from the corner, and the pixel there carries the edge, not what is under the group.
        val diagonal = (radius * (1f - cos(Math.PI / 4).toFloat())).roundToInt()
        val drawn = group[diagonal, diagonal]
        assertTrue("the border on the corner's diagonal at $diagonal, $diagonal: $drawn", apart(sheet.groupEdge, drawn) < apart(Color.Red, drawn))
        // No fill: inside the border, around the rows' words, what is under the group shows.
        val divider = with(compose.density) { (node("divider").getBoundsInRoot().top - node("group").getBoundsInRoot().top).roundToPx() }
        for (y in listOf(divider / 2, divider + 6, (divider + h) / 2)) for (x in listOf(6, w / 2)) {
            assertEquals("inside the group at $x, $y", Color.Red, group[x, y])
        }
        // The hairline between the rows is still the divider, and not the group's edge.
        assertEquals(sheet.divider, group[w / 2, divider + 1])
    }

    @Test fun theSwitchIsStill51By31AndFilledAsItWas() {
        show {
            SwitchRow("Sound", true, {}, tag = "on")
            SwitchRow("Sound", false, {}, tag = "off")
        }
        for (tag in listOf("on", "off")) node("$tag-switch").assertWidthIsEqualTo(51.dp).assertHeightIsEqualTo(31.dp)
        val on = pixels("on-switch")
        val off = pixels("off-switch")
        // On, the track is the accent and the white knob is at its end; off, the selected glass and a grey knob at its start.
        assertEquals(sheet.accent, on[3, on.height / 2])
        assertEquals(Color.White, on[on.width - 20, on.height / 2])
        assertEquals(sheet.glassSelected, off[off.width - 3, off.height / 2])
        assertEquals(VeloTheme.colors.textOnRaised, off[20, off.height / 2])
    }

    @Test fun theSelectedCellKeepsItsFillAndIsRingedWithTheSelectedEdge() {
        show {
            VeloSegmented(listOf("Off", "On"), "On", { it }, Modifier.testTag("segmented"), optionTag = { "cell-$it" }) {}
        }
        val chosen = pixels("cell-On")
        val other = pixels("cell-Off")
        val mid = chosen.height / 2
        assertEquals("the ring inside the selected cell", sheet.selectedEdge, chosen[1, mid])
        assertEquals("the lighter glass inside the ring", sheet.glassSelected, chosen[8, mid])
        assertEquals("no ring on a cell that is not chosen", sheet.glass, other[1, other.height / 2])
        assertEquals("the track where the lighter glass is not", sheet.glass, other[8, other.height / 2])
    }

    @Test fun aSelectedListRowKeepsItsPillAndIsRingedWithTheSelectedEdge() {
        show {
            ListRow("Chosen", {}, Modifier.testTag("chosen"), selected = true)
            ListRow("Other", {}, Modifier.testTag("other"))
        }
        val chosen = pixels("chosen")
        val other = pixels("other")
        val mid = chosen.height / 2
        assertEquals("the ring around the selected row", sheet.selectedEdge, chosen[1, mid])
        assertEquals("the pill inside the ring", sheet.selected, chosen[8, mid])
        assertEquals("no ring on a row that is not selected", sheet.surface, other[1, other.height / 2])
        assertEquals(sheet.surface, other[8, other.height / 2])
    }
}
