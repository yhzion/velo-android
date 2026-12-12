package io.github.yhzion.velo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.SearchColors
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
                conn.searchGate.clearSync(block) { conn.find(block, "", 0, 0) }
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
    data class Found(val count: Int, val position: Int, val pending: Boolean) : NativeFindResult
}

internal fun decodeFindResult(raw: Long): NativeFindResult {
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
}

internal enum class CountTone { Primary, Secondary, Danger }

/** What the trailing count slot inside the search field displays right now (#911). */
internal sealed interface SearchCountSlot {
    data object Blank : SearchCountSlot
    data object Spinner : SearchCountSlot
    data class Text(val shown: String, val spoken: String = shown, val tone: CountTone) : SearchCountSlot
}

/**
 * Pure state machine for the search bar's count slot and navigation buttons (#911).
 * - Empty query: blank slot, prev/next disabled.
 * - Typing or running within the first 150 ms: keeps the last terminal text (no flicker).
 * - Still running past 150 ms: shows the 14 dp spinner ("Searching", not a live region).
 * - Terminal result: swaps directly to `"n of m"`, `"No matches"`, or `"Unavailable"`
 *   (spoken `"Search unavailable"`).
 * - Prev/next are enabled only when the last terminal state has at least one hit.
 */
internal data class PaneSearchState(
    val query: String = "",
    val lastTerminal: SearchTerminalState? = null,
    val running: Boolean = false,
    val showSpinner: Boolean = false,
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
            }
        }

    val canNavigate: Boolean
        get() = query.isNotEmpty() && lastTerminal is SearchTerminalState.Matches && lastTerminal.count > 0

    fun onEmpty(): PaneSearchState = PaneSearchState()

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
                conn.searchGate.runClear(block, clearEpoch) { conn.find(block, "", 0, 0) }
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
                conn.searchGate.clearSync(block) { conn.find(block, "", 0, 0) }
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
        )
    }
}

/**
 * Runs one open non-empty search query until cancelled or superseded (#911).
 *
 * Debounces user edits ([debounce]), serializes every call through [gate], ticks at
 * [SEARCH_TICK_DELAY_MS] while the core reports `pending`, and after each terminal answer waits
 * [SEARCH_IDLE_REFRESH_MS] before re-running `find(query, 0, insetPx)`. That idle re-feed is
 * Ghostty's own contract (`search.h`: "keep feeding periodically while the search is in use, even
 * after it reports complete") so new terminal output updates counts and highlights without the
 * removed per-keystroke 16 ms / 200 ms UI-thread loop. Across a refresh, the previous terminal
 * text stays in the count slot until a refreshed terminal answer replaces it, and the spinner
 * appears only if a scan stays pending past [SEARCH_SPINNER_DELAY_MS].
 */
