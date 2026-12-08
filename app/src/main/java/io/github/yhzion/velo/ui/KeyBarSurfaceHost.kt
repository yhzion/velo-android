package io.github.yhzion.velo.ui

import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.provider.Settings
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.yhzion.velo.ui.theme.KeyTouch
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
// here is behind [rememberSurfaceKeyBarEnabled] and the caller's covering-state check.

/** The `Settings.Global` integer the flag is read from: absent or 0 off, 1 on. */
const val SurfaceKeyBarSetting = "velo_key_bar_surface"

/** Reads the flag once, from [context]'s settings. */
fun surfaceKeyBarEnabled(context: Context): Boolean =
    Settings.Global.getInt(context.contentResolver, SurfaceKeyBarSetting, 0) == 1

/** The flag as state: read now, and again whenever the setting changes. */
@Composable
fun rememberSurfaceKeyBarEnabled(): State<Boolean> {
    val context = LocalContext.current
    val enabled = remember { mutableStateOf(surfaceKeyBarEnabled(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled.value = surfaceKeyBarEnabled(context)
            }
        }
        context.contentResolver.registerContentObserver(Settings.Global.getUriFor(SurfaceKeyBarSetting), false, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return enabled
}

/**
 * The state the hosted bar's composition reads, the bridge between the workspace's recomposition
 * on the window and the composition that draws on the surface. The workspace writes it as its
 * state moves; the hosted [KeyBar] reads it and draws, and its words and sends are the caller's
 * own ([onTouch], [onKey], [places], [taps], [cells]).
 */
internal class KeyBarSurfaceState {
    var keys by mutableStateOf(emptyList<String>())
    var armed by mutableStateOf(emptySet<String>())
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
        // probe
}

/**
 * The workspace's bar slot on a surface of its own (#809): the real [KeyBar] composed in a
 * [SurfaceControlViewHost], presented by a [SurfaceView] through its child surface package, at
 * the size the hosted bar reports ([KeyBarSurfaceState.onBarSize] — the slot stands at that
 * height from the hosted bar's first layout on, and is empty the frame or two before it).
 * Nothing is drawn in the window but the shadow layer's focus ring: the nodes a screen reader
 * and the hardware keyboard use, laid at the exact cells the hosted bar reports ([KeyBarCells]),
 * while the faces live on the surface. Touch on the slot is forwarded to the hosted bar. The
 * caller swaps this out for the in-window bar whenever a covering state is on and while the
 * flag is off.
 */
@Composable
internal fun KeyBarSurfaceHost(
    keys: List<String>, armed: Set<String>, modifier: Modifier, enabled: Boolean, locked: Set<String>,
    radius: Dp, upright: Boolean, grid: KeyGrid?,
    uiSize: UiSize, hapticsOn: Boolean, taps: Map<String, ShownTap>,
    onTouch: (String, KeyTouch) -> Unit, onKey: (String, Boolean) -> Unit,
    places: KeyPlaces?,
    spoken: (String) -> String = ::spokenKeyName,
    onHostedView: (View?) -> Unit = {},
) {
    val cells = remember { KeyBarCells() }
    val state = remember { KeyBarSurfaceState() }
    state.keys = keys
    state.armed = armed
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

    var focusedKey by remember { mutableStateOf<String?>(null) }
    var barSize by remember { mutableStateOf(IntSize.Zero) }
    state.onBarSize = { size ->
            android.util.Log.i("VeloKeySurface", "hosted bar size reported: " + size + " current " + barSize)
            if (size.width > 0 && size.height > 0 && size != barSize) barSize = size
        }
    val density = LocalDensity.current

    Box(modifier.fillMaxWidth().then(if (barSize.height > 0) Modifier.height(with(density) { barSize.height.toDp() }) else Modifier)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> KeyBarSurfaceView(context, state, onHostedView) },
        )
        if (barSize.height > 0) {
            KeyBarShadow(
                modifier = Modifier.fillMaxSize(),
                cells = cells, armed = armed, locked = locked, enabled = enabled, spoken = spoken,
                focusedKey = focusedKey, onFocus = { key -> focusedKey = key },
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
 * The slot's surface, all in one view: a [SurfaceView] presenting the child surface package of a
 * [SurfaceControlViewHost] whose view is the real bar's [ComposeView], and every touch forwarded
 * to it. The hosted composition is the app's own: the theme, the haptics and the boost the app's
 * root provides, and the bar's callbacks the caller gave this state. Its bar's size is told back
 * to [state] ([KeyBarSurfaceState.onBarSize]), for the slot to stand at.
 */
internal class KeyBarSurfaceView(context: Context, state: KeyBarSurfaceState, onHostedView: (View?) -> Unit) : FrameLayout(context) {
    private var host: SurfaceControlViewHost? = null

    init {
        val activity = context.findActivity()
        val display = activity?.display
        if (activity != null && display != null) {
            try {
                val compose = ComposeView(activity).apply {
                    setViewTreeLifecycleOwner(activity as androidx.lifecycle.LifecycleOwner)
                    setViewTreeSavedStateRegistryOwner(activity as androidx.savedstate.SavedStateRegistryOwner)
                    setContent {
                        VeloTheme(size = state.uiSize) {
                            ProvideHaptics(state.hapticsOn) {
                                CompositionLocalProvider(LocalKeyLiftBoost provides NativeKeyLiftBoost) {
                                    // wrapContentHeight: the hosted view's own measure hands the bar
                                    // its frame as fixed constraints; the bar wraps its content and the
                                    // wrap tells the slot what to stand at.
                                    Box(Modifier.fillMaxSize().wrapContentHeight(align = Alignment.Top)) {
                                        KeyBar(state.keys, state.armed, Modifier.fillMaxWidth().onSizeChanged { size ->
                                            state.onBarSize(size)
                                        },
                                            enabled = state.enabled, locked = state.locked,
                                            radius = state.radius, upright = state.upright, grid = state.grid,
                                            onTwoRows = {}, onShown = {},
                                            onTouch = { key, touch -> state.onTouch(key, touch) },
                                            places = state.places, taps = state.taps, cellRects = state.cells) { key, repeated ->
                                            state.onKey(key, repeated)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                host = SurfaceControlViewHost(activity, display, activity.window.attributes.token).also {
                    it.setView(compose, 1, 1)
                    onHostedView(compose)
                }
                val surface = SurfaceView(context).apply { setChildSurfacePackage(host!!.surfacePackage!!) }
                addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            } catch (e: Exception) {
                // A device that will not host the surface leaves the slot empty: this state draws
                // nothing rather than a bar of plain views. The flag is off by default, and the
                // failure is recorded in the stage's notes.
                host?.release()
                host = null
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        android.util.Log.i("VeloKeySurface", "slot touch: " + event.actionMasked + " at " + event.x + "," + event.y + " forwarded to " + (hostedView() != null))
        hostedView()?.dispatchTouchEvent(event)
        return true
    }

    private fun hostedView(): View? = (getChildAt(0) as? SurfaceView)?.let { surface ->
        // The hosted composition's root is the only child the host was given; the package draws it.
        host?.view
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width > 0 && height > 0) host?.relayout(width, height)
    }

    override fun onDetachedFromWindow() {
        host?.release()
        host = null
        super.onDetachedFromWindow()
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
    focusedKey: String?, onFocus: (String) -> Unit, onSend: (String) -> Unit,
) {
    val macro = LocalMacroKeys.current
    Layout(
        modifier = modifier,
        content = {
            // Read inside the measure: the layer re-lays its nodes whenever the bar re-places its
            // keys or scrolls ([KeyBarCells.cells] reads snapshot state the hosted bar writes).
            val placed = cells.cells()
            for ((cellKey, _) in placed) {
                key(cellKey) {
                    val nodeModifiers = Modifier
                        .layoutId(cellKey)
                        .onFocusChanged { if (it.isFocused) onFocus(cellKey) }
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
    ) { measurables, _ ->
        val placed = cells.cells()
        val size = cells.barSize
        layout(size.width, size.height) {
            for (m in measurables) {
                val cellKey = m.layoutId as? String ?: continue
                val rect = placed[cellKey] ?: continue
                m.measure(androidx.compose.ui.unit.Constraints.fixed(rect.width, rect.height)).place(rect.left, rect.top)
            }
        }
    }
}
