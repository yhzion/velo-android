package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.KeyMacro
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.KeyCapColors
import io.github.yhzion.velo.ui.theme.KeyLiftBoost
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.VeloPalettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The hosted composition holds to the workspace's own words and sends (#809): a macro key is named
 * by its macro ([LocalMacroKeys], which the app's root provides around the workspace and
 * [KeyBarSurfaceContent] provides around the hosted bar — a legend never draws or speaks the id),
 * a tap on a key goes to the caller's [KeyBarSurfaceState.onKey], and a touch to its `onTouch`.
 * Its measure reports the bar's own height even when that is taller than the window the host lays
 * it out in, so the slot can grow as well as shrink (#809, P1-A).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyBarSurfaceContentTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun show(vararg keys: String, macros: List<KeyMacro> = emptyList()): KeyBarSurfaceState {
        val state = KeyBarSurfaceState()
        state.keys = keys.toList()
        state.macros = macros
        // The rules a JVM test can ask, and no boost: the core's own answers and the phone's
        // boost are not on the host.
        state.boost = KeyLiftBoost.None
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides FakeKeyLayoutRules(groups = BoardKeyGroups)) {
                KeyBarSurfaceContent(state)
            }
        }
        compose.waitForIdle()
        return state
    }

    @Test
    fun aMacroKeyIsNamedByItsMacroNotByItsId() {
        show("Macro.m1", "Esc", macros = listOf(KeyMacro("Macro.m1", "Deploy", "echo hi")))
        compose.onNodeWithContentDescription("Deploy").assertExists()
        compose.onNodeWithContentDescription("Macro.m1").assertDoesNotExist()
    }

    @Test
    fun aTapAndATouchGoToTheCallersOwnCallbacks() {
        val state = show("Esc")
        val touched = mutableListOf<Pair<String, KeyTouch>>()
        val sent = mutableListOf<String>()
        state.onTouch = { key, touch -> touched += key to touch }
        state.onKey = { key, _ -> sent += key }
        compose.onNodeWithTag(keyTestTag("Esc"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Esc" to KeyTouch.Down, "Esc" to KeyTouch.Up), touched)
        assertEquals(listOf("Esc"), sent)
    }

    @Test
    fun aBarTallerThanItsWindowReportsItsOwnHeight() {
        // The slot stands at the height the bar last reported, and the host lays the bar out in a
        // window of that height. A bar that grows from it — the two-row grid after a rotation from
        // landscape, a larger UI size — must still report its own taller height, or the slot can
        // never grow: the bar is measured clipped to the old height and drawn centred and cut, and
        // it and the shadow's nodes overflow the one-row slot together, 56 px above and 57 px below
        // it — the shadow's nodes sat on the caps; the hosted node's bounds in the before picture's
        // dump are clipped to the SurfaceView's visible area, and its real top is the shadow's
        // (#809, P1-A). The window here is one row's height and the bar is the two-row grid, as
        // after a rotation to the upright phone.
        val reported = mutableListOf<IntSize>()
        val state = KeyBarSurfaceState()
        state.keys = listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "/", "Tab", "Enter", "Left", "Down", "Right")
        state.grid = KeyGrid(6, listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", null, "/", "Tab", "Enter", "Left", "Down", "Right"))
        state.upright = true
        state.boost = KeyLiftBoost.None
        state.onBarSize = { reported += it }
        val rules = FakeKeyLayoutRules(groups = BoardKeyGroups, grid = true)
        val oneRow = with(compose.density) { 60.dp.roundToPx() }
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides rules) {
                // The host's window: the height the slot stood at before the bar grew.
                Box(Modifier.height(60.dp).testTag("window")) { KeyBarSurfaceContent(state) }
            }
        }
        compose.waitForIdle()
        val bar = reported.lastOrNull()
        assertTrue("the hosted bar reported its size", bar != null)
        assertTrue(
            "a two-row bar in a one-row window reports its own taller height ($bar > $oneRow px), so the slot follows it",
            bar!!.height > oneRow,
        )
    }

    @Test
    fun theHostedBarDrawsAtTheDensityTheCallerHandsIt() {
        // The activity handles a density change in place (configChanges carries density), and
        // nothing hands configuration to a SurfaceControlViewHost: the hosted window's own density
        // stays at the scale it started at while the app's window re-scales around it. The caller's
        // density is handed through the state and provided around the theme (#809, round 3's P2-A).
        // The ambient density inside the content stands in for the hosted window's stale one here:
        // with the handed density in the state, the bar's reported height must stay the handed
        // density's when the ambient goes stale, not follow it.
        val state = KeyBarSurfaceState()
        state.keys = listOf("Esc", "Ctrl", "Alt", "Backspace", "Up", "/", "Tab", "Enter", "Left", "Down", "Right")
        state.boost = KeyLiftBoost.None
        val handed = compose.density
        val stale = Density(1.5f)
        val reported = mutableListOf<IntSize>()
        state.onBarSize = { reported += it }
        val rules = FakeKeyLayoutRules(groups = BoardKeyGroups)
        var ambient by mutableStateOf(handed)
        state.density = handed
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides rules, LocalDensity provides ambient) {
                KeyBarSurfaceContent(state)
            }
        }
        compose.waitForIdle()
        val atHanded = reported.lastOrNull()?.height
        assertTrue("the hosted bar reported its size", atHanded != null)
        reported.clear()
        compose.runOnIdle { ambient = stale }
        compose.waitForIdle()
        assertTrue(
            "the bar draws at the handed density, not at the stale ambient's (its reports after the ambient changed: $reported, before: $atHanded px)",
            reported.all { it.height == atHanded },
        )
    }

    @Test
    fun theHostedBarsFocusDrawsNoRing() {
        // The hosted bar's own window may take the keyboard's first focus target when the input
        // leaves touch mode; its ring would then stand beside the window's shadow ring, so the
        // hosted caps draw none and only the shadow's is seen (#809, P2-5).
        val state = KeyBarSurfaceState()
        state.keys = listOf("Esc", "Backspace")
        state.boost = KeyLiftBoost.None
        lateinit var inputMode: androidx.compose.ui.input.InputModeManager
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides FakeKeyLayoutRules(groups = BoardKeyGroups)) {
                inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
                KeyBarSurfaceContent(state)
            }
        }
        compose.waitForIdle()
        // A hardware keyboard's Tab moves the focus: the caps take it only out of touch mode.
        compose.runOnIdle { inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
        compose.onNodeWithTag(keyTestTag("Backspace"), useUnmergedTree = true).onParent()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val image = compose.onNodeWithTag(keyTestTag("Backspace"), useUnmergedTree = true).captureToImage().toPixelMap()
        val accent = VeloPalettes.dark.chrome.accent
        val ringed = (0 until image.height).any { y -> (0 until image.width).any { x -> image[x, y] == accent } }
        assertTrue("the hosted cap draws no ring with the focus", !ringed)
    }

    @Test
    fun anArmReachesTheHostedCapsThroughTheLatchTheyReadNotThroughAnArmedSet() {
        // #837: the hosted bar is handed no armed set — the caps read [KeyBarSurfaceState.latched]
        // where each composes and draws — so a tap on a modifier recomposes that cap alone and never
        // this bar, and the armed look is still the #386 one: down in the latched blue, back up when
        // it is taken away.
        val state = show("Esc", "Ctrl", "Alt")
        var latched by mutableStateOf(emptySet<String>())
        state.latched = { k -> k in latched }
        compose.waitForIdle()
        assertFaceTop("Ctrl", KeyCapColors.modifier.faceTop, 4f)
        compose.runOnIdle { latched = setOf("Ctrl") }
        compose.waitForIdle()
        assertFaceTop("Ctrl", KeyCapColors.latched.faceTop, 9f)
        compose.runOnIdle { latched = emptySet() }
        compose.waitForIdle()
        assertFaceTop("Ctrl", KeyCapColors.modifier.faceTop, 4f)
    }

    @Test
    fun aLatchFlipReachesTheHostedCapAloneAndNeverPlacesTheBarsKeysAgain() {
        // #837, round 2: the caller hands the per-key read over the bridge, so a latch change
        // recomposes that one cap and must not re-run the bar's SubcomposeLayout. A set handed in
        // the per-key read's place was run as a mutation and still passes the looks here — the
        // measure does not read the latch, so the measure stands and the caller's recomposition is
        // what it brings back; what holds the measure still is a read of the latch inside the bar's
        // measure (also run as a mutation, caught below). laid and placed run only in the bar's
        // placement: their counts hold the flip to move no placement.
        val state = show("Esc", "Ctrl", "Alt")
        val places = CountingPlaces()
        val cells = CountingCells()
        state.places = places
        state.cells = cells
        var latched by mutableStateOf(emptySet<String>())
        state.latched = { k -> k in latched }
        compose.waitForIdle()
        assertTrue("the hosted bar placed its keys", places.laidCount > 0 && cells.placedCount > 0)
        val laid = places.laidCount
        val placed = cells.placedCount
        compose.runOnIdle { latched = setOf("Ctrl") }
        compose.waitForIdle()
        assertFaceTop("Ctrl", KeyCapColors.latched.faceTop, 9f)
        compose.runOnIdle { latched = emptySet() }
        compose.waitForIdle()
        assertFaceTop("Ctrl", KeyCapColors.modifier.faceTop, 4f)
        assertEquals("laid again on the latch's flip", laid, places.laidCount)
        assertEquals("placed again on the latch's flip", placed, cells.placedCount)
    }

    /** The colour the face of [key]'s cap shows [dpFromTop] inside it, five pixels across a little inside its left. */
    private fun faceColour(key: String, dpFromTop: Float): Color {
        val map = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true).captureToImage().toPixelMap()
        val px = compose.density.density
        val row = (Math.round(5f * px)..Math.round(5f * px) + 4).map { map[it, Math.round(dpFromTop * px)] }
        return Color(row.map { it.red }.average().toFloat(), row.map { it.green }.average().toFloat(), row.map { it.blue }.average().toFloat())
    }

    /** [colour] is what [key]'s face shows [dpFromTop] inside it, within 5 of 255 a channel. */
    private fun assertFaceTop(key: String, colour: Color, dpFromTop: Float) {
        val drawn = faceColour(key, dpFromTop)
        val apart = maxOf(abs(drawn.red - colour.red), abs(drawn.green - colour.green), abs(drawn.blue - colour.blue)) * 255f
        assertTrue("$key face at $dpFromTop dp: expected $colour, drawn $drawn", apart <= 5f)
    }
}
