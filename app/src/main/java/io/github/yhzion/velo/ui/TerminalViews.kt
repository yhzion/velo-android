package io.github.yhzion.velo.ui

import android.os.Build
import android.os.SystemClock
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.text.InputType
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.PointerAnswer
import io.github.yhzion.velo.core.PointerStep
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Render surface for one pane. One finger pans or taps; a long press opens Android's text
 * tools in place. Let go at a flick, the pan keeps the finger's speed and coasts (#384): a
 * press, the gesture not this pane's, the pane becoming a preview or the view leaving stops it.
 * A mouse or a trackpad selects instead (#651): a drag from the press's cell, two clicks a word, three a line, Shift a
 * click extends the selection, and a drag held past the top or the bottom scrolls into the history. A secondary click
 * opens the text tools at the pointer. None of it reaches the program; a plain click is a tap, as a finger's.
 * Its selection and adjustable grips belong to this view, never the pane menu.
 * Bound for its whole life to the core it was made for ([conn]): its blocks belong to that
 * core, so its surface teardown goes there even after another host is shown.
 * A [floating] pane's surface is stacked above the docked panes' surfaces. Surfaces of one window
 * otherwise stack in the order they were made, and a split or a zoom makes docked views after
 * the floating one, which would cover it. The order is set before the view is attached, so it
 * is a constructor choice and a pane that changes between docked and floating gets a new view.
 * The core decides the terminal's size and whose it is; this view only reports: a surface,
 * shown or a preview ([preview]), a size that settled ([HostConnection.fit]) and a finger put
 * down ([HostConnection.touched]).
 * The view goes when the app's own sidebar or screen covers the workspace, and the pane does
 * not: the view says so as it goes, and the pane's next view shows it as it was ([PaneCover]).
 * Gestures of more fingers (the pinch, the tab overview) belong to the pane area: it takes
 * them before this view, which then gets ACTION_CANCEL ([TabStage]).
 */
@SuppressLint("ViewConstructor")
class PaneSurfaceView(
    context: Context,
    private val conn: HostConnection,
    val floating: Boolean,
) : SurfaceView(context), SurfaceHolder.Callback {
    var block: String = ""
        set(value) {
            if (field == value) return
            // A pending fit never outlives the block it was scheduled for.
            removeCallbacks(reportFit)
            dropFinger()
            if (field.isNotEmpty() && attached) gone(field)
            field = value
            attach()
        }
    /**
     * The pane is drawn but not shown (a tab of the overview): nothing is taken or sized for
     * it, and it gets no gesture. The surface stays the same when this changes.
     */
    var preview: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                removeCallbacks(reportFit)
                dropFinger()
            }
            attach(back = !value && returns)
        }
    /**
     * When this pane stops being a preview it is back where it was shown before (the overview
     * closed on the tab it was opened from): that takes no terminal. Set before [preview].
     */
    var returns: Boolean = false
    /** The Haptic feedback setting, as the workspace's own controls follow it: off, a long press gives none. */
    var haptics: Boolean = true
    var onTap: () -> Unit = {}
    /** Where a run of tap gestures is counted ([TapGestureInput]); null for a view that makes none. */
    var taps: TapGestureInput<Pair<HostConnection, String>>? = null
    var inputTarget: Boolean = false
        set(value) {
            // Other panes share the tap counter: losing focus must not cancel the new pane's run.
            if (field && !value && selection.active) dropFinger()
            field = value
        }
    var onRead: () -> Unit = {}

    /** What a screen reader hears for the pane: its name, and whether it takes the keys. Null for a preview. */
    var spokenLabel: String? = null
        set(value) {
            field = value
            describe()
        }

    /**
     * The caption's words the pane that takes the keys says after its name while the caption gives way (#260), or
     * null. A screen reader reads a new description of the node it is on again, and the tab's name of an agent's tab is
     * its title, which may change many times a second: so while the pane holds a screen reader's focus, the words it
     * says stay as they were when the focus came, and the new ones are said when it comes again. Words that go (the
     * pane no longer takes the keys, the caption shows again) go at once: they belong to no other pane.
     */
    var captionWords: String? = null
        set(value) {
            field = value
            if (!readerFocused || value == null) describe()
        }

    /** The caption's words the description says now: [captionWords] as they were when a screen reader's focus came. */
    private var saidWords: String? = null

    /** Whether a screen reader's focus is on this pane, as its focus events tell. */
    private var readerFocused = false

    private fun describe() {
        if (!readerFocused || captionWords == null) saidWords = captionWords
        val label = spokenLabel
        val said = label?.let { inputTargetSaid(it, saidWords) }
        if (contentDescription?.toString() != said) contentDescription = said
    }

    private fun readerFocus(eventType: Int) {
        when (eventType) {
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> readerFocused = true
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED -> {
                readerFocused = false
                describe()
            }
        }
    }

    // The focus comes with the one and goes with the other ([View.requestAccessibilityFocus], [View.clearAccessibilityFocus]).
    override fun sendAccessibilityEvent(eventType: Int) {
        readerFocus(eventType)
        super.sendAccessibilityEvent(eventType)
    }

    override fun sendAccessibilityEventUnchecked(event: AccessibilityEvent) {
        readerFocus(event.eventType)
        super.sendAccessibilityEventUnchecked(event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (preview || block.isEmpty()) return
        info.isClickable = true
        info.isLongClickable = true
        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, "Read terminal text"))
        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
            io.github.yhzion.velo.R.id.focus_terminal_pane, "Make input target"))
        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, "Show text tools"))
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (preview || block.isEmpty()) return false
        when (action) {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK -> onRead()
            io.github.yhzion.velo.R.id.focus_terminal_pane -> onTap()
            android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                if (!attached) return false
                dropFinger()
                return selection.open(width / 2f, height / 2f)
            }
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    var onCopySelection: () -> Unit = {}
    /** Opens a link that a tap or the text tools' Open link chose ([linkTap]); the workspace sets it. */
    /** A link tapped or chosen from the menu; the second argument runs when the link names no file. */
    internal var onLink: (LinkTap, () -> Unit) -> Unit = { _, _ -> }
    var onPasteSelection: () -> Unit = {}
    var onTextFocus: () -> Unit = {}
    /** A finger went down on this pane. */
    var onFinger: () -> Unit = {}
    private var attached = false
    /** The surface went away with the app (screen off, another app in front), not with the pane. */
    private var away = false
    private val selection = PaneSelection(this, conn)
    private enum class FingerMode { Normal, Word, Grip, Pointer, Ignored }
    private var fingerMode = FingerMode.Ignored
    private var surfaceW = 0
    private var surfaceH = 0
    private val reportFit = Runnable { if (attached && !preview && block.isNotEmpty()) conn.fit(block) }
    private var fingerX = 0f
    private var fingerY = 0f
    private val finger = FirstFinger()
    /** Counts a mouse's or a trackpad's presses into clicks: two a word, three a line. */
    private val clicks = ClickCount(ViewConfiguration.getDoubleTapTimeout().toLong()) { ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat() }
    /** The clicks of the pointer's press now down. */
    private var pointerClicks = 1
    /** A drag held past the top or the bottom scrolls a row at a time ([edgeScroll]) while this is set. */
    private var edgeScrolling = false
    /** One row of a drag held past an edge: the view moves into the history and the selection goes on where the pointer is. */
    private val edgeScroll: Runnable = Runnable {
        if (fingerMode != FingerMode.Pointer || block.isEmpty()) return@Runnable stopEdgeScroll()
        if (follow(conn.pointerSelect(block, PointerStep.Scroll, fingerX, fingerY, pointerClicks, false)).scrolls)
            postDelayed(edgeScroll, EDGE_SCROLL_MS)
        else edgeScrolling = false
    }
    private val fingerAlone = Runnable { useFinger() }
    /** What a tap does with the link the finger now down went down on; null off a link. */
    private var pressedLink: LinkTap? = null
    /** The pane underlines a link ([HostConnection.markLink]) until [unmarkLink] runs. */
    private var linkMarked = false
    /** Keeps the second tap of a double tap on a link from opening it again. */
    private val linkTaps = LinkTapGate(ViewConfiguration.getDoubleTapTimeout().toLong())
    private val unmarkLink = Runnable {
        if (linkMarked && block.isNotEmpty()) conn.unmarkLink(block)
        linkMarked = false
    }

    init {
        holder.addCallback(this)
        // Draw only the grips in the window, above the terminal's separate surface.
        setWillNotDraw(false)
        setZOrderOnTop(false)
        // After setZOrderOnTop: that call sets the same layer and would undo this one.
        setZOrderMediaOverlay(floating)
    }

    /**
     * The one place that tells the core what this pane's surface is: a preview, shown, or
     * ([back]) shown again as it was before its preview, before the app left the screen or
     * before the app covered the workspace.
     */
    private fun attach(back: Boolean = false) {
        if (!attached || block.isEmpty()) return
        // The surface's own size: a tab that is scaled for the overview keeps full-size surfaces.
        when {
            preview -> conn.preview(block, holder.surface, surfaceW, surfaceH)
            back -> conn.resume(block, holder.surface, surfaceW, surfaceH)
            else -> conn.surface(block, holder.surface, surfaceW, surfaceH)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        selection.draw(canvas)
    }

    /** The layer is hidden for a still of the pane ([hold]); the surface stays. */
    internal var held = false
        private set

    /**
     * Hides the pane's layer while the overview's row moves ([on]), or shows it again; a still of the pane is drawn in its
     * place ([PaneStill]). The surface stays, and so does what the core draws in it: it follows the view's attachment
     * while the layer is hidden, not its visibility (API 34). Shown again, the layer has the core's last frame. False when
     * nothing changed: the device has no such surface, or the layer already was as asked.
     */
    internal fun hold(on: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || held == on) return false
        held = on
        if (on) {
            // The lifecycle first: made invisible with the default one, the surface would go.
            setSurfaceLifecycle(SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
            visibility = INVISIBLE
        } else {
            visibility = VISIBLE
            setSurfaceLifecycle(SURFACE_LIFECYCLE_DEFAULT)
        }
        return true
    }

    /** How many frames the pane's surfaces have taken ([HostConnection.swaps]); -1 for no pane. */
    internal fun swaps(): Long = if (block.isEmpty()) -1 else conn.swaps(block)

    /** The size of a still at [scale] of the view's size ([still]). */
    internal fun stillSize(scale: Float): Pair<Int, Int> =
        (width * scale).roundToInt().coerceIn(1, maxOf(width, 1)) to (height * scale).roundToInt().coerceIn(1, maxOf(height, 1))

    /** A copy of what the surface shows, [scale] of the view's size; null when it has no frame yet or goes meanwhile. */
    internal suspend fun still(scale: Float): android.graphics.Bitmap? {
        val main = handler
        if (!attached || main == null || width <= 0 || height <= 0) return null
        val (w, h) = stillSize(scale)
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val ok = suspendCancellableCoroutine { next ->
            try {
                PixelCopy.request(this, bitmap, { result -> if (next.isActive) next.resume(result == PixelCopy.SUCCESS) }, main)
            } catch (e: IllegalArgumentException) {
                // The surface went away between the check and the request.
                next.resume(false)
            }
        }
        return bitmap.takeIf { ok }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        // The app leaves the screen: the surface goes with the window, as it does when no still holds it, and the pane is
        // suspended ([surfaceDestroyed]). Before Android's own handling, which then finds the default lifecycle.
        if (visibility != VISIBLE) hold(false)
        super.onWindowVisibilityChanged(visibility)
    }

    override fun onDetachedFromWindow() {
        dropFinger()
        super.onDetachedFromWindow()
    }

    /**
     * The display's full rate, in frames a second, which the surface asks for while its history moves (#655). Read
     * at each start of a move, so a fold or a mode switch since is followed. A test sets it.
     */
    internal var displayRate: () -> Float = { display?.let { fullFrameRate(it.mode, it.supportedModes) } ?: StillFrameRate }
    /** Where the surface's rate goes: the surface itself, while it is valid. Robolectric's holder has no surface. */
    internal var frameRateSink: (Float) -> Unit = { rate ->
        holder.surface?.takeIf { it.isValid }?.setFrameRate(rate, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
    }
    private val frameRate = PaneFrameRate({ displayRate() }, { frameRateSink(it) })

    /** The frames the pane had drawn when this view's surface arrived (#532): the surface holds none of them, and a pane
     *  that had drawn before is covered until the core presents past this count on this surface. -1 while it holds none. */
    internal var arrivalSwaps = -1L
        private set

    /** Whether the view holds a surface now: a wait for the pane's frames on it is void without one, and the surface's
     *  next arrival tells the wait anew ([arrivalSwaps], #532). */
    internal val surfacePresent: Boolean
        get() = attached

    /** Told when [arrivalSwaps] is set, so the pane's cover can wait for a frame that went to this surface. */
    internal var onArrivalSwaps: (Long) -> Unit = {}

    override fun surfaceCreated(h: SurfaceHolder) {
        // A new surface has no rate until it is asked: 60 while the history is still (#440), the display's while it moves.
        frameRate.surface()
    }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
        // The core sizes a terminal when its pane is first shown. A later size (keyboard,
        // rotation, fold, split) only moves the surface, until it has stayed for a moment.
        // A preview asks for nothing: shown again, the core fits it by itself.
        val resized = attached && (w != surfaceW || hgt != surfaceH)
        if (resized) dropFinger()
        // A surface that comes, not one that changed its size.
        val arrived = !attached
        attached = true
        surfaceW = w
        surfaceH = hgt
        // Before the core is told of the surface: what the pane presents from here on went to
        // this one, and this one holds no frame of the pane yet (#532).
        if (arrived && block.isNotEmpty()) {
            arrivalSwaps = conn.swaps(block)
            onArrivalSwaps(arrivalSwaps)
        }
        // The view is new when the pane is back from under a cover: the cover knows of the pane.
        val covered = arrived && block.isNotEmpty() && conn.cover.returns(block)
        // So is a view made for a tab the overview comes back to (the sidebar covered the panes
        // while the overview closed): it was never a preview, and [returns] says so instead. The
        // core takes nothing only for a pane that was shown before and has not been hidden since.
        val back = away || covered || (arrived && !preview && returns)
        away = false
        attach(back)
        if (resized && !preview && block.isNotEmpty()) {
            removeCallbacks(reportFit)
            postDelayed(reportFit, FIT_DELAY_MS)
        }
    }
    override fun surfaceDestroyed(h: SurfaceHolder) {
        attached = false
        removeCallbacks(reportFit)
        dropFinger()
        if (block.isEmpty()) return
        // Android takes every surface when the app leaves the screen. That is no change to
        // the pane: back on the screen it is shown as it was, and takes no terminal.
        away = !appOnScreen()
        if (away) conn.suspend(block) else gone(block)
    }

    /**
     * The surface of the pane [of] went away while the app is on the screen: this view goes.
     * Where the app's own sidebar or screen covers the workspace that closes no pane. One that
     * was shown is suspended, as when the app leaves the screen, and its next view shows it
     * again without a take ([PaneCover]). So is a preview under the cover: the pane it drew
     * was shown before the overview opened, and the overview closed on its tab shows it as it
     * was ([returns]).
     */
    private fun gone(of: String) {
        stopFling()
        val covered = if (preview) conn.cover.covering else conn.cover.leaves(of)
        if (covered) conn.suspend(of) else conn.surface(of, null, 0, 0)
    }

    /** False from the moment the activity stops or its window is hidden, so before the surface goes. */
    private fun appOnScreen(): Boolean = windowVisibility == View.VISIBLE &&
        findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false

    /** The finger is this pane's (it stayed or lifted alone): the terminal follows this device. */
    private fun useFinger() {
        removeCallbacks(fingerAlone)
        val (dx, dy) = finger.alone() ?: return
        conn.touched(block)
        if (dx != 0f || dy != 0f) conn.pan(block, dx, dy, fingerX, fingerY)
    }

    /** The fling a flick left, coasting on this view; null while none runs. */
    private var fling: ScrollFling? = null
    /** The frame the coast last stood at, in uptime ms. */
    private var flingAt = 0L

    /** One frame of a let go fling: the pane pans by its step at the place of the last move, and the next frame follows while it moves. */
    private val coast: Runnable = Runnable {
        val f = fling ?: return@Runnable
        val now = SystemClock.uptimeMillis()
        val dt = (now - flingAt) / 1000f
        flingAt = now
        val (dx, dy) = f.step(dt)
        if (dx != 0f || dy != 0f) conn.pan(block, dx, dy, fingerX, fingerY)
        if (f.moving) postOnAnimation(coast) else stopFling()
    }

    /** The pane coasts on [f]: a frame at a time, from the next one, at the display's full rate while it moves. */
    private fun startFling(f: ScrollFling) {
        fling = f
        flingAt = SystemClock.uptimeMillis()
        if (f.moving) frameRate.move(true)
        postOnAnimation(coast)
    }

    /** The fling stops: a press, the gesture not this pane's, the pane a preview, the view gone. */
    private fun stopFling() {
        fling = null
        removeCallbacks(coast)
        frameRate.move(false)
    }

    /** The gesture is not this pane's (more fingers, the overview): nothing of it is left. */
    private fun dropFinger() {
        stopFling()
        removeCallbacks(fingerAlone)
        releaseLink()
        finger.joined()
        taps?.cancel()
        fingerMode = FingerMode.Ignored
        cancelDetector()
        stopEdgeScroll()
        selection.close()
    }

    /** A finger went down at ([x], [y]): a link there that a tap opens is underlined while it stays. */
    private fun pressLink(x: Float, y: Float) {
        removeCallbacks(unmarkLink)
        unmarkLink.run()
        val tap = conn.linkAt(block, x, y)?.let(::linkTap)
        pressedLink = tap
        if (tap != null) linkMarked = conn.markLink(block, x, y)
    }

    /** The finger is no longer on its link. After a tap the line stays a moment so the link reads as the one opened. */
    private fun releaseLink(afterTap: Boolean = false) {
        pressedLink = null
        removeCallbacks(unmarkLink)
        if (afterTap && linkMarked) postDelayed(unmarkLink, LINK_MARK_MS) else unmarkLink.run()
    }

    /** Where the finger went down, for a tap the detector does not check ([tapped]). */
    private var downX = 0f
    private var downY = 0f
    /** The finger now down moved further than a tap: it is no tap, whatever the detector says. */
    private var movedOff = false

    /** The finger at ([x], [y]) is further from where it went down than a tap goes. */
    private fun offTap(x: Float, y: Float): Boolean {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        val dx = x - downX
        val dy = y - downY
        return dx * dx + dy * dy > slop * slop
    }

    /**
     * A tap outside the grips dismisses the tools without opening the keyboard. Other taps
     * participate in the normal tap run. The detector doesn't check slop on double-tap up.
     */
    private fun tapped(e: MotionEvent) {
        if (selection.active) {
            taps?.cancel()
            selection.close()
            return
        }
        // Moved off at any point, its up included: a drag, also one the detector keeps as a double tap's.
        if (movedOff || offTap(e.x, e.y)) return taps?.cancel() ?: Unit
        // A tap on a link opens it, in a program that takes the mouse too: the program would open it
        // on the remote, where nobody sees it. The pane takes no focus and no keyboard for it.
        pressedLink?.let { link ->
            taps?.cancel()
            releaseLink(afterTap = true)
            // A path may name no file on the remote: the server says so, and the tap is then the
            // pane's after all, a moment late.
            val x = e.x
            val y = e.y
            val at = e.eventTime
            val tapped = block
            val wasPreview = preview
            if (linkTaps.take(e.eventTime)) onLink(link) {
                // Only while the tap still means what it did: on this pane, as shown, not long after.
                if (isAttachedToWindow && block == tapped && preview == wasPreview && SystemClock.uptimeMillis() - at < LATE_TAP_MS)
                    paneTap(x, y, at)
            }
            return
        }
        paneTap(e.x, e.y, e.eventTime)
    }

    private fun paneTap(x: Float, y: Float, at: Long) {
        // A program that takes the mouse (opencode, htop, Claude Code) gets the tap as a click at
        // its cell: its buttons and rows work by touch. Focus is requested before the click.
        // Tap gestures count in such a pane too (#307): the click is part of the
        // single, which waits for a second tap and is not made when the taps become a key.
        val tapped = block
        val single: () -> Unit = {
            onTap()
            conn.click(tapped, x, y)
        }
        if (taps?.tap(conn to block, at, single) != true) single()
    }

    private val gestureListener = object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            // A fling the pane let go: the press catches it before anything else.
            stopFling()
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tapped(e)
            return true
        }
        // The detector takes the second tap of two quick ones as a double tap and gives it no
        // onSingleTapUp: its moves and its up come here.
        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) tapped(e)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (fingerMode != FingerMode.Normal || e2.pointerCount > 1) return false
            selection.close()
            taps?.cancel()
            // onScroll reports previous − current; the core wants how far the finger moved.
            finger.drag(-dx, -dy)?.let { (x, y) ->
                frameRate.move(true)
                conn.pan(block, x, y, e2.x, e2.y)
            }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            // A flick on a panning pane, one finger's: the terminal keeps the finger's speed and coasts on it.
            if (fingerMode != FingerMode.Normal || e2.pointerCount > 1) return false
            startFling(ScrollFling(vx, vy, resources.displayMetrics.density))
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (fingerMode != FingerMode.Normal) return
            taps?.cancel()
            releaseLink()
            useFinger()
            fingerMode = FingerMode.Word
            if (haptics) performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            selection.open(e.x, e.y)
        }
    }
    /** Its touch slop is in px at the density it was made with: a new display size makes it again. */
    private var gestures = GestureDetector(context, gestureListener)
    private var gestureDensity = resources.configuration.densityDpi

    private fun cancelDetector() {
        val now = android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0).also { gestures.onTouchEvent(it) }.recycle()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val density = newConfig.densityDpi
        if (density == gestureDensity) return
        gestureDensity = density
        // A gesture under way ends with the old detector: its long press must not fire later.
        dropFinger()
        gestures = GestureDetector(context, gestureListener)
    }

    /** A secondary click: the text tools at the pointer, over the selection as it is. The program gets nothing. */
    private fun pointerMenu(event: MotionEvent): Boolean {
        onFinger()
        stopFling()
        taps?.cancel()
        releaseLink()
        clicks.reset()
        fingerMode = FingerMode.Ignored
        selection.menu(event.x, event.y)
        return true
    }

    /** The primary button of a mouse or a trackpad went down: a selection begins, or a click when it moves no further than a tap. */
    private fun pointerPress(event: MotionEvent): Boolean {
        onFinger()
        stopFling()
        removeCallbacks(fingerAlone)
        taps?.cancel()
        cancelDetector()
        downX = event.x
        downY = event.y
        movedOff = false
        fingerMode = FingerMode.Pointer
        // A click on a link opens it, as a tap does; a click while the text tools are open only closes them.
        if (selection.active) releaseLink() else pressLink(event.x, event.y)
        pointerClicks = clicks.press(event.eventTime, event.x, event.y)
        val shift = event.metaState and KeyEvent.META_SHIFT_ON != 0
        val answer = conn.pointerSelect(block, PointerStep.Press, event.x, event.y, pointerClicks, shift)
        if (answer.selected) {
            releaseLink()
            selection.adopt()
        }
        return true
    }

    /** The pointer's moves and release after [pointerPress]. */
    private fun pointerMoves(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                // Within a tap's reach it is still a click: no drag is made of it.
                if (!movedOff && !offTap(event.x, event.y)) return true
                if (!movedOff) {
                    movedOff = true
                    releaseLink()
                    clicks.reset()
                }
                val answer = follow(conn.pointerSelect(block, PointerStep.Drag, event.x, event.y, pointerClicks, false))
                if (!answer.scrolls) stopEdgeScroll()
                else if (!edgeScrolling) {
                    edgeScrolling = true
                    postDelayed(edgeScroll, EDGE_SCROLL_MS)
                }
            }
            MotionEvent.ACTION_UP -> {
                stopEdgeScroll()
                fingerMode = FingerMode.Ignored
                val answer = conn.pointerSelect(block, PointerStep.Release, event.x, event.y, pointerClicks, false)
                when {
                    answer.selected -> {
                        releaseLink()
                        selection.adopt()
                    }
                    // A plain click: a tap, as a finger's, and the terminal follows this device.
                    !movedOff -> {
                        conn.touched(block)
                        tapped(event)
                    }
                    // A drag that ended on its press's cell selects nothing, and ends a selection there was.
                    else -> selection.close()
                }
            }
        }
        return true
    }

    /** The selection a pointer's step made is the text tools' range; one that left none ends it. */
    private fun follow(answer: PointerAnswer): PointerAnswer {
        if (answer.selected) selection.adopt() else if (selection.active) selection.close()
        return answer
    }

    private fun stopEdgeScroll() {
        edgeScrolling = false
        removeCallbacks(edgeScroll)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (preview || block.isEmpty() || !attached) return false
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.pointerCount > 1) {
            // A press after a gesture taken away starts a new run of clicks. Only here: a resize also drops the
            // finger, and the soft keyboard a double click's first click shows must not split that double click.
            clicks.reset()
            dropFinger()
            return true
        }
        if (fingerMode == FingerMode.Ignored && event.actionMasked != MotionEvent.ACTION_DOWN) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) when (pointerButton(event)) {
            PointerButton.Secondary -> return pointerMenu(event)
            // A press on a grip moves it, as a finger's does.
            PointerButton.Primary -> if (!selection.hits(event.x, event.y)) return pointerPress(event)
            null -> Unit
        }
        if (fingerMode == FingerMode.Pointer) {
            fingerX = event.x
            fingerY = event.y
            return pointerMoves(event)
        }
        fingerX = event.x
        fingerY = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onFinger()
                downX = event.x
                downY = event.y
                movedOff = false
                if (selection.grab(event.x, event.y)) {
                    taps?.cancel()
                    fingerMode = FingerMode.Grip
                    return true
                }
                fingerMode = FingerMode.Normal
                // A tap while the text tools are open only closes them.
                if (selection.active) releaseLink() else pressLink(event.x, event.y)
                if (event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                    taps?.down(conn to block, event.eventTime, event.x, event.y)
                } else taps?.cancel()
                // It may be the first of several fingers: the terminal hears of it once it is alone.
                finger.down()
                postDelayed(fingerAlone, ViewConfiguration.getTapTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (!movedOff && offTap(event.x, event.y)) {
                // A drag, also one the detector keeps as a double tap's: the run ends unsent.
                movedOff = true
                taps?.cancel()
                releaseLink()
            }
            MotionEvent.ACTION_UP -> useFinger()
        }
        if (fingerMode == FingerMode.Word || fingerMode == FingerMode.Grip) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) {
                if (fingerMode == FingerMode.Grip) selection.move(event.x, event.y)
                else if (movedOff || offTap(event.x, event.y)) selection.extend(event.x, event.y)
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                selection.release()
                fingerMode = FingerMode.Ignored
                cancelDetector()
            }
            return true
        }
        gestures.onTouchEvent(event)
        // An up that was no tap (the detector saw a long hold or a fling) leaves no line behind.
        if (event.actionMasked == MotionEvent.ACTION_UP && pressedLink != null) releaseLink()
        // The finger left the history where it was, unless a fling carries it on.
        if (event.actionMasked == MotionEvent.ACTION_UP && fling == null) frameRate.move(false)
        return true
    }

    /**
     * A pointer's scroll over the pane (a mouse's wheel, or a trackpad where the platform reports the trackpad as a
     * mouse, #542), up and down or sideways (a tilt wheel, a trackpad's two-finger swipe, #550): the pane pans as under
     * a finger dragged that far, at the pointer's place, so the core's own rules say what the scroll is (history, a
     * wheel report to a program that takes the mouse, cursor keys on the alternate screen, a grid wider than the pane
     * for the sideways part). It goes to the core as a pointer's ([HostConnection.pointerScroll]), which keeps what is
     * not a row yet for the next one however late it comes (#554). The pane under the pointer scrolls; which pane takes
     * the keys does not change, and nothing tells the server this device is the one in use ([HostConnection.touched]).
     * As a finger's drag, it stops a fling, closes the text tools and ends a run of taps unsent: the program has moved
     * before a waiting single would click.
     * While a long press, a grip or a mouse's drag is choosing text the wheel moves nothing: the range keeps the rows it was chosen on.
     */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER))
            return super.onGenericMotionEvent(event)
        if (preview || block.isEmpty() || !attached) return false
        val configuration = ViewConfiguration.get(context)
        val dy = pointerScrollPx(event.getAxisValue(MotionEvent.AXIS_VSCROLL), configuration.scaledVerticalScrollFactor, height.toFloat())
        // A wheel turned right (a positive axis) shows later columns, as a finger dragged left does: the core takes the
        // finger's way. Zero stays zero, with no sign.
        val turned = pointerScrollPx(event.getAxisValue(MotionEvent.AXIS_HSCROLL), configuration.scaledHorizontalScrollFactor, width.toFloat())
        val dx = if (turned == 0f) 0f else -turned
        if (dx == 0f && dy == 0f) return false
        if (fingerMode == FingerMode.Word || fingerMode == FingerMode.Grip || fingerMode == FingerMode.Pointer) return true
        stopFling()
        selection.close()
        taps?.cancel()
        conn.pointerScroll(block, dx, dy, event.x, event.y)
        return true
    }

    private companion object {
        /** How long a surface keeps its size before the terminal is fitted to it. */
        const val FIT_DELAY_MS = 120L
        /** How long a tapped link stays underlined: long enough to see which one opened. */
        const val LINK_MARK_MS = 400L
        /** How late the server's "no file there" may come for a tap on a path to still be the pane's. */
        const val LATE_TAP_MS = 2000L
        /** How often a drag held past the top or the bottom scrolls a row. */
        const val EDGE_SCROLL_MS = 50L
    }
}

