package io.github.yhzion.velo.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.geometry.Offset
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.theme.Feel

/*
 * The tab overview's motion, as pure functions. One number, progress, runs from 0 (the
 * workspace: the selected tab fills the pane area) to 1 (the overview: the tabs stand in a
 * row of cards). Every tab is one container that is moved and scaled as a whole; what the
 * fingers, the rail button and the palette change is only the progress.
 */

/** Another session's row drops in from this share of the pane area's height above its place (#229). */
private const val DROP_SHARE = 0.25f

/** The cards keep at least this share of the pane area's height when the session strip takes its room. */
private const val MIN_SCALE_WITH_STRIP = 0.4f

/**
 * The room the session strip takes above the row: [room], where the cards and their names keep
 * enough of a pane area [height] px high; none in a low one (the keyboard up, a split screen).
 */
fun stripRoomFor(height: Float, labelRoom: Float, room: Float): Float =
    if (height > 0f && (height - labelRoom - room) / height >= MIN_SCALE_WITH_STRIP) room else 0f

/**
 * Whether the overview draws the session strip: where the cards keep [stripRoom] for it ([stripRoomFor]), and not in
 * a pane move's overview ([forMove], #217). A pane moves only within its session, so no chip may show another
 * session's tabs then, and the move's capsule with its Cancel button stands where the strip would.
 */
fun showsStrip(stripRoom: Float, forMove: Boolean): Boolean = stripRoom > 0f && !forMove

/**
 * Whether a point [y] px down the pane area lies in the strip's room over the grid ([Stage.stripRoom]). Grid cards scrolled up
 * pass under it, hidden by the strip or, in a pane move's overview, by the room's backdrop: no place of a pane move is there.
 * The row's cards stand below that room.
 */
fun inStripRoom(y: Float, stage: Stage): Boolean = stage.grid != null && y < stage.stripRoom

/**
 * Whether the overview is a pane move's after a step ([OverviewState.forMove]), when it [was] before. One that starts
 * [opening] is a move's only while a pane is [moving]: opened again while it closes after a move, it is the plain
 * overview at once. Else it stays what it was until it has closed ([progress] 0) with no move under way: the first
 * frame of a move's opening is at 0 too, and the closing after a move keeps it to the end.
 */
fun movesOverview(was: Boolean, moving: Boolean, progress: Float, opening: Boolean): Boolean = when {
    opening -> moving
    progress == 0f && !moving -> false
    else -> was
}

/**
 * Whether the row shows another session than before: the session it was [arranged] for last is not
 * [session] (chosen elsewhere), or the strip asked for a switch from a session [askedFrom] that is
 * not [session] (back to the first one through a session without tabs, which the row never saw).
 */
fun switchedSession(arranged: String?, askedFrom: String?, session: String?): Boolean =
    (arranged != null && session != arranged) || (askedFrom != null && session != askedFrom)

/**
 * Whether the overview closes once a card has flown away. Only after the last tab ([allAway]), as a
 * phone's recents do after the last app (#216), and only without the session strip: with the [strip]
 * there are other sessions, New Session and the empty session's New Tab to go on to (#247).
 */
fun closesAfterFlight(allAway: Boolean, strip: Boolean): Boolean = allAway && !strip

/**
 * Whether the row the open overview waits for has come, so that it drops in: it has tabs, and it
 * is the [awaited] session's. That is any session after a switch on one remote (null), and only
 * the chosen one after a switch of remote, whose old session may show first (#236).
 */
fun rowArrived(awaited: String?, session: String?, row: List<String>): Boolean =
    row.isNotEmpty() && (awaited == null || session == awaited)

/** How far up a row is drawn that has [drop] of its way in still to go (1 just shown, 0 in place), in px. */
fun dropOffset(drop: Float, stage: Stage): Float = -drop * stage.height * DROP_SHARE

/** The pane area and the measures of the row of cards, in px. */
data class Stage(
    val width: Float,
    val height: Float,
    /** Between two cards in the overview. */
    val cardGap: Float,
    /** Between two tabs in the workspace: it keeps a neighbour off the pane area. */
    val pageGap: Float,
    /** Under a card, for the tab's name. */
    val labelRoom: Float,
    /** Above the row in the overview, for the session strip (#229); the workspace has none. */
    val stripRoom: Float = 0f,
    /** From the pane area's bottom up to the top of the Undo note's touch area: the row's cards end above it. */
    val noteRoom: Float = 0f,
    /** How much of a neighbouring card shows at each side of the selected one in the overview. */
    val peek: Float = 0f,
    /** Between the session strip and the top of a card that fills the height. */
    val rowPad: Float = 0f,
    /** The grid layout's measures; null is the row of cards. */
    val grid: GridSpec? = null,
    /** The drum of the rail's window wheel (#304); null is the row or the grid. It wins over [grid]. */
    val drum: DrumSpec? = null,
    /**
     * The sessions whose cards stand in the row beside the shown session's (#508); null is the shown session's row alone,
     * as before. The grid and the drum do not read it.
     */
    val row: RowGroups? = null,
) {
    /**
     * What the overview derives from the stage, made once with it (#362): the stage changes only when the pane area is
     * laid out again, and a frame used to ask for these again for every card. Not a parameter of the constructor, so an
     * equal stage is still one; a copy measures itself anew.
     */
    val measures: StageMeasures = StageMeasures(width, height, cardGap, labelRoom, stripRoom, noteRoom, peek, rowPad, grid)
}

/**
 * The drum the rail's window wheel turns (#304): the tabs' cards stand up and down on it, the one in front largest, the
 * others turned away, pressed and dimmed, each with its name on the side away from the rail: to its left, or to its
 * right while the rail is on the left ([railOnLeft]), so that the thumb on the rail covers no name. [scale] of the pane
 * area for a card, [tilt] degrees between two cards; in px [radius] of the drum and [eye] the distance from the front
 * card to the eye (a card farther back is drawn smaller), [shift] of the cards toward the rail so that they and their
 * names stand centred, and the names' [labelWidth] and [labelGap] from their card. A left rail's drum is the right
 * rail's mirrored about the pane area's middle.
 */
data class DrumSpec(
    val scale: Float, val tilt: Float, val radius: Float, val eye: Float, val shift: Float, val labelWidth: Float, val labelGap: Float,
    val railOnLeft: Boolean = false,
)

/** A drum card's share of the pane area's height. derived: the mockup the owner chose (v2), a third of the height. */
private const val DRUM_SCALE = 1f / 3.15f

/** Degrees between two cards on the drum. derived: the mockup (v2). */
private const val DRUM_TILT = 22f

/** The drum's radius, as a share of a card's height over the sine of [DRUM_TILT]. derived: the mockup (v2). */
private const val DRUM_SPACING = 0.8f

/**
 * Between two cards on the drum, as a share of a card's height. Cards never overlap: a pane's surface stacks by its own
 * order, not by the card's, so an overlapped card would show through the one in front.
 */
private const val DRUM_GAP = 0.06f

/** Steps per card of the sum that stands the cards back to back ([drumMiddle]). */
private const val DRUM_STEPS = 12

/** How much larger the card in front is drawn. derived: the mockup (v2). */
private const val DRUM_FRONT = 0.2f

/** A card turned this far from the front is out of sight: farther, its lean would draw it larger than the front card. */
private const val DRUM_HIDDEN = 58f

/** Over this many degrees before [DRUM_HIDDEN] a card fades out. */
private const val DRUM_FADE = 12f

/**
 * The drum for a pane area of [width] by [height] px. Its names are [labelMax] wide at most and [labelMin] at least,
 * [labelGap] from their cards, and leave [margin] at the pane area's sides; [eye] is the eye's distance from the front.
 * [railOnLeft]: the rail is at the left edge, and the drum is mirrored ([DrumSpec.railOnLeft]).
 */
fun drumSpec(
    width: Float, height: Float, labelMin: Float, labelMax: Float, labelGap: Float, margin: Float, eye: Float, railOnLeft: Boolean = false,
): DrumSpec {
    val cardHeight = height * DRUM_SCALE
    val radius = DRUM_SPACING * cardHeight / kotlin.math.sin(Math.toRadians(DRUM_TILT.toDouble())).toFloat()
    val label = (width - width * DRUM_SCALE * (1f + DRUM_FRONT) - labelGap - margin).coerceIn(labelMin, maxOf(labelMin, labelMax))
    return DrumSpec(DRUM_SCALE, DRUM_TILT, radius, eye, (label + labelGap) / 2, label, labelGap, railOnLeft)
}

/** How far the tab at [index] stands from the drum's front, in cards (later tabs below): [scroll] turns the drum. */
fun drumOffset(index: Int, selected: Int, scroll: Float): Float = index - selected - scroll

/**
 * A card [u] cards from the drum's front: the share of its height it keeps, turned away ([TabTransform.squash]), as the
 * cosine of its lean. Its own function, so that a step of [drumMiddle] leans once and allocates nothing (#361).
 */
private fun drumLean(u: Float, drum: DrumSpec): Float = kotlin.math.cos(Math.toRadians((u * drum.tilt).toDouble())).toFloat()

/**
 * A card [u] cards from the drum's front, leaning by [lean] ([drumLean]): its scale of the pane area, larger in front and
 * smaller farther back on the drum, as the eye sees it.
 */
private fun drumScale(u: Float, lean: Float, drum: DrumSpec): Float {
    val depth = drum.eye / (drum.eye - drum.radius * (lean - 1f))
    val near = (1f - kotlin.math.abs(u)).coerceAtLeast(0f)
    return drum.scale * (1f + DRUM_FRONT * near) * depth
}

/**
 * How far below the pane area's middle the middle of a card [d] cards from the drum's front stands, in pane-area
 * heights: the cards between stand back to back, each as tall as it is drawn there, with [DRUM_GAP] between two.
 * A drum seen from the side would bring its far cards closer than they are tall; this never does.
 */
internal fun drumMiddle(d: Float, drum: DrumSpec): Float {
    val far = kotlin.math.abs(d)
    if (far == 0f) return 0f
    val steps = kotlin.math.ceil(far * DRUM_STEPS).toInt()
    var sum = 0f
    for (k in 0 until steps) {
        val u = far * (k + 0.5f) / steps
        val lean = drumLean(u, drum)
        sum += drumScale(u, lean, drum) * lean
    }
    return kotlin.math.sign(d) * (sum * far / steps + DRUM_GAP * drum.scale * far)
}

/**
 * The tab at [index] on the drum. At progress 0 it is a full-size page of a column centred on [selected], as the row's
 * pages stand side by side; at 1 a card on the drum, [scroll] cards turned; between them the linear blend of the two.
 * Neither end overlaps two cards, and the blend of their edges is linear, so no two cards overlap on the way either.
 */
