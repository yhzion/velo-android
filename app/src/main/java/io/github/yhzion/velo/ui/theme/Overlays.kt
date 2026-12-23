package io.github.yhzion.velo.ui.theme

import androidx.compose.ui.unit.Dp
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Stable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import io.github.yhzion.velo.R
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.yhzion.velo.ui.AppearanceFadeOver
import io.github.yhzion.velo.ui.screenSafeDrawing

// What opens over the panes: a menu, a dialog, a popover, the command palette. Each is an
// OverlaySurface (Glass.kt) in a window of its own that covers the screen's window, with the
// scrim under it; a tap on the scrim or Back closes it.

private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/**
 * The window of an overlay: as large as the screen's, the scrim over all of it, [content]
 * placed inside the safe area. It keeps the host's bar visibility and chooses icon contrast for
 * each edge. Back and a tap on the scrim call
 * [onDismissRequest], unless [closesOnBack] or [closesOnTapOutside] is false: then they do nothing.
 */
@Composable
internal fun OverlayHost(
    onDismissRequest: () -> Unit, keepImeTarget: Boolean = false, closesOnBack: Boolean = true, closesOnTapOutside: Boolean = true,
    /** The test tag of the scrim, such as `dialog-scrim`. */
    scrimTag: String? = null,
    /** Whether the page dims under it: a dialog's does, a menu's does not (Overlays and SetRemotes boards); a tap outside still closes either. */
    dims: Boolean = true,
    /** Paint behind Android 11's transient buttons when this window can put bright content at the screen edge. */
    shadeHiddenButtonBar: Boolean = false,
    /** An opaque color the whole window takes under [content] in place of the scrim: for an overlay that stands in for
     * the page, as the image viewer does. */
    backdrop: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    // Counted among the overlays open over what provides a count, while it is open: the settings defer a link then (#918).
    LocalOverlayCount.current?.let { count ->
        DisposableEffect(count) {
            count.open++
            onDispose { count.open-- }
        }
    }
    val scrim = backdrop ?: if (dims) VeloTheme.colors.scrim else Color.Transparent
    val layer = LocalOverlayLayer.current
    if (layer != null) {
        val body by rememberUpdatedState<@Composable () -> Unit> { OverlayScrim(onDismissRequest, closesOnTapOutside, scrimTag, scrim, content) }
        DisposableEffect(layer) {
            val entry: @Composable () -> Unit = { body() }
            layer.open += entry
            onDispose { layer.open -= entry }
        }
        return
    }
    val activity = LocalContext.current.activity()
    Dialog(onDismissRequest, DialogProperties(dismissOnBackPress = closesOnBack, dismissOnClickOutside = closesOnTapOutside,
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // The scrim is the token's, drawn here; the platform's own dimming would add to it.
            window.setDimAmount(0f)
            // A pane menu takes key focus but never edits text. Keep the IME attached to the terminal below.
            if (keepImeTarget) window.addFlags(FLAG_ALT_FOCUSABLE_IM)
            val bars = WindowInsetsCompat.Type.systemBars()
            val shown = activity?.window?.decorView?.let { ViewCompat.getRootWindowInsets(it) }?.isVisible(bars) ?: true
            if (!shown) WindowCompat.getInsetsController(window, view).run {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(bars)
            }
        }
        DialogBarBackground(scrim) { status, navigation ->
            val darkNavigationAllowed = allowsDarkNavigationIcons()
            SideEffect {
                val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
                // Outside MainActivity, inherit the host window's two flags independently.
                val host = if (status == null) activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) } else null
                WindowCompat.getInsetsController(window, view).run {
                    isAppearanceLightStatusBars = status ?: host?.isAppearanceLightStatusBars ?: false
                    isAppearanceLightNavigationBars = darkNavigationAllowed && (navigation ?: host?.isAppearanceLightNavigationBars ?: false)
                }
            }
            val edge = if (shadeHiddenButtonBar) Modifier.android11ButtonBarContrast() else Modifier
            OverlayScrim(onDismissRequest, closesOnTapOutside, scrimTag, scrim, content, edge)
        }
        // Last in the overlay's window, over its scrim and content: this window's picture of the old look while a switch
        // between Light and Dark shows one (#1116). The tap that switches comes from the Settings sheet, which is one.
        AppearanceFadeOver((view.parent as? DialogWindowProvider)?.window)
    }
}

