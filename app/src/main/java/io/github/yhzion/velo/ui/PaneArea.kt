package io.github.yhzion.velo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.*
import kotlin.math.abs
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.core.shellBlock
import io.github.yhzion.velo.core.takesInput
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.glass
import io.github.yhzion.velo.ui.theme.GlassCapsule
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded

/** The empty pane area's words for a remote that is not connected. */
internal fun statusText(status: String, noNetwork: Boolean = false) = connectionPhase(status, removed = false, noNetwork = noNetwork).words

/** Why the pane area of a connected remote has no tab to draw. */
private enum class EmptyPanes { Loading, NoTabs, NoneChosen, NoSessions }

/**
 * Why the pane area of a connected remote is empty. Selecting a session drops the view of the
 * one shown before at once; `windows` stays empty until the attach answer brings the new one's
 * own view. Until then the session's row has no tabs, the tabs the core read while it followed
 * the session, or no row at all (a session just made). So its tabs are known only when
 * `windows` has them or its row has none. A row with none before the answer comes from the
 * followed view, which the session's events keep current: New Tab is right then too.
 */
private fun emptyPanes(state: UiState): EmptyPanes {
    // Sessions listed and none selected: the attach was refused, or the remote is parked.
    val session = state.session ?: return if (state.sessions.isEmpty()) EmptyPanes.NoSessions else EmptyPanes.NoneChosen
    val known = state.windows.isNotEmpty() || sessionWithoutTabs(state, session)
    return if (known) EmptyPanes.NoTabs else EmptyPanes.Loading
}

/** What the pane area says when it has no tab. [remote]: the label this phone saved the remote under. */
internal fun emptyText(state: UiState, remote: String, noNetwork: Boolean = false) = when (state.status) {
    "connected" -> when (emptyPanes(state)) {
        EmptyPanes.Loading -> "Loading…"
        EmptyPanes.NoTabs -> "No tabs in this session"
        EmptyPanes.NoneChosen -> "Choose a session in the sidebar."
        EmptyPanes.NoSessions -> if (remote.isEmpty()) "No sessions" else "No sessions on $remote"
    }
    else -> statusText(state.status, noNetwork)
}

/** A button of the empty pane area, with its [label]. */
internal enum class EmptyAction(val label: String) {
    NewSession("New Session"), NewTab("New Tab"), Reconnect("Reconnect"), CopyCommand("Copy command"), ShowRemotes("Show Remotes"),
    /** Asks Android for the leave to reach the phone's local network (#716). */
    AllowLocalNetwork("Allow Local Access"), OpenSettings("Open Settings"),
}

/**
 * The buttons of the empty pane area, so that the way out is on the screen and not in a menu. A
 * connected remote makes a tab in the selected session that has none, and a session when none
 * is listed. While the selected session's tabs are not known it offers nothing: New Tab would
 * make a real tab in a session that may have some. With sessions listed and none selected,
 * Show Remotes opens the sidebar to choose one, and New Session stays beside it. A remote that
 * is down offers Reconnect when its phase does, and Show Remotes, which opens the sidebar to go
 * to another one. The [removed] remote can only be left. Show Remotes is not offered while the
 * [sidebar] is open: it already shows the remotes. A remote that is down for a failure with a
 * one-line fix ([copyCommand], [failureNotice]) offers Copy command beside Reconnect
 * (convenience C). A remote that waits for the leave to the local network (#716) offers to ask
 * for it, and, once the system was asked from this screen ([localNetworkAsked]), the settings.
 */
internal fun emptyActions(
    state: UiState, removed: Boolean, sidebar: Boolean, copyCommand: Boolean = false, noNetwork: Boolean = false, localNetworkAsked: Boolean = false,
): List<EmptyAction> {
    val phase = connectionPhase(state.status, removed, noNetwork)
    val showRemotes = EmptyAction.ShowRemotes.takeIf { !sidebar }
    if (phase == ConnectionPhase.LocalNetwork) {
        return listOfNotNull(EmptyAction.AllowLocalNetwork, EmptyAction.OpenSettings.takeIf { localNetworkAsked }, showRemotes)
    }
    if (phase == ConnectionPhase.Connected) return when (emptyPanes(state)) {
        EmptyPanes.Loading -> emptyList()
        EmptyPanes.NoTabs -> listOf(EmptyAction.NewTab)
        EmptyPanes.NoneChosen -> listOfNotNull(showRemotes, EmptyAction.NewSession)
        EmptyPanes.NoSessions -> listOf(EmptyAction.NewSession)
    }
    val fix = EmptyAction.CopyCommand.takeIf { copyCommand && !removed }
    return listOfNotNull(EmptyAction.Reconnect.takeIf { phase.canReconnect }, fix, showRemotes)
}

/** What the capsule over the panes says while their input is paused ([paneInputPaused]). */
internal fun inputPausedText(mark: ConnectionMark) = "${mark.word} · Input is paused"

/**
 * The scrim leaves scrollback available. Only the notice and its reconnect button occupy
 * touch targets; reconnect uses the same eligibility as the connection menu.
 */
@Composable
internal fun BoxScope.InputPausedCover(
    mark: ConnectionMark, radius: Dp, icon: String, reason: String? = null, onReconnect: (() -> Unit)? = null,
) {
    val sizes = VeloTheme.sizes
    Box(Modifier.matchParentSize().clip(rounded(radius)).background(VeloTheme.colors.scrim))
    Column(Modifier.align(Alignment.TopCenter).padding(sizes.overlayMargin).widthIn(max = 360.dp)
        .glass(rounded(VeloTheme.radii.card)).pointerInput(Unit) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        InputPausedCapsule(mark, icon)
        if (!reason.isNullOrBlank()) Text(reason, Modifier.padding(horizontal = sizes.rowPadding),
            color = VeloTheme.surface.onGlass, style = VeloTheme.type.caption)
        if (mark.canReconnect && onReconnect != null) VeloButton("Reconnect", onReconnect, kind = ButtonKind.Text)
    }
}