private fun drumTransform(index: Int, selected: Int, progress: Float, scroll: Float, stage: Stage, drum: DrumSpec): TabTransform {
    val d = drumOffset(index, selected, scroll)
    val angle = d * drum.tilt
    val lean = drumLean(d, drum)
    val scale = drumScale(d, lean, drum)
    // Toward the rail: the names stand on the other side.
    val middleX = stage.width / 2 + if (drum.railOnLeft) -drum.shift else drum.shift
    val middleY = stage.height / 2 + stage.height * drumMiddle(d, drum)
    // A card turned away out of sight stands at 0 exactly: a negative base would make Math.pow NaN, and NaN times
    // the zero fade is NaN still — Compose would draw the card, and its name with it.
    val shown = if (kotlin.math.abs(angle) >= DRUM_HIDDEN || lean <= 0f) 0f
    else Math.pow(lean.toDouble(), 2.2).toFloat() * ((DRUM_HIDDEN - kotlin.math.abs(angle)) / DRUM_FADE).coerceIn(0f, 1f)
    val squash = blend(1f, lean, progress)
    val cardScale = blend(1f, scale, progress)
    return TabTransform(
        scale = cardScale,
        dx = blend(0f, middleX - stage.width * scale / 2, progress),
        // The page's top at 0, the pressed card's at 1: the middle moves on a straight line.
        dy = blend((index - selected) * (stage.height + stage.pageGap) + stage.height / 2, middleY, progress) -
            stage.height * cardScale * squash / 2,
        squash = squash,
        alpha = blend(1f, shown, progress),
    )
}

/** Slots of [DrumTransforms]: a power of two, so that a place finds its slot by its low bits. */
private const val SLOTS = 64

/**
 * The drum's transforms ([tabTransform] on a stage with a [DrumSpec]), each made once for the numbers it was asked at.
 * The transform is a pure function of its arguments, so the same numbers give the same transform whenever they are asked:
 * a card's layer, its drawing and its name run in different passes of a frame, and each asked for its card again (#361),
 * a sum of cosines for a card far from the front. The first to ask makes it and the others take what was made. Nothing is
 * kept for a frame: other numbers are made anew, so a card never takes an earlier frame's or another card's place.
 * Plain fields, on the main thread.
 */
internal class DrumTransforms(private val stage: Stage, private val drum: DrumSpec) {
    /**
     * What each slot was asked: the place, the numbers (as bits), and what was made for them. No place is
     * [Int.MIN_VALUE]: the drum's places run below 0 too, the cards of the sessions before the shown one (#510).
     */
    private val askedIndex = IntArray(SLOTS) { Int.MIN_VALUE }
    private val askedAnchor = IntArray(SLOTS)
    private val askedProgress = IntArray(SLOTS)
    private val askedScroll = IntArray(SLOTS)
    private val made = arrayOfNulls<TabTransform>(SLOTS)

    /** The tab at [index] on the drum at [progress], turned by [scroll] cards, the row built around [selected]: [tabTransform]'s. */
    fun at(index: Int, selected: Int, progress: Float, scroll: Float): TabTransform {
        val slot = index and (SLOTS - 1)
        if (askedIndex[slot] == index && askedAnchor[slot] == selected && askedProgress[slot] == progress.toRawBits() && askedScroll[slot] == scroll.toRawBits())
            return made[slot]!!
        return drumTransform(index, selected, progress, scroll, stage, drum).also {
            askedIndex[slot] = index
            askedAnchor[slot] = selected
            askedProgress[slot] = progress.toRawBits()
            askedScroll[slot] = scroll.toRawBits()
            made[slot] = it
        }
    }

    /** Where that card is drawn, as [cardBox] gives it. */
    fun box(index: Int, selected: Int, progress: Float, scroll: Float): CardBox = at(index, selected, progress, scroll).boxIn(stage)
}

/**
 * Where a drum card's name stands, beside the card's [box] on the side away from the rail: its right edge
 * [DrumSpec.labelGap] left of the card, or with the rail on the left ([DrumSpec.railOnLeft]) its left edge that far
 * right of it; its middle level with the card's. The left edge and the middle, in px.
 */
fun drumLabelAt(box: CardBox, drum: DrumSpec): Offset =
    Offset(if (drum.railOnLeft) box.right + drum.labelGap else box.left - drum.labelGap - drum.labelWidth, (box.top + box.bottom) / 2)

/** How much of a drum card's name shows, [d] cards from the front ([drumOffset]): the front's in full, fading back. */
fun drumLabelAlpha(d: Float): Float = (1.25f - kotlin.math.abs(d) * 0.32f).coerceIn(0f, 1f)

/**
 * The row of every tab of every session (#508), around the shown session's own places. The shown session's tabs and its
 * new-tab card are the places 0 until [own], as they are without this. The cards of the sessions before it in the order
 * stand at the places below 0, [before] cards for each session, the nearest session last; those of the sessions after
 * it from [own] on, [after] cards for each, the nearest first. Two cards of one session stand [Stage.cardGap] apart;
 * the last card of a session and the first of the next, [gap] px.
 */
data class RowGroups(val before: List<Int>, val own: Int, val after: List<Int>, val gap: Float) {
    /** No session without a card, and a shown session with its new-tab card at least. */
    init {
        require(own >= 1) { "own must be at least 1: $own" }
        require(before.all { it >= 1 } && after.all { it >= 1 }) { "a session has a card at least: $before, $after" }
    }

    /** The first and the last place of the row. */
    val first: Int = -before.sum()
    val last: Int = own - 1 + after.sum()

    /**
     * How many sessions the place [index] is from the shown one: 0 for its own places, 1 for the next session's cards,
     * -1 for those of the session before. A place past an end counts as its end's.
     */
    fun session(index: Int): Int {
        if (index >= own) {
            var end = own
            for ((k, size) in after.withIndex()) {
                end += size
                if (index < end) return k + 1
            }
            return after.size
        }
        if (index < 0) {
            var start = 0
            for (k in before.indices.reversed()) {
                start -= before[k]
                if (index >= start) return -(before.size - k)
            }
            return -before.size
        }
        return 0
    }
}

/**
 * The measures of the overview's grid, in px: [columns] of cards, [pad] at each side, [gap] between two columns and between
 * two rows (a row's name included in the row), [top] between the session strip and the first row, and [places] cards of the
 * shown session (its tabs and its new-tab card), at the places 0 until [places].
 *
 * The grid of every tab (#509): the cards of the sessions before the shown one in the order stand at the places below 0,
 * [before] cards for each session, the nearest session last; those of the sessions after it from [places] on, [after]
 * cards for each, the nearest first (the row's places, [RowGroups]). Each session then starts a new line of cards under a
 * header [header] px high that names it. A grid of the shown session alone has no header, and is laid out as before.
 */
data class GridSpec(
    val columns: Int, val pad: Float, val gap: Float, val top: Float, val places: Int,
    val header: Float = 0f, val before: List<Int> = emptyList(), val after: List<Int> = emptyList(),
) {
    /** A grid has a column at least, no negative number of places, and no session without a card. */
    init {
        require(columns >= 1) { "columns must be at least 1: $columns" }
        require(places >= 0) { "places must not be negative: $places" }
        require(before.all { it >= 1 } && after.all { it >= 1 }) { "a session has a card at least: $before, $after" }
    }

    /** Whether other sessions' cards stand in the grid, each session under its header. */
    val headed: Boolean get() = before.isNotEmpty() || after.isNotEmpty()

    /** The first and the last place of the grid. */
    val first: Int get() = -before.sum()
    val last: Int get() = places - 1 + after.sum()
}

/**
 * A line of the grid, from its top: a session's header, or a line of its cards. [session] counts the grid's sessions from
 * its first ([GridMeasures.sessions]); the shown session's is [GridSpec.before]'s size.
 */
data class GridLine(val session: Int, val header: Boolean)

/** The smallest size, in dp, the grid lets the terminal's text have on a card. */
const val MIN_CARD_TEXT = 5.5f

/**
 * How many columns of cards the grid has in a pane area [width] px wide, for a terminal [fontSize] (sp): as many as keep the
 * text on a card at [MIN_CARD_TEXT] or more, from one to four. A card is the pane area scaled, so its text is the font
 * scaled by the same share.
 */
fun gridColumns(width: Float, fontSize: Float, pad: Float, gap: Float): Int {
    val smallest = width * MIN_CARD_TEXT / fontSize
    return ((width - 2 * pad + gap) / (smallest + gap)).toInt().coerceIn(1, 4)
}

/**
 * A tab container's scale and the place of its top left corner in the pane area. On the drum (#304) a card is also
 * pressed to [squash] of its height, as a card turned away on a drum looks, and shows [alpha] of its light: the rest is
 * covered in black. A pane's surface turns with no layer and fades with none, so the drum leans and dims no other way.
 */
data class TabTransform(val scale: Float, val dx: Float, val dy: Float, val squash: Float = 1f, val alpha: Float = 1f)

/** Where a tab is drawn in the pane area. */
data class CardBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** A card's share of the pane area's size, when the name under it leaves that much room. */
private const val CARD_SCALE = 0.55f

/** Three fingers open the overview over this share of the pane area's height. */
private const val SWIPE_TRAVEL = 0.45f

/** A pinch opens the overview over this share of the finger span the smallest text has. */
private const val PINCH_TRAVEL = 0.35f

/** Two fingers on the overview close it when they end this much further apart than they began. */
private const val SPREAD_TRAVEL = 0.6f

/** Progress per second from which a release settles by its direction. */
const val FLING_PER_SECOND = 1.2f

/** Tabs on each side of the one in view that keep their surfaces. */
private const val NEIGHBOURS = 2

/** A released row goes on for this long at the speed it had, then rests on the nearest card. */
private const val ROW_THROW_SECONDS = 0.15f

/** A released grid goes on for this long at the speed it had, then stops: it scrolls freely, with no card to rest on. */
private const val GRID_THROW_SECONDS = 0.25f

/**
 * Two grid scrolls no more than this many px apart are the same; a grid card whose middle is no more than this many px from
 * the pane area's middle is in the middle ([nearerSide]).
 */
private const val GRID_TIE = 0.5f

/** A thrown grid this many px from where it stops is there ([throwSpring]). */
private const val GRID_REST = 0.5f

/** What counts as the speed at release, and how long fingers may rest before it is none. */
private const val SPEED_WINDOW_MS = 100L

private fun blend(from: Float, to: Float, progress: Float) = from + (to - from) * progress

