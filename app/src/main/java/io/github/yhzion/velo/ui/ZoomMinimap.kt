package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.TileDot
import io.github.yhzion.velo.ui.theme.VeloPopover
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.glass
import io.github.yhzion.velo.ui.theme.onScreen
import io.github.yhzion.velo.ui.theme.rememberFeel
import io.github.yhzion.velo.ui.theme.rounded
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/*
 * The minimap at the caption's end while the shown tab is zoomed (#141): a cell per pane, where the layout puts it
 * without the zoom, the floating ones over it as they float over the panes (#158), the zoomed one filled. On a folded
 * screen the minimized panes follow, as capsules along its foot (#667). A tap opens a larger picker above the caption,
 * a horizontal swipe zooms the next or previous pane. Only the composables at the end touch Compose; the rules above
 * them are tested.
 */

/**
 * A pane of a zoomed tab: its [rect] in a unit square, whether it is [floating] over the tiled ones or [minimized],
 * and the [alert] of a report not yet seen. Its name is not here: the caption holds this all the time, and a hidden
 * pane's title can change many times a second, so only the open picker reads it ([zoomPaneName]).
 */
internal data class ZoomCell(
    val block: String, val rect: PaneRect, val alert: TabIndicator?, val floating: Boolean = false, val minimized: Boolean = false,
)

/**
 * The zoomed [tab] as its minimap draws it: the [zoomed] pane among [cells], in layout order, the floating ones after
 * the tiled ones and the minimized ones last. [fullScreen] is the pane the tab is zoomed on for every device; [zoomed]
 * is another one only while a minimized pane is open on this device alone ([chooseZoomed]).
 */
internal data class ZoomMap(val tab: String, val zoomed: String, val cells: List<ZoomCell>, val fullScreen: String = zoomed) {
    /** The zoomed pane's number, from 1, as the pane menu numbers it ([paneLabel]): the tiled panes come first. */
    val number: Int get() = cells.indexOfFirst { it.block == zoomed } + 1
    val count: Int get() = cells.size

    /** The pane [by] steps from the zoomed one in layout order, around the end: 1 is the next, -1 the previous. */
    fun step(by: Int): String = cells[(number - 1 + by).mod(count)].block

    /**
     * The pane a horizontal swipe of [dx] brings, as a page turns: toward the start of the line the next, toward its
     * end the previous. The start is on the left, on the right in [rtl], where the layout is drawn mirrored.
     */
    fun swiped(dx: Float, rtl: Boolean): String = step(if ((dx < 0f) != rtl) 1 else -1)
}

/** How much of the minimap's height the minimized panes' capsules take at its foot. */
private const val MinimizedStrip = 0.25f

/**
 * The rectangles of [window]'s panes in a unit square: the tiled ones as [PaneMoveRules.paneRects] lays them out without the zoom
 * and without gaps, then the floating ones in their own boxes, kept inside the square, then [minimized], the blocks of
 * its minimized panes to list, side by side in a strip at its foot in their order, over the tiled ones as their
 * capsules lie over the panes. [rtl] mirrors them, as the panes are drawn.
 */
internal fun zoomCells(window: WindowInfo, rtl: Boolean, minimized: List<String> = emptyList(), rules: PaneMoveRules = NativePaneMoveRules): List<PaneRect> {
    val tiled = rules.paneRects(window.copy(zoomed = null), 1f, 1f, 0f, rtl)
    val placed = tiled.mapTo(mutableSetOf()) { it.block }
    val floating = window.floating.filter { it.block !in placed }.distinctBy { it.block }.map { f ->
        val left = f.x.coerceIn(0f, 1f)
        val right = (f.x + f.w).coerceIn(left, 1f)
        val top = f.y.coerceIn(0f, 1f)
        val bottom = (f.y + f.h).coerceIn(top, 1f)
        if (rtl) PaneRect(f.block, 1f - right, top, 1f - left, bottom) else PaneRect(f.block, left, top, right, bottom)
    }
    floating.mapTo(placed) { it.block }
    val stashed = minimized.filter { it !in placed }.distinct()
    val across = 1f / stashed.size.coerceAtLeast(1)
    val capsules = stashed.mapIndexed { i, block ->
        val left = i * across
        val right = (i + 1) * across
        if (rtl) PaneRect(block, 1f - right, 1f - MinimizedStrip, 1f - left, 1f) else PaneRect(block, left, 1f - MinimizedStrip, right, 1f)
    }
    return tiled + floating + capsules
}

