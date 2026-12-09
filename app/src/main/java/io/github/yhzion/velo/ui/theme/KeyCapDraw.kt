package io.github.yhzion.velo.ui.theme

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Easing
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import io.github.yhzion.velo.ui.KeyCapGroup
import kotlin.math.ceil

// How a Velo keycap and its strip are drawn (Caps board, #381): a skirt with a face standing in it,
// the face lower while a finger holds the key or a modifier is armed. Components.kt has the key itself.

/**
 * The Velo keycap's shape, at Medium. The lengths scale with the size as every shape does; the
 * lines, the ring and the shadows are of the screen and do not.
 */
internal object KeyCapShape {
    /** The skirt's corners; the strip's 16 no longer sets them. */
    val skirtRadius = 6.dp
    val faceRadius = 4.dp
    /** The face stands this far inside the skirt's sides. */
    val faceSide = 2.dp
    /** The face at rest, from the cap's top and from its bottom: under it, 3 of the skirt show as the front wall. */
    val restTop = 1.dp
    val restBottom = 4.dp
    /** The face of a key that is held or armed: 2 lower, the front wall 1. */
    val downTop = 3.dp
    val downBottom = 1.dp
    /** The least room between a legend and the face's sides, at every size. */
    val legendClear = 3.dp
    /** The ring that shows the keyboard's focus, and how far outside the skirt it runs. */
    val focusRing = 2.dp
    val focusGap = 1.dp
}

/** The tone of [group]'s caps while they are not armed. */
fun KeyCapColors.of(group: KeyCapGroup): KeyCapTone = when (group) {
    KeyCapGroup.Escape -> escape
    KeyCapGroup.Base -> base
    KeyCapGroup.Modifier -> modifier
    KeyCapGroup.Navigation -> navigation
}

/** A released face is back up in this long. */
internal const val KeyReleaseMillis = 90

private const val ReleaseBack = 1.4f

/**
 * How far a released face has risen, from 0 to 1 over its release: it passes its rest by 7 % near
 * the end and settles, 0.14 dp at the face's top and 0.21 at its bottom, under the 0.3 the design allows.
 */
internal val KeyReleaseEasing = Easing { t ->
    val u = t - 1f
    1f + (ReleaseBack + 1f) * u * u * u + ReleaseBack * u * u
}

private fun whole(dp: Dp, unit: Float) = Math.round(dp.value * unit).toFloat()

/**
 * The face's top, from the cap's top, at [depth]: 0 at rest and 1 held or armed, a little under 0 while a release
 * passes its rest. [unit] is the pixels of one dp at Medium; rest and down are on whole pixels.
 */
internal fun keyFaceTop(depth: Float, unit: Float): Float = lerp(whole(KeyCapShape.restTop, unit), whole(KeyCapShape.downTop, unit), depth)

/** The face's bottom, from the cap's bottom, at [depth] ([keyFaceTop]). */
internal fun keyFaceBottom(depth: Float, unit: Float): Float = lerp(whole(KeyCapShape.restBottom, unit), whole(KeyCapShape.downBottom, unit), depth)

/** The face of a cap of [size] at [depth] ([keyFaceTop]). */
internal fun keyCapFace(size: Size, depth: Float, unit: Float): Rect {
    val side = whole(KeyCapShape.faceSide, unit)
    return Rect(side, keyFaceTop(depth, unit), size.width - side, size.height - keyFaceBottom(depth, unit))
}

/**
 * How far under the cap's middle the face's middle is at [depth]: a legend moves with its face. At rest and down it
 * is a whole pixel, so a legend that stays there is not drawn between two.
 */
internal fun keyLegendShift(depth: Float, unit: Float): Float {
    fun middle(at: Float) = Math.round((keyFaceTop(at, unit) - keyFaceBottom(at, unit)) / 2f).toFloat()
    return lerp(middle(0f), middle(1f), depth)
}

/**
 * The grain of a face: the key bar canvas's own tile of soft noise (its Bar part's `.vgrain`), [Tile] cells across,
 * each cell [Cell] wide as the boards lay it (the tile over 48 dp), laid over the face at [Strength] with the overlay
 * blend. Its middle grey leaves a face's colour as it is on the whole.
 */
internal object KeyCapGrain {
    const val Tile = 96
    val Cell = 0.5.dp
    const val Strength = 0.07f

