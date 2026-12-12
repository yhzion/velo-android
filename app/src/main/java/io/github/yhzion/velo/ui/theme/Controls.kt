package io.github.yhzion.velo.ui.theme

import androidx.compose.ui.unit.em
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.floor
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay

// The controls of a settings sheet, as the redesign's Controls board draws them: a group and its
// rows, a switch, a slider, a segmented control, a menu button and a key that is chosen or not.
// Each reads the colours of the surface it is on; a number in a comment is the board's, at Medium.

/** The knob of a switch that is on and of a slider: white (Controls board). */
private val Knob = Color.White

/** The shade under a knob, so that it stands off a light track (Controls board: 0 1px 2px black at 40 %). */
private val KnobShade = Color(0x40000000)

/** How far a group's rows keep from its end: 12, so a control's rim lines up with the chevrons (Controls board). */
private val GroupEnd = 12.dp

/** How far a group's rows keep from its start, and where its dividers start: 16 (Controls board). */
private val GroupStart = 16.dp

/** The surface between a slider's knob and the ring of its keyboard focus, and that ring's line (#917). */
private val SliderFocusGap = 2.dp
private val SliderFocusRing = 2.dp

/** The line inside a segmented control's selected cell, which says that the cell is chosen (#917). */
private val SegmentEdge = 1.5.dp

/** The end padding of the group a row is in, which a divider reaches past to the group's border. */
private val LocalGroupEnd = staticCompositionLocalOf { 0.dp }

/** The start padding of the group a row is in, which a row reaches past to the group's border. */
private val LocalGroupStart = staticCompositionLocalOf { 0.dp }

/**
 * A row of a [GroupCard] reaches the group's borders ([groupInset] puts its content back at the
 * group's inset): its tap, its pill and its test bounds span the group, as the boards' rows do.
 * Outside a group it changes nothing.
 */
@Composable
fun Modifier.groupBleed(): Modifier {
    val start = LocalGroupStart.current
    val end = LocalGroupEnd.current
    if (start == 0.dp && end == 0.dp) return this
    return layout { measurable, constraints ->
        if (!constraints.hasBoundedWidth) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        }
        val s = start.roundToPx()
        val e = end.roundToPx()
        val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + s + e, maxWidth = constraints.maxWidth + s + e))
        layout(maxOf(constraints.minWidth, placeable.width - s - e), placeable.height) { placeable.placeRelative(-s, 0) }
    }
}

/** The content of a row that [groupBleed]s: back at the group's inset. */
@Composable
fun Modifier.groupInset(): Modifier {
    val start = LocalGroupStart.current
    val end = LocalGroupEnd.current
    return if (start == 0.dp && end == 0.dp) this else padding(start = start, end = end)
}

/**
 * The heading above a [GroupCard]: the caption's size at Medium weight, secondary (Controls
 * board, a settings group: 13, 500). [first] is the first heading of its page, which has less above it.
 */
@Composable
fun GroupHeader(text: String, modifier: Modifier = Modifier, first: Boolean = false) {
    Text(
        text,
        modifier.fillMaxWidth().padding(start = VeloTheme.medium(4.dp), end = VeloTheme.medium(4.dp), top = VeloTheme.medium(if (first) 12.dp else 20.dp), bottom = VeloTheme.space.s8)
            .lineBox(VeloTheme.type.caption).semantics { heading() },
        style = VeloTheme.type.caption, fontWeight = FontWeight.Medium, color = VeloTheme.surface.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/**
 * A group of rows on the settings sheet: no fill, a border of the group's edge, the group radius
 * (Controls board). The border is the group's boundary, so it stands 3:1 out of the surface
 * (#917); the hairlines between the group's rows stay the divider. Put a [GroupDivider] between
 * two rows.
 */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = VeloTheme.surface
    val shape = rounded(VeloTheme.radii.group)
    val start = VeloTheme.medium(GroupStart)
    val end = VeloTheme.medium(GroupEnd)
    // On the sheet the rows sit inside the border, as the boards' do (their border adds to the group).
    CompositionLocalProvider(LocalGroupEnd provides end, LocalGroupStart provides start) {
        Column(modifier.fillMaxWidth().clip(shape).border(hairline(), c.groupEdge, shape).padding(hairline()).padding(start = start, end = end), content = content)
    }
}

/** The hairline between two rows of a [GroupCard]: from the rows' start to the group's border (Controls board). */
@Composable
fun GroupDivider(
    modifier: Modifier = Modifier,
    /** From border to border, as the line under a saved remote (SetRemotes block). */
    full: Boolean = false,
) {
    val end = LocalGroupEnd.current
    Spacer(
        modifier.then(if (full) Modifier.groupBleed() else Modifier).layout { measurable, constraints ->
            // Reach past the group's end padding to its border; without a width there is no border to reach.
            if (!constraints.hasBoundedWidth) {
                val placeable = measurable.measure(constraints)
                return@layout layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
            }
            val wide = constraints.maxWidth + if (full) 0 else end.roundToPx()
            val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
            layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(0, 0) }
        }.height(hairline()).background(VeloTheme.surface.divider),
    )
}