/** The scrim of an overlay's window, with the overlay's [content] inside the safe area. */
@Composable
private fun OverlayScrim(
    onDismissRequest: () -> Unit, closesOnTapOutside: Boolean, scrimTag: String?, scrim: Color,
    content: @Composable BoxScope.() -> Unit, modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalOverlayWindow provides true) {
        // This window has haptics of its own: the setting gates them here too.
        ProvideHaptics {
            Box(
                modifier.fillMaxSize().then(if (scrimTag != null) Modifier.testTag(scrimTag) else Modifier).background(scrim)
                    .pointerInput(onDismissRequest, closesOnTapOutside) { detectTapGestures { if (closesOnTapOutside) onDismissRequest() } }
                    .windowInsetsPadding(WindowInsets.screenSafeDrawing),
                content = content,
            )
        }
    }
}

/**
 * The overlays open over [OverlayLayerBox], each drawn in the window it opens from instead of a
 * window of its own: a test that captures one window then sees them ([LocalOverlayLayer]).
 */
class OverlayLayer {
    internal val open = mutableStateListOf<@Composable () -> Unit>()
}

/** Where an overlay opens: in a window of its own while this is null, as in the app; over [OverlayLayerBox] in a test. */
val LocalOverlayLayer = staticCompositionLocalOf<OverlayLayer?> { null }

/**
 * How many overlays are open over what provides it ([LocalOverlayCount]): each [OverlayHost] counts itself while it is
 * composed, in the window it opens from or in a window of its own, a dialog over a dialog as two.
 */
@Stable
class OverlayCount {
    var open by mutableIntStateOf(0)
        internal set
}

/** The count the overlays opened under it add themselves to ([OverlayCount]); null where nothing counts them. */
val LocalOverlayCount = staticCompositionLocalOf<OverlayCount?> { null }

/** [content], with every overlay it opens drawn over it ([OverlayLayer]). */
@Composable
fun OverlayLayerBox(layer: OverlayLayer, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalOverlayLayer provides layer) {
        Box(modifier) {
            content()
            for (overlay in layer.open) key(overlay) { overlay() }
        }
    }
}

/**
 * Lets what follows scroll wherever it is placed. In an overlay's window the height is the
 * window's; laid out in a page that scrolls itself there is none, and a scrolling column
 * refuses to be measured without one. Then it is given one that no content reaches.
 */
private fun Modifier.boundedHeight(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(if (constraints.hasBoundedHeight) constraints else constraints.copy(maxHeight = UnboundedHeight))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

private const val UnboundedHeight = 1 shl 15

/**
 * Places [content] for the [anchor] it belongs to ([menuPosition]); without one, in the middle. With [keepsAnchorClear]
 * it opens on a side of the anchor and is no higher than the room there ([clearPlace]), so that it never covers it,
 * unless neither side has [least] px: then it is placed as a menu is. It is then not measured before it knows where the
 * anchor is: a first frame of another height would leave what it scrolled to on that frame off its viewport.
 */
@Composable
private fun Anchored(anchor: IntRect?, keepsAnchorClear: Boolean = false, least: Int = 0, content: @Composable () -> Unit) {
    val margin = with(LocalDensity.current) { VeloTheme.sizes.overlayMargin.roundToPx() }
    var area by remember { mutableStateOf<IntRect?>(null) }
    Layout(content, Modifier.fillMaxSize().onGloballyPositioned { area = it.onScreen() }) { measurables, constraints ->
        val window = IntSize(constraints.maxWidth, constraints.maxHeight)
        val here = area
        val at = if (anchor == null || here == null) null else anchor.translate(-here.left, -here.top)
        if (keepsAnchorClear && anchor != null && at == null) return@Layout layout(window.width, window.height) {}
        val clear = if (keepsAnchorClear && at != null) clearPlace(at, window, margin, least) else null
        val high = maxOf(0, window.height - 2 * margin).let { whole -> clear?.room?.coerceAtMost(whole) ?: whole }
        val placeable = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = maxOf(0, window.width - 2 * margin), maxHeight = high))
        layout(window.width, window.height) {
            val size = IntSize(placeable.width, placeable.height)
            when {
                at == null -> placeable.place((window.width - size.width) / 2, (window.height - size.height) / 2)
                clear != null -> placeable.place(clearPosition(at, size, window, margin, clear))
                else -> placeable.place(menuPosition(at, size, window, margin))
            }
        }
    }
}

