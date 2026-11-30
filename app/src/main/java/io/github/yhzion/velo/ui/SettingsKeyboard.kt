package io.github.yhzion.velo.ui

import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.WindowInsets
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.toSize
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.MenuButton
import io.github.yhzion.velo.ui.theme.MinKey
import io.github.yhzion.velo.ui.theme.SegmentMark
import io.github.yhzion.velo.ui.theme.SelectMenu
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.WarningNote
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.hairline
import io.github.yhzion.velo.ui.theme.lineBox
import io.github.yhzion.velo.ui.theme.paragraph

/** A key's name in test tags, as the boards name them: `/` is slash, PgUp page-up, Backspace backspace. */
fun keyTagId(key: String): String = when (key) {
    "/" -> "slash"
    "~" -> "tilde"
    "|" -> "pipe"
    "-" -> "minus"
    "PgUp" -> "page-up"
    "PgDn" -> "page-down"
    else -> key.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}

/** What a tap gesture sending Enter does, said under the tap gestures. */
internal const val EnterWarning = "Enter sends whatever is typed in the terminal right away."

/**
 * Keyboard (the key bar canvas's SetKeyboard part, #382): the key bar, which the page edits where it shows it; typing;
 * the tap gestures.
 */
@Composable
internal fun KeyboardSettings(s: Settings) {
    val space = VeloTheme.space
    Column(Modifier.fillMaxWidth().testTag("keyboard-content").padding(bottom = space.s24)) {
        GroupHeader("Key bar", Modifier.testTag("keyboard-key-bar-header"), first = true)
        KeyBarSettings(s)
        GroupHeader("Typing", Modifier.testTag("keyboard-typing-header"))
        GroupCard(Modifier.testTag("keyboard-typing-group")) {
            SwitchRow("Keep keyboard open", s.keepKeyboard, s::saveKeepKeyboard, tag = "keyboard-keep-open")
            GroupDivider()
            SwitchRow("Haptic feedback", s.haptics, s::saveHaptics, subtitle = HapticsCaption, tag = "keyboard-haptics")
            GroupDivider()
            SwitchRow("Key sounds", s.keySounds, s::saveKeySounds, subtitle = KeySoundsCaption, tag = "keyboard-key-sounds")
        }
        TapGestureSettings(s)
    }
}

/** What Typing's switches say under their names. */
internal const val HapticsCaption = "Each key clicks as it goes down and comes back up."
internal const val KeySoundsCaption = "Only while the phone's sound is on."

/**
 * The key bar's group: the Layout switch, then the layout it chose, to edit. It opens on the layout the bar has in
 * this window ([WithUsedLayout]), which a dot marks in the switch and the line under it says.
 */
@Composable
private fun KeyBarSettings(s: Settings) {
    val opens = LocalSettingsOpen.current.keyBarLayout
    WithUsedLayout(s.keyBar, workspaceKeyBarWidthPx(s)) { used ->
        // The page opens on the layout this window uses and stays on the chosen one: an edit that changes which layout
        // the window uses moves the dot, not the editor under the hand.
        var layout by rememberSaveable { mutableStateOf(opens ?: used) }
        GroupCard(Modifier.testTag("keyboard-key-bar-group")) {
            LayoutRow(layout, used) { layout = it }
            when (layout) {
                KeyBarLayout.OneRow -> OneRowEditor(s)
                // The two rows as they are: their editor is #383's.
                KeyBarLayout.TwoRows -> KeyBarPreviewBox(s) { radius -> GridPreview(rememberKeyBarGrid(s), radius) }
            }
        }
    }
}

/**
 * How wide the workspace's key bar is in this window, in px, as the workspace lays it out ([workspaceKeyBarWidth],
 * [workspaceMargins]): the window inside its safe-drawing insets, less the margins, the rail and its gap. A sidebar
 * docked beside the panes is taken as open, which the settings cannot see.
 */
