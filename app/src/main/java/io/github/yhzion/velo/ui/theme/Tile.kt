package io.github.yhzion.velo.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import io.github.yhzion.velo.ui.icon.IconPlate
import io.github.yhzion.velo.ui.icon.ProgramIconInfo
import io.github.yhzion.velo.ui.icon.ProgramMark
import io.github.yhzion.velo.ui.icon.TabTileConfiguration
import io.github.yhzion.velo.ui.icon.TileAttentionScope
import io.github.yhzion.velo.ui.tileAttention
import io.github.yhzion.velo.ui.icon.cardGeometry
import io.github.yhzion.velo.ui.icon.neutral
import io.github.yhzion.velo.ui.icon.place
import io.github.yhzion.velo.ui.icon.plate
import io.github.yhzion.velo.ui.icon.programIcon
import kotlin.math.ceil
import kotlin.math.max

/** The most tiles a split tab draws; from one pane more, the pane count shows. */
const val MaxTileLayers = 4

/** How many tiles a tab of [panes] panes draws: one per pane, at least one and at most [MaxTileLayers]. */
fun tileLayers(panes: Int): Int = panes.coerceIn(1, MaxTileLayers)

/** Whether the pane count shows: when there are more panes than layers. */
fun tilePaneCountShown(panes: Int): Boolean = panes > MaxTileLayers

/** How far each layer behind stands above the one in front of it, for a face [size] across. */
fun tileStep(size: Float): Float = max(2.5f, size * 0.115f)

/** The square the tile takes: the face and room for three steps above it, so a row's text never moves. */
fun tileBox(size: Float): Float = size + ceil(tileStep(size) * 3)

/**
 * The part of the tile's box a tile is laid out by when it lines up by its face (the caption under
 * the panes, a tab's row in the sidebar and in Activity): the face alone. The layers stand above the
 * face and draw outside it.
 */
fun tileFaceBounds(size: Float): Rect {
    val top = tileBox(size) - size
    return Rect(0f, top, size, top + size)
}

/**
 * The room a row of text keeps beside a tile that is laid out by its face ([TabTile]'s byFace): what the tile's box has
 * past the face's end, where the state dot reaches. The row's text stands where the whole box would put it.
 */
@Composable
fun Modifier.tileRowRoom(): Modifier {
    val face = VeloTheme.sizes.tabTile / VeloTheme.sizes.unit
    return padding(end = VeloTheme.sizes.unit * (tileBox(face) - face))
}

/**
 * How far below the middle of its row in the sidebar's list the face of a tab of [panes] panes stands, in the face's
 * units. With the face at the middle, the shown tab's outline touches the farthest of four tiles, and it covers a part of
 * the pane count, which stands at the tile's start, where the row's end is round.
 */
fun tileRowDrop(panes: Int): Int = when {
    tilePaneCountShown(panes) -> 4
    panes == MaxTileLayers -> 2
    else -> 0
}

/** A layer behind the face. [number] is the board's name for it: 2 is just behind the face, 4 the farthest. */
data class TileLayer(val number: Int, val dy: Float, val scale: Float, val alpha: Float, val brightness: Float)

/**
 * The layers behind the face of a tab of [panes] panes, the farthest first, as Rex for Mac stacks
 * them (#217): each stands [TileLayer.dy] above the one in front of it, straight behind the face,
 * [TileLayer.scale] as wide, and dimmed, so only its top edge shows above the face.
 */
fun tileBackLayers(panes: Int, size: Float): List<TileLayer> {
    val step = tileStep(size)
    return (tileLayers(panes) - 1 downTo 1).map { i ->
        TileLayer(i + 1, -i * step, 1 - i * 0.12f, 1 - i * 0.12f, 0.85f - i * 0.1f)
    }
}

/**
 * Where [layer] stands in the tile's box, for a face [size] across (the face at the box's lower
 * left): the face made [TileLayer.scale] as large about its middle, with its top [TileLayer.dy]
 * from the face's. The layer is laid out there, not transformed, so its box is the one it draws in.
 */
