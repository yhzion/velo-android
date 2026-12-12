package io.github.yhzion.velo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.SearchColors
import io.github.yhzion.velo.ui.theme.SurfaceColors
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal const val SEARCH_COLORS_SETTING = "searchColors"
internal const val SEARCH_DEBOUNCE_MS = 150L
internal const val SEARCH_SPINNER_DELAY_MS = 150L
internal const val SEARCH_TICK_DELAY_MS = 120L
internal const val SEARCH_IDLE_REFRESH_MS = 250L
internal const val SEARCH_ANIM_MS = 150
internal val SEARCH_NARROW_PANE_WIDTH = 264.dp

/** The bit each search option sets in the mask handed to the native `paneFind` (#928). */
internal const val SEARCH_OPT_CASE = 1
internal const val SEARCH_OPT_REGEX = 2
internal const val SEARCH_OPT_WORD = 4
internal const val SEARCH_OPT_ALL = SEARCH_OPT_CASE or SEARCH_OPT_REGEX or SEARCH_OPT_WORD

/** How many option bits [mask] has on, for the tune button's spoken name (#928). */
internal fun searchOptionCount(mask: Int): Int = Integer.bitCount(mask and SEARCH_OPT_ALL)

/** [mask] with [option] switched [on]: the chip hands back the state its switch moved to (#928). */
internal fun withSearchOption(mask: Int, option: Int, on: Boolean): Int =
    if (on) mask or option else mask and option.inv()

/** Format a [Color] as `#RRGGBB` for the core's `searchColors` setting (#911). */
internal fun colorToHexRgb(color: Color): String = String.format(Locale.US, "#%06X", color.toArgb() and 0xFFFFFF)

/** JSON wire payload for `setting{searchColors}` pushed from `VeloPalettes.dark.search` (#911). */
internal fun searchColorsSetting(colors: SearchColors): JsonObject = buildJsonObject {
    put("highlight", colorToHexRgb(colors.highlight))
    put("onHighlight", colorToHexRgb(colors.onHighlight))
    put("active", colorToHexRgb(colors.active))
    put("onActive", colorToHexRgb(colors.onActive))
}

/**
 * Per-connection search state shared between [Workspace] and the searched [PaneCard] (#911).
 * Keeping [query] here lets it survive pane switches and closing/reopening search in the same
 * connection without threading parameters through `TabStage`/`LayoutTree`.
 */
internal class PaneSearchHost {
    var targetBlock by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    /** The option mask and whether row 2 is open; both live here so they survive like [query] (#928). */
    var options by mutableIntStateOf(0)
    var optionsExpanded by mutableStateOf(false)
    var onClose: () -> Unit = {}
    internal var disposed: Boolean = false
}

/**
 * Creates and owns a [PaneSearchHost] for [conn] (#911). Replacing [conn] (remote switch) or
 * leaving the owner (`Workspace` -> pairing/Tailscale screen) clears any active native search on
 * the old connection, while remounting `PaneCard` under the same host preserves it.
 */
@Composable
internal fun rememberPaneSearchHost(conn: HostConnection): PaneSearchHost {
    val host = remember(conn) { PaneSearchHost() }
    DisposableEffect(conn, host) {
        onDispose {
            val block = host.targetBlock
            host.disposed = true
            host.targetBlock = null
            if (block != null) {
                conn.searchGate.clearSync(block) { conn.find(block, "", 0, 0, 0) }
            }
        }
    }
    return host
}

internal val LocalPaneSearch = staticCompositionLocalOf<PaneSearchHost?> { null }

/**
 * Serializes off-UI-thread `find` calls for one connection and drops stale work (#911).
 * Every query change, clear or close advances [block]'s epoch on the UI thread before launching
 * its call; each serialized call re-checks the epoch inside [orderLock] after acquiring [mutex]
 * so a cancelled coroutine's late query find can never land after a clear.
 */