/**
 * The [VeloSizes.edge] of a group's border and dividers, on whole device pixels and rounded down,
 * as the browser paints a 1 px border (2 device pixels at 420 dpi, not 3). Rounded up, a page of
 * rows would grow a seventh of a dp a line.
 */
@Composable
internal fun hairline(): Dp {
    val density = LocalDensity.current
    return with(density) { floor(VeloTheme.sizes.edge.toPx()).coerceAtLeast(1f).toDp() }
}

/** The test tag `<tag>-<part>` of a row's part, as the redesign's boards name them: `-row`, `-label`, `-switch`. */
internal fun tagged(tag: String?, part: String): Modifier = if (tag != null) Modifier.testTag("$tag-$part") else Modifier

/**
 * One ask to show a setting on its page ([SettingsRoute.setting]): the tag of its row, until the row showed it. Each
 * jump is a new ask, so the same row asked for again is brought into view and marked again, even while it still is.
 */
@Stable
internal class ShownSetting(initial: String?) {
    var tag by mutableStateOf(initial)
        private set

    /** The row is in view and was marked: coming back to the page scrolls nowhere. */
    fun shown() { tag = null }
}

/** The setting its page was opened at, for the rows drawn under it ([Modifier.shownSetting]); null on a page opened at no setting. */
internal val LocalShownSetting = staticCompositionLocalOf<ShownSetting?> { null }

/**
 * The row [tag] names on a page opened at that setting ([SettingsRoute.setting]: a `rex://settings/…` link named a
 * setting Velo has): as the page is drawn it scrolls the row into view, and the row is marked for a moment, as a
 * search result's is. A new ask for the same row starts both again. Any other row, a row without a tag, and every
 * row of a page opened elsewhere keep the modifier they were given.
 */
@Composable
internal fun Modifier.shownSetting(tag: String?): Modifier {
    if (tag == null) return this
    val shown = LocalShownSetting.current?.takeIf { it.tag == tag } ?: return this
    val requester = remember { BringIntoViewRequester() }
    val mark = remember(shown) { Animatable(1f) }
    // Asked once the row has its place: a request before the first layout has no rectangle to bring into view.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(shown, placed) {
        if (!placed) return@LaunchedEffect
        requester.bringIntoView()
        delay(2_000)
        mark.animateTo(0f, tween(1_000))
        shown.shown()
    }
    return this.onGloballyPositioned { if (!placed) placed = true }
        .bringIntoViewRequester(requester).background(VeloTheme.surface.selected.copy(alpha = mark.value))
}

/**
 * A row of a [GroupCard]: [label], and its control at the end. [tag] names its parts for tests
 * (`<tag>-row`, `<tag>-label`). The label takes the room the control leaves, as Appearance's
 * labels do, or with [labelFills] false only its words' width, as Keyboard's. A control that does not fit
 * beside the label (a long segmented control on the folded screen, or at large text) goes
 * under it, at the start. With [saidByControl] the control says the label itself, as a [MenuButton]'s
 * "<label>: <value>" does (#151), so a screen reader skips the label's text and hears the label once (#197).
 * A row that is not [enabled] writes its label in the disabled grey; its control dims itself.
 */