/** The button of a mouse or a trackpad that pressed (#651); null for a finger, a stylus, or another button alone. */
internal enum class PointerButton { Primary, Secondary }

internal fun pointerButton(event: MotionEvent): PointerButton? {
    if (event.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE && !event.isFromSource(InputDevice.SOURCE_MOUSE)) return null
    val buttons = event.buttonState
    return when {
        buttons and MotionEvent.BUTTON_SECONDARY != 0 -> PointerButton.Secondary
        // A trackpad's tap may come with no button at all: it is the primary one's.
        buttons and MotionEvent.BUTTON_PRIMARY != 0 || buttons == 0 -> PointerButton.Primary
        else -> null
    }
}

/**
 * Counts a pointer's presses into clicks (#651): a press within [timeoutMs] of the one before and [slopPx] of its place is
 * the run's next click, up to three (a line); any other press, or one after [reset], starts a new run at one.
 */
internal class ClickCount(private val timeoutMs: Long, private val slopPx: () -> Float) {
    private var count = 0
    private var lastAt = 0L
    private var lastX = 0f
    private var lastY = 0f

    fun press(at: Long, x: Float, y: Float): Int {
        val slop = slopPx()
        val dx = x - lastX
        val dy = y - lastY
        val next = count > 0 && at - lastAt in 0..timeoutMs && dx * dx + dy * dy <= slop * slop
        count = if (next) minOf(count + 1, 3) else 1
        lastAt = at
        lastX = x
        lastY = y
        return count
    }

