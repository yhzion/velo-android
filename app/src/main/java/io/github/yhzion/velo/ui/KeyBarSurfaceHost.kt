package io.github.yhzion.velo.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.content.ContextWrapper
import android.database.ContentObserver
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceControlViewHost
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.flow.drop
import io.github.yhzion.velo.KeyMacro
import io.github.yhzion.velo.ui.theme.KeyLiftBoost
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.LocalKeyCapRing
import io.github.yhzion.velo.ui.theme.LocalKeyLiftBoost
import io.github.yhzion.velo.ui.theme.NativeKeyLiftBoost
import io.github.yhzion.velo.ui.theme.ProvideHaptics
import io.github.yhzion.velo.ui.theme.ShownTap
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme

// The key bar on a surface of its own in the workspace (#809, Stage B1). The bar's faces are
// drawn on the surface — a SurfaceView presenting the real KeyBar composed in a
// SurfaceControlViewHost through its child surface package — so that a press or a lift is one
// small surface's change, and HWUI does not render the window for it. The window keeps a shadow
// layer that draws nothing but the focused key's ring, and carries the nodes the screen reader
// and the hardware keyboard use — the same keys, words, states and actions as the bar itself —
// and the touch, forwarded to the hosted bar. Whenever something covers the bar (the overview,
// the covering sidebar, another window holding the focus such as a dialog), the caller composes
// the in-window bar instead, exactly as before the flag existed. Off by default: everything
// here is behind [surfaceKeyBarOn] and the caller's covering-state check.

/** The `Settings.Global` integer the debugging flag is read from: 1 or 0 while it is set, absent when it is not. */
const val SurfaceKeyBarSetting = "velo_key_bar_surface"

/** The phone the surface bar is on by default: the LG Velvet, `Build.DEVICE` = `caymanlm`, the one phone
 * the lift's frame was measured on (#419, #809). Off on every other device until it is tried there. */
const val SurfaceKeyBarDefaultDevice = "caymanlm"

/**
 * Whether the key bar draws on its surface of its own here (#809): the debugging flag wins while it is
 * set — `adb shell settings put global` flips it with no rebuild and no UI — else the user's switch
 * (Keyboard settings, [user], null while they have not chosen), else the phone's own default
 * ([SurfaceKeyBarDefaultDevice]), which is a decision taken for the owner and may be changed.
 */
fun surfaceKeyBarOn(flag: Int?, user: Boolean?, device: String): Boolean = when {
    flag != null -> flag == 1
    user != null -> user
    else -> device == SurfaceKeyBarDefaultDevice
}

/** The debugging flag as it is set now: 1 or 0 while the setting exists, null while it does not or holds no number. */
fun surfaceKeyBarFlag(context: Context): Int? =
    Settings.Global.getString(context.contentResolver, SurfaceKeyBarSetting)?.toIntOrNull()

/** Whether the surface bar is on here with no user's switch: the debugging flag, else the phone's own
 * default. The preview board and the measurement take it this way ([io.github.yhzion.velo.ui.KeyBarPreviewActivity]). */
fun surfaceKeyBarEnabled(context: Context): Boolean =
    surfaceKeyBarOn(surfaceKeyBarFlag(context), null, Build.DEVICE.orEmpty())

