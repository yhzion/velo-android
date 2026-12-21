package io.github.yhzion.velo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings.Global
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.roundToIntRect
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.yhzion.velo.ui.theme.pixelCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

// The switch between Light and Dark (#1116): the app's surfaces, the panes' terminal colours and the marks over the panes
// change together, in one crossfade. A pane is a surface of its own behind its window, and its core draws the new palette
// in a frame of its own time, so no fade of the app's colours could take the terminal along. Instead each window is
// copied as it shows the old look, with its panes' surfaces under its own pixels; the cores hear the new slot's look and
// the root takes the new colours under that picture; and once every shown pane has drawn a frame since, the picture gives
// way to what is under it. Only the mix is animated, read while drawing: nothing composes for a frame of the fade.

/** How long the old look takes to give way, before Android's animator duration scale stretches it. */
internal const val AppearanceFadeMillis = 200L

/** The longest the fade waits for each shown pane to draw a frame with the new look; past it the fade begins without. */
internal const val AppearancePaneWaitMillis = 250L

/**
 * The longest the old look is held before the fade begins: it spans the wait for the first frames, the copies and the
 * panes' frames. Past it the switch completes at once, so a window that draws no frame (or a copy that never comes)
 * cannot keep the old colours: a wall-clock wait, not frames.
 */
internal const val AppearanceHoldMillis = 500L

/** A pane shown in a window, as a switch sees it: whether its core draws into it, its frames, and a copy of it. */
interface FadePane {
    /** Whether the pane holds a surface its core draws into now: only such a pane is copied and waited for. */
    val drawing: Boolean

    /** How many frames the pane's surfaces have taken ([PaneSurfaceView.swaps]). */
    fun swaps(): Long

    /** Where the pane is, in its window's pixels. */
    fun bounds(): IntRect

    /** A copy of what the pane shows, at its size on the screen; null when none can be had. */
    suspend fun still(): Bitmap?
}

/** Where the pictures of the old look come from: the screen's own pixels in the app, a stand-in in a JVM test. */
interface AppearancePictures {
    /**
     * A copy of [area] of [window] (in the window's pixels), with each of [panes] that draws put under the window's own
     * pixels where it shows; null when any of them cannot be copied. [panes] come bottom-first, as the panes are drawn:
     * a docked pane before a floating one, so a floating pane's still stays over a docked pane's in [putUnder].
     */
    suspend fun copy(window: Window, area: IntRect, panes: List<FadePane>): ImageBitmap?

    /** Returns once [view]'s window has handed the screen a frame drawn after this call. */
    suspend fun committed(view: View)
}

/** The pictures the app copies from the screen ([PixelCopy]). Main thread. */
object PixelCopyAppearancePictures : AppearancePictures {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    override suspend fun copy(window: Window, area: IntRect, panes: List<FadePane>): ImageBitmap? {
        // Two or three of these, the size of the screen, for under half a second: a phone without the memory switches at once.
        val picture = try {
            Bitmap.createBitmap(area.width, area.height, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            return null
        }
        // A window without its surface any more (it went between the frame and the request) is a failed copy too.
        if (!pixelCopy { done -> PixelCopy.request(window, Rect(area.left, area.top, area.right, area.bottom), picture, done, main) }) return null
        val stills = ArrayList<Pair<Bitmap, IntRect>>()
        for (pane in panes) {
            if (!pane.drawing) continue
            val still = try {
                pane.still()
            } catch (e: OutOfMemoryError) {
                null
            } ?: return null
            stills += still to pane.bounds()
        }
        // A pane's surface is behind its window, which is clear where the pane shows (Backdrop.kt does the same): each still
        // goes under the window's pixels, and a pane's handle or a glass over it stays on top. Off the main thread, as the
        // window's copy is the size of the screen.
        if (stills.isNotEmpty()) withContext(Dispatchers.Main.immediate) { withContext(Dispatchers.Default) { putUnder(picture, stills, area) } }
        return picture.asImageBitmap()
    }