fun tileLayerRect(layer: TileLayer, size: Float): Rect {
    val side = size * layer.scale
    val left = (size - side) / 2
    val top = tileBox(size) - size + layer.dy
    return Rect(left, top, left + side, top + side)
}

/**
 * Nearest layer first. Preserve layout order through four panes. From five, show each other
 * program by frequency, breaking ties in layout order and filling spare layers with the most
 * frequent program. Group by glyph ID, not by per-pane state such as progress or selection.
 */
fun tileBehind(face: ProgramIconInfo, others: List<ProgramIconInfo>, panes: Int): List<ProgramIconInfo> {
    val slots = tileLayers(panes) - 1
    if (slots == 0) return emptyList()
    val terminal = programIcon(null).copy(activeTab = face.activeTab)
    if (!tilePaneCountShown(panes)) return List(slots) { others.getOrNull(it) ?: terminal }
    val count = panes - 1
    val programs = others.take(count)
    val counts = programs.groupingBy { it.glyphID }.eachCount().toMutableMap()
    if (programs.size < count) counts[terminal.glyphID] = (counts[terminal.glyphID] ?: 0) + count - programs.size
    val kinds = counts.keys.filter { it != face.glyphID }.sortedByDescending { counts.getValue(it) }.take(slots)
    val extra = slots - kinds.size
    val most = (listOf(face.glyphID) + counts.keys).maxBy { (counts[it] ?: 0) + if (it == face.glyphID) 1 else 0 }
    val ids = if (most in kinds) kinds.flatMap { if (it == most) List(extra + 1) { most } else listOf(it) }
        else kinds + List(extra) { most }
    return ids.map { id ->
        programs.firstOrNull { it.glyphID == id } ?: if (id == face.glyphID) face.copy(activePane = false) else terminal
    }
}

/** Put the ring at the outer corner, clear of marks up to 74% across at all densities. */
fun tileDotRect(size: Float, dot: Float = (size * 0.30f).coerceIn(5f, 9f)): Rect {
    val left = size - dot * 0.42f
    val top = tileBox(size) - size - dot * 0.42f
    return Rect(left, top, left + dot, top + dot)
}

/**
 * The progress pie on the face (#250), for a face [size] across, in the face's units: a ring and,
 * inside it with a gap, a wedge that fills clockwise from twelve o'clock. Rex for Mac's sidebar
 * draws it so, about half the face across (report 242, section 6).
 */
data class TilePie(val ring: Float, val line: Float, val wedge: Float)

fun tilePie(size: Float): TilePie = TilePie(ring = size * 0.25f, line = max(1f, size * 0.05f), wedge = size * 0.15f)

/** How many degrees of the wedge a report of [progress] percent fills; out of 0..100 is the nearer end. */
fun tilePieSweep(progress: Int): Float = 360f * progress.coerceIn(0, 100) / 100

/** The count uses the room above the face reserved for the three back layers. This also
 * clears the logo in captions where the old lower-right chip covered most of the mark. */
fun tileCountRect(size: Float, digits: Int): Rect {
    val height = (size * 0.43f).coerceIn(8.5f, 14f)
    val width = max(height, (digits * 0.45f + 0.55f) * height)
    val right = minOf(width, size * 0.73f)
    return Rect(right - width, 0f, right, height)
}

/** What a screen reader says for the tile: the program, and the panes when there are several. */
fun tileLabel(icon: ProgramIconInfo, panes: Int): String = icon.label + if (panes > 1) ", $panes panes" else ""

/** The state a tile's dot shows at its upper right. */
enum class TileDot { Unread, Waiting, Failed }

/**
 * A catalog face with one configuration per place. [behind] holds the other programs,
 * nearest first. [byFace] leaves the room for the stack outside the alignment box.
 *
 * [progress] (0 to 100) puts a progress pie on a plain glass face in place of the logo ([tilePie], #250).
 *
 * [tag] is the tile's test tag, `tab-tile-<tab id>`; its parts get the canvas's names under it
 * (`-face`, `-logo`, `-letter`, `-pie`, `-layer-N`, `-badge`, `-pane-count`). [contentDescription] is
 * what a screen reader says, with [stateDescription] (the state its dot shows); a null
 * [contentDescription] leaves the tile out, for a row that says it itself. The letter and the pane
 * count are part of the picture and are never said on their own.
 *
 * With [stop] the tile is a screen reader's stop of its own, in its place on the screen: it takes its parts in (their
 * tags make them nodes, so without it Compose leaves the tile out of the order it gives, and TalkBack reaches it
 * last, #205). A tile in a row that is the stop, as a sidebar row, keeps it false, so the row is not split.
 */