/** The debugging flag as state: read now, and again whenever the setting changes. */
@Composable
fun rememberSurfaceKeyBarFlag(): State<Int?> {
    val context = LocalContext.current
    val flag = remember { mutableStateOf(surfaceKeyBarFlag(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                flag.value = surfaceKeyBarFlag(context)
            }
        }
        context.contentResolver.registerContentObserver(Settings.Global.getUriFor(SurfaceKeyBarSetting), false, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return flag
}

/**
 * The state the hosted bar's composition reads, the bridge between the workspace's recomposition
 * on the window and the composition that draws on the surface. The workspace writes it as its
 * state moves; the hosted [KeyBar] reads it and draws, and its words and sends are the caller's
 * own ([onTouch], [onKey], [places], [taps], [cells], [macros], [onShown], [onTwoRows]).
 */
internal class KeyBarSurfaceState {
    var keys by mutableStateOf(emptyList<String>())
    /**
     * The per-key latch the hosted caps read where they compose and draw (#837): the caller's one
     * instance ([BarModifiers.latchedOf]), so the write here recomposes nothing and a tap on a
     * modifier recomposes that cap alone — the bar, its keys' measure and the shadow's layout do not
     * move with it, which is what made a modifier's lift frame miss its deadline for about a third of
     * the taps on the Velvet. The armed set itself stays with the caller: the shadow's nodes read it
     * in the window, where it is cheap, and the hosted bar is handed no set at all.
     */
    var latched by mutableStateOf<(String) -> Boolean>({ false })
    var locked by mutableStateOf(emptySet<String>())
    var enabled by mutableStateOf(true)
    var radius by mutableStateOf(Dp(16f))
    var upright by mutableStateOf(false)
    var grid by mutableStateOf<KeyGrid?>(null)
    var uiSize by mutableStateOf(UiSize.Medium)
    var hapticsOn by mutableStateOf(true)
    var taps by mutableStateOf(emptyMap<String, ShownTap>())
    var onTouch by mutableStateOf<(String, KeyTouch) -> Unit>({ _, _ -> })
    var onKey by mutableStateOf<(String, Boolean) -> Unit>({ _, _ -> })
    var places by mutableStateOf<KeyPlaces?>(null)
    var cells by mutableStateOf<KeyBarCells?>(null)
    var onBarSize by mutableStateOf<(IntSize) -> Unit>({ })
    var onShown by mutableStateOf<(List<String>) -> Unit>({ })
    var onTwoRows by mutableStateOf<(Float) -> Unit>({ })
    var macros by mutableStateOf(emptyList<KeyMacro>())
    /** Whether the caller's in-window bar is drawn over the host: touch is not forwarded then. */
    var covered by mutableStateOf(false)
    /** The lift's boost the hosted caps ask for: the phone's, unless a test provides none. */
    var boost: KeyLiftBoost = NativeKeyLiftBoost
    /**
     * The caller composition's density, handed over at each of its recompositions. The activity
     * handles density changes in place (`configChanges` carries `density`), so the hosted window's
     * own density stays at the scale it started at while the app's window re-scales around it —
     * the bar's caps would stay at the old size and every cover would draw the in-window bar at
     * the new one, the slot's height changing under them (#809, round 3's P2-A). The hosted
     * content provides this one around the theme; null while a caller hands none (the tests that
     * build the state bare), which keeps the hosted composition's own.
     */
    var density by mutableStateOf<Density?>(null)
    /**
     * The Arrows key's hold the caller's settings chose (#792), handed over at each of the caller's
     * recompositions: a composition local of the caller's composition does not cross into the hosted
     * one, and without it the hosted bar's Arrows key would hold the phone's own long-press timeout
     * and the standard 60 ms whatever the Joystick settings say. Null while a caller hands none (the
     * Keyboard settings' preview, the tests that build the state bare), which keeps the hosted bar on
     * the phone's own timing, as the same caller's in-window bar.
     */
    var timing by mutableStateOf<JoystickTiming?>(null)
}

/**
 * Whoever watches the hosted bar's view (the measurement's present fence rides its surface
 * control, #809). The workspace hands the view to the probe when the probe is one.
 */
interface KeyBarSurfaceWatcher {
    /** The hosted bar's root view, from its first hosting on; null when there is none or hosting failed. */
    fun hostedBarView(view: View?)
}

/**
 * The workspace's bar slot on a surface of its own (#809): the real [KeyBar] composed in a
 * [SurfaceControlViewHost], presented by a [SurfaceView] through its child surface package. The
 * hosted bar reports its size through [onBarSize], and the slot stands at [barSize] — the caller
 * keeps it across the covering states, so the slot never loses its height. Nothing is drawn in
 * the window but the shadow layer's focus ring: the nodes a screen reader and the hardware
 * keyboard use, laid at the exact cells the hosted bar reports ([KeyBarCells]), while the faces
 * live on the surface. Touch on the slot is forwarded to the hosted bar; while [covered] — the
 * caller's in-window bar is drawn over the host, and takes the taps itself — no gesture is
 * forwarded, and a gesture already in flight is ended when the cover arrives, so one tap cannot
 * reach both bars' pipelines. The shadow is not composed while [covered] either: the caller's
 * in-window bar carries the nodes then, so every key has exactly one node at any time.
 * [onHostingFailed] runs when the phone would not host the surface: the caller then keeps the
 * in-window bar, exactly as with the flag off.
 *
 * [armed] feeds the shadow's nodes (their `selected`, in the window); the hosted caps take the
 * latch from [latched] instead ([KeyBarSurfaceState.latched], #837), so an arm or a release never
 * recomposes the hosted bar.
 */
@Composable
internal fun KeyBarSurfaceHost(
    keys: List<String>, armed: Set<String>, modifier: Modifier, enabled: Boolean, locked: Set<String>,
    radius: Dp, upright: Boolean, grid: KeyGrid?,
    uiSize: UiSize, hapticsOn: Boolean, taps: Map<String, ShownTap>,
    onTouch: (String, KeyTouch) -> Unit, onKey: (String, Boolean) -> Unit,
    places: KeyPlaces?, barSize: IntSize, onBarSize: (IntSize) -> Unit,
    onShown: (List<String>) -> Unit = {}, onTwoRows: (Float) -> Unit = {},
    timing: JoystickTiming? = null,
    covered: Boolean = false,
    latched: (String) -> Boolean = { false },
    spoken: (String) -> String = ::spokenKeyName,
    onHostedView: (View?) -> Unit = {},
    onHostingFailed: () -> Unit = {},
) {
    val cells = remember { KeyBarCells() }
    val state = remember { KeyBarSurfaceState() }
    state.keys = keys
    state.latched = latched
    state.locked = locked
    state.enabled = enabled
    state.radius = radius
    state.upright = upright
    state.grid = grid
    state.uiSize = uiSize
    state.hapticsOn = hapticsOn
    state.taps = taps
    state.onTouch = onTouch
    state.onKey = onKey
    state.places = places
    state.cells = cells
    state.onShown = onShown
    state.onTwoRows = onTwoRows
    state.macros = LocalMacroKeys.current
    state.covered = covered
    // The Arrows key's hold is the settings' (#792): the caller's LocalJoystickTiming does not cross
    // into the hosted composition, so the value crosses the state, as the density does.
    state.timing = timing

    val focus = remember { ShadowFocus() }
    state.onBarSize = onBarSize
    val density = LocalDensity.current
    // Handed to the hosted composition (KeyBarSurfaceContent provides it): a density change the
    // manifest handles in place does not reach the hosted window's own density, so the bar would
    // keep drawing at the scale it started at (#809, round 3's P2-A).
    state.density = density
    val hosted = remember { mutableStateOf<KeyBarSurfaceView?>(null) }
    // A cover that arrives in the middle of a gesture ends it on the hosted bar: the rest of that
    // gesture's events are not forwarded, so a held key's repeat stops with the cover (#809). The
    // shadow leaves with it, so its ring goes too — the in-window bar's nodes take the focus then.
    LaunchedEffect(covered) {
        if (covered) {
            hosted.value?.cancelGesture()
            focus.key = null
        }
    }

    Box(modifier.fillMaxWidth().then(if (barSize.height > 0) Modifier.height(with(density) { barSize.height.toDp() }) else Modifier)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> KeyBarSurfaceView(context, state, onHostedView, onHostingFailed).also { hosted.value = it } },
        )
        // While covered the caller's in-window bar draws the keys and carries their nodes; the
        // shadow stays away then, so the screen reader and the hardware keyboard see one set of
        // nodes and not two (#809).
        KeyBarShadowOverlay(
            modifier = Modifier.fillMaxSize(), barSize = barSize, covered = covered,
            cells = cells, armed = armed, locked = locked, enabled = enabled, spoken = spoken, focus = focus,
            onSend = { key ->
                if (enabled) {
                    taps[key]?.down()
                    onKey(key, false)
                    taps[key]?.up(null)
                }
            },
        )
    }
}