@Composable
fun SettingRow(
    label: String, modifier: Modifier = Modifier, tag: String? = null, labelFills: Boolean = true, saidByControl: Boolean = false,
    enabled: Boolean = true,
    control: @Composable () -> Unit,
) {
    val s = VeloTheme.sizes
    val gapDp = VeloTheme.medium(14.dp)
    Layout(
        content = {
            Text(label, tagged(tag, "label").saidElsewhere(label, saidByControl), style = VeloTheme.type.body,
                color = if (enabled) VeloTheme.surface.text else VeloTheme.surface.disabled)
            Box { control() }
        },
        modifier.groupBleed().shownSetting(tag).then(tagged(tag, "row")).fillMaxWidth().heightIn(min = s.row.coerceAtLeast(MinTouch)).groupInset().padding(vertical = VeloTheme.medium(6.dp)),
    ) { measurables, constraints ->
        val gap = gapDp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val end = measurables[1].measure(loose)
        val wanted = measurables[0].maxIntrinsicWidth(Constraints.Infinity)
        val beside = wanted + gap + end.width <= constraints.maxWidth
        val room = if (beside) max(0, constraints.maxWidth - gap - end.width) else constraints.maxWidth
        val text = measurables[0].measure(loose.copy(minWidth = if (labelFills) room else 0, maxWidth = room))
        val content = if (beside) max(text.height, end.height) else text.height + gap / 2 + end.height
        val height = max(content, constraints.minHeight)
        layout(constraints.maxWidth, height) {
            if (beside) {
                text.placeRelative(0, (height - text.height) / 2)
                end.placeRelative(constraints.maxWidth - end.width, (height - end.height) / 2)
            } else {
                val top = (height - content) / 2
                text.placeRelative(0, top)
                end.placeRelative(0, top + text.height + gap / 2)
            }
        }
    }
}

/**
 * A row that is a switch: [label], an optional [subtitle] under it, and the switch at the end.
 * The whole row takes the tap and says the state, so the switch is found by what it says
 * (Controls board: 60 high, 64 with a second line).
 */
@Composable
fun SwitchRow(
    label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    subtitle: String? = null, enabled: Boolean = true,
    /** Names the parts for tests: `<tag>-row`, `-label`, `-caption` (the subtitle) and `-switch`. */
    tag: String? = null,
    /** A subtitle of more than a line: set at 1.4 of its size, 12 above and below the row's words (Notifications' Stay connected). */
    paragraph: Boolean = false,
    /** The line of a subtitle that may wrap on a narrow phone, where a board sets one (the key bar canvas's SetTyping: 18 at 13); the row keeps its paddings. */
    subtitleLine: TextUnit = TextUnit.Unspecified,
) {
    val c = VeloTheme.surface
    val type = VeloTheme.type
    val padding = when {
        subtitle == null -> 6.dp
        paragraph -> 12.dp
        else -> 10.dp
    }
    Row(
        modifier.groupBleed().shownSetting(tag).then(tagged(tag, "row")).fillMaxWidth().heightIn(min = (if (subtitle != null && !paragraph) VeloTheme.medium(64.dp) else VeloTheme.sizes.row).coerceAtLeast(MinTouch))
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange).groupInset()
            // A switch keeps 16 from the group's border, 4 more than the group's other rows.
            .padding(vertical = VeloTheme.medium(padding)).padding(end = VeloTheme.space.s4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(14.dp)),
    ) {
        // The label and the subtitle are as wide as the wider of them, as the boards set them.
        Box(Modifier.weight(1f)) {
            Column(Modifier.width(IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(3.dp))) {
                Text(label, Modifier.fillMaxWidth().then(tagged(tag, "label")), style = type.body, color = if (enabled) c.text else c.disabled)
                if (subtitle != null) Text(subtitle, Modifier.fillMaxWidth().then(tagged(tag, "caption")),
                    style = if (paragraph) type.caption.paragraph(1.4.em) else if (subtitleLine != TextUnit.Unspecified) type.caption.paragraph(subtitleLine) else type.caption,
                    color = if (enabled) c.secondary else c.disabled)
            }
        }
        VeloSwitch(checked, tagged(tag, "switch"), enabled = enabled)
    }
}

/**
 * A row that opens a page: [title], its current [value] in the secondary colour, anything in
 * [trailing] (a state, a dot), and a chevron (Controls board, sample-row-navigation).
 */
