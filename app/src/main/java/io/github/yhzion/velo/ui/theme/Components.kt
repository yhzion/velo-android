package io.github.yhzion.velo.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.KeyLegend
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The controls and rows the screens are built from. Each reads the colours of the surface it is
// on (VeloTheme.surface), so the same row is right in the dark sidebar and in a light dialog.
// docs/design-tokens.md lists, for each, what it replaces.

/**
 * A round glass button that holds one icon. [selected] is the on state of a toggle. With [onLongClick] a long press
 * calls it, and assistive services name it [onLongClickLabel]; without it the button is a plain click. The long
 * press makes no haptic of its own: [onLongClick] gives what the haptics setting allows.
 */
@Composable
fun GlassIconButton(
    icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, selected: Boolean = false, onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Box(
        modifier.size(s.control).glass(Capsule, selected)
            .then(if (onLongClick == null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                // The long press feels what its caller makes it feel (the haptics setting): no buzz of its own.
                else Modifier.combinedClickable(enabled = enabled, role = Role.Button, onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick, hapticFeedbackEnabled = false, onClick = onClick))
            .semantics { if (selected) this.selected = true },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription, Modifier.size(s.icon), tint = if (enabled) c.onGlass else c.disabled) }
}

/**
 * A [GlassIconButton] that is an on/off switch: assistive services read [contentDescription] as its
 * name and [checked] as its state, and a tap asks for the other state ([onCheckedChange]). The icon
 * itself says the state to the eye, so the glass stays as it is.
 */
@Composable
fun GlassIconSwitch(
    icon: ImageVector, contentDescription: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Box(
        modifier.size(s.control).glass(Capsule).toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription, Modifier.size(s.icon), tint = c.onGlass) }
}

private val LocalCapsuleVertical = staticCompositionLocalOf { false }

/**
 * One glass capsule that holds several icons ([CapsuleIcon]), side by side or, [vertical], one under
 * the other. Its round controls keep the same distance from its ends as from its sides (Sidebar
 * board, sidebar-actions: 2 around 48).
 */
