package io.github.yhzion.velo.ui

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import android.os.Build
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.ui.layout.Layout
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.textAt
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.WindowInsets
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.LocalViewConfiguration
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
import io.github.yhzion.velo.ui.theme.MinTouch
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
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.shownSetting

/** A key's name in test tags, as the boards name them: `/` is slash, PgUp page-up, Backspace backspace. */
fun keyTagId(key: String): String = when (key) {
    "/" -> "slash"
    "~" -> "tilde"
    "$" -> "dollar"
    "|" -> "pipe"
    "&" -> "ampersand"
    ">" -> "greater-than"
    "-" -> "minus"
    "PgUp" -> "page-up"
    "PgDn" -> "page-down"
    else -> key.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}

/** What a tap gesture sending Enter does, said under the tap gestures. */
internal const val EnterWarning = "Enter sends whatever is typed in the terminal right away."

/** The lines under the Joystick rows, which the settings' search also finds them by (#918). */
internal const val JoystickDelayCaption = "How long the Arrows key waits before its first arrow."
internal const val JoystickVerticalCaption = "How far apart the Arrows key's arrows go toward Up and Down."
internal const val JoystickHorizontalCaption = "How far apart the Arrows key's arrows go toward Left and Right."

internal const val SidebarLayoutNote = "This screen uses two rows with the sidebar beside the panes, one row with it closed."
internal const val ConnectCaption = "The keyboard opens once per connection. You can still close it."
internal const val TapDelay = "While tap gestures are on, a single tap waits briefly for another tap."
internal const val NoTapKeys = "Choose a key for Double tap or Triple tap, or turn off tap gestures."
internal const val NoJoystick = "Joystick is off for this layout. Add the Arrows key above to use it."

/** The shell owns the page, including Back, search and links (#920). */
@Composable
internal fun KeyboardSettings(s: Settings, sounds: TypingSounds, level: SettingsLevel? = LocalSettingsSession.current?.level) {
    val session = LocalSettingsSession.current
    val space = VeloTheme.space
    Column(Modifier.fillMaxWidth().testTag("keyboard-content").padding(bottom = space.s24)) {
        CompositionLocalProvider(LocalMacroKeys provides s.macros) {
            when (level) {
                SettingsLevel.KeyBar -> KeyBarSettings(s)
                SettingsLevel.Macros -> MacroSettings(s)
                SettingsLevel.KeyFeel -> TypingSettings(s, sounds)
                SettingsLevel.TapGestures -> TapGestureSettings(s)
                else -> KeyboardOverview(s) { session?.openLevel(it) }
            }
        }
    }
}

@Composable
private fun KeyboardOverview(s: Settings, open: (SettingsLevel) -> Unit) {
    GroupHeader("Bar & shortcuts", first = true)
    WithUsedLayout(s.keyBar, workspaceKeyBarWidthPx(s), workspaceKeyBarWidthPx(s, sidebar = true)) { used, varies ->
        val count = if (used == KeyBarLayout.OneRow) s.keyBar.size else rememberKeyBarGrid(s).cells.count { it != null }
        GroupCard {
            KeyboardPage(SettingsLevel.KeyBar, "keyboard-key-bar-nav", if (varies) "One or two rows" else "${used.label} · $count ${if (count == 1) "key" else "keys"}", open)
            GroupDivider()
            KeyboardPage(SettingsLevel.Macros, "keyboard-macros-nav", if (s.macros.isEmpty()) "None" else "${s.macros.size} saved", open)
        }
    }
    GroupHeader("Software keyboard")
    GroupCard {
        SwitchRow("Open keyboard when a session connects", s.keepKeyboard, s::saveKeepKeyboard,
            subtitle = ConnectCaption, tag = "keyboard-keep-open", subtitleLine = CaptionLine)
        GroupDivider()
        SwitchRow("Open keyboard from its button only", s.keyboardButtonOnly, s::saveKeyboardButtonOnly,
            subtitle = KeyboardButtonOnlyCaption, tag = "keyboard-button-only", subtitleLine = CaptionLine)
        GroupDivider()
        val feel = buildList {
            if (s.haptics) add("Haptics")
            if (s.keySounds) add(KeyVolume.of(s.keySoundVolume).label)
            if (isNotEmpty()) add(s.keyFeelPreset.label)
        }.joinToString(" · ").ifEmpty { "Off" }
        KeyboardPage(SettingsLevel.KeyFeel, "keyboard-key-feel-nav", feel, open)
    }
    GroupHeader("Gestures")
    GroupCard {
        val taps = if (s.tapGestures) "2x ${s.doubleTapKey.label} · 3x ${s.tripleTapKey.label}" else "Off"
        val tapsSaid = if (s.tapGestures) "Double tap ${s.doubleTapKey.spoken} · Triple tap ${s.tripleTapKey.spoken}" else null
        KeyboardPage(SettingsLevel.TapGestures, "keyboard-tap-gestures-nav", taps, open, tapsSaid)
    }
}