    /**
     * Where the tile ships: `app/src/main/resources`, at this package's path. The path is absolute on purpose: R8 moves
     * and renames this class in a release build but leaves the file where it is, so a path relative to the class finds
     * nothing there (v2.18.0-edge.2 crashed on its first key cap).
     */
    const val TilePath = "/io/github/yhzion/velo/ui/theme/key-cap-grain.png"

    /** The tile: opaque greys. */
    val tile: android.graphics.Bitmap by lazy {
        val stream = checkNotNull(KeyCapGrain::class.java.getResourceAsStream(TilePath)) { "missing $TilePath" }
        stream.use(android.graphics.BitmapFactory::decodeStream)
    }

    private val brushes = HashMap<Float, ShaderBrush>()

    /** The tile repeated with each cell [Cell] wide on a screen of [density]. Called where a cap is drawn, on the main thread. */
    fun brush(density: Float): ShaderBrush = brushes.getOrPut(density) {
        val shader = ImageShader(tile.asImageBitmap(), TileMode.Repeated, TileMode.Repeated)
        shader.setLocalMatrix(android.graphics.Matrix().apply { setScale(Cell.value * density, Cell.value * density) })
        ShaderBrush(shader)
    }

    /** The tile's width and height on a screen of [density], in pixels. */
    fun span(density: Float): Float = Tile * Cell.value * density
}

/** A paint that draws a black shadow blurred as CSS blurs one of [blur] pixels. */
private fun shadowPaint(blur: Float, alpha: Float) = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.Black.copy(alpha = alpha).toArgb()
    // CSS blurs by half its radius; Android's filter by 0.57735 of its own and a half.
    val radius = (blur / 2f - 0.5f) / 0.57735f
    if (radius > 0f) maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
}

/** The strength of a shadow blurred by one dp, at each half dp from the edge it falls from. */
private val SoftEdge = floatArrayOf(0.5f, 0.309f, 0.159f, 0.067f, 0.023f, 0.006f, 0f)

/** The same from the top of a box, where the shadow's edge lies one dp under it: two half steps earlier. */
private val SoftTop = floatArrayOf(0.841f, 0.691f) + SoftEdge

/**
 * A shadow inside the top of [box], as CSS draws `inset 0 1dp 2dp`: black at [alpha], darkest along the
 * top and fading in three dp, and a fainter line down each side. Built once for a box that stays; [draw] is
 * called inside a clip to the box's shape. [dp] is the pixels of a dp.
 */
internal class InsetTopShadow(private val box: Rect, alpha: Float, dp: Float) {
    private val deep = (SoftTop.size - 1) / 2f * dp
    private val wide = (SoftEdge.size - 1) / 2f * dp

    private fun stops(strengths: FloatArray, alpha: Float, reversed: Boolean = false) = Array(strengths.size) { i ->
        i / (strengths.size - 1f) to Color.Black.copy(alpha = alpha * strengths[if (reversed) strengths.size - 1 - i else i])
    }

    private val top = Brush.verticalGradient(*stops(SoftTop, alpha), startY = box.top, endY = box.top + deep)
    private val left = Brush.horizontalGradient(*stops(SoftEdge, alpha), startX = box.left, endX = box.left + wide)
    private val right = Brush.horizontalGradient(*stops(SoftEdge, alpha, reversed = true), startX = box.right - wide, endX = box.right)

    /** Draws the shadow at [strength] of its alpha. */
    fun draw(scope: DrawScope, strength: Float = 1f) = with(scope) {
        drawRect(top, box.topLeft, Size(box.width, deep), alpha = strength)
        drawRect(left, box.topLeft, Size(wide, box.height), alpha = strength)
        drawRect(right, Offset(box.right - wide, box.top), Size(wide, box.height), alpha = strength)
    }
}

/**
 * Draws a Velo keycap of [tone] behind its legend. [depth] is how far down the face is ([keyFaceTop]) and
 * [darken] how much of the way its top colour is to its bottom colour, 1 while a finger holds it; both are
 * read as the cap is drawn, so a press shows in the next frame without a new composition — and so is [current],
 * the cap's tone now: an armed cap is the latched blue with no new drawing. [unit] is the
 * pixels of one dp at Medium, [seed] moves the grain so that no two keys show the same patch, and
 * [focus] rings the cap that has the keyboard's focus. [armedTone] is the tone a tap arms this cap into
 * (null for a cap no tap arms).
 *
 * A cap at rest, or latched down, is drawn once into an image, and a frame draws that image: the renderer
 * draws the whole window again for each frame, and the caps of a key bar, drawn from their primitives,
 * were most of what a frame cost (`docs/perf.md`, "the working dots are drawn fifteen times a second").
 * The primitives are drawn in the frames in which the face moves and while a finger holds the key.
 * An armed cap's latched look is drawn ahead too, into an image of its own (#809): the lift's frame swaps
 * images, as another key's lift swaps to its rest image, instead of building one on a little core.
 */