@Composable
fun NavigationRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, value: String? = null, subtitle: String? = null,
    enabled: Boolean = true,
    /** Names the parts for tests: `<tag>-row`, `-label` and `-value`. */
    tag: String? = null,
    /** Between the parts: 12, or 10 where a row has more to show (About). */
    spacing: Dp = VeloTheme.space.s12,
    /** At the end: the chevron, or [Icons.AutoMirrored.Filled.OpenInNew] for a row that leaves the app. */
    icon: ImageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
    /** What a screen reader says in place of [title], such as "Edit <macro>"; the title is then not said too (#443). */
    contentDescription: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = VeloTheme.surface
    val type = VeloTheme.type
    Row(
        modifier.groupBleed().shownSetting(tag).then(tagged(tag, "row")).fillMaxWidth().heightIn(min = VeloTheme.sizes.row.coerceAtLeast(MinTouch)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .groupInset().padding(vertical = VeloTheme.medium(6.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(3.dp))) {
            Text(title, Modifier.fillMaxWidth().then(tagged(tag, "label")).saidBy(contentDescription), style = type.body, color = if (enabled) c.text else c.disabled, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = type.caption, color = c.secondary)
        }
        if (value != null) Text(value, tagged(tag, "value"), style = type.value, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) trailing()
        Icon(icon, null, Modifier.size(VeloTheme.space.s16), tint = c.secondary)
    }
}

/**
 * A row that does something rather than open a page: an icon and words in the accent (Controls board, sample-row-action: Add Remote…).
 * A page opened at it ([Modifier.shownSetting]) brings it into view and marks it, as it does a setting's row.
 */
@Composable
fun ActionRow(
    text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    /** The row's test tag; it spans the group, as the row does. Its words are `<tag>-label`. */
    tag: String? = null,
) {
    val c = VeloTheme.surface
    val color = if (enabled) c.accent else c.disabled
    Row(
        modifier.groupBleed().shownSetting(tag).then(if (tag != null) Modifier.testTag(tag) else Modifier).fillMaxWidth()
            .heightIn(min = VeloTheme.medium(56.dp).coerceAtLeast(MinTouch)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).groupInset(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(14.dp)),
    ) {
        Icon(icon, null, Modifier.size(VeloTheme.medium(22.dp)), tint = color)
        Text(text, tagged(tag, "label"), style = VeloTheme.type.bodyStrong, color = color)
    }
}

/**
 * A switch, drawn only: the row it is in takes the tap and says the state ([SwitchRow]). On,
 * its track is the accent and its knob white; off, the selected glass and a grey knob; when it
 * cannot be used, plain glass and the disabled grey (Controls board).
 */
@Composable
fun VeloSwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val offKnob = VeloTheme.colors.textOnRaised
    val on by animateFloatAsState(if (checked) 1f else 0f, tween(SwitchMillis), label = "Switch")
    Box(
        modifier.size(s.switchWidth, s.switchHeight).drawBehind {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(if (enabled) lerp(c.glassSelected, c.accent, on) else c.glass, cornerRadius = round)
            val radius = size.height / 2 - s.switchInset.toPx()
            val centre = Offset(size.height / 2 + on * (size.width - size.height), size.height / 2)
            if (enabled) drawCircle(KnobShade, radius, centre.copy(y = centre.y + density))
            drawCircle(if (enabled) lerp(offKnob, Knob, on) else c.disabled, radius, centre)
        },
    )
}

private const val SwitchMillis = 120

/** The share of a slider's travel at [x] of a track [width] wide, whose knob stays [inset] inside each end. */
fun sliderFraction(x: Float, width: Float, inset: Float): Float {
    val travel = width - 2 * inset
    return if (travel <= 0f) 0f else ((x - inset) / travel).coerceIn(0f, 1f)
}

/**
 * The value at [fraction] of [range], moved to the nearest stop: the two ends and [steps]
 * values evenly between them. Without steps every value of the range is one.
 */
fun sliderValue(fraction: Float, range: ClosedFloatingPointRange<Float>, steps: Int): Float {
    val f = fraction.coerceIn(0f, 1f)
    val stops = steps + 1
    val at = if (steps > 0) (f * stops).roundToInt() / stops.toFloat() else f
    return range.start + at * (range.endInclusive - range.start)
}

/** A slider with [steps] ticks when a finger moves it [from] one stop [to] another; without steps there is no stop to feel. */
fun sliderTicks(steps: Int, from: Float, to: Float): Boolean = steps > 0 && from != to

/**
 * A slider: a glass track, filled with the accent up to a white knob. A tap or a drag along
 * it sets the value; the left and right keys and a screen reader's own actions move it one
 * stop. [onValueChangeFinished] is called when a tap, a drag or such a step is over.
 * With [steps], a finger feels each stop it moves the knob to ([sliderTicks]).
 * While it has the keyboard's focus, a ring of the accent stands 2 off the knob (#917).
 */