/**
 * The measures of the row of cards that a [Stage] fixes, in shares of the pane area and in px: [todaysScale] the card's
 * scale as it has been ([CARD_SCALE], less where the strip and the name leave less height); [heightFill] the scale at which
 * a card fills the height the strip and the Undo note leave; [widthFill] the scale at which both neighbours still show
 * [Stage.peek] at the sides; [heightLimits] whether the row's own height is what limits the cards that fill it, not the
 * width; [cardScale] a card's scale in the overview: as large as the pane area allows, never smaller than the card has
 * been; [pitch] from one card's left edge to the next one's. A grid's measures are [grid], made for its [GridSpec].
 */
class StageMeasures(
    width: Float, height: Float, cardGap: Float, labelRoom: Float, stripRoom: Float, noteRoom: Float, peek: Float, rowPad: Float,
    grid: GridSpec?,
) {
    val todaysScale = minOf(CARD_SCALE, (height - labelRoom - stripRoom) / height)
    val heightFill = (height - stripRoom - rowPad - noteRoom) / height
    val widthFill = (width - 2 * (cardGap + peek)) / width
    val heightLimits = heightFill <= widthFill
    val cardScale = maxOf(todaysScale, minOf(heightFill, widthFill)).coerceAtLeast(0.1f)
    val pitch = width * cardScale + cardGap

    /** Where the grid centres a card vertically: the middle of what the strip above and the note below leave. */
    val gridMiddle = stripRoom + (height - stripRoom - noteRoom) / 2

    val grid: GridMeasures? = grid?.let { GridMeasures(it, cardScale, width, height, labelRoom, stripRoom, noteRoom) }
}

/**
 * The measures of the overview's grid for a [Stage] and its [GridSpec]: [cell] the width of one column in px (what the
 * sides' padding and the gaps leave, shared by the columns); [scale] a grid card's, filling its column and never larger
 * than the row's card; [cardHeight] a card's height in px; [rowStep] from one grid row's top to the next one's (a card,
 * its name and the gap); [maxTop] how far the grid can scroll from its first rows: the content, to the Undo note's room
 * under it, less the pane area.
 */
class GridMeasures(
    private val grid: GridSpec, cardScale: Float, width: Float, height: Float, labelRoom: Float, stripRoom: Float, noteRoom: Float,
) {
    val cell = (width - 2 * grid.pad - grid.gap * (grid.columns - 1)) / grid.columns
    val scale = minOf(cell / width, cardScale).coerceAtLeast(0.1f)
    val cardHeight = height * scale
    val rowStep = cardHeight + labelRoom + grid.gap

    /** The grid's sessions, from its first: the cards of each ([GridSpec.before], the shown session's, [GridSpec.after]). */
    private val sizes: IntArray = (grid.before + grid.places + grid.after).toIntArray()

    /** How many sessions the grid has: the shown session alone, or every session of the order (#509). */
    val sessions: Int get() = sizes.size

    /** The place of each session's first card: the shown session's is 0. */
    private val starts = IntArray(sizes.size).also {
        var start = grid.first
        for (k in sizes.indices) {
            it[k] = start
            start += sizes[k]
        }
    }

    /** Above each session's first line of cards: its header, in a grid with headers ([GridSpec.headed]); none in one without. */
    private val headerRoom = if (grid.headed) grid.header else 0f

    /** How many lines of cards [size] cards take: a line at least, as a grid of no place has always kept for itself. */
    private fun linesOf(size: Int) = ((size + grid.columns - 1) / grid.columns).coerceAtLeast(1)

    /** Where each session's header is, or its first line of cards in a grid without headers, below the grid's first. */
    private val sessionTops = FloatArray(sizes.size).also {
        var top = 0f
        for (k in sizes.indices) {
            it[k] = top
            top += headerRoom + linesOf(sizes[k]) * rowStep
        }
    }

    /** The session of the place [index]: a place before the first is the first session's, one past the last the last's. */
    fun sessionOf(index: Int): Int {
        var k = 0
        while (k + 1 < starts.size && index >= starts[k + 1]) k++
        return k
    }

    /** The place of the session [session]'s first card. */
    fun sessionStart(session: Int): Int = starts[session]

    /** How many cards stand before the place [index] in its session ([sessionOf]); none for a place before the first. */
    private fun inSession(index: Int, session: Int) = (index - starts[session]).coerceAtLeast(0)

    /** The column of the place [index]. */
    fun columnOf(index: Int): Int = inSession(index, sessionOf(index)) % grid.columns

    /**
     * Where the card of the place [index] has its top at scroll 0 with no home, from the pane area's top: its session's
     * header, then its line of cards. In a grid of the shown session alone, the line of its place as before.
     */
    fun placeTop(index: Int, stripRoom: Float): Float {
        val k = sessionOf(index)
        return stripRoom + grid.top + sessionTops[k] + headerRoom + inSession(index, k) / grid.columns * rowStep
    }

    /** Where the header of the session [session] has its top at scroll 0 with no home, from the pane area's top. */
    fun headerTop(session: Int, stripRoom: Float): Float = stripRoom + grid.top + sessionTops[session]

    /** The first place of each line of cards, from the grid's top: where a screen reader's step goes ([readerStep]). */
    val lineStarts: List<Int> = sizes.indices.flatMap { k -> (starts[k] until starts[k] + sizes[k] step grid.columns).toList() }

    /** The grid's lines from its top: each session's header where the grid has them, then its lines of cards. */
    val lines: List<GridLine> = buildList {
        for (k in sizes.indices) {
            if (grid.headed) add(GridLine(k, header = true))
            repeat(linesOf(sizes[k])) { add(GridLine(k, header = false)) }
        }
    }

    /** Where each of [lines] has its top, below the grid's first line. */
    private val lineTops = FloatArray(lines.size).also {
        var at = 0
        for (k in sizes.indices) {
            if (grid.headed) it[at++] = sessionTops[k]
            repeat(linesOf(sizes[k])) { line -> it[at++] = sessionTops[k] + headerRoom + line * rowStep }
        }
    }

    /**
     * How many of [lines] have their top at or above the line [at] px below the grid's first line's top (where it stands
     * when nothing is scrolled). Each line counts once, as it passes it.
     */
    fun linesAbove(at: Float): Int {
        var count = 0
        while (count < lineTops.size && lineTops[count] <= at) count++
        return count
    }

    val maxTop: Float

    init {
        val last = sizes.lastIndex
        val bottomLine = stripRoom + grid.top + sessionTops[last] + headerRoom + (linesOf(sizes[last]) - 1) * rowStep
        val contentBottom = bottomLine + cardHeight + labelRoom + noteRoom
        maxTop = maxOf(0f, contentBottom - height)
    }
}

/**
 * The scroll that puts place [index]'s card in the middle of what the strip above and the note below leave, as far as the
 * content allows: from the first rows (0) to the last ([gridMaxTop]). A card taller than that room has its top where the
 * first row's is, under the strip, instead: centred, its top would be hidden by the strip (the Velvet in landscape).
 */
private fun gridHome(index: Int, stage: Stage, grid: GridSpec): Float {
    val cells = stage.measures.grid!!
    val rowTop = cells.placeTop(index, stage.stripRoom)
    val home = if (cells.cardHeight > stage.height - stage.stripRoom - stage.noteRoom) rowTop - stage.stripRoom - grid.top
    else rowTop + cells.cardHeight / 2 - stage.measures.gridMiddle
    return home.coerceIn(0f, cells.maxTop)
}

/** From one tab's left edge to the next one's, at [progress]. */
private fun step(progress: Float, stage: Stage) = blend(stage.width + stage.pageGap, stage.measures.pitch, progress)

/**
 * How far the left edge of the card at place [index] is from that of the card at place [from] in the open row, in px:
 * a pitch for each card, and what a session gap is wider than a card gap for each session between them ([RowGroups]).
 */
internal fun rowOffset(index: Int, from: Int, stage: Stage): Float {
    val cards = (index - from) * stage.measures.pitch
    val groups = stage.row ?: return cards
    return cards + (groups.session(index) - groups.session(from)) * (groups.gap - stage.cardGap)
}

/** The first and the last place of a row of [count] places of the shown session: with the other sessions' where it has them ([Stage.row]). */
internal fun rowRange(count: Int, stage: Stage): IntRange = stage.row?.let { it.first..it.last } ?: (0..(count - 1).coerceAtLeast(0))

/**
 * How far along the row the place [index] is from [selected] at [progress], in px: a page for each place in the
 * workspace, the cards' places in the open row ([rowOffset]), the linear blend of the two between them.
 */
private fun rowReach(index: Int, selected: Int, progress: Float, stage: Stage): Float =
    blend((index - selected) * (stage.width + stage.pageGap), rowOffset(index, selected, stage), progress)

/**
 * The place of the row whose card is nearest the pane area's middle at [progress] and [scroll], among the row's places
 * ([rowRange] of [count]): the front card (#508). A row of one session finds it as [centredTab] does.
 */
fun frontPlace(count: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): Int {
    if (stage.row == null || stage.grid != null || stage.drum != null) return centredTab(count, selected, progress, scroll, stage)
    val at = progress * scroll
    return rowRange(count, stage).minByOrNull { kotlin.math.abs(rowReach(it, selected, progress, stage) - at) } ?: 0
}

/**
 * The tab at [index] when the tab at [selected] is the one of the workspace. At progress 0
 * it is a full-size page of a row centred on [selected]; at 1 a card of a row that [scroll]
 * has moved to the left; between them the linear blend of the two.
 */
fun tabTransform(index: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): TabTransform {
    stage.drum?.let { return drumTransform(index, selected, progress, scroll, stage, it) }
    val grid = stage.grid
    if (grid != null) return gridTransform(index, selected, progress, scroll, stage, grid)
    val scale = stage.measures.cardScale
    val offset = (index - selected).toFloat()
    val cardLeft = stage.width * (1 - scale) / 2 + rowOffset(index, selected, stage) - scroll
    val cardTop = when {
        // As it has been: in the middle of what the session strip above and the names below leave.
        stage.measures.todaysScale >= minOf(stage.measures.heightFill, stage.measures.widthFill) ->
            stage.stripRoom + (stage.height * (1 - scale) - stage.labelRoom - stage.stripRoom) / 2
        // A card that fills the height starts just under the strip.
        stage.measures.heightLimits -> stage.stripRoom + stage.rowPad
        // A card the width limits is centred between the strip and the note.
        else -> stage.stripRoom + (stage.height - stage.noteRoom - stage.stripRoom - stage.height * scale) / 2
    }
    return TabTransform(
        scale = blend(1f, scale, progress),
        dx = blend(offset * (stage.width + stage.pageGap), cardLeft, progress),
        dy = blend(0f, cardTop, progress),
    )
}