@Composable
fun GlassCapsule(modifier: Modifier = Modifier, vertical: Boolean = false, content: @Composable () -> Unit) {
    val thickness = VeloTheme.sizes.capsule
    val end = ((thickness - VeloTheme.sizes.control) / 2).coerceAtLeast(0.dp)
    CompositionLocalProvider(LocalCapsuleVertical provides vertical) {
        if (vertical) Column(modifier.width(thickness).glass().padding(vertical = end), horizontalAlignment = Alignment.CenterHorizontally) { content() }
        else Row(modifier.height(thickness).glass().padding(horizontal = end), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

/**
 * An icon inside a [GlassCapsule]: a round control (Sidebar board, 48). [selected] fills its cell;
 * [badge] puts the raised accent dot on its corner ([AttentionBadge]; [badgeModifier] goes on the
 * dot). [stateDescription] says a toggle's state aloud.
 */
@Composable
fun CapsuleIcon(
    icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, selected: Boolean = false, badge: Boolean = false,
) = CapsuleIcon(rememberVectorPainter(icon), contentDescription, onClick, modifier, enabled, selected, badge)

/** A [CapsuleIcon] whose icon is a drawable: the toolbar's own eye, gear and command glyphs. */
@Composable
fun CapsuleIcon(
    icon: Painter, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, selected: Boolean = false, badge: Boolean = false, stateDescription: String? = null,
    badgeModifier: Modifier = Modifier,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Box(
        modifier.size(s.control).clip(Capsule)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                if (selected) this.selected = true
                if (stateDescription != null) this.stateDescription = stateDescription
            },
    ) {
        // The selected cell stays a little inside the control, as a segmented track's cell does.
        Box(Modifier.matchParentSize().padding(s.cellInset).clip(Capsule).background(if (selected) c.glassSelected else Color.Transparent),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription, Modifier.size(s.icon), tint = if (enabled) c.onGlass else c.disabled)
        }
        // The dot 9 in from the control's top right (Sidebar board, update-dot).
        val inset = VeloTheme.medium(9.dp)
        if (badge) AttentionBadge(c.accent, Modifier.align(Alignment.TopEnd).offset(x = -inset, y = inset).then(badgeModifier).size(s.dot), ring = c.glass)
    }
}

/**
 * The update dot (Controls board, sample-update-dot): a dot of [tint] in a ring of [ring], the
 * colour of what it sits on, so that it reads as a dot where it overlaps an edge. [modifier]
 * sizes the dot (`VeloTheme.sizes.dot`); the ring is drawn outside it.
 */
@Composable
fun AttentionBadge(tint: Color, modifier: Modifier = Modifier, ring: Color = VeloTheme.surface.surface) {
    val width = VeloTheme.medium(2.dp)
    Canvas(modifier) {
        drawCircle(ring, size.minDimension / 2 + width.toPx())
        drawCircle(tint)
    }
}

/**
 * A full-width row of a list: [leading], the [title] with an optional [subtitle] under it, and
 * [trailing]. The selected row has the pill behind it. The list gives the rows their inset
 * from its edge (`VeloTheme.sizes.rowInset`); a row adds nothing outside its pill.
 * [dimmed] draws the title as secondary text: a remote that is offline, a tab that is not the current one.
 * [titleFont] draws the title and subtitle in another family: a font list shows each font in itself.
 * [titleContent] draws in the title's place (a tab's report that alternates with its name); it
 * must keep to the title's one line. A screen reader still reads [title], not what it draws.
 * The row carries [title] as its description and the drawn title is hidden: a screen reader skips the words of a
 * child it does not see, so a row half under the sidebar's Filter field was said "unlabeled" (#202, as #203).
 * [minHeight] is the row's least height: a settings row's unless given (`sizes.tabRow` for a tab's row).
 */
@Composable
fun ListRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    subtitle: String? = null, selected: Boolean = false, enabled: Boolean = true, dimmed: Boolean = false, strong: Boolean = false,
    onClickLabel: String? = null, onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null,
    titleFont: FontFamily? = null, titleContent: (@Composable () -> Unit)? = null, minHeight: Dp = VeloTheme.sizes.row,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val type = VeloTheme.type
    Row(
        modifier.fillMaxWidth().heightIn(min = minHeight.coerceAtLeast(MinTouch)).clip(Capsule)
            .background(if (selected) c.selected else Color.Transparent)
            .combinedClickable(enabled = enabled, onClickLabel = onClickLabel, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick)
            .semantics { contentDescription = title; if (selected) this.selected = true }
            .padding(horizontal = s.rowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(s.rowGap))
        }
        Column(Modifier.weight(1f)) {
            if (titleContent != null) Box(Modifier.clearAndSetSemantics { text = AnnotatedString(title); hideFromAccessibility() }) { titleContent() }
            else Text(title, Modifier.saidBy(title), style = if (strong) type.bodyStrong else type.body, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (!enabled) c.disabled else if (dimmed) c.secondary else c.text, fontFamily = titleFont)
            if (subtitle != null) Text(subtitle, style = type.caption, color = if (enabled) c.secondary else c.disabled, maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontFamily = titleFont)
        }
        if (trailing != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(s.rowGap / 2)) { trailing() }
    }
}

/** A small round button inside a row or a header: its "…", its chevron, its "+". The touch target is the control size. */
@Composable
fun RowIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = VeloTheme.surface
    Box(modifier.size(VeloTheme.sizes.control).clip(Capsule).clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription, Modifier.size(VeloTheme.sizes.iconSmall), tint = if (enabled) c.secondary else c.disabled)
    }
}