@Composable
fun VeloSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null,
    /** A track that shows the range itself (the custom colour's hue): these colours from the knob's first stop to its last, thicker, with no filled part. */
    trackColors: List<Color>? = null,
    /** A colour in the knob, inside its white rim: what the value stands for. */
    knobColor: Color? = null,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val span = valueRange.endInclusive - valueRange.start
    val fraction = if (span > 0f) ((value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val current by rememberUpdatedState(value)
    val feel = rememberFeel()
    // Read where the ring is drawn, so a focus that comes or goes redraws the slider and composes nothing.
    var focused by remember { mutableStateOf(false) }
    // One stop, or a twentieth of the range where there are none: what a key or a screen reader moves by.
    val step = if (steps > 0) span / (steps + 1) else span / 20
    fun moveTo(target: Float): Boolean {
        val next = sliderValue(if (span > 0f) (target - valueRange.start) / span else 0f, valueRange, steps)
        if (next == current) return false
        change(next)
        finished?.invoke()
        return true
    }
    Box(
        modifier.height(s.control)
            // Before the focus target further along this chain: this node is told when the target takes and loses the focus.
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(valueRange), valueRange, steps)
                setProgress { moveTo(it) }
            }
            // The keys are read around the focus target: placed before it, this node is its parent.
            .onKeyEvent {
                if (it.type != KeyEventType.KeyDown) false
                else when (it.key) {
                    Key.DirectionLeft -> moveTo(current - step)
                    Key.DirectionRight -> moveTo(current + step)
                    else -> false
                }
            }
            .focusable()
            .pointerInput(valueRange, steps, s.sliderKnob) {
                val inset = s.sliderKnob.toPx() / 2
                detectTapGestures { at ->
                    val next = sliderValue(sliderFraction(at.x, size.width.toFloat(), inset), valueRange, steps)
                    if (sliderTicks(steps, current, next)) feel(Feel.Step)
                    change(next)
                    finished?.invoke()
                }
            }
            .pointerInput(valueRange, steps, s.sliderKnob) {
                val inset = s.sliderKnob.toPx() / 2
                // The stop last felt: a drag's moves come faster than the value comes back as [current].
                var felt = current
                fun dragTo(x: Float) {
                    val next = sliderValue(sliderFraction(x, size.width.toFloat(), inset), valueRange, steps)
                    if (sliderTicks(steps, felt, next)) feel(Feel.Step)
                    felt = next
                    change(next)
                }
                // A drag along the track only: one across it stays the list's own scroll.
                detectHorizontalDragGestures(
                    onDragStart = { at -> felt = current; dragTo(at.x) },
                    onDragEnd = { finished?.invoke() },
                    onDragCancel = { finished?.invoke() },
                ) { pointer, _ ->
                    pointer.consume()
                    dragTo(pointer.position.x)
                }
            }
            .drawBehind {
                val knob = s.sliderKnob.toPx()
                val track = s.sliderTrack.toPx() * (if (trackColors != null) 3 else 1)
                val y = size.height / 2
                val start = knob / 2
                val travel = max(0f, size.width - knob)
                val round = CornerRadius(track / 2)
                // The colours span the knob's travel, so the colour under the knob is the one it stands for.
                if (trackColors != null) drawRoundRect(Brush.horizontalGradient(trackColors, start, start + travel), Offset(start, y - track / 2), Size(travel, track), round)
                else {
                    drawRoundRect(c.glassSelected, Offset(start, y - track / 2), Size(travel, track), round)
                    drawRoundRect(c.accent, Offset(start, y - track / 2), Size(travel * fraction, track), round)
                }
                val centre = Offset(start + travel * fraction, y)
                drawCircle(KnobShade, knob / 2, centre.copy(y = y + density))
                drawCircle(Knob, knob / 2, centre)
                if (knobColor != null) drawCircle(knobColor, knob / 2 - s.switchInset.toPx() * 2, centre)
                // The ring stands off the knob on the surface between them, so it is read against the surface and not against the knob's white.
                if (focused) drawCircle(c.accent, radius = knob / 2 + (SliderFocusGap + SliderFocusRing / 2).toPx(), center = centre, style = Stroke(SliderFocusRing.toPx()))
            },
    )
}