/**
 * The minimap of [window], or null while it is not zoomed on one of its panes, tiled or floating. On a folded screen
 * it lists [minimized] too, the minimized panes that can be opened on this device alone, after the others (#667);
 * [local] is the one of them open so now, which the minimap then shows as the zoomed one. [alert] gives the report
 * of a pane not yet seen ([TabActivity.badge] of its [paneRow]). The panes on screen show none.
 */
internal fun zoomMap(
    window: WindowInfo, rtl: Boolean, minimized: List<String> = emptyList(), local: String? = null,
    rules: PaneMoveRules = NativePaneMoveRules, alert: (String) -> TabIndicator?,
): ZoomMap? {
    val fullScreen = window.zoomed ?: return null
    val rects = zoomCells(window, rtl, minimized, rules)
    if (rects.none { it.block == fullScreen }) return null
    val tiled = window.layout?.blocks().orEmpty().toSet()
    val floating = window.floating.mapTo(mutableSetOf()) { it.block } - tiled
    val stashed = minimized.toSet() - tiled - floating
    val zoomed = local?.takeIf { it in stashed } ?: fullScreen
    return ZoomMap(window.id, zoomed, rects.map { r ->
        val shown = r.block == zoomed || r.block == fullScreen
        ZoomCell(r.block, r, if (shown) null else alert(r.block), floating = r.block in floating, minimized = r.block in stashed)
    }, fullScreen)
}

/**
 * Opens [block], the pane [map]'s minimap or its picker chose. A minimized one opens on this device alone, as the
 * local view ([viewLocal]): nothing is sent, so no other device's layout changes (#667). Any other is zoomed with
 * [zoom], for every device, as before; the local view open closes for it, and the pane already zoomed for every
 * device is not asked for again.
 */
internal fun chooseZoomed(map: ZoomMap, block: String, viewLocal: (String?) -> Unit, zoom: (String) -> Unit) {
    if (map.cells.any { it.block == block && it.minimized }) return viewLocal(block)
    if (map.zoomed == map.fullScreen) return zoom(block)
    viewLocal(null)
    if (block != map.fullScreen) zoom(block)
}

/** The name of [block] of [window] in the picker: its pane's alone ([paneRow]), without the tab's label. */
internal fun zoomPaneName(state: UiState, window: WindowInfo, block: String): String =
    window.paneRow(state, state.session.orEmpty(), block).name

/** The line the picker says of [block] of [window] when its program resumes after a restart; null without a record (#800). */
internal fun zoomPaneResumeLine(state: UiState, window: WindowInfo, block: String): String? =
    resumeLine(window.paneRow(state, state.session.orEmpty(), block).resume)

/** The caption's short line beside the minimap. */
internal fun zoomLabel(map: ZoomMap): String = "Full Screen ${map.number}/${map.count}"

/** What a screen reader says for the minimap, a button. */
internal fun zoomMinimapDescription(map: ZoomMap): String = "Full screen, pane ${map.number} of ${map.count}. Show panes"

/** The panes the minimap marks, as a screen reader says them after the button; null when none is marked. */
internal fun zoomMinimapState(map: ZoomMap): String? = map.cells.withIndex().filter { it.value.alert != null }
    .takeIf { it.isNotEmpty() }?.joinToString("; ") { (i, cell) -> "Pane ${i + 1}, ${cell.alert!!.description}" }