internal class SearchFindGate(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val mutex = Mutex()
    private val orderLock = Any()
    private val epochs = ConcurrentHashMap<String, AtomicLong>()

    private fun counter(block: String): AtomicLong = epochs.computeIfAbsent(block) { AtomicLong(0L) }

    fun advance(block: String): Long = counter(block).incrementAndGet()

    suspend fun runIfCurrent(block: String, expectedEpoch: Long, call: () -> Long): Long? =
        withContext(dispatcher) {
            mutex.withLock {
                synchronized(orderLock) {
                    if (counter(block).get() != expectedEpoch) return@withLock null
                    call()
                }
            }
        }

    suspend fun runClear(block: String, expectedEpoch: Long, call: () -> Long): Long? =
        withContext(NonCancellable + dispatcher) {
            mutex.withLock {
                synchronized(orderLock) {
                    if (counter(block).get() != expectedEpoch) return@withLock null
                    call()
                }
            }
        }

    /** Synchronous clear for `onDispose`: advances [block]'s epoch and clears under [orderLock]. */
    fun clearSync(block: String, call: () -> Long) {
        val clearEpoch = advance(block)
        synchronized(orderLock) {
            if (counter(block).get() == clearEpoch) call()
        }
    }
}

/** Decoded result of `VeloCore.paneFind` / `HostConnection.find`. */
internal sealed interface NativeFindResult {
    data object Unavailable : NativeFindResult
    /** The native matcher refused the pattern (`-2`): the regular expression is invalid (#928). */
    data object Invalid : NativeFindResult
    data class Found(val count: Int, val position: Int, val pending: Boolean) : NativeFindResult
}

/** The packing is `-1` unavailable, `-2` invalid regex, else pending/count/position (#928). */
internal fun decodeFindResult(raw: Long): NativeFindResult {
    if (raw == -2L) return NativeFindResult.Invalid
    if (raw < 0) return NativeFindResult.Unavailable
    val pending = (raw and (1L shl 62)) != 0L
    val count = ((raw ushr 32) and 0x3fffffff).toInt()
    val position = raw.toInt()
    return NativeFindResult.Found(count = count, position = position, pending = pending)
}

/** The last completed (non-pending) search outcome for the bar's count slot. */
internal sealed interface SearchTerminalState {
    data class Matches(val position: Int, val count: Int) : SearchTerminalState
    data object NoMatches : SearchTerminalState
    data object Unavailable : SearchTerminalState
    /** The pattern did not compile, so the slot says that instead of a count (#928). */
    data object Invalid : SearchTerminalState
}

internal enum class CountTone { Primary, Secondary, Danger }

/**
 * What the count slot displays right now (#911, #928). On a narrow pane the slot moves below the
 * query row instead of sharing the field with the query, so the strings stay the sheet's full
 * words at every width.
 */
internal sealed interface SearchCountSlot {
    data object Blank : SearchCountSlot
    data object Spinner : SearchCountSlot
    data class Text(
        val shown: String,
        val spoken: String = shown,
        val tone: CountTone,
    ) : SearchCountSlot
}

/**
 * Pure state machine for the search bar's count slot and navigation buttons (#911, #928).
 * - Empty query: blank slot, prev/next disabled.
 * - Typing or running within the first 150 ms: keeps the last terminal text (no flicker).
 * - Still running past 150 ms: shows the 14 dp spinner ("Searching", not a live region).
 * - Terminal result: swaps directly to `"n of m"`, `"No matches"`, `"Unavailable"`
 *   (spoken `"Search unavailable"`), or `"Invalid"` (spoken `"Invalid regular expression"`).
 * [options] is the mask every find for this query carries; clearing the query keeps it (#928).
 */