@Composable
private fun workspaceKeyBarWidthPx(s: Settings): Int {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val window = LocalConfiguration.current
    val uiSize = VeloTheme.uiSize
    val margins = workspaceMargins(uiSize, s.paneStyle == "compact", isCompact(window.screenWidthDp.toFloat(), window.screenHeightDp.toFloat()), density.density)
    val docked = s.sidebarDocked && sidebarFit(true, margins.gap, margins.outerX).place == SidebarPlace.Beside
    val safe = WindowInsets.screenSafeDrawing
    // The window's width from its pixels: `screenWidthDp` is cut to a whole dp.
    val inside = LocalWindowInfo.current.containerSize.width - safe.getLeft(density, direction) - safe.getRight(density, direction)
    val bar = workspaceKeyBarWidth(inside / density.density, uiSize, margins.outerX.value, margins.gap.value, if (docked) VeloTheme.sizes.sidebar.value else 0f)
    return (bar * density.density).roundToInt()
}

/** Layout: the one row or the two rows, the [used] one marked with a dot, and under the switch which one this screen uses. */
@Composable
private fun LayoutRow(layout: KeyBarLayout, used: KeyBarLayout, onPick: (KeyBarLayout) -> Unit) {
    val c = VeloTheme.surface
    SettingRow("Layout", Modifier.padding(top = VeloTheme.medium(6.dp)), tag = "keyboard-layout", labelFills = false) {
        VeloSegmented(KeyBarLayout.entries, layout, { it.label }, Modifier.testTag("keyboard-layout-switch"), optionTag = { "keyboard-layout-${it.id}" },
            cellPadding = VeloTheme.medium(14.dp), marked = { it == used }, onPick = onPick)
    }
    Row(Modifier.fillMaxWidth().padding(top = VeloTheme.medium(2.dp), bottom = VeloTheme.space.s12), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SegmentMark)) {
        Box(Modifier.size(SegmentMark).clip(Capsule).background(c.accent))
        Text(usedLayoutNote(used), Modifier.testTag("keyboard-layout-caption"), style = VeloTheme.type.caption.paragraph(CaptionLine), color = c.secondary)
    }
}

/** The bar's preview on the panes' black, from border to border, with a line over and under it; [bar] draws the bar, rounded as the panes' cards are. */
@Composable
private fun KeyBarPreviewBox(s: Settings, bar: @Composable (radius: Dp) -> Unit) {
    val c = VeloTheme.surface
    val line = hairline()
    Box(
        Modifier.groupBleed().testTag("keyboard-key-bar-preview").fillMaxWidth().background(VeloTheme.colors.backdrop.surface)
            .drawBehind {
                val half = line.toPx() / 2
                drawLine(c.divider, Offset(0f, half), Offset(size.width, half), line.toPx())
                drawLine(c.divider, Offset(0f, size.height - half), Offset(size.width, size.height - half), line.toPx())
            }
            .padding(VeloTheme.space.s12).padding(vertical = line),
    ) {
        // Rounded as the panes' cards are in the chosen pane style (#218).
        bar(if (s.paneStyle == "compact") VeloTheme.radii.paneCompact else VeloTheme.radii.pane)
    }
}

/**
 * The one row, to edit (boards SetClosedKeyboard, SetClosedKeyboardOneDrag): its preview, a line that says how, and
 * the keys that can be on the bar. A long press lifts a key of the preview or of the list ([KeyDrag]); while a key of
 * the bar is held off the bar the list is the remove zone, and letting go over it takes the key off. Each drop, each tap on a key of the list and each of a
 * screen reader's actions asks the core for the row ([KeyLayoutRules]) and saves it at once.
 */