/**
 * The tab at [index] in the grid: a full-size page at progress 0 as in the row, at 1 a card in its place's column and row.
 * [scroll] is the grid's position relative to the one that centres [selected] ([gridHome]); it moves the cards up.
 */
private fun gridTransform(index: Int, selected: Int, progress: Float, scroll: Float, stage: Stage, grid: GridSpec): TabTransform {
    val cells = stage.measures.grid!!
    val scale = cells.scale
    val cell = cells.cell
    // A column wider than its card centres the card.
    val cardLeft = grid.pad + cells.columnOf(index) * (cell + grid.gap) + (cell - stage.width * scale) / 2
    val cardTop = cells.placeTop(index, stage.stripRoom) - gridHome(selected, stage, grid) - scroll
    return TabTransform(
        scale = blend(1f, scale, progress),
        dx = blend((index - selected) * (stage.width + stage.pageGap), cardLeft, progress),
        dy = blend(0f, cardTop, progress),
    )
}

fun cardBox(index: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): CardBox = tabTransform(index, selected, progress, scroll, stage).boxIn(stage)

/**
 * Where the header of the grid's session [session] ([GridMeasures.sessions]) has its top, in the grid built around
 * [selected] at [progress] and [scroll] (#509): a header's height above the session's first card, with which it comes
 * and goes as the grid opens and closes. Null where the grid has no headers ([GridSpec.headed]), or there is no grid.
 */
fun gridHeaderTop(session: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): Float? {
    val grid = stage.grid?.takeIf { it.headed && stage.drum == null } ?: return null
    return cardBox(stage.measures.grid!!.sessionStart(session), selected, progress, scroll, stage).top - grid.header
}

/**
 * How many of the open grid's lines ([GridMeasures.lines]) have passed up over the session strip's bottom edge, in the grid
 * built around [selected] and scrolled by [scroll] (#509): a line counts once its top is at or above that edge. A line
 * that passes the edge, either way, is the grid's feel, as a card that comes in front is the row's. None without a grid.
 */
fun gridLinesPast(selected: Int, scroll: Float, stage: Stage): Int {
    val grid = stage.grid ?: return 0
    // A line's top stands its own way below the first line's, which is at the strip's edge plus [GridSpec.top] less the
    // scroll and the home ([gridTransform]).
    return stage.measures.grid!!.linesAbove(gridHome(selected, stage, grid) + scroll - grid.top)
}

/** Where a card [TabTransform] puts is drawn, in the pane area: a card's width from its corner, its pressed height down. */
private fun TabTransform.boxIn(stage: Stage) = CardBox(dx, dy, dx + stage.width * scale, dy + stage.height * scale * squash)

/**
 * Where a card's name stands: under the part of the card that is in the pane area, so a
 * neighbour that is half in view is named too. Null for a card that is out of view with its name ([inView]), sideways or,
 * as a grid scrolls them, up and down.
 */
fun labelSpan(box: CardBox, stage: Stage): ClosedFloatingPointRange<Float>? {
    if (!inView(box.copy(bottom = box.bottom + stage.labelRoom), stage)) return null
    val left = maxOf(box.left, 0f)
    val right = minOf(box.right, stage.width)
    return if (right > left) left..right else null
}

/**
 * The row's positions: from its first card centred to its last. The grid's: from its first rows to its last, held within
 * the content, relative to the position that centres [selected].
 */
fun scrollBounds(count: Int, selected: Int, stage: Stage): ClosedFloatingPointRange<Float> {
    // The drum turns by whole cards: from its first to its last in front.
    if (stage.drum != null) return -selected.toFloat()..(count - 1 - selected).coerceAtLeast(-selected).toFloat()
    val grid = stage.grid
    if (grid != null) {
        val cells = stage.measures.grid!!
        return -gridHome(selected, stage, grid)..(cells.maxTop - gridHome(selected, stage, grid))
    }
    val range = rowRange(count, stage)
    return cardScroll(range.first, selected, stage)..cardScroll(range.last, selected, stage)
}

/** The row offset that centres [index] in the fully open overview; the grid's, as far as the content allows. */
fun cardScroll(index: Int, selected: Int, stage: Stage): Float {
    if (stage.drum != null) return (index - selected).toFloat()
    val grid = stage.grid
    if (grid != null) return gridHome(index, stage, grid) - gridHome(selected, stage, grid)
    return rowOffset(index, selected, stage)
}

/**
 * Where a released row comes to rest: with the card its speed carries it to in the centre. A released grid goes on for a
 * moment at its speed and stops where it is, within the content.
 */
fun restingScroll(scroll: Float, velocity: Float, count: Int, selected: Int, stage: Stage): Float {
    // The rail turns the drum and lets it rest; nothing throws it.
    if (stage.drum != null) return Math.round(scroll).toFloat().coerceIn(scrollBounds(count, selected, stage))
    if (stage.grid != null) return (scroll + velocity * GRID_THROW_SECONDS).coerceIn(scrollBounds(count, selected, stage))
    val reach = scroll + velocity * ROW_THROW_SECONDS
    // Among the cards of several sessions the places are not a pitch apart everywhere: the one nearest is found.
    if (stage.row != null) return cardScroll(frontPlace(count, selected, 1f, reach, stage), selected, stage)
    val cards = Math.round(reach / stage.measures.pitch)
    return (cards * stage.measures.pitch).coerceIn(scrollBounds(count, selected, stage))
}

/**
 * Whether a finger that lands on the open overview stops its cards where they are, and is no tap: in the grid while its
 * scroll is still [moving] (after a fling, a screen reader's step), as an Android list stops under a finger. The row goes
 * on to rest on its card, and a tap there picks the card under the finger as it did.
 */
fun catchesScroll(stage: Stage, moving: Boolean): Boolean = stage.grid != null && moving

/**
 * The spring a released row or grid goes to its rest with ([restingScroll]). The grid's is at rest within [GRID_REST] px:
 * the default's sub-pixel tail ran on for about 0.3 s after a fling, while a finger that landed only caught the scroll
 * ([catchesScroll]) and a tap was lost. The row's keeps the default.
 */
fun throwSpring(stage: Stage): SpringSpec<Float> =
    spring(dampingRatio = 1f, stiffness = 320f, visibilityThreshold = if (stage.grid != null) GRID_REST else null)

/** Whether a card overlaps the pane area, on both axes. */
fun inView(box: CardBox, stage: Stage): Boolean =
    box.right > 0f && box.left < stage.width && box.bottom > 0f && box.top < stage.height

/** How far a finger moved along the way the overview scrolls: sideways in the row, up or down in the grid. */
fun along(dx: Float, dy: Float, stage: Stage): Float = if (stage.grid != null) dy else dx

/** How far a finger moved across the way the overview scrolls: the way a card is lifted. */
fun across(dx: Float, dy: Float, stage: Stage): Float = if (stage.grid != null) dx else dy

/** The pane area's size along the way the overview scrolls. */
fun scrollExtent(stage: Stage): Float = if (stage.grid != null) stage.height else stage.width

/**
 * How far a finger at [at] held in an edge band scrolls the overview in one frame ([edgeScroll]): at a side in the row, at the
 * top or bottom in the grid ([along], [scrollExtent]). The grid's top band starts under the strip's room, at the top of the
 * cards in sight, since the room hides the cards scrolled under it. With [roomScrolls] (a tab drag) a finger in the room
 * scrolls up too; without it (a pane move, whose capsule and Cancel stand there) it scrolls nothing. The bottom band and the
 * row's bands are the pane area's ends.
 */
fun edgeScrollAt(at: Offset, stage: Stage, edge: Float, step: Float, roomScrolls: Boolean = true): Float {
    if (!roomScrolls && inStripRoom(at.y, stage)) return 0f
    val start = if (stage.grid != null) stage.stripRoom else 0f
    return edgeScroll(along(at.x, at.y, stage) - start, scrollExtent(stage) - start, edge, step)
}

/**
 * The tab nearest to the middle of the pane area, in the row. The grid has no such tab: a screen reader steps it by rows
 * ([readerStep]), and the cards in view keep their surfaces ([keptPlaces]).
 */
fun centredTab(count: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): Int {
    if (count <= 0) return 0
    if (stage.drum != null) return Math.round(selected + scroll).coerceIn(0, count - 1)
    val offset = progress * scroll / step(progress, stage)
    return Math.round(selected + offset).coerceIn(0, count - 1)
}

/**
 * The row's position that leaves every tab where it stands when the tab of the workspace
 * changes from index [from] to [to]: a tapped card then grows from its own place. In the grid, between progress 0 and 1 the
 * page term of dx still moves when the anchor changes (a vertical scroll cannot cancel it); at progress 1 every card stays put.
 */
fun rebasedScroll(scroll: Float, from: Int, to: Int, progress: Float, stage: Stage): Float {
    if (progress <= 0f) return scroll
    // The drum's turn counts cards: built around another card, it is turned that many cards less.
    if (stage.drum != null) return scroll - (to - from)
    val grid = stage.grid
    if (grid != null) return scroll + gridHome(from, stage, grid) - gridHome(to, stage, grid)
    if (stage.row != null) return scroll - rowOffset(to, from, stage) -
        (to - from) * (1f - progress) / progress * (stage.width + stage.pageGap)
    return scroll - (to - from) * step(progress, stage) / progress
}

/**
 * Where the row rests after a card's drag ends (#218): built around [to] instead of [from] with every place kept
 * ([rebasedScroll]), it rests on the place nearest the middle among its [places], as a released row does
 * ([restingScroll]). An edge scroll during the drag can have left it between two cards.
 */
fun restAfterDrop(scroll: Float, from: Int, to: Int, places: Int, progress: Float, stage: Stage): Float =
    restingScroll(rebasedScroll(scroll, from, to, progress, stage), 0f, places, to, stage)

/** The card under a finger, its name included; null between cards. */
fun cardAt(x: Float, y: Float, count: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): Int? =
    (0 until count).firstOrNull { index ->
        val box = cardBox(index, selected, progress, scroll, stage)
        x in box.left..box.right && y in box.top..(box.bottom + stage.labelRoom * progress)
    }

/**
 * The place under a finger among all the row's places ([rowRange] of [count]), its name included: the shown session's as
 * [cardAt] finds them, and the other sessions' cards beside them (#508). Null between cards.
 */