/**
 * The capsule of [InputPausedCover]: [mark] supplies both the remote's [icon] state and the text. A screen reader
 * hears the state once, from the text; the mark is only drawn.
 */
@Composable
internal fun InputPausedCapsule(mark: ConnectionMark, icon: String, modifier: Modifier = Modifier) {
    val sizes = VeloTheme.sizes
    GlassCapsule(modifier) {
        Row(Modifier.padding(horizontal = sizes.rowPadding), verticalAlignment = Alignment.CenterVertically) {
            // Silent here (#343): the text beside it says the state, so a reader would hear it twice. The rail's mark keeps its words.
            ConnectionMarkIcon(mark, icon, Modifier.testTag("input-paused-mark").clearAndSetSemantics {}, ink = VeloTheme.surface.onGlass)
            Spacer(Modifier.width(sizes.rowGap / 2))
            // A live region: a reader hears the status change (Reconnecting… to Connection failed) while the cover stays.
            Text(inputPausedText(mark), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = VeloTheme.surface.onGlass, style = VeloTheme.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** What a pane whose plugin the server says cannot run now shows over its place, when the server gave no words (#1220). */
internal const val PaneUnavailableText = "This pane is not available right now."

/** The words of [PaneUnavailableCover]: the server's own [reason], else [PaneUnavailableText]. */
internal fun paneUnavailableText(reason: String): String = reason.trim().ifEmpty { PaneUnavailableText }

/**
 * Over the place of a pane whose plugin the server says cannot run now (#1220): its words on the glass card of the
 * paused panes' cover ([InputPausedCover]), in the pane and not in a dialog. The pane keeps its place, and its handle
 * and grip, drawn after this, stay above it. On the workspace a screen reader hears the words once, as they come, and
 * a tap only selects the pane ([onTap]): the pane takes no click, key or paste. A preview says nothing and takes no
 * touch, as its pane does.
 */
@Composable
private fun BoxScope.PaneUnavailableCover(reason: String, radius: Dp, preview: Boolean, onTap: () -> Unit) {
    val sizes = VeloTheme.sizes
    val tap by rememberUpdatedState(onTap)
    val touch = if (preview) Modifier.clearAndSetSemantics {} else Modifier.pointerInput(Unit) { detectTapGestures { tap() } }
    Box(Modifier.matchParentSize().clip(rounded(radius)).background(VeloTheme.colors.scrim).then(touch).testTag("pane-unavailable"),
        contentAlignment = Alignment.Center) {
        Text(paneUnavailableText(reason),
            Modifier.padding(sizes.overlayMargin).widthIn(max = 360.dp).glass(rounded(VeloTheme.radii.card))
                .padding(horizontal = sizes.rowPadding, vertical = sizes.menuPadding)
                .then(if (preview) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }),
            color = VeloTheme.surface.onGlass, style = VeloTheme.type.body, textAlign = TextAlign.Center,
            maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * True when the pane area draws the [window]'s panes ([WindowPanes]) and not its empty text: the
 * tab has a docked or a floating pane. A tab whose panes all float has no layout and is drawn.
 * The server keeps a visible pane in every window, so a shown tab is never all minimized.
 */
internal fun drawsPanes(window: WindowInfo): Boolean = tabBlocks(window).isNotEmpty()

/**
 * The floating panes that [WindowPanes] draws over the docked ones. A zoomed floating pane is
 * drawn once, as the zoomed pane: a second view of its block would cover the live one.
 */
internal fun drawnFloating(window: WindowInfo): List<FloatingLayer> = window.floating.filter { it.block != window.zoomed }

/**
 * What [WindowPanes] draws over the docked panes: each of [floats] on its own box, but a floating layer with a split as
 * one [FloatTree] in its layer's box (#572), so that its panes have a tiled split's dividers between them. In the
 * state's order, so that a later layer lies over an earlier one. A layer is a tree only while every pane of its tree is
 * among [floats]: one zoomed out of it leaves the rest each on its own box, as before.
 */
internal fun floatDraws(window: WindowInfo, floats: List<FloatingLayer>): List<FloatDraw> {
    val trees = window.floatingLayouts.associateBy { it.layer }
    val drawn = HashSet<String>()
    return floats.mapNotNull { f ->
        val tree = trees[f.layer]?.takeIf { f.layer.isNotEmpty() }
            ?.takeIf { t -> t.layout.blocks().toSet() == floats.filter { it.layer == f.layer }.mapTo(HashSet()) { it.block } }
        when {
            tree == null -> FloatPane(f)
            drawn.add(f.layer) -> FloatTree(f.layer, tree.layout, f.layerBox)
            else -> null
        }
    }
}

/** A thing [WindowPanes] draws over the docked panes ([floatDraws]); [key] keeps its views. */
internal sealed interface FloatDraw { val key: String }

/** A floating pane on its own box. */
internal data class FloatPane(val pane: FloatingLayer) : FloatDraw { override val key: String get() = pane.block }

/** The floating layer [layer] with a split: its [layout] in its [box]. */
internal data class FloatTree(val layer: String, val layout: LayoutNode, val box: LayerBox) : FloatDraw { override val key: String get() = layer }

/**
 * Whether [WindowPanes] dims the docked panes under the floating ones (#566): only while the pane that takes the keys
 * ([focused]) is one of the drawn floating panes. A docked pane that takes the keys, and its edge, stay at full strength.
 * A tab drawn with no focused pane (a card's preview) is not dimmed: it draws no focus either. The scrim comes and goes
 * as the focus edge moves, at once: they mark the same thing.
 */
internal fun dimsDocked(floats: List<FloatingLayer>, focused: String?): Boolean = focused != null && floats.any { it.block == focused }

/**
 * One tab's panes in their layout. [preview]: the tab is drawn but is not the one of the
 * workspace, so its panes are previews to the core ([PaneSurfaceView.preview]). A pane's view
 * stays the same view when that changes. Without [controls] no split draws its drag handle: the
 * connection is down, and a drag is a command to its core.
 * [haptics]: the Haptic feedback setting, which a pane's long press follows.
 * [handles]: what a pane's handle does; null draws no handle on any pane.
 * [returning]: the blocks of panes that are shown again
 * where they were before the overview ([ReturnMark]). [focusMark]: how strong the focused pane's edge is,
 * read while drawing (it fades as the tab becomes a card). [outlineInPreview]: keep that fading
 * outline on the focused pane while a preview card is the overview's selected tab. [onFinger] names the pane a finger
 * went down on. [covered]: the blocks whose panes a card of another session waits for under their own cover,
 * the panes that stay keeping what they drew (#532); a pane of the workspace is never covered.
 */
@Composable
internal fun WindowPanes(
    conn: HostConnection, window: WindowInfo, focused: String?, gap: Dp, radius: Dp, input: TerminalInputView,
    preview: Boolean, controls: Boolean, haptics: Boolean, handles: PaneHandles?, returning: Set<String>, focusMark: () -> Float, onFinger: (String) -> Unit, onFocus: (String) -> Unit,
    covered: Set<String> = emptySet(), outlineInPreview: Boolean = false,
) {
    // A second finger may land on an AndroidView or a different split. Observe all
    // descendants before dispatch, without consuming their pinch or tab gestures.
    val multiTouch = remember { mutableIntStateOf(0) }
    // The ratio each split of the tree lays its panes out by while it differs from the layout's (#283): one a finger drags,
    // or one sent and not yet back from the core. A handle judges the panes beside it by these ([edgePaneExtent]).
    val local = remember { mutableStateMapOf<Split, Float>() }
    // The place of each floating layer while it differs from the state's (#567); a preview draws the state's alone.
    val moves = remember(conn, window.id, preview) { FloatMoves() }
    // A place that was sent waits here for the state, as a split's ratio waits in the split: the handle that sent it is
    // gone while the connection is down or the overview is open, and the wait must still end.
    LaunchedEffect(moves) { moves.outwait() }
    // And the size of each while that differs (#571), which waits here too.
    val sizes = remember(conn, window.id, preview) { FloatSizes() }
    LaunchedEffect(sizes) { sizes.outwait() }
    // And each tiled pane that a finger pulls off its layout by its handle, or that was let go and is not floating in the
    // state yet (#573). Its wait is here too, for the same reason.
    val tears = remember(conn, window.id, preview) { FloatTears() }
    LaunchedEffect(tears) { tears.outwait() }
    Box(Modifier.fillMaxSize().onPlaced { tears.area = it }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) multiTouch.intValue++
            }
        }
    }) {
        val zoomed = window.zoomed
        // Keyed like the panes of the tree: a view is bound to one block for its whole life.
        // A tear is over once the state lays its pane out no more: it floats now, or went another way (#573). Told while
        // this is composed, ahead of the panes that read it and before a pane that left is taken away with its handle:
        // the pull that ends with the handle then has no tear, and is not felt as a pane going back. What it does
        // follows from the state composed here alone, and a second telling of the same panes changes nothing. It is not
        // read as this scope's state: a tear that begins or ends composes the pane area no more than it did.
        val tiled = if (zoomed == null) window.layout?.blocks().orEmpty() else emptyList()
        Snapshot.withoutReadObservation { tears.seen(tiled) }
        if (zoomed != null) key(zoomed) { PaneCard(conn, window, zoomed, zoomed == focused, radius, input, preview, haptics, handles, returning, focusMark, onFinger, onFocus, floating = false, Modifier.fillMaxSize(), covered = zoomed in covered, outlineInPreview = outlineInPreview) }
        else window.layout?.let {
            // A tiled pane's handle tears it off its layout where its menu offers Float (#573); never in a zoomed tab, which draws no tree.
            // The tree has the tears whether its handles tear or not: a pane let go off its layout is still waited for
            // when the handles went with the overview, and the divider beside it stays away until then (#597).
            val tearing = handles != null && offersTearOff(floating = false, zoomed = false, preview, controls)
            LayoutTree(conn, window, it, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus, Modifier.fillMaxSize(),
                tears = tears, tearing = tearing, covered = covered, outlineInPreview = outlineInPreview)
        }
        val floats = drawnFloating(window)
        // A place that was sent is over once the state has its layer elsewhere, or draws it no more (#567).
        SideEffect { moves.seen(floats) }
        // So for a size that was sent (#571).
        SideEffect { sizes.seen(floats) }
        if (floats.isNotEmpty()) {
            if (dimsDocked(floats, focused)) Box(Modifier.fillMaxSize().clip(rounded(radius)).background(VeloTheme.colors.scrim).testTag("floating-scrim"))
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val area = IntSize(constraints.maxWidth, constraints.maxHeight)
                // This loop and the docked tree must stay separate call sites, so that a pane changing between docked and floating gets a new view.
                for (d in floatDraws(window, floats)) key(d.key) {
                    when (d) {
                        is FloatPane -> {
                            val f = d.pane
                            // A layer's panes are drawn where its box is: the state's place, or the layer's own while a finger moves it
                            // or its move is on the way (#567). Read while placing, so a drag composes nothing again.
                            val box = f.layerBox
                            // No move while the panes draw no controls: it is a command to a core that is down. Nor for a layer without an id.
                            val move = if (!preview && controls && handles != null && f.layer.isNotEmpty()) rememberFloatMove(conn, moves, f.layer, box, area, multiTouch, haptics, sizes) else null
                            // The corner grip resizes the layer (#571): on the layer that has the pane that takes the keys, where a move is.
                            val resize = if (move != null && carriesGrip(floats, f, focused)) rememberFloatResize(conn, moves, sizes, f.layer, box, area, multiTouch, haptics) else null
                            PaneCard(conn, window, f.block, f.block == focused, radius, input, preview, haptics, handles, returning, focusMark, onFinger, onFocus, floating = true,
                                Modifier.floatBox(moves, sizes, f.layer, box, area, f.paneBox), move, resize, covered = f.block in covered, outlineInPreview = outlineInPreview)
                        }
                        is FloatTree -> {
                            // The layer's own box (#572): its panes are laid out in it by its tree, with a tiled split's dividers between them,
                            // and the box moves as one (#567). Every handle of the layer moves it.
                            val box = d.box
                            val move = if (!preview && controls && handles != null) rememberFloatMove(conn, moves, d.layer, box, area, multiTouch, haptics, sizes) else null
                            // The layer has one grip (#571), at its box's end corner over its panes, named after its last pane.
                            val last = floats.last { it.layer == d.layer }
                            val resize = if (move != null && carriesGrip(floats, last, focused)) rememberFloatResize(conn, moves, sizes, d.layer, box, area, multiTouch, haptics) else null
                            // The box takes the touches that no pane, divider or grip of it does (#594): the gap between its panes is
                            // the layer's, also while the dividers are gone with the controls, and not the tiled pane's under it.
                            Box(Modifier.floatBox(moves, sizes, d.layer, box, area).pointerInput(Unit) {}) {
                                LayoutTree(conn, window, d.layout, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus,
                                    Modifier.fillMaxSize(), floating = true, move = move, covered = covered, outlineInPreview = outlineInPreview)
                                if (resize != null) PaneGrip(paneLabel(tabBlocks(window), last.block) ?: "Pane", radius, resize)
                            }
                        }
                    }
                }
            }
        }
        // Over everything else of the tab: a pane torn off its layout, where the finger has it or let go of it (#573).
        TornPanes(tears, focused, radius, focusMark)
    }
}

/**
 * The panes of [node] split by its ratios, with a handle on each split's gap that drags it. The tab's tiled layout, or a
 * floating layer's ([floating], #572), whose panes' handles then [move] the layer. [tears]: the panes of the tree that
 * are off it, beside which no divider is drawn; where [tearing], the handle of each pane tears it off the layout (#573).
 */
@Composable
private fun LayoutTree(
    conn: HostConnection, window: WindowInfo, node: LayoutNode, multiTouch: IntState, local: MutableMap<Split, Float>, focused: String?, gap: Dp, radius: Dp, input: TerminalInputView,
    preview: Boolean, controls: Boolean, haptics: Boolean, handles: PaneHandles?, returning: Set<String>, focusMark: () -> Float, onFinger: (String) -> Unit, onFocus: (String) -> Unit,
    modifier: Modifier, floating: Boolean = false, move: PaneHandleMove? = null, tears: FloatTears? = null, tearing: Boolean = false, covered: Set<String> = emptySet(),
    outlineInPreview: Boolean = false,
) {
    val leaf = node.block
    if (leaf != null) {
        key(leaf) {
            val tear = if (tears != null && tearing) rememberFloatTear(conn, tears, leaf, gap, multiTouch, haptics) else null
            PaneCard(conn, window, leaf, leaf == focused, radius, input, preview, haptics, handles, returning, focusMark, onFinger, onFocus, floating, modifier, move, tear = tear, covered = leaf in covered, outlineInPreview = outlineInPreview)
        }
        return
    }
    val a = node.first
    val b = node.second
    if (a == null || b == null) {
        (a ?: b)?.let { LayoutTree(conn, window, it, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus, modifier, floating, move, tears, tearing, covered, outlineInPreview) }
        return
    }
    val before = a.lastBlock()
    val after = b.firstBlock()
    // Read in a derived state: a pull changes its pane's tear at each step, and this split is composed again only as the answer changes.
    val beside by remember(tears, before, after) { derivedStateOf { tears != null && (tears.isOff(before) || tears.isOff(after)) } }
    val column = node.dir == "column"
    val serverRatio = node.ratio.coerceIn(0.05f, 0.95f)
    var dragged by remember(conn, before, after, column, preview) { mutableStateOf<Float?>(null) }
    var pending by remember(conn, before, after, column, preview, serverRatio) { mutableStateOf<Float?>(null) }
    // Return to the authoritative layout if the server rejects the request.
    LaunchedEffect(pending) {
        if (pending != null) {
            delay(1500)
            pending = null
        }
    }
    val r = dragged ?: pending ?: serverRatio
    // Told to the handles above this split while it lays its panes out by a ratio of its own (#283).
    val split = Split(before, after, column)
    val own = dragged ?: pending
    DisposableEffect(local, split, own) {
        if (own != null) local[split] = own
        onDispose { local.remove(split) }
    }
    // Each split is a traversal group whose children read in layout order (first side, divider, second side),
    // so nested splits and narrow or squeezed panes cannot interleave panes or pull a divider out of place (#337).
    BoxWithConstraints(modifier.semantics { isTraversalGroup = true }) {
        if (node.dir == "column") Column(Modifier.fillMaxSize()) {
            LayoutTree(conn, window, a, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus, Modifier.weight(r).fillMaxWidth().semantics { traversalIndex = 0f }, floating, move, tears, tearing, covered, outlineInPreview)
            Spacer(Modifier.height(gap))
            LayoutTree(conn, window, b, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus, Modifier.weight(1f - r).fillMaxWidth().semantics { traversalIndex = 2f }, floating, move, tears, tearing, covered, outlineInPreview)
        } else Row(Modifier.fillMaxSize()) {
            LayoutTree(conn, window, a, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus, Modifier.weight(r).fillMaxHeight().semantics { traversalIndex = 0f }, floating, move, tears, tearing, covered, outlineInPreview)
            Spacer(Modifier.width(gap))
            LayoutTree(conn, window, b, multiTouch, local, focused, gap, radius, input, preview, controls, haptics, handles, returning, focusMark, onFinger, onFocus, Modifier.weight(1f - r).fillMaxHeight().semantics { traversalIndex = 2f }, floating, move, tears, tearing, covered, outlineInPreview)
        }
        // No handle while the panes draw no controls: a drag is a command to a core that is down. Nor beside a pane that
        // is off its layout (#573): once it is let go the server may have floated it, and refuses a resize of two panes
        // of different layers. Its band, which reaches over the pane's dimmed place, takes no touch then.
        if (!preview && controls && before != null && after != null && !beside) {
            val axis = if (column) maxHeight else maxWidth
            val space = (axis - gap).coerceAtLeast(0.dp)
            val hit = 32.dp.coerceAtMost(axis)
            val start = (space * r + gap / 2 - hit / 2).coerceIn(0.dp, axis - hit)
            val pixels = with(LocalDensity.current) { space.toPx() }
            val sign = if (!column && LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
            val commit: (Float) -> Unit = { value ->
                if (value != serverRatio || pending != null) {
                    pending = value
                    conn.op("resizePane", "before" to before, "after" to after,
                        "direction" to if (column) "vertical" else "horizontal", "ratio" to value)
                }
            }
            val currentRatio by rememberUpdatedState(r)
            val currentCommit by rememberUpdatedState(commit)
            val bounds = if (column) Modifier.offset(y = start).fillMaxWidth().height(hit)
                else Modifier.offset(x = start).width(hit).fillMaxHeight()
            val handleSays: SemanticsPropertyReceiver.() -> Unit = {
                contentDescription = if (column) "Resize panes above and below" else "Resize panes left and right"
                progressBarRangeInfo = ProgressBarRangeInfo(r, 0.05f..0.95f)
                traversalIndex = 1f
                setProgress { value ->
                    currentCommit(value.coerceIn(0.05f, 0.95f))
                    true
                }
            }
            // A screen reader finds the handle on its hit area, or on the gap alone where that area could cover a pane
            // beside it (#272): Compose leaves out of the accessibility tree a node the nodes above it cover, and the hit
            // area reaches into each pane beside the gap, so a pane the keyboard squeezed to a line between two handles,
            // the input target among them, was in no part uncovered. The touch area and the grip stay as they were.
            // A pixel more on each side for the panes' rounding to pixels: a pane a pixel past two reaches, its share
            // under each handle rounded up, was still covered whole.
            val onePx = with(LocalDensity.current) { 1.toDp() }
            val reach = (hit - gap).coerceAtLeast(0.dp) / 2
            // The ratios of the other splits are read in a derived state (#290): while a finger drags one, the map changes
            // each frame, and a handle whose answer stays the same is not composed again for it.
            val gapOnly by remember(a, b, column, space, r, gap, reach, onePx, local) {
                derivedStateOf {
                    handleOnGapOnly(reach + onePx, a.edgePaneExtent(column, end = true, space * r, gap, local),
                        b.edgePaneExtent(column, end = false, space * (1f - r), gap, local))
                }
            }
            // On the gap: a pixel in from each side of it, so that the panes' rounding puts no part of it on a pane.
            val inset = onePx.coerceAtMost(gap / 4)
            val saidAt = if (gapOnly) (space * r - start).coerceIn(0.dp, (hit - gap).coerceAtLeast(0.dp)) + inset else 0.dp
            val saidAcross = if (gapOnly) gap - inset * 2 else hit
            // Where the gap is in the touch area, across it: the panes' own touches begin on each side of it (#1297).
            val gapFrom = (space * r - start).let { if (sign < 0) hit - it - gap else it }
            val gapPx by rememberUpdatedState(with(LocalDensity.current) { gapFrom.toPx()..(gapFrom + gap).toPx() })
            Box(bounds.then(SharedTouches).pointerInput(before, after, column, pixels, sign) {
                try {
                    awaitEachGesture {
                        // The pane's view has the touch's start before this, and marks it as taken.
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // A touch that begins on a pane is the pane's as well: a tap, a long
                        // press and a scroll along the divider stay the pane's, and only a drag across the divider
                        // takes it from the pane, which then sees it canceled (#1297).
                        var mine = (if (column) down.position.y else down.position.x) in gapPx
                        if (mine) down.consume()
                        val generation = multiTouch.intValue
                        val initial = currentRatio
                        var travel = Offset.Zero
                        var dragging = false
                        var finished = false
                        fun track(event: PointerEvent) {
                            val change = event.changes.singleOrNull()
                            if (change == null || change.id != down.id || change.isConsumed || generation != multiTouch.intValue) {
                                finished = true
                                return
                            }
                            travel += change.positionChange()
                            val distance = if (column) travel.y else travel.x * sign
                            if (!mine) {
                                val along = abs(if (column) travel.x else travel.y)
                                val slop = viewConfiguration.touchSlop
                                val across = abs(distance) > slop && abs(distance) >= along
                                if (!change.pressed || (!across && along > slop) ||
                                    change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) {
                                    finished = true
                                    return
                                }
                                if (!across) return
                                mine = true
                            }
                            if (abs(distance) > viewConfiguration.touchSlop) dragging = true
                            if (dragging && pixels > 0f) dragged = (initial + distance / pixels).coerceIn(0.05f, 0.95f)
                            change.consume()
                            if (!change.pressed) {
                                if (dragging) dragged?.let(currentCommit)
                                finished = true
                            }
                        }
                        while (!finished) track(awaitPointerEvent())
                        dragged = null
                    }
                } finally {
                    dragged = null
                }
            }, contentAlignment = Alignment.Center) {
                Spacer((if (column) Modifier.size(32.dp, 3.dp) else Modifier.size(3.dp, 32.dp))
                    .background(VeloTheme.paneFocus.copy(alpha = if (dragged == null) 0.5f else 1f), androidx.compose.foundation.shape.CircleShape))
                // One leaf node says the handle's name and takes its action, on the whole hit area or on the gap alone,
                // so a screen reader's focus stays as panes are squeezed (#272). Keeping the grip beside it instead of
                // inside it leaves this node a leaf, so Compose marks it screen-reader focusable and includes it in its
                // traversal order rather than letting TalkBack read it first in the window (#337).
                Spacer((if (column) Modifier.offset(y = saidAt).fillMaxWidth().height(saidAcross)
                    else Modifier.offset(x = saidAt).width(saidAcross).fillMaxHeight()).align(Alignment.TopStart).semantics(properties = handleSays))
            }
        }
    }
}

/** Lets the siblings under this take the same touches (#1297): Compose gives a touch to the topmost one alone otherwise. */
private data object SharedTouches : ModifierNodeElement<SharedTouchesNode>() {
    override fun create() = SharedTouchesNode()
    override fun update(node: SharedTouchesNode) = Unit
}

private class SharedTouchesNode : Modifier.Node(), PointerInputModifierNode {
    override fun sharePointerInputWithSiblings() = true
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
}

/**
 * A pane has an outline only while it takes the keys. Draw it over a narrow strip of the
 * backdrop so even a terminal with the exact focus colour leaves a contrasting inner edge.
 * Neither stroke changes the space available to the terminal.
 */
@Composable
internal fun Modifier.paneFrame(focused: Boolean, radius: Dp, focusMark: () -> Float = { 1f }): Modifier {
    val backdrop = VeloTheme.colors.backdrop.surface
    val frame = clip(rounded(radius)).background(backdrop)
    if (!focused) return frame
    val focusColor = VeloTheme.paneFocus.compositeOver(backdrop)
    val focusWidth = VeloTheme.sizes.paneFocus
    val stripWidth = focusWidth + VeloTheme.sizes.edge
    return frame.drawWithContent {
        drawContent()
        val strength = focusMark()
        if (strength <= 0f || size.minDimension <= 0f) return@drawWithContent
        fun ring(color: androidx.compose.ui.graphics.Color, width: Dp) {
            val line = minOf(width.toPx(), size.minDimension / 2)
            drawRoundRect(color, Offset(line / 2, line / 2), Size(size.width - line, size.height - line),
                CornerRadius((radius.toPx() - line / 2).coerceAtLeast(0f)), Stroke(line), alpha = strength)
        }
        ring(backdrop, stripWidth)
        ring(focusColor, focusWidth)
    }
}

/**
 * Whether a handle says its name on the gap alone (#272): where its hit area, reaching [reach] into each side, could
 * cover a pane beside the gap whole, with another handle's from the pane's other side, so [before] or [after], the
 * least of the panes that touch the gap on each side ([edgePaneExtent]), is no more than two reaches.
 */
internal fun handleOnGapOnly(reach: Dp, before: Dp, after: Dp): Boolean = minOf(before, after) <= reach * 2

/** A split of a tab's tree, as [LayoutTree] keeps its state: the blocks on each side of its gap, and its axis. */
internal data class Split(val before: String?, val after: String?, val column: Boolean)

/**
 * The least length, along a split's axis ([column]: heights, else widths), of the panes of this node that touch its
 * [end] edge (else its start edge): the node [extent] long, its panes [gap] apart, as [LayoutTree] lays them out, each
 * split by its ratio in [local] where it has one (#283), else by the layout's.
 */
internal fun LayoutNode.edgePaneExtent(column: Boolean, end: Boolean, extent: Dp, gap: Dp, local: Map<Split, Float> = emptyMap()): Dp {
    if (block != null) return extent
    val a = first
    val b = second
    if (a == null || b == null) return (a ?: b)?.edgePaneExtent(column, end, extent, gap, local) ?: extent
    val along = dir == "column"
    if (along != column) return minOf(a.edgePaneExtent(column, end, extent, gap, local), b.edgePaneExtent(column, end, extent, gap, local))
    val r = (if (local.isEmpty()) null else local[Split(a.lastBlock(), b.firstBlock(), along)]) ?: ratio.coerceIn(0.05f, 0.95f)
    val space = (extent - gap).coerceAtLeast(0.dp)
    return if (end) b.edgePaneExtent(column, end, space * (1f - r), gap, local) else a.edgePaneExtent(column, end, space * r, gap, local)
}

private tailrec fun LayoutNode.firstBlock(): String? = block ?: first?.firstBlock()
private tailrec fun LayoutNode.lastBlock(): String? = block ?: second?.lastBlock()

/**
 * What the pane that takes the keys says after its name ([inputTargetSaid]): the caption's words while the caption
 * under the panes gives way to them (#260), else null. Read by the pane's view as it is updated, so a new title
 * reaches that view alone.
 */
internal val LocalCaptionSaid = staticCompositionLocalOf<() -> String?> { { null } }

/**
 * Whether a tap on the pane that takes the keys opens the keyboard (#654): not with Keyboard › Typing › Open keyboard
 * from its button only, where a tap only selects the pane and the rail's Keyboard button opens the keyboard.
 */
internal val LocalPaneTapOpensKeyboard = staticCompositionLocalOf { true }

/**
 * What a screen reader hears for a pane: its [label], and for the pane that takes the keys, the [caption]'s words after
 * it (#260), so that the tab and its program are heard while the caption is hidden ("Pane, input target, velo · build, Terminal").
 */
internal fun inputTargetSaid(label: String, caption: String?): String = if (caption.isNullOrEmpty()) label else "$label, $caption"

/** How often a pane whose surface holds no frame of a pane that had drawn looks whether the core has presented there, in ms: its cover lifts within a frame or two of the first frame. */
private const val RENEWING_POLL_MS = 16L

@Composable
private fun PaneCard(
    conn: HostConnection, window: WindowInfo, block: String, focused: Boolean, radius: Dp, input: TerminalInputView,
    preview: Boolean, haptics: Boolean, handles: PaneHandles?, returning: Set<String>, focusMark: () -> Float, onFinger: (String) -> Unit, onFocus: (String) -> Unit,
    floating: Boolean, modifier: Modifier, move: PaneHandleMove? = null, resize: PaneGripResize? = null, tear: PaneTear? = null, covered: Boolean = false, outlineInPreview: Boolean = false,
) {
    val context = LocalContext.current
    val linkTaps = LocalLinkTaps.current
    val captionSaid = LocalCaptionSaid.current
    val tapOpensKeyboard = LocalPaneTapOpensKeyboard.current
    val fullScreenTap = LocalFullScreenPaneTap.current
    val selectionChanged = LocalPaneSelectionChanged.current
    val paneSearch = LocalPaneSearch.current
    var reading by remember(conn, block, preview) { mutableStateOf(false) }
    // What the server says of the pane's plugin that cannot run now (#1220): read in a derived state, so that a new
    // title or report of the tab does not compose the card again.
    val unavailable by remember(conn, block) { derivedStateOf { conn.steady.blocks[block]?.unavailableReason } }
    // A pane that takes no input is not the input target, though it keeps the focus for the layout's commands.
    val label = (paneLabel(tabBlocks(window), block) ?: "Pane") + if (focused && unavailable == null) ", input target" else ""
    if (reading && !preview) {
        TerminalReader(conn, block, label) { reading = false }
    }
    // The image the viewer shows over this pane (#1274); null while none does. It is a dialog of its own: the pane's
    // terminal, its scroll and its keys stay as they were.
    var viewer by remember(conn, block) { mutableStateOf<TerminalImage?>(null) }
    viewer?.let { image -> TerminalImageViewer(conn, block, image) { viewer = null } }
    // The menu of a row in a file browser the pane shows (#1394); null while none does.
    var rowMenu by remember(conn, block) { mutableStateOf<RowMenuShown?>(null) }
    // Text is being chosen in the pane: the selection's handles are over it.
    var selecting by remember(conn, block) { mutableStateOf(false) }
    // The Pane board names a tab's panes pane-1, pane-2, … in layout order; a preview in the overview is no pane of the screen.
    val number = tabBlocks(window).indexOf(block) + 1
    // A preview of the overview is a still while the row moves ([PaneStill]); a pane of the workspace never is.
    val card = LocalPaneStill.current
    var paneView by remember { mutableStateOf<PaneSurfaceView?>(null) }
    // The frames the pane had drawn as this pane card was composed (#532): a view made anew while the pane had drawn
    // holds a surface with none of those frames, so the pane's own cover stands until the core presents there again —
    // from the frame the view was made — and lifts with no view made anew. A pane that had drawn nothing when this
    // card was made is waited for under the tile or the card's cover instead. The cover stands on a card born a
    // preview only ([bornPreview]): this composable draws the shown tab's panes in the workspace and in the overview
    // alike, and a card born shown there would flash a cover over its drawn surface on the frame the overview makes
    // the pane a preview; a card born shown whose view is made anew while the overview stands is born again, a
    // preview, with the tree the split makes. [arrivedAt] is the frames the view's own surface arrived with, told by
    // the view when its surface comes.
    val bornSwaps = remember { conn.swaps(block) }
    val bornPreview = remember { preview }
    var presented by remember { mutableStateOf(conn.swaps(block) > bornSwaps) }
    var arrivedAt by remember { mutableStateOf(-1L) }
    // Each pane card is a traversal group so its terminal surface and Move button stay paired, surface first (#337).
    // A tiled pane a finger pulls by its handle gives a little before it comes off its layout (#573). First, so that
    // what the card says of where it is (to a screen reader, to a test) is where it is drawn.
    Box((if (tear != null) Modifier.tornGive(tear.tears, block) else Modifier).then(modifier)
        .then(if (!preview && number > 0) Modifier.testTag("pane-$number") else Modifier).semantics { isTraversalGroup = true }
        .paneFrame(focused && (!preview || outlineInPreview), radius) {
            // The detached picture draws the outline while the original place is dimmed.
            if (tear?.tears?.isOff(block) == true) 0f else focusMark()
        }) {
        AndroidView(
            factory = { ctx -> PaneSurfaceView(ctx, conn, floating).also { paneView = it } },
            update = { v ->
                // Before the block: a view never tells the core "shown" for a pane that is a preview.
                v.onArrivalSwaps = { arrivedAt = it }
                v.returns = block in returning
                v.unavailable = unavailable != null
                v.inputTarget = focused && !preview && unavailable == null
                v.preview = preview
                v.block = block
                v.haptics = haptics
                v.importantForAccessibility = if (preview || unavailable != null) View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    else View.IMPORTANT_FOR_ACCESSIBILITY_YES
                v.spokenLabel = if (preview || unavailable != null) null else label
                // The caption's words are read here, in the view's update, so that they change it and compose nothing.
                // The view keeps them as they were while a screen reader's focus is on it.
                v.captionWords = if (!preview && focused && unavailable == null) captionSaid() else null
                v.onRead = { if (unavailable == null) reading = true }
                v.onFinger = {
                    input.forgetImeContext()
                    onFinger(block)
                }
                v.onTap = {
                    onFocus(block)
                    if (unavailable == null) input.focusAfterPaneTap(focused, tapOpensKeyboard)
                }
                v.onShortTap = fullScreenTap.takeUnless { preview || unavailable != null }
                // The menu of a row in a file browser the pane shows (#1394). A preview or a pane the server says takes no
                // input opens none.
                v.onRowMenu = if (preview || unavailable != null) null else { menu -> rowMenu = menu }
                // An image the program drew, tapped or chosen from the text tools (#1274). A preview or a pane the server says
                // takes no input now opens none.
                v.onImage = if (preview || unavailable != null) null else { image -> viewer = image }
                v.onSelectionChanged = if (preview || unavailable != null) null else { active ->
                    selecting = active
                    selectionChanged?.invoke(block, active)
                }
                // The app's run of tap gestures: it counts only on the pane that takes keys.
                v.taps = input.taps
                v.onTextFocus = { if (unavailable == null) onFocus(block) }
                v.onCopySelection = { if (unavailable == null) copyToClipboard(context, conn.selectedText(block)) }
                v.onLink = { tap, notAFile -> if (unavailable == null) linkTaps.tap(conn, block, tap, notAFile) }
                v.onPasteSelection = {
                    // A file another app copied goes as Compose's attachment (#109); a text clip as before.
                    if (unavailable == null && input.connection === conn && input.workspaceAcceptsInput && conn.connected) pasteIntoPane(context, input, conn, block)
                }
            },
            onRelease = { v -> v.block = "" },
            modifier = Modifier.fillMaxSize().semantics { traversalIndex = -1f },
        )
        // The cover lifts when the core presents past what the view's own surface arrived with
        // (#532): the frames the pane's last surface took while it died count in the arrival, so
        // the wait is for a frame that went to this view's surface — and one frame more, so that
        // frame is on the screen before the cover goes: the lift may be late, never bare. The
        // wait ends while no surface is there to wait for — a pane whose surface went is drawn no
        // more, and the next surface restarts this through [arrivedAt] — so the app's background,
        // where every surface goes, polls nothing.
        LaunchedEffect(paneView, conn, block, preview, bornSwaps, arrivedAt) {
            val v = paneView ?: return@LaunchedEffect
            if (!preview || !bornPreview || bornSwaps <= 0L) return@LaunchedEffect
            if (!v.surfacePresent) return@LaunchedEffect
            while (arrivedAt < 0L || conn.swaps(block) <= arrivedAt) delay(RENEWING_POLL_MS)
            withFrameNanos { }
            presented = true
        }
        // The pane's own cover while its surface holds no frame of a pane that had drawn (#532), under the still of
        // it: the stream draws underneath all the while, and the cover lifts without a view made anew. Born shown, it
        // never stands — [bornPreview].
        if (preview && bornPreview && !presented && bornSwaps > 0L) {
            Box(Modifier.matchParentSize().clip(rounded(radius)).background(VeloTheme.surface.glass).testTag("pane-renewing-$block"))
        }
        if (card != null) PaneStillOver(paneView, preview, card)
        // The pane a card of another session waits for alone stands under this cover (#532): the panes that stay keep
        // what they drew, and this one shows its screen when its first frame has come. The cover lies over the pane's
        // view, so its stream draws underneath all the while, and lifts without a view made anew.
        if (covered) Box(Modifier.matchParentSize().clip(rounded(radius)).background(VeloTheme.surface.glass).testTag("pane-cover-$block"))
        // Under the handle, the grip and the search bar, which keep their touches where a small pane has them meet.
        if (!preview && !covered && unavailable == null) PaneScrollButton(conn, block, floating, { selecting }) { paneView?.toBottom() }
        // Under the handle and the grip, which keep moving, resizing and opening the menu of the pane in its place (#1220).
        unavailable?.let { reason -> PaneUnavailableCover(reason, radius, preview) { onFocus(block) } }
        // After the terminal view, so that it lies above it and takes its touches. A preview draws none.
        if (handles != null && !preview) {
            PaneHandle(paneLabel(tabBlocks(window), block) ?: "Pane", haptics, onTap = { handles.onTap(block) }, onLongPress = { handles.onLongPress(block, it) },
                onMoveToTab = handles.onMoveToTab?.let { toTab -> { toTab(block) } }, move = move, tear = tear?.handle)
            // After the handle: where a pane is so small that the two meet, the grip takes the touch, and makes the pane larger.
            if (resize != null) PaneGrip(paneLabel(tabBlocks(window), block) ?: "Pane", radius, resize)
        }
        // Over the handle too: while the pane is off its layout its tiled place is dimmed and takes no touch (#573).
        if (tear != null) TornFrom(tear.tears, block, paneView)
        if (!preview && paneSearch != null) {
            PaneSearchOverlay(paneSearch, conn, block, paneLabel(tabBlocks(window), block) ?: "Pane", Modifier.align(Alignment.TopCenter))
        }
        RowMenuOverlay(rowMenu, conn.connected)
    }
}

/**
 * What a copy of a pane puts on the clipboard: the pane's selection or screen ([HostConnection.copy]),
 * or null to keep the clipboard as it is. The core gives no text when it cannot read the pane
 * (it is not mirrored yet, or it went), and when the screen or the selection holds only blanks:
 * it trims them. Neither is a copy, and the user's clipboard stays.
 */
internal fun paneCopyText(text: String): String? = text.ifEmpty { null }

/** The explicit pane-menu Copy may copy the screen; the floating toolbar may not. */
internal fun copyPane(context: Context, conn: HostConnection, block: String) = copyToClipboard(context, conn.copy(block))

internal fun copyToClipboard(context: Context, value: String) {
    val text = paneCopyText(value) ?: return
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Velo", text))
}

internal fun clipboardText(context: Context): String {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return ""
    return if (clip.itemCount == 0) "" else clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
}

/**
 * Whether a paste into [block] goes to its program as one bracketed paste ([pasteQuestion]). Only Rex's own terminal
 * says so of itself; the server of any other pane takes the text as it likes, so it is asked about as a terminal
 * without bracketed paste is (#1220).
 */
internal fun HostConnection.pastesBracketed(block: String): Boolean = state.shellBlock(block) && bracketedPaste(block)

/** Why a file on the clipboard is not pasted into a pane of another creator than Rex's terminal (#1220). */
internal const val FilePasteNeedsShell = "Only a shell pane takes a pasted file."

/**
 * [file] sent to [block] of [conn] as Compose's attachment ([pasteClipboardFile]) when the pane is a shell of Rex's
 * terminal. Any other pane takes no upload (#1220): the notice says so, nothing is sent and [onReadDone] runs at once.
 */
internal fun pasteFileIntoPane(context: Context, conn: HostConnection, block: String, file: ClipboardFile, onReadDone: () -> Unit = {}): Boolean {
    if (conn.state.shellBlock(block)) return pasteClipboardFile(context, conn, block, file, onReadDone)
    conn.error = FilePasteNeedsShell
    onReadDone()
    return false
}

/**
 * The clipboard pasted into [block] of [conn] through [input], from the key bar's Paste or a selection's toolbar: only
 * while the pane takes input (#1220). A shell takes it as [pasteClipboardIntoPane] puts it; any other pane takes a text
 * clip through the paste question, and no file ([FilePasteNeedsShell]).
 */
internal fun pasteIntoPane(context: Context, input: TerminalInputView, conn: HostConnection, block: String) {
    if (!conn.state.takesInput(block)) return
    if (conn.state.shellBlock(block)) return pasteClipboardIntoPane(context, input, conn, block)
    pasteClipboard(clipboardFile(context), { clipboardText(context) }, input::finishCompositionBeforePaste,
        sendFile = { conn.error = FilePasteNeedsShell }, sendText = { input.pasteTextIntoPane(conn, block, it) })
}
