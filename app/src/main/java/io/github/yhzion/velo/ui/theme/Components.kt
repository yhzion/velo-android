package io.github.yhzion.velo.ui.theme

import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import io.github.yhzion.velo.KeyBoostNative
import io.github.yhzion.velo.ui.KeyCapGroup
import io.github.yhzion.velo.ui.StickyKeys
import io.github.yhzion.velo.ui.rememberKeyCapGroup
import kotlin.math.ceil
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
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

/**
 * One glass capsule that holds several icons ([CapsuleIcon]) side by side. Its round controls keep
 * the same distance from its ends as from its sides (Sidebar board, sidebar-actions: 2 around 48).
 */
@Composable
fun GlassCapsule(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val thickness = VeloTheme.sizes.capsule
    val end = ((thickness - VeloTheme.sizes.control) / 2).coerceAtLeast(0.dp)
    Row(modifier.height(thickness).glass().padding(horizontal = end), verticalAlignment = Alignment.CenterVertically) { content() }
}

/**
 * An icon inside a [GlassCapsule]: a round control (Sidebar board, 48). [selected] fills its cell;
 * with [accent] that cell is the accent and the glyph `onAccent`, as a switch that is on (the
 * Activity eye, #660), else `glassSelected`. [badge] puts the raised accent dot on its corner, `onAccent` on a lit
 * cell ([AttentionBadge]; [badgeModifier] goes on the dot). [stateDescription] says a toggle's state aloud.
 */
@Composable
fun CapsuleIcon(
    icon: Painter, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    selected: Boolean = false, accent: Boolean = false, badge: Boolean = false,
    stateDescription: String? = null, badgeModifier: Modifier = Modifier,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val lit = selected && accent
    Box(
        modifier.size(s.control).clip(Capsule)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                if (selected) this.selected = true
                if (stateDescription != null) this.stateDescription = stateDescription
            },
    ) {
        // The selected cell stays a little inside the control, as a segmented track's cell does.
        val cell = when { lit -> c.accent; selected -> c.glassSelected; else -> Color.Transparent }
        Box(Modifier.matchParentSize().padding(s.cellInset).clip(Capsule).background(cell),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription, Modifier.size(s.icon), tint = if (lit) c.onAccent else c.onGlass)
        }
        // The dot 9 in from the control's top right (Sidebar board, update-dot). On a lit cell it is the glyph's colour
        // in a ring of the accent, the place it sits on (#660): an accent dot there would vanish into the cell.
        val inset = VeloTheme.medium(9.dp)
        val (dot, ring) = if (lit) c.onAccent to c.accent else c.accent to c.glass
        if (badge) AttentionBadge(dot, Modifier.align(Alignment.TopEnd).offset(x = -inset, y = inset).then(badgeModifier).size(s.dot), ring = ring)
    }
}

/**
 * The update dot (Controls board, sample-update-dot): a dot of [tint] in a ring of [ring], the
 * colour of what it sits on, so that it reads as a dot where it overlaps an edge. [modifier]
 * sizes the dot (`VeloTheme.sizes.dot`); the ring is drawn outside it.
 */
@Composable
fun AttentionBadge(tint: Color, modifier: Modifier = Modifier, ring: Color = VeloTheme.surface.surface) {
    val width = VeloTheme.sizes.stroke
    Canvas(modifier) {
        drawCircle(ring, size.minDimension / 2 + width.toPx())
        drawCircle(tint)
    }
}

/**
 * A full-width row of a list: [leading], the [title] with an optional [subtitle] under it, and
 * [trailing]. The selected row has the pill behind it, ringed with the selected edge, which says
 * the row is chosen where the pill alone is too faint (#917). The list gives the rows their inset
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
            // The pill alone is 1.1 over the surface: the ring of the selected edge says which row is chosen (#917).
            .then(if (selected) Modifier.border(hairline(), c.selectedEdge, Capsule) else Modifier)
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
 * What a finger does on a key's cap ([KeyCap]'s `onTouch`), told once each as it happens, from the cap's own pointer
 * input. A press is felt and heard from here (#384), and seen from the same event: the face is drawn down in the frame
 * after [Down]. A click a screen reader or a keyboard makes is no touch and tells none of these.
 */