    override suspend fun committed(view: View) {
        val observer = view.viewTreeObserver
        if (!view.isHardwareAccelerated || !observer.isAlive) {
            // A window drawn in software (a JVM test) draws on the main thread inside its frame: two frames on, it is drawn.
            withFrameNanos {}
            withFrameNanos {}
            return
        }
        suspendCancellableCoroutine<Unit> { next ->
            val done = Runnable { if (next.isActive) next.resume(Unit) }
            observer.registerFrameCommitCallback(done)
            // A timeout cancels from another thread; the observer is only touched on the main thread.
            next.invokeOnCancellation { main.post { if (observer.isAlive) observer.unregisterFrameCommitCallback(done) } }
            // Ask for the frame: a window with nothing new to draw would commit none, and the switch would wait for nothing.
            view.invalidate()
        }
    }
}

/**
 * [picture] with each of [stills] put under the window's own pixels, where the window is clear (alpha 0): the window
 * stays on top and, because [stills] come bottom-first, they are laid under from the top one down, so a floating pane's
 * still fills a hole first and a docked one only fills what is still clear.
 */
internal fun putUnder(picture: Bitmap, stills: List<Pair<Bitmap, IntRect>>, area: IntRect) {
    val canvas = Canvas(picture)
    val under = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OVER) }
    for ((still, at) in stills.asReversed()) canvas.drawBitmap(still, (at.left - area.left).toFloat(), (at.top - area.top).toFloat(), under)
}

/**
 * One window's part in a switch: its overlay ([AppearanceFadeOver]), where that is, and the picture the window shows.
 * [panes] are the pane views the window shows, bottom-first as the panes are drawn (a docked pane before a floating
 * one); null while the workspace shows them scaled (the overview open), which cannot be pictured at their layout place.
 */
internal class FadeSurface(val window: Window, val view: View, val panes: () -> List<FadePane>?) {
    /** The overlay's layout, read for where it is in the window. */
    var coordinates: LayoutCoordinates? = null

    /** The overlay's size, as it was last laid out. */
    var size = IntSize.Zero

    /** The size the picture was copied at, from the copy's start; null while the window holds none and none is coming. */
    var captured: IntSize? = null

    /** The picture of the old look the window shows over its content, read while drawing; null while it shows none. */
    var picture by mutableStateOf<ImageBitmap?>(null)

    /** Where the overlay is in the window's pixels; null while it is not laid out whole inside the window. */
    fun area(): IntRect? {
        val at = coordinates?.takeIf { it.isAttached }?.boundsInWindow()?.roundToIntRect() ?: return null
        return at.takeIf { it.width > 0 && it.height > 0 && it.size == size }
    }
}

/** The screen a switch fades on, while the activity is resumed: its coroutines, and Android's animator duration scale. */
private class FadeStage(val scope: CoroutineScope, val animatorScale: () -> Float)

/**
 * The appearance switch's crossfade (#1116), one for the process ([io.github.yhzion.velo.AppController.appearanceFade]).
 * [switched] takes the push that tells the cores the slot's look and holds it until every registered window shows a
 * picture of the old look; the fade then goes from those pictures to the new colours under them. Without a resumed screen,
 * a window or animations (Remove animations) the push runs at once, as before. Main thread.
 */
@Stable
internal class AppearanceFade(private val pictures: AppearancePictures) {
    /**
     * Whether the appearance a switch leaves is dark, while the root still draws it: from the switch until every window's
     * picture of it is up. Null otherwise. The appearance is published at once, so the tapped choice shows selected.
     */
    var heldDark by mutableStateOf<Boolean?>(null)
        private set

    /** Whether a switch is under way, from the switch to the fade's end: the surface key bar gives way to the in-window one. */
    var active by mutableStateOf(false)
        private set

    /** How far the fade has gone, from the pictures of the old look (0) to the colours under them (1). Read while drawing. */
    var progress by mutableFloatStateOf(1f)
        private set

    private val surfaces = ArrayList<FadeSurface>()
    private var stage: FadeStage? = null
    private var job: Job? = null

    /** The run whose end settles the switch. A run stopped for a newer one ends later, and leaves the state to that one. */
    private var run: Any? = null

    /** Tells the cores the look of the appearance's slot, while the pictures it waits for are not up yet. */
    private var pending: (() -> Unit)? = null

    /** The windows a switch copies, in the order they came. */
    internal val windows: List<Window> get() = surfaces.map { it.window }