/** The heading of a group of rows in the sidebar: a session's name, with the group's own buttons at its end ([RowIconButton]) (Sidebar board). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onClickLabel: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    val s = VeloTheme.sizes
    Row(
        modifier.fillMaxWidth().height(s.sectionHeader).clip(Capsule)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .padding(start = s.rowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = VeloTheme.type.header, color = VeloTheme.colors.textOnRaised, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) trailing()
    }
}

/** What a [StatusMark] says. */
enum class Status { Ok, Warning, Danger, Active, Off }

/** The colour a [StatusMark] of [status] is drawn in. */
@Composable
fun statusColor(status: Status): Color = statusColor(status, VeloTheme.surface)

/**
 * A state, shown and not tappable: a dot, or [icon] in the state's colour. [contentDescription]
 * says the state in words ("Connected"); it is all a screen reader gets.
 */
@Composable
fun StatusMark(status: Status, contentDescription: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val color = statusColor(status)
    if (icon != null) Icon(icon, contentDescription, modifier.size(VeloTheme.sizes.iconSmall), tint = color)
    else Box(modifier.size(VeloTheme.sizes.mark).clip(Capsule).background(color).semantics { this.contentDescription = contentDescription })
}

/**
 * A key on the key bar (KeyBar board), as a touch bar draws it (#142). [label] names the key, not
 * the glyph drawn on it. The key takes the taps in all the room its bar gives it; its cap stands in
 * that room inside [capInsets]: a rectangle of the glass rounded by [radius], `sizes.keyCap` high,
 * at least `sizes.key` wide and as wide as its label with [KeyLegendPadding] on each side. On its
 * own the key is as large as that cap and its insets. The cap is a step lighter while a finger holds it or while it has the
 * keyboard's focus, and filled with the accent while [armed] (a modifier the next key takes).
 * [capModifier] goes on the cap. A key that is not [enabled] keeps its glass, draws its label in
 * the disabled colour and takes no tap. With [holdRepeat], a hold sends [onClick] at the
 * long-press timeout, then [onRepeat] until release or cancellation.
 */
@Composable
fun KeyCap(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    armed: Boolean = false, contentDescription: String? = null, enabled: Boolean = true,
    holdRepeat: Boolean = false, onRepeat: () -> Unit = onClick,
    capInsets: PaddingValues = PaddingValues(), capModifier: Modifier = Modifier,
    radius: Dp = keyCapRadius(VeloTheme.radii.pane),
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val lit = armed && enabled
    val presses = remember { MutableInteractionSource() }
    val pressed by presses.collectIsPressedAsState()
    // Without a ripple, the cap shows the keyboard's focus as it shows a press.
    val focused by presses.collectIsFocusedAsState()
    val fill = when {
        lit -> c.accent
        (pressed || focused) && enabled -> c.glassSelected
        else -> c.glass
    }
    val color = if (!enabled) c.disabled else if (lit) c.onAccent else c.onGlass
    Box(
        modifier.width(IntrinsicSize.Max)
            // The cap's change of colour shows the press, in place of a ripple.
            .clickable(presses, indication = null, enabled = enabled, role = Role.Button) { if (enabled) onClick() }
            .then(if (enabled && holdRepeat) repeatKeyPress(label, presses, onClick, onRepeat) else Modifier)
            .semantics { if (lit) selected = true; this.contentDescription = contentDescription ?: label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.padding(capInsets).then(capModifier).fillMaxWidth().widthIn(min = s.key).height(s.keyCap)
                .clip(rounded(radius)).background(fill),
            contentAlignment = Alignment.Center,
        ) {
            // A cap the bar narrowed below its label's room keeps the label whole: it takes the padding.
            KeyLegend(label, color, Modifier.wrapContentWidth(unbounded = true).padding(horizontal = VeloTheme.medium(KeyLegendPadding)))
        }
    }
}

/** The room on each side of a key's label inside its cap, at Medium; the key bar takes it back before it scrolls. */
internal val KeyLegendPadding = 4.dp

private const val KeyRepeatIntervalMillis = 60L