enum class KeyTouch {
    /** A finger came down on the key. */
    Down,
    /** The finger left the screen on the key. The key is sent right after this, unless a hold sent it already. */
    Up,
    /** The touch became a scroll, left the key or was taken away: the face rises and no key is sent. */
    Cancel,
}

/**
 * The boost a key's lift is drawn with (#419): the phone's ([NativeKeyLiftBoost], a hint session
 * over the UI thread and the RenderThread asked for as the face starts to rise), where the app
 * provides it ([io.github.yhzion.velo.MainActivity], the key bar preview); nothing where none is,
 * as a JVM test has no phone to ask.
 */
interface KeyLiftBoost {
    /** A finger landed on a key: the session can be made now, while the touch's boost covers the making. Whether it stands. */
    fun pressed(framePeriodNanos: Long): Boolean

    /** The finger left: the face rises in the next frame, and that frame is to run as a press's. Whether the phone took the ask. */
    fun lifting(): Boolean

    companion object {
        /** No boost. */
        val None = object : KeyLiftBoost {
            override fun pressed(framePeriodNanos: Long) = false
            override fun lifting() = false
        }
    }
}

/** The phone's boost ([KeyBoostNative]): the session is made once, on the first press. */
object NativeKeyLiftBoost : KeyLiftBoost {
    override fun pressed(framePeriodNanos: Long): Boolean = KeyBoostNative.session(uiTid = Process.myTid(), framePeriodNanos = framePeriodNanos)
    override fun lifting(): Boolean = KeyBoostNative.increase()
}

/** The boost the key caps lift with: the phone's where the app provides it, none where nothing does. */
val LocalKeyLiftBoost = staticCompositionLocalOf<KeyLiftBoost> { KeyLiftBoost.None }

/**
 * Whether a cap draws the ring of a keyboard focus it has (#809): true everywhere but on the bar hosted on a
 * surface of its own. The hosted bar's own window can take the first focus target when the keyboard leaves touch
 * mode, and its ring would then be a second ring beside the window's shadow layer's — the one the person sees. The
 * hosted bar's nodes are not the window's focus order; the shadow's are, so only the shadow's ring is drawn.
 */
val LocalKeyCapRing = staticCompositionLocalOf { true }

/**
 * A cap's press: whether a finger holds it, and how far down its face is drawn once nothing holds it ([keyFaceTop]).
 * The pointer input writes both as the finger comes down, so what is drawn never waits for a composition, and starts
 * the way back up as the finger leaves. [scope] lives as long as the cap, so a way back up outlasts the pointer
 * input that began it. [boost] is asked as the finger lands and as it leaves (#419); [framePeriodNanos], the
 * display's frame period, is the session's target when it is made.
 */
internal class KeyCapPress(
    private val scope: CoroutineScope,
    private val boost: KeyLiftBoost = KeyLiftBoost.None,
    private val framePeriodNanos: Long = 16_666_666L,
) {
    var held by mutableStateOf(false)
    var depth by mutableFloatStateOf(0f)
    /** Counts the fingers that came down: a press that began and ended between two compositions is still seen to have ended. */
    var count by mutableIntStateOf(0)
    private var rising: Job? = null

    /** A finger came down: the face is down at once. */
    fun down() {
        boost.pressed(framePeriodNanos)
        stay()
        held = true
        count++
    }

    /** The face is down and stays there: a finger, or the latch, holds it. */
    fun stay() {
        rising?.cancel()
        rising = null
        depth = 1f
    }

    /**
     * The face comes back up from where it is, unless it is on its way already. [sinceMillis] is when the finger left,
     * on the clock the frames are told by: the way up is counted from then, so the first frame after it is on its way
     * already. Without it, or when the two clocks do not agree, the way up starts with the first frame.
     *
     * Each frame's depth is worked out and written inside that frame's callback, as Compose's own animations do: a
     * state written there is drawn in the same frame. Written once `withFrameNanos` returned, in the resumed coroutine,
     * it would be drawn a frame late on a phone, whose dispatcher runs a coroutine resumed from a frame callback after
     * that frame's draw (#413).
     */
    fun rise(sinceMillis: Long? = null) {
        if (rising?.isActive == true || depth == 0f) return
        boost.lifting()
        rising = scope.launch {
            val from = depth
            var start = Long.MIN_VALUE
            while (withFrameNanos { now ->
                    if (start == Long.MIN_VALUE) start = sinceMillis?.times(1_000_000L)?.takeIf { now - it in 0..MaxRiseLeadNanos } ?: now
                    val fraction = ((now - start) / 1e6f / KeyReleaseMillis).coerceAtMost(1f)
                    depth = from * (1f - KeyReleaseEasing.transform(fraction))
                    fraction < 1f
                }) Unit
        }
    }
}