    fun reset() {
        count = 0
    }
}

/** A keyboard paste ([keyboardTextIsPaste]) into [block] of [conn] that waits for the user: the dialog's [title] ([pasteQuestion]) and the [text]. */
internal class KeyboardPaste(val conn: HostConnection, val block: String, val title: String, val text: String)

/**
 * Invisible view that owns the soft keyboard. Committed text goes to `sendText`,
 * key events to `VeloCore.key`, both for the focused block of [connection]. A committed text
 * that is a paste follows the same rule as the pane's Paste action ([pasteTextIntoPane]).
 */
class TerminalInputView(context: Context) : View(context) {
    /** The focused block of [connection]; null while no pane of it is on screen, and while its input is paused ([paneInputPaused]). */
    var target: () -> String? = { null }
    /** The connection that owns [target]'s block; set together with it by the workspace drawing that connection. */
    var connection: HostConnection? = null
    /** Whether panes of [connection] are on screen while their input is paused ([io.github.yhzion.velo.ui.panesPaused]): a hardware key then goes nowhere. */
    var panesPaused: () -> Boolean = { false }
    /** Sticky modifier meta state from the key bar (e.g. Ctrl); consumed by the next key. */
    var stickyMeta: Int = 0
    /** Told after every key sent to a pane, with the sticky meta or without: the key bar's modifiers were used (#654). */
    var onStickyConsumed: () -> Unit = {}
    /** Opens the pane picker while the workspace has panes available for keyboard actions. */
    internal var onPaneMenuShortcut: (() -> Unit)? = null
    /** Opens the command palette while the workspace is shown and no other overlay is open. */
    internal var onPaletteShortcut: (() -> Unit)? = null
    internal var onPreviousPlaceShortcut: (() -> Unit)? = null
    internal var onNextPlaceShortcut: (() -> Unit)? = null
    /** Ctrl+Shift+Z: asks for what the person closed last back, while the workspace offers it (#631). */
    internal var onUndoCloseShortcut: (() -> Pair<ClosedNotice<HostConnection>, () -> Unit>?)? = null
    /** Ctrl+Alt+Shift+arrow: for a side, the move the workspace offers now, or null when that move is not possible. */
    internal var onMovePaneShortcut: ((PaneDirection) -> (() -> Unit)?)? = null
    /** Asks about a keyboard paste that the terminal would run line by line; null while nothing can ask, and the core then refuses it. */
    internal var onPasteQuestion: ((KeyboardPaste) -> Unit)? = null
    /** A tap gesture sends its key ([taps]): the workspace makes the finger feel it as a key bar key (#309). */
    internal var onTapKey: () -> Unit = {}
    /**
     * The app's run of tap gestures ([TapGestureInput]): it counts on the pane that takes keys
     * ([target], [connection]) and sends its key as the key bar's goes. The workspace sets its keys.
     */
    internal val taps = TapGestureInput<Pair<HostConnection, String>>(
        // The slop is read at each finger: a new display size changes it while the view stays.
        doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
        slopPx = { ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat() },
        post = { r, ms -> postDelayed(r, ms) },
        unpost = { removeCallbacks(it) },
        now = { android.os.SystemClock.uptimeMillis() },
    ).also { taps ->
        // The pane that takes keys now: none while an overlay, a window over the app, a cover or a
        // lost connection holds them.
        taps.target = { connection?.takeIf { workspaceAcceptsInput && hasWindowFocus() }?.let { c -> target()?.let { c to it } } }
        taps.send = { key ->
            key.keyCode?.let { code ->
                onTapKey()
                if (!finishBarComposition()) sendKey(code, 0, 0)
            }
        }
        taps.paneSelects = { (c, block) -> c.hasSelection(block) }
        // The focus that left the pane and came back ends its run, though the pane takes keys again.
        taps.moves = { (c, _) -> c.focusMoves }
    }