// Inside clickable: own the pointer down/up, leaving accessibility and keyboard clicks to clickable.
// It tells [presses] of the press itself, as clickable would, so the cap lights while it is held.
@Composable
private fun repeatKeyPress(label: String, presses: MutableInteractionSource, onClick: () -> Unit, onRepeat: () -> Unit): Modifier {
    val click by rememberUpdatedState(onClick)
    val repeat by rememberUpdatedState(onRepeat)
    return Modifier.pointerInput(label) {
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                down.consume()
                val press = PressInteraction.Press(down.position)
                presses.tryEmit(press)
                var held = false
                var released = false
                val timer = launch {
                    delay(viewConfiguration.longPressTimeoutMillis)
                    held = true
                    click()
                    while (true) {
                        delay(KeyRepeatIntervalMillis)
                        repeat()
                    }
                }
                try {
                    // Do not consume movement: a parent scroll cancels both the tap and the timer.
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    up.consume()
                    released = true
                    if (!held) click()
                } finally {
                    timer.cancel()
                    presses.tryEmit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                }
            }
        }
    }
}

/** A key's cap on a strip rounded by [strip]: one gap less, so that the cap's curve runs beside the strip's (#218). */
@Composable
@ReadOnlyComposable
fun keyCapRadius(strip: Dp): Dp = (strip - VeloTheme.sizes.keyGap).coerceAtLeast(0.dp)

/**
 * The strip the keys sit on: chrome, rounded by [radius], the pane card's (#218), and at least
 * `sizes.keyBar` high. The keys bring their own room to its edges ([io.github.yhzion.velo.ui.KeyBar]).
 */