    /** The windows that show a picture of the old look now. */
    internal val pictured: List<Window> get() = surfaces.filter { it.picture != null }.map { it.window }

    /** The screen is resumed: switches fade there, on [scope], stretched by [animatorScale] as it is at each switch. */
    internal fun attach(scope: CoroutineScope, animatorScale: () -> Float) {
        stage = FadeStage(scope, animatorScale)
    }

    /** The screen attached with [scope] is paused or goes: a switch under way completes at once. */
    internal fun detach(scope: CoroutineScope) {
        if (stage?.scope !== scope) return
        stage = null
        settle()
    }

    internal fun register(surface: FadeSurface) {
        surfaces += surface
    }

    internal fun unregister(surface: FadeSurface) {
        surfaces -= surface
        // A window that closes in the middle of a switch takes the frame the switch may wait for with it.
        if (active) settle()
    }

    /** [surface]'s overlay is [size] now: a picture copied at another size no longer fits it (a fold, a rotation). */
    internal fun resized(surface: FadeSurface, size: IntSize) {
        surface.size = size
        val captured = surface.captured ?: return
        if (captured != size) settle()
    }

    /**
     * The resolved appearance changed from dark when [wasDark]; [push] tells every core the look of the new appearance's
     * slot, and [panesChange] is whether that look differs from the one before, so the panes draw anew. A switch back
     * before the old look's pictures are up completes at once: nothing was shown, and the cores hear the look they have. A
     * switch back during the wait or the fade freezes the mix where it is and copies it as the next old look, so the fade
     * turns round from what the screen shows.
     */
    internal fun switched(wasDark: Boolean, panesChange: Boolean, push: () -> Unit) {
        // A push reads the slot's look as it is when it runs, so the latest one stands for any earlier one held.
        pending = push
        val stage = stage
        val scale = stage?.animatorScale?.invoke() ?: 0f
        if (stage == null || surfaces.isEmpty() || !animates(scale) || heldDark != null) {
            settle()
            return
        }
        stop()
        heldDark = wasDark
        active = true
        val me = Any()
        run = me
        // Undispatched: the frame the switch waits for first is asked for in this turn, before the tap's frame is drawn.
        job = stage.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                play(panesChange, scale)
            } finally {
                if (run === me) finish()
            }
        }
    }

    /** Completes a switch under way at once: the cores hear the look, the root takes its colours and the pictures go. */
    fun settle() {
        stop()
        finish()
    }

    private suspend fun play(panesChange: Boolean, scale: Float) {
        val up = withTimeoutOrNull(AppearanceHoldMillis) {
            // The frame that shows the tapped choice and the key bar's cover reaches the screen before anything is copied.
            committed(surfaces.toList())
            val taken = surfaces.toList()
            val copies = ArrayList<ImageBitmap>(taken.size)
            for (surface in taken) {
                val area = surface.area() ?: return@withTimeoutOrNull false
                val panes = surface.panes() ?: return@withTimeoutOrNull false
                surface.captured = area.size
                copies += pictures.copy(surface.window, area, panes) ?: return@withTimeoutOrNull false
            }
            // All in one frame: a frozen mix of a switch turned round is replaced by its own copy, at the start of a fade.
            progress = 0f
            taken.forEachIndexed { i, surface -> surface.picture = copies[i] }
            committed(taken)
            // Counted before the cores hear the look: a frame counted later may still be one of the old look's.
            val waiting = if (panesChange) taken.flatMap { it.panes().orEmpty() }.filter { it.drawing }.map { it to it.swaps() } else emptyList()
            // Under the pictures now: the cores hear the look and the root takes its colours, the window's fill and bars too.
            pending?.let { pending = null; it() }
            heldDark = null
            if (waiting.isNotEmpty()) {
                withTimeoutOrNull(AppearancePaneWaitMillis) {
                    while (waiting.any { (pane, before) -> pane.drawing && pane.swaps() <= before }) withFrameNanos {}
                }
                // One frame more, so that the pane's new frame is on the screen before its picture starts to go: the
                // terminal may change late in the fade, never before it (the pane cover's lift waits the same way).
                withFrameNanos {}
            }
            true
        }
        if (up != true) return
        val start = withFrameNanos { it }
        while (progress < 1f) {
            // Written inside the frame callback so this frame draws it, and in float milliseconds so 240 Hz steps evenly.
            withFrameNanos { now -> progress = (((now - start) / 1e6f) / scale / AppearanceFadeMillis).coerceAtMost(1f) }
        }
    }

    /** Waits for the next frame of every one of [windows] to reach the screen, all asked for in this turn. */
    private suspend fun committed(windows: List<FadeSurface>) = coroutineScope {
        for (surface in windows) launch(start = CoroutineStart.UNDISPATCHED) { pictures.committed(surface.view) }
    }

    /** Stops the run under way where it is, leaving its pictures and its mix on the screen. */
    private fun stop() {
        run = null
        job?.cancel()
        job = null
    }

    private fun finish() {
        run = null
        job = null
        pending?.let { pending = null; it() }
        heldDark = null
        for (surface in surfaces) {
            surface.picture = null
            surface.captured = null
        }
        progress = 1f
        active = false
    }
}