/** Keep the value on one line. If it cannot fit beside the title, give it the whole line below. */
@Composable
private fun KeyboardPage(level: SettingsLevel, tag: String, summary: String, open: (SettingsLevel) -> Unit, said: String? = null) {
    val space = VeloTheme.space
    Row(Modifier.semantics { said?.let { contentDescription = it } }.groupBleed().shownSetting(tag).testTag("$tag-row").fillMaxWidth()
        .heightIn(min = VeloTheme.sizes.row.coerceAtLeast(MinTouch)).clickable(role = Role.Button) { open(level) }
        .groupInset().padding(vertical = VeloTheme.space.s6),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(space.s12)) {
        Layout(content = {
            Text(level.title, Modifier.testTag("$tag-label"), style = VeloTheme.type.body, color = VeloTheme.surface.text)
            Text(summary, Modifier.testTag("$tag-value"), style = VeloTheme.type.value,
                color = VeloTheme.surface.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, modifier = Modifier.weight(1f)) { children, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val title = children[0].measure(loose)
            val value = children[1].measure(loose)
            val end = constraints.maxWidth - value.width
            val beside = title.width + space.s12.roundToPx() <= end
            val height = if (beside) maxOf(title.height, value.height) else title.height + space.s4.roundToPx() + value.height
            layout(constraints.maxWidth, height) {
                title.placeRelative(0, if (beside) (height - title.height) / 2 else 0)
                value.placeRelative(end, if (beside) (height - value.height) / 2 else height - value.height)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(space.s16), tint = VeloTheme.surface.secondary)
    }
}

private fun Settings.editorName(key: String) = macros.macroLabel(key) ?: spokenKeyName(key)

/** The row of Split one row again: the two rows' editor's button that forgets the saved two rows. */
internal const val SplitAgainRow = "keyboard-split-again"

/**
 * The key bar's group: the Layout switch, then the layout it chose, to edit. It opens on the layout the bar has in
 * this window ([WithUsedLayout]), which a dot marks in the switch and the line under it says; a page opened at Split
 * one row again ([SplitAgainRow]) shows the two rows, whose editor has that button.
 */
@Composable
private fun KeyBarSettings(s: Settings) {
    val opens = LocalSettingsOpen.current.keyBarLayout
    val shown = LocalShownSetting.current
    val closedWidth = workspaceKeyBarWidthPx(s)
    val besideWidth = workspaceKeyBarWidthPx(s, sidebar = true)
    WithUsedLayout(s.keyBar, closedWidth, besideWidth) { used, varies ->
        // The page opens on the layout this window uses and stays on the chosen one: an edit that changes which layout
        // the window uses moves the dot, not the editor under the hand.
        var layout by rememberSaveable { mutableStateOf(opens ?: used) }
        LaunchedEffect(shown) { if (shown?.tag == SplitAgainRow) layout = KeyBarLayout.TwoRows }
        Column {
            GroupCard(Modifier.testTag("keyboard-key-bar-group")) {
                LayoutRow(layout, used, varies) {
                    if (shown?.tag == SplitAgainRow) shown.shown()
                    layout = it
                }
                when (layout) {
                    KeyBarLayout.OneRow -> OneRowEditor(s)
                    KeyBarLayout.TwoRows -> GridEditor(s, if (varies) besideWidth else closedWidth)
                }
            }
            val arrows = if (layout == KeyBarLayout.OneRow) ArrowsKey in s.keyBar else ArrowsKey in rememberKeyBarGrid(s).cells
            JoystickSettings(s, arrows)
        }
    }
    GroupHeader("Advanced")
    GroupCard {
        // The phone's default applies until the switch is tried. The adb override still wins (#809).
        SwitchRow("Draw keys on their own surface", surfaceKeyBarOn(null, s.keyBarSurface, Build.DEVICE), s::saveKeyBarSurface,
            subtitle = KeyBarSurfaceCaption, tag = "keyboard-bar-surface", subtitleLine = CaptionLine)
    }
}

/**
 * How wide the workspace's key bar is in this window, in px, as the workspace lays it out ([workspaceKeyBarWidth],
 * [workspaceMargins]): the window inside its safe-drawing insets, less the margins, the rail and its gap. A sidebar
 * beside the panes takes space only while open. Check both widths, not just the docking preference.
 */
@Composable
private fun workspaceKeyBarWidthPx(s: Settings, sidebar: Boolean = false): Int {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val window = LocalConfiguration.current
    val uiSize = VeloTheme.uiSize
    val margins = workspaceMargins(uiSize, s.paneStyle == "compact", isCompact(window.screenWidthDp.toFloat(), window.screenHeightDp.toFloat()), density.density)
    val docked = sidebar && sidebarFit(s.sidebarDocked, margins.gap, margins.outerX).place == SidebarPlace.Beside
    val safe = WindowInsets.screenSafeDrawing
    // The window's width from its pixels: `screenWidthDp` is cut to a whole dp.
    val inside = LocalWindowInfo.current.containerSize.width - safe.getLeft(density, direction) - safe.getRight(density, direction)
    val bar = workspaceKeyBarWidth(inside / density.density, uiSize, margins.outerX.value, margins.gap.value, if (docked) VeloTheme.sizes.sidebar.value else 0f)
    return (bar * density.density).roundToInt()
}

/** Layout: the one row or the two rows, the [used] one marked with a dot, and under the switch which one this screen uses. */
@Composable
private fun LayoutRow(layout: KeyBarLayout, used: KeyBarLayout, varies: Boolean, onPick: (KeyBarLayout) -> Unit) {
    val c = VeloTheme.surface
    SettingRow("Layout", Modifier.padding(top = VeloTheme.space.s6), tag = "keyboard-layout", labelFills = false) {
        VeloSegmented(KeyBarLayout.entries, layout, { it.label }, Modifier.testTag("keyboard-layout-switch"), optionTag = { "keyboard-layout-${it.id}" },
            cellPadding = VeloTheme.space.s14, marked = { !varies && it == used }, onPick = onPick)
    }
    Row(Modifier.fillMaxWidth().padding(top = VeloTheme.space.s2, bottom = VeloTheme.space.s12), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SegmentMark)) {
        if (!varies) Box(Modifier.size(SegmentMark).clip(Capsule).background(c.accent))
        Text(if (varies) SidebarLayoutNote else usedLayoutNote(used), Modifier.testTag("keyboard-layout-caption"), style = VeloTheme.type.caption.paragraph(CaptionLine), color = c.secondary)
    }
}

/** The bar's preview on the panes' black ([KeyBarBand]); [bar] draws the bar, rounded as the panes' cards are. */
@Composable
private fun KeyBarPreviewBox(s: Settings, bar: @Composable (radius: Dp) -> Unit) = KeyBarBand(s, "keyboard-key-bar-preview") { bar(it) }

/**
 * A band of the panes' black for a key bar in a group, from border to border, with a line over and under it and 12
 * around what it holds, [spacing] between two things in it. [content] gets the radius the panes' cards have, for the bar.
 */
@Composable
internal fun KeyBarBand(s: Settings, tag: String, spacing: Dp = 0.dp, content: @Composable ColumnScope.(radius: Dp) -> Unit) {
    val c = VeloTheme.surface
    val line = hairline()
    Column(
        Modifier.groupBleed().testTag(tag).fillMaxWidth().background(VeloTheme.colors.backdrop.surface)
            .drawBehind {
                val half = line.toPx() / 2
                drawLine(c.divider, Offset(0f, half), Offset(size.width, half), line.toPx())
                drawLine(c.divider, Offset(0f, size.height - half), Offset(size.width, size.height - half), line.toPx())
            }
            .padding(VeloTheme.space.s12).padding(vertical = line),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        // Rounded as the panes' cards are in the chosen pane style (#218).
        content(if (s.paneStyle == "compact") VeloTheme.radii.paneCompact else VeloTheme.radii.pane)
    }
}

/**
 * The one row, to edit (boards SetClosedKeyboard, SetClosedKeyboardOneDrag): its preview, a line that says how, and
 * the keys that can be on the bar ([KeyEditor]). Each drop, each tap on a key of the list and each of a screen
 * reader's actions asks the core for the row ([KeyLayoutRules]) and saves it at once.
 */
@Composable
private fun OneRowEditor(s: Settings) {
    val rules = LocalKeyLayoutRules.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val board = remember(scroll) { OneRowBoard(scroll) }
    val drag = remember { KeyDrag() }
    val speech = remember { EditorSpeech() }
    val keys = s.keyBar
    board.rules = rules
    board.reorder = LocalReorderRules.current
    board.keys = keys
    board.save = s::saveKeyBar
    board.edge = with(density) { VeloTheme.medium(KeyScrollEdge).toPx() }
    board.step = with(density) { VeloTheme.medium(KeyScrollStep).toPx() }
    KeyEditor(s, drag, board, speech, onBar = keys, changes = keys,
        preview = { radius ->
            OneRowPreview(board, drag, keys, radius, speech,
                onStep = { key, later ->
                    val row = rules.rowStep(keys, keys.indexOf(key), later)
                    if (row != null) {
                        s.saveKeyBar(row)
                        speech.say(keyMovedNote(key, row.indexOf(key) + 1, row.size, name = s.editorName(key)), key)
                    }
                    row != null
                },
                onRemove = { key ->
                    val at = keys.indexOf(key)
                    val row = rules.rowRemove(keys, key)
                    if (row != null) {
                        s.saveKeyBar(row)
                        // The focus goes to the key that came into its place, else to the one before it, else to the list.
                        scope.launch { speech.focusThenSay(keyRemovedNote(key, name = s.editorName(key)), row.getOrNull(at) ?: row.getOrNull(at - 1)) }
                    }
                    row != null
                })
        },
        hint = { EditorHint(OneRowHint) },
        onTap = { key -> rules.rowToggle(keys, key)?.let(s::saveKeyBar) != null })
}

/**
 * The two rows, to edit (boards SetClosedKeyboardTwoStart to SetClosedKeyboardTwoChip, #383): the grid's preview at
 * the width of the last screen that showed two rows, a line that says how, and the keys that can be on the bar
 * ([KeyEditor]). The grid is the one row split in half until an edit saves it; from then on it is kept on its own, and
 * Split one row again forgets it. Each drop, tap and action asks the core for the grid ([KeyLayoutRules]) and saves it
 * at once; an edit that changes nothing saves nothing, so the grid stays derived.
 */
@Composable
private fun GridEditor(s: Settings, previewWidth: Int) {
    val rules = LocalKeyLayoutRules.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val board = remember(scroll) { GridBoard(scroll) }
    val drag = remember { KeyDrag() }
    val speech = remember { EditorSpeech() }
    val keys = s.keyBar
    val saved = s.keyBarGrid
    val shown = LocalShownSetting.current
    var resetting by rememberSaveable(saved) { mutableStateOf(false) }
    val grid = rememberKeyBarGrid(s)
    val onBar = remember(grid) { grid.cells.filterNotNull() }
    board.rules = rules
    board.reorder = LocalReorderRules.current
    board.keys = keys
    board.saved = saved
    board.grid = grid
    board.save = s::saveKeyBarGrid
    board.edge = with(density) { VeloTheme.medium(KeyScrollEdge).toPx() }
    board.step = with(density) { VeloTheme.medium(KeyScrollStep).toPx() }
    // Until the first two-row screen, use the width that would actually show two rows here.
    val lastWidth = s.twoRowWidth
    val barWidth = lastWidth?.let { (it * density.density).roundToInt() } ?: previewWidth
    KeyEditor(s, drag, board, speech, onBar = onBar, changes = grid,
        preview = { radius ->
            Column(verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s10)) {
                if (lastWidth != null) Text(lastTwoRowNote(lastWidth), Modifier.testTag("keyboard-grid-width-note"),
                    style = textAt(12f).paragraph(GridNoteLine), color = VeloTheme.surface.secondary)
                GridEditorPreview(board, drag, grid, barWidth, radius, speech,
                    onStep = { key, move ->
                        // The cells are read again after the edit: a column emptied by it is trimmed, and the others move up.
                        val next = grid.cellOf(key)?.let { rules.gridStep(saved, keys, it, move) }
                        if (next != null) {
                            s.saveKeyBarGrid(next)
                            rules.grid(next, keys).cellOf(key)?.let { speech.say(gridMovedNote(key, it, name = s.editorName(key)), key) }
                        }
                        next != null
                    },
                    onRemove = { key ->
                        val from = grid.cellOf(key)
                        val next = rules.gridRemove(saved, keys, key)
                        if (next != null) {
                            s.saveKeyBarGrid(next)
                            // A column the removal emptied is trimmed, and the columns after it move up: the key that came
                            // into its cell has the focus, as on the one row. Else its cell stays empty, and the focus goes
                            // to the key before it in the grid as it is read now, else to the list.
                            val after = rules.grid(next, keys)
                            val left = after.cells.filterNotNull().toSet()
                            val into = from?.let(after::at)
                            val before = grid.cells.filterNotNull().takeWhile { it != key }.lastOrNull { it in left }
                            scope.launch { speech.focusThenSay(keyRemovedNote(key, from?.row, name = s.editorName(key)), into ?: before) }
                        }
                        next != null
                    })
            }
        },
        hint = {
            EditorHint(if (saved == null) TwoRowsStartHint else TwoRowsHint, last = saved == null)
            // Its words start where the hint's do: the button's own room at its sides lies outside that line.
            if (saved != null) VeloButton(SplitAgainLabel, { resetting = true },
                Modifier.padding(bottom = VeloTheme.space.s12).offset(x = -VeloTheme.space.s12).shownSetting(SplitAgainRow),
                kind = ButtonKind.Text, row = true, tag = "keyboard-split-again-button")
            if (resetting && saved != null) VeloDialog("Split one row again?", { resetting = false }, "Split", {
                resetting = false
                if (shown?.tag == SplitAgainRow) shown.shown()
                s.saveKeyBarGrid(null)
                // The button is gone with the grid it forgot: the focus goes to the first key of the two rows as they are
                // now, to go on from there, and a screen reader hears what happened.
                val first = rules.grid(null, keys).cells.firstOrNull { it != null }
                scope.launch { speech.focusThenSay(SplitAgainNote, first) }
            }, text = "Replace your saved two rows with the one row split in half.", destructive = true, tagPrefix = "keyboard-reset")
        },
        onTap = { key -> rules.gridToggle(saved, keys, key)?.let(s::saveKeyBarGrid) != null })
}

/** The line over the two-row preview: 16 at 12, as the canvas sets it. */
private val GridNoteLine = (16f / 12f).em

/** The line under a preview that says how to edit it; [last] when nothing follows it before the list. */
@Composable
private fun EditorHint(words: String, last: Boolean = true) {
    val space = VeloTheme.space
    Text(words, Modifier.groupBleed().testTag("keyboard-key-bar-hint").fillMaxWidth()
        .padding(start = space.s16, end = space.s16, top = space.s12, bottom = if (last) space.s12 else VeloTheme.space.s4),
        style = VeloTheme.type.caption.paragraph(HintLine), color = VeloTheme.surface.secondary)
}

/**
 * The editor of one layout of the key bar, around its [preview]: the preview on the panes' black, the [hint] under
 * it, and the keys that can be on the bar, those [onBar] ticked, a tap on one given to [onTap]. A long press lifts a
 * key of the preview or of the list ([drag], with [board] for the layout); while a key of the bar is held off the bar
 * the list is the remove zone, and letting go over it takes the key off. A second finger, Back, a lost touch or a
 * layout changed under the finger ([changes]) puts a held key back. What a screen reader is told and where its focus
 * goes after a removal is [speech].
 */
@Composable
private fun KeyEditor(
    s: Settings, drag: KeyDrag, board: KeyBoard, speech: EditorSpeech, onBar: List<String>, changes: Any,
    preview: @Composable (radius: Dp) -> Unit, hint: @Composable () -> Unit, onTap: (String) -> Boolean,
) {
    val space = VeloTheme.space
    // Lift, cross, drop and remove are the key feel table's moments (#384), for either layout.
    val feel = rememberKeyEditorFeel()
    var refusals by remember(changes) { mutableStateOf(0) }
    drag.bind(board) { moment ->
        if (moment == Feel.Remove && onBar.size == 1) refusals++
        feel(moment)
    }
    // A key held near the top or the bottom of the page's view scrolls the page, as one near an end of the bar scrolls
    // the bar (#392); neither before the finger has moved the touch slop from where it lifted the key.
    drag.scrolls(LocalReorderRules.current, LocalViewConfiguration.current.touchSlop, LocalPageScroll.current,
        with(LocalDensity.current) { VeloTheme.medium(KeyScrollEdge).toPx() }, with(LocalDensity.current) { VeloTheme.medium(KeyScrollStep).toPx() })
    // A layout changed under a held key is not the one it was lifted from.
    LaunchedEffect(changes) { drag.cancel() }
    val lift = drag.lift
    BackHandler(enabled = lift != null) { drag.cancel() }
    LaunchedEffect(lift) { lift?.let { drag.hold(it) } }
    val offBar = lift?.offBar == true
    var bounds by remember { mutableStateOf(Size.Zero) }
    Box(Modifier.groupBleed().testTag("keyboard-key-bar-editing").onGloballyPositioned { drag.placed(it); bounds = it.size.toSize() }.keyDrag(drag)) {
        Column(Modifier.groupInset()) {
            KeyBarPreviewBox(s, preview)
            hint()
            if (refusals > 0) key(refusals) {
                // The last key may be near the very end of the list, well below this hint.
                val note = remember { BringIntoViewRequester() }
                WarningNote("Keep at least one key on the bar.", Modifier.padding(bottom = space.s12)
                    .testTag("keyboard-last-key").bringIntoViewRequester(note)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite })
                LaunchedEffect(note) { note.bringIntoView() }
            }
            GroupDivider()
            // The list's place is the remove zone while a key of the bar is held off the bar.
            Box(Modifier.onGloballyPositioned { drag.zone = it }) {
                KeyList(onBar, drag, speech, lifted = lift?.takeIf { it.origin is KeyOrigin.List }?.key, hidden = offBar) { key ->
                    if (!onTap(key) && onBar.singleOrNull() == key) {
                        refusals++
                        feel(Feel.Remove)
                    }
                }
                if (offBar) RemoveZone(Modifier.matchParentSize().groupBleed().padding(space.s16))
            }
        }
        if (lift != null) LiftedKey(lift, lift.removes, bounds, board.liftedSize(lift) ?: lift.size)
        KeyMoveAnnouncement(speech)
    }
}

