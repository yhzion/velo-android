package io.github.yhzion.velo.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.provider.Settings.Global
import android.view.View
import android.view.Window
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.VeloApplication
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs

/**
 * Pictures for a JVM test, which has no screen to copy ([AppearancePictures]): each copy and each frame's commit is
 * recorded in [events], in order, a commit one frame after it is asked for; "commit with pictures" is one that came while a
 * window showed a picture of the old look ([pictured]). A copy is a blank picture, or none while [failCopies].
 */
internal class RecordingAppearancePictures : AppearancePictures {
    val events = mutableListOf<String>()

    /** The window of each copy, in order. */
    val copied = mutableListOf<Window>()

    /** The fade's progress at each copy ([progress]): what the screen showed when it was copied. */
    val progressAtCopy = mutableListOf<Float>()

    /** Whether a window shows a picture of the old look now; read at each commit. */
    var pictured: () -> Boolean = { false }

    /** The fade's progress now; read at each copy. */
    var progress: () -> Float = { 1f }

    /** Runs at each copy, before it is recorded: a test keeps there what the screen and the cores had at that moment. */
    var onCopy: () -> Unit = {}

    var failCopies = false

    /** While set, no frame commits: a switch waiting for one stays where it is until it is settled. */
    var holdCommits = false

    override suspend fun copy(window: Window, area: IntRect, panes: List<FadePane>): ImageBitmap? {
        onCopy()
        events += "copy"
        copied += window
        progressAtCopy += progress()
        return if (failCopies) null else ImageBitmap(1, 1)
    }

    override suspend fun committed(view: View) {
        do {
            withFrameNanos {}
        } while (holdCommits)
        events += if (pictured()) "commit with pictures" else "commit"
    }
}