/**
 * Remembers where the composable this is called in is on the screen: the anchor of a menu or
 * popover declared beside its button, as `DropdownMenu` is.
 */
@Composable
private fun rememberAnchor(): () -> IntRect? {
    var anchor by remember { mutableStateOf<IntRect?>(null) }
    Box(Modifier.onGloballyPositioned { anchor = it.parentLayoutCoordinates?.onScreen() })
    return { anchor }
}

/**
 * A menu. While [expanded] it is open under its [anchor], a rectangle of the screen (for a
 * long press: the place of the finger), or above it where there is no room below. Without an
 * [anchor] it belongs to the composable it is declared in: put it in the `Box` of its button.
 */
@Composable
fun VeloMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, anchor: (() -> IntRect?)? = null,
    keepImeTarget: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val at = anchor ?: rememberAnchor()
    if (expanded) OverlayHost(onDismissRequest, keepImeTarget, dims = false) { Anchored(at()) { MenuSurface(modifier, content) } }
}

/**
 * The surface of a menu and its items ([MenuItem], [MenuDivider], [SelectMenuItem]): a pill of
 * the overlay (Overlays board: radius 24, 8 above and below the items). Taller than its place, it scrolls. It gets wider
 * with the font size, as far as its place lets it, so a long word of a command is not broken (#1380).
 */
@Composable
fun MenuSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val s = VeloTheme.sizes
    OverlaySurface(modifier.widthIn(min = s.menuMinWidth, max = s.menuWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)), shape = rounded(VeloTheme.radii.pill)) {
        Column(Modifier.boundedHeight().verticalScroll(rememberScrollState()).padding(vertical = VeloTheme.space.s8), content = content)
    }
}

/**
 * One item of a menu. One that is not [enabled] is dimmed and takes no tap; a [destructive]
 * one is drawn in the danger colour. A [note] is a line under the text that says more of it, such as why
 * the item is not enabled. A screen reader reads the text, then the note. The words of a command go on to another line,
 * so the menu can be read at large text sizes (#1371); a name a person or a program gave can be of any length and takes
 * [lines] = 1.
 */
@Composable
fun MenuItem(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, destructive: Boolean = false,
    note: String? = null, contentDescription: String? = null, lines: Int = Int.MAX_VALUE,
) = MenuItem(text, onClick, glyph = icon?.let { rememberVectorPainter(it) }, modifier = modifier, enabled = enabled, destructive = destructive, note = note,
    contentDescription = contentDescription, lines = lines)