/** The line of the hint under the preview: 19 at the caption's 13, as the canvas sets it. */
internal val HintLine = (19f / 13f).em

/** The line of the page's other captions, what the screen uses and the list's group names: 18 at 13, as the canvas sets them. */
internal val CaptionLine = (18f / 13f).em

/** The keys the list offers: every key the bar can send, and the Arrows key after the four arrows it stands for (#669). */
internal val OfferedKeys = Settings.ALL_KEYS.flatMap { if (it == "Right") listOf(it, ArrowsKey) else listOf(it) }

/**
 * The keys that can be on the bar, by group, each as a keycap: one on the bar is outlined and ticked, and a tap takes it
 * off or puts another on ([onTap]). A saved key that is no longer offered stays removable. A long press lifts a key to
 * drag it onto the bar ([drag]); the [lifted] one leaves dashes where it was. While [hidden] (the remove zone is over
 * it) the list keeps its room and is neither seen nor said.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyList(onBar: List<String>, drag: KeyDrag, speech: EditorSpeech, lifted: String?, hidden: Boolean, onTap: (String) -> Unit) {
    val space = VeloTheme.space
    val macros = LocalMacroKeys.current
    val macroKeys = remember(macros, onBar) {
        (macros.map { it.id } + onBar.filter { macros.macroLabel(it) != null }).distinct()
    }
    val offered = OfferedKeys + onBar.filter { it !in OfferedKeys && it !in macroKeys }.distinct()
    val between = VeloTheme.space.s10
    val caption = VeloTheme.type.caption.paragraph(CaptionLine)
    Column(
        Modifier.groupBleed().testTag("keyboard-key-chips").fillMaxWidth().then(if (hidden) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier)
            .padding(top = space.s4, bottom = space.s16, start = space.s16, end = space.s16),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s6),
    ) {
        var first = true
        for (index in 0..KeyGroup.entries.size) {
            val group = KeyGroup.entries.getOrNull(index)
            val keys = if (group == null) macroKeys else offered.filter { keyGroup(it) == group }
            if (keys.isEmpty()) continue
            // The list's first heading takes the focus of a removed key that had no key before it (#393).
            val takesFocus = if (first) Modifier.takesFocusAfterRemove(speech, null) else Modifier
            first = false
            Text(group?.caption ?: "Macros", Modifier.fillMaxWidth().testTag("keyboard-chip-group-${group?.name?.lowercase() ?: "macros"}").padding(top = between)
                .lineBox(caption).then(takesFocus).semantics { heading() }, style = caption, color = VeloTheme.surface.secondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(between), verticalArrangement = Arrangement.spacedBy(between)) {
                for (choice in keys) key(choice) { ListKey(choice, choice in onBar, choice == lifted, drag) { onTap(choice) } }
            }
        }
    }
}

/**
 * A key of the list is a checkbox to a screen reader. A ring and tick mark a key [onBar]; while it is [lifted]
 * dashes show where it was.
 */