@Composable
fun KeyStrip(modifier: Modifier = Modifier, radius: Dp = VeloTheme.radii.pane, content: @Composable RowScope.() -> Unit) {
    val chrome = VeloTheme.colors.chrome
    val s = VeloTheme.sizes
    VeloSurface(chrome) {
        Row(modifier.fillMaxWidth().heightIn(min = s.keyBar).clip(rounded(radius)).background(chrome.surface),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/**
 * How a [VeloButton] weighs (Controls board): the one action of its place, an action among
 * others, one that destroys something, or a word that acts as a link. A screen has one primary
 * button at most.
 */
enum class ButtonKind { Primary, Secondary, Destructive, Text }

/**
 * A button (Controls board): [ButtonKind.Primary] is filled with the accent; [ButtonKind.Secondary]
 * is glass with a rim; [ButtonKind.Destructive] is a rim of the red with red words; [ButtonKind.Text]
 * is the accent's words alone. A button that is not [enabled] is the selected fill with grey words.
 * [small] is the 40 high button of a list row, such as Connect; [row] the 44 high one at the end of
 * a settings row, such as Edit order. [icon] goes before the words, or
 * after them with [iconAtEnd] (a link that leaves the app). Every button keeps the least touch target.
 */
@Composable
fun VeloButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Secondary, enabled: Boolean = true,
    small: Boolean = false, icon: Painter? = null, iconAtEnd: Boolean = false, row: Boolean = false,
    /** A [ButtonKind.Text] button's words in the red, for one that removes (an imported key's Remove). */
    danger: Boolean = false,
    /** The test tag of the drawn button, inside the least touch target. */
    tag: String? = null,
    /** What a screen reader says in place of [text], such as which key Copy copies. */
    contentDescription: String? = null,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val type = VeloTheme.type
    val words = kind == ButtonKind.Text
    val frame = when {
        words -> Modifier
        !enabled -> Modifier.clip(Capsule).background(c.selected)
        kind == ButtonKind.Primary -> Modifier.clip(Capsule).background(c.accent)
        kind == ButtonKind.Secondary -> Modifier.glassControl(Capsule)
        else -> Modifier.clip(Capsule).border(s.edge, c.danger.copy(alpha = 0.5f), Capsule)
    }
    val label = when {
        !enabled -> c.disabled
        kind == ButtonKind.Primary -> c.onAccent
        kind == ButtonKind.Secondary -> c.onGlass
        kind == ButtonKind.Destructive || danger -> c.dangerText
        else -> c.accent
    }
    val height = when {
        words || row -> VeloTheme.medium(44.dp)
        small -> VeloTheme.medium(40.dp)
        else -> s.control
    }
    val style = (if (words || small || row) type.value else type.body)
        .copy(fontWeight = if (kind == ButtonKind.Primary) FontWeight.SemiBold else FontWeight.Medium)
    val padding = when {
        // Words at the end of a settings row keep 12 at their sides (Rename); beside a status, 8 (Check for updates).
        words -> if (row) VeloTheme.space.s12 else VeloTheme.space.s8
        small || row -> VeloTheme.medium(18.dp)
        else -> VeloTheme.space.s20
    }
    // The caller's modifier goes inside the least touch target: a small button's box (its test tag, its semantics) is
    // the button drawn, 40 high, while the row still gives it 48 to take a tap. Words alone and row buttons are as tall
    // as the boards draw them, 44: Compose's hit testing still takes a touch 48 wide around them.
    Row(
        (if (words || row) Modifier else Modifier.minimumInteractiveComponentSize()).then(modifier)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .heightIn(min = height).then(frame)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(horizontal = padding, vertical = VeloTheme.space.s4),
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null && !iconAtEnd) Icon(icon, null, Modifier.size(VeloTheme.medium(18.dp)), tint = label)
        // Large text wraps to a second line instead of losing its end; the button grows to hold it.
        Text(text, Modifier.saidBy(contentDescription), style = style, color = label, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        if (icon != null && iconAtEnd) Icon(icon, null, Modifier.size(VeloTheme.space.s16), tint = label)
    }
}

/**
 * A state in words, on a tint of its colour, with its dot (Controls board, sample-state-chip:
 * Connected). It takes no tap; a screen reader reads [text].
 */
@Composable
fun StateChip(text: String, status: Status, modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    val tint = statusColor(status, c)
    Row(
        modifier.clip(Capsule).background(tint.copy(alpha = 0.12f)).padding(horizontal = VeloTheme.medium(10.dp), vertical = VeloTheme.medium(6.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(6.dp)),
    ) {
        Box(Modifier.size(VeloTheme.medium(7.dp)).clip(Capsule).background(tint))
        Text(text, style = VeloTheme.type.caption, color = stateChipText(status, tint, c), maxLines = 1)
    }
}

/** The green of a chip's words (Controls board); the other states' words are their colour lightened as much. */
private val OkChipText = Color(0xFF7EE29A)

private fun stateChipText(status: Status, tint: Color, c: SurfaceColors): Color = when (status) {
    Status.Ok -> OkChipText
    Status.Off -> c.secondary
    else -> lerp(tint, Color.White, 0.4f)
}

private fun statusColor(status: Status, c: SurfaceColors): Color = when (status) {
    Status.Ok -> c.ok
    Status.Warning -> c.warning
    Status.Danger -> c.danger
    Status.Active -> c.accent
    Status.Off -> c.secondary
}

/** A short name on glass, such as a license's (Controls board, sample-license-badge: Apache-2.0). */
@Composable
fun TagBadge(text: String, modifier: Modifier = Modifier) {
    val type = VeloTheme.type
    Text(
        text, modifier.clip(rounded(VeloTheme.radii.badge)).background(VeloTheme.surface.glass)
            .padding(horizontal = VeloTheme.medium(9.dp), vertical = VeloTheme.space.s4),
        style = type.caption.copy(fontSize = type.eyebrow.fontSize, lineHeight = type.eyebrow.lineHeight),
        color = VeloTheme.colors.textOnRaised, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** A small heading in capitals over what it names, such as NEW VERSION (Tokens board "eyebrow"). Write [text] in capitals. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color = VeloTheme.surface.accent) {
    Text(text, modifier.lineBox(VeloTheme.type.eyebrow).semantics { heading() }, style = VeloTheme.type.eyebrow, color = color, maxLines = 1)
}