    /**
     * The workspace takes keys now (no overlay, cover or lost connection): when it stops, a run of
     * taps ends unsent, and a request for the keyboard is over.
     */
    var workspaceAcceptsInput = false
        set(value) {
            if (!value) {
                taps.cancel()
                endKeyboardRequest()
            }
            field = value
        }
    val acceptsFocusedInput: Boolean
        get() = workspaceAcceptsInput && hasFocus() && hasWindowFocus()

    private data class HardwarePress(
        val connection: HostConnection,
        val block: String,
        val stickyMeta: Int,
        val unicode: Int? = null,
    ) {
        fun send(event: KeyEvent) {
            val meta = event.metaState or stickyMeta
            connection.key(block, event.keyCode, meta, unicode ?: event.getUnicodeChar(meta), event.action)
        }
    }
    private val hardwarePresses = mutableMapOf<Pair<Int, Int>, HardwarePress>()
    private val hardwareDeadKey = HardwareDeadKey()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onCheckIsTextEditor() = true

    // The editors of the keyboard and of an accessibility input method. They write to the bound
    // pane ([editorConnection], [editorBlock]) as it is at each call, so a connection Android
    // keeps follows the pane. Replaced only when the keyboard's input restarts ([restartEditor]).
    private var editors: TerminalEditorState? = null
    // The editors while a window over the app has the focus: what they get waits for the focus.
    private var interruptedEditors: TerminalEditorState? = null
    private var activityResumed = false
    private var editorConnection: HostConnection? = null
    private var editorBlock: String? = null
    // Set when a keyboard paste is asked about: what the keyboard sends after it, before the
    // workspace shows the question and takes the keyboard, must not reach the terminal before it.
    private var pasteAsking = false
    private val keyboardRequest = KeyboardRequest()