/**
 * What a screen reader says for [cell], the [index]th of the picker's cells, its pane [name]d so: the state of a report
 * not yet seen, then [resume], the line of a program that resumes after a restart (#800), each when there is one.
 */
internal fun zoomCellDescription(map: ZoomMap, index: Int, cell: ZoomCell, name: String, resume: String? = null): String =
    "Pane ${index + 1} of ${map.count}, $name" + cell.alert?.let { ", ${it.description}" }.orEmpty() + resume?.let { ", $it" }.orEmpty()

/** The second line of a pane's cell in the picker: its number, then [resume] when its program resumes after a restart (#800). */
internal fun zoomCellLine(index: Int, resume: String?): String = "Pane ${index + 1}" + resume?.let { " · $it" }.orEmpty()

/**
 * The picker's map ([cells] scaled to it) in dp: at least [width] by [height], and grown so that the narrowest and the
 * shortest cell are [least] across, a finger's target. A map grown past the popover scrolls in it (#144).
 */
internal fun zoomPickerSize(cells: List<PaneRect>, width: Float, height: Float, least: Float): Pair<Float, Float> {
    val w = cells.filter { it.width > 0f }.maxOfOrNull { least / it.width } ?: 0f
    val h = cells.filter { it.height > 0f }.maxOfOrNull { least / it.height } ?: 0f
    return max(width, w) to max(height, h)
}