internal suspend fun runPaneSearchLoop(
    block: String,
    query: String,
    debounce: Boolean,
    gate: SearchFindGate,
    epoch: Long,
    currentInsetPx: () -> Int,
    onState: ((PaneSearchState) -> PaneSearchState) -> Unit,
    invokeFind: (needle: String, direction: Int, topInsetPx: Int) -> Long,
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
                val raw = gate.runIfCurrent(block, epoch) { invokeFind(query, 0, currentInsetPx()) } ?: return@coroutineScope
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
 * Event-driven pane search bar shared by Workspace search and copy-mode search (#911).
 * Debounces typed queries, executes native `find` off the UI thread through `conn.searchGate`,
 * ticks at 120 ms while pending, refreshes at 250 ms idle so terminal output updates hits and
 * counts, and reports its measured bottom offset as a top inset for scroll-to-hit.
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
) {
    var state by remember(conn, block) { mutableStateOf(PaneSearchState(query = query)) }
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

    fun move(step: Int) {
        if (!currentActive || !state.canNavigate) return
        val targetQuery = currentQuery
        val targetEpoch = activeEpoch
        if (targetQuery.isEmpty()) return
        navJob?.cancel()
        navJob = scope.launch {
            val raw = conn.searchGate.runIfCurrent(block, targetEpoch) {
                conn.find(block, targetQuery, step, currentInsetPx)
            } ?: return@launch
            if (currentQuery != targetQuery || !currentActive) return@launch
            var decoded = decodeFindResult(raw)
            while (decoded is NativeFindResult.Found && decoded.pending) {
                delay(SEARCH_TICK_DELAY_MS)
                if (currentQuery != targetQuery || !currentActive) return@launch
                val nextRaw = conn.searchGate.runIfCurrent(block, targetEpoch) {
                    conn.find(block, targetQuery, 0, currentInsetPx)
                } ?: return@launch
                decoded = decodeFindResult(nextRaw)
            }
            if (currentQuery == targetQuery && currentActive) {
                state = state.onNativeResult(decoded)
            }
        }
    }

    LaunchedEffect(conn, block, query, active) {
        navJob?.cancel()
        if (!active) return@LaunchedEffect
        val epoch = conn.searchGate.advance(block)
        activeEpoch = epoch
        if (query.isEmpty()) {
            state = state.onEmpty()
            conn.searchGate.runClear(block, epoch) { conn.find(block, "", 0, 0) }
            return@LaunchedEffect
        }
        state = state.onQueryChanged(query)
        val shouldDebounce = debounceNext
        debounceNext = true
        runPaneSearchLoop(
            block = block,
            query = query,
            debounce = shouldDebounce,
            gate = conn.searchGate,
            epoch = epoch,
            currentInsetPx = { currentInsetPx },
            onState = { transform -> state = transform(state) },
            invokeFind = { needle, dir, inset -> conn.find(block, needle, dir, inset) },
        )
    }

    if (clearOnDispose) {
        DisposableEffect(conn, block) {
            onDispose { conn.searchGate.clearSync(block) { conn.find(block, "", 0, 0) } }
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
    )
}

/** Pure presentation of the search bar, driven by [PaneSearchState] (#911). */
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
) {
    val overlay = VeloTheme.colors.overlay
    val fieldShape = RoundedCornerShape(10.dp)
    val fieldInteraction = remember { MutableInteractionSource() }
    val focused by fieldInteraction.collectIsFocusedAsState()
    val placeholder = "Find in $label"
    val fieldTextStyle = VeloTheme.type.body.copy(fontSize = 15.sp, lineHeight = 18.sp, color = overlay.text)
    val countTextStyle = VeloTheme.type.caption.copy(fontSize = 12.sp, lineHeight = 14.sp, fontFeatureSettings = "tnum")

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val sideInset = if (maxWidth < SEARCH_NARROW_PANE_WIDTH) 0.dp else 8.dp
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
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(4.dp)
                        .height(40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 2.dp)
                            .focusRequester(focus)
                            .semantics { contentDescription = placeholder }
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
                                    .padding(horizontal = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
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
                                when (val slot = state.countSlot) {
                                    SearchCountSlot.Blank -> Unit
                                    SearchCountSlot.Spinner -> {
                                        Spacer(Modifier.width(6.dp))
                                        CircularProgressIndicator(
                                            modifier = Modifier
                                                .size(14.dp)
                                                .semantics { contentDescription = "Searching" },
                                            color = overlay.secondary,
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                    is SearchCountSlot.Text -> {
                                        Spacer(Modifier.width(6.dp))
                                        val color = when (slot.tone) {
                                            CountTone.Primary -> overlay.text
                                            CountTone.Secondary -> overlay.secondary
                                            CountTone.Danger -> overlay.dangerText
                                        }
                                        Text(
                                            text = slot.shown,
                                            modifier = Modifier.semantics {
                                                liveRegion = LiveRegionMode.Polite
                                                if (slot.spoken != slot.shown) contentDescription = slot.spoken
                                            },
                                            style = countTextStyle,
                                            color = color,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        },
                    )
                    SearchIconButton(Icons.Default.KeyboardArrowUp, "Previous match", onPrev, enabled = state.canNavigate)
                    SearchIconButton(Icons.Default.KeyboardArrowDown, "Next match", onNext, enabled = state.canNavigate)
                    SearchIconButton(Icons.Default.Close, "Close search", onClose)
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
) {
    val overlay = VeloTheme.colors.overlay
    val tint = if (enabled) overlay.text else overlay.disabled
    val interaction = remember { MutableInteractionSource() }
    val indication = LocalIndication.current
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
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