/**
 * One choice of a few (Controls board, sample-segmented): a glass track with an even rim whose
 * selected cell is the lighter glass, ringed with the selected edge (#917). Whole choices wrap instead of abbreviating their names.
 * The whole height of the track takes a cell's tap; the lighter cell is drawn inside it.
 * [optionTag] gives each cell its test tag, such as `appearance-size-medium`; the control's
 * own is set on [modifier]. A choice that is [marked] has a dot of the accent before its words (the key bar's layout
 * this screen uses); the dot says nothing, so the caller says in words what it marks. A control that is not [enabled]
 * takes no tap and is drawn whole at [DimmedControlAlpha], its choice still shown.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> VeloSegmented(
    options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, optionTag: ((T) -> String)? = null,
    /** The room at each side of a cell's words: 12, or more where the words are short (Row, Grid: 14). */
    cellPadding: Dp = VeloTheme.space.s12,
    /** When true, the cells share the width the control is given (a filter as wide as its page). */
    stretch: Boolean = false,
    marked: (T) -> Boolean = { false },
    enabled: Boolean = true,
    onPick: (T) -> Unit,
) {
    fun tag(option: T) = if (optionTag != null) Modifier.testTag(optionTag(option)) else Modifier
    // The pill radius is half the track's height: one line reads as a capsule, two as a rounded box.
    FlowRow(modifier.then(if (enabled) Modifier else Modifier.alpha(DimmedControlAlpha)).glassControl(rounded(VeloTheme.radii.pill)).selectableGroup()
        .padding(horizontal = VeloTheme.sizes.cellInset)) {
        for (option in options) {
            // A cell whose words wrap to two lines makes its row taller: the cells beside it are as tall, so that the row keeps one height.
            // Only where the cells stretch, which share the width by weight anyway. A cell that fills its row is given its
            // place on a row by its longest word, not by its width: two long names then share a row, and the second is broken inside its words.
            SegmentCell(label(option), option == selected, if (stretch) Modifier.weight(1f).fillMaxRowHeight() else Modifier, tag(option), cellPadding, marked(option), enabled) { onPick(option) }
        }
    }
}

/** How much of a control with a fill of its own is drawn while it cannot be used (the key bar canvas's SetTyping: 40%, as a paused key bar). */
const val DimmedControlAlpha = 0.4f

/**
 * One cell of a segmented control: the tap takes its whole height, the lighter glass is drawn
 * [VeloSizes.cellInset] inside it, ringed with the selected edge where the lighter glass alone is
 * too faint to say which cell is chosen (#917). [tag] names the drawn cell, inside the track's rim.
 * The radio button carries its name, and its words are hidden: a screen reader skips the words of
 * a child it does not see, so a cell half under the page's header was said with no name (#203).
 * Words too long for one line wrap to a second, and the cell grows to hold them; a third line is cut off with an ellipsis.
 */