internal fun Modifier.keyCapBody(
    tone: KeyCapTone, unit: Float, seed: Int, focus: Color?, depth: () -> Float, darken: () -> Float,
    armedTone: KeyCapTone? = null, current: () -> KeyCapTone = { tone },
): Modifier = drawWithCache {
    val look = CapLook(tone, unit, seed, size, this, layoutDirection)
    val rest = look.still(depth = 0f, darken = 0f)
    val latched by lazy(LazyThreadSafetyMode.NONE) { look.still(depth = 1f, darken = 0f) }
    // The armed look, in the armed tone, beside the cap's own: both images are here before the lift that
    // first draws one (#809). The armed tone is seen only with the face held down by the latch, so it needs
    // no more of its own; a cap whose tone is the armed tone already draws from `look` and its latched image.
    val armedLook = armedTone?.takeIf { it !== tone }?.let { CapLook(it, unit, seed, size, this, layoutDirection) }
    val armedStill = armedLook?.still(depth = 1f, darken = 0f)
    onDrawBehind {
        val armed = armedLook != null && current() == armedTone
        val drawn = if (armed) armedLook!! else look
        val d = depth()
        val dark = darken()
        val still = when {
            d == 1f && dark == 0f -> if (armed) armedStill else latched
            d == 0f && dark == 0f && !armed -> rest
            else -> null
        }
        // The image is drawn where it was made, a pixel for a pixel: nothing to filter.
        if (still != null) drawImage(still, dstOffset = IntOffset(-drawn.stillPad, -drawn.stillPad), filterQuality = FilterQuality.None)
        else with(drawn) { primitives(d, dark) }
        if (focus != null) {
            val width = KeyCapShape.focusRing.toPx()
            val out = KeyCapShape.focusGap.toPx() + width / 2f
            drawRoundRect(focus, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), CornerRadius(drawn.skirtRadius.x + out), style = Stroke(width))
        }
    }
}

/** The room an image of a cap leaves on each side of it, in dp: the skirt's shadow and the dark ring are drawn there. */
private const val StillRoomDp = 3

/** One cap's drawing, made for its size: what it draws with, its primitives, and its two steady looks as images. */
private class CapLook(private val tone: KeyCapTone, private val unit: Float, seed: Int, val size: Size, private val density: Density, private val layoutDirection: LayoutDirection) {
    private val dp = density.density
    val skirtRadius = CornerRadius(KeyCapShape.skirtRadius.value * unit)
    private val faceRadius = CornerRadius(KeyCapShape.faceRadius.value * unit)
    private val skirt = Brush.verticalGradient(listOf(tone.skirtTop, tone.skirtBottom), 0f, size.height)
    private val ring = 0.5f * dp
    private val restShadow = shadowPaint(1.5f * dp, 0.75f)
    private val downShadow = shadowPaint(0.5f * dp, 0.75f)
    private val line = Math.round(dp).coerceAtLeast(1).toFloat()
    private val facePath = Path()
    private val cut = Path()
    private val grain = KeyCapGrain.brush(dp)
    private val span = Math.round(KeyCapGrain.span(dp))
    private val grainX = Math.floorMod(seed, span).toFloat()
    private val grainY = Math.floorMod(seed / span, span).toFloat()
    // What a cap that stays as it is draws with, at rest, armed and held: only a face on its way builds its own.
    private val restFace = keyCapFace(size, 0f, unit).let { Brush.verticalGradient(listOf(tone.faceTop, tone.faceBottom), it.top, it.bottom) }
    private val downRect = keyCapFace(size, 1f, unit)
    private val downFace = Brush.verticalGradient(listOf(tone.faceTop, tone.faceBottom), downRect.top, downRect.bottom)
    private val heldFace = SolidColor(tone.faceBottom)
    private val rimShadow = InsetTopShadow(downRect, 0.35f, dp)