/** A [MenuItem] whose icon is a drawable ([glyph]): one Rex for Mac draws, tinted like the text. */
@Composable
fun MenuItem(
    text: String, onClick: () -> Unit, glyph: Painter?, modifier: Modifier = Modifier, enabled: Boolean = true, destructive: Boolean = false,
    note: String? = null,
    /** What a screen reader says in place of [text] and [note], such as which key Copy copies. */
    contentDescription: String? = null, lines: Int = Int.MAX_VALUE,
) {
    val icon = glyph
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val color = if (!enabled) c.disabled else if (destructive) c.dangerText else c.text
    // An item's icon is the secondary colour beside its words, the red with a destructive item's (Overlays board).
    val iconColor = if (!enabled || destructive) color else c.secondary
    Row(
        modifier.fillMaxWidth().heightIn(min = s.menuItem).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(horizontal = VeloTheme.space.s20),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(VeloTheme.space.s20), tint = iconColor)
            Spacer(Modifier.width(VeloTheme.space.s14))
        }
        // With a description, each text is hidden one by one: a hidden node's children are still said.
        Column(Modifier.padding(vertical = s.menuPadding)) {
            Text(text, Modifier.saidBy(contentDescription), style = VeloTheme.type.body, color = color,
                maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, Modifier.saidBy(contentDescription), style = VeloTheme.type.caption, color = c.secondary)
        }
    }
}

/** A line between two groups of menu items (Overlays board: 8 above and below). */
@Composable
fun MenuDivider(modifier: Modifier = Modifier) {
    val s = VeloTheme.sizes
    Spacer(modifier.padding(vertical = VeloTheme.space.s8).fillMaxWidth().height(s.edge).background(VeloTheme.surface.divider))
}

/**
 * One choice of a menu that picks a value ([SelectMenu]): its words, and a check in the accent
 * when it is the current value (Overlays board, select-menu). One that is not [enabled] is dimmed and
 * takes no tap; a [note] is a line under the words that says more of it, such as why it is not enabled,
 * and a screen reader reads the words, then the note, as a [MenuItem]'s. A [contentDescription] is what a
 * screen reader says in place of both, so it must hold the note too when there is one. A [checkbox] is one of several
 * that are checked each on its own: a screen reader hears a checkbox, not one choice of a group.
 */
@Composable
fun SelectMenuItem(
    text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, contentDescription: String? = null,
    enabled: Boolean = true, note: String? = null, noteTag: String? = null, checkbox: Boolean = false,
) {
    val c = VeloTheme.surface
    val color = if (enabled) c.text else c.disabled
    Row(
        modifier.fillMaxWidth().heightIn(min = VeloTheme.sizes.menuItem)
            .choiceFocus(rounded(VeloTheme.radii.small))
            .then(if (checkbox) Modifier.toggleable(selected, enabled = enabled, role = Role.Checkbox) { onClick() }
                else Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick))
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(start = VeloTheme.space.s20, end = VeloTheme.space.s16),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (note == null) {
            Text(text, Modifier.weight(1f).padding(vertical = VeloTheme.sizes.menuPadding).saidBy(contentDescription), style = VeloTheme.type.body, color = color)
        } else {
            Column(Modifier.weight(1f).padding(vertical = VeloTheme.sizes.menuPadding)) {
                Text(text, Modifier.saidBy(contentDescription), style = VeloTheme.type.body, color = color)
                Text(note, Modifier.saidBy(contentDescription).then(if (noteTag != null) Modifier.testTag(noteTag) else Modifier), style = VeloTheme.type.caption, color = c.secondary)
            }
        }
        val mark = Modifier.padding(start = VeloTheme.space.s4).size(VeloTheme.sizes.iconInline)
        if (selected) Icon(Icons.Default.Check, null, mark, tint = if (enabled) c.accent else c.disabled)
        else Spacer(mark)
    }
}

/**
 * A menu that picks one of [options], opened from a [MenuButton]: the current one has a check.
 * Picking one calls [onPick] and closes the menu. [optionTag] gives each choice its test tag
 * (`select-menu-option-<id>`), and a choice's [note] its tag with `-note`; the menu's own is set on [modifier]. [spoken] gives what a screen
 * reader says for a choice whose drawn [label] is short, such as Escape for Esc. A choice that
 * [enabled] turns down is listed but dimmed and takes no tap; [note] gives the line under a choice
 * ([SelectMenuItem]), such as why it is not enabled.
 */