/** The process's crossfade, for the windows of the screen and its overlays; null where nothing fades (a test). */
internal val LocalAppearanceFade = staticCompositionLocalOf<AppearanceFade?> { null }

/** Whether an appearance switch is under way where this is composed ([AppearanceFade.active]). */
@Composable
@ReadOnlyComposable
internal fun appearanceSwitching(): Boolean = LocalAppearanceFade.current?.active == true

/**
 * Lets [fade] play on this screen while it is resumed, on the screen's coroutines; a pause or the screen's end completes a
 * switch under way at once. The animator duration scale is read at each switch, so Remove animations turned on a moment
 * before is followed.
 */
@Composable
internal fun AppearanceFadeStage(fade: AppearanceFade) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    LifecycleResumeEffect(fade, scope, resolver) {
        fade.attach(scope) { Global.getFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f) }
        onPauseOrDispose { fade.detach(scope) }
    }
}

/**
 * The picture of the old look over everything else in [window], while a switch shows one ([AppearanceFade]); nothing
 * otherwise. Composed last in the window's root, so it is drawn over the rest of the window. [panes] are the pane views the
 * window shows, asked when the window is copied and when the fade waits for their frames; null while they are shown
 * scaled (the overview open), so the switch completes at once. It takes no touch and says nothing to a screen reader.
 */
@Composable
internal fun AppearanceFadeOver(window: Window?, panes: () -> List<FadePane>? = { emptyList() }) {
    val fade = LocalAppearanceFade.current
    if (fade == null || window == null) return
    val view = LocalView.current
    val latest by rememberUpdatedState(panes)
    val surface = remember(window, view) { FadeSurface(window, view) { latest() } }
    DisposableEffect(fade, surface) {
        fade.register(surface)
        onDispose { fade.unregister(surface) }
    }
    Spacer(Modifier.fillMaxSize()
        .onPlaced { surface.coordinates = it }
        .onSizeChanged { fade.resized(surface, it) }
        .drawBehind { surface.picture?.let { drawAppearanceMix(it, fade.progress) } })
}

/**
 * Mixes what is drawn already with [picture], [progress] of the way from the picture to it: `progress·new + (1 −
 * progress)·old` for every pixel, alpha included, so a translucent window (a dialog's scrim) keeps its strength throughout.
 * Drawing the picture over the window would darken a scrim the moment it goes up.
 */
internal fun DrawScope.drawAppearanceMix(picture: ImageBitmap, progress: Float) {
    drawRect(Color.Black, alpha = progress, blendMode = BlendMode.DstIn)
    drawImage(picture, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = 1f - progress, blendMode = BlendMode.Plus)
}

/** [views] as a switch sees them ([FadePane]). */
internal fun fadePanes(views: List<PaneSurfaceView>): List<FadePane> = views.map(::PaneViewFade)

private class PaneViewFade(private val view: PaneSurfaceView) : FadePane {
    override val drawing: Boolean get() = view.surfacePresent

    override fun swaps(): Long = view.swaps()

    override fun bounds(): IntRect {
        val at = IntArray(2)
        view.getLocationInWindow(at)
        return IntRect(at[0], at[1], at[0] + view.width, at[1] + view.height)
    }

    override suspend fun still(): Bitmap? = view.still(1f)
}