internal data class PaneSearchState(
    val query: String = "",
    val lastTerminal: SearchTerminalState? = null,
    val running: Boolean = false,
    val showSpinner: Boolean = false,
    val options: Int = 0,
) {
    val countSlot: SearchCountSlot
        get() = when {
            query.isEmpty() -> SearchCountSlot.Blank
            running && showSpinner -> SearchCountSlot.Spinner
            else -> when (val t = lastTerminal) {
                null -> SearchCountSlot.Blank
                is SearchTerminalState.Matches -> SearchCountSlot.Text("${t.position} of ${t.count}", tone = CountTone.Primary)
                SearchTerminalState.NoMatches -> SearchCountSlot.Text("No matches", tone = CountTone.Secondary)
                SearchTerminalState.Unavailable -> SearchCountSlot.Text("Unavailable", spoken = "Search unavailable", tone = CountTone.Danger)
                SearchTerminalState.Invalid -> SearchCountSlot.Text("Invalid", spoken = "Invalid regular expression", tone = CountTone.Danger)
            }
        }

    val canNavigate: Boolean
        get() = query.isNotEmpty() && lastTerminal is SearchTerminalState.Matches && lastTerminal.count > 0

    /** Whether the last result refused the pattern; the field exposes this as a semantics error (#928). */
    val invalidPattern: Boolean
        get() = query.isNotEmpty() && lastTerminal == SearchTerminalState.Invalid

    fun onEmpty(): PaneSearchState = PaneSearchState(options = options)

    fun onQueryChanged(next: String): PaneSearchState =
        if (next.isEmpty()) onEmpty()
        else copy(query = next, running = false, showSpinner = false)

    fun onSearchStarted(): PaneSearchState =
        if (query.isEmpty()) onEmpty()
        else copy(running = true, showSpinner = false)

    fun onSpinnerDue(): PaneSearchState =
        if (query.isNotEmpty() && running) copy(showSpinner = true) else this

    fun onNativeResult(result: NativeFindResult): PaneSearchState = when (result) {
        NativeFindResult.Unavailable -> copy(
            lastTerminal = SearchTerminalState.Unavailable,
            running = false,
            showSpinner = false,
        )
        NativeFindResult.Invalid -> copy(
            lastTerminal = SearchTerminalState.Invalid,
            running = false,
            showSpinner = false,
        )
        is NativeFindResult.Found -> if (result.pending) {
            copy(running = true)
        } else {
            copy(
                lastTerminal = if (result.count > 0) SearchTerminalState.Matches(result.position, result.count) else SearchTerminalState.NoMatches,
                running = false,
                showSpinner = false,
            )
        }
    }
}

/**
 * Per-pane animated overlay host for [PaneSearchBar], mounted inside `PaneCard`'s `Box` (#911).
 * Clears native search highlights as soon as search closes on this pane, while keeping [PaneSearchHost.query].
 */
@Composable
internal fun PaneSearchOverlay(
    host: PaneSearchHost,
    conn: HostConnection,
    block: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val active = host.targetBlock == block
    var wasActive by remember(conn, block) { mutableStateOf(false) }
    LaunchedEffect(conn, block, active) {
        if (active) {
            wasActive = true
        } else if (wasActive) {
            wasActive = false
            if (host.targetBlock != block) {
                val clearEpoch = conn.searchGate.advance(block)
                conn.searchGate.runClear(block, clearEpoch) { conn.find(block, "", 0, 0, 0) }
            }
        }
    }
    DisposableEffect(conn, block) {
        onDispose {
            // Keep the native search and its selection alive if `PaneCard` merely remounted for
            // the same target (zoom toggle, sibling close, docked<->floating, #911). When the
            // owner disposed (`host.disposed`), `rememberPaneSearchHost` already cleared it once.
            if (wasActive && !host.disposed && host.targetBlock != block) {
                wasActive = false
                conn.searchGate.clearSync(block) { conn.find(block, "", 0, 0, 0) }
            }
        }
    }
    AnimatedVisibility(
        visible = active,
        enter = fadeIn(tween(SEARCH_ANIM_MS)) + slideInVertically(tween(SEARCH_ANIM_MS)) { -it / 2 },
        exit = fadeOut(tween(SEARCH_ANIM_MS)) + slideOutVertically(tween(SEARCH_ANIM_MS)) { -it / 2 },
        modifier = modifier.fillMaxWidth(),
    ) {
        PaneSearchBar(
            conn = conn,
            block = block,
            label = label,
            query = host.query,
            onQueryChange = { host.query = it },
            onClose = host.onClose,
            active = active,
            clearOnDispose = false,
            options = host.options,
            onOptionsChange = { host.options = it },
            optionsExpanded = host.optionsExpanded,
            onOptionsExpandedChange = { host.optionsExpanded = it },
        )
    }
}

/**
 * Runs one open non-empty search query until cancelled or superseded (#911, #928).
 *
 * Debounces user edits ([debounce]), serializes every call through [gate], ticks at
 * [SEARCH_TICK_DELAY_MS] while the core reports `pending`, and after each terminal answer waits
 * [SEARCH_IDLE_REFRESH_MS] before re-running `find(query, 0, insetPx, options)`. That idle re-feed
 * is Ghostty's own contract (`search.h`: "keep feeding periodically while the search is in use, even
 * after it reports complete") so new terminal output updates counts and highlights without the
 * removed per-keystroke 16 ms / 200 ms UI-thread loop. Across a refresh, the previous terminal
 * text stays in the count slot until a refreshed terminal answer replaces it, and the spinner
 * appears only if a scan stays pending past [SEARCH_SPINNER_DELAY_MS]. [options] rides every call.
 */