/** The longest a finger's leaving may lie before the frame that first draws it: past it, the clocks are taken not to agree. */
private const val MaxRiseLeadNanos = 100_000_000L

/**
 * A tap shown on a key with no finger on it (the Keyboard settings' answer to a change, #402): the [KeyCap] given it
 * draws its face held from [down] to [up]. Like a finger's press it never waits for a composition: [up] starts the
 * face's way back at once, counted from when the tap ended, so the release is seen at the moment it is felt and heard.
 */
@Stable
class ShownTap {
    /** Whether the face is drawn held now. */
    var held by mutableStateOf(false)
        private set
    /** The press of the cap that shows the tap, while one does, and whether anything else holds that cap's face down. */
    private var press: KeyCapPress? = null
    private var heldOtherwise: () -> Boolean = { false }

    /** The key goes down: its face is drawn held from the next frame. */
    fun down() {
        held = true
        press?.stay()
    }

    /**
     * The key comes back up, as after a finger: [sinceMillis] is when the tap ended, on the clock the frames are told
     * by, and the way up is counted from then ([KeyCapPress.rise]). A face a finger or a latch holds stays where it is:
     * the tap is no longer shown, and what holds the face lifts it.
     */
    fun up(sinceMillis: Long? = null) {
        if (!held) return
        held = false
        if (!heldOtherwise()) press?.rise(sinceMillis)
    }

    /** The cap whose press is [press] shows the tap from now on; [heldOtherwise] says whether a finger, a key or a latch holds its face. */
    internal fun shownOn(press: KeyCapPress, heldOtherwise: () -> Boolean) {
        this.press = press
        this.heldOtherwise = heldOtherwise
        if (held) press.stay()
    }

    /** The cap whose press is [press] is gone. */
    internal fun leftBy(press: KeyCapPress) {
        if (this.press !== press) return
        this.press = null
        heldOtherwise = { false }
    }
}

/**
 * A key on the key bar, drawn as a Velo keycap (Caps board, #381): a skirt `sizes.keyCap` high and at least
 * `sizes.key` wide, and standing in it a flat matte face that carries the legend. [label] names the key, not the glyph
 * drawn on it, and [group] picks the cap's colours (the key layout rules' answer for [label] unless given). The key takes the taps in all the room its bar gives it; its cap
 * stands in that room inside [capInsets], as wide as its legend with [keyLegendPadding] on each side. On its own the
 * key is as large as that cap and its insets. [capModifier] goes on the cap.
 *
 * The face goes down in the frame after a finger touches the key, with no animation, and comes back in
 * [KeyReleaseMillis] when the finger leaves; while [armed] (a modifier the next key takes) it stays down, in the
 * latched blue. [armed] is the cap's own read of the latch, handed as a lambda that reads the latch's state and stays
 * the one read for the cap's lifetime: the cap composes and draws from it when it changes (#837), and the bar that
 * composes the cap does not. The press is the cap's own pointer input, so a bar that scrolls does not delay it: a
 * touch that turns into a scroll, or is taken away, lifts the face and sends nothing. [onTouch] tells each of these
 * ([KeyTouch]). [onClick] sends the key when the finger leaves, or when a screen reader or a keyboard clicks. With
 * [holdRepeat], a hold sends [onClick] at the long-press timeout, then [onRepeat] until release or cancellation.
 *
 * The way back up starts in the frame after the finger leaves, counted from its leaving. A key a tap arms instead of
 * sending (Ctrl, Alt, Shift) starts its way up as any key's does, and a tap that arms it keeps it drawn down from that
 * same frame, as [armed] comes back with the click that follows the finger's leaving. So a modifier let go rises in the
 * frame its release is felt and heard in (#386).
 *
 * A key that is not [enabled] takes no tap and is drawn whole at [KeyCapColors.pausedAlpha], its colours and its legend
 * as they are. The cap with the keyboard's focus has a ring of the accent around it.
 *
 * While [shown] is held ([ShownTap]), the face is drawn as a finger holds it, with none on it, and comes back up as
 * after a finger from the moment it ends: a tap the screen shows on its own (the Keyboard settings' answer to a change,
 * #402). It tells no [onTouch].
 */