    /**
     * Asks Android for the keyboard. The request stays open until the keyboard is up, and is
     * made again when Android starts the input anew before that ([KeyboardRequest]).
     */
    internal fun requestKeyboard() {
        // showSoftInput may start the input itself before it asks: that start is not a later one.
        keyboardRequest.ended()
        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(this, 0)
        keyboardRequest.asked(keyboardUp())
    }

    /** The keyboard is sent away, or the terminal is no longer the editor that takes the keys: an open request ends. */
    internal fun endKeyboardRequest() = keyboardRequest.ended()

    private fun keyboardUp() = rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        if (insets.isVisible(android.view.WindowInsets.Type.ime())) keyboardRequest.keyboardShown()
        return super.onApplyWindowInsets(insets)
    }

    private val accessibleEditor = TerminalAccessibilityEditor(this,
        active = { activityResumed && acceptsFocusedInput && editorConnection === connection && editorBlock != null && editorBlock == target() },
        insert = ::insertAccessibleText,
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = accessibleEditor

    override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        accessibleEditor.focusEvent(event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) {
            hardwareDeadKey.clear()
            forgetImeContext()
            cancelImeInterruption()
            endKeyboardRequest()
        }
        accessibleEditor.updateVisibility()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // A window over the workspace (a menu, a dialog, the system's) takes the keys: a run of taps ends,
        // and so does a request for the keyboard.
        if (!hasWindowFocus) {
            hardwareDeadKey.clear()
            taps.cancel()
            endKeyboardRequest()
        }
        // A deferred commit must be able to notify services from the visible input field.
        accessibleEditor.updateVisibility()
        if (hasWindowFocus) {
            interruptedEditors?.flushDeferred()
            interruptedEditors?.preeditHidden = false
            interruptedEditors = null
            editors?.preeditHidden = false
        } else {
            // The pane behind the window does not show what the keyboard composes there.
            editors?.preeditHidden = true
            if (hasFocus() && workspaceAcceptsInput && activityResumed) {
                forgetImeContext()
                interruptedEditors = editors
            }
        }
    }

    /** The editors take input again. Android starts the keyboard's input itself when the window gets the focus back. */
    internal fun onActivityResumed() {
        activityResumed = true
        accessibleEditor.updateVisibility()
    }

    /**
     * The editors stay open and refuse input until the resume, so the keyboard never holds a closed
     * one. What they compose and what waits behind another window is discarded, not sent.
     */
    internal fun onActivityPaused() {
        activityResumed = false
        hardwareDeadKey.clear()
        taps.cancel()
        endKeyboardRequest()
        cancelImeInterruption()
        editors?.discardDeferred()
        accessibleEditor.invalidateTarget()
    }

    private fun cancelImeInterruption() {
        interruptedEditors?.discardDeferred()
        interruptedEditors = null
    }

    internal fun forgetImeContext() {
        editors?.forgetContext()
    }

    private fun insertAccessibleText(text: String): Boolean {
        val destination = connection ?: return false
        val block = target() ?: return false
        val session = destination.state.session ?: return false
        if (destination.composerRunning || text.any { Character.isISOControl(it) && it !in "\n\t" }) return false
        if (text.none { it in "\n\t" }) {
            retireComposition()
            return text.isEmpty() || sendFieldText(destination, block, text)
        }
        val epoch = destination.composerTarget(session, block, requirePaste = true)
        if (epoch == 0L) return false

        // The worker rechecks paste mode before writing. Retire preedit only for an
        // admitted send, before the IME can submit its old candidate a second time.
        val accepted = destination.sendComposer(session, block, text, null, null, epoch) { error ->
            if (error != null) destination.error = error.message
            else if (destination.state.session == session) notifyFieldChange(destination, block)
        }
        if (accepted) retireComposition()
        return accepted
    }

    internal fun disconnectInput() {
        workspaceAcceptsInput = false
        hardwareDeadKey.clear()
        connection = null
        target = { null }
        panesPaused = { false }
        onPaneMenuShortcut = null
        onPaletteShortcut = null
        onPreviousPlaceShortcut = null
        onNextPlaceShortcut = null
        onUndoCloseShortcut = null
        onMovePaneShortcut = null
        onPasteQuestion = null
        onTapKey = {}
        refreshEditorTarget()
    }

    /**
     * Binds the editors to the pane that takes the keys now, or to none. The editors stay open
     * and follow it: Android's connections to them are kept, and write to nothing while no pane
     * is bound. A composition was for the pane before: it is retired ([retireComposition]).
     */
    internal fun refreshEditorTarget() {
        val block = if (workspaceAcceptsInput) target() else null
        if (editorConnection === connection && editorBlock == block) return
        hardwareDeadKey.clear()
        // The workspace has taken the keys, or the pane that asked is left: the question holds the paste now.
        pasteAsking = false
        // Before the binding changes: the pane before still shows the composition that is dropped here.
        retireComposition()
        editorConnection = connection
        editorBlock = block
        accessibleEditor.invalidateTarget()
    }

    /**
     * The bound pane changes, or gets text from elsewhere. A composition the editors hold
     * ([holdsTerminalComposition]) is dropped, not sent, and the keyboard's input restarts so
     * that the keyboard forgets it. Without one the editors and Android's connections to them
     * stay: only the character the keyboard reads before its cursor is no longer there, and the
     * keyboard is told so.
     */
    private fun retireComposition() {
        if (editors?.holdsComposition() == true) restartEditor() else forgetImeContext()
    }

    /**
     * Closes the editors and restarts the keyboard's input: the keyboard forgets the composition
     * it holds, and its next key starts afresh. Called only to retire such a composition: one the
     * editors hold when the pane changes or gets text from elsewhere ([retireComposition]), one
     * that a key of the app has just sent ([finishBarComposition]), or one that an armed modifier
     * took as its key before it reached the editors ([sendArmedKey]).
     */
    private fun restartEditor() {
        cancelImeInterruption()
        editors?.close()
        editors = null
        if (hasFocus()) context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.restartInput(this)
    }

    /**
     * Sends what the keyboard is composing before a key of the bar or a hardware key, and
     * restarts the keyboard's input: the keyboard still holds that composition. True while a
     * paste waits for its question ([pasteTextIntoPane]), whether this composition or a commit
     * just before it asked: the key then waits with it and the caller does not send it.
     */
    fun finishBarComposition(): Boolean {
        if (pasteAsking) return true
        if (editors?.composing?.finishBeforeExternalKey() != true) return false
        restartEditor()
        return pasteAsking
    }

    /**
     * Text from a pane's menu or its selection is about to go to the pane. What the keyboard
     * composes goes first, as before a key of the bar ([finishBarComposition]), and the keyboard
     * starts afresh: letters it streamed (#18) would otherwise be edited after the paste, erasing
     * it. An editor that cannot send now (a window over the app) has its composition retired.
     * True while a paste waits for its question: the caller does not paste then.
     */
    fun finishCompositionBeforePaste(): Boolean {
        if (finishBarComposition()) return true
        retireComposition()
        return false
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_SEND
        // A keyboard offers its images only for the types declared here (#160).
        declareKeyboardContent(outAttrs)
        // Android starts the input anew and has dropped a request it had not answered (#299). Asked
        // again once this start is made: a request from inside it would be dropped with the first.
        if (keyboardRequest.open) post {
            if (keyboardRequest.inputStarted(keyboardUp(), acceptsFocusedInput)) requestKeyboard()
        }
        // A new connection joins the live editors, which follow the bound pane ([refreshEditorTarget]).
        val state = editors ?: run {
            cancelImeInterruption()
            TerminalEditorState({ start, end ->
                // Also while no pane is bound: the editors stay through that time, and the keyboard
                // has to learn that the character it typed is no longer before its cursor.
                if (hasFocus() && hasWindowFocus() && activityResumed) {
                    context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        ?.updateSelection(this, start, end, -1, -1)
                }
            }, preeditShown = { text ->
                if (text.isNotEmpty()) hardwareDeadKey.clear()
                boundPane { host, block -> host.preedit(block, text) }
            }).also {
                it.preeditHidden = !hasWindowFocus()
                editors = it
            }
        }
        val preedit = state.preedit
        outAttrs.initialSelStart = android.text.Selection.getSelectionStart(preedit).coerceAtLeast(0)
        outAttrs.initialSelEnd = android.text.Selection.getSelectionEnd(preedit).coerceAtLeast(0)
        // Read at each call: the editor writes to the pane bound then, and to nothing while none is.
        fun bound() = !pasteAsking && editors === state && workspaceAcceptsInput && hasFocus() &&
            editorConnection != null && editorConnection === connection && editorBlock != null && editorBlock == target()
        return TerminalEditor(this,
            accepts = { bound() && hasWindowFocus() && activityResumed },
            interrupted = { state === interruptedEditors && bound() && activityResumed },
            state = state,
            commit = ::emitText,
            finish = { text -> boundPane { host, block -> sendFieldText(host, block, text) } },
            key = { code -> sendKey(code, 0, if (code == KeyEvent.KEYCODE_ENTER) 13 else 0) },
            forward = { event -> boundPane { host, block -> forward(event, host, block) } },
            armedKey = ::sendArmedKey,
            plainInput = { stickyMeta == 0 },
            paste = { text -> boundPane { host, block -> pasteTextIntoPane(host, block, text) } },
            latinFinal = { keyboardLatinIsFinal(keyboardLanguage()) },
            content = ::pasteKeyboardContent,
        )
    }

    /**
     * An image the keyboard inserts (#160), from its clipboard strip for example, goes to the bound
     * pane as a file from the clipboard does (#109): the server types its path, without Enter.
     * True when the paste started. False, and nothing sent, for content without a `content:` URI,
     * with no pane bound, while a paste waits for its question, when the read grant is refused, and
     * when the paste is refused at once (another send). The grant lasts until the file is read.
     */
    private fun pasteKeyboardContent(info: InputContentInfo, flags: Int): Boolean {
        val host = editorConnection
        val block = editorBlock
        val bound = host != null && block != null
        if (!keyboardContentAccepted(info.contentUri.scheme, bound) || host == null || block == null) return false
        // What the keyboard composes goes first, as before the other pastes.
        if (finishCompositionBeforePaste()) return false
        val granted = flags and InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0
        if (granted) {
            try {
                info.requestPermission()
            } catch (_: Exception) {
                host.error = REFUSED
                return false
            }
        }
        val file = keyboardContentFile(info.contentUri, info.description)
        return pasteClipboardFile(context, host, block, file, onReadDone = { if (granted) info.releasePermission() })
    }

    /**
     * The language of the keyboard's current subtype, null when it names none. Read for each
     * letter that would stream (#18): a keyboard switches its language without a new connection.
     */
    private fun keyboardLanguage(): String? {
        val subtype = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.currentInputMethodSubtype ?: return null
        @Suppress("DEPRECATION") // The tag is empty for a subtype declared with a locale string only.
        return subtype.languageTag.ifEmpty { subtype.locale }
    }

    /** Runs [action] for the pane the editors are bound to ([refreshEditorTarget]): nothing while none is bound. */
    private inline fun boundPane(action: (HostConnection, String) -> Unit) {
        val host = editorConnection ?: return
        val block = editorBlock ?: return
        action(host, block)
    }

    /**
     * Shared by keyboard and clipboard paste: the core frames text for bracketed paste; unsafe
     * unbracketed text must be confirmed. Without a confirmation handler the core refuses it.
     */
    internal fun pasteTextIntoPane(destination: HostConnection, block: String, text: String) {
        hardwareDeadKey.clear()
        forgetImeContext()
        val title = pasteQuestion(text, destination.bracketedPaste(block))
        val ask = onPasteQuestion
        if (title == null || ask == null) return sendPanePaste(destination, block, text, confirmed = false)
        pasteAsking = true
        ask(KeyboardPaste(destination, block, title, text))
    }

    internal fun sendPanePaste(destination: HostConnection, block: String, text: String, confirmed: Boolean) {
        if (destination.paste(block, text, confirmed) && text.isNotEmpty()) notifyFieldChange(destination, block)
    }

    /**
     * The question about a keyboard paste was answered or ended: the pane takes the keyboard's
     * input again. Nothing restarts here: a composition that a key of the app ended as a paste
     * was retired with that key ([finishBarComposition]).
     */
    internal fun pasteAnswered() {
        pasteAsking = false
    }

    /** Macro steps own their modifiers. Leave the bar latch alone for the next ordinary key. */
    internal fun sendMacro(host: HostConnection, steps: List<io.github.yhzion.velo.MacroStep>): Boolean {
        hardwareDeadKey.clear()
        val block = target() ?: return false
        val session = host.state.session ?: return false
        // A key bar tap doesn't require the hidden IME view to have keyboard focus.
        fun writable() = activityResumed && workspaceAcceptsInput && hasWindowFocus() && !pasteAsking &&
            connection === host && editorConnection === host && editorBlock == block && target() == block &&
            host.connected && !host.composerRunning && host.state.session == session
        if (!writable()) return false
        val epoch = host.composerTarget(session, block)
        if (epoch == 0L || finishBarComposition()) return false
        forgetImeContext()
        return dispatchMacro(steps, { writable() && host.composerTarget(session, block) == epoch },
            text = { host.sendText(block, it) },
            key = { code, meta, unicode, action -> host.key(block, code, meta, unicode, action) })
    }

    fun sendText(text: String) {
        forgetImeContext()
        emitText(text)
    }

    private fun emitText(text: String) {
        hardwareDeadKey.clear()
        val block = target() ?: return
        val a = connection ?: return
        if (stickyMeta != 0 && text.codePointCount(0, text.length) == 1) {
            val cp = text.codePointAt(0)
            val code = KeyEvent.keyCodeFromString("KEYCODE_" + text.uppercase()).takeIf { it != KeyEvent.KEYCODE_UNKNOWN } ?: 0
            val shifted = if (stickyMeta and KeyEvent.META_SHIFT_ON != 0) {
                val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                val key = map.getEvents(text.toCharArray())?.firstOrNull {
                    it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode)
                }
                key?.let { map.get(it.keyCode, it.metaState or KeyEvent.META_SHIFT_ON) }
                    ?.takeIf { it > 0 } ?: Character.toUpperCase(cp)
            } else cp
            sendKey(code, stickyMeta, shifted)
            return
        }
        sendFieldText(a, block, text)
    }

    private fun sendFieldText(host: HostConnection, block: String, text: String): Boolean {
        hardwareDeadKey.clear()
        if (!host.sendText(block, text)) return false
        if (text.isNotEmpty()) notifyFieldChange(host, block)
        // Typed with no modifier waiting, it is a key between two taps of one: the next tap is a first tap (#654). Text
        // that goes plain while one waits leaves it waiting, as before.
        if (text.isNotEmpty() && stickyMeta == 0) consumeStickyMeta()
        return true
    }

    // A paste may finish after a question or in a worker. Never announce it on another pane.
    private fun notifyFieldChange(host: HostConnection, block: String) {
        if (host === editorConnection && block == editorBlock) accessibleEditor.textSubmitted()
    }

    fun sendKey(keyCode: Int, meta: Int, unicode: Int) {
        hardwareDeadKey.clear()
        forgetImeContext()
        val block = target() ?: return
        val a = connection ?: return
        val m = meta or stickyMeta
        a.key(block, keyCode, m, unicode, KeyEvent.ACTION_DOWN)
        a.key(block, keyCode, m, unicode, KeyEvent.ACTION_UP)
        consumeStickyMeta()
    }

    /**
     * With Ctrl or Alt of the key bar armed, [text] the keyboard composes — one jamo of the
     * two-set Korean layout or one Latin letter — is sent as that modifier with the Latin key
     * of its place ([armedLatinKey]): Ctrl with the Korean C key is Ctrl+C, and so is the c a predicting
     * English keyboard composes. True when it was sent. The keyboard still holds the text as
     * its composition, so the editor is restarted and the next key starts afresh.
     */
    private fun sendArmedKey(text: String): Boolean {
        val key = armedLatinKey(text, stickyMeta) ?: return false
        // The armed modifier takes the key of the jamo or the letter, as it takes a direct commit.
        sendText(key.toString())
        restartEditor()
        return true
    }

    internal fun dispatchHardwareKey(event: KeyEvent, terminalOwnsFocus: Boolean): Boolean {
        val key = event.deviceId to event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            hardwarePresses.remove(key)
            if (!terminalOwnsFocus) return false
            val destination = connection ?: return false
            val block = target() ?: return false
            forgetImeContext()
            // The key comes after the syllable the keyboard is still composing ([keyFlushesComposition]).
            val modifier = KeyEvent.isModifierKey(event.keyCode)
            if (keyFlushesComposition(modifier = modifier) && finishBarComposition()) return true
            withHardwareStickyMeta(stickyMeta, modifier, ::consumeStickyMeta) { meta ->
                val effectiveMeta = event.metaState or meta
                val raw = event.getUnicodeChar(effectiveMeta)
                val resolved = hardwareDeadKey.press(modifier, effectiveMeta, raw)
                // Pin dead-key and composed code points across repeat and release so releasing Shift
                // before the physical key still reports the dead accent on ACTION_UP (#910).
                val pinned = resolved.takeIf { resolved != raw || isDeadKeyUnicode(resolved) }
                val press = HardwarePress(destination, block, meta, pinned)
                hardwarePresses[key] = press
                press.send(event)
            }
            return true
        }

        // In a key chord, downTime can refer to a different key.
        val press = hardwarePresses[key] ?: return false
        when (event.action) {
            KeyEvent.ACTION_UP -> {
                hardwarePresses.remove(key)
                // Release the original pane even after a workspace switch.
                press.send(event)
            }
            KeyEvent.ACTION_DOWN -> {
                if (terminalOwnsFocus && press.connection === connection && press.block == target()) {
                    press.send(event)
                }
            }
        }
        return true
    }

    private fun forward(event: KeyEvent, destination: HostConnection, block: String) {
        if (event.action == KeyEvent.ACTION_DOWN) hardwareDeadKey.clear()
        val meta = event.metaState or stickyMeta
        destination.key(block, event.keyCode, meta, event.getUnicodeChar(meta), event.action)
        if (event.action == KeyEvent.ACTION_UP) consumeStickyMeta()
    }

    /**
     * A key went to the pane: the key bar lets its armed modifiers go and keeps the locked ones ([onStickyConsumed]).
     * Also with none armed, so that a modifier tapped after any key is a first tap again (#654).
     */
    private fun consumeStickyMeta() {
        stickyMeta = 0
        onStickyConsumed()
    }
}