internal suspend fun runPaneSearchLoop(
    block: String,
    query: String,
    options: Int,
    debounce: Boolean,
    gate: SearchFindGate,
    epoch: Long,
    currentInsetPx: () -> Int,
    onState: ((PaneSearchState) -> PaneSearchState) -> Unit,
    invokeFind: (needle: String, direction: Int, topInsetPx: Int, options: Int) -> Long,
) = coroutineScope {
    if (debounce) delay(SEARCH_DEBOUNCE_MS)
    var firstRun = true
    while (true) {
        if (firstRun) onState { it.onSearchStarted() }
        var spinner: Job? = if (firstRun) {
            launch {
                delay(SEARCH_SPINNER_DELAY_MS)
                onState { it.onSpinnerDue() }
            }
        } else null
        try {
            while (true) {
                val raw = gate.runIfCurrent(block, epoch) { invokeFind(query, 0, currentInsetPx(), options) } ?: return@coroutineScope
                val decoded = decodeFindResult(raw)
                if (decoded is NativeFindResult.Found && decoded.pending) {
                    if (spinner == null) {
                        onState { it.onSearchStarted() }
                        spinner = launch {
                            delay(SEARCH_SPINNER_DELAY_MS)
                            onState { it.onSpinnerDue() }
                        }
                    }
                    delay(SEARCH_TICK_DELAY_MS)
                    continue
                }
                spinner?.cancel()
                spinner = null
                onState { it.onNativeResult(decoded) }
                break
            }
        } finally {
            spinner?.cancel()
        }
        firstRun = false
        delay(SEARCH_IDLE_REFRESH_MS)
    }
}

/**
 * Event-driven pane search bar shared by Workspace search and copy-mode search (#911, #928).
 * Debounces typed queries, executes native `find` off the UI thread through `conn.searchGate`,
 * ticks at 120 ms while pending, refreshes at 250 ms idle so terminal output updates hits and
 * counts, and reports its measured bottom offset as a top inset for scroll-to-hit. The option mask
 * and row-2 state come from the host, so they survive a pane switch like its query; a changed mask
 * re-runs the search at once, while typed edits debounce.
 */