@Composable
fun KeyCap(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    armed: () -> Boolean = { false }, contentDescription: String? = null, enabled: Boolean = true,
    holdRepeat: Boolean = false, onRepeat: () -> Unit = onClick,
    capInsets: PaddingValues = PaddingValues(), capModifier: Modifier = Modifier,
    group: KeyCapGroup = rememberKeyCapGroup(label), onTouch: (KeyTouch) -> Unit = {},
    shown: ShownTap? = null,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    // [armed] is read here, in the cap's own composition, and [latchedNow] carries the gated answer to
    // where the cap is drawn — never once for the bar that composes it (#837): an arm or a release then
    // recomposes this cap alone, and the bar, its keys' measure and the shadow's layout do not move with
    // it. The remembered lambdas below capture [latchedNow], which every recomposition of this cap
    // updates, so they stay fresh whatever the caller's lambda does between them.
    val latched = armed() && enabled
    val presses = remember { MutableInteractionSource() }
    // The cap's own pointer input takes the fingers: what clickable still sees pressed is a keyboard's Enter on the focused key.
    val keyHeldState = presses.collectIsPressedAsState()
    val keyHeld by keyHeldState
    val focused by presses.collectIsFocusedAsState()
    val scope = rememberCoroutineScope()
    // The lift's boost (#419), on the display's frames: the session's target is the frame period.
    val boost = LocalKeyLiftBoost.current
    val view = LocalView.current
    val framePeriodNanos = remember(view) { (view.display?.refreshRate?.takeIf { it > 1f } ?: 60f).let { (1e9 / it).toLong() } }
    val press = remember(scope, boost, framePeriodNanos) { KeyCapPress(scope, boost, framePeriodNanos) }
    val latchedNow = rememberUpdatedState(latched)
    if (shown != null) DisposableEffect(shown, press) {
        shown.shownOn(press) { press.held || keyHeldState.value || latchedNow.value }
        onDispose { shown.leftBy(press) }
    }
    val down = press.held || keyHeld || latched || shown?.held == true
    // Back up only once neither a finger nor the latch holds the face: a modifier that latches as the finger leaves never rises.
    // A key a finger left is on its way already, from the pointer input.
    LaunchedEffect(down, press.count) { if (down) press.stay() else press.rise() }
    val unit = with(LocalDensity.current) { VeloTheme.sizes.unit.toPx() }
    // Read where the cap is drawn: the press shows in the next frame, whenever the next composition comes, and the
    // latch with it. Nothing a latch changes is a remember here, so a modifier's lift frame swaps looks instead of
    // building one (#809).
    val depth = remember(press, shown) { { if (press.held || keyHeldState.value || latchedNow.value || shown?.held == true) 1f else press.depth } }
    // A held face is its bottom colour throughout; an armed one keeps the blue's own gradient.
    val darken = remember(press, shown) { { if (press.held || keyHeldState.value || shown?.held == true) 1f else if (latchedNow.value) 0f else press.depth } }
    // The tone is read where the cap is drawn, as the depth is: an armed cap is the latched blue with no new drawing.
    val tone = remember(group) { { if (latchedNow.value) KeyCapColors.latched else KeyCapColors.of(group) } }
    val color = tone().legend
    val seed = label.hashCode()
    val ring = if (focused && enabled && LocalKeyCapRing.current) c.keyRing() else null
    // One modifier while nothing it draws with changes: a press and the tone, read where the cap is drawn, build nothing
    // anew. A cap a tap arms (Ctrl, Alt, Shift) keeps its latched look drawn ahead of the lift that first asks for it (#809).
    val groupTone = KeyCapColors.of(group)
    val body = remember(groupTone, unit, seed, ring, depth, darken, tone) {
        Modifier.keyCapBody(groupTone, unit, seed, ring, depth, darken, KeyCapColors.latched.takeIf { label in StickyKeys }, tone)
    }
    Box(
        modifier.width(IntrinsicSize.Max)
            // A paused key fades whole, in the room it takes the taps in, so that the skirt's shadow fades with it.
            .then(if (enabled) Modifier else Modifier.graphicsLayer { alpha = KeyCapColors.pausedAlpha })
            // Clicks of a screen reader and a keyboard; no ripple: the face shows the press.
            .clickable(presses, indication = null, enabled = enabled, role = Role.Button) { if (enabled) onClick() }
            .then(if (enabled) keyPress(label, press, holdRepeat, onClick, onRepeat, onTouch) else Modifier)
            .semantics { if (latched) selected = true; this.contentDescription = contentDescription ?: label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            // A layer of its own: a face on its way up redraws this cap, not every cap of the bar.
            Modifier.padding(capInsets).then(capModifier).fillMaxWidth().widthIn(min = s.key).height(s.keyCap).graphicsLayer().then(body),
            contentAlignment = Alignment.Center,
        ) {
            // The legend stands in the middle of the face and moves with it; a cap narrower than its legend's room keeps the legend whole.
            KeyLegend(label, color, Modifier.wrapContentWidth(unbounded = true).padding(horizontal = keyLegendPadding())
                .graphicsLayer { translationY = keyLegendShift(depth(), unit) })
        }
    }
}