    /** The room on each side of a cap that an image of it leaves, in px. */
    val stillPad = ceil(StillRoomDp * dp).toInt()

    /** [block] drawn where the face is not also [other]: the line the face shows along one edge. */
    private fun DrawScope.outside(other: Rect, block: DrawScope.() -> Unit) {
        cut.rewind()
        cut.addRoundRect(RoundRect(other, faceRadius))
        clipPath(cut, ClipOp.Difference, block)
    }

    /** The cap with its face at [depth] and its top colour [darken] of the way to its bottom one, drawn from its primitives. */
    fun DrawScope.primitives(depth: Float, darken: Float) {
        val sunk = depth.coerceIn(0f, 1f)
        // The skirt's shadow on the strip and the dark ring around it, then the skirt.
        drawIntoCanvas {
            val under = lerp(1f, 0.5f, sunk) * dp
            it.nativeCanvas.drawRoundRect(0f, under, size.width, size.height + under, skirtRadius.x, skirtRadius.y, if (sunk < 0.5f) restShadow else downShadow)
        }
        drawRoundRect(Color.Black.copy(alpha = 0.6f), Offset(-ring, -ring), Size(size.width + 2 * ring, size.height + 2 * ring), CornerRadius(skirtRadius.x + ring))
        drawRoundRect(skirt, cornerRadius = skirtRadius)

        val face = keyCapFace(size, depth, unit)
        val fill = when {
            darken == 1f -> heldFace
            darken == 0f && depth == 0f -> restFace
            darken == 0f && depth == 1f -> downFace
            else -> Brush.verticalGradient(listOf(lerp(tone.faceTop, tone.faceBottom, darken), tone.faceBottom), face.top, face.bottom)
        }
        drawRoundRect(fill, face.topLeft, face.size, faceRadius)
        facePath.rewind()
        facePath.addRoundRect(RoundRect(face, faceRadius))
        clipPath(facePath) {
            // At rest a light along the top; held or armed, the shadow of the skirt's rim in its place.
            val light = tone.topLight * (1f - sunk)
            if (light > 0f) outside(face.translate(0f, line)) { drawRect(Color.White.copy(alpha = light), face.topLeft, face.size) }
            outside(face.translate(0f, -line)) { drawRect(Color.Black.copy(alpha = lerp(0.18f, 0.12f, sunk)), face.topLeft, face.size) }
            if (depth == 1f) rimShadow.draw(this) else if (sunk > 0f) InsetTopShadow(face, 0.35f, dp).draw(this, sunk)
            // The canvas moves, and the tile with it: each key shows its own patch.
            translate(-grainX, -grainY) {
                drawRect(grain, Offset(face.left + grainX, face.top + grainY), face.size, alpha = KeyCapGrain.Strength, blendMode = BlendMode.Overlay)
            }
        }
    }

    /**
     * The cap with its face at [depth] and its top colour [darken] of the way to its bottom one, drawn once
     * into an image that leaves [stillPad] on each side: the image's (0, 0) is the cap's (-stillPad, -stillPad).
     */
    fun still(depth: Float, darken: Float): ImageBitmap {
        val image = ImageBitmap(ceil(size.width).toInt() + 2 * stillPad, ceil(size.height).toInt() + 2 * stillPad)
        val canvas = Canvas(image)
        canvas.translate(stillPad.toFloat(), stillPad.toFloat())
        CanvasDrawScope().draw(density, layoutDirection, canvas, size) { primitives(depth, darken) }
        return image
    }
}

/**
 * Draws the strip the keys stand on, rounded by [radius]: its fill, the shadow inside its top and
 * a hairline around it (Caps board).
 */
internal fun Modifier.keyStripBody(radius: Dp): Modifier = drawWithCache {
    val corner = CornerRadius(radius.toPx())
    val edge = Math.round(density).coerceAtLeast(1).toFloat()
    val shape = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), corner)) }
    val shadow = InsetTopShadow(Rect(Offset.Zero, size), 0.6f, density)
    onDrawBehind {
        drawRoundRect(KeyCapColors.strip, cornerRadius = corner)
        clipPath(shape) { shadow.draw(this) }
        drawRoundRect(KeyCapColors.stripEdge, Offset(edge / 2f, edge / 2f), Size(size.width - edge, size.height - edge),
            CornerRadius((corner.x - edge / 2f).coerceAtLeast(0f)), style = Stroke(edge))
    }
}