/** A picker cell's place in a map [width] by [height] in dp: its left, top, width and height. */
internal data class PickerBox(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * The map that [zoomPickerSize] gives [map]: grown for the tiled cells alone, so that a small floating box, or a sliver
 * of one past the pane area, does not grow the whole map. The minimized cells are not on it: they are in a row under it.
 */
internal fun zoomPickerSize(map: ZoomMap, width: Float, height: Float, least: Float): Pair<Float, Float> =
    zoomPickerSize(map.cells.filter { !it.floating && !it.minimized }.map { it.rect }, width, height, least)

/**
 * Where [cell] lies in the picker's map [width] by [height]: its rectangle scaled to it. A floating cell is at least
 * [least] across, as the tiled ones are made, grown about its middle so that RTL still mirrors it, and kept inside
 * the map: the map was not grown for it.
 */
internal fun zoomPickerBox(cell: ZoomCell, width: Float, height: Float, least: Float): PickerBox {
    val r = cell.rect
    if (!cell.floating) return PickerBox(width * r.left, height * r.top, width * r.width, height * r.height)
    val w = max(width * r.width, least).coerceAtMost(width)
    val h = max(height * r.height, least).coerceAtMost(height)
    val left = width * (r.left + r.width / 2) - w / 2
    val top = height * (r.top + r.height / 2) - h / 2
    return PickerBox(left.coerceIn(0f, width - w), top.coerceIn(0f, height - h), w, h)
}

/** How near two edges in dp are taken as one. */
private const val SameEdge = 0.01f

/**
 * Whether [box] keeps a part [least] by [least] that none of [over] covers: a finger's target of its own. The boxes'
 * edges cut [box] into a grid, and some run of its free squares must be [least] across both ways.
 */
internal fun keepsTarget(box: PickerBox, over: List<PickerBox>, least: Float): Boolean {
    val right = box.left + box.width
    val bottom = box.top + box.height
    val covers = over.mapNotNull { o ->
        val l = max(o.left, box.left)
        val t = max(o.top, box.top)
        val r = minOf(o.left + o.width, right)
        val b = minOf(o.top + o.height, bottom)
        if (r - l > SameEdge && b - t > SameEdge) PickerBox(l, t, r - l, b - t) else null
    }
    val xs = (listOf(box.left, right) + covers.flatMap { listOf(it.left, it.left + it.width) }).distinct().sorted()
    val ys = (listOf(box.top, bottom) + covers.flatMap { listOf(it.top, it.top + it.height) }).distinct().sorted()
    // Whether the grid's square from xs[i] and ys[j] lies outside every cover: its middle does.
    val free = Array(xs.size - 1) { i ->
        BooleanArray(ys.size - 1) { j ->
            val x = (xs[i] + xs[i + 1]) / 2
            val y = (ys[j] + ys[j + 1]) / 2
            covers.none { x > it.left && x < it.left + it.width && y > it.top && y < it.top + it.height }
        }
    }
    for (i0 in 0 until xs.size - 1) for (i1 in i0 + 1 until xs.size) {
        if (xs[i1] - xs[i0] < least - SameEdge) continue
        for (j0 in 0 until ys.size - 1) for (j1 in j0 + 1 until ys.size) {
            if (ys[j1] - ys[j0] < least - SameEdge) continue
            if ((i0 until i1).all { i -> (j0 until j1).all { j -> free[i][j] } }) return true
        }
    }
    return false
}

/**
 * The cells of [map] that the floating cells drawn over them leave no finger's target in a map [width] by [height]
 * (#171): a tap there takes the floating cell, and so does a screen reader's finger exploring the map. A floating
 * cell lies over the tiled ones and the floating ones before it. The picker lists these in a row under the map. The
 * minimized cells are not on the map, so none of them is.
 */
internal fun zoomCoveredCells(map: ZoomMap, width: Float, height: Float, least: Float): Set<String> {
    val cells = map.cells.filter { !it.minimized }
    val boxes = cells.map { zoomPickerBox(it, width, height, least) }
    return cells.indices.filter { i ->
        val over = (i + 1 until cells.size).filter { cells[it].floating }.map { boxes[it] }
        over.isNotEmpty() && !keepsTarget(boxes[i], over, least)
    }.mapTo(mutableSetOf()) { cells[it].block }
}

/** The minimap's board size: 46 by 30 (`.mini`), its cells 4 inside its edge. */
private const val MiniWidth = 46f
private const val MiniHeight = 30f
private const val MiniInset = 4f

/** The picker's map at least (`.bigmap` in a pop 214 wide with 10 inside), and the room around each cell. */
private const val PickerWidth = 194f
private const val PickerHeight = 128f
private const val PickerCellInset = 2f

/** A finger's target, the least size of a picker cell. */
private const val TargetDp = 48f

/**
 * The minimap of a zoomed tab ([ZoomMap]) at the caption's end, [height] board units high in board [unit]s, and
 * its picker, which names the panes with [name]. A tap opens the picker above the caption, a horizontal swipe brings
 * the next or previous pane; both call [onZoom] with the pane to open ([chooseZoomed]). While it is not [enabled] (no
 * server to send the zoom to) it only shows the panes: it takes no tap or swipe, and an open picker closes. Another tab
 * closes it too.
 */
@Composable
internal fun ZoomMinimap(
    map: ZoomMap, unit: Dp, height: Float, enabled: Boolean, name: (String) -> String, onZoom: (String) -> Unit,
    resumes: (String) -> String? = { null },
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val feel = rememberFeel()
    val current by rememberUpdatedState(map)
    val zoom by rememberUpdatedState(onZoom)
    val live by rememberUpdatedState(enabled)
    // The tab the picker was opened for: another tab, or the connection going, closes it.
    var openFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(enabled) { if (!enabled) openFor = null }
    var at by remember { mutableStateOf<IntRect?>(null) }
    val shape = rounded(unit * 6 * height / MiniHeight)
    val sheet = VeloTheme.colors.sheet
    val line = VeloTheme.surface.secondary
    val fill = VeloTheme.surface.accent
    val ring = VeloTheme.surface.glass
    Box(
        Modifier.testTag("caption-minimap").size(unit * MiniWidth * height / MiniHeight, unit * height)
            .onGloballyPositioned { at = it.onScreen() }
            .glass(shape)
            .semantics {
                contentDescription = zoomMinimapDescription(map)
                zoomMinimapState(map)?.let { stateDescription = it }
                role = Role.Button
                if (!enabled) disabled()
                else {
                    onClick { openFor = current.tab; true }
                    customActions = listOf(
                        CustomAccessibilityAction("Next pane") { zoom(current.step(1)); true },
                        CustomAccessibilityAction("Previous pane") { zoom(current.step(-1)); true },
                    )
                }
            }
            .pointerInput(rtl) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!live) return@awaitEachGesture
                    var swiping = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val dx = change.position.x - down.position.x
                        if (!swiping && abs(dx) > viewConfiguration.touchSlop) swiping = true
                        if (swiping) change.consume()
                        if (!change.pressed) {
                            if (swiping) {
                                feel(Feel.Step)
                                zoom(current.swiped(dx, rtl))
                            } else if (!change.isConsumed) openFor = current.tab
                            break
                        }
                    }
                }
            }
            .padding(unit * MiniInset * height / MiniHeight)
            .drawBehind {
                val edge = 1.dp.toPx()
                val corner = CornerRadius(2.dp.toPx())
                val dot = unit.toPx() * 5f
                for (cell in map.cells) {
                    val r = cell.rect
                    val topLeft = Offset(r.left * size.width + edge, r.top * size.height + edge)
                    val box = Size(r.width * size.width - 2 * edge, r.height * size.height - 2 * edge)
                    if (box.width <= 0f || box.height <= 0f) continue
                    // A minimized cell is a capsule, as the minimized pane's is.
                    val round = if (cell.minimized) CornerRadius(box.height / 2) else corner
                    if (cell.block == map.zoomed) drawRoundRect(fill, topLeft, box, round)
                    else {
                        // A floating cell hides the lines of the cells under it, as its pane hides theirs; so does a
                        // minimized one, as its capsule lies over the panes.
                        if (cell.floating || cell.minimized) drawRoundRect(ring, topLeft, box, round)
                        drawRoundRect(line, topLeft + Offset(edge / 2, edge / 2), Size(box.width - edge, box.height - edge), round, Stroke(edge))
                    }
                }
                // The zoomed cell's outline over every cell, in its fill's colour (#183): a floating cell over it hides
                // its fill, as its pane lies over the full screen one, but not where the full screen pane is.
                map.cells.firstOrNull { it.block == map.zoomed }?.let { cell ->
                    val r = cell.rect
                    val topLeft = Offset(r.left * size.width + edge, r.top * size.height + edge)
                    val box = Size(r.width * size.width - 2 * edge, r.height * size.height - 2 * edge)
                    val round = if (cell.minimized) CornerRadius((box.height - edge) / 2) else corner
                    if (box.width > edge && box.height > edge) {
                        drawRoundRect(fill, topLeft + Offset(edge / 2, edge / 2), Size(box.width - edge, box.height - edge), round, Stroke(edge))
                    }
                }
                // The dots over every cell: a floating cell hides no report of a pane under it.
                for (cell in map.cells) {
                    val r = cell.rect
                    if (r.width * size.width <= 2 * edge || r.height * size.height <= 2 * edge) continue
                    val tint = cell.alert?.let(::tileDot)?.let { dotTint(it, sheet.accent, sheet.warning, sheet.danger) } ?: continue
                    // At the cell's upper end corner, ringed in the minimap's glass.
                    val x = if (rtl) r.left * size.width + dot / 2 else r.right * size.width - dot / 2
                    val center = Offset(x, r.top * size.height + dot / 2)
                    drawCircle(ring, dot / 2 + 1.5f * unit.toPx(), center)
                    drawCircle(tint, dot / 2, center)
                }
            },
    )
    val density = LocalDensity.current
    // A cell's target is inside the room around it.
    val least = TargetDp + 2 * VeloTheme.medium(PickerCellInset.dp).value
    val (mapW, mapH) = zoomPickerSize(map, VeloTheme.medium(PickerWidth.dp).value, VeloTheme.medium(PickerHeight.dp).value, least)
    val padding = VeloTheme.sizes.overlayPadding
    // The least height the picker is of use in (#182): its title, a row of cells, and each row under the map there
    // is. With less room on both sides of the caption it opens over it, as it did before.
    val textLine = with(density) { VeloTheme.type.caption.lineHeight.toDp() }
    val unitDp = VeloTheme.medium(1.dp)
    val rowUnder = remember(map.cells.map { it.rect to it.floating }, mapW, mapH, least) { zoomCoveredCells(map, mapW, mapH, least).isNotEmpty() }
    val rowsUnder = listOf(rowUnder, map.cells.any { it.minimized }).count { it }
    val leastHeight = padding * 2 + textLine + unitDp * 8 + least.dp + (unitDp * 14 + textLine + MinimizedCapsuleHeight) * rowsUnder
    // Its end at the minimap's end, above the caption: below it only where there is more room there, as over the
    // keyboard. It does not cover the minimap it came from (#182): no higher than the room, the map scrolls in it.
    val most = VeloTheme.sizes.dialogWidth
    val anchor = {
        at?.let { mini ->
            // No wider than the popover, which scrolls a wider map: its end stays at the minimap's.
            val width = with(density) { minOf(mapW.dp + padding * 2, most).roundToPx() }
            val left = if (rtl) mini.left else mini.right - width
            IntRect(left, mini.top, left + width, mini.bottom)
        }
    }
    // It edits no text: the keyboard stays up for the full screen pane, which keeps its size.
    VeloPopover(enabled && openFor == map.tab, onDismissRequest = { openFor = null }, modifier = Modifier.testTag("minimap-picker"),
        anchor = anchor, keepImeTarget = true, keepsAnchorClear = true, leastHeight = leastHeight) {
        ZoomPicker(map, mapW, mapH, least, name, resumes) { block ->
            openFor = null
            if (block != map.zoomed) zoom(block)
        }
    }
}