/**
 * The room on each side of a key's legend inside its cap: the face's inset from the cap's side and
 * [KeyCapShape.legendClear] inside the face, a pixel over so that a legend an odd pixel wide keeps it on both sides.
 * The key bar never takes it back: a cap widens to fit its legend.
 */
@Composable
internal fun keyLegendPadding(): Dp {
    val side = VeloTheme.medium(KeyCapShape.faceSide)
    return with(LocalDensity.current) { (ceil(side.toPx()) + ceil(KeyCapShape.legendClear.toPx()) + 1f).toDp() }
}

private const val KeyRepeatIntervalMillis = 60L

/**
 * Which place on a held key's beat its timer waits for next, at [nowMillis], after the place [last] (0 before the
 * first repeat): the places are [KeyRepeatIntervalMillis] apart counted from the hold's first send at [firstMillis]
 * (#386). The one after [last], or, for a timer woken late past whole places (the main thread was busy), the first
 * still ahead: the places missed are skipped, never sent all at once.
 */
internal fun nextRepeat(firstMillis: Long, last: Long, nowMillis: Long): Long =
    maxOf(last + 1, Math.floorDiv(nowMillis - firstMillis, KeyRepeatIntervalMillis) + 1)

/**
 * How long a held key's timer waits at [nowMillis] for the place [n] on its beat ([nextRepeat]): a timer that wakes
 * late waits that much less for the next instead of putting every one after it late too. Never longer than one
 * interval: a clock that has not moved since the first waits one interval each, as a plain timer does.
 */
internal fun repeatWait(firstMillis: Long, n: Long, nowMillis: Long): Long =
    (firstMillis + n * KeyRepeatIntervalMillis - nowMillis).coerceIn(0L, KeyRepeatIntervalMillis)

// Inside clickable: own the pointer down and up, leaving a screen reader's and a keyboard's clicks to clickable.
// The one place a touch on a key is told from ([KeyTouch]) and the press is drawn from ([KeyCapPress.held]).
@Composable
private fun keyPress(
    label: String, press: KeyCapPress, holdRepeat: Boolean, onClick: () -> Unit, onRepeat: () -> Unit, onTouch: (KeyTouch) -> Unit,
): Modifier {
    val click by rememberUpdatedState(onClick)
    val repeat by rememberUpdatedState(onRepeat)
    val touch by rememberUpdatedState(onTouch)
    return Modifier.pointerInput(label, holdRepeat, press) {
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                down.consume()
                press.down()
                touch(KeyTouch.Down)
                var sent = false
                val timer = if (!holdRepeat) null else launch {
                    delay(viewConfiguration.longPressTimeoutMillis)
                    sent = true
                    click()
                    // One beat for the whole hold: each repeat on its place counted from the first send.
                    val first = SystemClock.uptimeMillis()
                    var n = 0L
                    while (true) {
                        val now = SystemClock.uptimeMillis()
                        n = nextRepeat(first, n, now)
                        delay(repeatWait(first, n, now))
                        repeat()
                    }
                }
                var up: PointerInputChange? = null
                // When the touch was last heard of, for a touch that ends without an up: a scroll, a cancel.
                var lastTouchMillis: Long? = null
                try {
                    // Do not consume movement: a parent's scroll takes it past the touch slop, which ends the press here.
                    up = waitForUpOrCancellation()
                    lastTouchMillis = currentEvent.changes.firstOrNull()?.uptimeMillis
                } finally {
                    timer?.cancel()
                    press.held = false
                    // On its way up from the moment the finger left, a sticky key's too: one that latches with the click
                    // below is drawn held from the same frame, by the composition that sees it armed.
                    press.rise(up?.uptimeMillis ?: lastTouchMillis)
                    touch(if (up != null) KeyTouch.Up else KeyTouch.Cancel)
                }
                up?.consume()
                if (up != null && !sent) click()
            }
        }
    }
}

