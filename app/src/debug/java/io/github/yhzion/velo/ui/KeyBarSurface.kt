package io.github.yhzion.velo.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.yhzion.velo.ui.theme.KeyCapShape
import io.github.yhzion.velo.ui.theme.KeyReleaseEasing
import io.github.yhzion.velo.ui.theme.KeyReleaseMillis
import io.github.yhzion.velo.ui.theme.keyLegendShift
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.ceil

// Stage A of #809: the key bar's caps drawn on a surface of their own, so that a cap's change
// is one small buffer's post and SurfaceFlinger's compositing, and HWUI does not render the
// window for it. A throwaway prototype, debug builds only, measured with #419's method; what
// it gives up (the screen reader's nodes, the hardware keyboard's focus, insets) is what the
// full design (patches/809/design.md) gives back in Stage B. The stroke pipeline is the app's
// own: the feel, the sounds, the armed modifiers, the repeats and the VeloKeyOnset probe run
// the code the workspace runs.

/** The names of the keys the #419 measurement taps at ([spokenKeyName]'s words). */
private val TapKeys = setOf("Escape", "Tab", "Control", "Up", "Backspace")

/** How long a held key's repeats are apart: the cap's own beat (`Components.kt`'s constant). */
private const val KeyRepeatIntervalMillis = 60L

/** The log tag the measurement reads the keys' screen centers from: the surface bar has no nodes in the accessibility tree. */
private const val Tag = "VeloKeySurface"

/** The bar strip's own black, the board's background behind the bar. */
private val StripColor = android.graphics.Color.BLACK

/** The colours of the prototype's caps: a plain skirt and face, latched in the board's blue. No fidelity is kept here. */
private const val SkirtColor = 0xFF26272B.toInt()
private const val FaceColor = 0xFF3A3B40.toInt()
private const val HeldFaceColor = 0xFF2B2C30.toInt()
private const val LatchedSkirtColor = 0xFF1E3450.toInt()
private const val LatchedFaceColor = 0xFF4C7FB8.toInt()
private const val LegendColor = 0xFFD9D9DE.toInt()

/**
 * The key bar drawn on a [SurfaceView]'s own surface, in the bar slot of [KeyBarBoard] when the
 * preview runs with `-e surface true` (#809). [grid] places the caps as the board's bar does;
 * [armed] keys are drawn down in the latched blue; [onTouch] and [onKey] are the same calls the
 * board's `KeyBar` makes, so the strokes, the feel and the sounds are the app's own. The
 * surface's [SurfaceControl] goes to [onSurfaceControl] once it exists, for the measurement's
 * present fence ([KeyOnsetMeasure.presentSurface]).
 */
@Composable
internal fun KeySurfaceBar(
    grid: KeyGrid, armed: Set<String>, size: UiSize, enabled: Boolean, zTop: Boolean,
    onTouch: (String, KeyTouch) -> Unit, onKey: (String, Boolean) -> Unit,
    onSurfaceControl: (SurfaceControl?) -> Unit,
    onCommitted: (frameTimeNanos: Long, commitNanos: Long) -> Unit,
) {
    VeloTheme(size) {
        val density = LocalDensity.current
        val unit = with(density) { VeloTheme.medium(1.dp).toPx() }
        val metrics = SurfaceCapMetrics(
            unit = unit,
            capHeight = with(density) { VeloTheme.medium(VeloTheme.sizes.keyCap).toPx() },
            gap = with(density) { VeloTheme.medium(VeloTheme.sizes.keyGap).toPx() },
            skirtRadius = with(density) { VeloTheme.medium(KeyCapShape.skirtRadius).toPx() },
            faceRadius = with(density) { VeloTheme.medium(KeyCapShape.faceRadius).toPx() },
            faceSide = with(density) { VeloTheme.medium(KeyCapShape.faceSide).toPx() },
            restTop = with(density) { VeloTheme.medium(KeyCapShape.restTop).toPx() },
            restBottom = with(density) { VeloTheme.medium(KeyCapShape.restBottom).toPx() },
            downTop = with(density) { VeloTheme.medium(KeyCapShape.downTop).toPx() },
            downBottom = with(density) { VeloTheme.medium(KeyCapShape.downBottom).toPx() },
            legendSize = 13f * unit * density.fontScale,
        )
        val rows = grid.cells.size / grid.columns
        // The bar's room: its cap rows with half a gap around and between them, as the board's strip keeps.
        val barHeightPx = ceil(rows * metrics.capHeight + (rows + 1) * metrics.gap / 2 + unit).toInt()
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(with(density) { barHeightPx.toDp() }),
            factory = { context -> SurfaceBarView(context, zTop, onTouch, onKey, onSurfaceControl, onCommitted) },
            update = { view -> view.afterUpdate(grid, metrics, armed, enabled) },
        )
    }
}

/** The lengths of one prototype cap, in px, at the size [VeloTheme] gives ([KeyCapShape]'s shape). */
internal class SurfaceCapMetrics(
    val unit: Float, val capHeight: Float, val gap: Float,
    val skirtRadius: Float, val faceRadius: Float, val faceSide: Float,
    val restTop: Float, val restBottom: Float, val downTop: Float, val downBottom: Float,
    val legendSize: Float,
)