/**
 * The shadow layer over the host, when there is one to draw (#809): a covered bar's nodes are the
 * caller's in-window bar's, and before the hosted bar has reported its size the shadow has no cells
 * to lay its nodes at. So exactly one set of nodes exists at any time.
 */
@Composable
internal fun KeyBarShadowOverlay(
    modifier: Modifier, barSize: IntSize, covered: Boolean, cells: KeyBarCells, armed: Set<String>,
    locked: Set<String>, enabled: Boolean, spoken: (String) -> String, focus: ShadowFocus, onSend: (String) -> Unit,
) {
    if (barSize.height > 0 && !covered) {
        KeyBarShadow(
            modifier = modifier, cells = cells, armed = armed, locked = locked, enabled = enabled,
            spoken = spoken, focus = focus, onSend = onSend,
        )
    }
}

/** The shadow's focus, held outside [KeyBarShadow] so that a cover can drop the ring (#809). */
internal class ShadowFocus {
    var key by mutableStateOf<String?>(null)
}

/**
 * The window's copy of the key bar's latch, one frame behind the state the caps read (#837): what
 * the shadow's nodes say of a modifier (`selected`, the locked state) and what the caller's own
 * composition reads for the surface bar's slots. A tap on a modifier recomposes the one cap out of
 * the latch's state — the face and the sounds are drawn and planned from it, never from this copy —
 * and the window's recomposition, which re-speaks the modifier and re-lays the shadow's nodes, lands
 * in the frame after the lift's, where there is room for it. Nothing here can hold a frame of the
 * wrong tone: the face's path is not deferred (809's deferral was, of the state the cap itself
 * draws from), and the shadow draws nothing from the latch — its words alone follow it, a frame
 * late. [follow] keeps the copy behind for as long as it is collected; it starts at the latch as
 * the bar stands, written once the bar's first frame is done.
 */