/** The colour of a cell's [dot], as the tab's tile colours its own. */
private fun dotTint(dot: TileDot, unread: Color, waiting: Color, failed: Color): Color = when (dot) {
    TileDot.Unread -> unread
    TileDot.Waiting -> waiting
    TileDot.Failed -> failed
}

/**
 * The picker (`.pop`): its title, then a button per pane where the layout puts it, [mapW] by [mapH] dp, named with
 * [name]. The cells are placed as [ZoomMap] has them, already mirrored in RTL, at least [least] across
 * ([zoomPickerBox]); the floating ones come last, so they are drawn and touched over the tiled ones. A map larger than
 * the popover scrolls, as the minimized panes' row does, and shows the zoomed cell, at once. A cell the floating ones
 * leave no finger's target ([zoomCoveredCells]) is a capsule in a row under the map instead, as a minimized pane is
 * (#171): a finger picks it there and a screen reader says it there alone. Its strip left on the map still takes a tap,
 * but a screen reader does not say it again. The minimized panes, which have no place on the map, are capsules in a
 * row of their own under it, last (#667).
 */
@Composable
private fun ColumnScope.ZoomPicker(
    map: ZoomMap, mapW: Float, mapH: Float, least: Float, name: (String) -> String, resumes: (String) -> String? = { null }, onPick: (String) -> Unit,
) {
    val c = VeloTheme.surface
    val sheet = VeloTheme.colors.sheet
    val unit = VeloTheme.medium(1.dp)
    Text("Panes in this tab", Modifier.padding(bottom = unit * 8), color = c.secondary, style = VeloTheme.type.caption)
    val width = mapW.dp
    val height = mapH.dp
    val across = rememberScrollState()
    val down = rememberScrollState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    // The zoomed cell in the middle of what shows, without a slide; again when another device zooms another pane.
    // The map can change while the effect waits for the viewports: it reads the one shown then.
    val shown by rememberUpdatedState(Triple(map, mapW, mapH))
    LaunchedEffect(map.zoomed) {
        snapshotFlow { across.viewportSize > 0 && down.viewportSize > 0 }.first { it }
        val (now, nowW, nowH) = shown
        val cell = now.cells.firstOrNull { it.block == now.zoomed && !it.minimized } ?: return@LaunchedEffect
        val box = zoomPickerBox(cell, nowW, nowH, least)
        with(density) {
            val middle = (box.left + box.width / 2).dp.toPx()
            // In RTL the scroll starts at the map's right edge.
            val x = if (rtl) nowW.dp.toPx() - middle else middle
            across.scrollTo((x - across.viewportSize / 2f).roundToInt())
            down.scrollTo(((box.top + box.height / 2).dp.toPx() - down.viewportSize / 2f).roundToInt())
        }
    }
    // Not again for a report that changes a cell's dot: only the places of the cells change which are covered.
    val covered = remember(map.cells.map { it.rect to it.floating }, mapW, mapH, least) { zoomCoveredCells(map, mapW, mapH, least) }
    // One scroll a node: a node keeps one scroll action, and a screen reader needs both. The map gives up its height
    // to the row under it, which has no scroll of its own up and down.
    Box(Modifier.weight(1f, fill = false).testTag("minimap-picker-map").horizontalScroll(across)) {
        Box(Modifier.testTag("minimap-picker-rows").verticalScroll(down)) {
            Box(Modifier.size(width, height)) {
                for ((index, cell) in map.cells.withIndex()) {
                    if (cell.minimized) continue
                    val box = zoomPickerBox(cell, mapW, mapH, least)
                    val on = cell.block == map.zoomed
                    val named = name(cell.block)
                    val resume = resumes(cell.block)
                    Box(
                        // From the left edge, not the line's start: the rectangles are mirrored already.
                        Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset(box.left.dp, box.top.dp).size(box.width.dp, box.height.dp)
                            .padding(unit * PickerCellInset).testTag("minimap-picker-cell-${cell.block}")
                            .background(if (on) c.accent else c.glass, rounded(unit * 7))
                            .then(if (on) Modifier else Modifier.border(VeloTheme.sizes.edge, c.glassEdge, rounded(unit * 7)))
                            .then(
                                // Said in the row under the map: what is left of it here takes a tap, which a screen
                                // reader does not hear of. The clearing outside the click clears the click's semantics too.
                                if (cell.block in covered) Modifier.clearAndSetSemantics { }.clickable { onPick(cell.block) }
                                else Modifier.clickable(role = Role.Button) { onPick(cell.block) }
                                    .semantics {
                                        contentDescription = zoomCellDescription(map, index, cell, named, resume)
                                        selected = on
                                        // In the panes' order, not where they lie: a floating cell lies among the tiled ones.
                                        traversalIndex = index.toFloat()
                                    },
                            )
                            .padding(unit * 7),
                    ) {
                        Column(Modifier.align(Alignment.BottomStart).clearAndSetSemantics { },
                            verticalArrangement = Arrangement.spacedBy(unit * 2)) {
                            Text(named, color = if (on) c.onAccent else c.text, style = VeloTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(zoomCellLine(index, resume), color = if (on) c.onAccent.copy(alpha = 0.7f) else c.secondary, style = VeloTheme.type.caption,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        cell.alert?.let(::tileDot)?.let { dot ->
                            Box(Modifier.align(Alignment.TopEnd).size(unit * 6)
                                .background(dotTint(dot, sheet.accent, sheet.warning, sheet.danger), CircleShape))
                        }
                    }
                }
            }
        }
    }
    if (covered.isNotEmpty()) PickerCapsules(map, covered, "Under floating panes", "minimap-picker-covered", width, name, onPick, resumes)
    val minimized = map.cells.filter { it.minimized }.mapTo(mutableSetOf()) { it.block }
    if (minimized.isNotEmpty()) PickerCapsules(map, minimized, "Minimized panes", "minimap-picker-minimized", width, name, onPick, resumes)
}

/**
 * A row under the picker's map, under its [title]: a capsule for each cell of [map] in [blocks], in the panes' order,
 * as tall as a minimized pane's ([MinimizedCapsuleHeight]) and named with [name]; the row and its capsules are tagged
 * after [tag]. It is no wider than the map, [width], and scrolls sideways past it: a wider row would widen the popover,
 * whose end would then leave the minimap's. It opens on the zoomed pane's capsule when that pane is one of them, as
 * the map opens on its cell.
 */
@Composable
private fun PickerCapsules(
    map: ZoomMap, blocks: Set<String>, title: String, tag: String, width: Dp, name: (String) -> String, onPick: (String) -> Unit,
    resumes: (String) -> String? = { null },
) {
    val c = VeloTheme.surface
    val sheet = VeloTheme.colors.sheet
    val sizes = VeloTheme.sizes
    val unit = VeloTheme.medium(1.dp)
    val along = rememberScrollState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The zoomed pane's capsule in the row, its left from the row's left and its width in px, with its block.
    var zoomedAt by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }
    val zoomed by rememberUpdatedState(map.zoomed)
    LaunchedEffect(map.zoomed) {
        val (_, left, wide) = snapshotFlow { zoomedAt?.takeIf { it.first == zoomed && along.viewportSize > 0 } }.first { it != null }!!
        val middle = left + wide / 2
        // In RTL the scroll starts at the row's right edge.
        val x = if (rtl) along.maxValue + along.viewportSize - middle else middle
        along.scrollTo(x - along.viewportSize / 2)
    }
    Text(title, Modifier.padding(top = unit * 8, bottom = unit * 6), color = c.secondary, style = VeloTheme.type.caption)
    Row(Modifier.testTag(tag).widthIn(max = width).horizontalScroll(along),
        horizontalArrangement = Arrangement.spacedBy(sizes.gapCompact)) {
        for ((index, cell) in map.cells.withIndex()) {
            if (cell.block !in blocks) continue
            val on = cell.block == map.zoomed
            val named = name(cell.block)
            val resume = resumes(cell.block)
            Row(
                Modifier.testTag("$tag-${cell.block}").height(MinimizedCapsuleHeight)
                    .then(if (on) Modifier.onPlaced { zoomedAt = Triple(cell.block, it.positionInParent().x.roundToInt(), it.size.width) } else Modifier)
                    .widthIn(min = TargetDp.dp, max = sizes.menuMinWidth)
                    .background(if (on) c.accent else c.glass, rounded(unit * 7))
                    .then(if (on) Modifier else Modifier.border(sizes.edge, c.glassEdge, rounded(unit * 7)))
                    .clickable(role = Role.Button) { onPick(cell.block) }
                    .semantics {
                        contentDescription = zoomCellDescription(map, index, cell, named, resume)
                        selected = on
                    }
                    .padding(horizontal = sizes.rowPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(sizes.gapCompact),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(sizes.gapCompact)) {
                    cell.alert?.let(::tileDot)?.let { dot ->
                        Box(Modifier.size(unit * 6).background(dotTint(dot, sheet.accent, sheet.warning, sheet.danger), CircleShape))
                    }
                    // The number is weighted no more, as before #800: a capsule without a record draws as one did then,
                    // the name free to the whole width the number leaves. With a record, the name and the record's line
                    // are weighted, each held to half of what is left; the line is drawn on one line with an ellipsis,
                    // for a wrap would leave only the number's start and hide the program's name (#800).
                    Text(named, Modifier.weight(1f, fill = false).clearAndSetSemantics { testTag = "$tag-${cell.block}-name" }, color = if (on) c.onAccent else c.text,
                        style = VeloTheme.type.caption.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Pane ${index + 1}", Modifier.clearAndSetSemantics { testTag = "$tag-${cell.block}-number" },
                        color = if (on) c.onAccent.copy(alpha = 0.7f) else c.secondary, style = VeloTheme.type.caption, maxLines = 1)
                    resume?.let {
                        Text("· $it", Modifier.weight(1f, fill = false).clearAndSetSemantics { testTag = "$tag-${cell.block}-line" },
                            color = if (on) c.onAccent.copy(alpha = 0.7f) else c.secondary, style = VeloTheme.type.caption,
                            softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