@Composable
fun <T> SelectMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit,
    modifier: Modifier = Modifier, anchor: (() -> IntRect?)? = null, optionTag: ((T) -> String)? = null,
    spoken: ((T) -> String)? = null, enabled: (T) -> Boolean = { true }, note: (T) -> String? = { null },
) {
    VeloMenu(expanded, onDismissRequest, modifier.selectableGroup(), anchor) {
        for (option in options) {
            SelectMenuItem(
                label(option), option == selected, onClick = { onPick(option); onDismissRequest() },
                modifier = if (optionTag != null) Modifier.testTag(optionTag(option)) else Modifier,
                contentDescription = spoken?.invoke(option), enabled = enabled(option), note = note(option),
                noteTag = optionTag?.invoke(option)?.let { "$it-note" },
            )
        }
    }
}

/**
 * A popover: free [content] on an overlay surface, placed as a [VeloMenu] is. With [keepImeTarget] it leaves the keyboard
 * to the terminal under it, as a pane menu does: for a popover over the panes that edits no text. With [keepsAnchorClear]
 * it does not cover its [anchor]: it opens above it or, with more room there, below it, and is no higher than that room
 * ([clearPlace]); its [content] gives up height where it scrolls. Where neither side has [leastHeight], the least it is
 * of use in, it is placed as a menu is.
 */
@Composable
fun VeloPopover(
    expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, anchor: (() -> IntRect?)? = null,
    keepImeTarget: Boolean = false, keepsAnchorClear: Boolean = false, leastHeight: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val at = anchor ?: rememberAnchor()
    val least = with(LocalDensity.current) { leastHeight.roundToPx() }
    if (expanded) OverlayHost(onDismissRequest, keepImeTarget) { Anchored(at(), keepsAnchorClear, least) { PopoverSurface(modifier, content) } }
}

/** The surface of a popover. */
@Composable
fun PopoverSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val s = VeloTheme.sizes
    OverlaySurface(modifier.widthIn(max = s.dialogWidth)) { Column(Modifier.padding(s.overlayPadding), content = content) }
}

/**
 * A dialog in the middle of the window: [title], an optional [text], then [content] (fields,
 * a preview), then Cancel and the confirming button, which is the accent's or, [destructive],
 * the danger's. Back and a tap beside it cancel, unless [closesOnBack] or [closesOnTapOutside]
 * is false: then only Cancel does, and they do nothing.
 */
@Composable
fun VeloDialog(
    title: String, onDismissRequest: () -> Unit, confirmText: String, onConfirm: () -> Unit, modifier: Modifier = Modifier,
    text: String? = null,
    /** Null: no Cancel, for a dialog that only says something, whose one button closes it. */
    cancelText: String? = "Cancel",
    destructive: Boolean = false, confirmEnabled: Boolean = true,
    cancelEnabled: Boolean = true,
    /** The caller's field focus, requested on open; absent means a button takes it. */
    fieldFocus: FocusRequester? = null,
    /** Focus the Cancel button instead of the confirming one on open (a destructive confirm). */
    focusCancel: Boolean = false,
    closesOnBack: Boolean = true,
    closesOnTapOutside: Boolean = true,
    /**
     * Null: the dialog takes key focus on open ([fieldFocus], or a button). Otherwise nothing is
     * focused on open, and the buttons take key focus only while it returns true: a dialog that
     * comes up uninvited must not catch keys typed for what is under it.
     */
    keyFocus: (() -> Boolean)? = null,
    /** The test tags of the dialog's parts ([DialogSurface]); the dialog's own is set on [modifier]. */
    tagPrefix: String? = null,
    /** The test tag of the scrim under it, such as `dialog-scrim`. */
    scrimTag: String? = null,
    extra: DialogExtra? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    OverlayHost(onDismissRequest, closesOnBack = closesOnBack, closesOnTapOutside = closesOnTapOutside, scrimTag = scrimTag) {
        // The margin is outside the caller's modifier, so that a tag on it names the surface alone;
        // 8 at Medium, as the boards draw a dialog on the phone (DlgAddRemote).
        DialogSurface(title, confirmText, onConfirm, onCancel = onDismissRequest, Modifier.align(Alignment.Center).padding(VeloTheme.space.s8).then(modifier),
            text, cancelText, destructive, confirmEnabled, cancelEnabled, fieldFocus, focusCancel, keyFocus, tagPrefix, extra, content)
    }
}