@Composable
private fun ListKey(key: String, onBar: Boolean, lifted: Boolean, drag: KeyDrag, onTap: () -> Unit) {
    DisposableEffect(drag, key) { onDispose { drag.withdraw(key) } }
    val out = VeloTheme.medium(5.dp)
    val description = LocalMacroKeys.current.macroLabel(key) ?: spokenKeyName(key)
    Box(
        Modifier.testTag("keyboard-chip-${keyTagId(key)}").onGloballyPositioned { drag.offer(key, it) }
            .height(VeloTheme.sizes.controlHeight.coerceAtLeast(MinTouch))
            .selectable(onBar, role = Role.Checkbox, onClick = onTap)
            .semantics { contentDescription = description },
    ) {
        // The cap keeps its room while it is lifted, so the keys after it stay where they are.
        KeyFace(key, Modifier.fadedWhole(if (lifted) 0f else 1f, VeloTheme.space.s4).fillMaxHeight().widthIn(min = VeloTheme.medium(48.dp).coerceAtLeast(MinTouch)),
            legendRoom = VeloTheme.medium(11.dp))
        if (lifted) ListKeyOrigin(Modifier.matchParentSize())
        else if (onBar) {
            OnBarRing(Modifier.matchParentSize())
            OnBarBadge(Modifier.align(Alignment.TopEnd).offset(x = out, y = -out))
        }
    }
}