@Composable
private fun OneRowEditor(s: Settings) {
    val rules = LocalKeyLayoutRules.current
    val space = VeloTheme.space
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val board = remember(scroll) { OneRowBoard(scroll) }
    val drag = remember { KeyDrag() }
    val keys = s.keyBar
    board.rules = rules
    board.reorder = LocalReorderRules.current
    board.keys = keys
    board.save = s::saveKeyBar
    board.edge = with(density) { VeloTheme.medium(KeyScrollEdge).toPx() }
    board.step = with(density) { VeloTheme.medium(KeyScrollStep).toPx() }
    // Lift, cross, drop and remove are the key feel table's moments (#384).
    drag.bind(board, rememberKeyEditorFeel())
    // A row changed under a held key is not the row it was lifted from.
    LaunchedEffect(keys) { drag.cancel() }
    val lift = drag.lift
    BackHandler(enabled = lift != null) { drag.cancel() }
    LaunchedEffect(lift) { lift?.let { drag.hold(it) } }
    val offBar = lift != null && board.offBar(lift)
    val removing = lift != null && board.removes(lift)
    var moved by remember { mutableStateOf<KeyMoved?>(null) }
    var moves by remember { mutableLongStateOf(0L) }
    var bounds by remember { mutableStateOf(Size.Zero) }
    Box(Modifier.groupBleed().testTag("keyboard-key-bar-editing").onGloballyPositioned { drag.editor = it; bounds = it.size.toSize() }.keyDrag(drag)) {
        Column(Modifier.groupInset()) {
            KeyBarPreviewBox(s) { radius ->
                OneRowPreview(board, drag, keys, radius, moved,
                    onStep = { key, later ->
                        val row = rules.rowStep(keys, keys.indexOf(key), later)
                        if (row != null) {
                            s.saveKeyBar(row)
                            moved = KeyMoved(++moves, keyMovedNote(key, row.indexOf(key) + 1, row.size), key)
                        }
                        row != null
                    },
                    onRemove = { key -> rules.rowRemove(keys, key)?.also(s::saveKeyBar) != null })
            }
            Text(OneRowHint, Modifier.groupBleed().testTag("keyboard-key-bar-hint").fillMaxWidth().padding(horizontal = space.s16, vertical = space.s12),
                style = VeloTheme.type.caption.paragraph(HintLine), color = VeloTheme.surface.secondary)
            GroupDivider()
            // The list's place is the remove zone while a key of the bar is held off the bar.
            Box(Modifier.onGloballyPositioned { drag.zone = it }) {
                KeyList(keys, drag, lifted = lift?.takeIf { it.origin is KeyOrigin.List }?.key, hidden = offBar) { key ->
                    rules.rowToggle(keys, key)?.let(s::saveKeyBar)
                }
                if (offBar) RemoveZone(Modifier.matchParentSize().groupBleed().padding(space.s16))
            }
        }
        if (lift != null) LiftedKey(lift, removing, bounds)
        KeyMoveAnnouncement(moved) { moved = null }
    }
}

/** The line of the hint under the preview: 19 at the caption's 13, as the canvas sets it. */
private val HintLine = (19f / 13f).em

/** The line of the page's other captions, what the screen uses and the list's group names: 18 at 13, as the canvas sets them. */
private val CaptionLine = (18f / 13f).em

/**
 * The keys that can be on the bar, by group, each as a keycap: one on the bar is dimmed and ticked, and a tap takes it
 * off or puts another on ([onTap]). A saved key that is no longer offered stays removable. A long press lifts a key to
 * drag it onto the bar ([drag]); the [lifted] one leaves dashes where it was. While [hidden] (the remove zone is over
 * it) the list keeps its room and is neither seen nor said.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyList(onBar: List<String>, drag: KeyDrag, lifted: String?, hidden: Boolean, onTap: (String) -> Unit) {
    val space = VeloTheme.space
    val offered = Settings.ALL_KEYS + onBar.filter { it !in Settings.ALL_KEYS }.distinct()
    val between = VeloTheme.medium(10.dp)
    val caption = VeloTheme.type.caption.paragraph(CaptionLine)
    Column(
        Modifier.groupBleed().testTag("keyboard-key-chips").fillMaxWidth().then(if (hidden) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier)
            .padding(top = space.s4, bottom = space.s16, start = space.s16, end = space.s16),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(6.dp)),
    ) {
        for (group in KeyGroup.entries) {
            val keys = offered.filter { keyGroup(it) == group }
            if (keys.isEmpty()) continue
            Text(group.caption, Modifier.fillMaxWidth().testTag("keyboard-chip-group-${group.name.lowercase()}").padding(top = between)
                .lineBox(caption).semantics { heading() }, style = caption, color = VeloTheme.surface.secondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(between), verticalArrangement = Arrangement.spacedBy(between)) {
                for (choice in keys) key(choice) { ListKey(choice, choice in onBar, choice == lifted, drag) { onTap(choice) } }
            }
        }
    }
}

/**
 * A key of the list (board SetClosedKeyboard): a keycap 44 high and at least 48 wide. One that is [onBar] is drawn at
 * 42% with a tick at its top right corner; to a screen reader it is a checkbox either way. While it is [lifted] dashes
 * show where it was.
 */