/**
 * A third button for a dialog that needs one, between Cancel and the confirming button: [text] as words in the surface's
 * action colour, and what a screen reader says in their place ([contentDescription]). [modifier] is its own: the
 * dialog's rule for key focus is for the other two.
 */
class DialogExtra(val text: String, val modifier: Modifier = Modifier, val contentDescription: String? = null, val onClick: () -> Unit)

/**
 * The surface of a dialog, without its window (Overlays board): the title, the [text] in the
 * overlay's secondary colour, the [content], then Cancel as words and the confirming button
 * filled with the accent, or with the red when [destructive], at the lower right. The buttons
 * wrap under each other when they do not fit side by side. [tagPrefix] names the parts for
 * tests: `<prefix>-title`, `-body`, `-actions`, `-cancel` and `-confirm`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DialogSurface(
    title: String, confirmText: String, onConfirm: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier,
    text: String? = null, cancelText: String? = "Cancel", destructive: Boolean = false, confirmEnabled: Boolean = true,
    cancelEnabled: Boolean = true,
    /** The caller's field focus, requested on open; absent means a button takes it. */
    fieldFocus: FocusRequester? = null,
    /** Focus the Cancel button instead of the confirming one on open (a destructive confirm). */
    focusCancel: Boolean = false,
    /** Null: focus on open as above. Otherwise no focus on open, and the buttons take key focus only while it returns true. */
    keyFocus: (() -> Boolean)? = null,
    tagPrefix: String? = null,
    extra: DialogExtra? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val s = VeloTheme.sizes
    val space = VeloTheme.space
    val c = VeloTheme.colors.overlay
    val fallback = remember { FocusRequester() }
    // With the caller's field focus the field takes the keys; otherwise the safe-default button does.
    val focus = fieldFocus ?: fallback
    if (keyFocus == null) LaunchedEffect(Unit) { focus.requestFocus() }
    val gate = if (keyFocus != null) Modifier.focusProperties { canFocus = keyFocus() } else Modifier
    fun Modifier.part(name: String) = if (tagPrefix != null) testTag("$tagPrefix-$name") else this
    // A dialog with fields spaces them 16; a question alone keeps its words 12 apart.
    val gap = if (content != null) space.s16 else space.s12
    OverlaySurface(modifier.widthIn(max = s.dialogWidth).fillMaxWidth()) {
        // Bounded here, not at the content: a column without a height gives a weighted child none.
        Column(
            Modifier.boundedHeight().padding(start = space.s20, end = space.s20, top = VeloTheme.medium(22.dp), bottom = space.s16),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            // The title scrolls with the content, so a long one cannot push the buttons out of the surface.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap)) {
                Text(title, modifier = Modifier.fillMaxWidth().semantics { heading() }.part("title"), style = VeloTheme.type.overlayTitle, color = c.text)
                if (text != null) Text(text, Modifier.part("body"), style = VeloTheme.type.value.paragraph(1.5.em), color = c.secondary)
                if (content != null) content()
            }
            FlowRow(
                Modifier.fillMaxWidth().part("actions").padding(top = VeloTheme.medium(if (content != null) 4.dp else 6.dp)),
                horizontalArrangement = Arrangement.spacedBy(space.s8, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(space.s8),
            ) {
                // A destructive confirm opens on Cancel, the safer default; other dialogs open on the confirming button.
                val cancelFocus = if ((focusCancel || destructive) && fieldFocus == null) Modifier.focusRequester(fallback) else Modifier
                val confirmFocus = if (!focusCancel && !destructive && fieldFocus == null) Modifier.focusRequester(fallback) else Modifier
                if (cancelText != null) DialogButton(cancelText, onCancel, gate.then(cancelFocus).part("cancel"), fill = null, label = c.text, enabled = cancelEnabled)
                if (extra != null) DialogButton(extra.text, extra.onClick, extra.modifier, fill = null, label = c.actionText, enabled = true,
                    contentDescription = extra.contentDescription)
                // The red of a destructive confirm is the sheet's, as the board fills it; the overlay's own red is lighter, for words.
                // A dialog with fields gives its confirming button 28 at each side, a question 24 (DlgAddRemote and Overlays boards).
                DialogButton(
                    confirmText, onConfirm, gate.then(confirmFocus).part("confirm"),
                    fill = if (destructive) VeloTheme.standardSheet.danger else c.accent,
                    label = if (destructive) VeloTheme.standardSheet.onDanger else c.onAccent, enabled = confirmEnabled,
                    padding = if (content != null) VeloTheme.medium(28.dp) else VeloTheme.space.s24,
                )
            }
        }
    }
}