/**
 * The strip the keys stand on (Caps board): the chrome surface's fill with a hairline of its divider around it and a
 * shadow inside its top (#1157), rounded by [radius], the pane card's (#218), and at least `sizes.keyBar` high. The
 * keys bring their own room to its edges ([io.github.yhzion.velo.ui.KeyBar]).
 */
@Composable
fun KeyStrip(modifier: Modifier = Modifier, radius: Dp = VeloTheme.radii.pane, content: @Composable RowScope.() -> Unit) {
    val s = VeloTheme.sizes
    val chrome = VeloTheme.colors.chrome
    VeloSurface(chrome) {
        Row(modifier.fillMaxWidth().heightIn(min = s.keyBar).keyStripBody(radius, chrome).clip(rounded(radius)),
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
 * uses the surface's action text. A button that is not [enabled] is the selected fill with grey words.
 * [small] is the 40 high button of a list row, such as Connect; [row] the 44 high one at the end of
 * a settings row, such as Rename. [icon] goes before the words, or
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
        else -> c.actionText
    }
    val height = when {
        words || row -> VeloTheme.sizes.controlHeight
        small -> VeloTheme.medium(40.dp)
        else -> s.control
    }
    val style = (if (words || small || row) type.value else type.body)
        .copy(fontWeight = if (kind == ButtonKind.Primary) FontWeight.SemiBold else FontWeight.Medium)
    val padding = when {
        // Words at the end of a settings row keep 12 at their sides (Rename); beside a status, 8 (Check for updates).
        words -> if (row) VeloTheme.space.s12 else VeloTheme.space.s8
        small || row -> VeloTheme.space.s18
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
        if (icon != null && !iconAtEnd) Icon(icon, null, Modifier.size(VeloTheme.sizes.iconInline), tint = label)
        // Large text wraps instead of losing its end; the button grows to hold it. A word longer than the button is
        // cut in two, so two words can need three lines (Start microphone at 220 dp with text at 200 %, #1360).
        Text(text, Modifier.saidBy(contentDescription), style = style, color = label, maxLines = 3, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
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
        modifier.clip(Capsule).background(tint.copy(alpha = 0.12f)).padding(horizontal = VeloTheme.space.s10, vertical = VeloTheme.space.s6),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s6),
    ) {
        Box(Modifier.size(VeloTheme.medium(7.dp)).clip(Capsule).background(tint))
        Text(text, style = VeloTheme.type.caption, color = stateChipText(status, tint, c), maxLines = 1)
    }
}

/** The green of a chip's words (Controls board); the other states' words are their colour lightened as much. */
private val OkChipText = Color(0xFF7EE29A)

private fun stateChipText(status: Status, tint: Color, c: SurfaceColors): Color = when {
    c.isLight -> c.text
    status == Status.Ok -> OkChipText
    status == Status.Off -> c.secondary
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
        color = VeloTheme.surface.textOnRaised,
    )
}

/** A small heading in capitals over what it names, such as NEW VERSION (Tokens board "eyebrow"). Write [text] in capitals. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color = VeloTheme.surface.accent) {
    Text(text, modifier.semantics { heading() }, style = VeloTheme.type.eyebrow, color = color)
}