@Composable
fun TabTile(
    icon: ProgramIconInfo, configuration: TabTileConfiguration, modifier: Modifier = Modifier, panes: Int = 1,
    behind: List<ProgramIconInfo> = emptyList(), size: Dp = VeloTheme.sizes.tabTile,
    dot: TileDot? = icon.badge, ring: Color = VeloTheme.surface.surface, tag: String? = null,
    contentDescription: String? = tileLabel(icon, panes), stateDescription: String? = null, byFace: Boolean = false,
    stop: Boolean = false, progress: Int? = icon.progress, attentionScale: Float = 0f,
) {
    // A tile on a dark surface (the placement reads the surface's own luminance) keeps the dark rim, badge and progress colours.
    val colors = if (configuration.darkSurface) VeloPalettes.dark.sheet else VeloTheme.standardSheet
    val unit = VeloTheme.sizes.unit.value
    val s = size.value / unit
    val density = LocalDensity.current
    val geometry = cardGeometry(s, configuration)
    val classic = classicIcon(icon.glyphID).takeIf { progress == null }
    val mono = icon.neutral(configuration)
    val ringColor = if (mono) (if (configuration.darkSurface) Color(0xFF202020) else Color(0xFFEAEAEA)) else ring
    val count = panes.coerceAtLeast(1)
    val motion = tileAttention(configuration, attentionScale, size)
    val all = configuration.attentionScope == TileAttentionScope.All
    fun u(v: Float): Dp = (v * unit).dp
    fun Modifier.tagged(part: String) = if (tag != null) testTag(if (part.isEmpty()) tag else "$tag-$part") else this
    val laidOut = if (!byFace) Modifier else Modifier.layout { measurable, _ ->
        val box = measurable.measure(Constraints())
        // The face's pixels, as the face below is sized, so its centre is the reported centre.
        val face = size.roundToPx()
        layout(u(tileFaceBounds(s).right).roundToPx(), face) { box.placeRelative(0, face - box.height) }
    }
    Box(
        modifier.then(laidOut).size(u(tileBox(s))).tagged("").then(if (all) motion else Modifier)
            .then(if (contentDescription != null) Modifier.semantics(mergeDescendants = stop) {
                this.contentDescription = contentDescription
                role = Role.Image
                if (stateDescription != null) this.stateDescription = stateDescription
            } else Modifier),
    ) {
        for (layer in tileBackLayers(count.coerceAtMost(configuration.maxIcons), s)) {
            val r = tileLayerRect(layer, s)
            val program = behind.getOrNull(layer.number - 2) ?: icon
            val base = Modifier.offset(u(r.left), u(r.top))
                .size(u(r.width), u(r.height)).tagged("layer-${layer.number}")
                .graphicsLayer { alpha = layer.alpha }
            val back = classicIcon(program.glyphID)
            if (back != null) {
                ClassicLayer(back, size, layer, program.neutral(configuration), base)
            } else {
                val backPlate = program.plate(configuration)
                val shaped = if (backPlate.fillOpacity < 1f) base.graphicsLayer { alpha = layer.alpha * backPlate.fillOpacity } else base
                Box(shaped.veloPlate(backPlate, u(geometry.radius * layer.scale), colors.glassEdge, u(layer.scale), layer.brightness))
            }
        }
        // Keep the badge and pane count attached to the reporting face for either scope.
        Box(Modifier.matchParentSize().then(if (all) Modifier else motion)) {
            Box(Modifier.align(Alignment.BottomStart).size(size).tagged("face"), contentAlignment = Alignment.Center) {
                if (classic != null) {
                    ClassicFace(classic, icon.glyphID, size, mono, configuration, tag)
                } else {
                    val mark = icon.place(configuration, s, unit, density.density)
                    val plate = if (progress == null || mono) mark.plate else IconPlate(colors.glass, colors.ok, null, false)
                    val plateModifier = Modifier.size(u(geometry.width), u(geometry.height))
                        .let { if (plate.fillOpacity < 1f) it.graphicsLayer { alpha = plate.fillOpacity } else it }
                        .veloPlate(plate, u(geometry.radius), colors.glassEdge, u(1f))
                    Box(plateModifier)
                    if (progress != null) {
                        val pie = tilePie(s)
                        Box(Modifier.size(u(pie.ring * 2)).tagged("pie").drawBehind {
                            drawPie(if (mono) plate.ink else colors.ok, tilePieSweep(progress), u(pie.line).toPx(), u(pie.wedge).toPx())
                        })
                    } else if (mark.resource != null) {
                        val side = u(mark.side)
                        ProgramMark(mark, side, Modifier.offset(y = u(mark.offsetY)).size(side).tagged("logo"))
                    } else {
                        ProgramLetter(checkNotNull(mark.monogram), checkNotNull(mark.tint), size, Modifier.tagged("letter"))
                    }
                }
            }
            if (dot != null && configuration.showsAttentionBadge) {
                val r = tileDotRect(s)
                // The ring follows the surrounding UI, even for a fixed black logo on a light plate.
                val tint = if (mono) {
                    if (configuration.darkSurface) Color.White else Color(0xFF303030)
                } else when (dot) {
                    TileDot.Unread -> colors.accent
                    TileDot.Waiting -> colors.warning
                    TileDot.Failed -> colors.danger
                }
                Box(Modifier.offset(u(r.left), u(r.top)).size(u(r.width)).tagged("badge").drawBehind {
                    drawRingedDot(tint, ringColor, u(r.width * 0.19f).toPx())
                })
            }
            if (count > configuration.maxIcons) {
                val r = tileCountRect(s, count.toString().length)
                val font = with(density) { u(r.height * 0.75f).toSp() }
                val line = with(density) { u(r.height).toSp() }
                val chip = if (mono) Color(0xFF535353) else Color(0xFF464B57)
                Box(
                    Modifier.offset(u(r.left), u(r.top)).size(u(r.width), u(r.height)).tagged("pane-count")
                        .drawBehind {
                            val stroke = u(1f).toPx()
                            drawRoundRect(ringColor, Offset(-stroke, -stroke), Size(this.size.width + stroke * 2, this.size.height + stroke * 2),
                                CornerRadius(this.size.height / 2 + stroke))
                            drawRoundRect(chip, cornerRadius = CornerRadius(this.size.height / 2))
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("$panes", Modifier.semantics { hideFromAccessibility() }.wrapContentHeight(unbounded = true),
                        color = Color.White, fontSize = font, lineHeight = line, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun ProgramLetter(text: String, ink: Color, size: Dp, modifier: Modifier = Modifier) {
    val letterSize = size * 0.49f
    val font = with(LocalDensity.current) { letterSize.toSp() }
    Text(
        text, modifier.semantics { hideFromAccessibility() }.height(letterSize).wrapContentHeight(unbounded = true),
        color = ink, maxLines = 1, fontSize = font, lineHeight = font, fontWeight = FontWeight.Bold,
    )
}

/** The progress pie in its square: a ring [line] wide on the square's edge, and a wedge of [radius] that fills [sweep] degrees from twelve o'clock. */
private fun DrawScope.drawPie(tint: Color, sweep: Float, line: Float, radius: Float) {
    drawCircle(tint, size.minDimension / 2 - line / 2, style = Stroke(line))
    if (sweep <= 0f) return
    drawArc(tint, -90f, sweep, useCenter = true, topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2))
}

/** A dot of [tint] in a ring of [ring] [ringWidth] wide, drawn outside the dot's square. */
private fun DrawScope.drawRingedDot(tint: Color, ring: Color, ringWidth: Float) {
    val r = size.minDimension / 2
    drawCircle(ring, r + ringWidth)
    drawCircle(tint, r)
}