/**
 * Joystick (#792): the Arrows key's hold. The repeat delay, then how far apart its sends are toward Up and Down and
 * toward Left and Right, each a menu of the settings' choices. The defaults are the key's before there was a setting —
 * Android's long-press timeout, and the 60 ms of every held key — so a person who changes nothing holds the key as
 * today. The rest of the hold is as it was (#669): a sent arrow is heard and felt as a held arrow key's repeat, and no
 * send of its own gives a tick.
 */
@Composable
private fun JoystickSettings(s: Settings, arrows: Boolean) {
    GroupHeader("Joystick", Modifier.testTag("keyboard-joystick-header"))
    if (!arrows) WarningNote(NoJoystick, Modifier.padding(bottom = VeloTheme.space.s8).testTag("keyboard-joystick-warning"))
    GroupCard(Modifier.testTag("keyboard-joystick-group")) {
        // The choice that keeps Android's long-press timeout says the phone's own, which accessibility may lengthen.
        val systemMillis = LocalViewConfiguration.current.longPressTimeoutMillis
        JoystickRow("Repeat delay", "keyboard-joystick-delay", s.joystickDelay, JoystickDelay.entries, { it.label(systemMillis) }, { it.saved },
            s::saveJoystickDelay, caption = JoystickDelayCaption)
        GroupDivider()
        JoystickRow("Up and Down", "keyboard-joystick-vertical", s.joystickVerticalInterval, JoystickInterval.entries, { it.label }, { it.saved },
            s::saveJoystickVerticalInterval, caption = JoystickVerticalCaption)
        GroupDivider()
        JoystickRow("Left and Right", "keyboard-joystick-horizontal", s.joystickHorizontalInterval, JoystickInterval.entries, { it.label }, { it.saved },
            s::saveJoystickHorizontalInterval, caption = JoystickHorizontalCaption)
    }
}