/** Android gives the lengths on each side of the cursor separately. */
internal inline fun sendSurroundingDeletes(before: Int, after: Int, send: (Int) -> Unit) {
    repeat(before.coerceAtLeast(0)) { send(KeyEvent.KEYCODE_DEL) }
    repeat(after.coerceAtLeast(0)) { send(KeyEvent.KEYCODE_FORWARD_DEL) }
}

/** The rate a pane's surface asks for while its history is still (#440): a terminal shows what its program prints as well at 60 frames a second as at 120. */
internal const val StillFrameRate = 60f

/**
 * The fastest rate the display gives at the size of its [current] mode, of its [modes], in frames a second (#655). A
 * display whose rates are modes of their own (60 and 120 Hz) may run the slower one while panes ask for 60: the
 * fastest of them is asked for, not the current one. Modes of another size would change the resolution.
 */
internal fun fullFrameRate(current: android.view.Display.Mode, modes: Array<android.view.Display.Mode>): Float =
    modes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
        .fold(current.refreshRate) { fastest, mode -> maxOf(fastest, mode.refreshRate) }

/**
 * The rate a pane's surface asks for (#655): [StillFrameRate] while its history is still, and while a finger or a
 * fling moves it the display's full rate ([display]), never less than the still one. [ask] runs only when the rate
 * changes, never at each frame: a display of 60 frames a second is asked nothing more, and rates less than half a
 * frame a second apart are one rate, as 60.00002 is 60.
 */
internal class PaneFrameRate(private val display: () -> Float, private val ask: (Float) -> Unit) {
    private var moving = false
    /** The rate the surface was last asked for; 0 for a surface asked nothing yet. */
    private var asked = 0f

    /** The history moves ([on]) or is still again. */
    fun move(on: Boolean) {
        if (moving == on) return
        moving = on
        apply()
    }

    /** A new surface, which takes no rate of the one before. */
    fun surface() {
        asked = 0f
        apply()
    }

    private fun apply() {
        val rate = if (moving) maxOf(display(), StillFrameRate) else StillFrameRate
        if (sameRate(rate, asked)) return
        asked = rate
        ask(rate)
    }

    /** A 60 Hz panel need not report exactly 60, as 60.00002: rates less than half a frame a second apart are one. */
    private fun sameRate(a: Float, b: Float) = abs(a - b) < 0.5f
}