fun placeAt(x: Float, y: Float, count: Int, selected: Int, progress: Float, scroll: Float, stage: Stage): Int? {
    val grid = stage.grid
    // The grid of every tab (#509) has the other sessions' cards above and below the shown session's.
    val places = when {
        stage.drum != null -> null
        grid != null -> if (grid.headed) grid.first..grid.last else null
        stage.row != null -> rowRange(count, stage)
        else -> null
    } ?: return cardAt(x, y, count, selected, progress, scroll, stage)
    return places.firstOrNull { index ->
        val box = cardBox(index, selected, progress, scroll, stage)
        x in box.left..box.right && y in box.top..(box.bottom + stage.labelRoom * progress)
    }
}

/*
 * Closing a tab by lifting its card (#216), as the recent apps of Android and the app switcher of
 * iOS close an app. One number per card, its lift: how far up it is, in px. Nothing is closed while
 * a finger holds the card; a card let go far enough or fast enough flies away, and only when it is
 * out of sight is its tab closed. The cards after it then slide over its place ([rowShifts]).
 */

/** A card let go this share of its way ([dismissWay]) or more closes its tab. */
private const val DISMISS_SHARE = 0.5f

/** How hard a card resists a pull it does not follow: the share of the pull it moves at first. */
private const val RESISTANCE = 0.55f

/** A flying card goes at least this share of its way per second, and at most this share. */
private const val FLIGHT_MIN_PER_SECOND = 3f
private const val FLIGHT_MAX_PER_SECOND = 12f

/** And speeds up by this share of its way per second, each second. */
private const val FLIGHT_SPEEDUP = 10f

/**
 * How far a card goes at [progress] until it and its name have left the pane area: up in the row, the pane area's width
 * sideways in the grid.
 */
fun liftDistance(progress: Float, stage: Stage): Float {
    // A grid card goes sideways, past the pane area's side.
    if (stage.grid != null) return stage.width
    val t = tabTransform(0, 0, progress, 0f, stage)
    return t.dy + stage.height * t.scale + stage.labelRoom * progress
}

/**
 * The way a card's lift at [progress] is measured on, for its close ([dismisses]), the feel of half of it ([liftCrossing])
 * and its speed: in the row its way up out of the pane area ([liftDistance]); in the grid the card's own width, so a pull of
 * half a card aside closes it in whichever column it stands. A closing card still flies the whole [liftDistance].
 */
fun dismissWay(progress: Float, stage: Stage): Float {
    if (stage.grid == null) return liftDistance(progress, stage)
    return stage.width * tabTransform(0, 0, progress, 0f, stage).scale
}

/** A pull of [pull] px that moves a card less and less: never [limit] px or more. */
private fun resisted(pull: Float, limit: Float): Float = limit * (1f - 1f / (pull * RESISTANCE / limit + 1f))

/**
 * How far up a card is when the finger on it moved [dy] px (down is positive). Up it follows the
 * finger, when its tab can be [closable]; any other way it is held back within [limit] px.
 */
fun cardLift(dy: Float, limit: Float, closable: Boolean): Float = when {
    dy < 0f && closable -> -dy
    dy < 0f -> resisted(-dy, limit)
    else -> -resisted(dy, limit)
}

/**
 * How far aside a grid card is when the finger on it moved [dx] px across the grid (right is positive): either way it
 * follows the finger, when its tab can be [closable]; else it is held back within [limit] px ([cardLift]). It goes to the
 * side the finger is on, the sign of [dx].
 */
fun cardAside(dx: Float, limit: Float, closable: Boolean): Float = cardLift(-kotlin.math.abs(dx), limit, closable)

/** Where a lift of [lift] px moves a card from its place: up with no [side] (0), else to that side (-1 left, 1 right). */
fun liftOffset(lift: Float, side: Float): Offset = if (side == 0f) Offset(0f, -lift) else Offset(side * lift, 0f)

/**
 * The side a grid card flies out to when no finger took it aside (a screen reader's Close tab): the nearer side of the pane
 * area for the card drawn with its top left corner at [corner] at [progress] ([cardCentre]). -1, left, for a card whose
 * middle is left of the pane area's by more than half a px; else 1, right, where every such card went before.
 */
fun nearerSide(corner: Offset, progress: Float, stage: Stage): Float =
    if (cardCentre(corner, progress, stage).x < stage.width / 2 - GRID_TIE) -1f else 1f

/**
 * Whether a card let go at [progress] of its way ([dismissWay]: up in the row, aside in the grid), moving at [velocity] (its
 * way per second, away from its place positive), flies away: by a fast movement's direction, else from half its way.
 */
fun dismisses(progress: Float, velocity: Float): Boolean = when {
    velocity >= FLING_PER_SECOND -> true
    velocity <= -FLING_PER_SECOND -> false
    else -> progress >= DISMISS_SHARE
}

/**
 * A lift that went from [before] to [after] of its way: true when it passed the share from which a
 * card let go closes its tab ([dismisses] at rest), false when it fell back under it, else null.
 * The finger feels each crossing, so it knows what letting go does before it lets go.
 */
fun liftCrossing(before: Float, after: Float): Boolean? = when {
    before < DISMISS_SHARE && after >= DISMISS_SHARE -> true
    before >= DISMISS_SHARE && after < DISMISS_SHARE -> false
    else -> null
}

/**
 * Each tab's place in the row when the tabs [closing] (their close is sent) have left it already:
 * the cards after one close its gap at once, before the server takes the tab away, which over a
 * remote connection takes a while. A closing tab has the place of the card after it, where its
 * own card is out of sight.
 */
fun rowSlots(tabs: List<String>, closing: Set<String>): Map<String, Int> {
    var next = 0
    return tabs.associateWith { id -> if (id in closing) next else next++ }
}

/**
 * The place of the card the row is built around ([anchor]), in the row without the tabs [closing]:
 * a closing tab hands it to the card after it, or to the one before when it was the last.
 */
fun rowAnchor(tabs: List<String>, closing: Set<String>, anchor: String): Int {
    val count = tabs.count { it !in closing }
    return (rowSlots(tabs, closing)[anchor] ?: 0).coerceAtMost(count - 1).coerceAtLeast(0)
}

/**
 * Whether a tab's close waits a while for Undo before it is sent (#228): only while the overview
 * is [inSight] to show the Undo note. Not the [lastTab]'s, whose close takes the overview away with
 * it, unless the overview [stays] after it (with the session strip, #247).
 */
fun undoable(lastTab: Boolean, inSight: Boolean, stays: Boolean = false): Boolean =
    (!lastTab || stays) && inSight

/**
 * The close that waits for Undo, one at a time: another close, leaving the overview or the end of
 * its time sends it, and Undo takes it back. [T] is what would be sent.
 */
class UndoSlot<T : Any> {
    var waiting: T? = null
        private set

    /** [next] waits now: the close that waited before, to be sent at once. */
    fun hold(next: T): T? = waiting.also { waiting = next }

    /** The waiting close, to be sent or taken back; null when none waits. */
    fun take(): T? = waiting.also { waiting = null }

    /** The waiting close when it is the one [mine] picks out, else nothing. */
    fun takeIf(mine: (T) -> Boolean): T? = waiting?.takeIf(mine)?.also { waiting = null }
}

/**
 * The places of a row of [tabs] cards: one more at its end for the new-tab card (#230), which
 * scrolls, centres and is tapped as a card is. Its place is the one after the last tab's.
 */
fun rowPlaces(tabs: Int): Int = tabs + 1

/**
 * Whether the tab the server selected, [selected] in [session], is the one New Tab asked for: a tab
 * that was not among the session's tabs [before] New Tab was tapped in [askedIn], wherever the
 * server put it. Null [before]: nothing is awaited. Another session's tabs were never in [before].
 */
fun opensNewTab(before: Set<String>?, askedIn: String?, session: String?, selected: String): Boolean =
    before != null && askedIn == session && selected !in before

/** The place one step on from [current] among [places] (tabs and the new-tab card); null past an end. */
fun nextPlace(current: Int, forward: Boolean, places: Int): Int? =
    (current + if (forward) 1 else -1).takeIf { it in 0 until places }

/**
 * The place a screen reader's scroll [forward] or back takes the overview to, from [scroll], with the cards built around
 * [selected]; null past an end. The row steps one place on from its centred tab ([nextPlace]). The grid steps to the first
 * place of the nearest row whose scroll ([cardScroll]) lies past [scroll] that way: the places of one row share a scroll, and
 * so can rows at an end of the content, so a step by one place or one row could leave the grid where it is.
 */
fun readerStep(scroll: Float, forward: Boolean, places: Int, selected: Int, progress: Float, stage: Stage): Int? {
    val grid = stage.grid ?: run {
        // Among the cards of several sessions a step goes on to the next session's first card, or back to the last one's.
        if (stage.row != null && stage.drum == null) {
            val next = frontPlace(places, selected, progress, scroll, stage) + if (forward) 1 else -1
            return next.takeIf { it in rowRange(places, stage) }
        }
        return nextPlace(centredTab(places, selected, progress, scroll, stage), forward, places)
    }
    // The first place of every line: the other sessions' too in the grid of every tab (#509).
    val rows = if (grid.headed) stage.measures.grid!!.lineStarts else (0 until places step grid.columns).toList()
    return if (forward) rows.firstOrNull { cardScroll(it, selected, stage) > scroll + GRID_TIE }
    else rows.lastOrNull { cardScroll(it, selected, stage) < scroll - GRID_TIE }
}

/** What the overview says, to the eye and to a screen reader, once the tab [name] is gone. */
fun closedTabNote(name: String): String = "Closed ${name.ifEmpty { "tab" }}"

/**
 * What the overview says when a screen reader moved the tab [name] to [place] of [count], counted from 1. The place
 * makes each move a new text, so the live region reads a second move of the same tab too.
 */
fun movedTabNote(name: String, place: Int, count: Int): String = "Moved ${name.ifEmpty { "tab" }} to $place of $count"

/** A flying card: how far up it is and how fast it goes up, in px and px per second. */
data class Flight(val lift: Float, val speed: Float)

/**
 * [flight] after [seconds] more on a way of [distance] px: it keeps the speed it was let go at,
 * goes no slower than a card that would leave soon, and speeds up as it goes.
 */
fun flightStep(flight: Flight, seconds: Float, distance: Float): Flight {
    val speed = (maxOf(flight.speed, distance * FLIGHT_MIN_PER_SECOND) + distance * FLIGHT_SPEEDUP * seconds)
        .coerceAtMost(maxOf(flight.speed, distance * FLIGHT_MAX_PER_SECOND))
    return Flight(flight.lift + speed * seconds, speed)
}