@Composable
internal fun PaneSearchBar(
    conn: HostConnection,
    block: String,
    label: String,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    clearOnDispose: Boolean = true,
    options: Int = 0,
    onOptionsChange: (Int) -> Unit = {},
    optionsExpanded: Boolean = false,
    onOptionsExpandedChange: (Boolean) -> Unit = {},
) {
    var state by remember(conn, block) { mutableStateOf(PaneSearchState(query = query, options = options)) }
    // A retained non-empty query when opening runs right away; user edits debounce by 150 ms.
    var debounceNext by remember(conn, block) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var navJob by remember(conn, block) { mutableStateOf<Job?>(null) }
    var activeEpoch by remember(conn, block) { mutableStateOf(0L) }
    val defaultInsetPx = with(LocalDensity.current) { (8.dp + 48.dp).roundToPx() }
    var barBottomPx by remember { mutableIntStateOf(0) }
    val currentInsetPx by rememberUpdatedState(if (barBottomPx > 0) barBottomPx else defaultInsetPx)
    val currentQuery by rememberUpdatedState(query)
    val currentActive by rememberUpdatedState(active)
    val currentOptions by rememberUpdatedState(options)

    fun move(step: Int) {
        if (!currentActive || !state.canNavigate) return
        val targetQuery = currentQuery
        val targetOptions = currentOptions
        val targetEpoch = activeEpoch
        if (targetQuery.isEmpty()) return
        navJob?.cancel()
        navJob = scope.launch {
            val raw = conn.searchGate.runIfCurrent(block, targetEpoch) {
                conn.find(block, targetQuery, step, currentInsetPx, targetOptions)
            } ?: return@launch
            if (currentQuery != targetQuery || currentOptions != targetOptions || !currentActive) return@launch
            var decoded = decodeFindResult(raw)
            while (decoded is NativeFindResult.Found && decoded.pending) {
                delay(SEARCH_TICK_DELAY_MS)
                if (currentQuery != targetQuery || currentOptions != targetOptions || !currentActive) return@launch
                val nextRaw = conn.searchGate.runIfCurrent(block, targetEpoch) {
                    conn.find(block, targetQuery, 0, currentInsetPx, targetOptions)
                } ?: return@launch
                decoded = decodeFindResult(nextRaw)
            }
            if (currentQuery == targetQuery && currentOptions == targetOptions && currentActive) {
                state = state.onNativeResult(decoded)
            }
        }
    }

    LaunchedEffect(conn, block, query, active, options) {
        navJob?.cancel()
        if (!active) return@LaunchedEffect
        val epoch = conn.searchGate.advance(block)
        activeEpoch = epoch
        if (query.isEmpty()) {
            state = state.onEmpty().copy(options = options)
            conn.searchGate.runClear(block, epoch) { conn.find(block, "", 0, 0, 0) }
            return@LaunchedEffect
        }
        // A changed option re-runs at once; only typed edits debounce (#928).
        val optionsChanged = options != state.options
        state = state.onQueryChanged(query).copy(options = options)
        val shouldDebounce = debounceNext && !optionsChanged
        debounceNext = true
        // A retained query (or a chip change) starts without a debounce. Wait one frame so the bar's
        // measured bottom, including the reserved narrow status row or a just-opened chip row, is
        // the inset this first find scrolls to — the hit must never be revealed under the bar (#928).
        if (!shouldDebounce) withFrameNanos { }
        runPaneSearchLoop(
            block = block,
            query = query,
            options = options,
            debounce = shouldDebounce,
            gate = conn.searchGate,
            epoch = epoch,
            currentInsetPx = { currentInsetPx },
            onState = { transform -> state = transform(state) },
            invokeFind = { needle, dir, inset, mask -> conn.find(block, needle, dir, inset, mask) },
        )
    }

    if (clearOnDispose) {
        DisposableEffect(conn, block) {
            onDispose { conn.searchGate.clearSync(block) { conn.find(block, "", 0, 0, 0) } }
        }
    }

    val focus = remember { FocusRequester() }
    val ime = LocalSoftwareKeyboardController.current
    LaunchedEffect(active) {
        if (active) {
            focus.requestFocus()
            ime?.show()
        }
    }

    PaneSearchBarContent(
        query = query,
        state = state,
        label = label,
        onQueryChange = { next ->
            debounceNext = true
            onQueryChange(next)
        },
        onPrev = { move(-1) },
        onNext = { move(1) },
        onClose = onClose,
        focus = focus,
        onBarBottomPx = { barBottomPx = it },
        active = active,
        modifier = modifier,
        options = options,
        onOptionsChange = onOptionsChange,
        optionsExpanded = optionsExpanded,
        onOptionsExpandedChange = onOptionsExpandedChange,
    )
}

/**
 * Pure presentation of the search bar, driven by [PaneSearchState] (#911, #928).
 */