@Composable
private fun SegmentCell(
    text: String, current: Boolean, modifier: Modifier, tag: Modifier = Modifier, padding: Dp = VeloTheme.space.s12, marked: Boolean = false,
    enabled: Boolean = true, onClick: () -> Unit,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Box(
        modifier.heightIn(min = s.control).selectable(current, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = text }.padding(vertical = s.cellInset),
        contentAlignment = Alignment.Center,
    ) {
        // A node of its own: a tag on the selectable node would take that node's bounds, the whole height.
        Box(
            Modifier.matchParentSize().then(tag).clip(Capsule).background(if (current) c.glassSelected else Color.Transparent)
                // The lighter glass alone is 1.4 over the track: the edge inside it says the cell is chosen, 5.9 over the track (#917).
                .then(if (current) Modifier.border(SegmentEdge, c.selectedEdge, Capsule) else Modifier),
        )
        Row(Modifier.padding(horizontal = padding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SegmentMark)) {
            if (marked) Box(Modifier.testTag(SegmentMarkTag).size(SegmentMark).clip(Capsule).background(c.accent))
            Text(
                text, Modifier.saidBy(text), style = VeloTheme.type.control, fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                color = if (current) c.onGlass else c.secondary, maxLines = 2, softWrap = true, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
        }
    }
}

/** The dot of a marked choice of a [VeloSegmented], and its room before the words (the key bar canvas's Layout switch: 6 and 6). */
internal val SegmentMark = 6.dp

/** The test tag of a marked choice's dot ([VeloSegmented]). */
internal const val SegmentMarkTag = "segment-mark"

/**
 * Hides visible words from a screen reader when [description], set on the control around them, says
 * them already: Compose gives a merging control's description as a child beside its texts, so a
 * service would say both (#134, #148). The words stay in the semantics tree for tests. Use only
 * inside a focusable or merging control; for words beside a separate control use [saidElsewhere] (#336).
 */
fun Modifier.saidBy(description: String?): Modifier = if (description == null) this else semantics { hideFromAccessibility() }

/**
 * Visible words kept on a [saidElsewhere] node for fidelity capture while hidden from a screen
 * reader: Compose does not export custom semantics keys to `AccessibilityNodeInfo`, so TalkBack
 * still sees no text (#336).
 */
val ShownText = SemanticsPropertyKey<String>("ShownText")

/**
 * Hides standalone visible words from a screen reader when another control beside them says the same
 * words (#197, #200, #230). Unlike [saidBy], this clears the node's text semantics too: Compose
 * keeps `text` on a `hideFromAccessibility()` node, and TalkBack's `hasNonActionableSpeakingChildren`
 * falls back to invisible non-actionable children with text, turning an enclosing `ScrollView` child
 * into an out-of-order focus stop that scrolls the page to the bottom (#336). [words] stays on the
 * node under [ShownText] for fidelity capture. Place after any `testTag` so the tag stays on the node.
 */
fun Modifier.saidElsewhere(words: String, hidden: Boolean = true): Modifier =
    if (!hidden) this else clearAndSetSemantics {
        hideFromAccessibility()
        this[ShownText] = words
    }

/**
 * A button that opens a menu of choices ([SelectMenu]) and shows the current one: a glass pill
 * with a chevron (Controls board, sample-menu-button: 44 high, kept at the least touch target).
 * [contentDescription] says what the choice is for and the choice, as "Sound: Attention" (#151); a
 * screen reader says it in place of the shown choice.
 */
@Composable
fun MenuButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentDescription: String? = null,
    /** The test tag of the drawn pill, inside the least touch target. */
    tag: String? = null,
    /** The 40 high pill of a row that holds a switch too, such as an alert's sound; Compose still takes a touch 48 high. */
    small: Boolean = false,
) {
    val c = VeloTheme.surface
    Row(
        modifier.minimumInteractiveComponentSize().then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .heightIn(min = VeloTheme.medium(if (small) 40.dp else 44.dp)).glassControl(Capsule)
            .clickable(enabled = enabled, role = Role.DropdownList, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(start = VeloTheme.medium(if (small) 14.dp else 16.dp), end = VeloTheme.medium(if (small) 10.dp else 12.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(if (small) 4.dp else 6.dp)),
    ) {
        Text(text, Modifier.saidBy(contentDescription), style = if (small) textAt(14f) else VeloTheme.type.value, color = if (enabled) c.onGlass else c.disabled,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(VeloTheme.medium(if (small) 14.dp else 16.dp)), tint = c.secondary)
    }
}

/**
 * The round button that closes a sheet: glass with a light line along its top (the redesign's
 * settings header, 48). [small] is the plain glass disc of a page's header, 44 (the settings
 * sheet's and a page's header); a touch still finds it 48 wide, as Compose widens a small target.
 * A [rim] of 0–1 draws an arc of that share of the disc's rim, beside the light line: what the
 * button's notice stands for draining (#879), which adds nothing to the row around it.
 */
@Composable
fun CloseButton(onClick: () -> Unit, modifier: Modifier = Modifier, contentDescription: String = "Close", small: Boolean = false,
    rim: Float? = null) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Box(
        modifier.size(if (small) VeloTheme.medium(44.dp).coerceAtLeast(MinKey) else s.control).clip(Capsule)
            .drawBehind {
                // A line along the top: the rim, with the fill drawn over it one line lower.
                if (!small) drawCircle(c.glassEdge)
                drawCircle(c.glass, center = if (small) center else center.copy(y = center.y + s.edge.toPx()))
                if (rim != null) {
                    val inset = 2.dp.toPx()
                    drawArc(c.onGlass.copy(alpha = 0.6f), startAngle = -90f, sweepAngle = 360f * rim.coerceIn(0f, 1f),
                        useCenter = false,
                        topLeft = Offset(inset, inset), size = Size(size.width - inset * 2, size.height - inset * 2),
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                }
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Default.Close, contentDescription, Modifier.size(if (small) VeloTheme.medium(18.dp) else VeloTheme.space.s20), tint = c.onGlass) }
}