/**
 * The tabs changed under the row: how far each card that stays is from where it was drawn
 * ([drawn], its top left corner) to where it stands now ([now]), across and, in the grid, down. It is
 * drawn that far off at first, and the distance runs out; a card new to the row has none.
 */
fun rowShifts(drawn: Map<String, Offset>, now: Map<String, Offset>): Map<String, Offset> =
    now.mapNotNull { (id, at) ->
        val was = drawn[id] ?: return@mapNotNull null
        (was - at).takeIf { it.getDistance() > 0.5f }?.let { id to it }
    }.toMap()

/** Where a released overview goes: by a fast movement's direction, else to the nearer end. */
fun settleTarget(progress: Float, velocity: Float): Float = when {
    velocity >= FLING_PER_SECOND -> 1f
    velocity <= -FLING_PER_SECOND -> 0f
    progress >= 0.5f -> 1f
    else -> 0f
}

/**
 * Whether a tap on the card of tab [id] closes the overview on it. [shown]: the tab the row is
 * built around. Without the [connected] server no other tab can be selected, so only the shown
 * tab's own card is gone back to; the others stay in the row, as the swipe between pages stays.
 */
fun selectsTab(id: String, shown: String?, connected: Boolean): Boolean = connected || id == shown

/** Page displacement and velocity are in page widths and page widths per second. */
fun pageStep(displacement: Float, velocity: Float): Int {
    if (displacement == 0f) return 0
    val direction = if (displacement < 0f) 1 else -1
    val outwardSpeed = -direction * velocity
    if (outwardSpeed <= -FLING_PER_SECOND) return 0
    return if (outwardSpeed >= FLING_PER_SECOND || kotlin.math.abs(displacement) >= 0.35f) direction else 0
}

/** Three fingers moved by [dy] px since they began at progress [start]: up opens, down closes. */
fun swipeProgress(start: Float, dy: Float, stage: Stage): Float =
    (start - dy / (stage.height * SWIPE_TRAVEL)).coerceIn(0f, 1f)

/** A pane's text scale and the overview's progress during one pinch. */
data class PinchStep(val scale: Float, val progress: Float)

/**
 * A pinch whose fingers are [ratio] times as far apart as when it began on a pane with text
 * scale [startScale]. Down to the smallest text size it scales the text; further in it
 * opens the overview, and the text returns to [startScale] on the way.
 */
fun pinchStep(startScale: Float, ratio: Float): PinchStep {
    val handOver = HostConnection.MIN_SCALE / startScale
    if (ratio >= handOver) return PinchStep((startScale * ratio).coerceAtMost(HostConnection.MAX_SCALE), 0f)
    val progress = ((1 - ratio / handOver) / PINCH_TRAVEL).coerceIn(0f, 1f)
    return PinchStep(pinchTextScale(startScale, progress), progress)
}

/** The text scale of the pane a pinch opened the overview from, at [progress]. */
fun pinchTextScale(startScale: Float, progress: Float): Float =
    if (progress >= 1f) startScale else blend(HostConnection.MIN_SCALE, startScale, progress)

/**
 * What a finger feels between two steps of one pinch ([pinchStep]): the place where it stops scaling the text and
 * starts to open the overview, crossed either way, and the largest text size once the fingers scale it there (#309).
 * The overview, opening, brings the text back to where the pinch began: that is no end, even at the largest size.
 */
fun pinchFeel(before: PinchStep, after: PinchStep): Feel? = when {
    before.progress == 0f && after.progress > 0f -> Feel.ThresholdOn
    before.progress > 0f && after.progress == 0f -> Feel.ThresholdOff
    after.progress == 0f && before.scale < HostConnection.MAX_SCALE && after.scale >= HostConnection.MAX_SCALE -> Feel.End
    else -> null
}

/** Two fingers on the overview, [ratio] times as far apart as when they began at progress [start]. */
fun spreadProgress(start: Float, ratio: Float): Float = (start - (ratio - 1f) / SPREAD_TRAVEL).coerceIn(0f, 1f)

/** How fast a value (progress, the row) moves per second when the fingers lift, from its last samples. */
class ReleaseSpeed {
    private val samples = ArrayDeque<Pair<Long, Float>>()
    private var lifted: Long? = null

    fun add(timeMs: Long, value: Float) {
        lifted = null
        samples.addLast(timeMs to value)
        while (samples.first().first < timeMs - SPEED_WINDOW_MS) samples.removeFirst()
    }

    /**
     * A finger lifted at [timeMs]. Several fingers leave one after another: the release is
     * when the first of them does, unless the others move on.
     */
    fun lift(timeMs: Long) {
        if (lifted == null) lifted = timeMs
    }

    /** The speed when the last finger lifts at [timeMs]; none when the fingers rested first. */
    fun perSecond(timeMs: Long): Float {
        val (lastTime, last) = samples.lastOrNull() ?: return 0f
        val (firstTime, first) = samples.first()
        if ((lifted ?: timeMs) - lastTime > SPEED_WINDOW_MS || lastTime == firstTime) return 0f
        return (last - first) * 1000f / (lastTime - firstTime)
    }
}

/*
 * The pinch ladder (#140): overview, the tab split in panes, one pane full screen. One pinch moves one step. Spread fast
 * on a pane of a split tab and it goes full screen; pinch in fast on a full screen pane and the tab is split again. Fast
 * or slow is decided when the fingers lift; while they are down a fast pinch shows where it would go ([LayoutIntent]).
 */

/** Fingers faster than this, in ln of the ratio per second, turn the full screen intent on. derived: issue #140, the mockup's ON. */
const val INTENT_ON_PER_SECOND = 2.4f

/** Fingers slower than this, in ln of the ratio per second, for [INTENT_HOLD_MS] turn it off. derived: issue #140, the mockup's OFF. */
const val INTENT_OFF_PER_SECOND = 1.2f

/** The intent turns on only past this ln of the ratio: a twitch of fast fingers is no step. derived: issue #140, the mockup's MIN_TRAVEL. */
const val INTENT_MIN_TRAVEL = 0.06f

/** How long the fingers stay slower than [INTENT_OFF_PER_SECOND] before the intent is off. derived: issue #140, the mockup's HOLD_OFF. */
const val INTENT_HOLD_MS = 120L

/** The pinch's speed is its change over this long ([PinchSpeed]). derived: issue #140, the mockup's speedAt. */
private const val PINCH_SPEED_MS = 80L

/** The samples [PinchSpeed] keeps. derived: the mockup's speedAt. */
private const val PINCH_SPEED_KEEP_MS = 300L

/** Samples closer than this give no speed: two moves in one frame are no measure. derived: the mockup's speedAt (12 ms). */
private const val PINCH_SPEED_MIN_MS = 12L

/** Fingers at rest send no event: the intent is looked at again after this long, a frame at 60 Hz ([layoutIntentWait]). */
private const val INTENT_LOOK_MS = 16L

/** How far toward its other place the preview takes the pane as the intent turns on. derived: issue #140, the mockup's PREVIEW. */
private const val PREVIEW_REACH = 0.22f

/** The furthest the preview takes it while the fingers are down. derived: the mockup (0.4). */
private const val PREVIEW_REACH_MAX = 0.4f

/** How much further the preview goes for each step of ln of the ratio past [INTENT_MIN_TRAVEL]. derived: the mockup (0.25). */
private const val PREVIEW_GROWTH = 0.25f

/** The share of the dimming the other panes have once the preview reaches [PREVIEW_REACH]. derived: the mockup (0.55). */
private const val PREVIEW_DIM = 0.55f

/** One step of the ladder that a pinch on a pane can take besides the text size. */
enum class LayoutPinch(
    /** The server's op, sent with the pane's block. */
    val op: String,
    /** 1 for fingers that spread, -1 for fingers that close. */
    val sign: Float,
) {
    /** A fast spread on a pane of a split tab: that pane goes full screen. */
    Zoom("zoom", 1f),
    /** A fast pinch in on a full screen pane: the tab is split again. */
    Unzoom("unzoom", -1f),
}

/**
 * The step a pinch on [block] of [window] can take. A full screen pane goes back to its place, a floating one that the
 * menu made full screen too ([splitPlace]); a tiled pane of a tab with more than one tiled pane goes full screen, as the
 * menu's Zoom offers. A pinch takes no floating pane full screen, and a tab with one tiled pane has no full screen: there
 * the pinch only does what it did before. Without the [connected] server nothing could be sent, so no step either.
 */
fun layoutPinch(window: WindowInfo?, block: String, connected: Boolean): LayoutPinch? {
    if (window == null || !connected) return null
    val zoomed = window.zoomed
    if (zoomed != null) return if (zoomed == block) LayoutPinch.Unzoom else null
    val tiled = window.layout?.blocks().orEmpty()
    return if (block in tiled && tiled.size > 1) LayoutPinch.Zoom else null
}

/**
 * A pinch whose fingers are [ratio] times as far apart as when it began, on a pane with text scale [startScale] that can
 * take [toward]. Full screen is two steps from the overview: a pinch in there only scales the text, down to the smallest
 * size. Anywhere else it is [pinchStep].
 */
fun ladderStep(startScale: Float, ratio: Float, toward: LayoutPinch?): PinchStep =
    if (toward == LayoutPinch.Unzoom) PinchStep((startScale * ratio).coerceIn(HostConnection.MIN_SCALE, HostConnection.MAX_SCALE), 0f)
    else pinchStep(startScale, ratio)

/** How fast the fingers spread, in ln of the ratio per second, over the last [PINCH_SPEED_MS]. */
class PinchSpeed {
    private val samples = ArrayDeque<Pair<Long, Float>>()

    /** The fingers were [lnRatio] apart, as ln of the ratio, at [timeMs]. */
    fun add(timeMs: Long, lnRatio: Float) {
        samples.addLast(timeMs to lnRatio)
        while (samples.first().first < timeMs - PINCH_SPEED_KEEP_MS) samples.removeFirst()
    }

    /** The speed at [timeMs], which may be later than the last sample: fingers at rest since then slow it down. */
    fun perSecond(timeMs: Long): Float {
        val last = samples.lastOrNull()?.second ?: return 0f
        val (refTime, ref) = samples.lastOrNull { it.first <= timeMs - PINCH_SPEED_MS } ?: samples.first()
        val ms = timeMs - refTime
        return if (ms > PINCH_SPEED_MIN_MS) (last - ref) * 1000f / ms else 0f
    }
}

/**
 * Whether a pinch that can take a step of the ladder would take it if the fingers lifted now ([on]), and since when the
 * fingers have been slower than [INTENT_OFF_PER_SECOND] while it is on ([slowSince]).
 */