/** One Joystick setting: its name, the chosen [value] on a menu of [options], and [caption] under them saying what it does. */
@Composable
private fun <T> JoystickRow(
    label: String, tag: String, chosen: T, options: List<T>, value: (T) -> String, id: (T) -> String, onPick: (T) -> Unit, caption: String,
) {
    var choosing by remember { mutableStateOf(false) }
    Column {
        SettingRow(label, tag = tag, saidByControl = true) {
            Box {
                MenuButton(value(chosen), { choosing = true }, contentDescription = "$label: ${value(chosen)}", tag = "$tag-menu")
                SelectMenu(choosing, { choosing = false }, options, chosen, value, modifier = Modifier.testTag("$tag-choices"),
                    optionTag = { "$tag-choice-${id(it)}" }, onPick = onPick)
            }
        }
        // The words start where the row's label does, and the same line as the page's other captions.
        Text(caption, Modifier.groupBleed().testTag("$tag-caption").fillMaxWidth()
            .padding(start = VeloTheme.space.s16, end = VeloTheme.space.s16, bottom = VeloTheme.space.s12),
            style = VeloTheme.type.caption.paragraph(CaptionLine), color = VeloTheme.surface.secondary)
    }
}

/**
 * Tap gestures on a terminal: off until turned on. Each of the double and the triple tap sends a
 * key the user picks, kept on this phone apart from the key bar. Enter says what it does.
 */
@Composable
private fun TapGestureSettings(s: Settings) {
    GroupCard(Modifier.testTag("keyboard-tap-gestures-group")) {
        SwitchRow("Use tap gestures", s.tapGestures, s::saveTapGestures, tag = "keyboard-tap-gestures",
            subtitle = TapDelay, subtitleLine = CaptionLine)
        if (s.tapGestures) {
            GroupDivider()
            TapKeyRow("Double tap", "keyboard-double-tap", s.doubleTapKey, s::saveDoubleTapKey)
            GroupDivider()
            TapKeyRow("Triple tap", "keyboard-triple-tap", s.tripleTapKey, s::saveTripleTapKey)
            if (s.doubleTapKey == TapKey.None && s.tripleTapKey == TapKey.None) {
                WarningNote(NoTapKeys, Modifier.groupBleed().padding(start = VeloTheme.space.s12, end = VeloTheme.space.s12, bottom = VeloTheme.space.s12)
                    .testTag("keyboard-no-taps")
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite })
            }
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