/**
 * The view that owns the surface: it draws the caps straight onto it in the frames the
 * [Choreographer] schedules, and takes the fingers itself, as the caps' pointer input does in
 * the Compose bar. A cap's change never touches the window's drawing: the view is not
 * invalidated, only its surface is posted to.
 */
@SuppressLint("ViewConstructor")
internal class SurfaceBarView(
    context: Context,
    zTop: Boolean,
    private val onTouch: (String, KeyTouch) -> Unit,
    private val onKey: (String, Boolean) -> Unit,
    private val onSurfaceControl: (SurfaceControl?) -> Unit,
    private val onCommitted: (frameTimeNanos: Long, commitNanos: Long) -> Unit,
) : SurfaceView(context) {

    /** One cap: its label and where it stands in the surface, in px. */
    private class Cell(val label: String, val rect: RectF) {
        val cx = rect.centerX()
        val cy = rect.centerY()
    }

    private var grid: KeyGrid? = null
    private var metrics = SurfaceCapMetrics(1f, 0f, 0f, 1f, 1f, 0f, 0f, 0f, 0f, 0f, 13f)
    private var cells: List<Cell> = emptyList()

    /** The bar's state as composition last left it: which keys are latched, whether taps are taken. */
    private var drawnArmed: Set<String> = emptySet()
    var enabledNow: Boolean = true
        private set

    /** The keys a finger holds, and the ways back up on their own. */
    private val held = HashSet<String>()
    private class Rise(val from: Float, val startMillis: Long)
    private val rising = HashMap<String, Rise>()

    /** A hold's repeats: the key, whether its first send went, and the beat. */
    private var downLabel: String? = null
    private var repeatKey: String? = null
    private var repeatSent = false
    private val handler = Handler(Looper.getMainLooper())
    private val repeatTask = object : Runnable {
        override fun run() {
            val key = repeatKey ?: return
            repeatSent = true
            onKey(key, true)
            handler.postDelayed(this, KeyRepeatIntervalMillis)
        }
    }

    private var surfaceReady = false
    private var loggedCenters = false
    private var framePending = false
    private val frameCallback = Choreographer.FrameCallback { frameNanos ->
        framePending = false
        tick(frameNanos)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The frame times of the frames submitted and not yet committed, in submission order. */
    private val committed = ConcurrentLinkedQueue<Long>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** The bar's frames are drawn and posted by its own renderer (HWUI's, on the RenderThread): a small frame, none of the window's. */
    private val renderer = HardwareRenderer().apply {
        setName("velo-key-bar-surface")
    }

    /** The bar's one render node, re-recorded for each frame the Choreographer asks for. */
    private val frameNode = RenderNode("bar-frame")

    init {
        setZOrderOnTop(zTop)
        renderer.setContentRoot(frameNode)
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                renderer.setSurface(holder.surface)
                onSurfaceControl(getSurfaceControl())
                scheduleDraw()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
                renderer.setSurface(holder.surface)
                loggedCenters = false
                scheduleDraw()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                renderer.setSurface(null)
                onSurfaceControl(null)
            }
        })
    }

    /** Composition's word on the bar's state; a change is drawn in the next frame, as a state write is. */
    fun afterUpdate(grid: KeyGrid, metrics: SurfaceCapMetrics, armed: Set<String>, enabled: Boolean) {
        this.grid = grid
        this.metrics = metrics
        layoutCells(width, height)
        if (armed != drawnArmed) {
            // A key the bar let go rises from now; one it armed is held down (its rise, if one ran, is over).
            for (key in drawnArmed - armed) startRise(key, SystemClock.uptimeMillis())
            for (key in armed - drawnArmed) rising -= key
            drawnArmed = armed
            scheduleDraw()
        }
        if (enabled != enabledNow) {
            enabledNow = enabled
            scheduleDraw()
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        layoutCells(width, height)
        scheduleDraw()
    }

    private fun layoutCells(width: Int, height: Int) {
        val g = grid ?: return
        if (width == 0 || height == 0) return
        val columns = g.columns
        val rows = g.cells.size / columns
        val cellWidth = width.toFloat() / columns
        val cellHeight = height.toFloat() / rows
        val m = metrics
        cells = g.cells.mapIndexed { i, label ->
            if (label == null) return@mapIndexed null
            val left = i % columns * cellWidth + m.gap / 2
            val top = i / columns * cellHeight + (cellHeight - m.capHeight) / 2
            Cell(label, RectF(left, top, left + cellWidth - m.gap, top + m.capHeight))
        }.filterNotNull()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!enabledNow) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val label = labelAt(event.x, event.y) ?: return true
                downLabel = label
                held += label
                rising -= label
                repeatSent = false
                if (label in REPEAT_KEYS) {
                    repeatKey = label
                    handler.postDelayed(repeatTask, ViewConfiguration.getLongPressTimeout().toLong())
                }
                scheduleDraw()
                onTouch(label, KeyTouch.Down)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val label = downLabel
                downLabel = null
                if (label == null) return true
                held -= label
                repeatKey = null
                handler.removeCallbacks(repeatTask)
                val kept = event.actionMasked == MotionEvent.ACTION_UP && label == labelAt(event.x, event.y)
                // The way back up is counted from the finger's leaving, so its first frame is on its way already (#413).
                startRise(label, SystemClock.uptimeMillis())
                scheduleDraw()
                onTouch(label, if (kept) KeyTouch.Up else KeyTouch.Cancel)
                if (kept && !repeatSent) onKey(label, false)
            }
        }
        return true
    }

    /** The label of the cap at [x], [y] in the surface's px, if one is there. */
    private fun labelAt(x: Float, y: Float): String? = cells.firstOrNull { it.rect.contains(x, y) }?.label

    /**
     * The face comes back up from 1, counted from [sinceMillis] (`KeyCapPress.rise`'s way): a rise
     * only ever starts from a face a finger or the latch held down, and two never overlap.
     */
    private fun startRise(label: String, sinceMillis: Long) {
        if (label in rising.keys) return
        rising[label] = Rise(1f, sinceMillis)
    }

    /** How far the face of [label] is drawn down at [frameNanos]: held or armed at 1, a way back up by its easing. */
    private fun depthOf(label: String, frameNanos: Long): Float {
        if (label in held || label in drawnArmed) return 1f
        val rise = rising[label] ?: return 0f
        val fraction = ((frameNanos / 1_000_000f - rise.startMillis) / KeyReleaseMillis).coerceIn(0f, 1f)
        return rise.from * (1f - KeyReleaseEasing.transform(fraction))
    }

    /** A frame is asked for: the next [Choreographer] frame draws whatever changed, as the caps' own frames do. */
    fun scheduleDraw() {
        if (framePending) return
        framePending = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun tick(frameNanos: Long) {
        if (rising.values.any { frameNanos / 1_000_000f - it.startMillis < KeyReleaseMillis }) scheduleDraw()
        if (surfaceReady && width > 0 && height > 0) draw(frameNanos)
    }

    /**
     * The whole bar drawn and posted by its own renderer: one small frame on the RenderThread, none
     * of the window's drawing. The commit callback stamps the frame's presentation as the display
     * shows it (`waitForPresent`), and the measure takes it for the row that frame drew.
     */
    private fun draw(frameNanos: Long) {
        val canvas = frameNode.beginRecording(width, height)
        try {
            canvas.drawColor(StripColor)
            for (cell in cells) drawCap(canvas, cell, depthOf(cell.label, frameNanos))
        } finally {
            frameNode.endRecording()
        }
        committed.add(frameNanos)
        // The commit runnable runs on the renderer's thread: it stamps at once, then hops to the main thread.
        renderer.createRenderRequest()
            .setWaitForPresent(true)
            .setFrameCommitCallback({ r -> r.run() }, {
                val frameTime = committed.poll()
                val commit = System.nanoTime()
                if (frameTime != null) mainHandler.post { onCommitted(frameTime, commit) }
            })
            .syncAndDraw()
        if (!loggedCenters) {
            loggedCenters = true
            logCenters()
        }
    }

    private fun drawCap(canvas: Canvas, cell: Cell, depth: Float) {
        val m = metrics
        val latched = cell.label in drawnArmed
        val heldFace = cell.label in held
        // The skirt, then the face standing in it, its top and bottom exactly the move the Compose cap draws.
        paint.color = when {
            latched -> LatchedSkirtColor
            else -> SkirtColor
        }
        canvas.drawRoundRect(cell.rect, m.skirtRadius, m.skirtRadius, paint)
        val faceTop = cell.rect.top + lerp(m.restTop, m.downTop, depth)
        val faceBottom = cell.rect.bottom - lerp(m.restBottom, m.downBottom, depth)
        paint.color = when {
            heldFace -> HeldFaceColor
            latched -> LatchedFaceColor
            else -> FaceColor
        }
        canvas.drawRoundRect(RectF(cell.rect.left + m.faceSide, faceTop, cell.rect.right - m.faceSide, faceBottom), m.faceRadius, m.faceRadius, paint)
        // The legend stands in the middle of the face and moves with it.
        paint.color = LegendColor
        paint.textSize = m.legendSize
        paint.textAlign = Paint.Align.CENTER
        val shift = keyLegendShift(depth, m.unit)
        val midY = (faceTop + faceBottom) / 2 + shift
        val textY = midY - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2
        canvas.drawText(cell.label, cell.rect.centerX(), textY, paint)
    }

    private fun lerp(a: Float, b: Float, fraction: Float) = a + (b - a) * fraction

    /** The screen centers of the keys the measurement taps at, once the first frame is up: the run script reads them. */
    private fun logCenters() {
        val where = IntArray(2)
        getLocationOnScreen(where)
        for (cell in cells) {
            val name = spokenKeyName(cell.label)
            if (name in TapKeys) Log.i(Tag, "center $name ${where[0] + cell.cx.toInt()} ${where[1] + cell.cy.toInt()}")
        }
    }
}