/** A dialog's button: words alone ([fill] null, Cancel and a [DialogExtra]) or a filled pill (the confirming button). */
@Composable
private fun DialogButton(
    text: String, onClick: () -> Unit, modifier: Modifier, fill: Color?, label: Color, enabled: Boolean, padding: Dp = VeloTheme.space.s24,
    contentDescription: String? = null,
) {
    val c = VeloTheme.surface
    val frame = if (fill == null) Modifier.clip(Capsule) else Modifier.clip(Capsule).background(if (enabled) fill else c.glass)
    Box(
        modifier.minimumInteractiveComponentSize().heightIn(min = VeloTheme.sizes.control).then(frame)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(horizontal = if (fill == null) VeloTheme.space.s20 else padding, vertical = VeloTheme.space.s4),
        contentAlignment = Alignment.Center,
    ) {
        // Large text wraps to a second line instead of losing its end; the button grows to hold it.
        Text(
            text, Modifier.saidBy(contentDescription), style = VeloTheme.type.body.copy(fontWeight = if (fill == null) FontWeight.Medium else FontWeight.SemiBold),
            color = if (enabled) label else c.disabled, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A short note at the bottom of the screen (Overlays board, toast): an optional [icon] in
 * [iconTint] (the ok green unless given), the [message], and an optional action in the accent.
 * It is a polite live region, so a screen reader reads it out, unless [live] is false: a toast
 * that only moved to another place has been read already (io.github.yhzion.velo.ui.HeardNotices).
 * Its test tags are the board's: `toast`, `toast-message`, `toast-action`. The caller places and
 * times it.
 */
@Composable
fun ToastSurface(
    message: String, modifier: Modifier = Modifier, icon: ImageVector? = null, iconTint: Color? = null,
    actionLabel: String? = null, onAction: (() -> Unit)? = null, live: Boolean = true,
) {
    val c = VeloTheme.colors.overlay
    val s = VeloTheme.sizes
    VeloSurface(c) {
        Row(
            modifier.testTag("toast").shadow(s.overlayShadow, Capsule, clip = false).heightIn(min = s.control).clip(Capsule)
                .background(c.surface).border(s.edge, c.divider, Capsule)
                .semantics { if (live) liveRegion = LiveRegionMode.Polite }
                .padding(start = VeloTheme.space.s18, end = VeloTheme.space.s8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s10),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(VeloTheme.sizes.iconInline), tint = iconTint ?: c.ok)
            Text(message, Modifier.weight(1f, fill = false).testTag("toast-message").padding(vertical = VeloTheme.space.s8),
                style = VeloTheme.type.value, color = c.text)
            if (actionLabel != null && onAction != null) {
                Box(
                    Modifier.testTag("toast-action").minimumInteractiveComponentSize().heightIn(min = VeloTheme.medium(40.dp)).clip(Capsule)
                        .clickable(role = Role.Button, onClick = onAction).padding(horizontal = VeloTheme.space.s12),
                    contentAlignment = Alignment.Center,
                ) { Text(actionLabel, style = VeloTheme.type.value, fontWeight = FontWeight.Medium, color = c.accent) }
            }
        }
    }
}

/**
 * The command palette, at the top of the window: its field, then the matches ([PaletteRow]) in
 * [content]. The keyboard's Go calls [onGo]. Back and a tap beside it close it. Its scrim is tagged
 * `palette-scrim` for the design boards' measurements, as its parts are ([PaletteSurface]).
 */
@Composable
fun VeloPalette(
    query: String, onQueryChange: (String) -> Unit, onGo: () -> Unit, onDismissRequest: () -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "Command Palette",
    /** As [VeloDialog]'s: given, the field is not focused on open and takes key focus only while it returns true. */
    keyFocus: (() -> Boolean)? = null,
    content: LazyListScope.() -> Unit,
) {
    OverlayHost(onDismissRequest, scrimTag = "palette-scrim") {
        PaletteSurface(query, onQueryChange, onGo, modifier.align(Alignment.TopCenter).padding(VeloTheme.sizes.overlayMargin), placeholder,
            focus = keyFocus == null, content = content, keyFocus = keyFocus)
    }
}

/**
 * The surface of the command palette, without its window. [focus] gives its field the keyboard at once; with
 * [keyFocus] the field takes key focus only while it returns true. Its parts are
 * tagged as the design boards name them: `command-palette`, and `palette-field` and `palette-input` for its field.
 */
@Composable
fun PaletteSurface(
    query: String, onQueryChange: (String) -> Unit, onGo: () -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "Command Palette", focus: Boolean = false, keyFocus: (() -> Boolean)? = null, content: LazyListScope.() -> Unit,
) {
    PaletteFrame(modifier, focus, keyFocus, content) { field, icon ->
        VeloTextField(
            query, onQueryChange, field, placeholder = placeholder, icon = icon, tagPrefix = "palette",
            // Without an explicit action the field reports none, and Enter does nothing.
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { onGo() }),
        )
    }
}

/** Both palette editors share the window, focus policy, icon and list. */
@Composable
internal fun PaletteFrame(
    modifier: Modifier, focus: Boolean, keyFocus: (() -> Boolean)?, content: LazyListScope.() -> Unit,
    field: @Composable (Modifier, Painter) -> Unit,
) {
    val s = VeloTheme.sizes
    val requester = remember { FocusRequester() }
    OverlaySurface(modifier.testTag("command-palette").width(s.paletteWidth).heightIn(max = s.paletteHeight)) {
        Column(Modifier.padding(s.overlayPadding), verticalArrangement = Arrangement.spacedBy(s.menuPadding)) {
            val gate = if (keyFocus != null) Modifier.focusProperties { canFocus = keyFocus() } else Modifier
            field(Modifier.focusRequester(requester).then(gate), painterResource(R.drawable.ic_toolbar_command))
            LazyColumn(content = content)
        }
    }
    if (focus) LaunchedEffect(Unit) { requester.requestFocus() }
}

/**
 * One match of the palette: [title], then [description], a line about it that is drawn whether it can be run or not.
 * One that is not [enabled] stays listed, dimmed, with [note] saying why. [tag] names it for the design boards'
 * measurements ([paletteRowTag]).
 */
@Composable
fun PaletteRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, note: String? = null,
    description: String? = null, tag: String = paletteRowTag(title),
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Column(
        modifier.testTag(tag).fillMaxWidth().heightIn(min = s.menuItem).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = s.rowPadding, vertical = s.menuPadding),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = VeloTheme.type.body, color = if (enabled) c.text else c.disabled, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (description != null) Text(description, style = VeloTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!enabled && note != null) Text(note, style = VeloTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The test tag of the palette's row for the command [title]: its words, lower case, joined by dashes, as `palette-row-move-rail-to-left`. */
fun paletteRowTag(title: String): String =
    "palette-row-" + title.lowercase().split(NotAWordPart).filter { it.isNotEmpty() }.joinToString("-")

/** What parts the words of a palette row's title ([paletteRowTag]): anything but a letter or a digit. */
private val NotAWordPart = Regex("[^\\p{L}\\p{N}]+")