/**
 * The switch between Light and Dark (#1116): the cores hear the new slot's look only once every window shows a picture of
 * the old look, and the fade waits for each shown pane's next frame (at most [AppearancePaneWaitMillis]) before the
 * pictures give way, in [AppearanceFadeMillis]. With animations off, without a screen or with a failed copy the switch is
 * immediate, as before. A switch back turns round, a new window size or a screen that leaves completes it at once, and the
 * mix keeps alpha, so a translucent window keeps its strength throughout.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = VeloApplication::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class AppearanceFadeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val pictures = RecordingAppearancePictures()
    private val fade = AppearanceFade(pictures).also { made ->
        pictures.pictured = { made.pictured.isNotEmpty() }
        pictures.progress = { made.progress }
    }
    private val events get() = pictures.events

    /** The panes the window shows; read when the window is copied and when the fade waits. */
    private var panes: List<FadePane>? = emptyList()
    private var width by mutableIntStateOf(200)
    private var staged by mutableStateOf(true)
    private var overlayOn by mutableStateOf(true)

    /** A screen whose lifecycle the test moves, to pause it without disposing its composition. */
    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val screen = TestLifecycleOwner().apply { registry.currentState = Lifecycle.State.RESUMED }

    private class FakePane(var frames: Long) : FadePane {
        override val drawing get() = true
        override fun swaps() = frames
        override fun bounds() = IntRect(0, 0, 10, 10)
        override suspend fun still(): Bitmap? = null
    }

    @Before fun animationsOn() {
        Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    /** One window, its overlay [width] wide, on a screen that lets the fade play while [staged]; the clock is the test's. */
    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAppearanceFade provides fade, LocalLifecycleOwner provides screen) {
                if (staged) AppearanceFadeStage(fade)
                Box(Modifier.size(width.dp, 120.dp)) {
                    if (overlayOn) AppearanceFadeOver((LocalContext.current as Activity).window) { panes }
                }
            }
        }
        frame()
    }

    /** Draws one frame of the test's clock after the test's own changes, and lets the screen lay it out. */
    private fun frame() {
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        compose.mainClock.advanceTimeByFrame()
        looper.idleFor(Duration.ofMillis(16))
        compose.waitForIdle()
    }

    private fun stepUntil(what: String, done: () -> Boolean) {
        repeat(60) {
            if (done()) return
            frame()
        }
        assertTrue(what, done())
    }

    private fun switchToDark() = fade.switched(wasDark = false, panesChange = true) { events += "push" }

    @Test fun theOldPicturesAreUpBeforeAnyCoreHearsThePalette() {
        show()
        switchToDark()
        assertEquals("the root keeps the Light colours meanwhile", false, fade.heldDark)
        assertTrue(fade.active)
        assertTrue("nothing is sent before a picture is up", events.isEmpty())
        stepUntil("the cores hear the look") { "push" in events }
        // The frame that shows the choice, its copy, the frame that shows the copy, and only then the cores.
        assertEquals(listOf("commit", "copy", "commit with pictures", "push"), events)
        assertNull("the root takes the Dark colours under the picture", fade.heldDark)
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis + 100)
        assertEquals("the look is sent once", listOf("commit", "copy", "commit with pictures", "push"), events)
        assertFalse(fade.active)
    }

    @Test fun theFadeWaitsForEveryShownPanesNextFrame() {
        val one = FakePane(frames = 5)
        val two = FakePane(frames = 9)
        panes = listOf(one, two)
        show()
        switchToDark()
        stepUntil("the cores hear the look") { "push" in events }
        repeat(4) { frame() }
        assertEquals("no pane has drawn the new look: the old one stays whole", 0f, fade.progress)
        assertEquals(1, fade.pictured.size)
        one.frames = 6
        repeat(3) { frame() }
        assertEquals("one pane has still to draw it", 0f, fade.progress)
        two.frames = 10
        stepUntil("the fade begins once both have drawn") { fade.progress > 0f }
        assertTrue(fade.progress < 1f)
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis)
        assertEquals(1f, fade.progress)
        assertTrue("the pictures go at the end", fade.pictured.isEmpty())
        assertFalse(fade.active)
    }

    @Test fun aPaneThatDrawsNothingNewDoesNotHoldTheFade() {
        panes = listOf(FakePane(frames = 5))
        show()
        switchToDark()
        stepUntil("the cores hear the look") { "push" in events }
        compose.mainClock.advanceTimeBy(AppearancePaneWaitMillis - 50)
        assertEquals("the pane may still draw it", 0f, fade.progress)
        compose.mainClock.advanceTimeBy(150)
        assertTrue("past the wait the fade goes on without the pane: ${fade.progress}", fade.progress > 0f)
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis)
        assertEquals(1f, fade.progress)
        assertFalse(fade.active)
    }

    @Test fun withTheSameLookInBothSlotsTheFadeWaitsForNoPane() {
        panes = listOf(FakePane(frames = 5))
        show()
        fade.switched(wasDark = false, panesChange = false) { events += "push" }
        stepUntil("the cores hear the look") { "push" in events }
        // The pane still draws the old look's colours: no frame of its own is owed, so the fade begins at once.
        repeat(4) { frame() }
        assertTrue("the fade began without a pane frame: ${fade.progress}", fade.progress > 0f)
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis + 50)
        assertEquals(1f, fade.progress)
        assertFalse(fade.active)
        assertTrue(fade.pictured.isEmpty())
    }

    @Test fun aWindowThatNeverCommitsItsFrameLetsGoAtTheHold() {
        show()
        pictures.holdCommits = true
        switchToDark()
        assertEquals(false, fade.heldDark)
        // The frame the switch waits for never comes: past the hold the switch completes at once.
        compose.mainClock.advanceTimeBy(AppearanceHoldMillis + 50)
        repeat(3) { frame() }
        assertEquals(listOf("push"), events)
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        assertTrue(fade.pictured.isEmpty())
        assertEquals(1f, fade.progress)
    }

    @Test fun withAnimationsOffTheSwitchIsImmediate() {
        show()
        // Remove animations turned on while the screen shows: the scale is read at the switch.
        Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 0f)
        resolver.notifyChange(Global.getUriFor(Global.ANIMATOR_DURATION_SCALE), null)
        frame()
        switchToDark()
        assertEquals("the cores hear the look inside the switch", listOf("push"), events)
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        repeat(5) { frame() }
        assertEquals("and nothing is copied after", listOf("push"), events)
        assertTrue(pictures.copied.isEmpty())
    }

    @Test fun aFailedCopyOrNoStageSwitchesAtOnce() {
        // No screen is resumed (the app in the background): the switch is the push alone, at once.
        val alone = AppearanceFade(pictures)
        alone.switched(wasDark = false, panesChange = true) { events += "push" }
        assertEquals(listOf("push"), events)
        assertNull(alone.heldDark)
        assertFalse(alone.active)
        events.clear()
        // A copy that fails completes the switch there: the push follows it, and no picture goes up.
        pictures.failCopies = true
        show()
        switchToDark()
        assertEquals(false, fade.heldDark)
        stepUntil("the failed copy completes the switch") { "push" in events }
        assertEquals(listOf("commit", "copy", "push"), events)
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        assertTrue(fade.pictured.isEmpty())
        assertEquals(1f, fade.progress)
    }

    @Test fun aSwitchBackBeforeThePicturesSettles() {
        show()
        switchToDark()
        assertEquals(false, fade.heldDark)
        fade.switched(wasDark = true, panesChange = true) { events += "push back" }
        // Nothing was shown: the cores hear the look they have, once, and the root never left it.
        assertEquals(listOf("push back"), events)
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        repeat(10) { frame() }
        assertEquals("nothing is copied later", listOf("push back"), events)
        assertTrue(fade.pictured.isEmpty())
    }

    @Test fun aSwitchBackMidFadeTurnsRoundFromTheMix() {
        show()
        switchToDark()
        stepUntil("the fade is half-way") { fade.progress in 0.3f..0.7f }
        val frozen = fade.progress
        fade.switched(wasDark = true, panesChange = true) { events += "push back" }
        assertEquals("the mix stops where it is", frozen, fade.progress)
        assertEquals("the root holds the Dark colours it shows now", true, fade.heldDark)
        assertTrue(fade.active)
        stepUntil("the cores hear the look back") { "push back" in events }
        // The frozen mix's pictures stay up through the second copy: nothing of the screen moves until its own copy is up.
        assertEquals(listOf("commit", "copy", "commit with pictures", "push", "commit with pictures", "copy", "commit with pictures", "push back"),
            events)
        // The second old look is the screen as the mix left it, so the fade turns round from there.
        assertEquals(frozen, pictures.progressAtCopy.last())
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis + 50)
        assertEquals(1f, fade.progress)
        assertTrue(fade.pictured.isEmpty())
        assertFalse(fade.active)
    }

    @Test fun aNewWindowSizeEndsTheFade() {
        show()
        switchToDark()
        stepUntil("the picture is up") { fade.pictured.isNotEmpty() }
        assertFalse("push" in events)
        pictures.holdCommits = true
        // A fold or a rotation: the picture no longer fits its window.
        width = 150
        frame()
        assertEquals("the held look is sent at once", listOf("commit", "copy", "push"), events)
        assertTrue(fade.pictured.isEmpty())
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        assertEquals(1f, fade.progress)
    }

    @Test fun leavingTheScreenSendsThePendingPalette() {
        show()
        switchToDark()
        stepUntil("the picture is up") { fade.pictured.isNotEmpty() }
        pictures.holdCommits = true
        // The screen pauses (or goes) before the frame the switch waits for.
        staged = false
        frame()
        assertEquals("the held look is sent as the screen leaves", listOf("commit", "copy", "push"), events)
        assertNull(fade.heldDark)
        assertTrue(fade.pictured.isEmpty())
        assertFalse(fade.active)
    }

    @Test fun scaledPreviewPanesSwitchAtOnce() {
        // The overview open (or a pinch): the tab's panes are scaled previews and cannot be laid under the window's picture.
        panes = null
        show()
        switchToDark()
        stepUntil("the switch completes at once") { "push" in events }
        assertEquals(listOf("commit", "push"), events)
        assertTrue(fade.pictured.isEmpty())
        assertFalse(fade.active)
        assertNull(fade.heldDark)
        assertEquals(1f, fade.progress)
    }

    @Test fun aSwitchHeldAfterTheCopyLetsGoAtTheHold() {
        show()
        pictures.onCopy = { pictures.holdCommits = true }
        switchToDark()
        stepUntil("the old look is copied") { "copy" in events }
        assertEquals(false, fade.heldDark)
        compose.mainClock.advanceTimeBy(AppearanceHoldMillis + 50)
        repeat(3) { frame() }
        assertEquals(listOf("commit", "copy", "push"), events)
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        assertTrue(fade.pictured.isEmpty())
        assertEquals(1f, fade.progress)
    }

    @Test fun aWindowThatClosesMidSwitchLetsTheSwitchGo() {
        show()
        pictures.onCopy = { pictures.holdCommits = true }
        switchToDark()
        stepUntil("the picture is up") { fade.pictured.isNotEmpty() }
        overlayOn = false
        frame()
        assertEquals(listOf("commit", "copy", "push"), events)
        assertNull(fade.heldDark)
        assertFalse(fade.active)
        assertEquals(1f, fade.progress)
    }

    @Test fun pausingTheScreenSendsThePendingPaletteAtOnce() {
        show()
        switchToDark()
        stepUntil("the picture is up") { fade.pictured.isNotEmpty() }
        pictures.holdCommits = true
        // The screen pauses while its composition and its coroutine scope live on: the switch completes at once.
        compose.runOnIdle { screen.registry.currentState = Lifecycle.State.STARTED }
        frame()
        assertEquals(listOf("commit", "copy", "push"), events)
        assertNull(fade.heldDark)
        assertTrue(fade.pictured.isEmpty())
        assertFalse(fade.active)
        assertEquals(1f, fade.progress)
    }

    @Test fun aSlowerAnimatorScaleStretchesTheFade() {
        // Android's animator duration scale of 2x makes the 200 ms fade take 400 ms of real time.
        Global.putFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 2f)
        resolver.notifyChange(Global.getUriFor(Global.ANIMATOR_DURATION_SCALE), null)
        show()
        switchToDark()
        stepUntil("the fade begins") { "push" in events && fade.progress > 0f }
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis + 40)
        assertTrue("at twice the duration the fade is not done yet: ${fade.progress}", fade.progress in 0.01f..0.99f)
        compose.mainClock.advanceTimeBy(AppearanceFadeMillis)
        assertEquals(1f, fade.progress)
        assertFalse(fade.active)
        assertTrue(fade.pictured.isEmpty())
    }

    @Test
    fun theWindowPixelsStayOverThePanesAndAFloatingPaneOverADockedOne() {
        // The window is clear over its panes (alpha 0) and has its own pixel at column 0; the docked and the floating
        // pane overlap at columns 2 and 3. The panes are listed bottom-first: docked before floating.
        val window = Bitmap.createBitmap(4, 1, Bitmap.Config.ARGB_8888)
        window.setPixel(0, 0, 0xFF102030.toInt())
        val docked = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FF00.toInt()) }
        val floating = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFF0000.toInt()) }
        putUnder(window, listOf(docked to IntRect(1, 0, 4, 1), floating to IntRect(2, 0, 4, 1)), IntRect(0, 0, 4, 1))
        assertEquals("the window stays on top", 0xFF102030.toInt(), window.getPixel(0, 0))
        assertEquals("the docked pane fills its hole", 0xFF00FF00.toInt(), window.getPixel(1, 0))
        assertEquals("the floating pane shows over the docked one", 0xFFFF0000.toInt(), window.getPixel(2, 0))
        assertEquals(0xFFFF0000.toInt(), window.getPixel(3, 0))
    }

    @Test
    fun theOverlayMixesOldAndNewIncludingAlpha() {
        // The old look a translucent blue and the new one under it a translucent red, as a dialog's scrim is translucent.
        val old = ImageBitmap(4, 4).apply { asAndroidBitmap().eraseColor(0x800000FF.toInt()) }
        fun mixed(progress: Float): Color {
            val out = ImageBitmap(4, 4)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(out), Size(4f, 4f)) {
                drawRect(Color(0x80FF0000))
                drawAppearanceMix(old, progress)
            }
            return out.toPixelMap()[2, 2]
        }
        assertNear("only the old look", Color(0x800000FF), mixed(0f))
        assertNear("only the new look", Color(0x80FF0000), mixed(1f))
        // Half of each: the alpha the two share stays, where drawing the old over the new would raise it to 0.75.
        assertNear("half-way", Color(red = 0.5f, green = 0f, blue = 0.5f, alpha = 0.5f), mixed(0.5f))
    }

    private fun assertNear(what: String, expected: Color, actual: Color) {
        val apart = maxOf(abs(expected.red - actual.red), abs(expected.green - actual.green), abs(expected.blue - actual.blue),
            abs(expected.alpha - actual.alpha))
        assertTrue("$what: expected $expected, got $actual", apart <= 3f / 255f)
    }
}
