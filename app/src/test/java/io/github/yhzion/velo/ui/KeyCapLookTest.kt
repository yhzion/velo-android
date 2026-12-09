package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.KeyCapColors
import io.github.yhzion.velo.ui.theme.KeyCapGrain
import io.github.yhzion.velo.ui.theme.KeyCapTone
import io.github.yhzion.velo.ui.theme.KeyReleaseEasing
import io.github.yhzion.velo.ui.theme.KeyReleaseMillis
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.ShownTap
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.keyCapBody
import io.github.yhzion.velo.ui.theme.mediumAt
import io.github.yhzion.velo.ui.theme.of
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

/**
 * The Velo keycaps drawn (Caps and Legends boards, #381): every legend inside its face on the narrowest cap, at the
 * Medium and the Large size and with Android's text set larger; each group's colours; the face's place at rest, held
 * and armed; a release that comes back within its time; and a press that turns into a scroll, which sends no key.
 */
@RunWith(RobolectricTestRunner::class)
// Native graphics: the legends measure and the caps are drawn as on a phone.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h1088dp-420dpi")
class KeyCapLookTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val sent = mutableListOf<Pair<String, Boolean>>()
    private val touches = mutableListOf<Pair<String, KeyTouch>>()

    private data class Shown(
        val keys: List<String>, val width: Dp, val armed: Set<String>, val upright: Boolean, val size: UiSize, val fontScale: Float, val enabled: Boolean,
    )

    private var shown by mutableStateOf<Shown?>(null)
    private var composed = false

    /** Draws the bar anew: a test sets its content once, so each call replaces what the one content shows. */
    private fun show(
        keys: List<String>, width: Dp, armed: Set<String> = emptySet(), upright: Boolean = false, size: UiSize = UiSize.Medium,
        fontScale: Float = 1f, enabled: Boolean = true,
    ) {
        shown = Shown(keys, width, armed, upright, size, fontScale, enabled)
        if (!composed) compose.setContent {
            val now = shown ?: return@setContent
            key(now) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, now.fontScale)) {
                    WithBoardKeyRules {
                        VeloTheme(now.size) {
                            KeyBar(now.keys, now.armed, Modifier.width(now.width), enabled = now.enabled, upright = now.upright,
                                onTouch = { key, touch -> touches += key to touch }) { key, repeat -> sent += key to repeat }
                        }
                    }
                }
            }
        }
        composed = true
        compose.waitForIdle()
    }

    private fun cap(key: String) = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true)
    private fun key(name: String) = cap(name).onParent()
    private fun legend(key: String) =
        compose.onNode((hasTestTag(KeyIconTag) or hasTestTag(KeyWordTag)) and hasAnyAncestor(hasTestTag(keyTestTag(key))), useUnmergedTree = true)
    private fun pixels(key: String) = cap(key).captureToImage().toPixelMap()
    private fun px(dp: Float) = Math.round(dp * compose.density.density)

    /** How far apart two colours are: the largest difference of a channel, of 255. */
    private fun apart(a: Color, b: Color) = (maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) * 255f)

    private fun assertNear(what: String, expected: Color, actual: Color, within: Float) =
        assertTrue("$what: expected $expected, drawn $actual", apart(expected, actual) <= within)

    // The face is the cap less 2 at its sides, 1 at its top and 4 at its bottom; held or armed, 3 and 1 (Caps board).

    @Test fun everyLegendStaysThreeInsideTheFaceOnTheNarrowestCap() {
        for (size in UiSize.entries) for (fontScale in listOf(1f, 1.3f)) {
            // A bar far too narrow for its keys scrolls with every cap at the least width its legends allow.
            show(Settings.ALL_KEYS, 200.dp, size = size, fontScale = fontScale)
            val least = veloSizes(size).key.value
            val unit = mediumAt(size, 1.dp).value
            var narrowest = Float.MAX_VALUE
            for (name in Settings.ALL_KEYS) {
                key(name).performScrollTo()
                compose.waitForIdle()
                val cap = cap(name).getBoundsInRoot()
                val ink = legend(name).getBoundsInRoot()
                val what = "$name at $size, text x$fontScale: legend $ink in cap $cap"
                val face = DpRect(cap.left + (2 * unit).dp, cap.top + (1 * unit).dp, cap.right - (2 * unit).dp, cap.bottom - (4 * unit).dp)
                // A hundredth for the rounding of a pixel to dp.
                assertTrue(what, (ink.left - face.left).value >= 3f - 0.01f)
                assertTrue(what, (face.right - ink.right).value >= 3f - 0.01f)
                assertTrue(what, (ink.top - face.top).value >= 3f - 0.01f)
                assertTrue(what, (face.bottom - ink.bottom).value >= 3f - 0.01f)
                narrowest = minOf(narrowest, (cap.right - cap.left).value)
            }
            // At the plain text size the caps are the least a cap may be, 36 at Medium; larger text may widen them.
            assertTrue("$size x$fontScale: $narrowest", narrowest >= least - 0.5f)
            // At Small a word keeps its 11 sp and its room, a little over the least cap.
            if (fontScale == 1f && size != UiSize.Small) assertEquals("$size", least, narrowest, 0.5f)
        }
    }

    @Test fun aWordLegendIsElevenWithItsLettersApartAndAnIconIsEighteen() {
        show(listOf("Esc", "Ctrl", "Alt", "Home", "End"), 400.dp)
        for (word in listOf("Esc", "Ctrl", "Alt")) {
            val box = legend(word).getBoundsInRoot()
            // Three letters of 0.6 em each, 0.02 em apart, at 11: 20.46 wide, where letters set solid are 19.8; on the face's line of 14.
            assertEquals(word, 20.46f, (box.right - box.left).value, 0.3f)
            assertEquals(word, 14f, (box.bottom - box.top).value, 0.6f)
        }
        for (icon in listOf("Home", "End")) {
            val box = legend(icon).getBoundsInRoot()
            assertEquals(icon, 18f, (box.right - box.left).value, 0.3f)
            assertEquals(icon, 18f, (box.bottom - box.top).value, 0.3f)
        }
    }

    @Test fun aWordIsDrawnWithJetBrainsMonoSemiBoldItself() {
        // The legend beside the same word set from the SemiBold file and from the Regular one: a monospace's width
        // does not tell its weight, so the ink is compared.
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val assets = LocalContext.current.assets
                fun face(file: String) = FontFamily(Typeface(android.graphics.Typeface.createFromAsset(assets, file)))
                Column(Modifier.background(Color.Black)) {
                    KeyLegend("Esc", Color.White)
                    Text("ESC", Modifier.testTag("semibold"), style = VeloTheme.type.key.copy(fontFamily = face("fonts/JetBrainsMono-SemiBold.ttf")), color = Color.White, maxLines = 1)
                    Text("ESC", Modifier.testTag("regular"), style = VeloTheme.type.key.copy(fontFamily = face("fonts/JetBrainsMono-Regular.ttf")), color = Color.White, maxLines = 1)
                    Text("ESC", Modifier.testTag("default"), style = VeloTheme.type.key, color = Color.White, maxLines = 1)
                }
            }
        }
        compose.waitForIdle()
        fun drawn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        fun ink(map: PixelMap) = (0 until map.height).sumOf { y -> (0 until map.width).sumOf { x -> map[x, y].red.toDouble() } }
        val legend = drawn(KeyWordTag)
        val semiBold = drawn("semibold")
        assertEquals(semiBold.width, legend.width)
        assertEquals(semiBold.height, legend.height)
        val differing = (0 until legend.height).sumOf { y -> (0 until legend.width).count { x -> apart(legend[x, y], semiBold[x, y]) > 2f } }
        assertEquals("pixels that differ from the SemiBold file's", 0, differing)
        // Heavier than the Regular face, and not the device's default face.
        assertTrue("${ink(legend)} against ${ink(drawn("regular"))}", ink(legend) > ink(drawn("regular")) * 1.08)
        assertTrue(drawn("default").let { it.width != legend.width || ink(it) != ink(legend) })
    }

    /** The tone the Caps board's table gives [key] ([BoardKeyGroups], which the test's key layout rules answer). */
    private fun toneOf(key: String, armed: Boolean = false) =
        if (armed) KeyCapColors.latched else KeyCapColors.of(BoardKeyGroups[key] ?: KeyCapGroup.Base)

    /**
     * Whether the face in [map] has ink of [colour]: a legend's colour is far from every colour of the face under it.
     * The cap's corners are left out, where the dark ring around the skirt shows.
     */
    private fun inked(map: PixelMap, colour: Color) =
        (px(8f) until map.height - px(8f)).any { y -> (px(4f) until map.width - px(4f)).any { x -> apart(map[x, y], colour) <= 24f } }

    /** Five pixels side by side, a little inside the face's left: the grain moves one pixel a few steps of 255 either way. */
    private fun face(map: PixelMap, y: Int): Color {
        val row = (px(5f)..px(5f) + 4).map { map[it, y] }
        return Color(row.map { it.red }.average().toFloat(), row.map { it.green }.average().toFloat(), row.map { it.blue }.average().toFloat())
    }

    /**
     * The colours a cap of [tone] shows: its face under its top and over its bottom, its skirt at the cap's foot, and its
     * legend's ink. A face that is [down] is read lower, under the shadow of the skirt's rim.
     */
    private fun assertDrawnIn(name: String, tone: KeyCapTone, down: Boolean = false) {
        val map = pixels(name)
        assertNear("$name face top", tone.faceTop, face(map, px(if (down) 9f else 4f)), 5f)
        assertNear("$name face bottom", tone.faceBottom, face(map, map.height - px(6f)), 5f)
        assertNear("$name skirt", tone.skirtBottom, map[map.width / 2, map.height - 2], 4f)
        assertTrue("$name legend ${tone.legend}", inked(map, tone.legend))
    }

    @Test fun eachGroupIsDrawnInItsOwnColours() {
        val keys = listOf("Esc", "Tab", "/", "Space", "Backspace", "Ctrl", "Alt", "Shift", "Up", "Home", "End", "PgDn")
        show(keys, 800.dp)
        for (name in keys) assertDrawnIn(name, toneOf(name))
        // Four tones and no more.
        assertEquals(4, keys.map { toneOf(it) }.toSet().size)
    }

    @Test fun anArmedModifierIsTheLatchedBlue() {
        show(listOf("Esc", "Ctrl", "Alt"), 400.dp, armed = setOf("Ctrl"))
        assertDrawnIn("Ctrl", KeyCapColors.latched, down = true)
        assertDrawnIn("Alt", KeyCapColors.modifier)
    }

    /** [top] at [alpha] over [under], channel by channel, as the screen blends a layer (Compose's own lerp goes through another colour space). */
    private fun over(under: Color, top: Color, alpha: Float) =
        Color(under.red + (top.red - under.red) * alpha, under.green + (top.green - under.green) * alpha, under.blue + (top.blue - under.blue) * alpha)

    private fun luminance(c: Color) = c.luminance()
    private fun contrast(a: Color, b: Color) = (maxOf(luminance(a), luminance(b)) + 0.05f) / (minOf(luminance(a), luminance(b)) + 0.05f)

    @Test fun aPausedBarShowsEveryCapWholeAtTwoFifthsAndTakesNoTap() {
        // One key of each group, and an armed modifier, which a paused bar does not light.
        val keys = listOf("Esc", "Tab", "Ctrl", "Alt", "Up")
        show(keys, 500.dp)
        val live = keys.associateWith { pixels(it) }
        show(keys, 500.dp, armed = setOf("Ctrl"), enabled = false)
        val strip = KeyCapColors.strip
        assertEquals(0.4f, KeyCapColors.pausedAlpha, 0f)
        for (name in keys) {
            // Against the same cap drawn live and not armed: every pixel is that cap at two fifths over the strip, its skirt,
            // its face, its grain and its legend alike, so no legend is nearer its face than it was.
            val whole = live.getValue(name)
            val paused = pixels(name)
            assertEquals(whole.width, paused.width)
            var worst = 0f
            var where = ""
            for (y in 0 until paused.height step 3) for (x in 0 until paused.width step 3) {
                val through = over(strip, whole[x, y], KeyCapColors.pausedAlpha)
                if (apart(through, paused[x, y]) > worst) {
                    worst = apart(through, paused[x, y])
                    where = "at $x,$y of ${paused.width}x${paused.height}: live ${whole[x, y]}, paused ${paused[x, y]}, expected $through"
                }
            }
            assertTrue("$name: $worst of 255 from the cap at two fifths, $where", worst <= 4f)
            // The legend where the live cap's ink is farthest from its face, and the face beside the cap's left.
            val tone = toneOf(name)
            val face = face(paused, paused.height / 2)
            var ink = face
            for (y in px(8f) until paused.height - px(8f)) for (x in px(4f) until paused.width - px(4f)) {
                if (apart(paused[x, y], face) > apart(ink, face)) ink = paused[x, y]
            }
            assertTrue("$name legend on its face: ${contrast(ink, face)}", contrast(ink, face) >= 1.7f)
            // Lighter or darker than its face, as on the live cap.
            assertEquals(name, luminance(tone.legend) > luminance(tone.faceTop), luminance(ink) > luminance(face))
        }
        // Without the fade, the modifiers' legends were 1.06 to 1 on their faces in the grey every paused legend had.
        assertTrue(contrast(VeloTheme.colors.chrome.disabled, KeyCapColors.modifier.faceTop) < 1.1f)
        key("Esc").performClick()
        key("Tab").performTouchInput { down(center); up() }
        compose.waitForIdle()
        assertTrue("$sent", sent.isEmpty() && touches.isEmpty())
    }

    /**
     * Where the face of [name]'s cap begins and ends, in dp from the cap's top and from its bottom: read down the cap a
     * little inside the face's side, as the first and the last pixel that is not the skirt's. The top of a face that is
     * down lies under the shadow of the skirt's rim, which on a dark cap is the skirt's own colour: there, read the bottom.
     */
    private fun faceInsets(name: String, tone: KeyCapTone): Pair<Float, Float> {
        val map = pixels(name)
        val last = map.height - 1
        // A dozen pixels side by side: the grain moves one of them several steps of 255 either way.
        fun across(y: Int): Color {
            val row = (px(8f) until px(8f) + 12).map { map[it, y] }
            return Color(row.map { it.red }.average().toFloat(), row.map { it.green }.average().toFloat(), row.map { it.blue }.average().toFloat())
        }
        fun isSkirt(y: Int) = apart(across(y), over(tone.skirtTop, tone.skirtBottom, y / last.toFloat())) <= 2f
        val density = compose.density.density
        return (0..last).first { !isSkirt(it) } / density to (last - (last downTo 0).first { !isSkirt(it) }) / density
    }

    @Test fun theFaceStandsOneFromTheTopAndFourFromTheBottomAndAnArmedOneThreeAndOne() {
        show(listOf("Esc", "Ctrl", "Alt", "Tab", "Up"), 500.dp, armed = setOf("Ctrl"))
        for (name in listOf("Esc", "Alt", "Tab", "Up")) {
            val (top, bottom) = faceInsets(name, toneOf(name))
            assertEquals("$name top", 1f, top, 0.4f)
            assertEquals("$name bottom", 4f, bottom, 0.4f)
        }
        val (top, bottom) = faceInsets("Ctrl", KeyCapColors.latched)
        assertEquals(3f, top, 0.4f)
        assertEquals(1f, bottom, 0.4f)
        // The legend stands in the middle of its face: 1.5 over the cap's middle at rest, 1 under it on the armed cap.
        fun middle(b: DpRect) = (b.top.value + b.bottom.value) / 2f
        assertEquals(-1.5f, middle(legend("Alt").getBoundsInRoot()) - middle(cap("Alt").getBoundsInRoot()), 0.5f)
        assertEquals(1f, middle(legend("Ctrl").getBoundsInRoot()) - middle(cap("Ctrl").getBoundsInRoot()), 0.5f)
    }

    @Test fun aFingerLowersTheFaceInTheNextFrameAndItsReleaseBringsItBackAndSendsTheKey() {
        show(listOf("Esc", "Tab", "Home"), 400.dp)
        val tone = KeyCapColors.navigation
        compose.mainClock.autoAdvance = false
        key("Home").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        val (top, bottom) = faceInsets("Home", tone)
        assertEquals(3f, top, 0.4f)
        assertEquals(1f, bottom, 0.4f)
        // A held face is its bottom colour throughout: one step darker at its top.
        assertNear("held face", tone.faceBottom, face(pixels("Home"), px(9f)), 4f)
        // The other caps stay up, and nothing is sent while the finger is down.
        assertEquals(1f, faceInsets("Esc", KeyCapColors.escape).first, 0.4f)
        assertTrue("$sent", sent.isEmpty())
        assertEquals(listOf("Home" to KeyTouch.Down), touches)

        key("Home").performTouchInput { up() }
        assertEquals(listOf("Home" to false), sent)
        assertEquals(listOf("Home" to KeyTouch.Down, "Home" to KeyTouch.Up), touches)
        // On its way up in the first frame after the finger left, its 90 ms counted from that moment, and still up after.
        compose.mainClock.advanceTimeByFrame()
        assertTrue("${faceInsets("Home", tone)}", faceInsets("Home", tone).second > 2f)
        compose.mainClock.advanceTimeBy(KeyReleaseMillis.toLong())
        assertEquals(1f, faceInsets("Home", tone).first, 0.4f)
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1f, faceInsets("Home", tone).first, 0.4f)
        assertEquals(4f, faceInsets("Home", tone).second, 0.4f)
    }

    @Test fun aReleasedFacePassesItsRestByLessThanAThirdOfADp() {
        assertEquals(90, KeyReleaseMillis)
        val risen = (0..1000).map { KeyReleaseEasing.transform(it / 1000f) }
        assertEquals(0f, risen.first(), 0.001f)
        assertEquals(1f, risen.last(), 0.001f)
        // The top travels 2 and the bottom 3 at Medium, and as much more at Large: the most a face passes its rest by, in dp.
        val over = risen.max() - 1f
        assertTrue("$over", over > 0f && over * 3f * UiSize.Large.factor / UiSize.Medium.factor <= 0.3f)
        // It rises all the way first, without going back down.
        val peak = risen.indexOf(risen.max())
        for (i in 1..peak) assertTrue(risen[i] >= risen[i - 1])
    }

    @Test fun aModifierThatLatchesStaysDownAndRisesWhenItIsTakenBack() {
        // Held as the workspace holds them ([BarModifiers]), with rules that arm and let go as a single tap does.
        val modifiers = BarModifiers(FakeModifierLockRules(), { 0L }, 300)
        compose.setContent {
            WithBoardKeyRules {
                VeloTheme(UiSize.Medium) {
                    KeyBar(listOf("Ctrl", "Tab"), modifiers.latched, Modifier.width(300.dp), upright = false) { key, _ -> if (key in StickyKeys) modifiers.state = modifiers.tapped(key) }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        key("Ctrl").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, faceInsets("Ctrl", KeyCapColors.modifier).second, 0.4f)
        key("Ctrl").performTouchInput { up() }
        assertEquals(setOf("Ctrl"), modifiers.latched)
        // Latched at the finger's leaving: the face never comes up, frame after frame. Its legend stands 1 under the cap's middle while it is down.
        fun middle(b: DpRect) = (b.top.value + b.bottom.value) / 2f
        repeat(8) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("frame $it", 1f, middle(legend("Ctrl").getBoundsInRoot()) - middle(cap("Ctrl").getBoundsInRoot()), 0.2f)
        }
        val (top, bottom) = faceInsets("Ctrl", KeyCapColors.latched)
        assertEquals(3f, top, 0.4f)
        assertEquals(1f, bottom, 0.4f)
        key("Ctrl").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        key("Ctrl").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 32L)
        assertTrue(modifiers.latched.isEmpty())
        assertEquals(1f, faceInsets("Ctrl", KeyCapColors.modifier).first, 0.4f)
        assertEquals(4f, faceInsets("Ctrl", KeyCapColors.modifier).second, 0.4f)
    }

    @Test fun aModifierLetGoIsOnItsWayUpInTheFirstFrameAfterTheFingerLeaves() {
        // #386: a modifier's release is seen in the frame it is felt and heard in, as any key's: its way up starts from
        // the finger's leaving, not from the composition that sees it let go a frame later.
        val modifiers = BarModifiers(FakeModifierLockRules(), { 0L }, 300).apply { state = modifierState(armed = setOf("Ctrl")) }
        compose.setContent {
            WithBoardKeyRules {
                VeloTheme(UiSize.Medium) {
                    KeyBar(listOf("Ctrl", "Tab"), modifiers.latched, Modifier.width(300.dp), upright = false) { key, _ -> if (key in StickyKeys) modifiers.state = modifiers.tapped(key) }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        key("Ctrl").performTouchInput { down(center) }
        // Held for two frames: the press is composed and what it set going has run before the finger leaves, as on a
        // phone (the test clock composes a press only at the frame after the one that drew it).
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, faceInsets("Ctrl", KeyCapColors.latched).second, 0.4f)
        compose.mainClock.advanceTimeByFrame()
        key("Ctrl").performTouchInput { up() }
        assertTrue(modifiers.latched.isEmpty())
        compose.mainClock.advanceTimeByFrame()
        assertTrue("${faceInsets("Ctrl", KeyCapColors.modifier)}", faceInsets("Ctrl", KeyCapColors.modifier).second > 2f)
    }

    @Test fun aLatchTheCapsReadOnTheirOwnArmsTheCapAloneAndNotThroughTheBarsArmedSet() {
        // The surface bar's shape (#837): the bar is handed no armed set — each cap takes the latch from the per-key
        // state where it composes and draws — so a tap on a modifier recomposes that cap alone, and the drawn look is
        // still the #386 one: armed down in the latched blue, back up when it is taken away. A set read once for the
        // bar would draw these same looks — the set's own recomposition carries them — but it re-runs the bar's
        // measure and layout, which the placement counts below hold to not happen.
        val latched = mutableStateOf(emptySet<String>())
        val places = CountingPlaces()
        val cells = CountingCells()
        compose.setContent {
            WithBoardKeyRules {
                VeloTheme(UiSize.Medium) {
                    KeyBar(listOf("Esc", "Ctrl", "Alt"), emptySet(), Modifier.width(400.dp), upright = false,
                        places = places, cellRects = cells, latched = { k -> k in latched.value }) { _, _ -> }
                }
            }
        }
        compose.waitForIdle()
        assertTrue("the bar placed its keys", places.laidCount > 0 && cells.placedCount > 0)
        val laid = places.laidCount
        val placed = cells.placedCount
        assertDrawnIn("Ctrl", toneOf("Ctrl"))
        assertDrawnIn("Alt", toneOf("Alt"))
        latched.value = setOf("Ctrl")
        compose.waitForIdle()
        assertDrawnIn("Ctrl", KeyCapColors.latched, down = true)
        // The cap beside it is where it was, and the bar placed nothing again: laid and placed run only in the
        // bar's SubcomposeLayout placement, so the counts say the flip recomposed the one cap, not the bar.
        assertDrawnIn("Alt", toneOf("Alt"))
        assertEquals(laid, places.laidCount)
        assertEquals(placed, cells.placedCount)
        latched.value = emptySet()
        compose.waitForIdle()
        assertDrawnIn("Ctrl", toneOf("Ctrl"))
        assertEquals(laid, places.laidCount)
        assertEquals(placed, cells.placedCount)
    }

    /** A bar of Esc, Tab and Home whose Tab shows [tap] (#402). */
    private fun showTapOnTab(tap: ShownTap) {
        compose.setContent {
            WithBoardKeyRules {
                VeloTheme(UiSize.Medium) {
                    KeyBar(listOf("Esc", "Tab", "Home"), emptySet(), Modifier.width(400.dp), upright = false,
                        onTouch = { key, touch -> touches += key to touch }, taps = mapOf("Tab" to tap)) { key, repeat -> sent += key to repeat }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Where the bottom of a face stands that has been on its way up for [millis]: 1 held, 4 at rest. */
    private fun bottomAfter(millis: Float) = 1f + 3f * KeyReleaseEasing.transform(millis / KeyReleaseMillis)

    @Test fun aTapShownWithNoFingerIsOnItsWayUpInTheFirstFrameAfterItEndsCountedFromThatMoment() {
        val tap = ShownTap()
        showTapOnTab(tap)
        val tone = KeyCapColors.base
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { tap.down() }
        compose.mainClock.advanceTimeByFrame()
        // Down in the next frame, as under a finger: the face in its bottom colour, 3 from the top and 1 from the bottom.
        assertEquals(3f, faceInsets("Tab", tone).first, 0.4f)
        assertEquals(1f, faceInsets("Tab", tone).second, 0.4f)
        assertNear("held face", tone.faceBottom, face(pixels("Tab"), px(9f)), 4f)
        assertEquals(1f, faceInsets("Esc", KeyCapColors.escape).first, 0.4f)
        // It stays down, frame after frame, until it is let go.
        repeat(6) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1f, faceInsets("Tab", tone).second, 0.4f)

        // Let go: the first frame that follows draws the face on its way already, its 90 ms counted from that moment,
        // as it draws a finger's leaving (not a frame or two later, after a composition has seen the tap end).
        compose.runOnUiThread { tap.up(compose.mainClock.currentTime) }
        assertFalse(tap.held)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(bottomAfter(16f), faceInsets("Tab", tone).second, 0.4f)
        assertTrue("${faceInsets("Tab", tone)}", faceInsets("Tab", tone).second > 2f)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(bottomAfter(32f), faceInsets("Tab", tone).second, 0.4f)
        // Up when its time has passed since that moment, and still up after.
        compose.mainClock.advanceTimeBy(KeyReleaseMillis - 32L + 16L)
        assertEquals(1f, faceInsets("Tab", tone).first, 0.4f)
        assertEquals(4f, faceInsets("Tab", tone).second, 0.4f)
        compose.mainClock.advanceTimeBy(500)
        assertEquals(4f, faceInsets("Tab", tone).second, 0.4f)
        // A tap the screen shows is no touch and sends nothing.
        assertTrue("$sent $touches", sent.isEmpty() && touches.isEmpty())
        compose.mainClock.autoAdvance = true
    }

    @Test fun aTapsWayUpIsCountedFromTheMomentItSaysItEndedAndFromTheFirstFrameWhenItSaysNone() {
        val tap = ShownTap()
        showTapOnTab(tap)
        val tone = KeyCapColors.base
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { tap.down() }
        compose.mainClock.advanceTimeByFrame()
        // Told 10 ms after it ended: the first frame draws the face 26 ms on its way, not 16.
        compose.runOnUiThread { tap.up(compose.mainClock.currentTime - 10) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(bottomAfter(26f), faceInsets("Tab", tone).second, 0.3f)
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 16L)
        assertEquals(4f, faceInsets("Tab", tone).second, 0.4f)

        compose.runOnUiThread { tap.down() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, faceInsets("Tab", tone).second, 0.4f)
        compose.runOnUiThread { tap.up() }
        // Without the moment, the way up is counted from the first frame: one frame later than a tap that says when.
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, faceInsets("Tab", tone).second, 0.4f)
        compose.mainClock.advanceTimeByFrame()
        assertEquals(bottomAfter(16f), faceInsets("Tab", tone).second, 0.4f)
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 16L)
        assertEquals(4f, faceInsets("Tab", tone).second, 0.4f)
        compose.mainClock.autoAdvance = true
    }

    @Test fun aFingerThatTakesAKeyShowingATapHoldsItsFaceUntilTheFingerLeaves() {
        val tap = ShownTap()
        showTapOnTab(tap)
        val tone = KeyCapColors.base
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { tap.down() }
        compose.mainClock.advanceTimeByFrame()
        key("Tab").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        // The tap ends under the finger: the face stays down, and does not start a way up the finger's leaving would miss.
        compose.runOnUiThread { tap.up(compose.mainClock.currentTime) }
        assertFalse(tap.held)
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 64L)
        assertEquals(3f, faceInsets("Tab", tone).first, 0.4f)
        assertEquals(1f, faceInsets("Tab", tone).second, 0.4f)
        key("Tab").performTouchInput { up() }
        // The finger's leaving lifts it, on its way in the first frame and not up at once.
        compose.mainClock.advanceTimeByFrame()
        assertEquals(bottomAfter(16f), faceInsets("Tab", tone).second, 0.4f)
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 16L)
        assertEquals(4f, faceInsets("Tab", tone).second, 0.4f)
        assertEquals(listOf("Tab" to false), sent)
        // A tap that ends twice, or with nothing shown, does nothing.
        compose.runOnUiThread { tap.up(compose.mainClock.currentTime) }
        compose.mainClock.advanceTimeBy(64)
        assertEquals(4f, faceInsets("Tab", tone).second, 0.4f)
        compose.mainClock.autoAdvance = true
    }

    @Test fun aPressThatTurnsIntoAScrollLiftsTheFaceAndSendsNoKey() {
        // Twelve caps of 36 in 200: the bar scrolls sideways.
        val keys = listOf("Esc", "Tab", "Enter", "Ctrl", "Alt", "Shift", "Left", "Down", "Up", "Right", "Space", "Backspace")
        show(keys, 200.dp)
        val before = cap("Enter").getBoundsInRoot().left
        compose.mainClock.autoAdvance = false
        key("Enter").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        // The press answers at once, also on a bar that scrolls.
        assertEquals(1f, faceInsets("Enter", KeyCapColors.base).second, 0.4f)
        key("Enter").performTouchInput {
            repeat(6) { moveBy(Offset(-viewConfiguration.touchSlop, 0f)) }
        }
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 32L)
        // The bar moved under the finger, and the face is back up while the finger is still down.
        assertTrue(cap("Enter").getBoundsInRoot().left < before)
        assertEquals(4f, faceInsets("Enter", KeyCapColors.base).second, 0.4f)
        key("Enter").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("$sent", sent.isEmpty())
        assertEquals(listOf("Enter" to KeyTouch.Down, "Enter" to KeyTouch.Cancel), touches)
    }

    @Test fun aHeldRepeatKeyThatBecomesAScrollStopsRepeating() {
        // Twelve caps in 200: the bar scrolls, and Backspace, which repeats, is in sight before and after.
        val keys = listOf("Esc", "Enter", "Ctrl", "Backspace", "Alt", "Shift", "Left", "Down", "Up", "Right", "Space", "Tab")
        show(keys, 200.dp)
        compose.mainClock.autoAdvance = false
        key("Backspace").performTouchInput { down(center) }
        // Held past the long press: the key is sent, then repeated.
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("Backspace" to false, sent.firstOrNull())
        assertTrue("$sent", sent.size > 2 && sent.drop(1).all { it == ("Backspace" to true) })
        val before = sent.size
        key("Backspace").performTouchInput { repeat(6) { moveBy(Offset(-viewConfiguration.touchSlop, 0f)) } }
        compose.mainClock.advanceTimeBy(1_000)
        // The scroll ended the hold: nothing more is sent, and the face is back up under the finger.
        assertEquals("$sent", before, sent.size)
        assertEquals(4f, faceInsets("Backspace", KeyCapColors.base).second, 0.4f)
        key("Backspace").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("$sent", before, sent.size)
        assertEquals(listOf("Backspace" to KeyTouch.Down, "Backspace" to KeyTouch.Cancel), touches)
    }

    @Test fun aTouchThatIsTakenAwayLiftsTheFaceAndSendsNoKey() {
        show(listOf("Esc", "Tab", "Home"), 400.dp)
        compose.mainClock.autoAdvance = false
        key("Tab").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, faceInsets("Tab", KeyCapColors.base).second, 0.4f)
        key("Tab").performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 32L)
        assertEquals(4f, faceInsets("Tab", KeyCapColors.base).second, 0.4f)
        assertTrue("$sent", sent.isEmpty())
        assertEquals(listOf("Tab" to KeyTouch.Down, "Tab" to KeyTouch.Cancel), touches)
    }

    @Test fun aBarPausedUnderAFingerLiftsTheFaceAndSendsNoKey() {
        var enabled by mutableStateOf(true)
        compose.setContent {
            WithBoardKeyRules {
                VeloTheme(UiSize.Medium) {
                    KeyBar(listOf("Esc", "Tab", "Home"), emptySet(), Modifier.width(400.dp), enabled = enabled, upright = false,
                        onTouch = { key, touch -> touches += key to touch }) { key, repeat -> sent += key to repeat }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        key("Tab").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, faceInsets("Tab", KeyCapColors.base).second, 0.4f)
        // The panes' input is paused while the finger is down: the face comes back up, its legend 1.5 over the cap's middle again.
        enabled = false
        compose.mainClock.advanceTimeBy(KeyReleaseMillis + 48L)
        fun middle(b: DpRect) = (b.top.value + b.bottom.value) / 2f
        assertEquals(-1.5f, middle(legend("Tab").getBoundsInRoot()) - middle(cap("Tab").getBoundsInRoot()), 0.2f)
        key("Tab").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("$sent", sent.isEmpty())
        assertEquals(listOf("Tab" to KeyTouch.Down, "Tab" to KeyTouch.Cancel), touches)
    }

    @Test fun aScreenReadersClickSendsTheKeyWithoutATouch() {
        show(listOf("Esc", "Tab"), 300.dp)
        key("Esc").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Esc" to false), sent)
    }

    @Test fun theStripIsNearBlackWithAHairlineAroundIt() {
        show(listOf("Esc", "Tab"), 300.dp)
        val map = compose.onNodeWithTag("key-bar").captureToImage().toPixelMap()
        // The hairline at the middle of the left edge, and the fill between the strip's edge and the first cap, under the top's shadow.
        assertNear("hairline", KeyCapColors.stripEdge, map[1, map.height / 2], 3f)
        assertNear("fill", KeyCapColors.strip, map[px(3.5f), map.height / 2], 3f)
    }

    @Test fun theGrainIsTheCanvasTileWithACellOfHalfADp() {
        val tile = KeyCapGrain.tile
        assertEquals(KeyCapGrain.Tile, tile.width)
        assertEquals(KeyCapGrain.Tile, tile.height)
        assertEquals(96, KeyCapGrain.Tile)
        // The boards lay the tile over 48: half a dp a cell, whatever the screen's pixels.
        assertEquals(0.5f, KeyCapGrain.Cell.value, 0f)
        assertEquals(48f * 2.625f, KeyCapGrain.span(2.625f), 0.001f)
        assertEquals(48f * 4f, KeyCapGrain.span(4f), 0.001f)
        assertEquals(0.07f, KeyCapGrain.Strength, 0f)
        val grey = IntArray(tile.width * tile.height).also { tile.getPixels(it, 0, tile.width, 0, 0, tile.width, tile.height) }
        // Opaque greys, middle grey on the whole, so the overlay leaves a face's colour as it is.
        for (pixel in grey) {
            assertEquals(0xFF, pixel ushr 24)
            assertEquals(pixel and 0xFF, (pixel shr 8) and 0xFF)
            assertEquals(pixel and 0xFF, (pixel shr 16) and 0xFF)
        }
        assertEquals(127.5, grey.map { it and 0xFF }.average(), 6.0)
        // It joins itself: a cell is as near its neighbour across the tile's edge as inside it.
        fun step(a: Int, b: Int) = abs((grey[a] and 0xFF) - (grey[b] and 0xFF)).toDouble()
        val w = tile.width
        val inside = (0 until w).flatMap { y -> (0 until w - 1).map { x -> step(y * w + x, y * w + x + 1) } }.average()
        val acrossEdge = (0 until w).map { y -> step(y * w + w - 1, y * w) }.average()
        assertEquals(inside, acrossEdge, inside * 0.35)
    }

    @Test fun aFaceShowsTheGrainAsATextureAndKeepsItsColour() {
        show(listOf("Esc", "Alt", "Up"), 500.dp)
        for (name in listOf("Esc", "Alt", "Up")) {
            val map = pixels(name)
            val tone = toneOf(name)
            // A row across the middle of the face, clear of the legend's line: it varies a little, around the face's own colour.
            val y = px(8f)
            val row = (px(5f) until map.width - px(5f)).map { map[it, y] }
            // The channel the grain moves most: the overlay moves a channel near its middle more than one near its end.
            val spread = listOf<(Color) -> Float>({ it.red }, { it.green }, { it.blue }).maxOf { channel ->
                val values = row.map { channel(it) * 255.0 }
                val mean = values.average()
                Math.sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
            }
            assertTrue("$name grain $spread", spread > 0.3 && spread < 6.0)
            assertNear("$name face", over(tone.faceTop, tone.faceBottom, 0.15f), Color(row.map { it.red }.average().toFloat(), row.map { it.green }.average().toFloat(), row.map { it.blue }.average().toFloat()), 4f)
        }
    }

    // A cap at rest, and one latched down, is drawn from an image made once: the image shows what the primitives draw, where they draw it.

    @Test fun aCapAtRestAndOneLatchedAreDrawnAsTheirPrimitivesDrawThem() {
        val tone = KeyCapColors.of(KeyCapGroup.Base)
        var depth by mutableStateOf(0f)
        var darken by mutableStateOf(0f)
        compose.setContent {
            val unit = with(LocalDensity.current) { VeloTheme.medium(1.dp).toPx() }
            VeloTheme(UiSize.Medium) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    // Room around each cap for the shadow its skirt throws on the strip; the two far enough apart that neither draws in the other's room.
                    Box(Modifier.size(84.dp, 68.dp).testTag("image")) { Box(Modifier.size(60.dp, 44.dp).keyCapBody(tone, unit, 7, null, { depth }, { darken })) }
                    // The same cap a ten-thousandth from that look: drawn from its primitives, to the same pixels.
                    Box(Modifier.size(84.dp, 68.dp).testTag("primitives")) {
                        Box(Modifier.size(60.dp, 44.dp).keyCapBody(tone, unit, 7, null, { if (depth == 0f) 1e-4f else 0.9999f }, { if (darken == 0f) 1e-4f else darken }))
                    }
                }
            }
        }
        fun shot(tag: String) = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
        val images = listOf("at rest" to (0f to 0f), "latched" to (1f to 0f)).map { (what, look) ->
            depth = look.first
            darken = look.second
            compose.waitForIdle()
            val image = shot("image")
            val drawn = shot("primitives")
            assertTrue("$what: ${image.width}x${image.height} against ${drawn.width}x${drawn.height}", image.width == drawn.width && image.height == drawn.height)
            // Within two of 255: the image's pixels come round through the bitmap's premultiplied store.
            val farthest = (0 until image.height).maxOf { y -> (0 until image.width).maxOf { x -> apart(image[x, y], drawn[x, y]) } }
            assertTrue("$what: the image and the primitives are $farthest of 255 apart", farthest < 3f)
            image
        }
        // The two images are two looks, not one: a latched face stands lower, the shadow of the skirt's rim in the place of its light.
        assertTrue("${images[0][images[0].width / 2, px(2f)]} against ${images[1][images[1].width / 2, px(2f)]}",
            apart(images[0][images[0].width / 2, px(2f)], images[1][images[1].width / 2, px(2f)]) > 20f)
    }
}