@Composable
private fun ListKey(key: String, onBar: Boolean, lifted: Boolean, drag: KeyDrag, onTap: () -> Unit) {
    DisposableEffect(drag, key) { onDispose { drag.withdraw(key) } }
    val out = VeloTheme.medium(5.dp)
    Box(
        Modifier.testTag("keyboard-chip-${keyTagId(key)}").onGloballyPositioned { drag.offer(key, it) }
            // A key's least touch target, 44 (MinKey), as on the key bar.
            .height(VeloTheme.medium(44.dp).coerceAtLeast(MinKey))
            .selectable(onBar, role = Role.Checkbox, onClick = onTap)
            .semantics { contentDescription = spokenKeyName(key) },
    ) {
        // The cap keeps its room while it is lifted, so the keys after it stay where they are.
        KeyFace(key, Modifier.fadedWhole(if (lifted) 0f else if (onBar) OnBarAlpha else 1f, VeloTheme.medium(4.dp)).fillMaxHeight().widthIn(min = VeloTheme.medium(48.dp)),
            legendRoom = VeloTheme.medium(11.dp))
        if (lifted) ListKeyOrigin(Modifier.matchParentSize())
        else if (onBar) OnBarBadge(Modifier.align(Alignment.TopEnd).offset(x = out, y = -out))
    }
}

/**
 * Tap gestures on a terminal: off until turned on. Each of the double and the triple tap sends a
 * key the user picks, kept on this phone apart from the key bar. Enter says what it does.
 */
@Composable
private fun TapGestureSettings(s: Settings) {
    GroupHeader("Tap gestures", Modifier.testTag("keyboard-tap-gestures-header"))
    GroupCard(Modifier.testTag("keyboard-tap-gestures-group")) {
        SwitchRow("Use tap gestures", s.tapGestures, s::saveTapGestures, tag = "keyboard-tap-gestures")
        if (s.tapGestures) {
            GroupDivider()
            TapKeyRow("Double tap", "keyboard-double-tap", s.doubleTapKey, s::saveDoubleTapKey)
            GroupDivider()
            TapKeyRow("Triple tap", "keyboard-triple-tap", s.tripleTapKey, s::saveTripleTapKey)
            if (s.doubleTapKey == TapKey.Enter || s.tripleTapKey == TapKey.Enter) {
                WarningNote(EnterWarning, Modifier.groupBleed().padding(start = VeloTheme.space.s12, end = VeloTheme.space.s12, bottom = VeloTheme.space.s12)
                    .testTag("keyboard-enter-warning"))
            }
        }
    }
}

/** The key one tap gesture sends: its name and the chosen key, which a menu changes. */
@Composable
private fun TapKeyRow(label: String, tag: String, key: TapKey, onPick: (TapKey) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    SettingRow(label, tag = tag, labelFills = false, saidByControl = true) {
        Box {
            MenuButton(key.label, { choosing = true }, contentDescription = "$label: ${key.spoken}", tag = "$tag-menu")
            SelectMenu(choosing, { choosing = false }, TapKey.entries, key, { it.label }, onPick = onPick, spoken = { it.spoken })
        }
    }
}