@Composable
internal fun PaneSearchBarContent(
    query: String,
    state: PaneSearchState,
    label: String,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    focus: FocusRequester = remember { FocusRequester() },
    onBarBottomPx: (Int) -> Unit = {},
    active: Boolean = true,
    modifier: Modifier = Modifier,
    options: Int = 0,
    onOptionsChange: (Int) -> Unit = {},
    optionsExpanded: Boolean = false,
    onOptionsExpandedChange: (Boolean) -> Unit = {},
) {
    val overlay = VeloTheme.colors.overlay
    val fieldShape = RoundedCornerShape(10.dp)
    val fieldInteraction = remember { MutableInteractionSource() }
    val focused by fieldInteraction.collectIsFocusedAsState()
    val placeholder = "Find in $label"
    val fieldTextStyle = VeloTheme.type.body.copy(fontSize = 15.sp, lineHeight = 18.sp, color = overlay.text)
    // A narrow pane draws the status below the row in a step smaller so the query keeps the field.
    val countTextStyle = VeloTheme.type.caption.copy(fontSize = 12.sp, lineHeight = 14.sp, fontFeatureSettings = "tnum")
    val narrowCountTextStyle = countTextStyle.copy(fontSize = 11.sp)

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < SEARCH_NARROW_PANE_WIDTH
        val sideInset = if (narrow) 0.dp else 8.dp
        Box(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { onBarBottomPx(it.height) }
                .padding(top = 8.dp, start = sideInset, end = sideInset),
        ) {
            OverlaySurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pane-search-bar")
                    .onPreviewKeyEvent {
                        if (!active || it.key != Key.Escape) return@onPreviewKeyEvent false
                        if (it.type == KeyEventType.KeyUp) onClose()
                        true
                    },
                shape = RoundedCornerShape(14.dp),
                borderColor = overlay.glassEdge,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SearchTuneButton(
                            optionCount = searchOptionCount(options),
                            expanded = optionsExpanded,
                            overlay = overlay,
                            onClick = {
                                onOptionsExpandedChange(!optionsExpanded)
                                // The tune button must not take the caret from the field (#928).
                                focus.requestFocus()
                            },
                        )
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 2.dp)
                                .focusRequester(focus)
                                .semantics {
                                    contentDescription = placeholder
                                    if (state.invalidPattern) error("Invalid regular expression")
                                }
                                .onPreviewKeyEvent {
                                    if (!active || (it.key != Key.Enter && it.key != Key.NumPadEnter)) return@onPreviewKeyEvent false
                                    if (it.type == KeyEventType.KeyUp) {
                                        if (it.isShiftPressed) onPrev() else onNext()
                                    }
                                    true
                                },
                            singleLine = true,
                            textStyle = fieldTextStyle,
                            cursorBrush = SolidColor(overlay.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { if (active) onNext() }),
                            interactionSource = fieldInteraction,
                            decorationBox = { innerTextField ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(32.dp)
                                        .clip(fieldShape)
                                        .background(overlay.glass)
                                        .border(
                                            width = if (focused) 1.5.dp else VeloTheme.sizes.edge,
                                            color = if (focused) overlay.accent else overlay.glassEdge,
                                            shape = fieldShape,
                                        )
                                        .padding(horizontal = if (narrow) 5.dp else 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.weight(1f).testTag("pane-search-query"), contentAlignment = Alignment.CenterStart) {
                                        if (query.isEmpty()) {
                                            Text(
                                                text = placeholder,
                                                modifier = Modifier.clearAndSetSemantics {},
                                                style = fieldTextStyle,
                                                color = overlay.secondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        innerTextField()
                                    }
                                    if (!narrow) {
                                        val slot = state.countSlot
                                        if (slot != SearchCountSlot.Blank) {
                                            Spacer(Modifier.width(6.dp))
                                            SearchCountStatus(slot, countTextStyle, overlay)
                                        }
                                    }
                                }
                            },
                        )
                        SearchIconButton(Icons.Default.KeyboardArrowUp, "Previous match", onPrev, enabled = state.canNavigate, overlay = overlay, tag = "pane-search-prev")
                        SearchIconButton(Icons.Default.KeyboardArrowDown, "Next match", onNext, enabled = state.canNavigate, overlay = overlay, tag = "pane-search-next")
                        SearchIconButton(Icons.Default.Close, "Close search", onClose, overlay = overlay, tag = "pane-search-close")
                    }
                    // A narrow pane moves the count below the row instead of letting it squeeze the
                    // query and caret: the field keeps its full width and the sheet's full wording
                    // still fits the bar (#928).
                    if (narrow && query.isNotEmpty()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp, start = 4.dp, end = 4.dp)
                                .height(16.dp)
                                .testTag("pane-search-count-row"),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SearchCountStatus(state.countSlot, narrowCountTextStyle, overlay)
                        }
                    }
                    if (optionsExpanded) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .height(30.dp),
                        ) {
                            SearchOptionChip("Case", options and SEARCH_OPT_CASE != 0, Modifier.weight(1f), overlay) { on ->
                                onOptionsChange(withSearchOption(options, SEARCH_OPT_CASE, on))
                            }
                            Spacer(Modifier.width(6.dp))
                            SearchOptionChip("Regex", options and SEARCH_OPT_REGEX != 0, Modifier.weight(1f), overlay) { on ->
                                onOptionsChange(withSearchOption(options, SEARCH_OPT_REGEX, on))
                            }
                            Spacer(Modifier.width(6.dp))
                            SearchOptionChip("Word", options and SEARCH_OPT_WORD != 0, Modifier.weight(1f), overlay) { on ->
                                onOptionsChange(withSearchOption(options, SEARCH_OPT_WORD, on))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 36 dp visual button inside the 40 dp search row with a 48 dp touch target (#911). */
@Composable
private fun SearchIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    overlay: SurfaceColors = VeloTheme.colors.overlay,
    tag: String? = null,
) {
    val tint = if (enabled) overlay.text else overlay.disabled
    val interaction = remember { MutableInteractionSource() }
    val indication = LocalIndication.current
    Box(Modifier.size(36.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .requiredSize(48.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .indication(interaction, indication),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription, Modifier.size(20.dp), tint = tint)
            }
        }
    }
}

/**
 * The tune button that opens row 2: 36 dp visual in a 48 dp target, glassSelected while the row is
 * open, and a 7 dp accent dot while any option is on and the row is closed (#928). Its spoken name
 * carries the number of options on and the row's state.
 */
@Composable
private fun SearchTuneButton(
    optionCount: Int,
    expanded: Boolean,
    overlay: SurfaceColors,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val indication = LocalIndication.current
    val name = "Search options, $optionCount on, ${if (expanded) "expanded" else "collapsed"}"
    Box(Modifier.size(36.dp).testTag("pane-search-tune"), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .requiredSize(48.dp)
                .semantics { contentDescription = name }
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (expanded) overlay.glassSelected else Color.Transparent)
                    .indication(interaction, indication),
                contentAlignment = Alignment.Center,
            ) {
                TuneGlyph(overlay.text, Modifier.size(18.dp))
            }
        }
        if (!expanded && optionCount > 0) {
            // 7 dp accent inside the sheet's 1.5 dp surface ring: the ring is drawn as a 10 dp
            // circle so the accent keeps its full size and the dot sits 5 dp from the button edges.
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-3.5).dp, y = 3.5.dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(overlay.surface)
                    .testTag("pane-search-options-dot"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(overlay.accent),
                )
            }
        }
    }
}