data class LayoutIntent(val on: Boolean = false, val slowSince: Long? = null)

/**
 * The intent after the fingers are [lnRatio] apart, as ln of the ratio, moving at [speed] ([PinchSpeed]) at [timeMs].
 * It turns on above [INTENT_ON_PER_SECOND] past [INTENT_MIN_TRAVEL], and off once slower than [INTENT_OFF_PER_SECOND] for
 * longer than [INTENT_HOLD_MS]: between the two a pinch that slows a little keeps it. Fingers that go back past where
 * they began are the other way's gesture (the text, the overview): the intent is off at once.
 */
fun layoutIntent(intent: LayoutIntent, toward: LayoutPinch, lnRatio: Float, speed: Float, timeMs: Long): LayoutIntent {
    val travel = toward.sign * lnRatio
    val along = toward.sign * speed
    val slowSince = intent.slowSince
    return when {
        travel < 0f -> LayoutIntent()
        !intent.on -> if (along > INTENT_ON_PER_SECOND && travel > INTENT_MIN_TRAVEL) LayoutIntent(on = true) else intent
        along >= INTENT_OFF_PER_SECOND -> LayoutIntent(on = true)
        slowSince == null -> intent.copy(slowSince = timeMs)
        timeMs - slowSince > INTENT_HOLD_MS -> LayoutIntent()
        else -> intent
    }
}

/** What a finger feels as the intent changes: the place where the pinch would take the step, and where it lets go of it. */
fun layoutIntentFeel(before: LayoutIntent, after: LayoutIntent): Feel? = when {
    !before.on && after.on -> Feel.ThresholdOn
    before.on && !after.on -> Feel.ThresholdOff
    else -> null
}

/**
 * How long after [timeMs] the intent is to be looked at again if no event comes: fingers at rest send none, yet they slow
 * the pinch down ([PinchSpeed.perSecond]) and the slow time runs out. Null when only a movement can change it.
 */
fun layoutIntentWait(intent: LayoutIntent, timeMs: Long): Long? {
    if (!intent.on) return null
    val slowSince = intent.slowSince ?: return INTENT_LOOK_MS
    return (slowSince + INTENT_HOLD_MS + 1 - timeMs).coerceAtLeast(1L)
}

/**
 * The op the pinch sends when its fingers lift: its step's, while the intent is on and the [connected] server hears it.
 * A pinch [cut] off (a third finger took the gesture, the touch was cancelled) sends nothing.
 */
fun liftOp(toward: LayoutPinch?, intent: LayoutIntent, connected: Boolean, cut: Boolean): String? =
    toward?.takeIf { intent.on && connected && !cut }?.op

/**
 * The step of the ladder a pinch on [block] of [tab] that began able to take [toward] can still take as its fingers
 * lift. The server may have changed the tab while they were down (another device zoomed it, the pane closed, another
 * tab was selected): the tab must still be the one shown ([UiState.window]) and [layoutPinch] still give that step.
 */
fun stepAtLift(toward: LayoutPinch?, state: UiState, tab: String?, block: String, connected: Boolean): LayoutPinch? {
    val window = state.windows.firstOrNull { it.id == tab }?.takeIf { it.id == state.window } ?: return null
    return toward?.takeIf { layoutPinch(window, block, connected) == it }
}

/**
 * Whether the server has answered a fast pinch that sent [toward] for [block], now that the tab's full screen pane is
 * [zoomed]: the tab no longer has the full screen it had then. Either the step was taken, or the tab changed otherwise
 * meanwhile (the minimap or another device zoomed another pane); the preview has nothing left to wait for.
 */
fun stepAnswered(toward: LayoutPinch, block: String, zoomed: String?): Boolean =
    if (toward == LayoutPinch.Zoom) zoomed != null else zoomed != block

/**
 * How far toward its other place the preview takes the pane, 0 to 1, with the fingers [lnRatio] apart: [PREVIEW_REACH]
 * as the intent turns on, a little further as the fingers go on, up to [PREVIEW_REACH_MAX].
 */
fun previewReach(toward: LayoutPinch, lnRatio: Float): Float =
    (PREVIEW_REACH + (toward.sign * lnRatio - INTENT_MIN_TRAVEL) * PREVIEW_GROWTH).coerceIn(PREVIEW_REACH, PREVIEW_REACH_MAX)

/** The text size while the preview is in by [share]: the fingers' [fingerScale], drawn back to [startScale] by as much. */
fun previewTextScale(fingerScale: Float, startScale: Float, share: Float): Float = blend(fingerScale, startScale, share)

/**
 * Where the preview draws the pane, in a pane area [width] by [height] in which the pane's place in the split tab is
 * [split]: from there toward the whole area by [reach] for a zoom, from the whole area toward there for an unzoom.
 */
fun previewBox(toward: LayoutPinch, split: CardBox, width: Float, height: Float, reach: Float): CardBox {
    val full = if (toward == LayoutPinch.Zoom) reach else 1f - reach
    return CardBox(blend(split.left, 0f, full), blend(split.top, 0f, full), blend(split.right, width, full), blend(split.bottom, height, full))
}

/** How strongly the scrim dims the pane area beside the preview at [reach]: most of it by [PREVIEW_REACH], the rest on to the end. */
fun previewDim(reach: Float): Float =
    PREVIEW_DIM * (reach / PREVIEW_REACH).coerceIn(0f, 1f) + (1f - PREVIEW_DIM) * ((reach - PREVIEW_REACH) / (1f - PREVIEW_REACH)).coerceIn(0f, 1f)

/**
 * The place of [block] in [window] split as it is when no pane is full screen, in a pane area [width] by [height] with
 * [gap] between the panes ([paneRects]); a floating pane's own box, or its place in its layer's box by the layer's tree
 * (#572). In [rtl] the floating box is mirrored, as its offset is.
 */
fun splitPlace(window: WindowInfo, block: String, width: Float, height: Float, gap: Float, rtl: Boolean): CardBox? {
    val split = window.copy(zoomed = null)
    paneRects(split, width, height, gap, rtl).firstOrNull { it.block == block }?.let {
        return CardBox(it.left, it.top, it.right, it.bottom)
    }
    floatDraws(split, drawnFloating(split)).firstNotNullOfOrNull { d -> (d as? FloatTree)?.takeIf { block in it.layout.blocks() } }?.let { tree ->
        val box = tree.box
        val r = paneRects(WindowInfo(split.id, layout = tree.layout), box.w * width, box.h * height, gap, rtl).firstOrNull { it.block == block } ?: return null
        val left = if (rtl) (1f - box.x - box.w) * width else box.x * width
        val top = box.y * height
        return CardBox(left + r.left, top + r.top, left + r.right, top + r.bottom)
    }
    val f = window.floating.firstOrNull { it.block == block } ?: return null
    val left = if (rtl) (1f - f.x - f.w) * width else f.x * width
    return CardBox(left, f.y * height, left + f.w * width, (f.y + f.h) * height)
}

/** Whose gesture the fingers on the pane area are. */
enum class Touch {
    /** One finger in the workspace: the pane under it (scroll, selection, tap). */
    Pane,
    /** Two fingers in the workspace: the text size, then the overview. */
    Pinch,
    /** Three fingers: the overview's progress. */
    Swipe,
    /** Fingers on the overview: the row of cards. */
    Row,
    /**
     * A pane being moved across the overview ([PaneMoveSession]): its handle's long press began the gesture, or,
     * in pick mode, a press on the overview did. The finger is the pane's place until every finger has lifted.
     */
    PaneDrag,
    /**
     * A card picked up to move its tab (#218): a long press on it began the gesture. The finger is the card's place until
     * every finger has lifted; a second finger puts the card back.
     */
    TabDrag,
}

/**
 * The gesture after the number of fingers down changed. [current] is null for the first
 * finger. Three fingers are the overview's until all have lifted; a pane keeps only a
 * gesture of one finger that began in the workspace. A pane drag keeps every finger: the
 * fingers that cancel it must not become a pinch, a swipe or a scroll of the row. A tab drag
 * keeps them for the same reason.
 */
fun touchMode(current: Touch?, fingers: Int, progress: Float): Touch = when {
    current == Touch.PaneDrag -> Touch.PaneDrag
    current == Touch.TabDrag -> Touch.TabDrag
    current == Touch.Swipe || fingers >= 3 -> Touch.Swipe
    current == Touch.Pinch || current == Touch.Row -> current
    progress > 0f -> Touch.Row
    fingers == 2 -> Touch.Pinch
    else -> Touch.Pane
}

/** What one finger on the row of cards turns out to be ([rowFinger]). */
enum class RowFinger {
    /** Not known yet: the finger is still within the touch slop, and no long press has passed. */
    Undecided,
    /** Up or down first, from a card: the finger lifts that card (#216). */
    Lift,
    /** Sideways first: the finger moves the row. */
    Scroll,
    /** It stayed still on a card for a long press: the card is picked up to move its tab (#218). */
    Pickup,
}

/**
 * What one finger on the row is after it moved [travelX] and [travelY] px. Up or down before sideways, past the [slop],
 * on a [liftable] card lifts that card; sideways past the slop moves the row. A finger still within the slop once the
 * long press has passed ([held]) picks up a [pickable] card. The two movements keep the order they had before #218, so
 * a swipe up still closes a tab and a sideways move still scrolls: only a finger that stays still is picked up.
 */
fun rowFinger(travelX: Float, travelY: Float, slop: Float, held: Boolean, liftable: Boolean, pickable: Boolean): RowFinger {
    val sideways = kotlin.math.abs(travelX)
    val upright = kotlin.math.abs(travelY)
    return when {
        liftable && upright > slop && upright > sideways -> RowFinger.Lift
        sideways > slop -> RowFinger.Scroll
        held && pickable && sideways <= slop && upright <= slop -> RowFinger.Pickup
        else -> RowFinger.Undecided
    }
}

/**
 * Whether a long press may pick up the card a finger is on: a card it can lift ([liftable]), under a finger that stayed
 * alone since it went down ([fingers], the most there were), while the server can hear the move ([connected]) and no
 * pane is being moved ([paneMoving]), since a pane move takes the gesture first.
 */
fun mayPickUp(liftable: Boolean, fingers: Int, connected: Boolean, paneMoving: Boolean): Boolean =
    liftable && fingers == 1 && connected && !paneMoving

/**
 * How long one finger on the row still waits for the long press that picks its card up, in ms, [since] ms after it went
 * down, with a long press of [timeout] ms: 0 or less once that has passed. Null when no long press is awaited: the card
 * is not [pickable], the long press was [held] already, more than one finger came ([fingers], the most there were), or
 * the finger has [decided] to lift, scroll or spread.
 */
