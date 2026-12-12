package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.IntSize
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.effectiveLineHeight
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.taggedNodes
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Appearance › Terminal › Line height (#907): a factor on the font's own line height, kept like the font size, sent to
 * every core as the effective `fontLineHeight`, and drawn by the font size sample and its grid the same way.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class LineHeightSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun theEffectiveLineHeightIsTheFontsOwnScaledAndCappedAtTwo() {
        // The font's line height times the person's factor, as the core is sent it.
        assertEquals(1.08f, effectiveLineHeight(fontLineHeight = 1.2f, scale = 0.9f), 0.0001f)
        assertEquals(1.2f, effectiveLineHeight(fontLineHeight = 1.2f, scale = 1f), 0f)
        assertEquals(1.8f, effectiveLineHeight(fontLineHeight = 1.2f, scale = 1.5f), 0.0001f)
        // The core's Pane.setFont clamps to [1, 2]: a very tall font's factor is capped, and the slider's top can then
        // look inert, while a font shorter than 1 is lifted to the cell's least.
        assertEquals(2f, effectiveLineHeight(fontLineHeight = 1.6f, scale = 1.5f), 0f)
        assertEquals(1f, effectiveLineHeight(fontLineHeight = 0.9f, scale = 0.9f), 0f)
    }

    @Test fun theLineHeightFactorStartsAtOneAndIsKept() {
        val prefs = FakePrefs()
        assertEquals(1f, Settings(prefs).lineHeightScale, 0f)
        Settings(prefs).saveLineHeightScale(1.25f)
        assertEquals(1.25f, Settings(prefs).lineHeightScale, 0f)
        assertEquals(1.25f, prefs.getFloat("lineHeightScale", 0f), 0f)
    }

    @Test fun theRowSaysTheDefaultAndSendsTheEffectiveHeightOnEveryChange() {
        val pushed = mutableListOf<Pair<String, Any>>()
        val fake = showAppearance(pushed)
        // Opening the page sends nothing: a remote that connects is given the height with its other settings.
        assertEquals(emptyList<Pair<String, Any>>(), pushed)
        assertEquals(1f, fake.settings.lineHeightScale, 0f)
        assertEquals("1.0×", valueText())

        // The top stop: 1.5× of the font's own line height, capped as the core caps it.
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
        compose.waitForIdle()
        val taller = effectiveLineHeight(fake.rasterizer.lineHeight, 1.5f)
        assertEquals(1.5f, fake.settings.lineHeightScale, 0f)
        assertEquals("1.5×", valueText())
        assertEquals("fontLineHeight", pushed.last().first)
        assertEquals(taller, pushed.last().second as Float, 0f)
        // The factor went in: the height sent is not the font's own at 1.0×.
        assertNotEquals(effectiveLineHeight(fake.rasterizer.lineHeight, 1f), pushed.last().second as Float)
        // Written, not only in memory and pushed: a later start reads 1.5 back, which is not the default.
        assertEquals(1.5f, Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)).lineHeightScale, 0f)

        // Back to the default: the value says so and the font's own height goes again.
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        compose.waitForIdle()
        assertEquals(1f, fake.settings.lineHeightScale, 0f)
        assertEquals("1.0×", valueText())
        assertEquals(effectiveLineHeight(fake.rasterizer.lineHeight, 1f), pushed.last().second as Float, 0f)
        assertEquals(2, pushed.size)
    }

    @Test fun theSampleKeepsItsHeightAcrossTheSlidersRangeSoTheRowHoldsStill() {
        showAppearance(mutableListOf<Pair<String, Any>>())
        // The font size sample sits above the Line height row: a sample that grew with the factor would push the
        // slider down under the finger while the person drags it (#907).
        val atTheDefault = sampleHeight()
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
        compose.waitForIdle()
        assertEquals("the sample is as tall at 1.5× as at 1.0×", atTheDefault, sampleHeight())
    }

    /** The font size sample's box, measured in px as the screen lays it out. */
    private fun sampleHeight(): Int = compose.onNodeWithTag("appearance-font-sample", useUnmergedTree = true).fetchSemanticsNode().size.height

    @Test fun theSamplesGridFollowsTheFactorAsEveryCoreDoes() {
        val pushed = mutableListOf<Pair<String, Any>>()
        // A focused pane of 400 × 300 px, whose text is 20 px: its grid's rows follow the cells' height.
        val fake = showAppearance(pushed, PaneText(fontPx = 20f, paneSize = IntSize(400, 300)))
        val density = compose.density.density
        val pad = panePaddingDp(fake.settings.paneStyle) * density
        fun captionFor(scale: Float): String {
            val grid = gridFit(400, 300, 20f, effectiveLineHeight(fake.rasterizer.lineHeight, scale), pad)
            return "About ${grid.cols} columns × ${grid.rows} rows in the current pane"
        }
        assertEquals(captionFor(1f), caption())
        // The sample's own line height moves with it: the grid at 1.5× is not the grid at the font's own height.
        assertNotEquals(captionFor(1f), captionFor(1.5f))

        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
        compose.waitForIdle()
        assertEquals(captionFor(1.5f), caption())
    }

    private fun slider() = compose.onNodeWithTag("appearance-line-height-slider", useUnmergedTree = true)

    /** The row's value text, read as the fidelity captures read hidden labels ([saidElsewhere]). */
    private fun valueText(): String? =
        compose.taggedNodes().single { it.tag == "appearance-line-height-value" }.text

    private fun caption(): String? =
        compose.taggedNodes().single { it.tag == "appearance-font-grid" }.text

    /** The Appearance page open on a host that records every setting it hands to a core, with [pane] as the focused one. */
    private fun showAppearance(pushed: MutableList<Pair<String, Any>>, pane: PaneText? = null): FakeSettingsHost {
        lateinit var real: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                real = FakeSettingsHost(context)
                object : SettingsHost by real {
                    override fun pushSetting(key: String, value: Any) { pushed += key to value }
                    override fun focusedPaneText(): PaneText? = pane
                }
            }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Appearance))
                    }
                }
            }
        }
        compose.waitForIdle()
        return real
    }
}
