package io.github.yhzion.velo.ui

import android.os.Build
import android.os.SystemClock
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.PaneJump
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
 * A tap on an image the program drew opens the viewer ([TerminalImageViewer]) over the pane, and a long press on one
 * offers to view it; a link under the same cells wins.
 * A long press or a secondary click on a row of a file browser the pane shows asks for that row's own menu (#1394,
 * [PaneRowMenu]) in place of the word and the text tools; the answer is the server's, and a stale one does nothing.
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
     * The server says this pane's plugin cannot run now (#1220): it takes no gesture, key,
     * fit or accessibility action while its message overlay stands.
     */
    var unavailable: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) dropFinger() else if (attached) scheduleFit()
        }
    /**
     * When this pane stops being a preview it is back where it was shown before (the overview
     * closed on the tab it was opened from): that takes no terminal. Set before [preview].
     */
    var returns: Boolean = false
    /** The Haptic feedback setting, as the workspace's own controls follow it: off, a long press gives none. */
    var haptics: Boolean = true
    var onTap: () -> Unit = {}
    internal var onShortTap: (() -> Unit)? = null
    /** The menu of a row in a file browser the pane shows is shown (#1394, [PaneRowMenu]), or goes with null; null where none opens: a preview, a pane that takes no input. */
    internal var onRowMenu: ((RowMenuShown?) -> Unit)? = null
    internal var onSelectionChanged: ((Boolean) -> Unit)? = null
    private var pendingShortTap = false
    /** Where a run of tap gestures is counted ([TapGestureInput]); null for a view that makes none. */
    var taps: TapGestureInput<Pair<HostConnection, String>>? = null
    var inputTarget: Boolean = false
        set(value) {
            // Other panes share the tap counter: losing focus must not cancel the new pane's run. The pane's row menu
            // goes with its keys (#1394).
            if (field && !value) {
                if (selection.active) dropFinger() else rowMenu.drop()
            }
            field = value
        }
    var onRead: () -> Unit = {}

    /** What a screen reader hears for the pane: its name, and whether it takes the keys. Null for a preview or an unavailable pane. */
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
        if (preview || unavailable || block.isEmpty()) return
        // Selection follows the input target independently of a screen reader's navigation focus.
        info.isSelected = inputTarget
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
        if (preview || unavailable || block.isEmpty()) return false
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
    /** An image the program drew, which a tap or the text tools' View image chose; the workspace opens the viewer for it (#1274). */
    internal var onImage: ((TerminalImage) -> Unit)? = null
    var onPasteSelection: () -> Unit = {}
    var onTextFocus: () -> Unit = {}
    /** A finger went down on this pane. */
    var onFinger: () -> Unit = {}
    private var attached = false
    /** The surface went away with the app (screen off, another app in front), not with the pane. */
    private var away = false
    private val selection = PaneSelection(this, conn)
    private val rowMenu = PaneRowMenu(this, conn, { x, y -> selection.open(x, y) }, { x, y -> selection.menu(x, y) },
        { x, y -> selection.extend(x, y) }, { selection.release() })
    private enum class FingerMode { Normal, Word, Grip, Pointer, Ignored }
    private var fingerMode = FingerMode.Ignored
    private var surfaceW = 0
    private var surfaceH = 0
    private val reportFit = Runnable { if (attached && !preview && !unavailable && block.isNotEmpty()) conn.fit(block) }

    // A resize can settle while the pane is unavailable. Fit its latest surface on return (#1234).
    private fun scheduleFit() {
        removeCallbacks(reportFit)
        if (!preview && !unavailable && block.isNotEmpty()) postDelayed(reportFit, FIT_DELAY_MS)
    }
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
    /** The image the finger now down went down on, with the pane it was on, for the viewer to open; null off an image, and under a link. */
    private var pressedImage: Pair<String, TerminalImage>? = null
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

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // Only an awaited ask can be canceled. Once shown, rowMenuPending is null, so the row menu's own Dialog
        // can take focus without closing the menu.
        if (!hasWindowFocus) conn.rowMenuCancel()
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
        if (resized) scheduleFit()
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

    /** The pane goes to its newest output, also while it coasts away from it. */
    internal fun toBottom() {
        stopFling()
        conn.jump(block, PaneJump.Bottom)
    }

    /** The gesture is not this pane's (more fingers, the overview): nothing of it is left. */
    private fun dropFinger() {
        stopFling()
        removeCallbacks(fingerAlone)
        releaseLink()
        finger.joined()
        taps?.cancel()
        pendingShortTap = false
        fingerMode = FingerMode.Ignored
        cancelDetector()
        stopEdgeScroll()
        rowMenu.drop()
        selection.close()
    }

    /** A finger went down at ([x], [y]): a link there that a tap opens is underlined while it stays, and an image there is kept for its tap. */
    private fun pressLink(x: Float, y: Float) {
        removeCallbacks(unmarkLink)
        unmarkLink.run()
        val tap = conn.linkAt(block, x, y)?.let(::linkTap)
        pressedLink = tap
        if (tap != null) linkMarked = conn.markLink(block, x, y)
        // A link wins where both are: its text can lie over the image's cells.
        pressedImage = if (tap == null && onImage != null) conn.imageAt(block, x, y)?.let { block to it } else null
    }

    /** The finger is no longer on its link or its image. After a tap the line stays a moment so the link reads as the one opened. */
    private fun releaseLink(afterTap: Boolean = false) {
        pressedLink = null
        pressedImage = null
        removeCallbacks(unmarkLink)
        if (afterTap && linkMarked) postDelayed(unmarkLink, LINK_MARK_MS) else unmarkLink.run()
    }

    /** The text tools' View image chose [image]: the tools go and the viewer opens for it ([onImage]). */
    internal fun showImage(image: TerminalImage) {
        selection.close()
        onImage?.invoke(image)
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
    private fun tapped(e: MotionEvent): Boolean {
        if (selection.active) {
            taps?.cancel()
            selection.close()
            return false
        }
        if (movedOff || offTap(e.x, e.y)) {
            taps?.cancel()
            return false
        }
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
            return false
        }
        // A tap on an image opens the viewer, in a program that takes the mouse too: the program would get the click
        // where nobody meant one. As for a link, the pane takes no focus and no keyboard for it.
        pressedImage?.let { (pressedOn, image) ->
            taps?.cancel()
            releaseLink()
            // Only while the tap still means what it did: on the pane it went down on, as shown.
            if (isAttachedToWindow && block == pressedOn && !preview) onImage?.invoke(image)
            return false
        }
        paneTap(e.x, e.y, e.eventTime)
        return true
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
            val plain = tapped(e)
            pendingShortTap = plain && onShortTap != null && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (pendingShortTap) {
                pendingShortTap = false
                onShortTap?.invoke()
            }
            return false
        }
        // The detector takes the second tap of two quick ones as a double tap and gives it no
        // onSingleTapUp: its moves and its up come here.
        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            pendingShortTap = false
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
            // A long press on an image offers to view it, not the word under it. A row of a file browser gets its own menu
            // (#1394) where no word is chosen: it comes with the server's answer, or the word is selected then.
            val onAnImage = onImage != null && !selection.active && conn.imageAt(block, e.x, e.y) != null
            val text = selection.active || conn.hasSelection(block)
            if (onAnImage) selection.menu(e.x, e.y)
            else if (text || !rowMenu.ask(e.x, e.y, RowMenuFallback.Word)) selection.open(e.x, e.y)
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

    /** A secondary click: the text tools at the pointer, over the selection as it is, or the menu of a file browser's row (#1394). The program gets nothing. */
    private fun pointerMenu(event: MotionEvent): Boolean {
        onFinger()
        stopFling()
        taps?.cancel()
        releaseLink()
        clicks.reset()
        fingerMode = FingerMode.Ignored
        // Over a selection, or where the row has no menu of its own (#1394), the text tools stand here as before.
        if (selection.active || conn.hasSelection(block) || (onImage != null && conn.imageAt(block, event.x, event.y) != null) ||
            !rowMenu.ask(event.x, event.y, RowMenuFallback.Tools)) selection.menu(event.x, event.y)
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
        if (preview || unavailable || block.isEmpty() || !attached) return false
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.pointerCount > 1) {
            // A press after a gesture taken away starts a new run of clicks. Only here: a resize also drops the
            // finger, and the soft keyboard a double click's first click shows must not split that double click.
            clicks.reset()
            dropFinger()
            return true
        }
        if (fingerMode == FingerMode.Ignored && event.actionMasked != MotionEvent.ACTION_DOWN) return true
        // A press ends an ask for a row menu still awaited, in this pane or in another of the connection (#1394): its
        // delayed answer does not act on the gesture that follows.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) conn.rowMenuCancel()
        // A press while the pane's row menu is up only closes it (#1394): no tap, click, selection or menu comes of it.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && rowMenu.open) {
            clicks.reset()
            dropFinger()
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !isTwoFingerSwipe(event)) when (pointerButton(event)) {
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
                pendingShortTap = false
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
                else if (movedOff || offTap(event.x, event.y)) {
                    selection.extend(event.x, event.y)
                    // Kept as well while the word's menu is still asked for: the answer takes the drag (#1394).
                    rowMenu.drag(event.x, event.y, event.actionMasked == MotionEvent.ACTION_UP)
                }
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
        if (preview || unavailable || block.isEmpty() || !attached) return false
        val configuration = ViewConfiguration.get(context)
        val dy = pointerScrollPx(event.getAxisValue(MotionEvent.AXIS_VSCROLL), configuration.scaledVerticalScrollFactor, height.toFloat())
        // A wheel turned right (a positive axis) shows later columns, as a finger dragged left does: the core takes the
        // finger's way. Zero stays zero, with no sign.
        val turned = pointerScrollPx(event.getAxisValue(MotionEvent.AXIS_HSCROLL), configuration.scaledHorizontalScrollFactor, width.toFloat())
        val dx = if (turned == 0f) 0f else -turned
        if (dx == 0f && dy == 0f) return false
        if (fingerMode == FingerMode.Word || fingerMode == FingerMode.Grip || fingerMode == FingerMode.Pointer) return true
        // A row menu waiting or up belongs to where the pointer was (#1394): the scroll ends it, an ask awaited in
        // another pane of the connection too.
        conn.rowMenuCancel()
        rowMenu.drop()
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
 * A trackpad's two-finger scroll (API 34 and later): the platform synthesizes a single-pointer
 * DOWN/MOVE/UP classified as a two-finger swipe, with a mouse source and no button held. It scrolls
 * like a finger's drag, so it must not take the mouse's selection path, where [pointerButton] would
 * read its empty button state as a primary press. The classification is set before the DOWN, so a
 * check here decides the whole gesture.
 */
internal fun isTwoFingerSwipe(event: MotionEvent): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        event.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE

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