fun longPressLeft(timeout: Long, since: Long, pickable: Boolean, held: Boolean, fingers: Int, decided: Boolean): Long? =
    if (pickable && !held && fingers == 1 && !decided) timeout - since else null

/**
 * The place among [count] tabs where a dragged card whose middle is at [x] and [y] px would drop: the place whose middle is
 * nearest, in the row or grid built around [anchor] at [progress] and [scroll]. The row compares [x] only. Past the last
 * card, over the new-tab card too, is the end; before the first card is the start.
 */
fun dropPlace(x: Float, y: Float, count: Int, anchor: Int, progress: Float, scroll: Float, stage: Stage): Int =
    (0 until count).minByOrNull { place ->
        val box = cardBox(place, anchor, progress, scroll, stage)
        val dx = (box.left + box.right) / 2 - x
        if (stage.grid == null) kotlin.math.abs(dx) else {
            val dy = (box.top + box.bottom) / 2 - y
            dx * dx + dy * dy
        }
    } ?: 0

/**
 * The middle of a card whose top left corner is at [corner], at [progress]: where a dragged card is, for [dropPlace]. A card
 * is the pane area scaled.
 */
fun cardCentre(corner: Offset, progress: Float, stage: Stage): Offset {
    val size = cardBox(0, 0, progress, 0f, stage)
    return Offset(corner.x + (size.right - size.left) / 2, corner.y + (size.bottom - size.top) / 2)
}

/**
 * The notches one pointer scroll may pan at most, also on a pane shorter than that ([pointerScrollPx]). A wheel's report
 * holds a few notches and the platform's acceleration at most quadruples them, so 32 is past any real turn; at the
 * Velvet's 176 px a notch it is 5,632 px, far below the core's 10,000 rows a pan, where a mouse report's remainder
 * would be left behind.
 */
private const val POINTER_SCROLL_NOTCHES = 32f

/**
 * How far a pane pans for a pointer's scroll of [axis] ([android.view.MotionEvent.AXIS_VSCROLL]: a wheel's notches, or
 * the parts of one a trackpad gives), in px: [factor] px a notch, the platform's own
 * ([android.view.ViewConfiguration.getScaledVerticalScrollFactor]). Positive is the wheel turned away from the user,
 * which shows earlier rows as a finger dragging down does. Parts of a notch stay parts, and the core keeps what is
 * not a row yet until more comes, however late: unseen for a program that takes the mouse and on the alternate
 * screen; in shell history a part under half a row shifts the picture, which springs back once the pane rests, and
 * still counts towards the next row (#554). One scroll pans at most the pane's [height] or [POINTER_SCROLL_NOTCHES]
 * notches, whichever is more: no finger drags further than the screen, and a made-up device's huge value must not
 * leave the core a remainder that outlasts it. A value that is no number moves nothing.
 */
fun pointerScrollPx(axis: Float, factor: Float, height: Float): Float {
    if (!axis.isFinite() || !factor.isFinite()) return 0f
    val limit = maxOf(height, factor * POINTER_SCROLL_NOTCHES).toDouble()
    // In doubles: a huge value is cut to the limit, not turned into no number by the product.
    return (axis.toDouble() * factor).coerceIn(-limit, limit).toFloat()
}

/**
 * What a pane holds back while the finger on it may still be the first of several: a finger
 * is the pane's once it has stayed alone for a moment or lifted alone. Fingers that were
 * joined by others leave nothing in the terminal.
 */
class FirstFinger {
    private enum class Is { Waiting, Alone, Joined }

    private var finger = Is.Alone
    private var dx = 0f
    private var dy = 0f

    fun down() {
        finger = Is.Waiting
        dx = 0f
        dy = 0f
    }

    /** The finger moved: what to move the terminal by now, null while it is held back or not the pane's. */
    fun drag(dx: Float, dy: Float): Pair<Float, Float>? = when (finger) {
        Is.Alone -> dx to dy
        Is.Joined -> null
        Is.Waiting -> {
            this.dx += dx
            this.dy += dy
            null
        }
    }

    /** The finger stayed or lifted alone: its movement so far, null when that was said before. */
    fun alone(): Pair<Float, Float>? {
        if (finger != Is.Waiting) return null
        finger = Is.Alone
        return dx to dy
    }

    /** More fingers came down: the gesture is not the pane's, until the next finger goes down. */
    fun joined() {
        finger = Is.Joined
    }
}

/** Tabs that keep surfaces: the selected one and those around the one in view. */
fun keptTabs(count: Int, selected: Int, centred: Int): Set<Int> =
    ((centred - NEIGHBOURS)..(centred + NEIGHBOURS)).filter { it in 0 until count }.toSet() +
        setOfNotNull(selected.takeIf { it in 0 until count })

/**
 * The places that keep surfaces: the row's [keptTabs] around the centred tab. In the workspace (progress 0) the tab in view
 * is the anchor, in the grid too; once the grid opens, the places whose card at progress 1 overlaps the pane area grown by
 * one row pitch above and below, and [anchor]. Between the two the anchor's page neighbours keep theirs as well.
 */
fun keptPlaces(count: Int, anchor: Int, progress: Float, scroll: Float, stage: Stage): Set<Int> {
    // On the drum the cards around the front keep theirs, and the tab the wheel was opened on.
    if (stage.drum != null) return keptTabs(count, anchor, centredTab(count, anchor, progress, scroll, stage))
    val grid = stage.grid
    if (grid == null) return keptTabs(count, anchor, centredTab(count, anchor, progress, scroll, stage))
    // The workspace shows the anchor's page whatever the layout, and its neighbours are the pages next to it.
    if (progress <= 0f) return keptTabs(count, anchor, anchor)
    val room = stage.measures.grid!!.rowStep
    val cells = (0 until count).filter { place ->
        val box = cardBox(place, anchor, 1f, scroll, stage)
        box.right > 0f && box.left < stage.width && box.bottom > -room && box.top < stage.height + room
    }.toSet() + setOfNotNull(anchor.takeIf { it in 0 until count })
    // On the way between the workspace and the grid the pages next to the anchor's come in from the sides, from cells that
    // can be far out of view (a scrolled grid that closes with no pick): they keep their surfaces until it has opened.
    return if (progress < 1f) cells + keptTabs(count, anchor, anchor) else cells
}

/** What a tab's panes are to the core. */
enum class PaneRole {
    /** Shown: the core takes their terminals and fits them to the panes. */
    Shown,
    /** Drawn, but nothing is taken or sized. */
    Preview,
    /** No surface. */
    Detached,
}

/** Keep an active row on its scroll basis until it is rebased. In the workspace only a
 * local pick or swipe awaiting a change from [lastConfirmed] can override [selected]. */
internal fun displayAnchor(selected: String, lastConfirmed: String?, anchor: String?, rowActive: Boolean): String =
    if (rowActive || selected == lastConfirmed) anchor ?: selected else selected

/**
 * The role of every tab's panes. Only the tab that fills the pane area is shown, and only
 * when it is the selected one: [selected] is the server's tab, [anchor] the index of the
 * tab the row is built around (a tapped card, until the server has selected it). The tabs in [kept] ([keptPlaces]) and the
 * selected one keep their surfaces; the others have none.
 * [closed]: the overview is closed (its progress is 0): from its first frame open every tab is a preview.
 * [pinching]: a pinch that opened the overview still has its fingers down, so the text size
 * may change again.
 */
fun tabRoles(tabs: List<String>, selected: String?, anchor: Int, kept: Set<Int>, closed: Boolean, pinching: Boolean): List<PaneRole> {
    val surfaced = kept + tabs.indexOf(selected)
    return tabs.mapIndexed { index, id ->
        when {
            index !in surfaced -> PaneRole.Detached
            id == selected && index == anchor && closed && !pinching -> PaneRole.Shown
            else -> PaneRole.Preview
        }
    }
}

/** The tab whose panes are shown: its session, its ID and the blocks of the panes it draws (a zoom hides the rest). */
data class ShownTab(val session: String, val tab: String, val blocks: Set<String>)

/**
 * The tab [window] of [session] shown with its drawn panes ([keyboardPaneBlocks]): a pane a zoom
 * hides has no view, so it is no return when the zoom ends. Null for a tab without panes.
 */
internal fun shownTab(session: String, window: WindowInfo): ShownTab? =
    if (tabBlocks(window).isEmpty()) null else ShownTab(session, window.id, keyboardPaneBlocks(window).toSet())

/**
 * Which panes come back to where they were. Looking at the overview and returning to the tab
 * it was opened from (cancelled, reversed, or that tab's own card tapped) is no use of its
 * terminals: the panes that were shown there are shown as they were, and nothing is taken.
 * Another tab, a pane made meanwhile, a pane that was used on the way and another session are
 * shown by the usual rules. One mark belongs to one connection, and a return is used once.
 */
class ReturnMark {
    /** The tab shown at the last step. */
    private var last: ShownTab? = null
    /** The tab the overview was opened from, while no tab is shown. */
    private var from: ShownTab? = null
    private var back: Set<String> = emptySet()

    /**
     * The tab shown now ([shown], null while the overview is open at all) in the selected
     * [session]: the blocks of its panes that came back.
     */
    fun step(shown: ShownTab?, session: String?): Set<String> {
        val before = last
        last = shown
        if (shown == null) {
            if (before != null) from = before
            // Another session meanwhile: the tab it was opened from is not come back to.
            if (from?.session != session) from = null
            back = emptySet()
        } else if (before == null) {
            val opened = from
            from = null
            back = if (opened != null && opened.session == shown.session && opened.tab == shown.tab) opened.blocks intersect shown.blocks
            else emptySet()
        } else if (before.session != shown.session || before.tab != shown.tab) {
            // One tab straight after another: a tab switch.
            back = emptySet()
        } else {
            back = back intersect shown.blocks
        }
        return back
    }

    /** The pane of [block] was used while the overview was open (a pinch changed its text size). */
    fun used(block: String) {
        from = from?.let { it.copy(blocks = it.blocks - block) }
    }

    /**
     * The pane views went away. Behind a [covered] workspace (the sidebar in the panes' place,
     * Settings) the panes are not gone: the overview's way back to the tab it was opened from
     * stays, and drawn again the tab's panes come back as from the overview ([PaneCover] keeps the
     * workspace's own panes the same way). Without a cover (no tab left) nothing is come back to.
     */
    fun interrupted(covered: Boolean) {
        last = null
        back = emptySet()
        // While the overview is open no tab is shown and [from] holds the tab it was opened from.
        if (!covered) from = null
    }
}