/** Three slider rows, the tune mark the sheet draws beside the field (#928). */
@Composable
private fun TuneGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = 1.5.dp.toPx()
        val ys = floatArrayOf(size.height * 0.22f, size.height * 0.5f, size.height * 0.78f)
        val knobs = floatArrayOf(size.width * 0.68f, size.width * 0.34f, size.width * 0.60f)
        for (i in ys.indices) {
            drawLine(color, Offset(size.width * 0.08f, ys[i]), Offset(size.width * 0.92f, ys[i]), strokeWidth = stroke, cap = StrokeCap.Round)
            drawCircle(color, radius = stroke * 1.5f, center = Offset(knobs[i], ys[i]))
        }
    }
}

/**
 * One option chip of row 2: a switch 30 dp tall, accent-filled with an onAccent label when on and
 * glass with a secondary label when off; its label is its accessible name (#928).
 */
@Composable
private fun SearchOptionChip(
    label: String,
    on: Boolean,
    modifier: Modifier = Modifier,
    overlay: SurfaceColors,
    onToggle: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(15.dp)
    val labelStyle = VeloTheme.type.caption.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val base = modifier
        .height(30.dp)
        .clip(shape)
        .background(if (on) overlay.accent else overlay.glass)
    val framed = if (on) base else base.border(VeloTheme.sizes.edge, overlay.glassEdge, shape)
    Box(
        framed
            .toggleable(value = on, role = Role.Switch, onValueChange = onToggle)
            .testTag("pane-search-chip-$label"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = labelStyle,
            color = if (on) overlay.onAccent else overlay.secondary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** The count slot's content: spinner, or the sheet's terminal text with its polite live region. */
@Composable
private fun SearchCountStatus(slot: SearchCountSlot, style: TextStyle, overlay: SurfaceColors) {
    when (slot) {
        SearchCountSlot.Blank -> Unit
        SearchCountSlot.Spinner -> CircularProgressIndicator(
            modifier = Modifier
                .size(14.dp)
                .semantics { contentDescription = "Searching" },
            color = overlay.secondary,
            strokeWidth = 2.dp,
        )
        is SearchCountSlot.Text -> Text(
            text = slot.shown,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                if (slot.spoken != slot.shown) contentDescription = slot.spoken
            },
            style = style,
            color = when (slot.tone) {
                CountTone.Primary -> overlay.text
                CountTone.Secondary -> overlay.secondary
                CountTone.Danger -> overlay.dangerText
            },
            maxLines = 1,
            softWrap = false,
        )
    }
}