internal class WindowLatch(private val immediateArmed: () -> Set<String>, private val immediateLocked: () -> Set<String>) {
    var armed by mutableStateOf(emptySet<String>())
        private set
    var locked by mutableStateOf(emptySet<String>())
        private set

    /**
     * Keeps the copy one frame behind: a change of the latch's state is copied after the frame it
     * landed in has drawn its own work — the frame holds the main thread's ordinary messages until
     * then — so the copy is written between frames and the window's recomposition runs in the next
     * frame's own pass. The latch's state is read here, outside composition, so no recompose scope
     * subscribes to it for the copy's sake.
     */
    suspend fun follow() {
        val main = Handler(Looper.getMainLooper())
        main.post {
            armed = immediateArmed()
            locked = immediateLocked()
        }
        snapshotFlow { immediateArmed() to immediateLocked() }
            .drop(1)
            .collect { (armed, locked) ->
                main.post {
                    this.armed = armed
                    this.locked = locked
                }
            }
    }
}

private fun Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is android.app.Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * The hosted composition: the app's own theme, haptics, boost and macros ([LocalMacroKeys], as
 * the app's root provides them — a macro cap draws and measures its legend from its name, never
 * its id), the Arrows key's hold the caller's settings chose when it did ([LocalJoystickTiming],
 * #792), and the bar [state] describes, the caller's own words and sends. Its bar's size is
 * told back to [state] ([KeyBarSurfaceState.onBarSize]), for the slot to stand at.
 */
@Composable
internal fun KeyBarSurfaceContent(state: KeyBarSurfaceState) {
    // The hosted window's own density stays at the scale it started at: the activity handles a
    // density change in place (configChanges carries density) and nothing hands configuration to
    // a SurfaceControlViewHost. What the bar draws with is the caller's density, handed through
    // [KeyBarSurfaceState.density] and provided here, around the theme — otherwise a density
    // change while the app is open would leave the caps at the old scale while every cover drew
    // the in-window bar at the new one, the slot's height changing under them (#809, round 3's
    // P2-A). A caller that hands none keeps the hosted composition's own. The other configuration
    // the bar reads crosses the state already — uiSize, upright, the grid — and the palette is
    // fixed dark, so no uiMode reaches the drawing.
    CompositionLocalProvider(*hostedCompositionLocals(state)) {
        VeloTheme(size = state.uiSize) {
            ProvideHaptics(state.hapticsOn) {
                // wrapContentHeight: the hosted view's own measure hands the bar its frame as fixed
                // constraints; the bar wraps its content and the wrap tells the slot what to stand at.
                // Unbounded: the slot stands at the height the bar last reported, so a bar that grows
                // from it — the two-row grid after a rotation, a larger UI size, the density above —
                // must still measure its own height inside that window; bounded, its report is clipped
                // to the old height and the slot could shrink but never grow, the bar drawn clipped
                // while it overflowed the slot (#809). A larger font is not this path: fontScale is
                // not in configChanges, so a font change recreates the activity and the size starts
                // over.
                Box(Modifier.fillMaxSize().wrapContentHeight(align = Alignment.Top, unbounded = true)) {
                    // No armed set here (#837): the caps take the latch from [state.latched], read where
                    // each composes and draws, so a tap on a modifier recomposes the one cap and never this
                    // bar — its keys' measure and the shadow's layout with it — into the lift's frame.
                    KeyBar(state.keys, emptySet(), Modifier.fillMaxWidth().onSizeChanged { size ->
                        state.onBarSize(size)
                    },
                        enabled = state.enabled, locked = state.locked,
                        radius = state.radius, upright = state.upright, grid = state.grid,
                        onTwoRows = { state.onTwoRows(it) }, onShown = { state.onShown(it) },
                        onTouch = { key, touch -> state.onTouch(key, touch) },
                        places = state.places, taps = state.taps, cellRects = state.cells,
                        latched = state.latched) { key, repeated ->
                        state.onKey(key, repeated)
                    }
                }
            }
        }
    }
}

/** The composition locals the hosted composition provides around its theme: the density the caller
 * handed over when it did, the Arrows key's hold the caller's settings chose when it did (#792),
 * the boost, the macros, and no cap ring of its own. Internal for the test that reads what a hosted
 * composition would be provided. */
internal fun hostedCompositionLocals(state: KeyBarSurfaceState): Array<ProvidedValue<*>> =
    listOfNotNull<ProvidedValue<*>>(
        state.density?.let { LocalDensity provides it },
        state.timing?.let { LocalJoystickTiming provides it },
        LocalKeyLiftBoost provides state.boost,
        LocalMacroKeys provides state.macros,
        LocalKeyCapRing provides false,
    ).toTypedArray()

/**
 * The slot's surface, all in one view: a [SurfaceView] presenting the child surface package of a
 * [SurfaceControlViewHost] whose view is the real bar's [ComposeView] ([KeyBarSurfaceContent]),
 * and every touch forwarded to it. A phone that will not host the surface reports it through
 * [onHostingFailed], and the caller keeps the in-window bar.
 */
internal class KeyBarSurfaceView(
    context: Context, internal val state: KeyBarSurfaceState, private val onHostedView: (View?) -> Unit, private val onHostingFailed: () -> Unit,
    /** What the touches go to: the hosted composition's root. A JVM test, which cannot host a surface, gives a recording view (#809). */
    private val hostedViewForTest: View? = null,
) : FrameLayout(context) {
    private var host: SurfaceControlViewHost? = null
    private val touches = SurfaceTouchRouting()

    init {
        // A JVM test cannot host a surface: it gives its own stand-in for the hosted view and no
        // host is made. On a phone the host is the only source of that view.
        if (hostedViewForTest == null) hostSurface()
    }

    private fun hostSurface() {
        val activity = context.findActivity()
        val display = activity?.display
        if (activity != null && display != null) {
            try {
                val compose = ComposeView(activity).apply {
                    setViewTreeLifecycleOwner(activity as androidx.lifecycle.LifecycleOwner)
                    setViewTreeSavedStateRegistryOwner(activity as androidx.savedstate.SavedStateRegistryOwner)
                    setContent { KeyBarSurfaceContent(state) }
                }
                host = SurfaceControlViewHost(activity, display, activity.window.attributes.token).also {
                    it.setView(compose, 1, 1)
                    onHostedView(compose)
                }
                val surface = SurfaceView(context).apply { setChildSurfacePackage(host!!.surfacePackage!!) }
                addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            } catch (e: Exception) {
                // A device or a moment that will not host the surface leaves this view with nothing
                // to draw: say so, and let the caller compose the in-window bar, as with the flag
                // off (#809) — the user loses no bar over a hosting failure.
                Log.w(Tag, "the surface bar's host would not start; the in-window bar draws instead", e)
                host?.release()
                host = null
                onHostedView(null)
                onHostingFailed()
            }
        } else {
            Log.w(Tag, "no activity display to host the surface bar on; the in-window bar draws instead")
            onHostingFailed()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Which side a gesture goes to is decided once, at its DOWN: a gesture that began uncovered
        // keeps the hosted bar through its own UP or CANCEL, and one that began covered is the
        // in-window bar's alone. A cover that arrives in the middle of a forwarded gesture ends it
        // here, before its next event is read: any event of that gesture — a move, the finger's up,
        // or a second down — takes the hosted bar one cancel and is dropped itself, so a held key's
        // repeat stops with the cover and its UP sends nothing (#809). One tap cannot reach both
        // bars' pipelines.
        if (state.covered && touches.forwarding) {
            cancelGesture()
            return true
        }
        when (touches.event(event.actionMasked, state.covered)) {
            SurfaceTouch.Forward -> hostedView()?.dispatchTouchEvent(event)
            SurfaceTouch.Cancel -> cancelGesture()
            SurfaceTouch.Drop -> {}
        }
        return true
    }

    /** Ends a gesture the hosted bar is in, if there is one: it takes a synthetic CANCEL, as disposal does for a cap. */
    fun cancelGesture() {
        if (!touches.cancel()) return
        hostedView()?.let { view ->
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                view.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }
    }

    private fun hostedView(): View? = hostedViewForTest ?: (getChildAt(0) as? SurfaceView)?.let { surface ->
        // The hosted composition's root is the only child the host was given; the package draws it.
        host?.view
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width > 0 && height > 0) host?.relayout(width, height)
    }

    override fun onDetachedFromWindow() {
        // A gesture in flight when the slot leaves the tree (the bar hidden, the flag turned off)
        // ends here: the hosted bar takes a cancel, so its stroke pipeline lifts the face and sends
        // nothing, as composition disposal does for the in-window bar's caps (#809).
        cancelGesture()
        host?.release()
        host = null
        super.onDetachedFromWindow()
    }

    private companion object {
        const val Tag = "KeyBarSurface"
    }
}

/** What the slot does with one touch event (#809): forward it to the hosted bar, drop it, or cancel the forwarded gesture. */
internal enum class SurfaceTouch { Forward, Drop, Cancel }

/**
 * Which side a touch gesture belongs to (#809). The first DOWN decides: uncovered, the whole gesture
 * goes to the hosted bar until its UP or CANCEL; covered, it is the in-window bar's and none of it
 * is forwarded. A cover that arrives while a forwarded gesture runs answers [SurfaceTouch.Cancel]
 * for that gesture's next event — its UP included, or the key would fire after the cover took the
 * bar. The gesture stays in flight until the cancel is actually sent ([cancel]): the answer alone
 * ends nothing, so every path that ends a gesture — this one, the view's cover branch, the cover's
 * effect — sends exactly one cancel, whichever runs first.
 */
internal class SurfaceTouchRouting {
    /** Whether the gesture now running was forwarded to the hosted bar. */
    var forwarding = false
        private set

    fun event(action: Int, covered: Boolean): SurfaceTouch = when {
        action == MotionEvent.ACTION_DOWN -> {
            forwarding = !covered
            if (forwarding) SurfaceTouch.Forward else SurfaceTouch.Drop
        }
        action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL -> {
            val forwarded = forwarding
            forwarding = false
            if (forwarded) SurfaceTouch.Forward else SurfaceTouch.Drop
        }
        // A cover that arrived while a forwarded gesture runs: the view sends the cancel, and the
        // gesture stays in flight until it does — clearing it here made cancelGesture() send nothing
        // (round 2's P2-A). The view's own branch answers this case before this line; a cover that
        // arrives between two events and a hand that removes that branch both land here.
        forwarding && covered -> SurfaceTouch.Cancel
        forwarding -> SurfaceTouch.Forward
        else -> SurfaceTouch.Drop
    }

    /** Ends the forwarded gesture if one runs; true when a cancel is to be sent to the hosted bar. */
    fun cancel(): Boolean {
        if (!forwarding) return false
        forwarding = false
        return true
    }
}

/**
 * The nodes the screen reader and the hardware keyboard use while the faces are on the surface
 * (#809): one node per shown key, laid at the exact cell the hosted bar reports ([cells]), with
 * the bar's own words and states ([spoken], the latched `selected`, the locked
 * [LockedKeyState]) and the Arrows key's four actions, and the focused key's ring — the only
 * thing drawn in the window. A click sends the key through [onSend], which shows the press on
 * the surface through its [ShownTap]; touch is not handled here, only forwarded.
 */
@Composable
internal fun KeyBarShadow(
    modifier: Modifier, cells: KeyBarCells, armed: Set<String>, locked: Set<String>, enabled: Boolean, spoken: (String) -> String,
    focus: ShadowFocus, onSend: (String) -> Unit,
) {
    val macro = LocalMacroKeys.current
    val focusedKey = focus.key
    Layout(
        // The shadow's own room clips what it draws: a cell scrolled past the slot's edge keeps its
        // node where its cap is, but its ring must not draw over the pane beside the slot (#809).
        modifier = modifier.clipToBounds(),
        content = {
            // Read inside the measure: the layer re-lays its nodes whenever the bar re-places its
            // keys or scrolls ([KeyBarCells.cells] reads snapshot state the hosted bar writes).
            val placed = cells.cells()
            for ((cellKey, _) in placed) {
                key(cellKey) {
                    val nodeModifiers = Modifier
                        .layoutId(cellKey)
                        // The ring follows the focus both ways: a focus that leaves the node drops it, so
                        // the ring goes when Tab moves off the bar or the pane takes the focus (#809).
                        .onFocusChanged { if (it.isFocused) focus.key = cellKey else if (focus.key == cellKey) focus.key = null }
                        .then(if (focusedKey == cellKey) Modifier.border(2.dp, VeloTheme.surface.accent) else Modifier)
                        .focusable(enabled = enabled)
                        .onKeyEvent { event ->
                            if (enabled && event.type == KeyEventType.KeyUp && (event.key == Key.Enter || event.key == Key.Spacebar)) {
                                onSend(cellKey); true
                            } else false
                        }
                        .testTag(keyTestTag(cellKey, "surface"))
                        .semantics {
                            if (cellKey == ArrowsKey) {
                                contentDescription = spoken(ArrowsKey)
                                customActions = ArrowKeys.map { arrow ->
                                    CustomAccessibilityAction(spoken(arrow)) { if (enabled) onSend(arrow); true }
                                }
                            } else {
                                role = Role.Button
                                contentDescription = macro.macroLabel(cellKey) ?: spoken(cellKey)
                                if (cellKey in locked) stateDescription = LockedKeyState
                                if (cellKey in armed) selected = true
                                onClick(label = spoken(cellKey)) { if (enabled) onSend(cellKey); true }
                            }
                        }
                    Box(nodeModifiers)
                }
            }
        },
    ) { measurables, constraints ->
        val placed = cells.cells()
        // The slot's own room, not the bar's reported size: a bar wider than its slot — a one-row
        // layout of many keys, a Large UI size, a larger system font — reports the whole scroll
        // content's width, and a shadow laid out at that width inside the slot's fixed constraints
        // was coerced and centred, every node shifted left by half the difference while the hosted
        // caps move only by the scroll; a node then answered for another key's cap than the one
        // under the finger (#809, round 3's P2-B). The shadow lays out at the room it is given and
        // places each node at its own cell — a cell scrolled past the room stays where its cap is,
        // as the cap itself does under the strip's clip, and the room's edge clips the ring.
        layout(constraints.maxWidth, constraints.maxHeight) {
            for (m in measurables) {
                val cellKey = m.layoutId as? String ?: continue
                val rect = placed[cellKey] ?: continue
                m.measure(androidx.compose.ui.unit.Constraints.fixed(rect.width, rect.height)).place(rect.left, rect.top)
            }
        }
    }
}
